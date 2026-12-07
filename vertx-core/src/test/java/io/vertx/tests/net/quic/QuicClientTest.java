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
package io.vertx.tests.net.quic;

import io.netty.channel.ChannelHandlerAdapter;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ConnectTimeoutException;
import io.netty.handler.codec.quic.QuicStreamChannel;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.util.NetUtil;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.VertxException;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.VertxInternal;
import io.vertx.core.internal.net.NetSocketInternal;
import io.vertx.core.internal.net.QuicConnectionInternal;
import io.vertx.core.internal.net.QuicStreamInternal;
import io.vertx.core.net.*;
import io.vertx.test.core.TestUtils;
import io.vertx.test.core.VertxTestBase;
import io.vertx.test.tls.Cert;
import io.vertx.test.tls.Trust;
import org.junit.Ignore;
import org.junit.Assert;
import org.junit.Test;

import javax.net.ssl.SSLHandshakeException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class QuicClientTest extends VertxTestBase {

  public static final ClientSSLOptions SSL_OPTIONS = new ClientSSLOptions()
    .setTrustOptions(Trust.SERVER_JKS.get())
    .setHostnameVerificationAlgorithm("")
    .setApplicationLayerProtocols(List.of("test-protocol"));

  static QuicClientConfig clientOptions() {
    return new QuicClientConfig();
  }

  private QuicServer server;
  private QuicClient client;

  public QuicClientTest() {
    super(ReportMode.FORBIDDEN);
  }

  @Override
  public void setUp() throws Exception {
    super.setUp();
    server = vertx.createQuicServer(QuicServerTest.SSL_OPTIONS);
    client = vertx.createQuicClient(SSL_OPTIONS);
  }

  @Override
  protected void tearDown() throws Exception {
    client.close().await();
    server.close().await();
    super.tearDown();
  }

  @Test
  public void testConnection() {
    AtomicInteger inflight = new AtomicInteger();
    server.connectHandler(conn -> {
      inflight.getAndIncrement();
      conn.closeHandler(v -> {
        inflight.getAndDecrement();
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    assertWaitUntil(() -> inflight.get() == 1);
    connection.close().await();
    assertWaitUntil(() -> inflight.get() == 0);
  }

  @Test
  public void testClientSSLOverride() {
    server.close();
    server = vertx.createQuicServer(new ServerSSLOptions()
      .setKeyCertOptions(Cert.CLIENT_JKS.get()).setApplicationLayerProtocols(List.of("test-protocol")));
    AtomicInteger inflight = new AtomicInteger();
    server.connectHandler(conn -> {
      inflight.getAndIncrement();
      conn.closeHandler(v -> {
        inflight.getAndDecrement();
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    try {
      client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
      Assert.fail();
    } catch (Exception e) {
      Assert.assertSame(SSLHandshakeException.class, e.getClass());
    }
    QuicConnectOptions connectOptions = new QuicConnectOptions().setSslOptions(SSL_OPTIONS.copy().setTrustOptions(Trust.CLIENT_JKS.get()));
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost"), connectOptions).await();
    assertWaitUntil(() -> inflight.get() == 1);
    connection.close().await();
    assertWaitUntil(() -> inflight.get() == 0);
  }

  @Test
  public void testConnectionSpecificSSLOptions() {
    client.close();
    client = vertx.createQuicClient(clientOptions(), null);
    server.connectHandler(conn -> {
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnectOptions connectOptions = new QuicConnectOptions().setSslOptions(SSL_OPTIONS.copy());
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost"), connectOptions).await();
    connection.close().await();
  }

  @Test
  public void testCreateStream() throws Exception {
    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
        stream.handler(buff -> stream.write(buff));
        stream.endHandler(v -> stream.end());
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    QuicStream stream = connection.openStream().await();
    List<Buffer> received = Collections.synchronizedList(new ArrayList<>());
    stream.handler(buff -> received.add(buff));
    CountDownLatch latch = new CountDownLatch(1);
    stream.endHandler(v -> {
      latch.countDown();
    });
    stream.end(Buffer.buffer("ping"));
    TestUtils.awaitLatch(latch);
    Assert.assertEquals(List.of(Buffer.buffer("ping")), received);
  }

  @Test
  public void testServerReset() {

    waitFor(4);
    server = vertx.createQuicServer(QuicServerTest.SSL_OPTIONS);
    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
        stream.handler(buff -> {
          stream.reset(4).onComplete(TestUtils.onSuccess2(v -> complete()));
        });
        stream.endHandler(v -> {
          complete();
        });
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();

    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    QuicStream stream = connection.openStream().await();

    stream.resetHandler(code -> {
      Assert.assertEquals(4L, (long)code);
      complete();
      long now = System.nanoTime();
      stream.closeHandler(v -> {
        // Ending the reset stream closes it, not the connection idle timeout
        Assert.assertTrue(System.nanoTime() - now < TimeUnit.SECONDS.toNanos(1));
        complete();
      });
      stream.end();
    });

    stream.write("ping");

    await();
  }

  @Test
  public void testClientReset() {

    waitFor(2);
    server = vertx.createQuicServer(QuicServerTest.SSL_OPTIONS);
    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
        stream.resetHandler(code -> {
          Assert.assertEquals(10L, (long)code);
          vertx.setTimer(20, id -> {
            stream.end(Buffer.buffer("done"));
          });
        });
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();

    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    QuicStream stream = connection.openStream().await();

    AtomicBoolean isReset = new AtomicBoolean();
    Buffer buffer = Buffer.buffer();
    stream.handler(buff -> {
      if (isReset.compareAndSet(false, true)) {
        stream.reset(0).onComplete(TestUtils.onSuccess2(v -> complete()));
      } else {
        buffer.appendBuffer(buff);
      }
    });
    stream.endHandler(v -> {
      complete();
    });

    stream.write("ping").await();
    stream.reset(10);

    await();
  }

  @Test
  public void testClientResetHandler() {

    waitFor(2);
    server = vertx.createQuicServer(QuicServerTest.SSL_OPTIONS);
    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
        AtomicBoolean isReset = new AtomicBoolean();
        Buffer buffer = Buffer.buffer();
        stream.handler(buff -> {
          if (isReset.compareAndSet(false, true)) {
            stream.reset(0).onComplete(TestUtils.onSuccess2(v -> complete()));
          } else {
            buffer.appendBuffer(buff);
          }
        });
        stream.endHandler(v -> {
          complete();
        });
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();

    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    QuicStream stream = connection.openStream().await();

    stream.exceptionHandler(t -> Assert.fail());
    stream.resetHandler(code -> {
      vertx.setTimer(20, id -> {
        stream.end(Buffer.buffer("done"));
      });
    });

    stream.write("ping");

    await();
  }

  @Test
  public void testShutdownConnection() throws Exception {
    testShutdown(true);
  }

  @Test
  public void testShutdownServer() throws Exception {
    testShutdown(false);
  }

  public void testShutdown(boolean shutdownConnection) throws Exception {

    disableThreadChecks();
    int numStreams = 5;

    AtomicInteger clientEndCount = new AtomicInteger();
    AtomicInteger serverEndCount = new AtomicInteger();

    server = vertx.createQuicServer(QuicServerTest.SSL_OPTIONS);
    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
        stream.endHandler(v -> {
          vertx.setTimer(100, id -> {
            serverEndCount.incrementAndGet();
            stream.end();
          });
        });
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();

    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();

    AtomicInteger shutdownCount = new AtomicInteger();
    for (int i = 0;i < numStreams;i++) {
      QuicStream stream = connection.openStream().await();
      stream.shutdownHandler(v -> {
        shutdownCount.incrementAndGet();
        vertx.setTimer(100, id -> {
          Assert.assertEquals(0, serverEndCount.get());
          clientEndCount.incrementAndGet();
          stream.end();
        });
      });
      stream.write("ping").await();
    }

    Future<Void> res;
    if (shutdownConnection) {
      res = connection.shutdown(Duration.ofSeconds(10));
    } else {
      res = client.shutdown(Duration.ofSeconds(10));
    }
    res.await();
    Assert.assertEquals(numStreams, shutdownCount.get());
    Assert.assertEquals(numStreams, clientEndCount.get());
    Assert.assertEquals(numStreams, serverEndCount.get());
  }

  @Test
  public void testConnectTimeout() {
    QuicConnectOptions options = new QuicConnectOptions().setTimeout(Duration.ofMillis(250));
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    long now = System.currentTimeMillis();
    try {
      client.connect(SocketAddress.inetSocketAddress(1234, TestUtils.NON_ROUTABLE_HOST), options).await();
      Assert.fail();
    } catch (Exception e) {
      Assert.assertEquals(ConnectTimeoutException.class, e.getClass());
      long delta = System.currentTimeMillis() - now;
      Assert.assertTrue(delta >= 250);
      Assert.assertTrue(delta <= 250 * 2);
    }
  }

  @Test
  public void testStreamIdleTimeout() {
    QuicServerConfig options = new QuicServerConfig()
      .setIdleTimeout(Duration.ofMillis(100));
    QuicServer server = vertx.createQuicServer(options, QuicServerTest.SSL_OPTIONS);
    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();

    client.close();
    client = vertx.createQuicClient(clientOptions().setIdleTimeout(Duration.ofMillis(100)), SSL_OPTIONS);
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    QuicStream stream = connection.openStream().await();
    long now = System.currentTimeMillis();
    AtomicInteger idleEvents = new AtomicInteger();
    ((QuicStreamInternal)stream).eventHandler(event -> {
      if (event instanceof IdleStateEvent) {
        idleEvents.incrementAndGet();
      }
    });
    stream.closeHandler(v -> {
      long delta = System.currentTimeMillis() - now;
      Assert.assertTrue(delta >= 100);
      Assert.assertTrue(delta <= 300);
      Assert.assertEquals(1, idleEvents.get());
      testComplete();
    });
    stream.write("ping").await();
    await();
  }

  @Test
  public void testServerNameIndication() throws Exception {
    testServerNameIndication2(Cert.SNI_JKS.get(), "host2.com");
  }

  @Ignore("Not implemented by SSL engine")
  @Test
  public void testServerNameIndicationShortName() throws Exception {
    testServerNameIndication2(Cert.SERVER_JKS.get(), "localhost");
  }

  private void testServerNameIndication2(KeyCertOptions cert, String host) throws Exception {
    server = vertx.createQuicServer(QuicServerTest.SSL_OPTIONS.copy().setKeyCertOptions(cert));
    AtomicReference<String> serverName = new AtomicReference<>();
    server.connectHandler(conn -> {
      serverName.set(conn.indicatedServerName());
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnectOptions connectOptions = new QuicConnectOptions()
      .setSslOptions(new ClientSSLOptions()
        .setTrustAll(true)
        .setHostnameVerificationAlgorithm("")
        .setApplicationLayerProtocols(List.of("test-protocol")));
    SocketAddress connectAddr = SocketAddress.inetSocketAddress(new InetSocketAddress(InetAddress.getByAddress(host, NetUtil.LOCALHOST4.getAddress()), 9999));
    QuicConnection connection = client.connect(connectAddr,
      connectOptions).await();
    connection.close().await();
    Assert.assertEquals(host, serverName.get());
  }

  @Test
  public void testSocketAddressResolution() throws UnknownHostException {
    server.connectHandler(conn -> {
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    String doesNotResolve = TestUtils.randomAlphaString(32);
    SocketAddress addr = SocketAddress.inetSocketAddress(new InetSocketAddress(Inet4Address.getByAddress(doesNotResolve, NetUtil.LOCALHOST4.getAddress()), 9999));
    QuicConnection connection = client.connect(addr).await();
    Assert.assertEquals(doesNotResolve, connection.remoteAddress().hostName());
    connection.close().await();
  }

  @Test
  public void testClientLocalAddress() {
    String expectedAddress = TestUtils.loopbackAddress();
    QuicClientConfig clientOptions = clientOptions().setLocalAddress(SocketAddress.inetSocketAddress(1234, expectedAddress));
    client.close();
    client = vertx.createQuicClient(clientOptions.setIdleTimeout(Duration.ofMillis(100)), SSL_OPTIONS);
    server.connectHandler(connection -> {

    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    Assert.assertEquals(1234, connection.localAddress().port());
  }

  @Test
  public void testInvalidApplicationProtocols() {
    server.connectHandler(connection -> {
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.close();
    client = vertx.createQuicClient(clientOptions());
    for (List<String> applicationProtocols : Arrays.<List<String>>asList(null, List.of())) {
      try {
        client.connect(SocketAddress.inetSocketAddress(9999, "localhost"), new QuicConnectOptions()
          .setSslOptions(new ClientSSLOptions().setTrustAll(true).setApplicationLayerProtocols(applicationProtocols))).await();
        Assert.fail();
      } catch (IllegalArgumentException ignore) {
      }
    }
  }

  @Test
  public void testEndHandlerCalledAfterAllEmissions() throws Exception {
    Buffer  buffer = TestUtils.randomBuffer(1024 * 1024);
    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
        stream.endHandler(v -> {
          stream.end(buffer);
        });
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    QuicStream stream = connection.openStream().await();
    AtomicInteger received = new AtomicInteger();
    AtomicInteger ended = new AtomicInteger();
    stream.handler(buf -> {
      received.addAndGet(buf.length());
      Assert.assertEquals(0, ended.get());
      stream.pause();
      vertx.setTimer(50, t -> stream.resume());
    });
    stream.endHandler(v -> {
      Assert.assertEquals(0, ended.getAndIncrement());
    });
    stream.end();
    assertWaitUntil(() -> received.get() == buffer.length());
    assertWaitUntil(() -> ended.get() > 0);
  }

  @Test
  public void testQuicStreamParking() {
    server.close();
    int maxStreams = 100;
    QuicServerConfig config = new QuicServerConfig();
    config.getTransportConfig().setInitialMaxStreamsBidi(maxStreams);
    server = vertx.createQuicServer(config, QuicServerTest.SSL_OPTIONS);
    server.connectHandler(connection -> {
      connection.streamHandler(stream -> {
        stream.endHandler(v -> {
          int delay = 1 + TestUtils.randomPositiveInt() % 10;
          vertx.setTimer(delay, id -> {
            stream.end();
          });
        });
      });
    });
    SocketAddress addr = SocketAddress.inetSocketAddress(9999, "localhost");
    server
      .listen(addr)
      .await();
    client.close();
    int numStreams = 1000;
    client = vertx.createQuicClient(new QuicClientConfig().setMaxStreamBidiRequests(numStreams), SSL_OPTIONS);
    QuicConnection connection = client.connect(addr).await();
    AtomicInteger inflight = new AtomicInteger(numStreams);
    AtomicInteger remaining = new AtomicInteger(numStreams);
    Promise<Void> done = Promise.promise();
    for (int i = 0;i < numStreams;i++) {
      tryOpenStream(inflight, remaining, connection, done);
    }
    done.future().await();
  }

  private void tryOpenStream(AtomicInteger inflight, AtomicInteger remaining, QuicConnection connection, Promise<Void> done) {
    int val = remaining.decrementAndGet();
    if (val >= 0) {
      connection.openStream()
        .onComplete(ar -> {
          if (ar.succeeded()) {
            QuicStream stream = ar.result();
            stream.endHandler(v -> {
              if (inflight.decrementAndGet() == 0) {
                done.tryComplete();
              } else {
                tryOpenStream(inflight, remaining, connection, done);
              }
            });
            stream.end();
          } else {
            done.tryFail(ar.cause());
          }
        });
    }
  }

  @Test
  public void testQuicStreamParkingFailure() throws Exception {
    server.close();
    int maxStreams = 100;
    QuicServerConfig config = new QuicServerConfig();
    config.getTransportConfig().setInitialMaxStreamsBidi(maxStreams);
    server = vertx.createQuicServer(config, QuicServerTest.SSL_OPTIONS);
    AtomicInteger count = new AtomicInteger();
    server.connectHandler(connection -> {
      connection.streamHandler(stream -> {
        if (count.incrementAndGet() == maxStreams) {
          connection.close();
        }
      });
    });
    SocketAddress addr = SocketAddress.inetSocketAddress(9999, "localhost");
    server
      .listen(addr)
      .await();
    QuicConnection connection = client.connect(addr).await();
    CountDownLatch close = new CountDownLatch(1);
    connection.closeHandler(v -> close.countDown());
    int numStreams = 100 + 1;
    List<Future<QuicStream>> futures = new ArrayList<>();
    for (int i = 0;i < numStreams;i++) {
      Future<QuicStream> fut = connection.openStream();
      fut.onComplete(ar -> {
        if (ar.succeeded()) {
          ar.result()
            .end();
        }
      });
      futures.add(fut);
    }
    TestUtils.awaitLatch(close);
    assertWaitUntil(() -> futures.get(maxStreams).isComplete());
    Assert.assertTrue(futures.get(maxStreams).failed());
    Assert.assertTrue(futures.get(maxStreams).cause() == NetSocketInternal.CLOSED_EXCEPTION);
  }

  @Test
  public void testQuicStreamParkingLimit() throws Exception {
    server.close();
    int maxStreams = 100;
    QuicServerConfig config = new QuicServerConfig();
    config.getTransportConfig().setInitialMaxStreamsBidi(maxStreams);
    server = vertx.createQuicServer(config, QuicServerTest.SSL_OPTIONS);
    AtomicInteger count = new AtomicInteger();
    server.connectHandler(connection -> {
      connection.streamHandler(stream -> {
        if (count.incrementAndGet() == maxStreams) {
          connection.close();
        }
      });
    });
    SocketAddress addr = SocketAddress.inetSocketAddress(9999, "localhost");
    server
      .listen(addr)
      .await();
    client.close();
    client = vertx.createQuicClient(new QuicClientConfig().setMaxStreamBidiRequests(0), SSL_OPTIONS);
    QuicConnection connection = client.connect(addr).await();
    int numStreams = 100;
    for (int i = 0;i < numStreams;i++) {
      Future<QuicStream> fut = connection.openStream();
      fut.await();
    }
    Future<QuicStream> fut = connection.openStream();
    try {
      fut.await();
      Assert.fail();
    } catch (VertxException ignore) {
      // Expected
    }
  }

  @Test
  public void testDatagrams() {
    QuicServerConfig serverConfig = new QuicServerConfig();
    serverConfig.getTransportConfig().setDatagramConfig(new QuicDatagramConfig().setEnabled(true));
    server.close();
    server = vertx.createQuicServer(serverConfig, QuicServerTest.SSL_OPTIONS);
    server.connectHandler(conn -> {
      conn.datagramHandler(conn::writeDatagram);
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    client.close();
    QuicClientConfig clientConfig = new QuicClientConfig();
    clientConfig.getTransportConfig().setDatagramConfig(new QuicDatagramConfig().setEnabled(true));
    client = vertx.createQuicClient(clientConfig, SSL_OPTIONS);
    client.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    QuicConnection connection = client.connect(SocketAddress.inetSocketAddress(9999, "localhost")).await();
    int maxLen = connection.maxDatagramLength();
    Assert.assertTrue(connection.maxDatagramLength() > 0);
    Buffer datagram = Buffer.buffer(TestUtils.randomAlphaString(maxLen));
    connection.datagramHandler(dgram -> {
      Assert.assertEquals(datagram.toString(), dgram.toString());
      testComplete();
    });
    try {
      connection.writeDatagram(Buffer.buffer(TestUtils.randomAlphaString(maxLen + 1))).await();
      Assert.fail();
    } catch (java.nio.BufferUnderflowException ignore) {
      // Expected
    }
    connection.writeDatagram(datagram).await();
    await();
  }

  @Test
  public void testInvalidTLSVersion() {
    server.connectHandler(conn -> {
    });
    SocketAddress serverAddr = SocketAddress.inetSocketAddress(9999, "localhost");
    server.bind(serverAddr).await();
    ClientSSLOptions sslOptions = SSL_OPTIONS.copy().setKeyCertOptions(Cert.SNI_JKS.get());
    while (!sslOptions.getEnabledSecureTransportProtocols().isEmpty()) {
      sslOptions.removeEnabledSecureTransportProtocol(sslOptions.getEnabledSecureTransportProtocols().iterator().next());
    }
    sslOptions.addEnabledSecureTransportProtocol("TLSv1.2");
    client.close();
    client = vertx.createQuicClient(sslOptions);
    try {
      client.connect(serverAddr).await();
      Assert.fail();
    } catch (Exception e) {
      Assert.assertTrue(e.getMessage().contains("Only TLSv1.3 supported"));
    }
  }

  @Test
  public void testReconnectAttemptsInfinite() throws Exception {
    reconnectAttempts(-1);
  }

  @Test
  public void testReconnectAttemptsMany() throws Exception {
    reconnectAttempts(100000);
  }

  private void reconnectAttempts(int attempts) throws Exception {
    QuicClientConfig config = new QuicClientConfig()
      .setConnectTimeout(Duration.ofMillis(250))
      .setReconnectAttempts(attempts)
      .setReconnectInterval(Duration.ofMillis(10));

    client.close();
    client = vertx.createQuicClient(config, SSL_OPTIONS);

    //The server delays starting for a a few seconds, but it should still connect
    SocketAddress serverAddr = SocketAddress.inetSocketAddress(9999, "localhost");
    Future<QuicConnection> fut = client.connect(serverAddr);

    // Start the server after a delay
    Thread.sleep(2000);
    Assert.assertFalse(fut.isComplete());

    server.connectHandler(conn -> {
      conn.streamHandler(stream -> {
        stream.handler(stream::write);
        stream.endHandler(v -> stream.end());
      });
    });
    server.bind(SocketAddress.inetSocketAddress(9999, "localhost")).await();

    QuicConnection connection = fut.await();
    QuicStream stream = connection.openStream().await();
    Future<?> end = Future.future(p -> stream.endHandler(v -> p.succeed()));
    stream.end(Buffer.buffer("ping"));
    end.await();
  }

  @Test
  public void testReconnectAttemptsNotEnough() {
    QuicClientConfig config = new QuicClientConfig()
      .setConnectTimeout(Duration.ofMillis(250))
      .setReconnectAttempts(10)
      .setReconnectInterval(Duration.ofMillis(10));

    client.close();
    client = vertx.createQuicClient(config, SSL_OPTIONS);

    SocketAddress serverAddr = SocketAddress.inetSocketAddress(9999, "localhost");
    try {
      client.connect(serverAddr).await();
    } catch (Exception expected) {
      Assert.assertEquals(ConnectTimeoutException.class, expected.getClass());
    }
  }

  /**
   * Binds the client and returns a context bound to another event loop than the QUIC channels of the client.
   */
  private ContextInternal bindClientAndCreateOtherEventLoopContext() {
    ContextInternal bindContext = ((VertxInternal) vertx).createEventLoopContext();
    bindContext.<SocketAddress>future(p -> client.bind(SocketAddress.inetSocketAddress(0, "localhost")).onComplete(p)).await();
    ContextInternal context;
    do {
      context = ((VertxInternal) vertx).createEventLoopContext();
    } while (context.nettyEventLoop() == bindContext.nettyEventLoop());
    return context;
  }

  private static ChannelInitializer<QuicStreamChannel> streamInitializer(Consumer<QuicStreamChannel> consumer, Runnable onInit) {
    return new ChannelInitializer<>() {
      @Override
      protected void initChannel(QuicStreamChannel ch) {
        onInit.run();
        consumer.accept(ch);
      }
    };
  }

  /**
   * Streams are opened on the channel event loop, not on the thread of the connection context.
   */
  @Test
  public void testStreamOpenedOnChannelEventLoop() {
    server.connectHandler(conn -> conn.streamHandler(stream -> stream.end()));
    SocketAddress serverAddress = server.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    ContextInternal context = bindClientAndCreateOtherEventLoopContext();
    QuicConnectionInternal conn = (QuicConnectionInternal) context.<QuicConnection>future(p -> client.connect(serverAddress).onComplete(p)).await();
    // Peer stream limit known, the next stream is not queued
    conn.openStream().await().end().await();
    AtomicBoolean onEventLoop = new AtomicBoolean();
    conn.openStream(context, true, consumer -> {
      // Called synchronously by the thread opening the stream
      onEventLoop.set(conn.channelHandlerContext().executor().inEventLoop());
      return streamInitializer(consumer, () -> {});
    }).await();
    Assert.assertTrue(onEventLoop.get());
  }

  /**
   * A handler added to the connection pipeline when the connection is handed out, is initialized before the first
   * stream is opened.
   *
   * Without a delay on the channel event loop between the connection being handed out and the peer stream limit
   * being known, this test passes even when the issue exists.
   */
  @Test
  public void testStreamOpenedAfterHandlerAdded() {
    server.connectHandler(conn -> conn.streamHandler(stream -> stream.end()));
    SocketAddress serverAddress = server.bind(SocketAddress.inetSocketAddress(0, "localhost")).await();
    ContextInternal context = bindClientAndCreateOtherEventLoopContext();
    AtomicBoolean handlerAdded = new AtomicBoolean();
    AtomicBoolean handlerAddedOnStreamInit = new AtomicBoolean();
    context.<QuicStream>future(p -> client.connect(serverAddress).onSuccess(c -> {
      QuicConnectionInternal conn = (QuicConnectionInternal) c;
      // Like Http3ClientConnection#init: handlerAdded() is scheduled on the channel event loop
      conn.channelHandlerContext().pipeline().addBefore("handler", "test", new ChannelHandlerAdapter() {
        @Override
        public void handlerAdded(ChannelHandlerContext ctx) {
          handlerAdded.set(true);
        }
      });
      conn.openStream(context, true, consumer -> streamInitializer(consumer, () -> handlerAddedOnStreamInit.set(handlerAdded.get()))).onComplete(p);
    })).await();
    Assert.assertTrue(handlerAddedOnStreamInit.get());
  }
}
