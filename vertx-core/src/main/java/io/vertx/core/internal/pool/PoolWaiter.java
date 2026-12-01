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
package io.vertx.core.internal.pool;

import io.vertx.core.Completable;
import io.vertx.core.internal.ContextInternal;

/**
 * A waiter for a connection.
 */
public class PoolWaiter<C> {

  static final Listener NULL_LISTENER = new Listener() {
  };

  /**
   * An interface notifying the connection borrower of the waiter lifecycle.
   *
   * <p> {@link #onEnqueue} signals the waiter remains in the pool wait queue, {@link #onDequeue}
   * signals it left the queue: the two are emitted at most once and always paired. An acquisition
   * satisfied without waiting emits neither. A waiter dequeued by its deadline gets nothing else,
   * any other dequeue is followed by the acquisition settlement.
   */
  public interface Listener<C> {

    /**
     * The waiter is moved to the pool wait queue.
     *
     * @param waiter the waiter
     */
    default void onEnqueue(PoolWaiter<C> waiter) {
    }

    /**
     * The waiter is associated with a connection request.
     *
     * @param waiter the waiter
     * @deprecated emitted by {@link SimpleConnectionPool} only, removed with it
     */
    @Deprecated(forRemoval = true)
    default void onConnect(PoolWaiter<C> waiter) {
    }

    /**
     * The waiter left the pool wait queue.
     *
     * @param waiter the waiter
     * @param timeout whether the waiter deadline evicted it
     */
    default void onDequeue(PoolWaiter<C> waiter, boolean timeout) {
    }
  }

  final PoolWaiter.Listener<C> listener;
  final ContextInternal context;
  final int capacity;
  final Completable<Lease<C>> handler;
  PoolWaiter<C> prev;
  PoolWaiter<C> next;
  boolean disposed;
  boolean queued;
  long deadlineNanos;

  PoolWaiter(PoolWaiter.Listener<C> listener, ContextInternal context, final int capacity, Completable<Lease<C>> handler) {
    this.listener = listener;
    this.context = context;
    this.capacity = capacity;
    this.handler = handler;
  }

  /**
   * @return the waiter context
   */
  public ContextInternal context() {
    return context;
  }
}
