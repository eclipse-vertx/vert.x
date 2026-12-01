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

import io.netty.handler.proxy.ProxyConnectException;
import io.vertx.core.Future;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.*;
import io.vertx.core.http.impl.CleanableHttpClient;
import io.vertx.core.http.impl.HttpClientImpl;
import io.vertx.core.net.ProxyOptions;
import io.vertx.core.net.ProxyType;
import io.vertx.core.net.SocketAddress;
import io.vertx.test.core.Checkpoint;
import io.vertx.test.core.TestUtils;
import io.vertx.test.fakedns.DnsRecord;
import io.vertx.test.fakedns.WithDnsServer;
import io.vertx.test.http.HttpTestBase2;
import io.vertx.test.proxy.*;
import io.vertx.test.tls.Cert;
import org.junit.Rule;
import org.junit.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static io.vertx.core.http.HttpMethod.GET;
import static org.junit.Assert.*;
import static io.vertx.test.core.FutureAssert.assertThat;

public class Http1xProxyTest extends HttpTestBase2 {

  @Rule
  public Proxy proxy = new Proxy();

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testHttpProxyRequest() throws Exception {
    client.close();
    client = vertx.createHttpClient(new HttpClientOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port())));
    testHttpProxyRequest(new RequestOptions()
      .setHost(DEFAULT_HTTP_HOST)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));
    assertProxiedRequest(DEFAULT_HTTP_HOST);
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testHttpProxyRequest2() throws Exception {
    testHttpProxyRequest(new RequestOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port()))
      .setHost(DEFAULT_HTTP_HOST)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));
    assertProxiedRequest(DEFAULT_HTTP_HOST);
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testAcceptFilter() throws Exception {
    testFilter(true);
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testRejectFilter() throws Exception {
    testFilter(false);
  }

  private void testFilter(boolean accept) throws Exception {
    client = vertx.createHttpClient(new HttpClientOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port())));
    Set<SocketAddress> filtered = Collections.synchronizedSet(new HashSet<>());
    ((HttpClientImpl)((CleanableHttpClient)client).unwrap()).proxyFilter(so -> {
      filtered.add(so);
      return accept;
    });
    testHttpProxyRequest(new RequestOptions()
      .setHost(DEFAULT_HTTP_HOST)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));
    if (accept) {
      assertProxiedRequest(DEFAULT_HTTP_HOST);
    }
    assertEquals(Collections.singleton(SocketAddress.inetSocketAddress(DEFAULT_HTTP_PORT, "localhost")), filtered);
  }

  @WithDnsServer(records = @DnsRecord(name = "www1.example1.com"))
  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testNonProxyHosts1() throws Exception {
    testNonProxyHosts(Collections.singletonList("www1.example1.com"), "www1.example1.com", false);
  }

  @WithDnsServer(records = @DnsRecord(name = "www2.example1.com"))
  @WithProxy(kind = ProxyKind.HTTP, localhosts = {"localhost", "www2.example1.com"})
  @Test
  public void testNonProxyHosts2() throws Exception {
    testNonProxyHosts(Collections.singletonList("www1.example1.com"), "www2.example1.com", true);
  }

  @WithDnsServer(records = @DnsRecord(name = "www1.example2.com"))
  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testNonProxyHosts3() throws Exception {
    testNonProxyHosts(Collections.singletonList("*.example2.com"), "www1.example2.com", false);
  }

  @WithDnsServer(records = @DnsRecord(name = "www2.example2.com"))
  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testNonProxyHosts4() throws Exception {
    testNonProxyHosts(Collections.singletonList("*.example2.com"), "www2.example2.com", false);
  }

  private void testNonProxyHosts(List<String> nonProxyHosts, String host, boolean proxied) throws Exception {
    client = vertx.createHttpClient(new HttpClientOptions()
      .setNonProxyHosts(nonProxyHosts)
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port())));
    testHttpProxyRequest(new RequestOptions()
      .setHost(host)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));
    if (proxied) {
      assertProxiedRequest(host);
    }
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testHttpProxyRequestOverrideClientSsl() throws Exception {
    client = vertx.createHttpClient(new HttpClientOptions()
      .setSsl(true).setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port())));
    testHttpProxyRequest(new RequestOptions().setSsl(false).setHost("localhost").setPort(DEFAULT_HTTP_PORT));
    assertProxiedRequest(DEFAULT_HTTP_HOST);
  }

  private void assertProxiedRequest(String host) {
    assertNotNull("request did not go through proxy", proxy.lastUri());
    assertEquals("Host header doesn't contain target host", host + ":" + DEFAULT_HTTP_PORT, proxy.lastRequestHeaders().get("Host"));
  }

  private void testHttpProxyRequest(RequestOptions reqFact) throws Exception {
    server.requestHandler(req -> {
      req.response().end();
    });
    server.listen().await();
    client.request(reqFact)
      .compose(req -> req.send()
        .expecting(HttpResponseExpectation.SC_OK))
      .compose(HttpClientResponse::end)
      .await();
  }

  @WithProxy(username = "user", kind = ProxyKind.HTTP)
  @Test
  public void testHttpProxyRequestAuth() throws Exception {
    client = vertx.createHttpClient(new HttpClientOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port())
        .setUsername("user").setPassword("user")));

    foo(new RequestOptions()
      .setHost(DEFAULT_HTTP_HOST)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));

    assertNotNull("request did not go through proxy", proxy.lastUri());
    assertEquals("Host header doesn't contain target host", DEFAULT_HTTP_HOST_AND_PORT, proxy.lastRequestHeaders().get("Host"));
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testHttpProxyRequestCustomAuthorization() throws Exception {
    String authorization = "Negotiate token";
    client = vertx.createHttpClient(new HttpClientOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port())
        .setProxyAuthorization(authorization)));

    foo(new RequestOptions()
      .setHost(DEFAULT_HTTP_HOST)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));

    assertEquals(authorization, proxy.lastRequestHeaders().get("Proxy-Authorization"));
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testHttpsProxyRequestCustomAuthorization() throws Exception {
    String authorization = "Negotiate token";

    server = vertx.createHttpServer(createBaseServerOptions()
      .setSsl(true)
      .setKeyCertOptions(Cert.SERVER_JKS.get()));
    server.requestHandler(req -> req.response().end());
    startServer(SocketAddress.inetSocketAddress(DEFAULT_HTTPS_PORT, DEFAULT_HTTPS_HOST));

    client = vertx.createHttpClient(new HttpClientOptions()
      .setSsl(true)
      .setTrustOptions(Cert.SERVER_JKS.get())
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost("localhost").setPort(proxy.port())
        .setProxyAuthorization(authorization)));

    client.request(new RequestOptions()
        .setHost(DEFAULT_HTTPS_HOST)
        .setPort(DEFAULT_HTTPS_PORT)
        .setURI("/"))
      .compose(req -> req.send()
        .expecting(HttpResponseExpectation.SC_OK))
      .compose(HttpClientResponse::end)
      .await();

    assertEquals(HttpMethod.CONNECT, proxy.lastMethod());
    assertEquals(authorization, proxy.lastRequestHeaders().get("Proxy-Authorization"));
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testHttpProxyFtpRequest() throws Exception {
    client = vertx.createHttpClient(new HttpClientOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.HTTP).setHost(DEFAULT_HTTP_HOST).setPort(proxy.port())));

    final String url = "ftp://ftp.gnu.org/gnu/";
    proxy.forceUri("http://" + DEFAULT_HTTP_HOST_AND_PORT+ "/");
    foo(new RequestOptions().setURI(url));
    assertEquals("request did sent the expected url", url, proxy.lastUri());
  }

  @WithProxy(kind = ProxyKind.SOCKS5)
  @Test
  public void testHttpSocksProxyRequest() throws Exception {
    client = vertx.createHttpClient(new HttpClientOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.SOCKS5).setHost("localhost").setPort(proxy.port())));
    foo(new RequestOptions()
      .setHost(DEFAULT_HTTP_HOST)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));
    assertNotNull("request did not go through proxy", proxy.lastUri());
  }

  @WithProxy(username = "user", kind = ProxyKind.SOCKS5)
  @Test
  public void testHttpSocksProxyRequestAuth() throws Exception {

    client = vertx.createHttpClient(new HttpClientOptions()
      .setProxyOptions(new ProxyOptions().setType(ProxyType.SOCKS5).setHost("localhost").setPort(proxy.port())
        .setUsername("user").setPassword("user")));
    foo(new RequestOptions()
      .setHost(DEFAULT_HTTP_HOST)
      .setPort(DEFAULT_HTTP_PORT)
      .setURI("/"));
    assertNotNull("request did not go through proxy", proxy.lastUri());
  }

  private void foo(RequestOptions request) throws Exception {
    server.requestHandler(req -> {
      req.response().end();
    });

    startServer();

    client.request(request).compose(req -> req
        .send()
        .expecting(HttpResponseExpectation.SC_OK)
        .compose(HttpClientResponse::end))
      .await();
  }

  @Test
  public void testHttpProxyPooling() throws Exception {
    HttpProxy proxy1 = new HttpProxy().port(HttpProxy.DEFAULT_PORT);
    HttpProxy proxy2 = new HttpProxy().port(HttpProxy.DEFAULT_PORT + 1);
    ProxyOptions req1 = new ProxyOptions()
      .setType(ProxyType.HTTP)
      .setHost("localhost")
      .setPort(proxy1.port());
    ProxyOptions req2 = new ProxyOptions()
      .setType(ProxyType.HTTP)
      .setHost("localhost")
      .setPort(proxy2.port());
    List<String> res = testPooling(req1, req2, proxy1, proxy2);
    assertEquals(Set.of(proxy1.lastLocalAddress(), proxy2.lastLocalAddress()), new HashSet<>(res));
  }

  @Test
  public void testHttpProxyPooling2() throws Exception {
    HttpProxy proxy = new HttpProxy().port(HttpProxy.DEFAULT_PORT);
    ProxyOptions req = new ProxyOptions()
      .setType(ProxyType.HTTP)
      .setHost("localhost")
      .setPort(proxy.port());
    List<String> res = testPooling(req, req, proxy);
    assertEquals(new HashSet<>(proxy.localAddresses()), new HashSet<>(res));
  }

  @Test
  public void testHttpProxyAuthPooling1() throws Exception {
    HttpProxy proxy = new HttpProxy().port(SocksProxy.DEFAULT_PORT).username(Arrays.asList("user1", "user2"));
    ProxyOptions req1 = new ProxyOptions()
      .setUsername("user1")
      .setPassword("user1")
      .setType(ProxyType.HTTP)
      .setHost("localhost")
      .setPort(proxy.port());
    ProxyOptions req2 = new ProxyOptions()
      .setUsername("user2")
      .setPassword("user2")
      .setType(ProxyType.HTTP)
      .setHost("localhost")
      .setPort(proxy.port());
    List<String> res = testPooling(req1, req2, proxy);
    assertEquals(proxy.localAddresses(), res);
  }

  @Test
  public void testHttpProxyAuthPooling2() throws Exception {
    HttpProxy proxy = new HttpProxy().port(SocksProxy.DEFAULT_PORT).username(Arrays.asList("user1"));
    ProxyOptions req1 = new ProxyOptions()
      .setUsername("user1")
      .setPassword("user1")
      .setType(ProxyType.HTTP)
      .setHost("localhost")
      .setPort(proxy.port());
    ProxyOptions req2 = new ProxyOptions()
      .setUsername("user1")
      .setPassword("user1")
      .setType(ProxyType.HTTP)
      .setHost("localhost")
      .setPort(proxy.port());
    List<String> res = testPooling(req1, req2, proxy);
    assertEquals(2, proxy.localAddresses().size());
    assertEquals(new HashSet<>(proxy.localAddresses()), new HashSet<>(res));
  }

  @Test
  public void testSocksProxyPooling1() throws Exception {
    SocksProxy proxy1 = new SocksProxy().port(SocksProxy.DEFAULT_PORT);
    SocksProxy proxy2 = new SocksProxy().port(SocksProxy.DEFAULT_PORT + 1);
    ProxyOptions req1 = new ProxyOptions()
      .setType(ProxyType.SOCKS5)
      .setHost("localhost")
      .setPort(proxy1.port());
    ProxyOptions req2 = new ProxyOptions()
      .setType(ProxyType.SOCKS5)
      .setHost("localhost")
      .setPort(proxy2.port());
    List<String> res = testPooling(req1, req2, proxy1, proxy2);
    assertEquals(Set.of(proxy1.lastLocalAddress(), proxy2.lastLocalAddress()), new HashSet<>(res));
  }

  @Test
  public void testSocksProxyPooling2() throws Exception {
    SocksProxy proxy = new SocksProxy().port(SocksProxy.DEFAULT_PORT);
    ProxyOptions req = new ProxyOptions()
      .setType(ProxyType.SOCKS5)
      .setHost("localhost")
      .setPort(proxy.port());
    List<String> res = testPooling(req, req, proxy);
    assertEquals(new HashSet<>(proxy.localAddresses()), new HashSet<>(res));
  }

  @Test
  public void testSocksProxyAuthPooling1() throws Exception {
    SocksProxy proxy = new SocksProxy().port(SocksProxy.DEFAULT_PORT).username(Arrays.asList("user1", "user2"));
    ProxyOptions req1 = new ProxyOptions()
      .setUsername("user1")
      .setPassword("user1")
      .setType(ProxyType.SOCKS5)
      .setHost("localhost")
      .setPort(proxy.port());
    ProxyOptions req2 = new ProxyOptions()
      .setUsername("user2")
      .setPassword("user2")
      .setType(ProxyType.SOCKS5)
      .setHost("localhost")
      .setPort(proxy.port());
    List<String> res = testPooling(req1, req2, proxy);
    assertEquals(new HashSet<>(proxy.localAddresses()), new HashSet<>(res));
  }

  @Test
  public void testSocksProxyAuthPooling2() throws Exception {
    SocksProxy proxy = new SocksProxy().port(SocksProxy.DEFAULT_PORT).username(Arrays.asList("user1", "user1"));
    ProxyOptions req1 = new ProxyOptions()
      .setUsername("user1")
      .setPassword("user1")
      .setType(ProxyType.SOCKS5)
      .setHost("localhost")
      .setPort(proxy.port());
    ProxyOptions req2 = new ProxyOptions()
      .setUsername("user1")
      .setPassword("user1")
      .setType(ProxyType.SOCKS5)
      .setHost("localhost")
      .setPort(proxy.port());
    List<String> res = testPooling(req1, req2, proxy);
    assertEquals(2, proxy.localAddresses().size());
    assertEquals(new HashSet<>(proxy.localAddresses()), new HashSet<>(res));
  }

  public List<String> testPooling(ProxyOptions request1, ProxyOptions request2, ProxyBase... proxies) throws Exception {
    for (ProxyBase<?> proxy : proxies) {
      proxy.start(vertx);
    }

    client = vertx.createHttpClient(new HttpClientOptions().setKeepAlive(true), new PoolOptions().setHttp1MaxSize(2));

    try {
      List<HttpServerRequest> requests = Collections.synchronizedList(new ArrayList<>());
      server.requestHandler(requests::add)
        .listen()
        .await();

      RequestOptions baseOptions = new RequestOptions()
        .setHost(DEFAULT_HTTP_HOST)
        .setPort(DEFAULT_HTTP_PORT)
        .setURI("/");
      List<String> responses = Collections.synchronizedList(new ArrayList<>());
      List<Future<Buffer>> bodies = new ArrayList<>();
      for (int i = 0;i < 2;i++) {
        bodies.add(client
          .request(new RequestOptions(baseOptions).setProxyOptions(i == 0 ? request1 : request2))
          .compose(request -> {
            Future<Buffer> body = request
              .response()
              .expecting(HttpResponseExpectation.SC_OK)
              .compose(HttpClientResponse::body)
              .peek(res -> responses.add(res.toString()));
            return request
              .end()
              .map(body);
          })
          .await());
      }

      TestUtils.assertWaitUntil(() -> requests.size() == 2);
      for (HttpServerRequest request : requests) {
        int size = responses.size();
        SocketAddress addr = request.connection().remoteAddress();
        request.response().end("" + addr);
        TestUtils.assertWaitUntil(() -> responses.size() == size + 1);
      }
      Future.all(bodies).await();
      return responses;
    } finally {
      for (ProxyBase<?> proxy : proxies) {
        proxy.stop();
      }
    }
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testWssHttpProxy(Checkpoint checkpoint) throws Exception {
    testWebSocket(checkpoint, createBaseServerOptions().setSsl(true)
      .setKeyCertOptions(Cert.SERVER_JKS.get()), new WebSocketClientOptions()
      .setSsl(true)
      .setTrustOptions(Cert.SERVER_JKS.get())
      .setProxyOptions(new ProxyOptions()
        .setType(ProxyType.HTTP)
        .setHost(DEFAULT_HTTP_HOST)
        .setPort(proxy.port())), true);
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testWsHttpProxy(Checkpoint checkpoint) throws Exception {
    testWebSocket(checkpoint, createBaseServerOptions(), new WebSocketClientOptions()
      .setProxyOptions(new ProxyOptions()
        .setType(ProxyType.HTTP)
        .setHost(DEFAULT_HTTP_HOST)
        .setPort(proxy.port())), true);
  }

  @WithProxy(kind = ProxyKind.SOCKS5)
  @Test
  public void testWssSocks5Proxy(Checkpoint checkpoint) throws Exception {
    testWebSocket(checkpoint, createBaseServerOptions().setSsl(true)
      .setKeyCertOptions(Cert.SERVER_JKS.get()), new WebSocketClientOptions()
      .setSsl(true)
      .setTrustOptions(Cert.SERVER_JKS.get())
      .setProxyOptions(new ProxyOptions()
        .setType(ProxyType.SOCKS5)
        .setHost(DEFAULT_HTTP_HOST)
        .setPort(proxy.port())), true);
  }

  @WithProxy(kind = ProxyKind.SOCKS5)
  @Test
  public void testWsSocks5Proxy(Checkpoint checkpoint) throws Exception {
    testWebSocket(checkpoint, createBaseServerOptions(), new WebSocketClientOptions()
      .setProxyOptions(new ProxyOptions()
        .setType(ProxyType.SOCKS5)
        .setHost(DEFAULT_HTTP_HOST)
        .setPort(proxy.port())), true);
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testWsNonProxyHosts(Checkpoint checkpoint) throws Exception {
    testWebSocket(checkpoint, createBaseServerOptions(), new WebSocketClientOptions()
      .addNonProxyHost("localhost")
      .setProxyOptions(new ProxyOptions()
        .setType(ProxyType.HTTP)
        .setHost(DEFAULT_HTTP_HOST)
        .setPort(proxy.port())), false);
  }

  private void testWebSocket(Checkpoint checkpoint,
                             HttpServerOptions serverOptions,
                             WebSocketClientOptions clientOptions,
                             boolean proxied) throws Exception {
    server.close();
    server = vertx.createHttpServer(serverOptions);
    server.webSocketHandler(ws -> {
      ws.handler(buff -> {
        ws.write(buff);
        ws.close();
      });
    });
    startServer(SocketAddress.inetSocketAddress(DEFAULT_HTTPS_PORT, DEFAULT_HTTPS_HOST));
    WebSocketClient client = vertx.createWebSocketClient(clientOptions);

    ClientWebSocket ws = client.webSocket();
    ws.handler(buff -> {
      ws
        .close()
        .peek(v2 -> {
          if (proxied) {
            assertNotNull("request did not go through proxy", proxy.lastUri());
            if (clientOptions.getProxyOptions().getType() == ProxyType.HTTP) {
              assertEquals("Host header doesn't contain target host", DEFAULT_HTTPS_HOST_AND_PORT, proxy.lastRequestHeaders().get("Host"));
            }
          } else {
            assertNull("request did go through proxy", proxy.lastUri());
          }
        })
        .onComplete(checkpoint);
    });
    ws.connect(DEFAULT_HTTPS_PORT, DEFAULT_HTTPS_HOST, "/").await();
    ws.write(Buffer.buffer("Hello world")).await();
    checkpoint.awaitSuccess();
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testNoConnectTimeoutHttpProxy() throws Exception {
    testConnectTimeout(false);
  }

  @WithProxy(kind = ProxyKind.SOCKS4)
  @Test
  public void testNoConnectTimeoutSocksProxy() throws Exception {
    testConnectTimeout(false);
  }

  @WithProxy(kind = ProxyKind.SOCKS5)
  @Test
  public void testNoConnectTimeoutSocks5Proxy() throws Exception {
    testConnectTimeout(false);
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testConnectTimeoutHttpProxy() throws Exception {
    testConnectTimeout(true);
  }

  @WithProxy(kind = ProxyKind.SOCKS4)
  @Test
  public void testConnectTimeoutSocksProxy() throws Exception {
    testConnectTimeout(true);
  }

  @WithProxy(kind = ProxyKind.SOCKS5)
  @Test
  public void testConnectTimeoutSocks5Proxy() throws Exception {
    testConnectTimeout(true);
  }

  private void testConnectTimeout(boolean shouldTimeout) throws Exception {
    HttpServerOptions serverOptions = createBaseServerOptions()
      .setSsl(true)
      .setKeyCertOptions(Cert.SERVER_JKS.get());

    server = vertx.createHttpServer(serverOptions).requestHandler(request -> request.response().end());
    startServer(SocketAddress.inetSocketAddress(DEFAULT_HTTPS_PORT, DEFAULT_HTTPS_HOST));

    Duration delay = Duration.ofSeconds(1);
    proxy.successDelayMillis(delay);

    ProxyOptions proxyOptions = proxy.options()
      .setConnectTimeout(shouldTimeout ? delay.dividedBy(2) : delay.multipliedBy(2));
    HttpClientOptions clientOptions = createBaseClientOptions()
      .setSsl(true)
      .setTrustOptions(Cert.SERVER_JKS.get())
      .setProxyOptions(proxyOptions);

    client = vertx.createHttpClient(clientOptions);

    RequestOptions requestOptions = new RequestOptions(this.requestOptions)
      .setPort(DEFAULT_HTTPS_PORT)
      .setConnectTimeout(delay.multipliedBy(3).toMillis());
    Future<Buffer> body = client
      .request(requestOptions)
      .compose(req -> req
        .send()
        .compose(HttpClientResponse::body));
    if (shouldTimeout) {
      assertThat(body)
        .isFailure()
        .asInstanceOf(ProxyConnectException.class)
        .await();
    } else {
      body.await();
    }
  }

  @WithProxy(kind = ProxyKind.SOCKS5)
  @Test
  public void testConnectionEstablishedAfterWaiterTimeoutIsPreserved() throws Exception {
    AtomicInteger connections = new AtomicInteger();
    server.connectionHandler(conn -> connections.incrementAndGet());
    server.requestHandler(req -> req.response().end());
    startServer();
    proxy.successDelayMillis(Duration.ofMillis(500));
    client = vertx.createHttpClient(createBaseClientOptions()
      .setProxyOptions(new ProxyOptions()
        .setType(ProxyType.SOCKS5)
        .setHost(DEFAULT_HTTP_HOST)
        .setPort(proxy.port())
        .setConnectTimeout(Duration.ofSeconds(5))));
    // The connection established after the waiter timed out is preserved in the pool: the next
    // request reuses it
    assertThat(client.request(new RequestOptions(requestOptions).setConnectTimeout(100)))
      .isFailure()
      .compose(cause -> client.request(new RequestOptions(requestOptions)))
      .compose(req -> req.send().compose(HttpClientResponse::end))
      .compose(v -> connections.get() == 1 ? Future.succeededFuture()
        : Future.failedFuture(new AssertionError("Expected a single connection, got " + connections.get())))
      .await();
  }

  @WithProxy(kind = ProxyKind.HTTP)
  @Test
  public void testFollowRedirectsWithProxy(Checkpoint checkpoint) throws Exception {
    String location = "http://" + DEFAULT_HTTP_HOST + ":" + DEFAULT_HTTP_PORT + "/ok";
    server.requestHandler(req -> {
      if (!req.headers().contains("foo", "bar", true)) {
        fail("Missing expected header");
        return;
      }
      assertEquals(Collections.singletonList("bar"), req.headers().getAll("foo"));
      if (req.path().equals("/redirect")) {
        req.response().setStatusCode(301).putHeader("Location", location).end();
      } else {
        req.response().end(req.path());
        checkpoint.succeed();
      }
    });

    startServer();

    client.request(
        new RequestOptions(requestOptions)
          .setServer(null)
          .setMethod(GET)
          .setURI("/redirect")
          .setProxyOptions(new ProxyOptions().setPort(proxy.port()))
      )
      .compose(req -> req
        .putHeader("foo", "bar")
        .setFollowRedirects(true)
        .send()
        .expecting(HttpResponseExpectation.SC_OK)
        .peek(response -> assertEquals(location, proxy.lastUri()))
        .compose(resp -> resp
          .body()
          .compose(body -> {
          if (resp.statusCode() == 200) {
            assertEquals(Buffer.buffer("/ok"), body);
          } else {
            assertEquals(Buffer.buffer(), body);
          }
          return Future.succeededFuture();
        }))
      ).await();
  }
}
