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

package io.vertx.core.http;

import io.vertx.codegen.annotations.*;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.net.HostAndPort;
import io.vertx.core.net.NetSocket;
import io.vertx.core.streams.Pipe;
import io.vertx.core.streams.ReadStream;
import io.vertx.core.streams.WriteStream;

import java.util.function.Function;

/**
 * Represents a client-side HTTP request.
 * <p>
 * Instances are created by an {@link HttpClient} instance, via one of the methods corresponding to the
 * specific HTTP methods, or the generic request methods. On creation the request will not have been written to the
 * wire.
 * <p>
 * Once a request has been obtained, headers can be set on it, and data can be written to its body if required. Once
 * you are ready to send the request, one of the {@link #end()} methods should be called.
 * <p>
 * Nothing is actually sent until the request has been internally assigned an HTTP connection.
 * <p>
 * The {@link HttpClient} instance will return an instance of this class immediately, even if there are no HTTP
 * connections available in the pool. Any requests sent before a connection is assigned will be queued
 * internally and actually sent when an HTTP connection becomes available from the pool.
 * <p>
 * The headers of the request are queued for writing either when the {@link #end()} method is called, or, when the first
 * part of the body is written, whichever occurs first.
 * <p>
 * This class supports both chunked and non-chunked HTTP.
 * <p>
 * It implements {@link io.vertx.core.streams.WriteStream} so it can be used with
 * {@link io.vertx.core.streams.Pipe} to pipe data with flow control.
 * <p>
 * An example of using this class is as follows:
 * <p>
 *
 * @author <a href="http://tfox.org">Tim Fox</a>
 */
@VertxGen
public interface HttpClientRequest extends WriteStream<Buffer> {

  @Override
  HttpClientRequest exceptionHandler(Handler<Throwable> handler);

  @Override
  HttpClientRequest setWriteQueueMaxSize(int maxSize);

  @Override
  HttpClientRequest drainHandler(Handler<Void> handler);

  /**
   * Override the request authority initially set by the client.
   *
   * <ul>
   *   <li>when using HTTP/1.x this overrides the request {@code host} header</li>
   *   <li>when using HTTP/2 this sets the {@code authority} pseudo header</li>
   * </lu>
   *
   * <p>When the port is a negative value, the default scheme port will be used.</p>
   *
   * <p>According to the protocol, it can set to {@code null} (although it is not common), e.g. an HTTP/2 request
   * can have a null authority when it carries an {@code host} header.</p>
   *
   * @param authority override the request authority
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest authority(HostAndPort authority);

  /**
   * @return the current request authority
   */
  HostAndPort authority();

  /**
   * Set the request to follow HTTP redirects up to {@link HttpClientOptions#getMaxRedirects()}.
   *
   * @param followRedirects {@code true} to follow HTTP redirects
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest setFollowRedirects(boolean followRedirects);

  /**
   * @return whether HTTP redirections should be followed
   */
  boolean isFollowRedirects();

  /**
   * Set the max number of HTTP redirects this request will follow. The default is {@code 0} which means
   * no redirects.
   *
   * @param maxRedirects the number of HTTP redirect to follow
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest setMaxRedirects(int maxRedirects);

  /**
   * @return the maximum number of HTTP redirections to follow
   */
  int getMaxRedirects();

  /**
   * @return the maximum size in bytes of the redirect buffer when redirecting QUERY requests
   */
  int maxRedirectBufferSize();

  /**
   * Set the maximum size of the redirect buffer in bytes when redirecting QUERY requests.
   *
   * @param maxRedirectBufferSize the maximum buffer size
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest maxRedirectBufferSize(int maxRedirectBufferSize);

  /**
   * @return the number of followed redirections for the current HTTP request
   */
  int numberOfRedirections();

  /**
   * If chunked is true then the request will be set into HTTP chunked mode
   *
   * @param chunked true if chunked encoding
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest setChunked(boolean chunked);

  /**
   * @return Is the request chunked?
   */
  boolean isChunked();

  /**
   * The HTTP method for the request.
   */
  HttpMethod getMethod();

