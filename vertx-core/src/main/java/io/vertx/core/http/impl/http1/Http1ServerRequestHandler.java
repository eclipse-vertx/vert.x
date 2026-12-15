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
package io.vertx.core.http.impl.http1;

import io.vertx.core.Handler;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.ServerWebSocket;
import io.vertx.core.http.ServerWebSocketHandshake;
import io.vertx.core.http.impl.tcp.HttpServerConnectionHandler;
import io.vertx.core.http.impl.websocket.ServerWebSocketHandshaker;

import java.util.Set;

import static io.vertx.core.http.HttpHeaders.CLOSE;
import static io.vertx.core.http.HttpHeaders.CONNECTION;
import static io.vertx.core.http.HttpHeaders.UPGRADE;
import static io.vertx.core.http.HttpHeaders.WEBSOCKET;

/**
 * An {@code Handler<HttpServerRequest>} decorator that handles
 * <ul>
 *   <li>{@code ServerWebSocket} dispatch to a WebSocket handler when necessary.</li>
 *   <li>invalid HTTP version sent by the client</li>
 *   <li>HTTP/2 clear text upgrade requests that have not been upgraded</li>
 * </ul>
 *
 *
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class Http1ServerRequestHandler implements Handler<HttpServerRequest> {

  private static final String H2C = "h2c";

  private final Set<HttpVersion> versions;
  private final HttpServerConnectionHandler handlers;

  public Http1ServerRequestHandler(Set<HttpVersion> versions, HttpServerConnectionHandler handlers) {
    this.versions = versions;
    this.handlers = handlers;
  }

  @Override
  public void handle(HttpServerRequest req) {
    Handler<ServerWebSocket> wsHandler = handlers.webSocketHandler;
    Handler<ServerWebSocketHandshake> wsHandshakeHandler = handlers.webSocketHandshakeHandler;
    Handler<HttpServerRequest> reqHandler = handlers.requestHandler;
    if (versions.contains(HttpVersion.HTTP_2) && !req.isSSL() && req.headers().contains(UPGRADE, H2C, true)) {
      req.response().setStatusCode(400).putHeader(CONNECTION, CLOSE).end();
      req.connection().close();
    } else if (wsHandler != null || wsHandshakeHandler != null) {
      if (req.headers().contains(UPGRADE, WEBSOCKET, true)) {
        // Missing upgrade header + null request handler will be handled when creating the handshake by sending a 400 error
        ((Http1ServerRequest)req).webSocketHandshake().onComplete(ar -> {
          if (ar.succeeded()) {
            ServerWebSocketHandshaker handshake = (ServerWebSocketHandshaker) ar.result();
            if (wsHandshakeHandler == null) {
              handshake.accept();
            } else {
              wsHandshakeHandler.handle(handshake);
            }
            if (wsHandler != null) {
              handshake.onSuccess(wsHandler);
            }
          }
        });
      } else {
        if (reqHandler != null) {
          reqHandler.handle(req);
        } else {
          req.response().setStatusCode(400).end();
        }
      }
    } else if (req.version() == null || !versions.contains(req.version())) {
      // Invalid HTTP version, i.e not HTTP/1.1 or HTTP/1.0
      req.response().setStatusCode(501).end();
      req.connection().close();
    } else {
      reqHandler.handle(req);
    }
  }
}
