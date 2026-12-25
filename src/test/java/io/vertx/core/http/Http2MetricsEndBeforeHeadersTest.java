/*
 * Copyright (c) 2011-2026 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package io.vertx.core.http;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http2.AbstractHttp2ConnectionHandlerBuilder;
import io.netty.handler.codec.http2.Http2ConnectionDecoder;
import io.netty.handler.codec.http2.Http2ConnectionEncoder;
import io.netty.handler.codec.http2.Http2ConnectionHandler;
import io.netty.handler.codec.http2.Http2EventAdapter;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2FrameListener;
import io.netty.handler.codec.http2.Http2Headers;
import io.netty.handler.ssl.ApplicationProtocolConfig;
import io.netty.handler.ssl.ApplicationProtocolNames;
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.vertx.core.VertxOptions;
import io.vertx.core.metrics.MetricsOptions;
import io.vertx.core.net.SocketAddress;
import io.vertx.core.spi.VertxMetricsFactory;
import io.vertx.core.spi.metrics.ClientMetrics;
import io.vertx.core.spi.metrics.HttpClientMetrics;
import io.vertx.core.spi.metrics.VertxMetrics;
import io.vertx.core.spi.observability.HttpRequest;
import io.vertx.core.spi.observability.HttpResponse;
import io.vertx.test.fakemetrics.EndpointMetric;
import io.vertx.test.fakemetrics.FakeHttpClientMetrics;
import io.vertx.test.fakemetrics.FakeVertxMetrics;
import io.vertx.test.fakemetrics.HttpClientMetric;
import io.vertx.test.tls.Cert;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

/**
 * Regression test for <a href="https://github.com/eclipse-vertx/vert.x/issues/6022">#6022</a>.
 */
public class Http2MetricsEndBeforeHeadersTest extends Http2TestBase {

  private final StrictMetricsFactory metricsFactory = new StrictMetricsFactory();

  @Override
  protected VertxOptions getOptions() {
    VertxOptions options = super.getOptions();
    options.setMetricsOptions(new MetricsOptions().setEnabled(true).setFactory(metricsFactory));
    return options;
  }

