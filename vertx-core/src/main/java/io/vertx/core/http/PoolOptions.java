/*
 * Copyright (c) 2011-2023 Contributors to the Eclipse Foundation
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package io.vertx.core.http;

import io.vertx.codegen.annotations.DataObject;
import io.vertx.codegen.json.annotations.JsonGen;
import io.vertx.core.impl.Arguments;
import io.vertx.core.json.JsonObject;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Options configuring a {@link HttpClient} pool.
 *
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
@DataObject
@JsonGen(publicConverter = false)
public class PoolOptions {

  /**
   * The default maximum number of HTTP/1 connections a client will pool = 5
   */
  public static final int DEFAULT_MAX_POOL_SIZE = 5;

  /**
   * The default maximum number of connections an HTTP/2 client will pool = 1
   */
  public static final int DEFAULT_HTTP2_MAX_POOL_SIZE = 1;

  /**
   * The default maximum number of connections an HTTP/3 client will pool = 1
   */
  public static final int DEFAULT_HTTP3_MAX_POOL_SIZE = 1;

  /**
   * Default max wait queue size = -1 (unbounded)
   */
  public static final int DEFAULT_MAX_WAIT_QUEUE_SIZE = -1;

  /**
   * Default maximum pooled connection lifetime = 0 (no maximum)
   */
  public static final int DEFAULT_MAXIMUM_LIFETIME = 0;

  /**
   * Default maximum pooled connection lifetime unit = seconds
   */
  public static final TimeUnit DEFAULT_MAXIMUM_LIFETIME_TIME_UNIT = TimeUnit.SECONDS;

  /**
   * Default pool cleaner period = 1000 ms (1 second)
   *
   * @deprecated the pool cleaner period is unused, superseded by {@link #DEFAULT_REFRESH_PERIOD}
   */
  @Deprecated
  public static final int DEFAULT_POOL_CLEANER_PERIOD = 1000;

  /**
   * Default pool refresh period = 100 ms
   */
  public static final Duration DEFAULT_REFRESH_PERIOD = Duration.ofMillis(100);

  /**
   * Default pool event loop size = 0 (reuse current event-loop)
   */
  public static final int DEFAULT_POOL_EVENT_LOOP_SIZE = 0;

  private int http1MaxSize;
  private int http2MaxSize;
  private int http3MaxSize;
  private int maxLifetime;
  private TimeUnit maxLifetimeUnit;
  private int cleanerPeriod;
  private Duration refreshPeriod;
  private int eventLoopSize;
  private int maxWaitQueueSize;

  /**
   * Default constructor
   */
  public PoolOptions() {
    http1MaxSize = DEFAULT_MAX_POOL_SIZE;
    http2MaxSize = DEFAULT_HTTP2_MAX_POOL_SIZE;
    http3MaxSize = DEFAULT_HTTP2_MAX_POOL_SIZE;
    maxLifetime = DEFAULT_MAXIMUM_LIFETIME;
    maxLifetimeUnit = DEFAULT_MAXIMUM_LIFETIME_TIME_UNIT;
    cleanerPeriod = DEFAULT_POOL_CLEANER_PERIOD;
    refreshPeriod = DEFAULT_REFRESH_PERIOD;
    eventLoopSize = DEFAULT_POOL_EVENT_LOOP_SIZE;
    maxWaitQueueSize = DEFAULT_MAX_WAIT_QUEUE_SIZE;
  }

  /**
   * Copy constructor
   *
   * @param other  the options to copy
   */
  public PoolOptions(PoolOptions other) {
    this.http1MaxSize = other.http1MaxSize;
    this.http2MaxSize = other.http2MaxSize;
    this.http3MaxSize = other.http3MaxSize;
    this.maxLifetime = other.maxLifetime;
    this.maxLifetimeUnit = other.maxLifetimeUnit;
    this.cleanerPeriod = other.cleanerPeriod;
    this.refreshPeriod = other.refreshPeriod;
    this.eventLoopSize = other.eventLoopSize;
    this.maxWaitQueueSize = other.maxWaitQueueSize;
  }

  /**
   * Constructor to create an options from JSON
   *
   * @param json  the JSON
   */
  public PoolOptions(JsonObject json) {
    PoolOptionsConverter.fromJson(json, this);
  }

  /**
   * Get the maximum pool size for HTTP/1.x connections
   *
   * @return  the maximum pool size
   */
  public int getHttp1MaxSize() {
    return http1MaxSize;
  }

  /**
   * Set the maximum pool size for HTTP/1.x connections
   *
   * @param http1MaxSize  the maximum pool size
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setHttp1MaxSize(int http1MaxSize) {
    if (http1MaxSize < 1) {
      throw new IllegalArgumentException("maxPoolSize must be > 0");
    }
    this.http1MaxSize = http1MaxSize;
    return this;
  }

  /**
   * Get the maximum pool size for HTTP/2 connections
   *
   * @return  the maximum pool size
   */
  public int getHttp2MaxSize() {
    return http2MaxSize;
  }

  /**
   * Set the maximum pool size for HTTP/2 connections
   *
   * @param max  the maximum pool size
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setHttp2MaxSize(int max) {
    if (max < 1) {
      throw new IllegalArgumentException("http2MaxPoolSize must be > 0");
    }
    this.http2MaxSize = max;
    return this;
  }

  /**
   * Get the maximum pool size for HTTP/3 connections
   *
   * @return  the maximum pool size
   */
  public int getHttp3MaxSize() {
    return http3MaxSize;
  }

  /**
   * Set the maximum pool size for HTTP/3 connections
   *
   * @param max  the maximum pool size
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setHttp3MaxSize(int max) {
    if (max < 1) {
      throw new IllegalArgumentException("http3MaxPoolSize must be > 0");
    }
    this.http3MaxSize = max;
    return this;
  }

  /**
   * @return the pooled connection max lifetime unit
   */
  public TimeUnit getMaxLifetimeUnit() {
    return maxLifetimeUnit;
  }

  /**
   * Establish a max lifetime unit for pooled connections.
   *
   * @param maxLifetimeUnit pooled connection max lifetime unit
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setMaxLifetimeUnit(TimeUnit maxLifetimeUnit) {
    this.maxLifetimeUnit = maxLifetimeUnit;
    return this;
  }

  /**
   * @return pooled connection max lifetime
   */
  public int getMaxLifetime() {
    return maxLifetime;
  }

  /**
   * Establish a max lifetime for pooled connections, a value of zero disables the maximum lifetime.
   *
   * @param maxLifetime the pool connection max lifetime
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setMaxLifetime(int maxLifetime) {
    if (maxLifetime < 0) {
      throw new IllegalArgumentException("maxLifetime must be >= 0");
    }
    this.maxLifetime = maxLifetime;
    return this;
  }

  /**
   * @return the connection pool cleaner period in ms.
   *
   * @deprecated the pool cleaner period is unused, superseded by {@link #getRefreshPeriod()}
   */
  @Deprecated
  public int getCleanerPeriod() {
    return cleanerPeriod;
  }

  /**
   * Set the connection pool cleaner period in milli seconds.
   *
   * @param cleanerPeriod the pool cleaner period
   * @return a reference to this, so the API can be used fluently
   *
   * @deprecated the pool cleaner period is unused, superseded by {@link #setRefreshPeriod(Duration)}
   */
  @Deprecated
  public PoolOptions setCleanerPeriod(int cleanerPeriod) {
    this.cleanerPeriod = cleanerPeriod;
    return this;
  }

  /**
   * @return the connection pool refresh period
   */
  public Duration getRefreshPeriod() {
    return refreshPeriod;
  }

  /**
   * Set the connection pool refresh period, the period must be positive.
   * <p/>
   * The pool is refreshed periodically to perform its maintenance tasks: connections that exceeded their keep alive
   * timeout or maximum lifetime are closed and expired connection acquisitions are timed out. The refresh period
   * bounds the resolution of the connect timeout.
   *
   * @param refreshPeriod the pool refresh period
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setRefreshPeriod(Duration refreshPeriod) {
    if (refreshPeriod == null || refreshPeriod.isZero() || refreshPeriod.isNegative()) {
      throw new IllegalArgumentException("refreshPeriod must be > 0");
    }
    this.refreshPeriod = refreshPeriod;
    return this;
  }

  /**
   * @return the max number of event-loop a pool will use, the default value is {@code 0} which implies
   * to reuse the current event-loop
   */
  public int getEventLoopSize() {
    return eventLoopSize;
  }

  /**
   * Set the number of event-loop the pool use.
   *
   * <ul>
   *   <li>when the size is {@code 0}, the client pool will use the current event-loop</li>
   *   <li>otherwise the client will create and use its own event loop</li>
   * </ul>
   *
   * The default size is {@code 0}.
   *
   * @param eventLoopSize  the new size
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setEventLoopSize(int eventLoopSize) {
    Arguments.require(eventLoopSize >= 0, "poolEventLoopSize must be >= 0");
    this.eventLoopSize = eventLoopSize;
    return this;
  }

  /**
   * Set the maximum requests allowed in the wait queue, any requests beyond the max size will result in
   * a ConnectionPoolTooBusyException.  If the value is set to a negative number then the queue will be unbounded.
   * @param maxWaitQueueSize the maximum number of waiting requests
   * @return a reference to this, so the API can be used fluently
   */
  public PoolOptions setMaxWaitQueueSize(int maxWaitQueueSize) {
    this.maxWaitQueueSize = maxWaitQueueSize;
    return this;
  }

  /**
   * Returns the maximum wait queue size
   * @return the maximum wait queue size
   */
  public int getMaxWaitQueueSize() {
    return maxWaitQueueSize;
  }

  public JsonObject toJson() {
    JsonObject json = new JsonObject();
    PoolOptionsConverter.toJson(this, json);
    return json;
  }
}
