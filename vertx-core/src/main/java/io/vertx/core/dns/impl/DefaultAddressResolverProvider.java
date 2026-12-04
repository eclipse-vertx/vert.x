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

package io.vertx.core.dns.impl;

import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.resolver.InetNameResolver;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Promise;
import io.netty.util.internal.SocketUtils;
import io.vertx.core.Future;
import io.vertx.core.dns.AddressResolverOptions;
import io.vertx.core.internal.VertxInternal;
import io.vertx.core.spi.dns.AddressResolverProvider;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Arrays;
import java.util.List;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class DefaultAddressResolverProvider implements AddressResolverProvider {

  private final VertxInternal vertx;

  public DefaultAddressResolverProvider(VertxInternal vertx) {
    this.vertx = vertx;
  }

  @Override
  public AddressResolverGroup<InetSocketAddress> resolver(AddressResolverOptions options) {
    return new AddressResolverGroup<>() {
      @Override
      protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) throws Exception {
        return new InetNameResolver(executor) {
          @Override
          protected void doResolve(String inetHost, Promise<InetAddress> promise) throws Exception {
            vertx
              .executeBlockingInternal(() -> SocketUtils.addressByName(inetHost))
              .onComplete(ar -> {
                if (ar.succeeded()) {
                  promise.setSuccess(ar.result());
                } else {
                  promise.setFailure(ar.cause());
                }
              });
          }
          @Override
          protected void doResolveAll(String inetHost, Promise<List<InetAddress>> promise) throws Exception {
            vertx
              .executeBlockingInternal(() -> Arrays.asList(SocketUtils.allAddressesByName(inetHost)))
              .onComplete(ar -> {
                if (ar.succeeded()) {
                  promise.setSuccess(ar.result());
                } else {
                  promise.setFailure(ar.cause());
                }
              });
          }
        }.asAddressResolver();
      }
    };
  }

  @Override
  public Future<Void> close() {
    return Future.succeededFuture();
  }
}
