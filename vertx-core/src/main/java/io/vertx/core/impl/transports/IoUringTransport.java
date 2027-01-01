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

package io.vertx.core.impl.transports;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.socket.DatagramChannel;
import io.netty.channel.socket.InternetProtocolFamily;
import io.netty.channel.unix.DomainSocketAddress;
import io.netty.channel.unix.UnixChannelOption;
import io.netty.channel.uring.*;
import io.vertx.core.datagram.DatagramSocketOptions;
import io.vertx.core.net.TcpConfig;
import io.vertx.core.net.TcpOption;
import io.vertx.core.net.impl.SocketAddressImpl;
import io.vertx.core.spi.transport.Transport;

import java.net.SocketAddress;
import java.util.Objects;

import static io.vertx.core.impl.transports.NioTransport.configChildOption;
import static io.vertx.core.impl.transports.NioTransport.configOption;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class IoUringTransport implements Transport {

  private static volatile int pendingFastOpenRequestsThreshold = 256;

  /**
   * Return the number of pending TFO connections in SYN-RCVD state for TCP_FASTOPEN.
   * <p>
   * {@see #setPendingFastOpenRequestsThreshold}
   */
  public static int getPendingFastOpenRequestsThreshold() {
    return pendingFastOpenRequestsThreshold;
  }

  /**
   * Set the number of pending TFO connections in SYN-RCVD state for TCP_FASTOPEN
   * <p/>
   * If this value goes over a certain limit the server disables all TFO connections.
   */
  public static void setPendingFastOpenRequestsThreshold(int value) {
    if (value < 0) {
      throw new IllegalArgumentException("Invalid " + value);
    }
    pendingFastOpenRequestsThreshold = value;
  }

  private final IoUringIoHandlerConfig config;

  /**
   * Create an io_uring transport with Netty's default I/O handler configuration.
   */
  public IoUringTransport() {
    this.config = null;
  }

  /**
   * Create an io_uring transport with a custom I/O handler configuration, e.g. ring size, completion queue size,
   * buffer rings, etc...
   * <p>
   * This is a low level setting, meant to be used along with {@link io.vertx.core.internal.VertxBootstrap#transport}.
   * The configuration is read (and validated by Netty) each time an event loop group is created by this transport,
   * changes made afterward have no effect on existing event loops.
   *
   * @param config the io_uring I/O handler configuration
   */
  public IoUringTransport(IoUringIoHandlerConfig config) {
    this.config = Objects.requireNonNull(config, "config must not be null");
  }

  /**
   * @return the io_uring I/O handler configuration, or {@code null} when Netty defaults are used
   */
  public IoUringIoHandlerConfig config() {
    return config;
  }

  @Override
  public boolean supportsDomainSockets() {
    return true;
  }

  @Override
  public SocketAddress convert(io.vertx.core.net.SocketAddress address) {
    if (address.isDomainSocket()) {
      return new DomainSocketAddress(address.path());
    }
    return Transport.super.convert(address);
  }

  @Override
  public io.vertx.core.net.SocketAddress convert(SocketAddress address) {
    if (address instanceof DomainSocketAddress) {
      return new SocketAddressImpl(((DomainSocketAddress) address).path());
    }
    return Transport.super.convert(address);
  }

  @Override
  public boolean isAvailable() {
    return IoUring.isAvailable();
  }

  @Override
  public Throwable unavailabilityCause() {
    return IoUring.unavailabilityCause();
  }

  @Override
  public IoHandlerFactory ioHandlerFactory() {
    return config != null ? IoUringIoHandler.newFactory(config) : IoUringIoHandler.newFactory();
  }

  @Override
  public DatagramChannel datagramChannel(InternetProtocolFamily family) {
    return new IoUringDatagramChannel();
  }

  @Override
  public ChannelFactory<? extends DatagramChannel> datagramChannelFactory() {
    return IoUringDatagramChannel::new;
  }

  @Override
  public ChannelFactory<? extends Channel> channelFactory(boolean domainSocket) {
    if (domainSocket) {
      return IoUringDomainSocketChannel::new;
    }
    return IoUringSocketChannel::new;
  }

  @Override
  public ChannelFactory<? extends ServerChannel> serverChannelFactory(boolean domainSocket) {
    if (domainSocket) {
      return IoUringServerDomainSocketChannel::new;
    }
    return IoUringServerSocketChannel::new;
  }

  @Override
  public void configure(DatagramChannel channel, DatagramSocketOptions options) {
    channel.config().setOption(IoUringChannelOption.SO_REUSEPORT, options.isReusePort());
    Transport.super.configure(channel, options);
  }

  @Override
  public void configure(TcpConfig config, boolean domainSocket, ServerBootstrap bootstrap) {
    if (!domainSocket) {
      bootstrap.option(UnixChannelOption.SO_REUSEPORT, config.isSoReusePort());
      configOption(bootstrap, config, TcpOption.FASTOPEN, IoUringChannelOption.TCP_FASTOPEN);
      configChildOption(bootstrap, config, TcpOption.USER_TIMEOUT, IoUringChannelOption.TCP_USER_TIMEOUT);
      configChildOption(bootstrap, config, TcpOption.QUICKACK, IoUringChannelOption.TCP_QUICKACK);
      configChildOption(bootstrap, config, TcpOption.CORK, IoUringChannelOption.TCP_CORK);
      if (!NioTransport.isNullOrZero(config, TcpOption.KEEPCNT)) {
        configChildOption(bootstrap, config, TcpOption.KEEPCNT, IoUringChannelOption.TCP_KEEPCNT);
      }
      if (!NioTransport.isNullOrZero(config, TcpOption.KEEPINTVL)) {
        configChildOption(bootstrap, config, TcpOption.KEEPINTVL, IoUringChannelOption.TCP_KEEPINTVL);
      }
      if (!NioTransport.isNullOrZero(config, TcpOption.KEEPIDLE)) {
        configChildOption(bootstrap, config, TcpOption.KEEPIDLE, IoUringChannelOption.TCP_KEEPIDLE);
      }
    }
    Transport.super.configure(config, domainSocket, bootstrap);
  }

  @Override
  public void configure(TcpConfig config, boolean domainSocket, Bootstrap bootstrap) {
    if (!domainSocket) {
      configOption(bootstrap, config, TcpOption.FASTOPEN_CONNECT, IoUringChannelOption.TCP_FASTOPEN_CONNECT);
      configOption(bootstrap, config, TcpOption.USER_TIMEOUT, IoUringChannelOption.TCP_USER_TIMEOUT);
      configOption(bootstrap, config, TcpOption.QUICKACK, IoUringChannelOption.TCP_QUICKACK);
      configOption(bootstrap, config, TcpOption.CORK, IoUringChannelOption.TCP_CORK);
      if (!NioTransport.isNullOrZero(config, TcpOption.KEEPCNT)) {
        configOption(bootstrap, config, TcpOption.KEEPCNT, IoUringChannelOption.TCP_KEEPCNT);
      }
      if (!NioTransport.isNullOrZero(config, TcpOption.KEEPINTVL)) {
        configOption(bootstrap, config, TcpOption.KEEPINTVL, IoUringChannelOption.TCP_KEEPINTVL);
      }
      if (!NioTransport.isNullOrZero(config, TcpOption.KEEPIDLE)) {
        configOption(bootstrap, config, TcpOption.KEEPIDLE, IoUringChannelOption.TCP_KEEPIDLE);
      }
    }
    Transport.super.configure(config, domainSocket, bootstrap);
  }
}
