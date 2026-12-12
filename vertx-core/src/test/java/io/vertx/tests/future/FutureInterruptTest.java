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
package io.vertx.tests.future;

import io.vertx.core.Future;
import io.vertx.core.Promise;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class FutureInterruptTest {

  @Test
  public void testAwaitPreservesInterruptStatus() throws Exception {
    Promise<String> promise = Promise.promise();
    Future<String> future = promise.future();
    CountDownLatch blocked = new CountDownLatch(1);
    AtomicBoolean interruptFlagPreserved = new AtomicBoolean(false);
    AtomicReference<Throwable> caught = new AtomicReference<>();

    Thread thread = new Thread(() -> {
      blocked.countDown();
      try {
        future.await();
      } catch (Throwable e) {
        caught.set(e);
        interruptFlagPreserved.set(Thread.currentThread().isInterrupted());
      }
    });
    thread.start();
    assertTrue(blocked.await(5, TimeUnit.SECONDS));
    Thread.sleep(100);
    thread.interrupt();
    thread.join(5000);
    assertFalse(thread.isAlive());
    assertNotNull(caught.get());
    assertTrue("Interrupt flag should be preserved after await() throws InterruptedException",
      interruptFlagPreserved.get());
  }

  @Test
  public void testAwaitWithTimeoutPreservesInterruptStatus() throws Exception {
    Promise<String> promise = Promise.promise();
    Future<String> future = promise.future();
    CountDownLatch blocked = new CountDownLatch(1);
    AtomicBoolean interruptFlagPreserved = new AtomicBoolean(false);
    AtomicReference<Throwable> caught = new AtomicReference<>();

    Thread thread = new Thread(() -> {
      blocked.countDown();
      try {
        future.await(10, TimeUnit.SECONDS);
      } catch (Throwable e) {
        caught.set(e);
        interruptFlagPreserved.set(Thread.currentThread().isInterrupted());
      }
    });
    thread.start();
    assertTrue(blocked.await(5, TimeUnit.SECONDS));
    Thread.sleep(100);
    thread.interrupt();
    thread.join(5000);
    assertFalse(thread.isAlive());
    assertNotNull(caught.get());
    assertTrue("Interrupt flag should be preserved after await(timeout) throws InterruptedException",
      interruptFlagPreserved.get());
  }
}
