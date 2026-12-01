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

import io.vertx.core.*;
import io.vertx.core.http.HttpConnection;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.impl.NoStackTraceTimeoutException;
import io.vertx.core.internal.http.HttpClientTransport;
import io.vertx.core.http.impl.tcp.Http2UpgradeClientConnection;
import io.vertx.core.internal.pool.ConnectResult;
import io.vertx.core.internal.pool.ConnectionPool;
import io.vertx.core.internal.pool.DefaultConnectionPool;
import io.vertx.core.internal.pool.PoolConnection;
import io.vertx.core.internal.pool.PoolConnector;
import io.vertx.core.internal.pool.Lease;
import io.vertx.core.internal.pool.PoolWaiter;
import io.vertx.core.internal.resource.ManagedResource;
import io.vertx.core.net.HostAndPort;
import io.vertx.core.net.SocketAddress;
import io.vertx.core.spi.metrics.ClientMetrics;
import io.vertx.core.spi.metrics.HttpClientMetrics;
import io.vertx.core.spi.metrics.PoolMetrics;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
class SharedHttpClientConnectionGroup extends ManagedResource {

  /**
   * LIFO pool selector.
   */
  private static final BiFunction<PoolWaiter<HttpClientConnection>, List<PoolConnection<HttpClientConnection>>, PoolConnection<HttpClientConnection>> LIFO_SELECTOR = (waiter, connections) -> {
    int size = connections.size();
    PoolConnection<HttpClientConnection> selected = null;
    long last = 0L;
    for (int i = 0; i < size; i++) {
      PoolConnection<HttpClientConnection> pooled = connections.get(i);
      if (pooled.available() > 0) {
        HttpClientConnection conn = pooled.get();
        if (selected == null) {
          selected = pooled;
        } else {
          if (conn.lastResponseReceivedTimestamp() > last) {
            selected = pooled;
          }
        }
      }
    }
    return selected;
  };

  private final PoolMetrics poolMetrics;
  private final HttpClientMetrics<?, ?> httpMetrics;
  private final ClientMetrics<?, ?, ?> clientMetrics;
  private final Handler<HttpConnection> connectHandler;
  private final Handler<Throwable> exceptionHandler;
  private final Pool pool;
  private final HostAndPort authority;
  private final SocketAddress server;

  public SharedHttpClientConnectionGroup(ClientMetrics<?, ?, ?> clientMetrics,
                                         HttpClientMetrics<?, ?> httpMetrics,
                                         Handler<HttpConnection> connectHandler,
                                         Handler<Throwable> exceptionHandler,
                                         Function<SharedHttpClientConnectionGroup, Pool> poolProvider,
                                         PoolMetrics poolMetrics,
                                         HostAndPort authority,
                                         SocketAddress server) {
    this.poolMetrics = poolMetrics;
    this.clientMetrics = clientMetrics;
    this.httpMetrics = httpMetrics;
    this.authority = authority;
    this.pool = poolProvider.apply(this);
    this.server = server;
    this.connectHandler = connectHandler;
    this.exceptionHandler = exceptionHandler;
  }

  public int size() {
    return pool.pool.size();
  }

  protected void checkExpired() {
    pool.checkExpired();
  }

  private class Request implements PoolWaiter.Listener<HttpClientConnection>, Completable<Lease<HttpClientConnection>> {

    private final ContextInternal context;
    private final long timeout;
    private final Promise<Lease<HttpClientConnection>> promise;

    Request(ContextInternal context, long timeout, Promise<Lease<HttpClientConnection>> promise) {
      this.context = context;
      this.timeout = timeout;
      this.promise = promise;
    }

    @Override
    public void onDequeue(PoolWaiter<HttpClientConnection> waiter, boolean timedOut) {
      if (timedOut) {
        promise.fail(new NoStackTraceTimeoutException("The timeout of " + timeout + " ms has been exceeded when getting a connection to " + server));
      }
    }

    @Override
    public void complete(Lease<HttpClientConnection> result, Throwable failure) {
      promise.complete(result, failure);
    }

    void acquire() {
      pool.acquire(context, this, timeout, promise);
    }
  }

  public Future<Lease<HttpClientConnection>> requestConnection(ContextInternal ctx, long timeout) {
    Promise<Lease<HttpClientConnection>> promise = ctx.promise();
    Future<Lease<HttpClientConnection>> fut = promise.future();
    // ctx.workerPool() -> not sure we want that in a pool
    ContextInternal connCtx = ctx.toBuilder().withThreadingModel(ThreadingModel.EVENT_LOOP).build();
    Request request = new Request(connCtx, timeout, promise);
    request.acquire();
    if (poolMetrics != null) {
      Object metric = poolMetrics.enqueue();
      fut = fut.andThen(ar -> {
        poolMetrics.dequeue(metric);
      });
    }
    return fut;
  }

  @Override
  protected void handleClose() {
    pool.close();
  }

