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
package io.vertx.tests.streams;

import io.vertx.core.internal.streams.ReadStreamIterator;
import io.vertx.test.fakestream.FakeStream;
import org.junit.Test;

import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class ReadStreamIteratorInterruptTest {

  @Test
  public void testHasNextPreservesInterruptStatus() throws Exception {
    FakeStream<String> stream = new FakeStream<>();
    Iterator<String> iterator = ReadStreamIterator.iterator(stream);
    CountDownLatch blocked = new CountDownLatch(1);
    AtomicBoolean interruptFlagPreserved = new AtomicBoolean(false);
    AtomicReference<Throwable> caught = new AtomicReference<>();

    Thread thread = new Thread(() -> {
      blocked.countDown();
      try {
        iterator.hasNext();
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
    assertNotNull("hasNext() should throw when interrupted", caught.get());
    assertTrue("Interrupt flag should be preserved after hasNext() throws due to interrupt",
      interruptFlagPreserved.get());
  }

  @Test
  public void testNextPreservesInterruptStatus() throws Exception {
    FakeStream<String> stream = new FakeStream<>();
    Iterator<String> iterator = ReadStreamIterator.iterator(stream);
    CountDownLatch blocked = new CountDownLatch(1);
    AtomicBoolean interruptFlagPreserved = new AtomicBoolean(false);
    AtomicReference<Throwable> caught = new AtomicReference<>();

    Thread thread = new Thread(() -> {
      blocked.countDown();
      try {
        iterator.next();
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
    assertNotNull("next() should throw when interrupted", caught.get());
    assertTrue("Interrupt flag should be preserved after next() throws due to interrupt",
      interruptFlagPreserved.get());
  }
}