  /**
   * Set the HTTP method for this request.
   *
   * @param method the HTTP method
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest setMethod(HttpMethod method);

  /**
   * @return the absolute URI corresponding to the HTTP request
   */
  default String absoluteURI() {
    String uri = getURI();
    if (uri.startsWith("http://") || uri.startsWith("https://")) {
      return uri;
    } else {
      return (connection().isSsl() ? "https://" : "http://") + authority() + uri;
    }
  }

  /**
   * @return The URI of the request.
   */
  String getURI();

  /**
   * Set the request uri.
   *
   * @param uri the request uri
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest setURI(String uri);

  /**
   * @return The path part of the uri. For example /somepath/somemorepath/someresource.foo
   */
  String path();

  /**
   * @return the query part of the uri. For example someparam=32&amp;someotherparam=x
   */
  String query();

  /**
   * @return The HTTP headers
   */
  @CacheReturn
  MultiMap headers();

  /**
   * Put an HTTP header
   *
   * @param name  The header name
   * @param value The header value
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest putHeader(String name, String value);

  /**
   * Like {@link #putHeader(String, String)} but using CharSequence
   */
  @GenIgnore(GenIgnore.PERMITTED_TYPE)
  @Fluent
  HttpClientRequest putHeader(CharSequence name, CharSequence value);

  /**
   * Put an HTTP header with multiple values
   *
   * @param name   The header name
   * @param values The header values
   * @return @return a reference to this, so the API can be used fluently
   */
  @GenIgnore(GenIgnore.PERMITTED_TYPE)
  @Fluent
  HttpClientRequest putHeader(String name, Iterable<String> values);

  /**
   * Like {@link #putHeader(String, Iterable)} but using CharSequence
   */
  @GenIgnore(GenIgnore.PERMITTED_TYPE)
  @Fluent
  HttpClientRequest putHeader(CharSequence name, Iterable<CharSequence> values);

  /**
   * Returns the HTTP trailers of this request, the map is created on the first call.
   *
   * <p> Calling this method commits the request to sending trailers when it ends: HTTP/1.x sends the request with
   * chunked encoding, HTTP/2 and HTTP/3 end the stream with a trailers frame, even when no trailer has been added.
   * Do not call this method unless trailers are actually written.
   *
   * <p> Ending the request fails and resets it when the trailers cannot be sent: an HTTP/1.x request whose
   * head was sent without chunked encoding, an HTTP/1.x request declaring a content length or an HTTP/1.0 request,
   * or trailers containing fields that cannot be trailers, such as framing, routing or authentication fields.
   *
   * @return The HTTP trailers
   * @throws IllegalStateException for a {@code CONNECT} request
   */
  @CacheReturn
  MultiMap trailers();

  /**
   * Put an HTTP trailer.
   *
   * <p> Like {@link #trailers()}, this commits the request to sending trailers when it ends.
   *
   * @param name  the trailer name
   * @param value  the trailer value
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest putTrailer(String name, String value);

  /**
   * Like {@link #putTrailer(String, String)} but using CharSequence
   */
  @GenIgnore(GenIgnore.PERMITTED_TYPE)
  @Fluent
  HttpClientRequest putTrailer(CharSequence name, CharSequence value);

  /**
   * Like {@link #putTrailer(String, String)} but providing multiple values via a String Iterable
   */
  @GenIgnore(GenIgnore.PERMITTED_TYPE)
  @Fluent
  HttpClientRequest putTrailer(String name, Iterable<String> values);

  /**
   * Like {@link #putTrailer(String, Iterable)} but with CharSequence Iterable
   */
  @GenIgnore(GenIgnore.PERMITTED_TYPE)
  @Fluent
  HttpClientRequest putTrailer(CharSequence name, Iterable<CharSequence> values);

  /**
   * Set the trace operation of this request.
   *
   * @param op the operation
   * @return @return a reference to this, so the API can be used fluently
   */
  HttpClientRequest traceOperation(String op);

  /**
   * @return the trace operation of this request
   */
  String traceOperation();

  /**
   * @return the HTTP version for this request
   */
  HttpVersion version();