  @Override
  protected void cleanup() {
    if (clientMetrics != null) {
      clientMetrics.close();
    }
    if (poolMetrics != null) {
      poolMetrics.close();
    }
  }

  private void init(HttpClientConnection connection) {
    if (incRefCount()) {
      if (connectHandler != null) {
        ContextInternal context = connection.context();
        context.emit(connection, connectHandler);
      }
    } else {
      connection.close();
    }
  }

  private void dispose(HttpClientConnection connection) {
    decRefCount();
  }

  static class Pool implements PoolConnector<HttpClientConnection> {

    private final SharedHttpClientConnectionGroup owner;
    private final HttpClientTransport connector;
    private final long maxLifetimeMillis;
    private final HttpConnectParams connectParams;
    private final ConnectionPool<HttpClientConnection> pool;
    private final int poolKind;

    Pool(SharedHttpClientConnectionGroup owner,
                HttpClientTransport connector,
                int queueMaxSize,
                int http1MaxSize,
                int http2MaxSize,
                long maxLifetimeMillis,
                int initialPoolKind,
                HttpConnectParams connectParams,
                Function<ContextInternal,
                ContextInternal> contextProvider) {
      this.owner = owner;
      this.connector = Objects.requireNonNull(connector);
      this.maxLifetimeMillis = maxLifetimeMillis;
      this.connectParams = connectParams;
      this.poolKind = initialPoolKind;
      this.pool = DefaultConnectionPool
        .builder(this)
        .withMaxSizes(new int[]{http1MaxSize, http2MaxSize})
        .withMaxWaiters(queueMaxSize)
        .withConnectionChecker(this::checkConnection)
        .build()
        .connectionSelector(LIFO_SELECTOR)
        .contextProvider(contextProvider);
    }

    Pool(SharedHttpClientConnectionGroup owner,
         HttpClientTransport connector,
         int queueMaxSize,
         int http3MaxSize,
         long maxLifetimeMillis,
         HttpConnectParams connectParams,
         Function<ContextInternal,
           ContextInternal> contextProvider) {
      this.owner = owner;
      this.connector = Objects.requireNonNull(connector);
      this.maxLifetimeMillis = maxLifetimeMillis;
      this.connectParams = connectParams;
      this.poolKind = 0;
      this.pool = DefaultConnectionPool
        .builder(this)
        .withMaxSizes(new int[]{http3MaxSize})
        .withMaxWaiters(queueMaxSize)
        .withConnectionChecker(this::checkConnection)
        .build()
        .connectionSelector(LIFO_SELECTOR)
        .contextProvider(contextProvider);
    }

    @Override
    public Future<ConnectResult<HttpClientConnection>> connect(ContextInternal context, Listener listener) {
      Future<ConnectResult<HttpClientConnection>> fut = connector
        .connect(context, owner.server, owner.authority, connectParams, owner.clientMetrics)
        .map(connection -> {
          connection.evictionHandler(v -> {
            owner.dispose(connection);
            listener.onRemove();
          });
          connection.concurrencyChangeHandler(listener::onConcurrencyChange);
          owner.init(connection);
          long capacity = connection.concurrency();
          int idx;
          if (connection instanceof Http2UpgradeClientConnection && ((Http2UpgradeClientConnection)connection).upgradePending()) {
            // The clear-text upgrade rides on the first request: classify with the HTTP/2 intent
            // so the pool does not dial into phantom HTTP/1 headroom, the concurrency raises with
            // onConcurrencyChange when the upgrade succeeds; reclassify when it is rejected,
            // returning the capacity so the pool can dial more HTTP/1 connections
            idx = 1;
            ((Http2UpgradeClientConnection)connection).upgradeRejectedHandler(v -> listener.onKindChange(0));
          } else {
            idx = connection.protocolVersion() != HttpVersion.HTTP_2 ? 0 : 1;
          }
          return new ConnectResult<>(connection, capacity, idx);
        });
      if (owner.exceptionHandler != null) {
        fut = fut.andThen(ar -> {
          if (ar.failed()) {
            owner.exceptionHandler.handle(ar.cause());
          }
        });
      }
      return fut;
    }

    @Override
    public boolean isValid(HttpClientConnection connection) {
      throw new UnsupportedOperationException();
    }

    private boolean checkConnection(HttpClientConnection connection) {
      return connection.isValid() && (maxLifetimeMillis == 0L || (System.currentTimeMillis() - connection.creationTimestamp()) <= maxLifetimeMillis);
    }

    @Override
    public void close(HttpClientConnection connection) {
      connection.close();
    }

    void checkExpired() {
      pool.refresh();
    }

    void acquire(ContextInternal context, PoolWaiter.Listener<HttpClientConnection> listener, long timeout, Promise<Lease<HttpClientConnection>> promise) {
      pool.acquire(context, listener, poolKind, timeout > 0L ? Duration.ofMillis(timeout) : null, promise);
    }

    void close() {
      pool.close((res, err) -> {});
    }
  }
}
