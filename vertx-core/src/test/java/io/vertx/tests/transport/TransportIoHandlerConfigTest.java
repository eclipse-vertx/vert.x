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
package io.vertx.tests.transport;

import io.netty.channel.uring.IoUringIoHandlerConfig;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.impl.transports.EpollTransport;
import io.vertx.core.impl.transports.IoUringTransport;
import io.vertx.core.impl.transports.KQueueTransport;
import io.vertx.core.internal.VertxBootstrap;
import io.vertx.core.internal.VertxInternal;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetServer;
import io.vertx.core.spi.transport.Transport;
import io.vertx.test.core.TestUtils;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Check native transports can be configured with custom Netty I/O handler settings through {@link VertxBootstrap}.
 */
public class TransportIoHandlerConfigTest {

  private static final int NUM_CONNECTIONS = 16;

  @Test
  public void testEpollMaxEventsValidation() {
    assumeTrue(io.vertx.core.transport.Transport.EPOLL != null);
    assertEquals(0, new EpollTransport().maxEvents());
    assertEquals(4, new EpollTransport(4).maxEvents());
    assertThrows(IllegalArgumentException.class, () -> new EpollTransport(-1));
  }

  @Test
  public void testKQueueMaxEventsValidation() {
    assumeTrue(io.vertx.core.transport.Transport.KQUEUE != null);
    assertEquals(0, new KQueueTransport().maxEvents());
    assertEquals(4, new KQueueTransport(4).maxEvents());
    assertThrows(IllegalArgumentException.class, () -> new KQueueTransport(-1));
  }

  @Test
  public void testIoUringConfigValidation() {
    assumeTrue(io.vertx.core.transport.Transport.IO_URING != null);
    assertNull(new IoUringTransport().config());
    IoUringIoHandlerConfig config = new IoUringIoHandlerConfig();
    assertSame(config, new IoUringTransport(config).config());
    assertThrows(NullPointerException.class, () -> new IoUringTransport(null));
  }

  @Test
  public void testEpollMaxEvents() throws Exception {
    assumeAvailable(io.vertx.core.transport.Transport.EPOLL);
    // Fewer events than sockets, ready events are returned by successive epoll_wait calls
    testEcho(new EpollTransport(4));
  }

  @Test
  public void testKQueueMaxEvents() throws Exception {
    assumeAvailable(io.vertx.core.transport.Transport.KQUEUE);
    // Unlike epoll, kevent also reports change list errors in the event list, keep room for them
    testEcho(new KQueueTransport(256));
  }

  @Test
  public void testIoUringConfig() throws Exception {
    assumeAvailable(io.vertx.core.transport.Transport.IO_URING);
    IoUringIoHandlerConfig config = new IoUringIoHandlerConfig()
      .setRingSize(16)
      .setCqSize(64);
    testEcho(new IoUringTransport(config));
  }

  private static void assumeAvailable(io.vertx.core.transport.Transport transport) {
    assumeTrue(transport != null && transport.available());
  }

  private void testEcho(Transport transport) throws Exception {
    Vertx vertx = VertxBootstrap.create().transport(transport).init().vertx();
    try {
      assertSame(transport, ((VertxInternal) vertx).transport());
      NetServer server = vertx
        .createNetServer()
        .connectHandler(so -> so.handler(so::write));
      server.listen(0, "localhost").await();
      NetClient client = vertx.createNetClient();
      List<Future<Buffer>> echoes = new ArrayList<>();
      for (int i = 0; i < NUM_CONNECTIONS; i++) {
        Buffer expected = TestUtils.randomBuffer(1024);
        echoes.add(client.connect(server.actualPort(), "localhost").compose(so -> {
          Promise<Buffer> promise = Promise.promise();
          Buffer received = Buffer.buffer();
          so.handler(buff -> {
            received.appendBuffer(buff);
            if (received.length() == expected.length()) {
              promise.complete(received);
            }
          });
          so.write(expected);
          return promise.future().andThen(ar -> so.close()).map(buff -> {
            assertEquals(expected, buff);
            return buff;
          });
        }));
      }
      Future.all(echoes).await(20, TimeUnit.SECONDS);
    } finally {
      vertx.close().await();
    }
  }
}