  /**
   * Write a {@link String} to the request body, encoded as UTF-8.
   *
   * @param chunk the data chunk
   * @return a future completed with the result
   * @throws java.lang.IllegalStateException when no response handler is set
   */
  Future<Void> write(String chunk);

  /**
   * Write a {@link String} to the request body, encoded using the encoding {@code enc}.
   *
   * @param chunk the data chunk
   * @param enc the encoding
   * @return a future completed with the result
   * @throws java.lang.IllegalStateException when no response handler is set
   */
  Future<Void> write(String chunk, String enc);

  /**
   * Set a handler called with each interim response the server sends before the response, that is each response
   * with a {@code 1xx} status code other than {@code 101}.
   * <p>
   * By default, that is when no handler is set or when the handler is set to {@code null}, an interim response is
   * handled according to its status code: the {@link #continueHandler(Handler) continue handler} is called for a
   * {@code 100} interim response, the {@link #earlyHintsHandler(Handler) early hints handler} is called for a
   * {@code 103} interim response and any other interim response is ignored.
   * <p>
   * Setting a handler replaces this default: the handler handles every interim response, the continue handler and the
   * early hints handler are not called anymore.
   *
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest interimResponseHandler(@Nullable Handler<HttpResponseHead> handler);

  /**
   * If you send an HTTP request with the header {@code Expect} set to the value {@code 100-continue}
   * and the server responds with an interim HTTP response with a status code of {@code 100} and a Continue handler
   * has been set using this method, then the {@code handler} will be called.
   * <p>
   * You can then continue to write data to the request body and later end it. This is normally used in conjunction with
   * the {@link #writeHead()} method to force the request header to be written before the request has ended.
   * <p>
   * This handler is not called when an {@link #interimResponseHandler(Handler) interim response handler} is set.
   *
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest continueHandler(@Nullable Handler<Void> handler);

  /**
   * If the server responds with an interim HTTP response with a status code of {@code 103} and a Early Hints handler
   * has been set using this method, then the {@code handler} will be called.
   * <p>
   * This handler is not called when an {@link #interimResponseHandler(Handler) interim response handler} is set.
   *
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest earlyHintsHandler(@Nullable Handler<MultiMap> handler);

  @Fluent
  HttpClientRequest redirectHandler(@Nullable Function<HttpClientResponse, Future<HttpClientRequest>>  handler);

  /**
   * Forces the head of the request to be written before {@link #end()} is called on the request or any data is
   * written to it.
   * <p>
   * This is normally used to implement HTTP 100-continue handling, see {@link #continueHandler(io.vertx.core.Handler)} for
   * more information.
   *
   * @return a future notified with the result of the write operation
   * @throws java.lang.IllegalStateException if the head has already been written
   * @deprecated instead use {@link #writeHead()}, this is scheduled for removal in Vert.x 6
   */
  @Deprecated(since = "5.1.0", forRemoval = true)
  Future<Void> sendHead();

  /**
   * Write the head of the request.
   * <p>
   * This can be used to implement HTTP 100-continue handling, see {@link #continueHandler(io.vertx.core.Handler)} for
   * more information.
   *
   * @return a future notified with the result of the write operation
   * @throws java.lang.IllegalStateException if the head has already been written
   */
  default Future<Void> writeHead() {
    return sendHead();
  }

  /**
   * Create an HTTP tunnel to the server.
   *
   * <p> Send HTTP request headers to the server, then configures the transport to exchange
   * raw buffers when the server replies with an appropriate response:
   *
   * <ul>
   *   <li>{@code 200} for HTTP {@code CONNECT} method</li>
   *   <li>{@code 101} for HTTP/1.1 {@code GET} with {@code Upgrade} {@code connection} header</li>
   * </ul>
   *
   * <p> The {@code handler} is called after response headers are received.
   *
   * <p> Use {@link HttpClientResponse#netSocket} to get a {@link NetSocket} for interacting
   * more conveniently with the server.
   *
   * <p> HTTP/1.1 pipe-lined requests are not supported.
   *
   * <p> The request must not have content: the returned future is failed when the request is chunked or declares
   * a {@code content-length} or {@code transfer-encoding} header.
   *
   * @return a future notified with the server response
   */
  Future<HttpClientResponse> connect();

