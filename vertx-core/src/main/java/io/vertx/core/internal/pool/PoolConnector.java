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

import io.vertx.core.Future;
import io.vertx.core.internal.ContextInternal;

/**
 * Defines the interactions with the actual back-end managing connections.
 *
 * @param <C>
 */
public interface PoolConnector<C> {

  /**
   * Connects to a back-end.
   *
   * @param context the context to use for IO
   * @param listener the listener
   * @return a future notified with the result
   */
  Future<ConnectResult<C>> connect(ContextInternal context, Listener listener);

  /**
   * Checks whether the connection is still valid.
   *
   * <p> A connection that is not valid is expired: the pool evicts it when it cleans up and
   * closes it with {@link #close}. The notion of expiration belongs to the connector, e.g. a
   * maximum lifetime or a broken connection.
   *
   * @param connection the connection to check
   * @return whether the connection is valid or not
   */
  boolean isValid(C connection);

  /**
   * Close a connection evicted by the pool.
   *
   * @param connection the connection to close
   */
  default void close(C connection) {
  }

  /**
   * The contract by which the back-end can signal the pool of connection events.
   *
   * <p> A connection listener is used for each connection in the pool.
   */
  interface Listener {

    /**
     * Signal the connection needs to be remove from the pool.
     */
    void onRemove();

    /**
     * Signals the connection the concurrency changed to the {@code concurrency} value.
     *
     * @param concurrency the concurrency
     */
    void onConcurrencyChange(long concurrency);

    /**
     * Signals the connection kind changed to the {@code kind} value, e.g. after a clear-text
     * upgrade resolution: the pool adjusts the connection capacity accordingly.
     *
     * @param kind the connection kind, an index in the max size array the pool is constructed with
     */
    default void onKindChange(int kind) {
    }

  }
}
