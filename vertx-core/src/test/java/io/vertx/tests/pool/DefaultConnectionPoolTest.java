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
package io.vertx.tests.pool;

import java.time.Duration;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.http.ConnectionPoolTooBusyException;
import io.vertx.core.impl.ContextImpl;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.VertxInternal;
import io.vertx.core.internal.pool.*;
import io.vertx.test.core.VertxTestBase;
import io.vertx.test.core.TestUtils;
import org.junit.Assert;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public class DefaultConnectionPoolTest extends VertxTestBase {

  static final Duration TIMEOUT = Duration.ofMinutes(10);

  VertxInternal vertx;

  public DefaultConnectionPoolTest() {
    super(ReportMode.FORBIDDEN);
  }

  @Override
  public void setUp() throws Exception {
    super.setUp();
    this.vertx = (VertxInternal) super.vertx;
  }

  protected <C> ConnectionPool<C> pool(PoolConnector<C> connector, int[] maxSizes) {
    return DefaultConnectionPool.pool(connector, maxSizes);
  }

  protected <C> ConnectionPool<C> pool(PoolConnector<C> connector, int[] maxSizes, int maxWaiters) {
    return DefaultConnectionPool.pool(connector, maxSizes, maxWaiters);
  }

  @Test
  public void testConnect() {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 10 }, 10);
    Connection expected = new Connection();
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(expected, lease.get());
      Assert.assertEquals(0, pool.requests());
      testComplete();
    }));
    Assert.assertEquals(1, pool.requests());
    ConnectionRequest request = mgr.assertRequest();
    Assert.assertSame(context.nettyEventLoop(), request.context.nettyEventLoop());
    request.connect(expected, 0);
    await();
  }

  @Test
  public void testAcquireRecycledConnection() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 10 });
    Connection expected = new Connection();
    CountDownLatch latch = new CountDownLatch(1);
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        lease.recycle();
        latch.countDown();
      }));
    ConnectionRequest request = mgr.assertRequest();
    Assert.assertSame(context.nettyEventLoop(), request.context.nettyEventLoop());
    request.connect(expected, 0);
    TestUtils.awaitLatch(latch);
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(expected, lease.get());
        testComplete();
      }));
    await();
  }

  @Test
  public void testRecycleRemovedConnection() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 10 }, 10);
    Connection expected1 = new Connection();
    Future<Lease<Connection>> fut = Future.future(p -> pool.acquire(context, 0, TIMEOUT, p));
    ConnectionRequest request1 = mgr.assertRequest();
    request1.connect(expected1, 0);
    CountDownLatch latch = new CountDownLatch(1);
    fut.onComplete(TestUtils.onSuccess(lease -> {
      request1.listener.onRemove();
      lease.recycle();
      latch.countDown();
    }));
    TestUtils.awaitLatch(latch);
    Connection expected2 = new Connection();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(expected2, lease.get());
        testComplete();
      }));
    ConnectionRequest request2 = mgr.assertRequest();
    request2.connect(expected2, 0);
    await();
  }

  @Test
  public void testConcurrency() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 10 }, 10);
    Connection expected = new Connection();
    CountDownLatch latch = new CountDownLatch(1);
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(conn -> {
        latch.countDown();
      }));
    ConnectionRequest request = mgr.assertRequest();
    request.concurrency(2).connect(expected, 0);
    TestUtils.awaitLatch(latch);
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(lease.get(), expected);
        testComplete();
      }));
    await();
  }

  @Test
  public void testIncreaseConcurrency() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    ContextInternal ctx = vertx.createEventLoopContext();
    Connection conn1 = new Connection();
    CountDownLatch l1 = new CountDownLatch(1);
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> l1.countDown()));
    CountDownLatch l2 = new CountDownLatch(1);
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        l2.countDown();
      }));
    CountDownLatch l3 = new CountDownLatch(1);
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> l3.countDown()));
    ConnectionRequest request = mgr.assertRequest();
    request.connect(conn1, 0);
    TestUtils.awaitLatch(l1);
    Assert.assertEquals(1, l2.getCount());
    request.listener.onConcurrencyChange(2);
    TestUtils.awaitLatch(l2);
    request.listener.onConcurrencyChange(3);
    TestUtils.awaitLatch(l3);
  }

  @Test
  public void testSatisfyPendingWaitersWithExtraConcurrency() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 2);
    Connection expected = new Connection();
    AtomicInteger seq = new AtomicInteger();
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(lease.get(), expected);
        Assert.assertEquals(0, seq.getAndIncrement());
      }));
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(lease.get(), expected);
        Assert.assertEquals(1, seq.getAndIncrement());
        testComplete();
      }));
    ConnectionRequest request = mgr.assertRequest();
    request.concurrency(2).connect(expected, 0);
    await();
  }

  @Test
  public void testEmptyConcurrency() {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 2);
    Connection expected = new Connection();
    AtomicInteger seq = new AtomicInteger();
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(lease.get(), expected);
        Assert.assertEquals(1, seq.getAndIncrement());
      }));
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(lease.get(), expected);
        Assert.assertEquals(2, seq.getAndIncrement());
        testComplete();
      }));
    ConnectionRequest request = mgr.assertRequest();
    request.concurrency(0).connect(expected, 0);
    Assert.assertEquals(0, seq.getAndIncrement());
    request.concurrency(2);
    await();
  }

  @Test
  public void testEmptyConcurrencyWithManyWaiters() {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 3);
    Connection expected = new Connection();
    AtomicInteger seq = new AtomicInteger();
    for (int i = 0;i < 3;i++) {
      int expectedSeq = i + 1;
      pool
        .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
          Assert.assertSame(lease.get(), expected);
          Assert.assertEquals(expectedSeq, seq.getAndIncrement());
          if (expectedSeq == 3) {
            testComplete();
          }
        }));
    }
    ConnectionRequest request = mgr.assertRequest();
    request.concurrency(0).connect(expected, 0);
    Assert.assertEquals(0, seq.getAndIncrement());
    request.concurrency(3);
    await();
  }

  @Test
  public void testDecreaseConcurrency() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    ContextInternal ctx = vertx.createEventLoopContext();
    Connection conn1 = new Connection();
    CountDownLatch l1 = new CountDownLatch(2);
    CountDownLatch l2 = new CountDownLatch(1);
    Lease<Connection>[] leases = new Lease[3];
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        leases[0] = lease;
        l1.countDown();
      }));
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        leases[1] = lease;
        l1.countDown();
      }));
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        leases[2] = lease;
        l2.countDown();
      }));
    ConnectionRequest request = mgr.assertRequest();
    request.concurrency(2).connect(conn1, 0);
    TestUtils.awaitLatch(l1);
    Assert.assertEquals(1, l2.getCount());
    request.listener.onConcurrencyChange(1);
    ctx.runOnContext(v -> {
      leases[0].recycle();
      Assert.assertEquals(1, l2.getCount());
      leases[1].recycle();
      Assert.assertEquals(0, l2.getCount());
      testComplete();
    });
    await();
  }

  @Test
  public void testWaiter() throws Exception {
    ContextInternal ctx1 = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    Connection expected = new Connection();
    CompletableFuture<Lease<Connection>> latch = new CompletableFuture<>();
    pool.acquire(ctx1, 0, TIMEOUT, TestUtils.onSuccess2(latch::complete));
    ConnectionRequest request = mgr.assertRequest();
    request.connect(expected, 0);
    Lease<Connection> lease1 = latch.get(10, TimeUnit.SECONDS);
    AtomicBoolean recycled = new AtomicBoolean();
    ContextInternal ctx2 = vertx.createEventLoopContext();
    pool
      .acquire(ctx2, 0, TIMEOUT, TestUtils.onSuccess2(lease2 -> {
        Assert.assertSame(ctx1.nettyEventLoop(), ((ContextInternal) Vertx.currentContext()).nettyEventLoop());
        Assert.assertTrue(recycled.get());
        testComplete();
      }));
    Assert.assertEquals(1, pool.waiters());
    recycled.set(true);
    lease1.recycle();
    await();
  }

  @Test
  public void testRemoveSingleConnection() throws Exception {
    ContextInternal ctx1 = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 1);
    Connection conn = new Connection();
    CompletableFuture<Lease<Connection>> latch = new CompletableFuture<>();
    pool.acquire(ctx1, 0, TIMEOUT, TestUtils.onSuccess2(latch::complete));
    ConnectionRequest request = mgr.assertRequest();
    request.connect(conn, 0);
    latch.get(10, TimeUnit.SECONDS);
    request.listener.onRemove();
    Assert.assertEquals(0, pool.size());
    Assert.assertEquals(0, pool.capacity());
  }

  @Test
  public void testRemoveFirstConnection() throws Exception {
    ContextInternal ctx = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 2 }, 2);
    Connection conn1 = new Connection();
    CompletableFuture<Lease<Connection>> latch1 = new CompletableFuture<>();
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(latch1::complete));
    Connection conn2 = new Connection();
    CompletableFuture<Lease<Connection>> latch2 = new CompletableFuture<>();
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(latch2::complete));
    ConnectionRequest request1 = mgr.assertRequest();
    request1.connect(conn1, 0);
    ConnectionRequest request2 = mgr.assertRequest();
    request2.connect(conn2, 0);
    latch1.get(10, TimeUnit.SECONDS);
    request1.listener.onRemove();
    Assert.assertEquals(1, pool.size());
    Assert.assertEquals(1, pool.capacity());
  }

  @Test
  public void testRemoveSingleConnectionWithWaiter() throws Exception {
    ContextInternal ctx1 = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    Connection connection1 = new Connection();
    CompletableFuture<Lease<Connection>> latch = new CompletableFuture<>();
    pool
      .acquire(ctx1, 0, TIMEOUT, TestUtils.onSuccess2(latch::complete));
    ConnectionRequest request1 = mgr.assertRequest();
    request1.connect(connection1, 0);
    Lease<Connection> lease1 = latch.get(10, TimeUnit.SECONDS);
    Assert.assertSame(connection1, lease1.get());
    AtomicBoolean evicted = new AtomicBoolean();
    Connection conn2 = new Connection();
    ContextInternal ctx2 = vertx.createEventLoopContext();
    pool
      .acquire(ctx2, 0, TIMEOUT, TestUtils.onSuccess2(lease2 -> {
        Assert.assertSame(ctx2.nettyEventLoop(), ((ContextInternal) Vertx.currentContext()).nettyEventLoop());
        Assert.assertTrue(evicted.get());
        Assert.assertSame(conn2, lease2.get());
        testComplete();
      }));
    Assert.assertEquals(1, pool.waiters());
    evicted.set(true);
    request1.listener.onRemove();
    ConnectionRequest request2 = mgr.assertRequest();
    request2.connect(conn2, 0);
    await();
  }

  @Test
  public void testConnectFailureWithPendingWaiter() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1, 2 }, 2);
    Throwable failure = new Throwable();
    Connection expected = new Connection();
    CountDownLatch latch = new CountDownLatch(1);
    ContextInternal ctx1 = vertx.createEventLoopContext();
    pool
      .acquire(ctx1, 0, TIMEOUT, TestUtils.onFailure2(cause -> {
        Assert.assertSame(failure, cause);
        Assert.assertEquals(1, pool.requests());
        latch.countDown();
      }));
    ContextInternal ctx2 = vertx.createEventLoopContext();
    pool.acquire(ctx2, 1, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertSame(expected, lease.get());
        testComplete();
      }));
    ConnectionRequest request1 = mgr.assertRequest();
    Assert.assertEquals(2, pool.capacity());
    request1.fail(failure);
    TestUtils.awaitLatch(latch);
    Assert.assertEquals(1, pool.capacity());
    ConnectionRequest request2 = mgr.assertRequest();
    request2.connect(expected, 0);
    await();
  }

  @Test
  public void testExpireFirst() throws Exception {
    Assert.assertEquals(Arrays.asList(0), testExpire(1, 10, 0));
    Assert.assertEquals(Arrays.asList(0), testExpire(2, 10, 0));
    Assert.assertEquals(Arrays.asList(0), testExpire(3, 10, 0));
  }

  @Test
  public void testExpireLast() throws Exception {
    Assert.assertEquals(Arrays.asList(0), testExpire(1, 10, 0));
    Assert.assertEquals(Arrays.asList(1), testExpire(2, 10, 1));
    Assert.assertEquals(Arrays.asList(2), testExpire(3, 10, 2));
  }

  @Test
  public void testExpireMiddle() throws Exception {
    Assert.assertEquals(Arrays.asList(1), testExpire(3, 10, 1));
  }

  @Test
  public void testExpireSome() throws Exception {
    Assert.assertEquals(Arrays.asList(2, 1), testExpire(3, 10, 1, 2));
    Assert.assertEquals(Arrays.asList(2, 1, 0), testExpire(3, 10, 0, 1, 2));
    Assert.assertEquals(Arrays.asList(1, 0), testExpire(3, 10, 0, 1));
  }

  private List<Integer> testExpire(int num, int max, int... recycled) throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { max }, max);
    CountDownLatch latch = new CountDownLatch(num);
    List<Lease<Connection>> leases = new ArrayList<>();
    ContextInternal ctx = vertx.createEventLoopContext();
    for (int i = 0;i < num;i++) {
      Connection expected = new Connection();
      pool
        .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
          Assert.assertSame(expected, lease.get());
          leases.add(lease);
          latch.countDown();
        }));
      mgr.assertRequest().connect(expected, 0);
    }
    TestUtils.awaitLatch(latch);
    for (int i = 0;i < recycled.length;i++) {
      leases.get(recycled[i]).recycle();
    }
    CompletableFuture<List<Integer>> cf = new CompletableFuture<>();
    pool
      .evict(c -> true, (res, err) -> {
        if (err == null) {
          // assertEquals(num - recycled.length, pool.capacity());
          List<Integer> lst = new ArrayList<>();
          List<Connection> all = leases.stream().map(Lease::get).collect(Collectors.toList());
          res.forEach(c -> lst.add(all.indexOf(c)));
          cf.complete(lst);
        } else {
          cf.completeExceptionally(err);
        }
      });
    return cf.get();
  }

  @Test
  public void testRemoveEvicted() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 1);
    // List<Lease<Connection>> leases = new ArrayList<>();
    ContextInternal ctx = vertx.createEventLoopContext();
    CountDownLatch latch1 = new CountDownLatch(1);
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        lease.recycle();
        latch1.countDown();
      }));
    ConnectionRequest request = mgr.assertRequest();
    Connection conn = new Connection();
    request.connect(conn, 0);
    TestUtils.awaitLatch(latch1);
    CountDownLatch latch2 = new CountDownLatch(1);
    pool.evict(c -> c == conn, TestUtils.onSuccess2(l -> latch2.countDown()));
    TestUtils.awaitLatch(latch2);
    request.listener.onRemove();
    Assert.assertEquals(0, pool.size());
  }

  @Test
  public void testSynchronousEviction() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 1);
    ContextInternal ctx = vertx.createEventLoopContext();
    CountDownLatch latch1 = new CountDownLatch(1);
    CountDownLatch latch2 = new CountDownLatch(1);
    CountDownLatch latch3 = new CountDownLatch(1);
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        lease.recycle();
        latch1.countDown();
      }));
    ConnectionRequest request = mgr.assertRequest();
    Connection conn1 = new Connection();
    request.connect(conn1, 0);
    TestUtils.awaitLatch(latch1);
    Connection conn2 = new Connection();
    pool.evict(candidate -> {
      Assert.assertSame(candidate, conn1);
      pool
        .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
          Connection c2 = lease.get();
          Assert.assertSame(conn2, c2);
          latch3.countDown();
        }));
      return true;
    }, TestUtils.onSuccess2(list -> {
      latch2.countDown();
    }));
    TestUtils.awaitLatch(latch2);
    request = mgr.assertRequest();
    request.connect(conn2, 0);
    TestUtils.awaitLatch(latch3);
  }

  @Test
  public void testConnectionInProgressShouldNotBeEvicted() {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 5);
    ContextInternal ctx = vertx.createEventLoopContext();
    pool.acquire(ctx, 0, TIMEOUT, (res, err) -> {});
    mgr.assertRequest();
    pool
      .evict(c -> {
        Assert.fail();
        return false;
      }, TestUtils.onSuccess2(v -> testComplete()));
    await();
  }

  @Test
  public void testRecycleRemoveConnection() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 1);
    Connection expected = new Connection();
    CompletableFuture<Lease<Connection>> latch = new CompletableFuture<>();
    ContextInternal ctx1 = vertx.createEventLoopContext();
    pool.acquire(ctx1, 0, TIMEOUT, TestUtils.onSuccess2(latch::complete));
    ConnectionRequest request = mgr.assertRequest();
    request.connect(expected, 0);
    Lease<Connection> lease = latch.get();
    request.listener.onRemove();
    Assert.assertEquals(0, pool.size());
    lease.recycle();
    Assert.assertEquals(0, pool.size());
  }

  @Test
  public void testRecycleMultiple() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 1);
    Connection expected = new Connection();
    CompletableFuture<Lease<Connection>> latch = new CompletableFuture<>();
    ContextInternal ctx1 = vertx.createEventLoopContext();
    pool.acquire(ctx1, 0, TIMEOUT, TestUtils.onSuccess2(latch::complete));
    ConnectionRequest request = mgr.assertRequest();
    request.connect(expected, 0);
    Lease<Connection> lease = latch.get();
    lease.recycle();
    try {
      lease.recycle();
      Assert.fail();
    } catch (IllegalStateException ignore) {
    }
  }

  @Test
  public void testMaxWaiters() {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 5);
    ContextInternal ctx = vertx.createEventLoopContext();
    for (int i = 0;i < (5);i++) {
      pool
        .acquire(ctx, 0, TIMEOUT, (res, err) -> Assert.fail());
    }
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> {
        Assert.assertTrue(err instanceof ConnectionPoolTooBusyException);
        testComplete();
      }));
    await();
  }

  @Test
  public void testHeterogeneousSizes() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 5, 2 });
    ContextInternal ctx = vertx.createEventLoopContext();
    CountDownLatch latch = new CountDownLatch(5);
    for (int i = 0;i < 5;i++) {
      pool.acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> latch.countDown()));
      Connection conn = new Connection();
      mgr.assertRequest().connect(conn, 0);
    }
    TestUtils.awaitLatch(latch);
    Assert.assertEquals(10, pool.capacity());
    pool
      .acquire(ctx, 1, TIMEOUT, TestUtils.onSuccess2(lease -> {

      }));
    Assert.assertEquals(1, pool.waiters());
  }

  @Test
  public void testCapacityOvershoot() throws Exception {
    // This tests an expected outlier of the capacity bound: concurrent acquisitions bet on a
    // kind, the actual kind is known on connect success only
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 5, 1 });
    ContextInternal ctx = vertx.createEventLoopContext();
    CountDownLatch latch = new CountDownLatch(5);
    for (int i = 0;i < 5;i++) {
      pool.acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> latch.countDown()));
    }
    // The back-end establishes connections of the heavier kind: the pool temporarily exceeds
    // its maximum capacity, this is accepted
    for (int i = 0;i < 5;i++) {
      mgr.assertRequest().connect(new Connection(), 1);
    }
    TestUtils.awaitLatch(latch);
    Assert.assertEquals(5, pool.size());
    Assert.assertEquals(25, pool.capacity());
    // Nothing is created while the pool is over capacity: the next acquisition waits
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
    }));
    Assert.assertEquals(1, pool.waiters());
    Assert.assertEquals(0, pool.requests());
  }

  @Test
  public void testClose() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 2 }, 2);
    ContextInternal ctx = vertx.createEventLoopContext();
    Connection conn1 = new Connection();
    pool
      .acquire(ctx, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      }));
    waitFor(3);
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> complete()));
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> complete()));
    mgr.assertRequest().connect(conn1, 0);
    mgr.assertRequest();
    pool
      .close(TestUtils.onSuccess2(lst -> {
        Assert.assertEquals(2, lst.size());
        Assert.assertEquals(0, pool.size());
        complete();
      }));
    await();
  }

  @Test
  public void testCloseTwice() throws Exception {
    AtomicBoolean isReentrant = new AtomicBoolean();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 2 }, 2);
    CountDownLatch latch = new CountDownLatch(1);
    pool
      .close(TestUtils.onSuccess2(lst -> {
        AtomicBoolean inCallback = new AtomicBoolean();
        pool
          .close(TestUtils.onFailure2(err -> {
            isReentrant.set(inCallback.get());
            latch.countDown();
          }));
      }));
    TestUtils.awaitLatch(latch);
    Assert.assertFalse(isReentrant.get());
  }

  @Test
  public void testUseAfterClose() throws Exception {
    waitFor(3);
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    ContextInternal ctx = vertx.createEventLoopContext();
    CompletableFuture<PoolWaiter<Connection>> waiterFut = new CompletableFuture<>();
    pool.acquire(ctx, new PoolWaiter.Listener<>() {
      @Override
      public void onEnqueue(PoolWaiter<Connection> waiter) {
        waiterFut.complete(waiter);
      }
    }, 0, TIMEOUT, (res, err) -> {});
    PoolWaiter<Connection> waiter = waiterFut.get(20, TimeUnit.SECONDS);
    ConnectionRequest request = mgr.assertRequest();
    CountDownLatch latch = new CountDownLatch(1);
    pool
      .close(TestUtils.onSuccess2(lst -> {
        latch.countDown();
      }));
    TestUtils.awaitLatch(latch);
    pool.evict(c -> true, TestUtils.onFailure2(err -> complete()));
    pool.acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> complete()));
    pool.cancel(waiter, TestUtils.onFailure2(err -> complete()));
    request.connect(new Connection(), 0);
    await();
  }

  @Test
  public void testAcquireClosedConnection() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    ContextInternal context = vertx.createEventLoopContext();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(Lease::recycle));
    Connection expected = new Connection();
    ConnectionRequest request = mgr.assertRequest();
    request.connect(expected, 0);
    CountDownLatch latch1 = new CountDownLatch(1);
    CountDownLatch latch2 = new CountDownLatch(1);
    context.runOnContext(v -> {
      pool.evict(conn -> {
        // Make sure that the event-loop thread is busy and pool lock are borrowed
        latch1.countDown();
        try {
          // Wait until the acquisition and removal tasks are enqueued
          latch2.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        // When we return, the tasks will be executed by this thread
        // but the acquisition callback is a pool post action executed after the removal task is executed
        return false;
      }, (res, err) -> {});
    });
    TestUtils.awaitLatch(latch1);
    AtomicBoolean closed = new AtomicBoolean();
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        // Get not null closed connection
        Assert.assertNotNull(lease.get());
        Assert.assertTrue(closed.get());
        testComplete();
      }));
    request.listener.onRemove();
    closed.set(true);
    latch2.countDown();
    await();
  }

  @Test
  public void testConnectSuccessAfterClose() {
    testConnectResultAfterClose(true);
  }

  @Test
  public void testConnectFailureAfterClose() {
    testConnectResultAfterClose(false);
  }

  private void testConnectResultAfterClose(boolean success) {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    ContextInternal ctx = vertx.createEventLoopContext();
    AtomicInteger acquired = new AtomicInteger();
    pool
      .acquire(ctx, 0, TIMEOUT, (res, err) -> {
        Assert.assertEquals(0, acquired.getAndIncrement());
      });
    Assert.assertEquals(1, pool.size());
    ConnectionRequest request = mgr.assertRequest();
    Future<List<Future<Connection>>> closeResult = Future.future(p -> pool.close(p));
    Throwable cause = new Throwable();
    Connection expected = new Connection();
    if (success) {
      request.connect(expected, 0);
    } else {
      request.fail(cause);
    }
    Assert.assertTrue(closeResult.isComplete());
    List<Future<Connection>> connections = closeResult.result();
    Assert.assertEquals(1, connections.size());
    Assert.assertEquals(success, connections.get(0).succeeded());
    Assert.assertEquals(0, pool.size());
    if (success) {
      Assert.assertEquals(expected, connections.get(0).result());
    } else {
      Assert.assertEquals(cause, connections.get(0).cause());
    }
    waitUntil(() -> acquired.get() == 1);
  }

  @Test
  public void testCancelQueuedWaiters() throws Exception {
    waitFor(1);
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    CompletableFuture<PoolWaiter<Connection>> w = new CompletableFuture<>();
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      }));
    pool.acquire(context, new PoolWaiter.Listener<>() {
        @Override
        public void onEnqueue(PoolWaiter<Connection> waiter) {
          w.complete(waiter);
        }
      }, 0, TIMEOUT, (res, err) -> Assert.fail());
    PoolWaiter<Connection> waiter = w.get(10, TimeUnit.SECONDS);
    pool
      .cancel(waiter, TestUtils.onSuccess2(removed1 -> {
        Assert.assertTrue(removed1);
        Assert.assertEquals(0, pool.waiters());
        pool
          .cancel(waiter, TestUtils.onSuccess2(removed2 -> {
            Assert.assertFalse(removed2);
            Assert.assertEquals(0, pool.waiters());
            testComplete();
          }));
      }));
    await();
  }

  @Test
  public void testCancelWaiterBeforeConnectionSuccess() throws Exception {
    testCancelWaiterBeforeConnection(true, 0);
  }

  @Test
  public void testCancelWaiterBeforeConnectionSuccessWithExtraWaiters() throws Exception {
    testCancelWaiterBeforeConnection(true, 2);
  }

  @Test
  public void testCancelWaiterBeforeConnectionFailure() throws Exception {
    testCancelWaiterBeforeConnection(false, 0);
  }

  public void testCancelWaiterBeforeConnection(boolean success, int extra) throws Exception {
    if (!success && extra > 0) {
      throw new IllegalArgumentException();
    }
    waitFor(1);
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 1 + extra);
    CompletableFuture<PoolWaiter<Connection>> waiterLatch = new CompletableFuture<>();
    pool.acquire(context, new PoolWaiter.Listener<>() {
        @Override
        public void onEnqueue(PoolWaiter<Connection> waiter) {
          waiterLatch.complete(waiter);
        }
      }, 0, TIMEOUT, (res, err) -> Assert.fail());
    waiterLatch.get(10, TimeUnit.SECONDS);
    CountDownLatch enqueuedLatch = new CountDownLatch(extra);
    CountDownLatch recycledLatch = new CountDownLatch(extra);
    for (int i = 0; i < extra; i++) {
      pool.acquire(context, new PoolWaiter.Listener<>() {
          @Override
          public void onEnqueue(PoolWaiter<Connection> waiter) {
            enqueuedLatch.countDown();
          }
        }, 0, TIMEOUT, TestUtils.onSuccess2(conn -> {
          conn.recycle();
          recycledLatch.countDown();
        }));
    }
    TestUtils.awaitLatch(enqueuedLatch);
    ConnectionRequest request = mgr.assertRequest();
    CountDownLatch latch = new CountDownLatch(1);
    pool
      .cancel(waiterLatch.get(10, TimeUnit.SECONDS), TestUtils.onSuccess2(removed -> {
        Assert.assertTrue(removed);
        latch.countDown();
      }));
    TestUtils.awaitLatch(latch);
    if (success) {
      request.connect(new Connection(), 0);
    } else {
      request.fail(new Throwable());
    }
    TestUtils.awaitLatch(recycledLatch);
    // Check we can acquire the same connection again
    CountDownLatch doneLatch = new CountDownLatch(extra);
    for (int i = 0;i < extra;i++) {
      pool
        .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(conn -> {
          doneLatch.countDown();
          conn.recycle();
        }));
    }
    TestUtils.awaitLatch(doneLatch);
  }

  @Test
  public void testCancelWaiterAfterConnectionSuccess() throws Exception {
    testCancelWaiterAfterConnectionSuccess(true);
  }

  @Test
  public void testCancelWaiterAfterConnectionFailure() throws Exception {
    testCancelWaiterAfterConnectionSuccess(false);
  }

  public void testCancelWaiterAfterConnectionSuccess(boolean success) throws Exception {
    waitFor(1);
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 1);
    CompletableFuture<PoolWaiter<Connection>> w = new CompletableFuture<>();
    CountDownLatch latch = new CountDownLatch(1);
    pool.acquire(context, new PoolWaiter.Listener<>() {
        @Override
        public void onEnqueue(PoolWaiter<Connection> waiter) {
          w.complete(waiter);
        }
      }, 0, TIMEOUT, (res, err) -> {
        latch.countDown();
      });
    w.get(10, TimeUnit.SECONDS);
    ConnectionRequest request = mgr.assertRequest();
    if (success) {
      request.connect(new Connection(), 0);
    } else {
      request.fail(new Throwable());
    }
    TestUtils.awaitLatch(latch);
    pool
      .cancel(w.get(10, TimeUnit.SECONDS), TestUtils.onSuccess2(removed -> {
        Assert.assertFalse(removed);
        testComplete();
      }));
    await();
  }

  @Test
  public void testCancelWaiterDispatchedByRecycle() throws Exception {
    waitFor(1);
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[]{1});

    // Step 1: Acquire and establish a connection
    CountDownLatch connectedLatch = new CountDownLatch(1);
    AtomicReference<Lease<Connection>> leaseRef = new AtomicReference<>();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      leaseRef.set(lease);
      connectedLatch.countDown();
    }));
    mgr.assertRequest().connect(new Connection(), 0);
    TestUtils.awaitLatch(connectedLatch);

    // Step 2: Queue a second waiter (pool is at capacity)
    CompletableFuture<PoolWaiter<Connection>> waiterFut = new CompletableFuture<>();
    pool.acquire(context, new PoolWaiter.Listener<>() {
      @Override
      public void onEnqueue(PoolWaiter<Connection> waiter) {
        waiterFut.complete(waiter);
      }
    }, 0, TIMEOUT, (res, err) -> {
    });
    PoolWaiter<Connection> waiter = waiterFut.get(10, TimeUnit.SECONDS);
    Assert.assertEquals(1, pool.waiters());

    // Step 3: Recycle the first lease - dispatches connection to the queued waiter
    leaseRef.get().recycle();

    // Step 4: Cancel the waiter after recycle dispatched it - should return false
    pool.cancel(waiter, TestUtils.onSuccess2(cancelled -> {
      Assert.assertFalse(cancelled);
      testComplete();
    }));
    await();
  }

  @Test
  public void testConnectionSelector() throws Exception {
    waitFor(1);
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    Connection conn1 = new Connection();
    ConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 2 })
      .withConnectionSelector((waiter, list) -> {
        if (list.isEmpty()) {
          return null;
        }
        Assert.assertEquals(1, list.size());
        PoolConnection<Connection> pooled = list.get(0);
        Assert.assertEquals(1, pooled.available());
        Assert.assertEquals(1, pooled.concurrency());
        Assert.assertSame(conn1, pooled.get());
        Assert.assertSame(context.nettyEventLoop(), pooled.context().nettyEventLoop());
        Assert.assertSame(context, waiter.context());
        return pooled;
      })
      .build();
    CountDownLatch latch1 = new CountDownLatch(1);
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        lease.recycle();
        latch1.countDown();
      }));
    mgr.assertRequest().connect(conn1, 0);
    TestUtils.awaitLatch(latch1);
    pool
      .acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        testComplete();
      }));
    await();
  }

  @Test
  public void testDefaultSelector() throws Exception {
    ContextImpl context1 = (ContextImpl) vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 10 }, 10);
    CountDownLatch latch1 = new CountDownLatch(1);
    pool
      .acquire(context1, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        lease.recycle();
        latch1.countDown();
      }));
    Connection expected = new Connection();
    Assert.assertEquals(1, pool.requests());
    ConnectionRequest request = mgr.assertRequest();
    request.connect(expected, 0);
    TestUtils.awaitLatch(latch1);
    CountDownLatch latch2 = new CountDownLatch(1);
    pool
      .acquire(context1, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertEquals(expected, lease.get());
        lease.recycle();
        latch2.countDown();
      }));
    TestUtils.awaitLatch(latch2);
    CountDownLatch latch3 = new CountDownLatch(1);
    ContextInternal context2 = vertx
      .contextBuilder()
      .withEventLoop(context1.nettyEventLoop())
      .withWorkerPool(context1.workerPool())
      .withClassLoader(context1.classLoader())
      .build();
    pool
      .acquire(context2, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
        Assert.assertEquals(expected, lease.get());
        lease.recycle();
        latch3.countDown();
      }));
    TestUtils.awaitLatch(latch3);
  }

  @Test
  public void testDefaultContextProviderUnwrap() {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 10 }, 10);
    pool
      .acquire(context.duplicate(), 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      }));
    Assert.assertEquals(1, pool.requests());
    ConnectionRequest request = mgr.assertRequest();
    Assert.assertSame(context.nettyEventLoop(), request.context.nettyEventLoop());
  }

  @Test
  public void testDefaultContextProviderReusesSameEventLoop() {
    ContextInternal context = vertx.createWorkerContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 10 }, 10);
    pool
      .acquire(context.duplicate(), 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      }));
    Assert.assertEquals(1, pool.requests());
    ConnectionRequest request = mgr.assertRequest();
    Assert.assertSame(context.nettyEventLoop(), request.context.nettyEventLoop());
  }

  @Test
  public void testPostTasksTrampoline() throws Exception {
    int numAcquires = 5;
    AtomicReference<ConnectionPool<Connection>> ref = new AtomicReference<>();
    ContextInternal ctx = vertx.createEventLoopContext();
    List<Integer> res = Collections.synchronizedList(new LinkedList<>());
    AtomicInteger seq = new AtomicInteger();
    CountDownLatch latch = new CountDownLatch(1 + numAcquires);
    int[] count = new int[1];
    ConnectionPool<Connection> pool = pool(new PoolConnector<Connection>() {
      int reentrancy = 0;
      @Override
      public Future<ConnectResult<Connection>> connect(ContextInternal context, Listener listener) {
        Assert.assertEquals(0, reentrancy++);
        try {
          int val = count[0]++;
          if (val == 0) {
            // Queue extra requests
            for (int i = 0;i < numAcquires;i++) {
              int num = seq.getAndIncrement();
              ref
                .get()
                .acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> {
                  res.add(num);
                  latch.countDown();
                }));
            }
            Assert.assertEquals(1, count[0]);
          }
          return Future.failedFuture("failure");
        } finally {
          reentrancy--;
        }
      }
    }, new int[]{1}, 1 + numAcquires);
    ref.set(pool);
    ctx.runOnContext(v -> {
      int num = seq.getAndIncrement();
      pool
        .acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> {
          res.add(num);
          latch.countDown();
        }));
    });
    TestUtils.awaitLatch(latch);
    Assert.assertEquals(1 + numAcquires, count[0]);
    List<Integer> expected = IntStream.range(0, numAcquires + 1).boxed().collect(Collectors.toList());
    Assert.assertEquals(expected, res);
  }

  @Test
  public void testConcurrentPostTasksTrampoline() throws Exception {
    AtomicReference<ConnectionPool<Connection>> ref1 = new AtomicReference<>();
    AtomicReference<ConnectionPool<Connection>> ref2 = new AtomicReference<>();
    ContextInternal ctx = vertx.createEventLoopContext();
    List<Integer> res = Collections.synchronizedList(new LinkedList<>());
    CountDownLatch latch = new CountDownLatch(4);
    ConnectionPool<Connection> pool1 = pool(new PoolConnector<>() {
      int count = 0;
      int reentrancy = 0;
      @Override
      public Future<ConnectResult<Connection>> connect(ContextInternal context, Listener listener) {
        Assert.assertEquals(0, reentrancy++);
        try {
          int val = count++;
          if (val == 0) {
            ref1
              .get()
              .acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> {
              res.add(1);
              latch.countDown();
            }));
            ref2
              .get()
              .acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> {
                res.add(2);
                latch.countDown();
              }));
          }
          return Future.failedFuture("failure");
        } finally {
          reentrancy--;
        }
      }
    }, new int[]{1}, 2);
    ConnectionPool<Connection> pool2 = pool(new PoolConnector<>() {
      int count = 0;
      int reentrancy = 0;
      @Override
      public Future<ConnectResult<Connection>> connect(ContextInternal context, Listener listener) {
        Assert.assertEquals(0, reentrancy++);
        try {
          int val = count++;
          if (val == 0) {
            ref2
              .get()
              .acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> {
                res.add(3);
                latch.countDown();
              }));
            ref1
              .get()
              .acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> {
                res.add(4);
                latch.countDown();
              }));
          }
          return Future.failedFuture("failure");
        } finally {
          reentrancy--;
        }
      }
    }, new int[]{1}, 2);
    ref1.set(pool1);
    ref2.set(pool2);
    pool1.acquire(ctx, 0, TIMEOUT, TestUtils.onFailure2(err -> res.add(0)));
    TestUtils.awaitLatch(latch);
