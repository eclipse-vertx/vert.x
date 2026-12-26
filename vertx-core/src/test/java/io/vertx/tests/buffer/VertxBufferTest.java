/*
 * Copyright (c) 2011-2020 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */

package io.vertx.tests.buffer;

import io.netty.buffer.*;
import io.vertx.core.buffer.impl.BufferImpl;
import io.vertx.core.buffer.impl.VertxHeapByteBuf;
import io.vertx.core.buffer.impl.VertxUnsafeHeapByteBuf;
import io.vertx.core.impl.buffer.VertxByteBufAllocator;
import io.vertx.core.internal.buffer.BufferInternal;
import io.vertx.core.net.impl.VertxHandler;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class VertxBufferTest {

  @Test
  public void testAllocateVertxBuffer() {
    BufferImpl buffer = new BufferImpl();
    ByteBuf byteBuf = buffer.unwrap();
    assertTrue(byteBuf instanceof VertxHeapByteBuf || byteBuf instanceof VertxUnsafeHeapByteBuf);
  }

  @Test
  public void testUnreleasable() {
    BufferImpl buffer = new BufferImpl();
    ByteBuf byteBuf = buffer.unwrap();
    assertEquals(1, byteBuf.refCnt());
    byteBuf.release();
    assertEquals(1, byteBuf.refCnt());
  }

  @Test
  public void testDuplicate() {
    BufferImpl buffer = new BufferImpl();
    buffer.appendString("Hello World");
    ByteBuf byteBuf = buffer.unwrap();
    ByteBuf duplicate = buffer.getByteBuf();
    assertEquals(1, byteBuf.refCnt());
    duplicate.release();
    assertEquals(1, duplicate.refCnt());
    assertEquals(1, byteBuf.refCnt());
    duplicate.readerIndex(3);
    assertEquals(3, duplicate.readerIndex());
    assertEquals(0, byteBuf.readerIndex());
    ByteBuf duplicateSlice = duplicate.slice(0, 5);
    duplicateSlice.release();
    assertEquals(1, duplicateSlice.refCnt());
    assertEquals(1, duplicate.refCnt());
    assertEquals(1, byteBuf.refCnt());
    duplicateSlice.readerIndex(1);
    assertEquals(1, duplicateSlice.readerIndex());
    assertEquals(3, duplicate.readerIndex());
    assertEquals(0, byteBuf.readerIndex());
  }

  @Test
  public void testSafeBuffer() {
    assertCopyAndRelease(AdaptiveByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertCopyAndRelease(AdaptiveByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
    assertCopyAndRelease(PooledByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertCopyAndRelease(PooledByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
    assertCopyAndRelease(new CompositeByteBuf(UnpooledByteBufAllocator.DEFAULT, false, 10).writeByte('A'));
    assertWrap(Unpooled.buffer().writeByte('A'));
    assertWrap(VertxByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertWrap(VertxByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
    assertWrap(UnpooledByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertWrap(UnpooledByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
  }

  @Test
  public void testSafeBufferWithOtherAllocators() {
    for (ByteBufAllocator alloc : otherAllocators()) {
      assertCopyAndRelease(alloc.heapBuffer().writeByte('A'));
      assertCopyAndRelease(alloc.directBuffer().writeByte('A'));
    }
  }

  @Test
  public void testCopyBuffer() {
    assertCopy(AdaptiveByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertCopy(AdaptiveByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
    assertCopy(PooledByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertCopy(PooledByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
    assertCopy(new CompositeByteBuf(UnpooledByteBufAllocator.DEFAULT, false, 10).writeByte('A'));
    for (ByteBufAllocator alloc : otherAllocators()) {
      assertCopy(alloc.heapBuffer().writeByte('A'));
      assertCopy(alloc.directBuffer().writeByte('A'));
    }
    assertNoCopy(Unpooled.buffer().writeByte('A'));
    assertNoCopy(VertxByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertNoCopy(VertxByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
    assertNoCopy(UnpooledByteBufAllocator.DEFAULT.heapBuffer().writeByte('A'));
    assertNoCopy(UnpooledByteBufAllocator.DEFAULT.directBuffer().writeByte('A'));
  }

  /**
   * Allocators that are neither {@link UnpooledByteBufAllocator} nor {@link VertxByteBufAllocator}.
   */
  private static List<ByteBufAllocator> otherAllocators() {
    return Arrays.asList(
      // Subclass of a pooled allocator
      new PooledByteBufAllocator(true) {},
      // Allocator unknown to Vert.x, e.g. one provided by a separate Netty module
      new OtherByteBufAllocator());
  }

  private static class OtherByteBufAllocator extends AbstractByteBufAllocator {
    @Override
    protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
      return new UnpooledHeapByteBuf(this, initialCapacity, maxCapacity);
    }
    @Override
    protected ByteBuf newDirectBuffer(int initialCapacity, int maxCapacity) {
      return new UnpooledDirectByteBuf(this, initialCapacity, maxCapacity);
    }
    @Override
    public boolean isDirectBufferPooled() {
      return true;
    }
  }

  private static void assertCopyAndRelease(ByteBuf bbuf) {
    BufferImpl buffer = (BufferImpl) BufferInternal.safeBuffer(bbuf);
    assertNotSame(bbuf, buffer.unwrap());
    assertEquals(0, bbuf.refCnt());
    assertEquals('A', buffer.getByte(0));
  }

  private static void assertWrap(ByteBuf bbuf) {
    BufferImpl buffer = (BufferImpl) BufferInternal.safeBuffer(bbuf);
    assertSame(bbuf, buffer.unwrap());
    assertEquals(1, bbuf.refCnt());
    bbuf.release();
  }

  private static void assertCopy(ByteBuf bbuf) {
    ByteBuf copy = VertxHandler.copyBuffer(bbuf);
    assertNotSame(bbuf, copy);
    assertEquals(1, bbuf.refCnt());
    assertEquals('A', copy.getByte(0));
    bbuf.release();
  }

  private static void assertNoCopy(ByteBuf bbuf) {
    assertSame(bbuf, VertxHandler.copyBuffer(bbuf));
    assertEquals(1, bbuf.refCnt());
    bbuf.release();
  }
}
