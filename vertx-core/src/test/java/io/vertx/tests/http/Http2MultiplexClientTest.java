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

import io.vertx.core.Future;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpClientResponse;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.PoolOptions;
import io.vertx.core.http.impl.HttpClientConnection;
import io.vertx.test.core.AsyncTestBase;
import org.junit.Assert;
import org.junit.Ignore;
import org.junit.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

public class Http2MultiplexClientTest extends Http2ClientTest {

  @Override
  protected HttpClientOptions createBaseClientOptions() {
    return super.createBaseClientOptions().setHttp2MultiplexImplementation(true);
  }

  @Test
  @Ignore
  @Override
  public void testStreamPriority() throws Exception {
    super.testStreamPriority();
  }

  @Test
  @Ignore
  @Override
  public void testStreamPriorityBeforeRequestIsSent() throws Exception {
    super.testStreamPriorityBeforeRequestIsSent();
  }

  @Test
  @Ignore
  @Override
  public void testStreamPriorityChange() throws Exception {
    super.testStreamPriorityChange();
  }

  @Test
  @Ignore
  @Override
  public void testClientStreamPriorityNoChange() throws Exception {
    super.testClientStreamPriorityNoChange();
  }

  @Test
  @Ignore
  @Override
  public void testServerStreamPriorityNoChange() throws Exception {
    super.testServerStreamPriorityNoChange();
  }

  @Test
  @Ignore
  @Override
  public void testPushPromise() throws Exception {
    super.testPushPromise();
  }

  @Test
  @Ignore
  @Override
  public void testResetActivePushPromise() throws Exception {
    super.testResetActivePushPromise();
  }

  @Test
  @Ignore
  @Override
  public void testResetPushPromiseNoHandler() throws Exception {
    super.testResetPushPromiseNoHandler();
  }

  @Test
  @Ignore
  @Override
  public void testResetPendingPushPromise() throws Exception {
    super.testResetPendingPushPromise();
  }

  @Test
  @Ignore
  @Override
  public void testConnectionDecodeError() throws Exception {
    super.testConnectionDecodeError();
  }

  @Test
  @Ignore
  @Override
  public void testStreamError() throws Exception {
    super.testStreamError();
  }

  @Test
  public void testPoolWithMultipleConnections() throws Exception {
    List<HttpServerRequest> heldRequests = new CopyOnWriteArrayList<>();
    server.requestHandler(req -> {
      if (heldRequests.size() < 2) {
        heldRequests.add(req);
      } else {
        req.response().end();
      }
    });
    startServer();
    client.close();
    Set<HttpConnection> clientConnections = Collections.synchronizedSet(new HashSet<>());
    client = vertx.httpClientBuilder()
      .with(new HttpClientOptions(clientOptions).setHttp2MultiplexingLimit(1))
      .with(new PoolOptions().setHttp2MaxSize(2))
      .withConnectHandler(clientConnections::add)
      .build();
    Future<HttpClientResponse> firstResponse = client.request(requestOptions).compose(req -> req.send());
    AsyncTestBase.assertWaitUntil(() -> clientConnections.size() == 1);
    Future<HttpClientResponse> secondResponse = client.request(requestOptions).compose(req -> req.send());
    AsyncTestBase.assertWaitUntil(() -> heldRequests.size() == 2 && clientConnections.size() == 2);
    heldRequests.forEach(req -> req.response().end());
    firstResponse.compose(HttpClientResponse::end).await();
    secondResponse.compose(HttpClientResponse::end).await();
    for (HttpConnection connection : clientConnections) {
      Assert.assertTrue(((HttpClientConnection) connection).lastResponseReceivedTimestamp() > 0);
    }
    client.request(requestOptions)
      .compose(req -> req.send())
      .compose(HttpClientResponse::end)
      .await();
  }
}
