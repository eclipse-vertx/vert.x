package io.vertx.core.http.impl.http2.codec;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpClientUpgradeHandler;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.Http2Settings;
import io.vertx.core.http.impl.http1.Http1ClientConnection;
import io.vertx.core.http.impl.tcp.BufferingHttpClientUpgradeHandler;
import io.vertx.core.http.impl.tcp.Http2UpgradeClientConnection;
import io.vertx.core.http.impl.HttpClientConnection;
import io.vertx.core.http.impl.HttpClientStream;
import io.vertx.core.http.impl.HttpRequestHead;
import io.vertx.core.http.impl.HttpResponseHead;
import io.vertx.core.http.impl.tcp.VertxHttp2ClientUpgradeCodec;
import io.vertx.core.http.impl.http2.Http2ClientChannelInitializer;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.PromiseInternal;
import io.vertx.core.net.HostAndPort;
import io.vertx.core.spi.metrics.ClientMetrics;
import io.vertx.core.spi.metrics.TransportMetrics;
import io.vertx.core.tracing.TracingPolicy;

import java.time.Duration;

public class Http2CodecClientChannelInitializer implements Http2ClientChannelInitializer {

  private final Http2Settings initialSettings;
  private final TracingPolicy tracingPolicy;
  private final boolean useDecompression;
  private final boolean logActivity;
  private final int multiplexingLimit;
  private final Duration keepAliveTimeout;
  private final int upgradeMaxContentLength;

  public Http2CodecClientChannelInitializer(Http2Settings initialSettings, TracingPolicy tracingPolicy, boolean useDecompression,
                                            boolean logActivity, int multiplexingLimit, Duration keepAliveTimeout, int maxUpgradeContentLength) {
    this.tracingPolicy = tracingPolicy;
    this.useDecompression = useDecompression;
    this.logActivity = logActivity;
    this.initialSettings = initialSettings;
    this.multiplexingLimit = multiplexingLimit;
    this.keepAliveTimeout = keepAliveTimeout;
    this.upgradeMaxContentLength = maxUpgradeContentLength;
  }

  @Override
  public Http2UpgradeClientConnection.Http2ChannelUpgrade channelUpgrade(Http1ClientConnection conn, ClientMetrics<?, ?, ?> clientMetrics) {
    return new CodecChannelUpgrade(conn.metrics(), clientMetrics, conn.metric(), tracingPolicy, useDecompression, logActivity, multiplexingLimit, keepAliveTimeout);
  }

  @Override
  public void http2Connected(ContextInternal context, HostAndPort authority, TransportMetrics<?> transportMetrics, Object metric, Channel ch,
                             ClientMetrics<?, ?, ?> clientMetrics, PromiseInternal<HttpClientConnection> promise) {
    VertxHttp2ConnectionHandler<Http2ClientConnectionImpl> clientHandler;
    try {
      clientHandler = Http2ClientConnectionImpl.createHttp2ConnectionHandler(initialSettings, tracingPolicy,
        useDecompression, logActivity, multiplexingLimit, keepAliveTimeout, transportMetrics,
        clientMetrics, context, metric, authority);
      ch.pipeline().addLast("handler", clientHandler);
      ch.flush();
    } catch (Exception e) {
      connectFailed(ch, e, promise);
      return;
    }
    clientHandler.connectFuture().addListener(promise);
  }

  private void connectFailed(Channel ch, Throwable t, Promise<HttpClientConnection> future) {
    if (ch != null) {
      try {
        ch.close();
      } catch (Exception ignore) {
      }
    }
    future.tryFail(t);
  }

  public class CodecChannelUpgrade implements Http2UpgradeClientConnection.Http2ChannelUpgrade {

    private final TransportMetrics<?> transportMetrics;
    private final ClientMetrics clientMetrics;
//    private final Http2ClientConfig config;
    private final TracingPolicy tracingPolicy;
    private final boolean useDecompression;
    private final boolean logActivity;
    private final int multiplexingLimit;
    private final Duration keepAliveTimeout;
    private final Object connectionMetric;

