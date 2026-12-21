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
package io.vertx.core.http.impl;

import io.netty.buffer.ByteBuf;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.impl.buffer.VertxByteBufAllocator;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.buffer.BufferInternal;

/**
 * All HTTP event related handlers.
 */
public class HttpEventHandler {

  final ContextInternal context;
  private Handler<Buffer> chunkHandler;
  private Handler<Void> endHandler;
  private Handler<Throwable> exceptionHandler;
  private Body body;
  private Promise<Void> endPromise;
  private Throwable failure;

  public HttpEventHandler(ContextInternal context) {
    this(context, null);
  }

  public HttpEventHandler(ContextInternal context, Throwable failure) {
    this.context = context;
    this.failure = failure;
  }

  public void chunkHandler(Handler<Buffer> handler) {
    chunkHandler = handler;
  }

  public void endHandler(Handler<Void> handler) {
    endHandler = handler;
  }

  public void exceptionHandler(Handler<Throwable> handler) {
    exceptionHandler = handler;
  }

  public void handleChunk(Buffer chunk) {
    Handler<Buffer> handler = chunkHandler;
    if (handler != null) {
      context.dispatch(chunk, handler);
    }
    Body body = this.body;
    if (body != null) {
      ByteBuf buf = ((BufferInternal) chunk).unwrap();
      body.append(buf, buf.readerIndex(), buf.readableBytes());
    }
  }

  public void handleChunk(ByteBuf chunk, int index, int length) {
    if (chunkHandler != null) {
      handleChunk(BufferInternal.buffer(VertxByteBufAllocator.DEFAULT.heapBuffer(length).writeBytes(chunk, index, length)));
    } else {
      Body body = this.body;
      if (body != null) {
        body.append(chunk, index, length);
      }
    }
  }

  public Future<Buffer> body() {
    return body(null);
  }

  public Future<Buffer> body(MultiMap headers) {
    Body body = this.body;
    if (body == null) {
      body = new Body(context.promise(), headers);
      this.body = body;
      Throwable failure = this.failure;
      if (failure != null) {
        body.promise.tryFail(failure);
      }
    }
    return body.promise.future();
  }

  public Future<Void> end() {
    if (endPromise == null) {
      endPromise = context.promise();
      if (failure != null) {
        endPromise.fail(failure);
      }
    }
    return endPromise.future();
  }

  public void handleEnd() {
    Handler<Void> handler = endHandler;
    if (handler != null) {
      context.dispatch(handler);
    }
    Body body = this.body;
    if (body != null) {
      body.promise.tryComplete(body.buffer);
    }
    if (endPromise != null) {
      endPromise.tryComplete();
    }
  }

  public void handleException(Throwable err) {
    if (failure == null) {
      failure = err;
    }
    Handler<Throwable> handler = exceptionHandler;
    if (handler != null) {
      context.dispatch(err, handler);
    }
    Body body = this.body;
    if (body != null) {
      body.promise.tryFail(err);
    }
    if (endPromise != null) {
      endPromise.tryFail(err);
    }
  }

  private static final class Body {

    final Promise<Buffer> promise;
    final BufferInternal buffer = BufferInternal.buffer(0);
    final int hint;
    boolean failed;

    Body(Promise<Buffer> promise, MultiMap headers) {
      this.promise = promise;
      this.hint = hint(headers);
    }

    static int hint(MultiMap headers) {
      String value = headers != null ? headers.get(HttpHeaders.CONTENT_LENGTH) : null;
      if (value == null || value.isEmpty()) {
        return -1;
      }
      long hint = 0;
      for (int i = 0; i < value.length(); i++) {
        int digit = value.charAt(i) - '0';
        if (digit < 0 || digit > 9) {
          return -1;
        }
        hint = hint * 10 + digit;
        if (hint > Integer.MAX_VALUE) {
          return -1;
        }
      }
      return (int) hint;
    }

    void append(ByteBuf src, int index, int length) {
      if (length == 0 || failed) {
        return;
      }
      ByteBuf dst = buffer.unwrap();
      try {
        long required = (long) dst.writerIndex() + length;
        if (required > Integer.MAX_VALUE) {
          throw new IndexOutOfBoundsException("Body exceeds " + Integer.MAX_VALUE + " bytes");
        }
        if (required > dst.capacity()) {
          dst.capacity(capacity(dst, (int) required, length));
        }
        dst.writeBytes(src, index, length);
      } catch (RuntimeException | OutOfMemoryError e) {
        failed = true;
        promise.tryFail(e);
      }
    }

    int capacity(ByteBuf dst, int required, int length) {
      if (dst.writerIndex() == 0) {
        return hint < 0 ? length : (int) Math.max(length, Math.min(Math.min(hint, 65536), 2L * length));
      }
      int capacity = dst.alloc().calculateNewCapacity(required, dst.maxCapacity());
      if (required <= hint) {
        capacity = Math.min(capacity, hint);
      }
      return Math.max(required, Math.min(capacity, Integer.MAX_VALUE - 8));
    }
  }
}
