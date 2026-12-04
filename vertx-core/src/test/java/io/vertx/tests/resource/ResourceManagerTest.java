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
package io.vertx.tests.resource;

import io.vertx.core.Future;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.resource.ResourceManager;
import io.vertx.core.internal.resource.ManagedResource;
import io.vertx.test.core.Repeat;
import io.vertx.test.core.VertxTestBase;
import org.junit.Test;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class ResourceManagerTest extends VertxTestBase {

  private static final Object TEST_KEY = new Object();

  public Future<Resource> getResource(ContextInternal ctx, ResourceManager<Object, AsyncResource> mgr, Function<Object, AsyncResource> provider, Object key) {
    return mgr.withResourceAsync(key, provider, (endpoint, created) -> endpoint.acquire(ctx, 0L));
  }

  static abstract class AsyncResource extends ManagedResource {
    public abstract Future<Resource> acquire(ContextInternal ctx, long timeout);
  }

  static abstract class SyncResource extends ManagedResource {
    public abstract Resource acquire();
  }

  static class TrackedResource extends ManagedResource {
    boolean disposed;
    boolean closed;
    void retain() {
      incRefCount();
    }
    void release() {
      decRefCount();
    }
    @Override
    protected void cleanup() {
      disposed = true;
    }
    @Override
    protected void handleClose() {
      closed = true;
    }
  }

  @Test
  public void testAcquireSuccess() {
    testAcquire(true);
  }

  @Test
  public void testAcquireFailure() {
    testAcquire(false);
  }

  private void testAcquire(boolean success) {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    Resource result = new Resource();
    Throwable failure = new Throwable();
    Function<Object, AsyncResource> provider = key -> new AsyncResource() {
      @Override
      public Future<Resource> acquire(ContextInternal ctx1, long timeout) {
        incRefCount();
        if (success) {
          return ctx1.succeededFuture(result);
        } else {
          return ctx1.failedFuture(failure);
        }
      }
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    getResource(ctx, mgr, provider, TEST_KEY).onComplete(ar -> {
      if (ar.succeeded()) {
        assertTrue(success);
        assertSame(result, ar.result());
      } else {
        assertFalse(success);
        assertSame(failure, ar.cause());
      }
      testComplete();
    });
    await();
  }

  @Test
  public void testRevalidate() {
    Resource expected1 = new Resource();
    Resource expected2 = new Resource();
    ResourceManager<Object, SyncResource> mgr = new ResourceManager<>();
    SyncResource mr1 = new SyncResource() {
      @Override
      public Resource acquire() {
        return expected1;
      }
    };
    SyncResource mr2 = new SyncResource() {
      @Override
      public Resource acquire() {
        return expected2;
      }
    };
    BiFunction<SyncResource, Boolean, Resource> extractor = (resource, created) -> resource.acquire();
    Function<Object, SyncResource> failer = key -> {
      throw new UnsupportedOperationException();
    };
    Resource res = mgr.withResource(TEST_KEY, key -> mr1, Function.identity(), extractor);
    assertSame(expected1, res);
    res = mgr.withResource(TEST_KEY, failer, Function.identity(), extractor);
    assertSame(expected1, res);
    res = mgr.withResource(TEST_KEY, failer, Function.identity(), extractor);
    assertSame(expected1, res);
    res = mgr.withResource(TEST_KEY, failer, mr -> mr2, extractor);
    assertSame(expected2, res);
    res = mgr.withResource(TEST_KEY, failer, Function.identity(), extractor);
    assertSame(expected2, res);
  }

  @Test
  public void testReplace() {
    ResourceManager<Object, TrackedResource> mgr = new ResourceManager<>();
    TrackedResource r1 = new TrackedResource();
    TrackedResource r2 = new TrackedResource();
    Function<Object, TrackedResource> failer = key -> {
      throw new UnsupportedOperationException();
    };
    assertSame(r1, mgr.withResource(TEST_KEY, key -> {
      r1.retain();
      return r1;
    }, Function.identity(), (resource, created) -> resource));
    r2.retain();
    assertTrue(mgr.replace(TEST_KEY, r1, r2));
    assertEquals(1, mgr.size());
    // Disposing the replaced resource does not remove the replacement
    r1.release();
    assertTrue(r1.disposed);
    assertEquals(1, mgr.size());
    assertSame(r2, mgr.withResource(TEST_KEY, failer, Function.identity(), (resource, created) -> resource));
    // The replacement cleaner removes it
    r2.release();
    assertTrue(r2.disposed);
    assertEquals(0, mgr.size());
  }

  @Test
  public void testReplaceMismatch() {
    ResourceManager<Object, TrackedResource> mgr = new ResourceManager<>();
    TrackedResource r1 = new TrackedResource();
    TrackedResource r2 = new TrackedResource();
    TrackedResource r3 = new TrackedResource();
    Function<Object, TrackedResource> failer = key -> {
      throw new UnsupportedOperationException();
    };
    assertSame(r1, mgr.withResource(TEST_KEY, key -> {
      r1.retain();
      return r1;
    }, Function.identity(), (resource, created) -> resource));
    r3.retain();
    assertFalse(mgr.replace(TEST_KEY, r2, r3));
    assertSame(r1, mgr.withResource(TEST_KEY, failer, Function.identity(), (resource, created) -> resource));
    // Disposing the rejected replacement leaves the mapping intact
    r3.release();
    assertTrue(r3.disposed);
    assertEquals(1, mgr.size());
  }

  @Test
  public void testReplaceAfterClose() {
    ResourceManager<Object, TrackedResource> mgr = new ResourceManager<>();
    TrackedResource r1 = new TrackedResource();
    TrackedResource r2 = new TrackedResource();
    assertSame(r1, mgr.withResource(TEST_KEY, key -> {
      r1.retain();
      return r1;
    }, Function.identity(), (resource, created) -> resource));
    mgr.close();
    assertTrue(r1.closed);
    r2.retain();
    assertTrue(mgr.replace(TEST_KEY, r1, r2));
    assertTrue(r2.closed);
  }

  @Test
  public void testDisposeAfterResourceClose() {
    testDispose(true);
  }

  @Test
  public void testDisposeAfterCallback() {
    testDispose(false);
  }

  private void testDispose(boolean closeConnectionAfterCallback) {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    Resource expected = new Resource();
    AtomicReference<Runnable> postCheck = new AtomicReference<>();
    boolean[] disposed = new boolean[1];
    Function<Object, AsyncResource> provider = key -> new AsyncResource() {
      @Override
      public Future<Resource> acquire(ContextInternal ctx1, long timeout) {
        incRefCount();
        if (closeConnectionAfterCallback) {
          postCheck.set(() -> {
            assertFalse(disposed[0]);
            decRefCount();
            assertTrue(disposed[0]);
          });
          return ctx1.succeededFuture(expected);
        } else {
          decRefCount();
          assertFalse(disposed[0]);
          postCheck.set(() -> {
            assertTrue(disposed[0]);
          });
          return ctx1.succeededFuture(expected);
        }
      }

      @Override
      protected void cleanup() {
        disposed[0] = true;
      }
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    getResource(ctx, mgr, provider, TEST_KEY).onComplete(onSuccess(conn -> {
      assertEquals(expected, conn);
      postCheck.get().run();
    }));
    waitUntil(() -> disposed[0]);
  }

  @Test
  public void testCloseManager() throws Exception {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    Resource expected = new Resource();
    boolean[] disposed = new boolean[1];
    Function<Object, AsyncResource> provider = key -> new AsyncResource() {
      @Override
      public Future<Resource> acquire(ContextInternal ctx1, long timeout) {
        incRefCount();
        return ctx1.succeededFuture(expected);
      }

      @Override
      protected void cleanup() {
        disposed[0] = true;
      }

      @Override
      protected void handleClose() {
        decRefCount();
      }
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    CountDownLatch latch = new CountDownLatch(1);
    getResource(ctx, mgr, provider, TEST_KEY).onComplete(onSuccess(conn -> {
      assertEquals(expected, conn);
      latch.countDown();
    }));
    awaitLatch(latch);
    assertFalse(disposed[0]);
    mgr.close();
    assertTrue(disposed[0]);
  }

  @Test
  public void testCloseManagerImmediately() {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    Resource expected = new Resource();
    boolean[] disposed = new boolean[1];
    AtomicReference<Runnable> adder = new AtomicReference<>();
    Function<Object, AsyncResource> provider = (key) -> new AsyncResource() {
      @Override
      public Future<Resource> acquire(ContextInternal ctx1, long timeout) {
        adder.set(() -> {
          incRefCount();
        });
        return ctx1.promise();
      }
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    getResource(ctx, mgr, provider, TEST_KEY).onComplete(onSuccess(conn -> {
    }));
    waitUntil(() -> adder.get() != null);
    mgr.close();
    adder.get().run();
  }

  @Test
  public void testDisposeAfterFunctionFailure() {
    AtomicBoolean disposed = new AtomicBoolean();
    Function<Object, AsyncResource> provider = key -> new AsyncResource() {
      @Override
      public Future<Resource> acquire(ContextInternal ctx, long timeout) {
        throw new UnsupportedOperationException();
      }
      @Override
      protected void cleanup() {
        disposed.set(true);
      }
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    RuntimeException failure = new RuntimeException();
    try {
      mgr.withResourceAsync(TEST_KEY, provider, (resource, created) -> {
        throw failure;
      });
      fail();
    } catch (RuntimeException e) {
      assertSame(failure, e);
    }
    assertTrue(disposed.get());
    assertEquals(0, mgr.size());
  }

  @Test
  public void testAcquireAfterClose() {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    mgr.close();
    try {
      getResource(ctx, mgr, key -> {
        throw new AssertionError();
      }, TEST_KEY);
      fail();
    } catch (IllegalStateException expected) {
    }
  }

  @Test
  public void testCloseDuringResourceCreation() throws Exception {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    CountDownLatch creating = new CountDownLatch(1);
    CountDownLatch closed = new CountDownLatch(1);
    AtomicBoolean handleClose = new AtomicBoolean();
    Function<Object, AsyncResource> provider = key -> {
      creating.countDown();
      try {
        closed.await(100, TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        throw new RuntimeException(e);
      }
      return new AsyncResource() {
        @Override
        public Future<Resource> acquire(ContextInternal ctx1, long timeout) {
          return ctx1.promise();
        }
        @Override
        protected void handleClose() {
          handleClose.set(true);
        }
      };
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    new Thread(() -> {
      try {
        creating.await();
      } catch (InterruptedException e) {
        return;
      }
      mgr.close();
      closed.countDown();
    }).start();
    try {
      getResource(ctx, mgr, provider, TEST_KEY);
    } catch (IllegalStateException rejected) {
      return;
    }
    awaitLatch(closed);
    assertTrue(handleClose.get());
  }

  @Test
  public void testCloseDuringShutdown() throws Exception {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    CountDownLatch shuttingDown = new CountDownLatch(1);
    CountDownLatch closed = new CountDownLatch(1);
    AtomicBoolean handleClose = new AtomicBoolean();
    Function<Object, AsyncResource> provider = key -> new AsyncResource() {
      @Override
      public Future<Resource> acquire(ContextInternal ctx1, long timeout) {
        return ctx1.promise();
      }
      @Override
      protected void handleShutdown() {
        shuttingDown.countDown();
        try {
          closed.await(100, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
          throw new RuntimeException(e);
        }
      }
      @Override
      protected void handleClose() {
        handleClose.set(true);
      }
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    getResource(ctx, mgr, provider, TEST_KEY);
    new Thread(mgr::shutdown).start();
    awaitLatch(shuttingDown);
    mgr.close();
    closed.countDown();
    assertTrue(handleClose.get());
  }

  @Repeat(times = 20)
  @Test
  public void testConcurrentDispose() throws Exception {
    ContextInternal ctx = (ContextInternal) vertx.getOrCreateContext();
    ConcurrentLinkedQueue<AtomicBoolean> disposals = new ConcurrentLinkedQueue<>();
    Function<Object, AsyncResource> provider = key -> {
      AtomicBoolean disposed = new AtomicBoolean();
      disposals.add(disposed);
      return new AsyncResource() {
        @Override
        public Future<Resource> acquire(ContextInternal ctx1, long timeout) {
          if (disposed.get()) {
            // Check we don't have reentrant demands once disposed
            fail();
            return ctx1.promise();
          } else {
            Resource conn = new Resource();
            incRefCount();
            decRefCount();
            return ctx1.succeededFuture(conn);
          }
        }

        @Override
        protected void cleanup() {
          disposed.set(true);
        }
      };
    };
    ResourceManager<Object, AsyncResource> mgr = new ResourceManager<>();
    int num = 100000;
    int concurrency = 4;
    CountDownLatch[] latches = new CountDownLatch[concurrency];
    for (int i = 0;i < concurrency;i++) {
      CountDownLatch cc = new CountDownLatch(num);
      latches[i] = cc;
      new Thread(() -> {
        for (int j = 0;j < num;j++) {
          getResource(ctx, mgr, provider, TEST_KEY).onComplete(onSuccess(conn -> {
            cc.countDown();
          }));
        }
      }).start();
    }
    for (int i = 0;i < concurrency;i++) {
      awaitLatch(latches[i]);
    }
    disposals.forEach(disposed -> {
      waitUntil(disposed::get);
    });
  }

  static class Resource {
  }
}
