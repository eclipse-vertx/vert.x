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

package io.vertx.core.http.impl;

import io.vertx.core.internal.streams.FailedWrite;
import io.vertx.core.internal.http.ContentEncoder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpStatusClass;
import io.netty.handler.stream.ChunkedInput;
import io.netty.handler.stream.ChunkedNioFile;
import io.vertx.codegen.annotations.Nullable;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.*;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.buffer.BufferInternal;
import io.vertx.core.internal.http.HttpServerResponseInternal;
import io.vertx.core.internal.streams.WriteResult;
import io.vertx.core.net.HostAndPort;
import io.vertx.core.net.NetSocket;
import io.vertx.core.net.impl.UncloseableChunkedNioFile;
import io.vertx.core.streams.ReadStream;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.util.Map.Entry;
import java.util.Set;

import static io.vertx.core.http.HttpHeaders.*;

/**
 * @author <a href="mailto:julien@julienviet.com">Julien Viet</a>
 */
public class HttpServerResponseImpl implements HttpServerResponseInternal, ContentEncoder {

  private static final String HEAD_ALREADY_SENT = "Response head already sent";

  private final HttpServerStream stream;
  private final HttpServerConnection conn;
  private final ContextInternal context;
  private final boolean push;
  private final MultiMap headersMap;
  private MultiMap trailedMap;
  private boolean chunked;
  private boolean headWritten;
  private Buffer pendingAltSvc;
  private Promise<Void> pendingAltSvcPromise;
  private boolean ended;
  private boolean closed;
  private long bytesWritten;
  private CookieJar cookies;
  private HttpResponseStatus status = HttpResponseStatus.OK;
  private String statusMessage; // Not really used but we keep the message for the getStatusMessage()
  private Handler<Void> drainHandler;
  private Handler<Throwable> exceptionHandler;
  private Handler<Void> headersEndHandler;
  private Handler<Void> bodyEndHandler;
  private Handler<Void> closeHandler;
  private Handler<Void> endHandler;
  private Future<NetSocket> netSocket;
  private HttpMethod requestMethod;
  private HostAndPort requestAuthority;
  private CharSequence requestCookie;

  public HttpServerResponseImpl(HttpServerStream stream,
                                ContextInternal context,
                                boolean push) {
    this.stream = stream;
    this.context = context;
    this.conn = stream.connection();
    this.push = push;
    this.headersMap = conn.newHeaders();
  }

  void init(HttpRequestHead head) {
    this.requestMethod = head.method();
    this.requestAuthority = head.authority;
    this.requestCookie = head.headers().get(io.vertx.core.http.HttpHeaders.COOKIE);
  }

  public boolean isPush() {
    return push;
  }

  void handleReset(long code) {
    handleException(new StreamResetException(code));
  }

  void handleException(Throwable cause) {
    Handler<Throwable> handler = ended ? null : exceptionHandler;
    if (handler != null) {
      handler.handle(cause);
    }
  }

  void handleClose(Void v) {
    closed = true;
    Handler<Void> handler = closeHandler;
    if (handler != null) {
      handler.handle(null);
    }
  }

  private void checkHeadWritten() {
    if (headWritten) {
      throw new IllegalStateException(HEAD_ALREADY_SENT);
    }
  }

  @Override
  public HttpServerResponseInternal exceptionHandler(Handler<Throwable> handler) {
    if (handler != null) {
      checkValid();
    }
    exceptionHandler = handler;
    return this;
  }

  @Override
  public int getStatusCode() {
    return status.code();
  }

  @Override
  public HttpServerResponse setStatusCode(int statusCode) {
    if (statusCode < 0) {
      throw new IllegalArgumentException("code: " + statusCode + " (expected: 0+)");
    }
    checkHeadWritten();
    this.status = HttpResponseStatus.valueOf(statusCode);
    return this;
  }

  @Override
  public String getStatusMessage() {
    if (statusMessage == null) {
      return status.reasonPhrase();
    }
    return statusMessage;
  }

  @Override
  public HttpServerResponse setStatusMessage(String statusMessage) {
    checkHeadWritten();
    this.statusMessage = statusMessage;
    return this;
  }

  @Override
  public HttpServerResponse setChunked(boolean chunked) {
    checkHeadWritten();
    this.chunked = chunked;
    return this;
  }

  @Override
  public boolean isChunked() {
    return chunked;
  }

