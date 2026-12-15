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
package io.vertx.core.http.impl;

import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpVersion;

import java.util.List;

/**
 * The head of an interim response received by an HTTP client request.
 */
class HttpClientInterimResponse implements io.vertx.core.http.HttpResponseHead {

  private final HttpVersion version;
  private final HttpResponseHead head;

  HttpClientInterimResponse(HttpVersion version, HttpResponseHead head) {
    this.version = version;
    this.head = head;
  }

  @Override
  public HttpVersion version() {
    return version;
  }

  @Override
  public int statusCode() {
    return head.statusCode;
  }

  @Override
  public String statusMessage() {
    return head.statusMessage;
  }

  @Override
  public MultiMap headers() {
    return head.headers;
  }

  @Override
  public String getHeader(String headerName) {
    return head.headers.get(headerName);
  }

  @Override
  public String getHeader(CharSequence headerName) {
    return head.headers.get(headerName);
  }

  @Override
  public List<String> cookies() {
    return head.headers.getAll(HttpHeaders.SET_COOKIE);
  }
}
