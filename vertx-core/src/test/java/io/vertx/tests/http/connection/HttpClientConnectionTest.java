/*
 * Copyright (c) 2011-2021 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package io.vertx.tests.http.connection;

import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.*;
import io.vertx.core.http.impl.AltSvc;
import io.vertx.core.http.impl.Origin;
import io.vertx.core.http.impl.http2.Http2Connection;
import io.vertx.core.internal.buffer.BufferInternal;
import io.vertx.core.internal.http.HttpClientInternal;
import io.vertx.test.http.HttpTestBase;
import io.vertx.test.core.TestUtils;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static io.vertx.test.core.AssertExpectations.that;

public abstract class HttpClientConnectionTest extends HttpTestBase {

  protected HttpClientInternal client;

  public HttpClientConnectionTest() {
    super(ReportMode.FORBIDDEN);
  }

  @Override
  public void setUp() throws Exception {
    super.setUp();
    this.client = (HttpClientInternal) super.client;
  }

  @Test
  public void testGet() throws Exception {
    server.requestHandler(req -> {
      req.response().end("Hello World");
    });
    startServer(testAddress);
    client.connect(new HttpConnectOptions().setServer(testAddress).setHost(requestOptions.getHost()).setPort(requestOptions.getPort()))
      .compose(HttpClientConnection::request)
      .compose(request -> request
        .send()
        .expecting(HttpResponseExpectation.SC_OK)
        .compose(HttpClientResponse::body))
      .onComplete(TestUtils.onSuccess(body -> {
        Assert.assertEquals("Hello World", body.toString());
        testComplete();
      }));
    await();
  }

  @Test
  public void testStreamGet() throws Exception {
    server.requestHandler(req -> {
      req.response().end("Hello World");
    });
    startServer(testAddress);
    HttpConnectOptions connect = new HttpConnectOptions().setServer(testAddress).setHost(requestOptions.getHost()).setPort(requestOptions.getPort());
    client.connect(connect).compose(conn -> conn.request().compose(req -> req
        .send()
        .compose(HttpClientResponse::body)
        .expecting(that(body -> Assert.assertEquals("Hello World", body.toString())))
      ))
      .onComplete(TestUtils.onSuccess(v -> {
        testComplete();
      }));
    await();
  }

  @Test
  public void testConnectionClose() throws Exception {
    waitFor(2);
    server.requestHandler(req -> {
      req.connection().close();
    });
    startServer(testAddress);
    HttpConnectOptions connect = new HttpConnectOptions().setServer(testAddress).setHost(requestOptions.getHost()).setPort(requestOptions.getPort());
    client.connect(connect).onComplete(TestUtils.onSuccess(conn -> {
      conn.closeHandler(v -> {
        complete();
      });
      conn.request()
        .compose(req -> req
          .send()
          .compose(HttpClientResponse::body))
        .onComplete(TestUtils.onFailure(err -> complete()));
    }));
    await();
  }

  @Test
  public void testConnectionCloseFailsQueuedRequests() throws Exception {
    server.requestHandler(req -> {
      req.connection().close();
    });
    startServer(testAddress);
    HttpConnectOptions connect = new HttpConnectOptions().setServer(testAddress).setHost(requestOptions.getHost()).setPort(requestOptions.getPort());
    HttpClientConnection conn = client.connect(connect).await();
    int num = (int) conn.maxActiveStreams() + 2;
    waitFor(num);
    for (int i = 0;i < num;i++) {
      conn.request()
        .compose(req -> req
          .send()
          .compose(HttpClientResponse::body))
        .onComplete(TestUtils.onFailure(err -> complete()));
    }
    await();
  }

  @Test
  public void testIdleTimeoutCancelledOnStreamClose() throws Exception {
    server.requestHandler(req -> {
      req.connection().close();
    });
    startServer(testAddress);
    HttpConnectOptions connect = new HttpConnectOptions().setServer(testAddress).setHost(requestOptions.getHost()).setPort(requestOptions.getPort());
    HttpClientConnection conn = client.connect(connect).await();
    long idleTimeout = 500;
    HttpClientRequest request = conn.request(new RequestOptions(requestOptions).setIdleTimeout(idleTimeout)).await();
    try {
      request.send().await();
      Assert.fail();
    } catch (Exception expected) {
    }
    Thread.sleep(idleTimeout + 200);
    try {
      request.reset().await();
    } catch (Exception e) {
      Assert.assertNotEquals("Already reset", e.getMessage());
    }
  }

  @Test
  public void testRequestQueuing() throws Exception {
    int num = 1;
    server.requestHandler(req -> {
      req.response().putHeader("id", req.getHeader("id")).end();
    });
    startServer(testAddress);
    List<String> collected = Collections.synchronizedList(new ArrayList<>());
    client.connect(new HttpConnectOptions().setServer(testAddress).setHost(requestOptions.getHost()).setPort(requestOptions.getPort())).onComplete(TestUtils.onSuccess(conn -> {
      final int concurrency = (int) conn.maxActiveStreams();
      for (int i = 0;i < concurrency + num;i++) {
        int val = i;
        conn.request().compose(req -> req
          .putHeader("id", "echo-" + val)
          .send()
          .map(response -> response.getHeader("id")))
          .onComplete(TestUtils.onSuccess(response -> {
            collected.add(response);
            if (val == concurrency + num - 1) {
              List<String> expected = IntStream.range(0, concurrency + num)
                .mapToObj(idx -> "echo-" + idx)
                .collect(Collectors.toList());
              Assert.assertEquals(expected, collected);
              testComplete();
            }
          }));
      }
    }));
    await();
  }

  @Test
  public void testAlternateServiceHandler() throws Exception {
    testAlternateServiceHandler(null);
  }

  void testAlternateServiceHandler(Origin origin) throws Exception {
    String expected = "h2=\"192.168.0.1:443\"; ma=2592000";
    server.requestHandler(request -> {
      HttpServerResponse response = request.response();
      if (request.version() == HttpVersion.HTTP_2) {
        if (origin != null) {
          Http2Connection http2Connection = (Http2Connection)request.connection();
          Buffer ascii = origin.toASCII();
          BufferInternal buffer = BufferInternal.buffer();
          buffer.appendShort((short)ascii.length());
          buffer.appendBuffer(ascii);
          buffer.appendString(expected);
          http2Connection.writeFrame(0, 0xA, 0, buffer.getByteBuf(), null);
        } else {
          Buffer value = Buffer.buffer();
          value.appendShort((short)0);
          value.appendString(expected);
          response.writeCustomFrame(0xA, 0, value);
        }
      } else {
        response.putHeader(HttpHeaders.ALT_SVC, expected);
      }
      response
        .end("Hello World");
    });
    startServer(testAddress);
    HttpClientConnection connection = client.connect(new HttpConnectOptions().setServer(testAddress).setHost(requestOptions.getHost()).setPort(requestOptions.getPort())).await();
    ((io.vertx.core.http.impl.UnpooledHttpClientConnection)connection).unwrap().alternativeServicesHandler(evt -> {
      Assert.assertNotNull(evt);
      Assert.assertNotNull(evt.origin);
      if (origin != null) {
        Assert.assertEquals(origin.scheme, evt.origin.scheme);
        Assert.assertEquals(origin.host, evt.origin.host);
        Assert.assertEquals(origin.port, evt.origin.port);
      } else {
        String expectedScheme = connection.isSsl() ? "https" : "http";
        Assert.assertEquals(expectedScheme, evt.origin.scheme);
        Assert.assertEquals(testAddress.host(), evt.origin.host);
        Assert.assertEquals(testAddress.port(), evt.origin.port);
      }
      Assert.assertEquals(AltSvc.ListOfValue.class, evt.altSvc.getClass());
      AltSvc.ListOfValue list = (AltSvc.ListOfValue)evt.altSvc;
      Assert.assertEquals(1, list.size());
      AltSvc.Value value = list.get(0);
      Assert.assertEquals("h2", value.protocolId());
      Assert.assertEquals("192.168.0.1", value.altAuthority().host());
      Assert.assertEquals(443, value.altAuthority().port());
      Assert.assertEquals("2592000", value.parameters().get("ma"));
      testComplete();
    });
    Buffer response = connection
      .request()
      .compose(request -> request
        .send()
        .expecting(HttpResponseExpectation.SC_OK)
        .compose(HttpClientResponse::body))
      .await();
    Assert.assertEquals("Hello World", response.toString());
    await();
  }
}