  @Override
  public MultiMap headers() {
    return headersMap;
  }

  @Override
  public HttpServerResponse putHeader(String name, String value) {
    checkHeadWritten();
    headers().set(name, value);
    return this;
  }

  @Override
  public HttpServerResponse putHeader(CharSequence name, CharSequence value) {
    checkHeadWritten();
    headers().set(name, value);
    return this;
  }

  @Override
  public HttpServerResponse putHeader(String name, Iterable<String> values) {
    checkHeadWritten();
    headers().set(name, values);
    return this;
  }

  @Override
  public HttpServerResponse putHeader(CharSequence name, Iterable<CharSequence> values) {
    checkHeadWritten();
    headers().set(name, values);
    return this;
  }

  @Override
  public MultiMap trailers() {
    MultiMap ret = trailedMap;
    if (ret == null) {
      ret = conn.newHeaders();
      trailedMap = ret;
    }
    return ret;
  }

  @Override
  public HttpServerResponse putTrailer(String name, String value) {
    checkValid();
    trailers().set(name, value);
    return this;
  }

  @Override
  public HttpServerResponse putTrailer(CharSequence name, CharSequence value) {
    checkValid();
    trailers().set(name, value);
    return this;
  }

  @Override
  public HttpServerResponse putTrailer(String name, Iterable<String> values) {
    checkValid();
    trailers().set(name, values);
    return this;
  }

  @Override
  public HttpServerResponse putTrailer(CharSequence name, Iterable<CharSequence> value) {
    checkValid();
    trailers().set(name, value);
    return this;
  }

  @Override
  public HttpServerResponse closeHandler(Handler<Void> handler) {
    if (handler != null) {
      checkValid();
    }
    closeHandler = handler;
    return this;
  }

  @Override
  public HttpServerResponse endHandler(@Nullable Handler<Void> handler) {
    if (handler != null) {
      checkValid();
    }
    endHandler = handler;
    return this;
  }

  @Override
  public Future<Void> writeInterimResponse(int statusCode, MultiMap headers) {
    if (!HttpResponseHead.isInterim(statusCode)) {
      throw new IllegalArgumentException("Not an interim response status code: " + statusCode);
    }
    checkHeadWritten();
    MultiMap interimHeaders = conn.newHeaders();
    for (Entry<String, String> header : headers) {
      interimHeaders.add(header.getKey(), header.getValue());
    }
    // Connection-specific headers are forbidden on HTTP/2 (RFC 9113 8.2.2) and HTTP/3 (RFC 9114 4.2)
    interimHeaders.remove(io.vertx.core.http.HttpHeaders.CONNECTION);
    interimHeaders.remove(io.vertx.core.http.HttpHeaders.KEEP_ALIVE);
    interimHeaders.remove(io.vertx.core.http.HttpHeaders.PROXY_CONNECTION);
    interimHeaders.remove(io.vertx.core.http.HttpHeaders.TRANSFER_ENCODING);
    interimHeaders.remove(io.vertx.core.http.HttpHeaders.UPGRADE);
    interimHeaders.remove(io.vertx.core.http.HttpHeaders.TE);
    interimHeaders.remove(io.vertx.core.http.HttpHeaders.CONTENT_LENGTH);
    return stream.writeHead(new HttpResponseHead(statusCode, HttpResponseStatus.valueOf(statusCode).reasonPhrase(), interimHeaders));
  }

  @Override
  public Future<Void> writeHead() {
    checkHeadWritten();
    Future<Void> fut = checkSendHeaders();
    if (fut == null) {
      // The headers end handler wrote the head
      throw new IllegalStateException(HEAD_ALREADY_SENT);
    }
    return fut;
  }

  @Override
  public WriteResult write(Buffer chunk) {
    return write(((BufferInternal) chunk).getByteBuf(), false);
  }

  @Override
  public Future<Void> write(String chunk, String enc) {
    return write(Buffer.buffer(chunk, enc));
  }

  @Override
  public Future<Void> write(String chunk) {
    return write(Buffer.buffer(chunk));
  }

  @Override
  public Future<Void> end(String chunk) {
    return end(Buffer.buffer(chunk));
  }

  @Override
  public Future<Void> end(String chunk, String enc) {
    return end(Buffer.buffer(chunk, enc));
  }

  @Override
  public WriteResult end(Buffer chunk) {
    return write(((BufferInternal) chunk).getByteBuf(), true);
  }

