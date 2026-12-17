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

import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.compression.CompressionOptions;
import io.netty.handler.codec.http2.CompressorHttp2ConnectionEncoder;
import io.netty.handler.codec.http2.DecoratingHttp2ConnectionEncoder;
import io.netty.handler.codec.http2.Http2Connection;
import io.netty.handler.codec.http2.Http2ConnectionEncoder;
import io.netty.handler.codec.http2.Http2Headers;
import io.netty.handler.codec.http2.Http2Stream;

/**
 * Compresses HTTP/2 responses, except the ones whose body the application already encoded.
 *
 * <p>Netty's {@link CompressorHttp2ConnectionEncoder} compresses a stream according to its
 * {@code content-encoding} header, so a response the application set {@code content-encoding: gzip} on
 * is compressed a second time. Streams marked with {@link #skipCompression(int)} have their headers
 * written by the plain encoder, so no compressor is attached to them and their data is written as is.
 */
class VertxCompressorHttp2ConnectionEncoder extends DecoratingHttp2ConnectionEncoder {

  private final Http2ConnectionEncoder plainEncoder;
  private final Http2ConnectionEncoder compressorEncoder;
  private final Http2Connection.PropertyKey skipCompressionKey;

  VertxCompressorHttp2ConnectionEncoder(Http2ConnectionEncoder plainEncoder, CompressionOptions[] compressionOptions) {
    this(plainEncoder, new CompressorHttp2ConnectionEncoder(plainEncoder, compressionOptions));
  }

  private VertxCompressorHttp2ConnectionEncoder(Http2ConnectionEncoder plainEncoder, Http2ConnectionEncoder compressorEncoder) {
    super(compressorEncoder);
    this.plainEncoder = plainEncoder;
    this.compressorEncoder = compressorEncoder;
    this.skipCompressionKey = plainEncoder.connection().newKey();
  }

  /**
   * Write the headers, and so the data, of this stream without compressing them.
   */
  void skipCompression(int streamId) {
    Http2Stream stream = connection().stream(streamId);
    if (stream != null) {
      stream.setProperty(skipCompressionKey, Boolean.TRUE);
    }
  }

  private Http2ConnectionEncoder encoder(int streamId) {
    Http2Stream stream = connection().stream(streamId);
    return stream != null && stream.getProperty(skipCompressionKey) != null ? plainEncoder : compressorEncoder;
  }

  @Override
  public ChannelFuture writeHeaders(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int padding,
                                    boolean endStream, ChannelPromise promise) {
    return encoder(streamId).writeHeaders(ctx, streamId, headers, padding, endStream, promise);
  }

  @Override
  public ChannelFuture writeHeaders(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int streamDependency,
                                    short weight, boolean exclusive, int padding, boolean endOfStream,
                                    ChannelPromise promise) {
    return encoder(streamId).writeHeaders(ctx, streamId, headers, streamDependency, weight, exclusive, padding,
      endOfStream, promise);
  }
}
