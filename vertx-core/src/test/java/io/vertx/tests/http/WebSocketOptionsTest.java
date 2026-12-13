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

package io.vertx.tests.http;

import io.vertx.core.http.WebSocketClientOptions;
import io.vertx.core.http.WebSocketConnectOptions;
import io.vertx.core.json.JsonObject;
import org.junit.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class WebSocketOptionsTest {

  @Test
  public void testClientHandshakeTimeoutDefaults() {
    WebSocketClientOptions options = new WebSocketClientOptions();
    assertEquals(WebSocketClientOptions.DEFAULT_HANDSHAKE_TIMEOUT, options.getHandshakeTimeout());
    assertEquals(WebSocketClientOptions.DEFAULT_HANDSHAKE_TIMEOUT_TIME_UNIT, options.getHandshakeTimeoutUnit());
    assertEquals(0L, options.getHandshakeTimeout());
    assertEquals(TimeUnit.SECONDS, options.getHandshakeTimeoutUnit());
  }

  @Test
  public void testClientHandshakeTimeoutValidation() {
    WebSocketClientOptions options = new WebSocketClientOptions();
    assertThrows(IllegalArgumentException.class, () -> options.setHandshakeTimeout(-1));
    assertThrows(NullPointerException.class, () -> options.setHandshakeTimeoutUnit(null));
  }

  @Test
  public void testClientHandshakeTimeoutCopy() {
    WebSocketClientOptions options = new WebSocketClientOptions()
      .setHandshakeTimeout(500)
      .setHandshakeTimeoutUnit(TimeUnit.MILLISECONDS);
    WebSocketClientOptions copy = new WebSocketClientOptions(options);
    assertEquals(500L, copy.getHandshakeTimeout());
    assertEquals(TimeUnit.MILLISECONDS, copy.getHandshakeTimeoutUnit());
  }

  @Test
  public void testClientHandshakeTimeoutJson() {
    WebSocketClientOptions options = new WebSocketClientOptions()
      .setHandshakeTimeout(500)
      .setHandshakeTimeoutUnit(TimeUnit.MILLISECONDS);
    JsonObject json = options.toJson();
    assertEquals(500L, (long) json.getLong("handshakeTimeout"));
    assertEquals("MILLISECONDS", json.getString("handshakeTimeoutUnit"));
    WebSocketClientOptions copy = new WebSocketClientOptions(json);
    assertEquals(500L, copy.getHandshakeTimeout());
    assertEquals(TimeUnit.MILLISECONDS, copy.getHandshakeTimeoutUnit());
  }

  @Test
  public void testConnectHandshakeTimeout() {
    WebSocketConnectOptions options = new WebSocketConnectOptions();
    assertEquals(WebSocketConnectOptions.DEFAULT_TIMEOUT, options.getHandshakeTimeout());
    options.setHandshakeTimeout(500);
    assertEquals(500L, options.getHandshakeTimeout());
    assertEquals(500L, options.getTimeout());
    options.setTimeout(1000);
    assertEquals(1000L, options.getHandshakeTimeout());
    assertEquals(1000L, new WebSocketConnectOptions(options).getHandshakeTimeout());
  }
}