  @Override
  public WriteResult end() {
    return write(null, true);
  }

  @Override
  public ContentEncoder contentEncoder() {
    return this;
  }

  @Override
  public WriteResult write(ByteBuf chunk) {
    return writeByteBuf(chunk, false);
  }

  @Override
  public WriteResult end(ByteBuf chunk) {
    return writeByteBuf(chunk, true);
  }

  private WriteResult writeByteBuf(ByteBuf chunk, boolean end) {
    if (ended) {
      chunk.release();
      return new FailedWrite(context, "Response has already been written");
    }
    return write(chunk, end);
  }

  Future<NetSocket> netSocket(ReadStream<Buffer> inbound) {
    if (netSocket != null) {
      return netSocket;
    }
    status = HttpResponseStatus.OK;
    Future<Void> head = checkSendHeaders();
    if (netSocket == null) {
      if (head == null) {
        netSocket = context.failedFuture("Response for CONNECT already sent");
      } else {
        HttpNetSocket ns = HttpNetSocket.netSocket(stream, context, inbound, this);
        netSocket = Future.succeededFuture(ns);
      }
    }
    return netSocket;
  }

  private WriteResult write(ByteBuf chunk, boolean end) {
    MultiMap trailers = !end || isContentAlwaysEmpty() ? null : trailedMap;
    WriteResult future = write_(chunk, end, trailers);
    if (end) {
      Handler<Void> bodyEndHandler = this.bodyEndHandler;
      Handler<Void> endHandler = this.endHandler;
      if (bodyEndHandler != null) {
        context.dispatch(bodyEndHandler);
      }
      if (endHandler != null) {
        context.dispatch(endHandler);
      }
    }
    return future;
  }

  private WriteResult write_(ByteBuf chunk, boolean end, MultiMap trailers) {
    if (ended) {
      throw new IllegalStateException("Response has already been written");
    }
    ended = end;
    if (end && trailers == null && !headWritten && requiresContentLengthHeader()) {
      headers().set(HttpHeaderNames.CONTENT_LENGTH, chunk == null ? "0" : HttpUtils.positiveLongToString(chunk.readableBytes()));
    }
    if (prepareHeaders()) {
      HttpResponseHead head = new HttpResponseHead(status.code(), status.reasonPhrase(), headersMap);
      if (pendingAltSvc != null) {
        stream.head(head).write(BufferInternal.buffer(Unpooled.EMPTY_BUFFER));
        writePendingAltSvc();
      } else {
        stream.head(head);
      }
    }
    if (chunk != null) {
      bytesWritten += chunk.readableBytes();
      if (isContentAlwaysEmpty()) {
        // Suppressed chunk: write an empty buffer so the result remains sequenced with the other stream writes
        chunk.release();
        chunk = Unpooled.EMPTY_BUFFER;
      }
    }
    ContentEncoder encoder = stream.contentEncoder();
    if (trailers != null) {
      if (chunk != null) {
        encoder.write(chunk);
      }
      return stream.end(trailers);
    } else if (end) {
      return chunk != null ? encoder.end(chunk) : encoder.end();
    } else {
      return encoder.write(chunk);
    }
  }

  private boolean isContentAlwaysEmpty() {
    return requestMethod == HttpMethod.HEAD
      || status == HttpResponseStatus.NO_CONTENT
      || status == HttpResponseStatus.RESET_CONTENT
      || status == HttpResponseStatus.NOT_MODIFIED
      || status.codeClass() == HttpStatusClass.INFORMATIONAL;
  }

  private boolean requiresContentLengthHeader() {
    return requestMethod != HttpMethod.HEAD && status != HttpResponseStatus.NOT_MODIFIED && !headersMap.contains(HttpHeaderNames.CONTENT_LENGTH);
  }

  private Future<Void> checkSendHeaders() {
    if (!prepareHeaders()) {
      return null;
    }
    Future<Void> fut = stream
      .head(new HttpResponseHead(status.code(), status.reasonPhrase(), headersMap))
      .write(BufferInternal.buffer(Unpooled.EMPTY_BUFFER));
    writePendingAltSvc();
    return fut;
  }

