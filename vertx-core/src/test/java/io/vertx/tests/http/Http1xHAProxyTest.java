/*
 * Copyright (c) 2011-2019 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */

package io.vertx.tests.http;

import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.net.SocketAddress;
import io.vertx.test.core.Checkpoint;
import io.vertx.test.proxy.HAProxy;
import org.junit.Test;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class Http1xHAProxyTest extends HAProxyTest {

  @Test
  public void testHAProxyProtocolWebSocket(Checkpoint checkpoint) throws Exception {
    SocketAddress remote = SocketAddress.inetSocketAddress(56324, "192.168.0.1");
    SocketAddress local = SocketAddress.inetSocketAddress(443, "192.168.0.11");
    Buffer header = HAProxy.createVersion1TCP4ProtocolHeader(remote, local);

    HAProxy proxy = new HAProxy(testAddress, header);
    proxy.start(vertx);

    try {
      server = vertx.createHttpServer(createBaseServerOptions()
          .setUseProxyProtocol(true))
        .webSocketHandshakeHandler(handshake -> {
          // Read the addresses from the HTTP connection before the WebSocket connection replaces it
          SocketAddress handshakeRemote = handshake.remoteAddress();
          SocketAddress handshakeLocal = handshake.localAddress();
          handshake.accept()
            .map(ws -> {
              assertAddresses(remote, handshakeRemote);
              assertAddresses(local, handshakeLocal);
              assertAddresses(remote, ws.remoteAddress());
              assertAddresses(local, ws.localAddress());
              return ws;
            })
            .onComplete(checkpoint);
        });
      startServer(testAddress);

      WebSocketClient client = vertx.createWebSocketClient();
      client.connect(proxy.getPort(), proxy.getHost(), "/").await();
      checkpoint.awaitSuccess();
    } finally {
      proxy.stop();
    }
  }
}
