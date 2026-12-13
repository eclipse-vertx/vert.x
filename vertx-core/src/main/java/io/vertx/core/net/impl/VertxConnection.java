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
package io.vertx.core.net.impl;

import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.ReferenceCounted;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.FutureListener;
import io.netty.util.concurrent.ScheduledFuture;
import io.vertx.core.Promise;
import io.vertx.core.ThreadingModel;
import io.vertx.core.impl.EventLoopExecutor;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.logging.Logger;
import io.vertx.core.internal.logging.LoggerFactory;
import io.vertx.core.internal.concurrent.WriteOp;
import io.vertx.core.internal.streams.OutboundWriteStream;
import io.vertx.core.internal.streams.WritableWrite;
import io.vertx.core.internal.streams.WritePromise;
import io.vertx.core.internal.streams.WriteResult;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;

import static io.vertx.core.spi.metrics.Metrics.METRICS_ENABLED;

/**
 * Extend {@link ConnectionBase}.
 *
 * <ul>
 *   <li>Inbound/outbound message flow with back-pressure</li>
 *   <li>Channel graceful shutdown</li>
 * </ul>
 *
 * This handler should to be used with {@link VertxHandler}
 *
 * @author <a href="http://tfox.org">Tim Fox</a>
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class VertxConnection extends ConnectionBase {

  private static final Logger log = LoggerFactory.getLogger(VertxConnection.class);

  private static final int MAX_REGION_SIZE = 1024 * 1024;

  public final VoidChannelPromise voidPromise;
  private final OutboundWriteStream outboundWriteQueue;

  // State accessed exclusively from the event loop thread
  private Deque<Object> pending;
  private boolean reentrant;
  private boolean read;
  private boolean needsFlush;
  private boolean draining;
  private boolean channelWritable;
  private boolean paused;

  // State accessed exclusively from the event loop thread
  private ScheduledFuture<?> shutdownTimeout;
  private ChannelPromise shutdown;
  private boolean closeForcibly;
  private ScheduledFuture<?> closeForciblyTimeout;
  private ChannelPromise closeSent;

  public VertxConnection(ContextInternal context, ChannelHandlerContext chctx) {
    super(context, chctx);

    EventLoopExecutor executor;
    if (context.threadingModel() == ThreadingModel.EVENT_LOOP && context.nettyEventLoop() == chctx.executor()) {
      executor = (EventLoopExecutor) context.executor();
    } else {
      executor = new EventLoopExecutor((EventLoop)chctx.executor());
    }

    this.channelWritable = chctx.channel().isWritable();
    this.outboundWriteQueue = new ChannelOutboundWriteStream(executor);
    this.voidPromise = new VoidChannelPromise(chctx.channel(), false);
  }

  /**
   * Called by a Netty handler to relay user {@code event}, the default implementation handles
   * {@link ShutdownEvent} and {@link ReferenceCounted}.
   * <ul>
   *   <li>{@code ShutdownEvent} trigger a channel shutdown</li>
   *   <li>{@code ReferencedCounter} is released</li>
   * </ul>
   * Subclasses can override it to handle user events.
   * <p/>
   * This method is exclusively called on the event-loop thread and relays a channel user event.
   * @param event the event.
   */
  protected void handleEvent(Object event) {
    if (event instanceof ShutdownEvent) {
      ShutdownEvent shutdownEvent = (ShutdownEvent)event;
      if (shutdown == null) {
        ChannelPromise promise = chctx.newPromise();
        shutdown = promise;
        closeForcibly = true;
        handleShutdown(shutdownEvent.timeout(), promise);
      } else {
        // A graceful close may already be waiting for queued writes to flush to a peer
        // that stopped reading. Escalate instead of ignoring the event, otherwise the
        // client close/shutdown (and anything waiting on it) never completes.
        closeForcibly = true;
        ChannelPromise closePromise = closeSent;
        if (closePromise != null) {
          Duration timeout = shutdownEvent.timeout();
          if (timeout.isZero()) {
            chctx.close(closePromise);
          } else if (closeForciblyTimeout == null) {
            closeForciblyTimeout = chctx.executor().schedule(() -> chctx.close(closePromise),
              timeout.toMillis(), TimeUnit.MILLISECONDS);
          }
        }
      }
    } else {
      // Will release the event if needed
      ReferenceCountUtil.release(event);
    }
  }

  /**
   * Called by the Netty handler when the connection becomes idle. The default implementation closes the
   * connection.
   * <p/>
   * Subclasses can override it to prevent the idle event to happen (e.g. when the connection is pooled) or
   * perform extra work when the idle event happens.
   * <p/>
   * This method is exclusively called on the event-loop thread and relays a channel user event.
   */
  protected void handleIdle(IdleStateEvent event) {
    log.debug("The connection will be closed due to timeout");
    // Should be channel close ...
    chctx.close();
  }

  protected boolean supportsFileRegion() {
    boolean sslChannel = chctx.pipeline().get(SslHandler.class) != null;
    return vertx.transport().supportFileRegion() && !sslChannel && !isTrafficShaped();
  }

  /**
   * Implement the shutdown default's behavior that cancels the shutdown timeout and close the channel with the
   * channel {@code promise} argument.
   *
   * @param timeout the shutdown timeout
   * @param promise the channel promise to be used for closing the channel
   */
  protected void handleShutdown(Duration timeout, ChannelPromise promise) {
    // Assert from event-loop
    ScheduledFuture<?> t = shutdownTimeout;
    if (t == null || t.cancel(false)) {
      channel.close(shutdown);
    }
  }

  /**
   * Override the {@link ConnectionBase#close()} behavior to cooperate with the shutdown sequence.
   */
  public final WriteResult close() {
    return shutdown(0L, TimeUnit.SECONDS);
  }

  /**
   * Calls {@link #shutdown(Duration)}
   */
  public final WriteResult shutdown(long timeout, TimeUnit unit) {
    return shutdown(Duration.of(timeout, unit.toChronoUnit()));
  }

  /**
   * Initiate the connection shutdown sequence.
   *
   * @param timeout the shutdown timeout
   * @return the future completed after the channel's closure
   */
  public final WriteResult shutdown(Duration timeout) {
    if (timeout.isNegative()) {
      throw new IllegalArgumentException("Timeout must be >= 0");
    }
    ChannelPromise promise = channel.newPromise();
    EventExecutor exec = chctx.executor();
    if (exec.inEventLoop()) {
      shutdown(timeout, promise);
    } else {
      exec.execute(() -> shutdown(timeout, promise));
    }
    WritableWrite p = new WritableWrite(context);
    promise.addListener(p);
    return p.future();
  }

  private void shutdown(Duration timeout, ChannelPromise promise) {
    if (shutdown != null) {
      ScheduledFuture<?> t = shutdownTimeout;
      if (timeout.isZero() && (t == null || t.cancel(false))) {
        shutdown = promise;
        channel.close(promise);
      } else {
        completeWhenChannelIsClosed(promise);
      }
    } else {
      shutdown = promise;
      if (!timeout.isZero()) {
        EventExecutor el = chctx.executor();
        shutdownTimeout = el.schedule(() -> {
          channel.close(promise);
        }, timeout.toMillis(), TimeUnit.MILLISECONDS);
      }
      handleShutdown(timeout, promise);
    }
  }

  protected void completeWhenChannelIsClosed(ChannelPromise promise) {
    channel.closeFuture().addListener(future -> {
      if (future.isSuccess()) {
        promise.setSuccess();
      } else {
        promise.setFailure(future.cause());
      }
    });
  }

  // Exclusively called by the owning handler close signal
  void handleClose(ChannelPromise promise) {
    terminateClose(promise);
  }

  private void terminateClose(ChannelPromise promise) {
    if (closeSent == null) {
      closeSent = promise;
      if (!draining) {
        writeClose(promise);
      }
    } else if (closeForcibly) {
      // The first close is waiting for a flush that may never happen: force it now
      // instead of waiting for the same flush a second time.
      completeWhenChannelIsClosed(promise);
      chctx.close(closeSent);
    } else {
      completeWhenChannelIsClosed(promise);
    }
  }

  /**
   * Called by the Netty handler when the connection becomes closed. The default implementation flushes and closes the
   * connection.
   * <p/>
   * Subclasses can override it to intercept the channel close and implement the close operation, this method should
   * always be called to proceed with the close control flow.
   * <p/>
   * This method is exclusively called on the event-loop thread and relays a channel user event.
   */
  protected void writeClose(ChannelPromise promise) {
    assert !draining;
    ChannelPromise channelPromise = chctx.newPromise();
    // Give a chance of pending message to be written
    outboundWriteQueue.close();
    // Make sure everything is flushed out on close
    unsafeWrite(Unpooled.EMPTY_BUFFER, true, channelPromise);
    //
    if (channelPromise.isDone() || closeForcibly) {
      chctx.close(promise);
    } else {
      channelPromise.addListener((ChannelFutureListener) f -> chctx.close(promise));
    }
  }

  protected void handleClosed() {
    ScheduledFuture<?> timeout = shutdownTimeout;
    if (timeout != null) {
      timeout.cancel(false);
    }
    ScheduledFuture<?> forciblyTimeout = closeForciblyTimeout;
    if (forciblyTimeout != null) {
      forciblyTimeout.cancel(false);
    }
    outboundWriteQueue.close();
    super.handleClosed();
  }

  /**
   * Called when the connection write queue is drained
   */
  protected void handleWriteQueueDrained() {
  }

  protected void handleMessage(Object msg) {
  }

  protected void handleReadComplete() {
  }

  void channelWritabilityChanged() {
    channelWritable = chctx.channel().isWritable();
    if (channelWritable) {
      outboundWriteQueue.tryDrain();
    }
  }

  /**
   * This method is exclusively called by {@code VertxHandler} to read a message on the event-loop thread.
   */
  final void read(Object msg) {
    if (METRICS_ENABLED) {
      reportBytesRead(msg);
    }
    read = true;
    if (!reentrant) {
      // Fast path
      reentrant = true;
      try {
        do {
          handleMessage(msg);
        }
        while (pending != null && (msg = pending.poll()) != null);
      } finally {
        reentrant = false;
      }
      // The pending queue could be not empty at this stage if a pending message was added by calling handleMessage
      // Subsequent calls to read or readComplete will take care of these messages
    } else {
      if (pending == null) {
        pending = new ArrayDeque<>();
      }
      pending.add(msg);
    }
  }

  final void endRead() {
    read = false;
  }

  /**
   * This method is exclusively called by {@code VertxHandler} to signal read completion on the event-loop thread.
   */
  final void readComplete() {
    if (read) {
      handleReadComplete();
      read = false;
      checkFlush();
    }
  }

  public final void doPause() {
    assert chctx.executor().inEventLoop();
    if (!paused) {
      paused = true;
      chctx.channel().config().setAutoRead(false);
    }
  }

  public final void doResume() {
    assert chctx.executor().inEventLoop();
    if (paused) {
      paused = false;
      chctx.channel().config().setAutoRead(true);
    }
  }

  private void checkFlush() {
    if (needsFlush) {
      needsFlush = false;
      chctx.flush();
    }
  }

  /**
   * Like {@link #unsafeWrite(Object, boolean, ChannelPromise)} with flush = false.
   */
  public final ChannelPromise unsafeWrite(Object msg, Promise<Void> promise) {
    return unsafeWrite(msg, false, promise);
  }

  /**
   * Like {@link #unsafeWrite(Object, boolean, ChannelPromise)}.
   */
  public final ChannelPromise unsafeWrite(Object msg, boolean flush, Promise<Void> promise) {
    ChannelPromise channelPromise = promise == null ? voidPromise : newChannelPromise(promise);
    unsafeWrite(msg, flush, channelPromise);
    return channelPromise;
  }

  /**
   * Like {@link #unsafeWrite(Object, boolean, ChannelPromise)}.
   */
  public final ChannelPromise unsafeWrite(Object msg, boolean flush) {
    return unsafeWrite(msg, flush, voidPromise);
  }

  /**
   * This method must be exclusively called on the event-loop thread.
   *
   * <p>This method directly writes to the channel pipeline and bypasses the outbound queue.</p>
   *
   * @param msg the message to write
   * @param flush flush when {@code true} or there is no read in progress
   * @param promise the promise receiving the completion event
   */
  public final ChannelPromise unsafeWrite(Object msg, boolean flush, ChannelPromise promise) {
    assert chctx.executor().inEventLoop();
    if (METRICS_ENABLED) {
      reportsBytesWritten(msg);
    }
    needsFlush = !flush;
    if (flush) {
      chctx.writeAndFlush(msg, promise);
    } else {
      chctx.write(msg, promise);
    }
    return promise;
  }

  public final boolean writeToChannel(Object obj) {
    return writeToChannel(obj, voidPromise);
  }

  public final boolean writeToChannel(Object msg, Promise<Void> listener) {
    return writeToChannel(msg, listener == null ? voidPromise : newChannelPromise(listener));
  }

  public final boolean writeToChannel(Object msg, ChannelPromise promise) {
    return writeToChannel(msg, false, promise);
  }

  public final boolean writeToChannel(Object msg, boolean forceFlush, ChannelPromise promise) {
    return writeToChannel(new WriteOp() {
      @Override
      public void write() {
        unsafeWrite(msg, forceFlush, promise);
      }

      @Override
      public void cancel(Throwable cause) {
        promise.setFailure(cause);
      }
    });
  }

  public final void writeToChannel(WritePromise msg) {
    outboundWriteQueue.add(msg);
  }

  public final boolean writeToChannel(WriteOp msg) {
    return outboundWriteQueue.add(msg);
  }

  /**
   * Asynchronous flush.
   */
  public final void flush() {
    flush(voidPromise);
  }

  /**
   * Asynchronous flush.
   *
   * @param promise the promise resolved when flush occurred
   */
  public final void flush(ChannelPromise promise) {
    writeToChannel(Unpooled.EMPTY_BUFFER, true, promise);
  }

  /**
   * Asynchronous flush.
   *
   * @param listener the listener notified when flush occurred
   */
  public final void flush(FutureListener<Void> listener) {
    writeToChannel(Unpooled.EMPTY_BUFFER, true, listener == null ? voidPromise : wrap(listener));
  }

  /**
   * @return the write queue writability status
   */
  public boolean writeQueueFull() {
    return !outboundWriteQueue.isWritable();
  }

  /**
   * Send a file as a file region for zero copy transfer to the socket.
   *
   * The implementation splits the file into multiple regions to avoid stalling the pipeline
   * and producing idle timeouts for very large files.
   *
   * @param fc the file to send
   * @param offset the file offset
   * @param length the file length
   * @param writeFuture the write future to be completed when the transfer is done or failed
   */
  private void sendFileRegion(FileChannel fc, long offset, long length, ChannelPromise writeFuture) {
    if (length < MAX_REGION_SIZE) {
      FileRegion region = new UncloseableFileRegion(fc, offset, length);
      writeToChannel(region, writeFuture);
    } else {
      ChannelPromise promise = chctx.newPromise();
      FileRegion region = new UncloseableFileRegion(fc, offset, MAX_REGION_SIZE);
      writeToChannel(region, promise);
      promise.addListener(future -> {
        if (future.isSuccess()) {
          sendFileRegion(fc, offset + MAX_REGION_SIZE, length - MAX_REGION_SIZE, writeFuture);
        } else {
          log.error(future.cause().getMessage(), future.cause());
          writeFuture.setFailure(future.cause());
        }
      });
    }
  }

  public ChannelFuture sendFile(FileChannel fc, long offset, long length) {
    // Write the content.
    ChannelPromise writeFuture = chctx.newPromise();
    if (!supportsFileRegion()) {
      // Cannot use zero-copy
      try {
        writeToChannel(new UncloseableChunkedNioFile(fc, offset, length), writeFuture);
      } catch (IOException e) {
        return chctx.newFailedFuture(e);
      }
    } else {
      // No encryption - use zero-copy.
      sendFileRegion(fc, offset, length, writeFuture);
    }
    return writeFuture;
  }

  /**
   * Version of {@link OutboundWriteStream} accessing internal connection base state.
   */
  private class ChannelOutboundWriteStream extends OutboundWriteStream {

    private boolean notClosing;

    public ChannelOutboundWriteStream(io.vertx.core.internal.EventExecutor eventLoop) {
      super(eventLoop);
    }

    @Override
    protected boolean write(WriteOp op) {
      if (channelWritable) {
        op.write();
        return true;
      } else {
        return false;
      }
    }

    @Override
    protected void release(WriteOp op) {
      if (channel.isActive()) {
        op.write();
      } else {
        op.cancel(CLOSED_EXCEPTION);
      }
    }

    @Override
    protected void beforeDrain() {
      notClosing = closeSent == null;
      draining = true;
    }

    @Override
    protected void afterDrain() {
      draining = false;
      ChannelPromise closePromise = closeSent;
      boolean close = closePromise != null && notClosing;
      if (close) {
        writeClose(closePromise);
      } else if (!read) {
        checkFlush();
      }
    }

    @Override
    protected void handleDrained() {
      VertxConnection.this.handleWriteQueueDrained();
    }
  }

  public void doSetWriteQueueMaxSize(int size) {
    ChannelConfig config = chctx.channel().config();
    config.setWriteBufferWaterMark(new WriteBufferWaterMark(size / 2, size));
  }
}