  private boolean prepareHeaders() {
    if (!headWritten) {
      Handler<Void> handler = headersEndHandler;
      if (handler != null) {
        context.dispatch(handler);
        if (headWritten) {
          // The headers end handler wrote the head
          return false;
        }
      }
      if (cookies != null) {
        setCookies();
      }
      // Connection-specific headers are forbidden on HTTP/2 (RFC 9113 8.2.2) and HTTP/3 (RFC 9114 4.2)
      headersMap.remove(io.vertx.core.http.HttpHeaders.CONNECTION);
      headersMap.remove(io.vertx.core.http.HttpHeaders.KEEP_ALIVE);
      headersMap.remove(io.vertx.core.http.HttpHeaders.PROXY_CONNECTION);
      headersMap.remove(io.vertx.core.http.HttpHeaders.TRANSFER_ENCODING);
      headersMap.remove(io.vertx.core.http.HttpHeaders.UPGRADE);
      headersMap.remove(io.vertx.core.http.HttpHeaders.TE);
      // Sanitize
      if (status == HttpResponseStatus.RESET_CONTENT) {
        headersMap.set(io.vertx.core.http.HttpHeaders.CONTENT_LENGTH, "0");
      } else if (status.codeClass() == HttpStatusClass.INFORMATIONAL || status == HttpResponseStatus.NO_CONTENT) {
        headersMap.remove(io.vertx.core.http.HttpHeaders.CONTENT_LENGTH);
      }
      headWritten = true;
      return true;
    } else {
      return false;
    }
  }

  private void setCookies() {
    for (ServerCookie cookie: cookies) {
      if (cookie.isChanged()) {
        headersMap.add(SET_COOKIE, cookie.encode());
      }
    }
  }

  @Override
  public Future<Void> writeCustomFrame(int type, int flags, Buffer payload) {
    checkValid();
    checkSendHeaders();
    // The headers end handler might have ended the response
    checkValid();
    return stream.writeFrame(type, flags, payload);
  }

  private void checkValid() {
    if (ended) {
      throw new IllegalStateException("Response has already been written");
    }
  }

  void handleWriteQueueDrained(Void v) {
    Handler<Void> handler = drainHandler;
    if (!ended && handler != null) {
      handler.handle(null);
    }
  }

  @Override
  public boolean writeQueueFull() {
    checkValid();
    return !stream.isWritable();
  }

  @Override
  public HttpServerResponseInternal setWriteQueueMaxSize(int maxSize) {
    checkValid();
    // It does not seem to be possible to configure this at the moment
    return this;
  }

  @Override
  public HttpServerResponseInternal drainHandler(Handler<Void> handler) {
    if (handler != null) {
      checkValid();
    }
    drainHandler = handler;
    return this;
  }

  @Override
  public Future<Void> sendFile(String filename, long offset, long length) {
    if (offset < 0) {
      return context.failedFuture("offset : " + offset + " (expected: >= 0)");
    }
    if (length < 0) {
      return context.failedFuture("length : " + length + " (expected: >= 0)");
    }
    checkValid();
    if (conn.supportsSendFile()) {
      return sendFileInternal(filename, offset, length);
    } else {
      return sendAsyncFile(filename, offset, length);
    }
  }

  @Override
  public Future<Void> sendFile(RandomAccessFile file, long offset, long length) {
    if (!headersMap.contains(io.vertx.core.http.HttpHeaders.CONTENT_TYPE)) {
      headersMap.set(CONTENT_TYPE, APPLICATION_OCTET_STREAM);
    }
    long size;
    try {
      size = file.length();
    } catch (IOException e) {
      return context.failedFuture(e);
    }
    return sendFileInternal(offset, length, size, file, null, false);
  }

  @Override
  public Future<Void> sendFile(FileChannel channel, long offset, long length) {
    if (!headersMap.contains(io.vertx.core.http.HttpHeaders.CONTENT_TYPE)) {
      headersMap.set(CONTENT_TYPE, APPLICATION_OCTET_STREAM);
    }
    long size;
    try {
      size = channel.size();
    } catch (IOException e) {
      return context.failedFuture(e);
    }
    return sendFileInternal(offset, length, size, null, channel, false);
  }

  private Future<Void> sendAsyncFile(String filename, long offset, long length) {
    return HttpUtils
      .resolveFile(context, filename, offset, length)
      .compose(file -> {
        long fileLength = file.getReadLength();
        long contentLength = Math.min(length, fileLength);
        // fail early before status code/headers are written to the response
        if (headersMap.get(HttpHeaderNames.CONTENT_LENGTH) == null) {
          putHeader(HttpHeaderNames.CONTENT_LENGTH, HttpUtils.positiveLongToString(contentLength));
        }
        if (headersMap.get(HttpHeaderNames.CONTENT_TYPE) == null) {
          String contentType = MimeMapping.mimeTypeForFilename(filename);
          if (contentType != null) {
            putHeader(HttpHeaderNames.CONTENT_TYPE, contentType);
          }
        }
        checkSendHeaders();
        Future<Void> fut = file.pipeTo(this);
        return fut
          .eventually(file::close);
      });
  }

