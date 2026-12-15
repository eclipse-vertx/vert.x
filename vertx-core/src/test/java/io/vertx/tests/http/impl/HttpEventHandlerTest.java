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
package io.vertx.tests.http.impl;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.buffer.UnpooledHeapByteBuf;
import io.netty.util.internal.PlatformDependent;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.impl.HttpEventHandler;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.VertxInternal;
import io.vertx.core.internal.buffer.BufferInternal;
import io.vertx.test.core.VertxTestBase2;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class HttpEventHandlerTest extends VertxTestBase2 {

  private HttpEventHandler handler() {
    return new HttpEventHandler(((VertxInternal) vertx).getOrCreateContext());
  }

  private static void deliver(HttpEventHandler handler, byte[] bytes) {
    handler.handleChunk(Unpooled.wrappedBuffer(bytes), 0, bytes.length);
  }

  private int capacity(String contentLength, int... chunks) {
    HttpEventHandler handler = handler();
    Future<Buffer> body = handler.body(HttpHeaders.headers().set(HttpHeaders.CONTENT_LENGTH, contentLength));
    for (int chunk : chunks) {
      deliver(handler, new byte[chunk]);
    }
    handler.handleEnd();
    return ((BufferInternal) body.result()).unwrap().capacity();
  }

  @Test
  public void testBodyHasChunkHandlerEdits() {
    HttpEventHandler handler = handler();
    handler.chunkHandler(chunk -> chunk.setByte(0, (byte) 'X').appendString("d"));
    Future<Buffer> body = handler.body();
    deliver(handler, "abc".getBytes());
    handler.handleEnd();
    assertEquals("Xbcd", body.result().toString());
  }

  @Test
  public void testBodyRegisteredInChunkHandler() {
    HttpEventHandler handler = handler();
    AtomicReference<Future<Buffer>> body = new AtomicReference<>();
    handler.chunkHandler(chunk -> {
      if (chunk.toString().equals("b")) {
        body.set(handler.body());
      }
    });
    for (String chunk : List.of("a", "b", "c")) {
      deliver(handler, chunk.getBytes());
    }
    handler.handleEnd();
    assertEquals("bc", body.get().result().toString());
  }

  @Test
  public void testBodyDoesNotAliasDeliveredChunk() {
    HttpEventHandler handler = handler();
    AtomicReference<Buffer> delivered = new AtomicReference<>();
    handler.chunkHandler(delivered::set);
    Future<Buffer> body = handler.body();
    deliver(handler, "abc".getBytes());
    delivered.get().setByte(0, (byte) 'X');
    handler.handleEnd();
    assertEquals("abc", body.result().toString());
  }

  @Test
  public void testBodyCapacity() {
    assertEquals(8597, capacity("8597", 8192));
    assertEquals(8597, capacity("8597", 4000, 4597));
    assertEquals(2, capacity("1000000", 1));
    assertEquals(3, capacity("+5", 3));
    assertEquals(5, capacity("00000000005", 3));
    assertEquals(3, capacity("99999999999", 3));
  }

  @Test
  public void testBodyLongerThanContentLength() {
    HttpEventHandler handler = handler();
    Future<Buffer> body = handler.body(HttpHeaders.headers().set(HttpHeaders.CONTENT_LENGTH, "4"));
    deliver(handler, "abc".getBytes());
    deliver(handler, "def".getBytes());
    handler.handleEnd();
    assertEquals("abcdef", body.result().toString());
  }

  @Test
  public void testBodyWriteFailure() {
    for (Throwable failure : List.of(new RuntimeException(), new OutOfMemoryError())) {
      AtomicInteger reads = new AtomicInteger();
      ByteBuf failing = new UnpooledHeapByteBuf(UnpooledByteBufAllocator.DEFAULT, 8, 8) {
        @Override
        public byte[] array() {
          if (reads.incrementAndGet() == 1) {
            PlatformDependent.throwException(failure);
          }
          return super.array();
        }
      }.writerIndex(8);
      HttpEventHandler handler = handler();
      Future<Buffer> body = handler.body();
      Future<Void> end = handler.end();
      handler.handleChunk(failing, 0, 8);
      handler.handleChunk(failing, 0, 8);
      handler.handleEnd();
      assertSame(failure, body.cause());
      assertEquals(1, reads.get());
      assertTrue(end.succeeded());
    }
  }

  @Test
  public void testBodyPublishedBeforeFailureReplay() {
    ContextInternal real = ((VertxInternal) vertx).getOrCreateContext();
    AtomicReference<HttpEventHandler> handler = new AtomicReference<>();
    AtomicReference<Future<Buffer>> inner = new AtomicReference<>();
    AtomicInteger promises = new AtomicInteger();
    handler.set(new HttpEventHandler((ContextInternal) Proxy.newProxyInstance(ContextInternal.class.getClassLoader(), new Class<?>[]{ContextInternal.class}, (proxy, method, args) -> {
      if (!method.getName().equals("promise") || args != null) {
        return method.invoke(real, args);
      }
      Promise<Buffer> promise = Promise.promise();
      if (promises.getAndIncrement() == 0) {
        promise.future().onFailure(err -> inner.set(handler.get().body()));
      }
      return promise;
    })));
    Throwable failure = new Exception();
    handler.get().handleException(failure);
    Future<Buffer> body = handler.get().body();
    assertSame(failure, body.cause());
    assertSame(body, inner.get());
  }
}