  /**
   * @return a future of the {@link HttpClientResponse}, this method does not modify the current request being sent.
   */
  Future<HttpClientResponse> response();

  /**
   * Send the request with an empty body.
   *
   * @return a future notified when the HTTP response is available
   */
  default Future<HttpClientResponse> send() {
    return end().compose(v -> response());
  }

  /**
   * Send the request with a string {@code body}.
   *
   * @return a future notified when the HTTP response is available
   */
  default Future<HttpClientResponse> send(String body) {
    return end(body).compose(v -> response());
  }

  /**
   * Send the request with a buffer {@code body}.
   *
   * @return a future notified when the HTTP response is available
   */
  default Future<HttpClientResponse> send(Buffer body) {
    return end(body).compose(v -> response());
  }

  /**
   * Like {@link #send()} but with a {@code form}. The content will be set to {@code application/x-www-form-urlencoded}
   * or {@code multipart/form-data} according to the nature of the form.
   *
   * @param form the form to send
   * @return a future notified when the HTTP response is available
   */
  Future<HttpClientResponse> send(ClientForm form);

  /**
   * Send the request with a stream {@code body}.
   *
   * <p> If the {@link HttpHeaders#CONTENT_LENGTH} is set then the request assumes this is the
   * length of the {stream}, otherwise the request will set a chunked {@link HttpHeaders#CONTENT_ENCODING}.
   *
   * <p>When the {@code body} stream fails, the request is reset with the CANCEL {@literal 0x8} error code.f</p>
   *
   * @return a future notified when the HTTP response is available
   */
  default Future<HttpClientResponse> send(ReadStream<Buffer> body) {
    MultiMap headers = headers();
    if (headers == null || !headers.contains(HttpHeaders.CONTENT_LENGTH)) {
      setChunked(true);
    }
    Future<Void> result = body
      .pipe()
      .endOnFailure(false)
      .to(this);
    result.onFailure(err -> reset(0x8, err)); // CANCEL
    return response();
  }

  /**
   * Same as {@link #end(Buffer)} but writes a String in UTF-8 encoding
   *
   * @param chunk the data chunk
   * @return a future completed with the result
   * @throws java.lang.IllegalStateException when no response handler is set
   */
  Future<Void> end(String chunk);

  /**
   * Same as {@link #end(Buffer)} but writes a String with the specified encoding
   *
   * @param chunk the data chunk
   * @param enc the encoding
   * @return a future completed with the result
   * @throws java.lang.IllegalStateException when no response handler is set
   */
  Future<Void> end(String chunk, String enc);

  /**
   * Same as {@link #end()} but writes some data to the request body before ending. If the request is not chunked and
   * no other data has been written then the {@code Content-Length} header will be automatically set
   *
   * @return a future completed with the result
   * @throws java.lang.IllegalStateException when no response handler is set
   */
  @Override
  Future<Void> end(Buffer chunk);

  /**
   * Ends the request. If no data has been written to the request body, and {@link #writeHead()} has not been called then
   * the actual request won't get written until this method gets called.
   * <p>
   * Once the request has ended, it cannot be used any more,
   *
   * @return a future completed with the result
   * @throws java.lang.IllegalStateException when no response handler is set
   */
  @Override
  Future<Void> end();

  /**
   * Sets the amount of time after which, if the request does not return any data within the timeout period,
   * the request/response is closed and the related futures are failed with a {@link java.util.concurrent.TimeoutException},
   * e.g. {@code Future<HttpClientResponse>} or {@code Future<Buffer>} response body.
   *
   * @param timeout the amount of time in milliseconds.
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest idleTimeout(long timeout);

  /**
   * Set a push handler for this request.<p/>
   *
   * The handler is called when the client receives a <i>push promise</i> from the server. The handler can be called
   * multiple times, for each push promise.<p/>
   *
   * The handler is called with a <i>read-only</i> {@link HttpClientRequest}, the following methods can be called:<p/>
   *
   * <ul>
   *   <li>{@link HttpClientRequest#getMethod()}</li>
   *   <li>{@link HttpClientRequest#getURI()}</li>
   *   <li>{@link HttpClientRequest#headers()}</li>
   * </ul>
   *
   * In addition the handler should call the {@link HttpClientRequest#response()} method to set an handler to
   * process the response.<p/>
   *
   * @param handler the handler
   * @return a reference to this, so the API can be used fluently
   */
  @Fluent
  HttpClientRequest pushHandler(Handler<HttpClientRequest> handler);