  private Future<Void> sendFileInternal(String filename, long offset, long length) {
    File file = context.owner().fileResolver().resolve(filename);
    long size;
    RandomAccessFile raf;
    try {
      raf = new RandomAccessFile(file, "r");
      size = raf.length();
    } catch (Exception e) {
      return context.failedFuture(e);
    }
    if (!headersMap.contains(io.vertx.core.http.HttpHeaders.CONTENT_TYPE)) {
      CharSequence mimeType = MimeMapping.mimeTypeForFilename(filename);
      if (mimeType == null) {
        mimeType = APPLICATION_OCTET_STREAM;
      }
      headersMap.set(CONTENT_TYPE, mimeType);
    }
    return sendFileInternal(offset, length, size, raf, null, true);
  }

  private Future<Void> sendFileInternal(long offset, long length, long size, RandomAccessFile file, FileChannel channel, boolean close) {
    Future<Void> fut = null;
    try {
      long actualLength = Math.min(length, size - offset);
      long actualOffset = Math.min(offset, size);
      if (actualLength < 0) {
        return context.failedFuture("offset : " + offset + " is larger than the requested file length : " + size);
      }
      ChunkedInput<ByteBuf> chunkedFile;
      try {
        if (file != null) {
          channel = file.getChannel();
        }
        if (close) {
          chunkedFile = new ChunkedNioFile(channel, actualOffset, actualLength, 8192);
        } else {
          chunkedFile = new UncloseableChunkedNioFile(channel, actualOffset, actualLength);
        }
      } catch (IOException e) {
        return context.failedFuture(e);
      }
      fut = sendFileInternal(chunkedFile);
    } finally {
      if (fut == null && close) {
        try {
          if (file != null) {
            file.close();
          } else {
            channel.close();
          }
        } catch (Exception ignore) {
        }
      }
    }
    return fut;
  }

  private Future<Void> sendFileInternal(ChunkedInput<ByteBuf> file) {
    if (requiresContentLengthHeader()) {
      if (headersMap.get(HttpHeaderNames.CONTENT_LENGTH) == null) {
        putHeader(HttpHeaderNames.CONTENT_LENGTH, HttpUtils.positiveLongToString(file.length()));
      }
    }
    checkSendHeaders();
    Promise<Void> promise = context.promise();
    ended = true;
    bytesWritten += file.length();
    if (isContentAlwaysEmpty()) {
      try {
        file.close();
      } catch (Exception ignore) {
      }
      stream.end().onComplete(promise);
    } else {
      stream.sendFile(file, promise);
    }
    Future<Void> future = promise.future();
    Handler<Void> bodyEndHandler = this.bodyEndHandler;
    if (bodyEndHandler != null) {
      future.onSuccess(bodyEndHandler);
    }
    Handler<Void> endHandler = this.endHandler;
    if (endHandler != null) {
      future.onSuccess(endHandler);
    }

    return future;
  }

  @Override
  public boolean ended() {
    return ended;
  }

  @Override
  public boolean closed() {
    return closed;
  }

  @Override
  public boolean headWritten() {
    return headWritten;
  }

  @Override
  public HttpServerResponse headersEndHandler(@Nullable Handler<Void> handler) {
    headersEndHandler = handler;
    return this;
  }

  @Override
  public HttpServerResponse bodyEndHandler(@Nullable Handler<Void> handler) {
    bodyEndHandler = handler;
    return this;
  }

  @Override
  public long bytesWritten() {
    return bytesWritten;
  }

  @Override
  public long streamId() {
    return stream.id();
  }

  @Override
  public Future<Void> reset(long code) {
    return stream.writeReset(code);
  }

  @Override
  public Future<Boolean> cancel() {
    return stream.cancel();
  }

