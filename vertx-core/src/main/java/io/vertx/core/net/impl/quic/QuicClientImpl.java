/*
 * Copyright (c) 2011-2025 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package io.vertx.core.net.impl.quic;

import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.handler.codec.quic.QLogConfiguration;
import io.netty.handler.codec.quic.QuicChannel;
import io.netty.handler.codec.quic.QuicChannelBootstrap;
import io.netty.handler.codec.quic.QuicChannelOption;
import io.netty.handler.codec.quic.QuicClientCodecBuilder;
import io.netty.handler.codec.quic.QuicCodecBuilder;
import io.netty.handler.codec.quic.QuicSslContext;
import io.netty.handler.logging.ByteBufFormat;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import io.vertx.core.Completable;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.ThreadingModel;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.PromiseInternal;
import io.vertx.core.internal.VertxInternal;
import io.vertx.core.internal.logging.Logger;
import io.vertx.core.internal.logging.LoggerFactory;
import io.vertx.core.internal.resolver.NameResolver;
import io.vertx.core.internal.tls.ClientSslContextManager;
import io.vertx.core.internal.tls.ClientSslContextProvider;
import io.vertx.core.net.*;
import io.vertx.core.net.impl.ConnectRetry;
import io.vertx.core.spi.metrics.Metrics;
import io.vertx.core.spi.metrics.TransportMetrics;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class QuicClientImpl extends QuicEndpointImpl implements QuicClient {

  private static final Logger log = LoggerFactory.getLogger(QuicClientImpl.class);
  public static final QuicConnectOptions DEFAULT_CONNECT_OPTIONS = new QuicConnectOptions();
  private static final AttributeKey<ClientSslContextProvider> SSL_CONTEXT_PROVIDER_KEY = AttributeKey.newInstance(ClientSslContextProvider.class.getName());
  private static final AttributeKey<HostAndPort> SSL_PEER_KEY = AttributeKey.newInstance(HostAndPort.class.getName());
  private static final AttributeKey<List<String>> APPLICATION_PROTOCOLS_KEY = AttributeKey.newInstance("io.vertx.net.quic.client.application_protocols");

  public static QuicClient create(VertxInternal vertx, QuicClientConfig config, ClientSSLOptions sslOptions) {
    return new CleanableQuicClient(vertx, new QuicClientConfig(config), sslOptions);
  }

  private final QuicClientConfig config;
  private final ClientSSLOptions sslOptions;
  private TransportMetrics<?> metrics;
  private Future<SocketAddress> clientFuture;
  private volatile Channel channel;

  public QuicClientImpl(VertxInternal vertx, QuicClientConfig config, String protocol, ClientSSLOptions sslOptions) {
    super(vertx, config, protocol);
    this.config = config;
    this.sslOptions = sslOptions;
  }

  @Override
  protected void handleBind(Channel channel, TransportMetrics<?> metrics) {
    super.handleBind(channel, metrics);
    this.metrics = metrics;
    this.channel = channel;
  }

  @Override
  ClientSslContextManager sslContextManager(BoringSslEngineOptions engine) {
    return new ClientSslContextManager(engine);
  }

  @Override
  protected Future<QuicCodecBuilder<?>> codecBuilder(ContextInternal context, TransportMetrics<?> metrics) throws Exception {
    return context.succeededFuture(new QuicClientCodecBuilder()
      .sslEngineProvider(q -> {
        ClientSslContextProvider sslContextProvider = q.attr(SSL_CONTEXT_PROVIDER_KEY).get();
        Attribute<List<String>> applicationProtocols = q.attr(APPLICATION_PROTOCOLS_KEY);
        QuicSslContext sslContext = (QuicSslContext) sslContextProvider.createClientContext(applicationProtocols.get());
        Attribute<HostAndPort> peerAttr = q.attr(SSL_PEER_KEY);
        HostAndPort peer = peerAttr.get();
        return sslContext.newEngine(q.alloc(), peer.host(), peer.port());
      }));
  }

  @Override
  public Future<QuicConnection> connect(SocketAddress address, QuicConnectOptions connectOptions) {
    ContextInternal context = vertx.getOrCreateContext();
    ClientSSLOptions sslOptions = connectOptions.getSslOptions();
    if (sslOptions == null) {
      sslOptions = this.sslOptions;
    } else {
      sslOptions = sslOptions.copy();
    }
    if (sslOptions == null) {
      return context.failedFuture("Missing client SSL options");
    }
    List<String> applicationProtocols = sslOptions.getApplicationLayerProtocols();
    if (applicationProtocols == null || applicationProtocols.isEmpty()) {
      return context.failedFuture(new IllegalArgumentException("Application protocols must be set on client SSL options"));
    }
    Future<ClientSslContextProvider> fut = ((ClientSslContextManager)manager).resolveSslContextProvider(sslOptions, context);
    return fut.compose(sslContextProvider -> {
      Duration connectTimeout = connectOptions.getTimeout();
      if (connectTimeout == null) {
        connectTimeout = config.getConnectTimeout();
      }
      QLogConfig qlogConfig = connectOptions.getQLogConfig();
      if (qlogConfig == null) {
        qlogConfig = config.getQLogConfig();
      }
      return connect(address, qlogConfig, context, connectTimeout, applicationProtocols, sslContextProvider);
    });
  }

  private Future<QuicConnection> connect(SocketAddress remoteAddress,
                                         QLogConfig qLogConfig,
                                         ContextInternal context,
                                         Duration connectTimeout,
                                         List<String> applicationProtocols,
                                         ClientSslContextProvider sslContextProvider) {
    NameResolver resolver = vertx.nameResolver();
    Future<java.net.SocketAddress> f = resolver.resolve(remoteAddress);
    return f.compose(res -> connect(remoteAddress, res, qLogConfig, context, connectTimeout,
      applicationProtocols, sslContextProvider));
  }

  private Future<QuicConnection> connect(SocketAddress remoteAddress,
                                         java.net.SocketAddress resolvedAddress,
                                         QLogConfig qLogConfig,
                                         ContextInternal context,
                                         Duration connectTimeout,
                                         List<String> applicationProtocols,
                                         ClientSslContextProvider sslContextProvider) {
    Channel ch = channel;
    if (ch != null) {
      return connect(ch, remoteAddress, resolvedAddress, qLogConfig, context, connectTimeout,
        applicationProtocols, sslContextProvider);
    }
    Future<SocketAddress> cf;
    synchronized (this) {
      cf = clientFuture;
      if (cf == null) {
        SocketAddress bindAddress = config.getLocalAddress();
        if (bindAddress == null) {
          bindAddress = SocketAddress.inetSocketAddress(0, "0.0.0.0");
        }
        cf = bind(bindAddress);
        clientFuture = cf;
      }
    }
    return cf
      .compose(port -> connect(channel, remoteAddress, resolvedAddress, qLogConfig, context,
        connectTimeout, applicationProtocols, sslContextProvider));
  }


  private Future<QuicConnection> connect(Channel ch,
                                         SocketAddress remoteAddress,
                                         java.net.SocketAddress resolvedAddress,
                                         QLogConfig qLogConfig,
                                         ContextInternal context,
                                         Duration connectTimeout,
                                         List<String> applicationProtocols,
                                         ClientSslContextProvider sslContextProvider) {
    ContextInternal connectionContext;
    if (context.threadingModel() == ThreadingModel.EVENT_LOOP && context.nettyEventLoop() == ch.eventLoop()) {
      connectionContext = context;
    } else {
      connectionContext = vertx.contextBuilder()
        .withEventLoop(ch.eventLoop())
        .withClassLoader(context.classLoader())
        .build();
    }
    Supplier<Future<QuicConnection>> connect = () -> {
      PromiseInternal<QuicConnection> promise = context.promise();
      connect_(ch, remoteAddress, resolvedAddress, qLogConfig, connectionContext, promise, connectTimeout, applicationProtocols, sslContextProvider);
      return promise.future();
    };
    int reconnectAttempts = config.getReconnectAttempts();
    if (reconnectAttempts == 0) {
      return connect.get();
    } else {
      PromiseInternal<QuicConnection> res = context.promise();
      ConnectRetry.connectWithRetries(log, connect, context, res, config.getReconnectInterval(), reconnectAttempts);
      return res.future();
    }
  }

  private void connect_(Channel ch,
                        SocketAddress remoteAddress,
                        java.net.SocketAddress resolvedAddress,
                        QLogConfig qLogConfig,
                        ContextInternal connectionContext,
                        Promise<QuicConnection> promise,
                        Duration connectTimeout,
                        List<String> applicationProtocols,
                        ClientSslContextProvider sslContextProvider) {
    TransportMetrics<?> metrics = this.metrics;
    QuicChannelBootstrap bootstrap = QuicChannel.newBootstrap(ch)
      .attr(SSL_CONTEXT_PROVIDER_KEY, sslContextProvider)
      .attr(APPLICATION_PROTOCOLS_KEY, applicationProtocols)
      .handler(new ChannelInitializer<>() {
        @Override
        protected void initChannel(Channel ch) {
          connectionGroup.add(ch);
          LogConfig logConfig = config.getLogConfig();
          ByteBufFormat activityLogging = logConfig != null && logConfig.isEnabled()? logConfig.getDataFormat() : null;
          Completable<QuicConnection> adapter = (result, failure) -> {
            if (failure == null) {
              promise.tryComplete(result);
            }
          };
          QuicConnectionHandler handler = new QuicConnectionHandler(connectionContext, metrics, config.getIdleTimeout(),
            config.getReadIdleTimeout(), config.getWriteIdleTimeout(), activityLogging, config.getMaxStreamBidiRequests(),
            config.getMaxStreamUniRequests(), remoteAddress, false, adapter);
          ch.pipeline().addLast("handler", handler);
        }
      })
      .remoteAddress(resolvedAddress);
    bootstrap.attr(SSL_PEER_KEY, HostAndPort.create(remoteAddress.host(), remoteAddress.port()));
    if (qLogConfig != null) {
      bootstrap.option(QuicChannelOption.QLOG, new QLogConfiguration(qLogConfig.getPath(), qLogConfig.getTitle(), qLogConfig.getDescription()));
    }
    bootstrap.option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int)connectTimeout.toMillis());
    io.netty.util.concurrent.Future<QuicChannel> res = bootstrap
      .connect();
    res.addListener(future -> {
      if (!future.isSuccess()) {
        promise.tryFail(future.cause());
      }
    });
  }

  @Override
  public Metrics getMetrics() {
    return metrics;
  }

}