  /**
   * Reset this stream with the error code {@code 0}.
   *
   * @see #reset(long)
   */
  default Future<Void> reset() {
    return reset(0L);
  }

  /**
   * Reset this request, terminating the stream with the error {@code code}:
   * <p/>
   * <ul>
   *   <li>for HTTP/1.x, this closes the connection when the current request is inflight</li>
   *   <li>for HTTP/2, this sends a reset frame with the specified error {@code code}</li>
   *   <li>for HTTP/3, this cancels the request: the sending part of the underlying QUIC stream is reset with the
   *   specified error {@code code}, or the response delivery is aborted when the request has already been fully sent</li>
   * </ul>
   * <p/>
   * Stream reset should be avoided, unless a protocol specific error code must be sent (e.g. an HTTP/2 error code),
   * because the error {@code code} depends on the protocol in use and is not even carried by HTTP/1.x,
   * {@link #cancel()} should be used instead as it performs a reset with the standard cancel code of the protocol.
   *
   * @param code the error code
   * @return a future completed when the reset has been performed, failed when the stream was already reset or ended
   */
  Future<Void> reset(long code);

  /**
   * Attempt to cancel the request according to the semantics of the underlying HTTP implementation.
   * <ul>
   *   <li>for HTTP/1.x, this closes the connection when the current request is inflight</li>
   *   <li>for HTTP/2, this performs send an HTTP/2 reset frame with the error {@code 0x08}</li>
   *   <li>for HTTP/3, this resets or abort reading the underlying QUIC stream with code {@code 0x10c}</li>
   * </ul>
   * @return a future notifying the cancellation outcome
   */
  Future<Boolean> cancel();

  /**
   * Like {@link #reset(long)} with a {@code cause} attached to the error code.
   *
   * @param code the error code
   * @param cause an optional cause that can be attached to the error code
   * @return a future completed when the reset has been performed, failed when the stream was already reset or ended
   */
  Future<Void> reset(long code, Throwable cause);

  /**
   * @return the {@link HttpConnection} associated with this request
   */
  @CacheReturn
  HttpConnection connection();

  /**
   * Write an HTTP/2 frame to the request, allowing to extend the HTTP/2 protocol.<p>
   *
   * The frame is sent immediatly and is not subject to flow control.<p>
   *
   * This method must be called after the request headers have been sent and only for the protocol HTTP/2.
   * The {@link #writeHead()} should be used for this purpose.
   *
   * @param type the 8-bit frame type
   * @param flags the 8-bit frame flags
   * @param payload the frame payload
   * @return a reference to this, so the API can be used fluently
   */
  Future<Void> writeCustomFrame(int type, int flags, Buffer payload);

  /**
   * @return the id of the stream of this response, {@literal -1} when it is not yet determined, i.e
   *         the request has not been yet sent or it is not supported HTTP/1.x
   */
  default long streamId() {
    return -1L;
  }

  /**
   * Like {@link #writeCustomFrame(int, int, Buffer)} but with an {@link HttpFrame}.
   *
   * @param frame the frame to write
   */
  default Future<Void> writeCustomFrame(HttpFrame frame) {
    return writeCustomFrame(frame.type(), frame.flags(), frame.payload());
  }

  /**
   * Sets the priority of the associated stream.
   * <p/>
   * This is not implemented for HTTP/1.x.
   *
   * @param streamPriority the priority of this request's stream
   */
  @Fluent
  default HttpClientRequest setStreamPriority(StreamPriority streamPriority) {
      return this;
  }

  /**
   * @return the priority of the associated HTTP/2 stream for HTTP/2 otherwise {@code null}
   */
  StreamPriority getStreamPriority();

}