//    assertEquals(Arrays.asList(0, 2, 1, 3, 4), res);
  }

  static class Connection {
    boolean valid = true;
    boolean closed;
    public Connection() {
    }
  }

  static class ConnectionRequest {
    final ContextInternal context;
    final PoolConnector.Listener listener;
    final Promise<ConnectResult<Connection>> completion;
    private int concurrency;
    private Connection connection;
    ConnectionRequest(ContextInternal context, PoolConnector.Listener listener, Promise<ConnectResult<Connection>> completion) {
      this.context = context;
      this.listener = listener;
      this.completion = completion;
      this.concurrency = 1;
    }
    void connect(Connection connection, int type) {
      if (this.connection != null) {
        throw new IllegalStateException();
      }
      this.connection = connection;
      completion.handle(Future.succeededFuture(new ConnectResult<>(connection, concurrency, type)));
    }
    ConnectionRequest concurrency(int value) {
      if (value < concurrency) {
        if (connection != null) {
          throw new IllegalStateException();
        }
        concurrency = value;
      } else {
        concurrency = value;
        listener.onConcurrencyChange(concurrency);
      }
      return this;
    }

    public void fail(Throwable cause) {
      completion.handle(Future.failedFuture(cause));
    }
  }

  @Test
  public void testMaxWaitersDoesNotBoundConnectionCreation() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 }, 0);
    Connection expected = new Connection();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(expected, lease.get());
      // The pool is full and waiting is not permitted
      pool.acquire(context, 0, TIMEOUT, TestUtils.onFailure2(err -> {
        Assert.assertTrue(err instanceof ConnectionPoolTooBusyException);
        testComplete();
      }));
    }));
    mgr.assertRequest().connect(expected, 0);
    await();
  }

  class ConnectionManager implements PoolConnector<Connection> {

    private final Queue<ConnectionRequest> requests = new ArrayBlockingQueue<>(100);

    @Override
    public Future<ConnectResult<Connection>> connect(ContextInternal context, Listener listener) {
      Promise<ConnectResult<Connection>> promise = Promise.promise();
      requests.add(new ConnectionRequest(context, listener, promise));
      return promise.future();
    }

    @Override
    public void close(Connection connection) {
      connection.closed = true;
    }

    ConnectionRequest assertRequest() {
      ConnectionRequest request = requests.poll();
      Assert.assertNotNull(request);
      return request;
    }

    void assertNoRequest() {
      Assert.assertNull(requests.peek());
    }

    boolean hasRequest() {
      return requests.peek() != null;
    }
  }


  @Test
  public void testStaleConnectionEviction() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    // The checker owns the whole connection validity
    ConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 2 })
      .withConnectionChecker(conn -> conn.valid)
      .build();
    Connection conn1 = new Connection();
    Connection conn2 = new Connection();
    CountDownLatch latch = new CountDownLatch(2);
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      lease.recycle();
      latch.countDown();
    }));
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      lease.recycle();
      latch.countDown();
    }));
    mgr.assertRequest().connect(conn1, 0);
    mgr.assertRequest().connect(conn2, 0);
    TestUtils.awaitLatch(latch);
    // A refresh does not evict valid connections
    pool.refresh();
    Assert.assertEquals(2, pool.size());
    Assert.assertFalse(conn1.closed);
    Assert.assertFalse(conn2.closed);
    // A refresh evicts stale connections
    conn1.valid = false;
    pool.refresh();
    assertWaitUntil(() -> pool.size() == 1);
    Assert.assertTrue(conn1.closed);
    Assert.assertFalse(conn2.closed);
    Assert.assertEquals(1, pool.capacity());
    // Borrowing evicts stale connections before serving: the acquisition gets a fresh connection
    conn2.valid = false;
    Connection conn3 = new Connection();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(conn3, lease.get());
      Assert.assertTrue(conn2.closed);
      testComplete();
    }));
    mgr.assertRequest().connect(conn3, 0);
    await();
  }

  @Test
  public void testInvalidConnectionRetainedWhileBusy() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 2 })
      .withConnectionChecker(conn -> conn.valid)
      .build();
    Connection conn = new Connection();
    AtomicReference<Lease<Connection>> leaseRef = new AtomicReference<>();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(leaseRef::set));
    mgr.assertRequest().connect(conn, 0);
    assertWaitUntil(() -> leaseRef.get() != null);
    // A busy connection finishes its leases
    conn.valid = false;
    pool.refresh();
    Assert.assertEquals(1, pool.size());
    Assert.assertFalse(conn.closed);
    // Once idle it is evicted
    leaseRef.get().recycle();
    assertWaitUntil(() -> pool.size() == 0);
    Assert.assertTrue(conn.closed);
    mgr.assertNoRequest();
  }

  @Test
  public void testConnectionRotation() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 2 })
      .withMinSizes(new int[] { 1 })
      .withContextSupplier(() -> context)
      .withConnectRetryDelay(Duration.ofSeconds(10))
      .withConnectionChecker(conn -> conn.valid)
      .build();
    pool.refresh();
    Connection conn1 = new Connection();
    mgr.assertRequest().connect(conn1, 0);
    assertWaitUntil(() -> pool.size() == 1);
    // Evicting the invalid connection refills the floor in the same round: rotation
    conn1.valid = false;
    pool.refresh();
    Connection conn2 = new Connection();
    mgr.assertRequest().connect(conn2, 0);
    Assert.assertTrue(conn1.closed);
    assertWaitUntil(() -> pool.size() == 1);
    mgr.assertNoRequest();
  }

  @Test
  public void testConnectRetryDelay() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    DefaultConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 1 })
      .withMaxWaiters(10)
      .withConnectRetryDelay(Duration.ofMillis(20))
      .build();
    pool.acquire(context, 0, TIMEOUT, (res, err) -> {
      // Fails with the connect failure
    });
    AtomicBoolean served = new AtomicBoolean();
    Connection expected = new Connection();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(expected, lease.get());
      served.set(true);
    }));
    mgr.assertRequest().fail(new Exception("not yet"));
    // The connect attempts are suspended
    pool.refresh();
    mgr.assertNoRequest();
    // Until the delay has passed
    assertWaitUntil(() -> {
      pool.refresh();
      return mgr.hasRequest();
    });
    mgr.assertRequest().connect(expected, 0);
    assertWaitUntil(served::get);
  }

  @Test
  public void testConnectSuccessClearsRetryDelay() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    DefaultConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 2 })
      .withMaxWaiters(10)
      .withConnectRetryDelay(Duration.ofSeconds(10))
      .build();
    pool.acquire(context, 0, TIMEOUT, (res, err) -> {
      // Fails with the connect failure
    });
    Connection conn1 = new Connection();
    AtomicBoolean served = new AtomicBoolean();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(conn1, lease.get());
      served.set(true);
    }));
    ConnectionRequest request1 = mgr.assertRequest();
    ConnectionRequest request2 = mgr.assertRequest();
    // The failure triggers the delay
    request1.fail(new Exception("failure"));
    mgr.assertNoRequest();
    // A third acquisition falls in the wait queue, the delay suspends the connect
    Connection conn2 = new Connection();
    AtomicBoolean served2 = new AtomicBoolean();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(conn2, lease.get());
      served2.set(true);
    }));
    mgr.assertNoRequest();
    // The success clears the delay: it serves the covered waiter and connects for the waiting one
    request2.connect(conn1, 0);
    assertWaitUntil(served::get);
    mgr.assertRequest().connect(conn2, 0);
    assertWaitUntil(served2::get);
  }

  static class EventListener implements PoolWaiter.Listener<Connection> {
    final List<String> events = Collections.synchronizedList(new ArrayList<>());
    volatile PoolWaiter<Connection> waiter;
    @Override
    public void onEnqueue(PoolWaiter<Connection> w) {
      waiter = w;
      events.add("enqueue");
    }
    @Override
    public void onDequeue(PoolWaiter<Connection> w, boolean timeout) {
      events.add(timeout ? "timeout" : "dequeue");
    }
  }

  @Test
  public void testListenerServedByConnect() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    EventListener listener = new EventListener();
    // The acquisition waits covered by its own connect: the connect success dequeues it
    pool.acquire(context, listener, 0, TIMEOUT, (res, err) -> listener.events.add("settled"));
    mgr.assertRequest().connect(new Connection(), 0);
    assertWaitUntil(() -> listener.events.contains("settled"));
    Assert.assertEquals(Arrays.asList("enqueue", "dequeue", "settled"), listener.events);
  }

  @Test
  public void testListenerConnectFailureSignalsDequeue() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    EventListener listener = new EventListener();
    pool.acquire(context, listener, 0, TIMEOUT, (res, err) -> listener.events.add("settled"));
    // The connect failure fails the head of the wait queue
    mgr.assertRequest().fail(new Exception("failure"));
    assertWaitUntil(() -> listener.events.contains("settled"));
    Assert.assertEquals(Arrays.asList("enqueue", "dequeue", "settled"), listener.events);
  }

  @Test
  public void testListenerCloseSignalsDequeue() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    pool.acquire(context, 0, TIMEOUT, (res, err) -> {
    });
    mgr.assertRequest();
    EventListener listener = new EventListener();
    pool.acquire(context, listener, 0, TIMEOUT, (res, err) -> listener.events.add("settled"));
    assertWaitUntil(() -> listener.events.contains("enqueue"));
    pool.close((res, err) -> {
    });
    assertWaitUntil(() -> listener.events.contains("settled"));
    Assert.assertEquals(Arrays.asList("enqueue", "dequeue", "settled"), listener.events);
  }

  @Test
  public void testListenerGrantSignalsDequeue() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    AtomicReference<Lease<Connection>> leaseRef = new AtomicReference<>();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(leaseRef::set));
    mgr.assertRequest().connect(new Connection(), 0);
    assertWaitUntil(() -> leaseRef.get() != null);
    EventListener listener = new EventListener();
    pool.acquire(context, listener, 0, TIMEOUT, (res, err) -> listener.events.add("settled"));
    assertWaitUntil(() -> listener.events.contains("enqueue"));
    // The recycled connection serves the waiter
    leaseRef.get().recycle();
    assertWaitUntil(() -> listener.events.contains("settled"));
    Assert.assertEquals(Arrays.asList("enqueue", "dequeue", "settled"), listener.events);
  }

  @Test
  public void testListenerCancelSignalsDequeue() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    pool.acquire(context, 0, TIMEOUT, (res, err) -> {
    });
    mgr.assertRequest();
    EventListener listener = new EventListener();
    pool.acquire(context, listener, 0, TIMEOUT, (res, err) -> listener.events.add("settled"));
    assertWaitUntil(() -> listener.waiter != null);
    AtomicBoolean cancelled = new AtomicBoolean();
    pool.cancel(listener.waiter, TestUtils.onSuccess2(cancelled::set));
    assertWaitUntil(cancelled::get);
    Assert.assertEquals(Arrays.asList("enqueue", "dequeue"), listener.events);
  }

  @Test
  public void testListenerTimeoutSignalsDequeue() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      // The connection is held, the next acquisition waits
    }));
    mgr.assertRequest().connect(new Connection(), 0);
    EventListener listener = new EventListener();
    pool.acquire(context, listener, 0, Duration.ofMillis(20), (res, err) -> Assert.fail());
    assertWaitUntil(() -> {
      pool.refresh();
      return listener.events.contains("timeout");
    });
    Assert.assertEquals(Arrays.asList("enqueue", "timeout"), listener.events);
  }

  @Test
  public void testAcquireTimeoutRequired() throws Exception {
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    ContextInternal context = vertx.createEventLoopContext();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    pool.acquire(context, 0, null, (res, err) -> failure.set(err));
    assertWaitUntil(() -> failure.get() instanceof IllegalArgumentException);
    failure.set(null);
    pool.acquire(context, 0, Duration.ZERO, (res, err) -> failure.set(err));
    assertWaitUntil(() -> failure.get() instanceof IllegalArgumentException);
    failure.set(null);
    pool.acquire(context, 0, Duration.ofSeconds(-1), (res, err) -> failure.set(err));
    assertWaitUntil(() -> failure.get() instanceof IllegalArgumentException);
    mgr.assertNoRequest();
  }

  @Test
  public void testKindChange() {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 5, 1 });
    Connection conn1 = new Connection();
    AtomicBoolean served = new AtomicBoolean();
    pool.acquire(context, 1, TIMEOUT, TestUtils.onSuccess2(lease -> {
      served.set(true);
    }));
    ConnectionRequest request1 = mgr.assertRequest();
    // A second acquisition waits: the pool is at capacity
    Connection conn2 = new Connection();
    AtomicBoolean served2 = new AtomicBoolean();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(conn2, lease.get());
      served2.set(true);
    }));
    request1.connect(conn1, 1);
    assertWaitUntil(served::get);
    mgr.assertNoRequest();
    // The kind change returns the capacity: the pool connects for the waiting acquisition
    request1.listener.onKindChange(0);
    mgr.assertRequest().connect(conn2, 0);
    assertWaitUntil(served2::get);
  }

  @Test
  public void testAcquireTimeout() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    Connection conn1 = new Connection();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      // The connection is held, the next acquisition waits
    }));
    mgr.assertRequest().connect(conn1, 0);
    AtomicBoolean timedOut = new AtomicBoolean();
    pool.acquire(context, new PoolWaiter.Listener<>() {
      @Override
      public void onDequeue(PoolWaiter<Connection> waiter, boolean timeout) {
        timedOut.set(timeout);
      }
    }, 0, Duration.ofMillis(20), (res, err) -> Assert.fail());
    assertWaitUntil(() -> pool.waiters() == 1);
    assertWaitUntil(() -> {
      pool.refresh();
      return timedOut.get();
    });
    Assert.assertEquals(0, pool.waiters());
  }


  @Test
  public void testConnectFailureRetainsWaiterTimeout() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    ConnectionPool<Connection> pool = pool(mgr, new int[] { 1 });
    // A first acquisition connects
    AtomicBoolean failed = new AtomicBoolean();
    pool.acquire(context, 0, TIMEOUT, (res, err) -> {
      if (err != null) {
        failed.set(true);
      }
    });
    ConnectionRequest request = mgr.assertRequest();
    // A second acquisition waits with a deadline, a third one waits
    AtomicBoolean timedOut = new AtomicBoolean();
    pool.acquire(context, new PoolWaiter.Listener<>() {
      @Override
      public void onDequeue(PoolWaiter<Connection> waiter, boolean timeout) {
        timedOut.set(timeout);
      }
    }, 0, Duration.ofMillis(10), (res, err) -> {
    });
    pool.acquire(context, 0, TIMEOUT, (res, err) -> {
    });
    Thread.sleep(20);
    // The connect failure opens the round: the timed out waiter eviction and the connect failure
    // policy are both signalled
    request.fail(new Exception("failure"));
    assertWaitUntil(failed::get);
    Assert.assertTrue(timedOut.get());
  }

  @Test
  public void testMinSizeRequiresConnectRetryDelay() {
    ConnectionManager mgr = new ConnectionManager();
    try {
      DefaultConnectionPool.builder(mgr)
        .withMaxSizes(new int[] { 5 })
        .withMinSizes(new int[] { 1 })
        .withContextSupplier(() -> vertx.createEventLoopContext())
        .build();
      Assert.fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  @Test
  public void testMinSize() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    DefaultConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 5 })
      .withMinSizes(new int[] { 3 })
      .withContextSupplier(() -> context)
      .withConnectRetryDelay(Duration.ofSeconds(10))
      .build();
    // The floor is satisfied one connection at a time from the first execution round, extra
    // refreshes do not trigger extra connect requests while one is in flight
    pool.refresh();
    pool.refresh();
    pool.refresh();
    ConnectionRequest request = mgr.assertRequest();
    mgr.assertNoRequest();
    request.connect(new Connection(), 0);
    mgr.assertRequest().connect(new Connection(), 0);
    mgr.assertRequest().connect(new Connection(), 0);
    mgr.assertNoRequest();
    assertWaitUntil(() -> pool.size() == 3);
    // An acquisition is served from the pooled connections
    AtomicBoolean served = new AtomicBoolean();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      served.set(true);
    }));
    assertWaitUntil(served::get);
    mgr.assertNoRequest();
  }

  @Test
  public void testMinSizeCoversWaiter() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    DefaultConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 5 })
      .withMinSizes(new int[] { 1 })
      .withContextSupplier(() -> context)
      .withConnectRetryDelay(Duration.ofSeconds(10))
      .build();
    pool.refresh();
    ConnectionRequest request = mgr.assertRequest();
    // A waiter arriving while the floor connect is in flight is covered by it
    Connection expected = new Connection();
    AtomicBoolean served = new AtomicBoolean();
    pool.acquire(context, 0, TIMEOUT, TestUtils.onSuccess2(lease -> {
      Assert.assertSame(expected, lease.get());
      served.set(true);
    }));
    mgr.assertNoRequest();
    request.connect(expected, 0);
    assertWaitUntil(served::get);
    Assert.assertEquals(1, pool.size());
  }

  @Test
  public void testMinSizeConnectRetryDelay() throws Exception {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    DefaultConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(new int[] { 5 })
      .withMinSizes(new int[] { 1 })
      .withContextSupplier(() -> context)
      .withConnectRetryDelay(Duration.ofMillis(20))
      .build();
    pool.refresh();
    mgr.assertRequest().fail(new Exception("not yet"));
    // The failure suspends the floor
    pool.refresh();
    mgr.assertNoRequest();
    // Until the delay has passed
    assertWaitUntil(() -> {
      pool.refresh();
      return mgr.hasRequest();
    });
    // The retry fails: the floor is suspended again
    mgr.assertRequest().fail(new Exception("not yet"));
    pool.refresh();
    mgr.assertNoRequest();
    // The next retry succeeds
    assertWaitUntil(() -> {
      pool.refresh();
      return mgr.hasRequest();
    });
    Connection conn = new Connection();
    mgr.assertRequest().connect(conn, 0);
    assertWaitUntil(() -> pool.size() == 1);
  }

  @Test
  public void testMinCapacity() {
    // HTTP/1 floor: an HTTP/1 back-end converges to the minimum connections one at a time,
    // a single HTTP/2 connection satisfies the floor without overshooting
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 3, 0 }, 0, 0, 3, 3);
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 3, 0 }, 0, 1, 1, 5);
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 3, 0 }, 1, 0, 3, 3);
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 3, 0 }, 1, 1, 1, 5);
    // HTTP/2 floor: an HTTP/1 back-end converges from below to the equivalent capacity, an
    // HTTP/2 back-end is satisfied by one connection
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 0, 1 }, 0, 0, 5, 5);
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 0, 1 }, 0, 1, 1, 5);
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 0, 1 }, 1, 0, 5, 5);
    assertMinCapacity(new int[] { 5, 1 }, new int[] { 0, 1 }, 1, 1, 1, 5);
  }

  private void assertMinCapacity(int[] maxSizes, int[] minSizes, int defaultKind, int connectKind,
                                 int expectedSize, int expectedCapacity) {
    ContextInternal context = vertx.createEventLoopContext();
    ConnectionManager mgr = new ConnectionManager();
    DefaultConnectionPool<Connection> pool = DefaultConnectionPool.builder(mgr)
      .withMaxSizes(maxSizes)
      .withMinSizes(minSizes)
      .withDefaultKind(defaultKind)
      .withContextSupplier(() -> context)
      .withConnectRetryDelay(Duration.ofSeconds(10))
      .build();
    while (true) {
      pool.refresh();
      if (!mgr.hasRequest()) {
        break;
      }
      mgr.assertRequest().connect(new Connection(), connectKind);
    }
    Assert.assertEquals(expectedSize, pool.size());
    Assert.assertEquals(expectedCapacity, pool.capacity());
  }

}
