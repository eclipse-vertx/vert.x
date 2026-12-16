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
package io.vertx.tests.net;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.ImmediateEventExecutor;
import io.vertx.core.Completable;
import io.vertx.core.Future;
import io.vertx.core.net.impl.ConnectionGroup;
import io.vertx.core.net.impl.ShutdownEvent;
import org.junit.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class ConnectionGroupTest {

  @Test
  public void testShutdownEventOfFirstShutdown() {
    List<Duration> shutdowns = new ArrayList<>();
    List<Completable<Void>> completions = new ArrayList<>();
    ConnectionGroup group = new ConnectionGroup(ImmediateEventExecutor.INSTANCE) {
      @Override
      protected void handleShutdown(Duration timeout, Completable<Void> completion) {
        shutdowns.add(timeout);
        completions.add(completion);
      }
    };
    List<Duration> events = new ArrayList<>();
    EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter() {
      @Override
      public void userEventTriggered(ChannelHandlerContext ctx, Object evt) {
        if (evt instanceof ShutdownEvent) {
          events.add(((ShutdownEvent) evt).timeout());
        }
      }
    });
    group.add(channel);
    Future<Void> fut1 = group.shutdown(Duration.ofSeconds(30));
    // Repeat while the shutdown is in progress
    Future<Void> fut2 = group.shutdown(Duration.ZERO);
    assertEquals(List.of(Duration.ofSeconds(30)), shutdowns);
    assertEquals(List.of(), events);
    completions.get(0).succeed();
    // A single event is emitted, the event of the first shutdown
    assertEquals(List.of(Duration.ofSeconds(30)), events);
    // The grace period of the first shutdown is in progress
    assertTrue(channel.isActive());
    assertFalse(fut1.isComplete());
    assertFalse(fut2.isComplete());
  }
}