  @Test
  public void testStreamEndsBeforeResponseHeaders() throws Exception {
    ServerBootstrap bootstrap = createH2Server((decoder, encoder) -> new Http2EventAdapter() {
      @Override
      public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int streamDependency, short weight, boolean exclusive, int padding, boolean endStream) throws Http2Exception {
        // Send DATA with END_STREAM before sending any response HEADERS. This makes the client
        // stream reach Http2ClientConnection.Stream.onEnd() with response == null.
        encoder.writeData(ctx, streamId, Unpooled.EMPTY_BUFFER, 0, true, ctx.newPromise());
        ctx.flush();
      }
    });
    ChannelFuture s = bootstrap.bind(DEFAULT_HTTPS_HOST, DEFAULT_HTTPS_PORT).sync();
    try {
      client.request(requestOptions).onComplete(onSuccess(req -> {
        req.exceptionHandler(err -> {
        });
        req.send().onComplete(ar -> {
        });
      }));
      waitUntil(() -> metricsFactory.metrics.failure.get() != null || metricsFactory.metrics.requestResetCalls.get() > 0);
      NullPointerException failure = metricsFactory.metrics.failure.get();
      if (failure != null) {
        throw failure;
      }
      assertEquals(0, metricsFactory.metrics.responseEndCalls.get());
      assertEquals(0, metricsFactory.metrics.responseEndBeforeBegin.get());
      assertEquals(1, metricsFactory.metrics.requestResetCalls.get());
      assertEquals(0, metricsFactory.metrics.endpointMetric.requestCount.get());
    } finally {
      s.channel().close().sync();
    }
  }

  private ServerBootstrap createH2Server(BiFunction<Http2ConnectionDecoder, Http2ConnectionEncoder, Http2FrameListener> handler) {
    ServerBootstrap bootstrap = new ServerBootstrap();
    bootstrap.channel(NioServerSocketChannel.class);
    EventLoopGroup eventLoopGroup = new NioEventLoopGroup();
    eventLoopGroups.add(eventLoopGroup);
    bootstrap.group(eventLoopGroup);
    bootstrap.childHandler(new ChannelInitializer<Channel>() {
      @Override
      protected void initChannel(Channel ch) throws Exception {
        SslContext sslContext = SslContextBuilder
          .forServer(Cert.SERVER_JKS.get().getKeyManagerFactory(vertx))
          .applicationProtocolConfig(new ApplicationProtocolConfig(
            ApplicationProtocolConfig.Protocol.ALPN,
            ApplicationProtocolConfig.SelectorFailureBehavior.NO_ADVERTISE,
            ApplicationProtocolConfig.SelectedListenerFailureBehavior.ACCEPT,
            HttpVersion.HTTP_2.alpnName()))
          .build();
        ch.pipeline().addLast(sslContext.newHandler(ByteBufAllocator.DEFAULT));
        ch.pipeline().addLast(new ApplicationProtocolNegotiationHandler("whatever") {
          @Override
          protected void configurePipeline(ChannelHandlerContext ctx, String protocol) {
            if (ApplicationProtocolNames.HTTP_2.equals(protocol)) {
              ctx.pipeline().addLast("handler", createHttpConnectionHandler(handler));
              return;
            }
            ctx.close();
            throw new IllegalStateException("unknown protocol: " + protocol);
          }
        });
      }
    });
    return bootstrap;
  }

  private Http2ConnectionHandler createHttpConnectionHandler(BiFunction<Http2ConnectionDecoder, Http2ConnectionEncoder, Http2FrameListener> handler) {
    class Handler extends Http2ConnectionHandler {
      Handler(Http2ConnectionDecoder decoder, Http2ConnectionEncoder encoder, io.netty.handler.codec.http2.Http2Settings initialSettings) {
        super(decoder, encoder, initialSettings);
        decoder.frameListener(handler.apply(decoder, encoder));
      }
    }
    class Builder extends AbstractHttp2ConnectionHandlerBuilder<Handler, Builder> {
      @Override
      protected Handler build(Http2ConnectionDecoder decoder, Http2ConnectionEncoder encoder, io.netty.handler.codec.http2.Http2Settings initialSettings) throws Exception {
        return new Handler(decoder, encoder, initialSettings);
      }
      @Override
      public Handler build() {
        return super.build();
      }
    }
    return new Builder().build();
  }

  private static class StrictMetricsFactory implements VertxMetricsFactory {
    volatile StrictHttpClientMetrics metrics;
    @Override
    public VertxMetrics metrics(VertxOptions options) {
      return new FakeVertxMetrics(options.getMetricsOptions()) {
        @Override
        public HttpClientMetrics<?, ?, ?, Void> createHttpClientMetrics(HttpClientOptions options) {
          metrics = new StrictHttpClientMetrics(options.getMetricsName());
          return metrics;
        }
      };
    }
  }

  /**
   * Emulates the vertx-micrometer-metrics 4.x client metrics behavior: {@code responseEnd} reads the
   * response stored by {@code responseBegin} and throws a {@link NullPointerException} when it was never set.
   */
  private static class StrictHttpClientMetrics extends FakeHttpClientMetrics {

    final AtomicInteger responseEndCalls = new AtomicInteger();
    final AtomicInteger responseEndBeforeBegin = new AtomicInteger();
    final AtomicInteger requestResetCalls = new AtomicInteger();
    final AtomicReference<NullPointerException> failure = new AtomicReference<>();
    volatile EndpointMetric endpointMetric;

    StrictHttpClientMetrics(String name) {
      super(name);
    }

    @Override
    public ClientMetrics<HttpClientMetric, Void, HttpRequest, HttpResponse> createEndpointMetrics(SocketAddress remoteAddress, int maxPoolSize) {
      EndpointMetric metric = new EndpointMetric(true) {
        @Override
        public void responseEnd(HttpClientMetric requestMetric, long bytesRead) {
          responseEndCalls.incrementAndGet();
          if (requestMetric.responseBegin.get() == 0) {
            responseEndBeforeBegin.incrementAndGet();
            failure.compareAndSet(null, new NullPointerException("Cannot invoke \"io.vertx.core.spi.observability.HttpResponse.statusCode()\" because \"handler.response\" is null"));
            return;
          }
          super.responseEnd(requestMetric, bytesRead);
        }
        @Override
        public void requestReset(HttpClientMetric requestMetric) {
          super.requestReset(requestMetric);
          requestResetCalls.incrementAndGet();
        }
      };
      endpointMetric = metric;
      return metric;
    }
  }
}