  @Override
  public Future<HttpServerResponse> push(HttpMethod method, HostAndPort authority, String path, MultiMap headers) {
    if (push) {
      throw new IllegalStateException("A push response cannot promise another push");
    }
    if (authority == null) {
      authority = requestAuthority;
    }
    checkValid();
    HostAndPort h = authority;
    Future<HttpServerStream> fut = stream.sendPush(authority, method, headers, path, stream.priority());
    return fut.map(pushStream -> {
      HttpServerResponseImpl response = new HttpServerResponseImpl(pushStream, context, true);
      response.requestMethod = method;
      response.requestAuthority = h;
      PushStreamHandler push = new PushStreamHandler(pushStream, response, context);
      push.init();
      return push.response;
    });
  }

  private static class PushStreamHandler {

    protected final ContextInternal context;
    protected final HttpServerStream stream;
    protected final HttpServerResponseImpl response;

    public PushStreamHandler(HttpServerStream stream, HttpServerResponseImpl response, ContextInternal context) {
      this.context = context;
      this.stream = stream;
      this.response = response;
    }

    void init() {
      stream.headHandler(this::handleHeaders);
      stream.resetHandler(this::handleReset);
      stream.exceptionHandler(this::handleException);
      stream.closeHandler(response::handleClose);
      stream.trailersHandler(this::handleTrailers);
      stream.customFrameHandler(this::handleCustomFrame);
      stream.priorityChangeHandler(this::handlePriorityChange);
      stream.drainHandler(response::handleWriteQueueDrained);
    }

    public void handleHeaders(HttpRequestHead headers) {
      // Do nothing ???
    }

    public void handleReset(long errorCode) {
      response.handleReset(errorCode);
    }

    public void handleException(Throwable cause) {
      response.handleException(cause);
    }

    public void handleData(Buffer data) {
      throw new UnsupportedOperationException();
    }

    public void handleTrailers(MultiMap trailers) {
      throw new UnsupportedOperationException();
    }

    public void handleCustomFrame(HttpFrame frame) {
      throw new UnsupportedOperationException();
    }

    public void handlePriorityChange(StreamPriority streamPriority) {
      throw new UnsupportedOperationException();
    }

  }

  @Override
  public HttpServerResponse setStreamPriority(StreamPriority priority) {
    stream.updatePriority(priority);
    return this;
  }

  CookieJar cookies() {
    // avoid double parsing
    if (cookies == null) {
      CharSequence cookieHeader = requestCookie;
      if (cookieHeader == null) {
        cookies = new CookieJar();
      } else {
        cookies = new CookieJar(cookieHeader);
      }
    }
    return cookies;
  }

  @Override
  public HttpServerResponse addCookie(Cookie cookie) {
    checkHeadWritten();
    cookies().add((ServerCookie) cookie);
    return this;
  }

  @Override
  public @Nullable Cookie removeCookie(String name, boolean invalidate) {
    checkHeadWritten();
    return cookies().removeOrInvalidate(name, invalidate);
  }

  @Override
  public @Nullable Cookie removeCookie(String name, String domain, String path, boolean invalidate) {
    checkHeadWritten();
    return cookies().removeOrInvalidate(name, domain, path, invalidate);
  }

  @Override
  public @Nullable Set<Cookie> removeCookies(String name, boolean invalidate) {
    checkHeadWritten();
    return (Set) cookies().removeOrInvalidateAll(name, invalidate);
  }

  @Override
  public Future<Void> writeAltSvc(String advertisement) {
    switch (stream.version()) {
      case HTTP_2:
      case HTTP_3:
        Buffer value = Buffer.buffer();
        value.appendShort((short)0);
        value.appendString(advertisement);
        checkValid();
        if (headWritten) {
          if (stream.version() == HttpVersion.HTTP_3) {
            return context.succeededFuture();
          }
        } else {
          if (pendingAltSvc != null) {
            throw new IllegalStateException("An alternative service advertisement is already pending");
          }
          Promise<Void> promise = context.promise();
          pendingAltSvc = value;
          pendingAltSvcPromise = promise;
          return promise.future();
        }
        return stream.writeFrame(0xA, 0, value);
    }
    return context.succeededFuture();
  }

  private void writePendingAltSvc() {
    if (pendingAltSvc != null) {
      if (stream.version() == HttpVersion.HTTP_3) {
        // HTTP/3 streams cannot write custom frames yet
        pendingAltSvcPromise.complete();
      } else {
        stream.writeFrame(0xA, 0, pendingAltSvc).onComplete(pendingAltSvcPromise);
      }
    }
  }
}
