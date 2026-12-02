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
package io.vertx.core.http.impl;

import io.netty.buffer.ByteBuf;
import io.vertx.core.Future;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.PromiseInternal;
import io.vertx.core.internal.http.ContentDecoder;
import io.vertx.core.internal.http.FlowController;

/**
 * Handles the content of a stream: holds the current {@link ContentDecoder} and dispatches the content to it,
 * reporting its outcome with a {@link Future} completed with the result of the decoder or failed when the decoder
 * fails or the stream is closed before the end of the content. When the decoder fails, the decoder is closed with
 * the failure and the rest of the content is discarded. A failure of the decoder close is reported to the context.
 *
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class ContentDecoderHandler {

  private final ContextInternal context;
  private final FlowController flowController;
  // Set and cleared together, cleared when nothing can be delivered to the decoder anymore
  private ContentDecoder<?> decoder;
  private PromiseInternal<Object> promise;
  private boolean started;
  private Throwable closeCause;

  public ContentDecoderHandler(ContextInternal context, FlowController flowController) {
    this.context = context;
    this.flowController = flowController;
  }

  /**
   * Replace the current decoder by {@code decoder}, the current decoder is closed with
   * a {@link HttpUtils#STREAM_CLOSED_EXCEPTION}.
   *
   * @param decoder the decoder, {@code null} discards the content
   * @return the result of the decoder
   * @throws IllegalStateException when content has been delivered
   */
  public <T> Future<T> replace(ContentDecoder<T> decoder) {
    if (started) {
      throw new IllegalStateException("Content has already started");
    }
    ContentDecoder<?> previous = this.decoder;
    PromiseInternal<Object> previousPromise = this.promise;
    Future<T> result;
    if (decoder != null) {
      PromiseInternal<Object> p = context.promise();
      decoder.init(flowController);
      if (closeCause != null) {
        p.fail(closeCause);
        close(decoder, closeCause);
      } else {
        this.decoder = decoder;
        this.promise = p;
      }
      result = (Future<T>) p.future();
    } else {
      this.decoder = null;
      this.promise = null;
      result = context.succeededFuture();
    }
    if (previous != null) {
      previousPromise.tryFail(HttpUtils.STREAM_CLOSED_EXCEPTION);
      close(previous, HttpUtils.STREAM_CLOSED_EXCEPTION);
    }
    return result;
  }

  /**
   * Dispatch a chunk of content to the decoder.
   */
  public void handle(ByteBuf chunk) {
    started = true;
    ContentDecoder<?> d = decoder;
    if (d != null) {
      ContextInternal prev = context.beginDispatch();
      try {
        d.handle(chunk);
      } catch (Throwable err) {
        fail(err);
      } finally {
        context.endDispatch(prev);
      }
    }
  }

  /**
   * Dispatch the end of the content to the decoder: the result completes the future and the decoder is closed.
   */
  public void handleEnd() {
    started = true;
    ContentDecoder<?> d = decoder;
    if (d != null) {
      ContextInternal prev = context.beginDispatch();
      try {
        Object result;
        try {
          result = d.handleEnd();
        } catch (Throwable err) {
          fail(err);
          return;
        }
        PromiseInternal<Object> p = promise;
        decoder = null;
        promise = null;
        p.complete(result);
        close(d, null);
      } finally {
        context.endDispatch(prev);
      }
    }
  }

  /**
   * Signal the abrupt close of the stream: the content is lost, the current and any future decoder are
   * closed with the {@code cause}.
   */
  public void handleClose(Throwable cause) {
    closeCause = cause;
    ContentDecoder<?> d = decoder;
    PromiseInternal<Object> p = promise;
    decoder = null;
    promise = null;
    if (d != null) {
      ContextInternal prev = context.beginDispatch();
      try {
        p.tryFail(cause);
        close(d, cause);
      } finally {
        context.endDispatch(prev);
      }
    }
  }

  private void fail(Throwable err) {
    ContentDecoder<?> d = decoder;
    PromiseInternal<Object> p = promise;
    decoder = null;
    promise = null;
    flowController.resume();
    p.fail(err);
    close(d, err);
  }

  private void close(ContentDecoder<?> decoder, Throwable cause) {
    try {
      decoder.handleClose(cause);
    } catch (Throwable err) {
      context.reportException(err);
    }
  }
}