    public CodecChannelUpgrade(TransportMetrics<?> transportMetrics,
                               ClientMetrics clientMetrics,
                               Object connectionMetric,
                               TracingPolicy tracingPolicy,
                               boolean useDecompression,
                               boolean logActivity,
                               int multiplexingLimit,
                               Duration keepAliveTimeout) {
      this.clientMetrics = clientMetrics;
      this.multiplexingLimit = multiplexingLimit;
      this.keepAliveTimeout = keepAliveTimeout;
      this.tracingPolicy = tracingPolicy;
      this.useDecompression = useDecompression;
      this.logActivity = logActivity;
      this.transportMetrics = transportMetrics;
      this.connectionMetric = connectionMetric;
    }

    public void upgrade(HttpClientStream upgradingStream, HttpRequestHead request,
                        Buffer content,
                        boolean end,
                        Channel channel,
                        ClientMetrics<?, ?, ?> clientMetrics, Http2UpgradeClientConnection.UpgradeResult result) {
      ChannelPipeline pipeline = channel.pipeline();
      HttpClientCodec httpCodec = pipeline.get(HttpClientCodec.class);

      class UpgradeRequestHandler extends ChannelInboundHandlerAdapter {
        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
          super.userEventTriggered(ctx, evt);
          ChannelPipeline pipeline = ctx.pipeline();
          if (evt instanceof HttpClientUpgradeHandler.UpgradeEvent) {
            switch ((HttpClientUpgradeHandler.UpgradeEvent)evt) {
              case UPGRADE_SUCCESSFUL:
                // Remove Http1xClientConnection handler
                pipeline.remove("handler");
                // Remove this handler
                // Upgrade handler will remove itself and remove the HttpClientCodec
                pipeline.remove(this);
                break;
              case UPGRADE_REJECTED:
                // Remove this handler
                pipeline.remove(this);
                result.upgradeRejected();
                break;
            }
          }
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
          if (msg instanceof HttpResponseHead) {
            pipeline.remove(this);
            HttpResponseHead resp = (HttpResponseHead) msg;
            if (resp.statusCode != HttpResponseStatus.SWITCHING_PROTOCOLS.code()) {
              // Insert the close headers to let the HTTP/1 stream close the connection
              resp.headers.set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
            }
          }
          super.channelRead(ctx, msg);
        }
      }

      VertxHttp2ClientUpgradeCodec upgradeCodec = new VertxHttp2ClientUpgradeCodec(initialSettings) {
        @Override
        public void upgradeTo(ChannelHandlerContext ctx, FullHttpResponse upgradeResponse) throws Exception {

          // Now we need to upgrade this to an HTTP2
          VertxHttp2ConnectionHandler<Http2ClientConnectionImpl> handler = Http2ClientConnectionImpl.createHttp2ConnectionHandler(
            initialSettings,
            tracingPolicy,
            useDecompression,
            logActivity,
            multiplexingLimit,
            keepAliveTimeout,
            CodecChannelUpgrade.this.transportMetrics,
            CodecChannelUpgrade.this.clientMetrics,
            upgradingStream.context(),
            connectionMetric,
            request.authority
          );
          channel.pipeline().addLast(handler);
          handler.connectFuture().addListener(future -> {
            if (!future.isSuccess()) {
              // Handle me
              // log.error(future.cause().getMessage(), future.cause());
            } else {
              Http2ClientConnectionImpl connection = (Http2ClientConnectionImpl) future.getNow();
              HttpClientStream upgradedStream;
              try {
                upgradedStream = connection.upgradeStream(upgradingStream.metric(), upgradingStream.trace(), upgradingStream.context());
                result.upgradeAccepted(connection, upgradedStream);
              } catch (Exception e) {
                result.upgradeFailure(e);
              }
            }
          });
          handler.clientUpgrade(ctx);
        }
      };
      HttpClientUpgradeHandler upgradeHandler = new BufferingHttpClientUpgradeHandler(httpCodec, upgradeCodec, upgradeMaxContentLength);
      pipeline.addAfter("codec", null, new UpgradeRequestHandler());
      pipeline.addAfter("codec", null, upgradeHandler);
    }
  }
}
