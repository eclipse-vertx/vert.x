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
package io.vertx.core.http.impl;

import io.vertx.core.MultiMap;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class HttpResponseHead {

  public final int statusCode;
  public final String statusMessage;
  public final MultiMap headers;

  public HttpResponseHead(int statusCode, String statusMessage, MultiMap headers) {
    this.statusCode = statusCode;
    this.statusMessage = statusMessage;
    this.headers = headers;
  }

  /**
   * @return whether this is the head of an interim response (1xx, except 101 which switches protocols): such a head
   *         carries no content and is followed by another head, eventually the head of the final response
   */
  public boolean isInterim() {
    return isInterim(statusCode);
  }

  /**
   * @return whether {@code statusCode} is the status code of an interim response
   */
  public static boolean isInterim(int statusCode) {
    return statusCode >= 100 && statusCode < 200 && statusCode != 101;
  }

  public int statusCode() {
    return statusCode;
  }

  public MultiMap headers() {
    return headers;
  }
}
