/*
 * Copyright © 2025-present CUI-OpenSource-Software (info@cuioss.de)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package de.cuioss.sheriff.gateway.edge.end;

import java.util.List;
import java.util.function.Supplier;

import de.cuioss.sheriff.gateway.edge.upstream.DispatchStage;
import de.cuioss.sheriff.gateway.events.EventType;
import io.netty.channel.Channel;
import io.vertx.core.Future;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.net.impl.ConnectionBase;
import io.vertx.ext.web.RoutingContext;

/**
 * The one rule every HTTP response end of the edge passes through ({@link #endResponse}), and the
 * small response-writing helpers every writer shares: the bare-status {@linkplain #reject refusal},
 * the multi-line {@linkplain #applyStageSetCookies Set-Cookie} write and the
 * {@linkplain #isHttp1 HTTP/1.x} test.
 * <p>
 * Stateless; every method runs on the event loop of the request it is handed, except where noted.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class ResponseEnds {

    /** Holds the request body armed by the edge root as a {@link DispatchStage.InboundBody}, so the
     * upstream dispatch — which runs after the virtual-thread hop — streams the body through the
     * decorator that remembers an inbound failure, and so that {@link #endResponse} can mark the
     * stream as reset by the gateway before it ends the response. Absent on the reserved-body path,
     * which reads its body itself and never dispatches upstream. */
    public static final String INBOUND_BODY_KEY = "sheriff.inboundbody";
    /** The failure an end deferred by {@link #endResponse} reports when another writer ended the
     * response while it waited. */
    private static final String RESPONSE_ALREADY_ENDED = "The response was ended by another writer while its end waited";
    /** The HTTP/2 error code {@code NO_ERROR}: the stream is ended without signalling a fault. */
    private static final long HTTP2_NO_ERROR = 0L;
    /**
     * The HTTP/2 error code {@code CANCEL}, with which a cut-off answer is reset. Any reset before the
     * end of a stream tells the client that the answer is incomplete; this code is one of the two the
     * transport does not count against its bound on the resets a connection sends
     * ({@code NO_ERROR} is the other), so answers cut off by an upstream cannot end the connection
     * that other streams share.
     */
    private static final long HTTP2_CANCEL = 8L;
    private static final String SET_COOKIE_HEADER = "Set-Cookie";
    private static final String CACHE_CONTROL_HEADER = "Cache-Control";
    private static final String NO_STORE = "no-store";

    private ResponseEnds() {
        // static helpers only
    }

    /**
     * The one rule every HTTP response end passes through: <strong>an HTTP/2 response answered while
     * its request body is still open is ended only once request data stops arriving or a time cap
     * passes, and its stream is then reset with {@code NO_ERROR}</strong>; the connection stays open.
     * Every writer that ends a response hands the call that ends it here instead of making it — the relay
     * ({@link de.cuioss.sheriff.gateway.edge.terminal.TerminalDispatch#relayOnEventLoop}, through the
     * {@link ResponseEnd} it gives {@link de.cuioss.sheriff.gateway.edge.relay.ResponseStage}) and its
     * failure answer ({@code TerminalDispatch.failRelay}), the problem document, the HTML error page and
     * the portal page, the reserved-path answer, the buffered asset, the redirect, the short-circuit, the
     * gRPC trailers-only status (through {@link de.cuioss.sheriff.gateway.edge.relay.GrpcStatusMapper}),
     * the WebSocket relay's answer to a failed upstream dial, its relay of an upstream's upgrade
     * refusal and its {@code 502} answer to a failed client upgrade, all written before any upgrade
     * (through {@link de.cuioss.sheriff.gateway.edge.relay.WebSocketRelayStage}), the upgrade gate's
     * {@code 405} / {@code 426} / {@code 400} / {@code 413} refusal of a request that is no valid
     * WebSocket opening handshake (through {@link #reject}), and the admission {@code 503}.
     * <ul>
     *   <li><strong>HTTP/1.x, or a request body that has ended</strong> — the response is ended at once
     *       and nothing else happens. An HTTP/1.x request is never reset; where the bytes behind a
     *       rejected request cannot be trusted, its connection is retired instead
     *       ({@link ConnectionRetirement#retireMarkedConnection}).</li>
     *   <li><strong>HTTP/2, request body still open</strong> — an upstream that answered before reading
     *       the whole body, and every gateway-written answer to an upload, a framing rejection and a
     *       reserved-body {@code 413} among them. The gateway stops receiving the body at once; the end
     *       of the response and the reset then follow together, once request data stops arriving or
     *       the time cap passes (see {@code EarlyResponseEnd}).</li>
     * </ul>
     * <p>
     * <strong>Stopping the body.</strong> The armed {@link DispatchStage.InboundBody} is marked
     * {@linkplain DispatchStage.InboundBody#resetByGateway() reset by the gateway}: the upstream request
     * still receiving the body is reset — its forwarding stops — the inbound stream is paused for good,
     * and neither the reset nor the transport error it may surface is ever recorded as an
     * {@link EventType#INBOUND_BODY_ABORTED}. A request with no armed body is paused directly. A paused
     * HTTP/2 request returns no flow-control window, so from here on the client can send no more than
     * the window it already holds.
     * <p>
     * <strong>Why the end waits for the data in flight.</strong> The reset tells the client to stop
     * sending the rest of the request (RFC 9113 §8.1) before it sees a complete response and resets the
     * stream itself — a client reset the Rapid-Reset guard counts. A reset written while request data is
     * still on the way would not help: the transport answers each data frame arriving after it with a
     * {@code STREAM_CLOSED} reset of its own, counted against the same limit. Holding the final frame
     * back until request data stops arriving avoids both. The wait is capped, and at the cap request
     * data may still be in flight (see {@code EarlyResponseEnd}).
     * <p>
     * <strong>The reset waits for the write, not for the end.</strong> A response is <em>ended</em> the
     * moment its last frame is handed to the transport, which may still hold that frame behind HTTP/2
     * flow control; a reset written then would discard it. The reset is decided once the end has been
     * written, and only a stream the client has not ended in the meantime is reset. Every other stream
     * multiplexed on the connection is untouched. No {@code Connection} header is written — it is a
     * connection-specific field HTTP/2 forbids.
     * <p>
     * Not routed through here: the late body refusal of a bodyless request
     * ({@code TerminalDispatch.lateBodyRefusal}, which resets with {@code CANCEL} before any end), the
     * WebSocket upgrade and the L4 passthrough relay.
     *
     * @param ctx    the request whose response is to be ended
     * @param ending the call that ends the response, returning the future of that end
     * @return the future of the end — on the deferred path completing once the reset has been decided
     */
    public static Future<Void> endResponse(RoutingContext ctx, Supplier<Future<Void>> ending) {
        HttpServerRequest request = ctx.request();
        if (isHttp1(request.version()) || request.isEnded()) {
            return ending.get();
        }
        DispatchStage.InboundBody armed = ctx.get(INBOUND_BODY_KEY);
        if (armed != null) {
            armed.resetByGateway();
        } else {
            request.pause();
        }
        HttpServerResponse response = ctx.response();
        // The response may have been ended by another writer while this end waited; it is then left as
        // it is.
        return EarlyResponseEnd.endWhenQuiet(request,
                () -> response.ended() ? Future.failedFuture(RESPONSE_ALREADY_ENDED) : ending.get(),
                () -> response.reset(HTTP2_NO_ERROR));
    }

    /**
     * Gives up a response nothing can be written to any more — the response of a client that stopped
     * reading. An end would wait behind the bytes that client does not take, and with it the request's
     * admission permit.
     * <ul>
     *   <li>An HTTP/2 stream is reset, which closes it at once and leaves the connection's other streams
     *       alone.</li>
     *   <li>An HTTP/1.x connection is closed at its channel, past the pipeline. Every close Vert.x
     *       offers for such a connection — {@code close()}, a shutdown without a grace period, a reset of
     *       the response — first waits until what is still to be written has been flushed, which a client
     *       that reads nothing never lets happen: such a connection was seen open ten seconds after its
     *       close. The channel's own close discards those bytes and closes the socket.</li>
     * </ul>
     *
     * @param request the request whose response is given up
     */
    public static void abortResponse(HttpServerRequest request) {
        if (!isHttp1(request.version())) {
            request.response().reset();
        } else if (request.connection() instanceof ConnectionBase transport) {
            Channel channel = transport.channel();
            if (channel.eventLoop().inEventLoop()) {
                channel.unsafe().close(channel.voidPromise());
            } else {
                channel.eventLoop().execute(() -> channel.unsafe().close(channel.voidPromise()));
            }
        } else {
            request.connection().close();
        }
    }

    /**
     * Gives up a response whose head — and perhaps a part of its body — is written and whose body
     * cannot be completed: the response of a relay whose upstream failed mid-body. Such a response is
     * never ended, because every end presents what was written as the whole answer.
     * <ul>
     *   <li><strong>HTTP/1.x</strong> — the connection is closed ({@link #abortResponse}), without the
     *       terminating chunk of a chunked body and short of a declared {@code Content-Length}; both
     *       tell the client the body is incomplete. A body framed by the close of the connection — an
     *       HTTP/1.0 client — cannot carry that signal; nothing the gateway could send would.</li>
     *   <li><strong>HTTP/2, request body ended</strong> — the stream is reset with
     *       {@code CANCEL} at once; the connection's other streams are untouched, and the reset is
     *       not counted against the transport's bound on sent resets.</li>
     *   <li><strong>HTTP/2, request body still open</strong> — the gateway stops receiving the body at
     *       once, as {@link #endResponse} does, and resets the stream with {@code CANCEL} once
     *       request data stops arriving or the time cap passes, for the reason that rule gives: a
     *       reset written while request data is still on the way draws one transport reset per frame
     *       that arrives after it.</li>
     * </ul>
     * A response that has already ended is left as it is.
     *
     * @param ctx the request whose head-written response cannot be completed
     */
    public static void abortTruncatedResponse(RoutingContext ctx) {
        HttpServerRequest request = ctx.request();
        HttpServerResponse response = ctx.response();
        if (response.ended()) {
            return;
        }
        if (isHttp1(request.version())) {
            abortResponse(request);
            return;
        }
        if (request.isEnded()) {
            response.reset(HTTP2_CANCEL);
            return;
        }
        DispatchStage.InboundBody armed = ctx.get(INBOUND_BODY_KEY);
        if (armed != null) {
            armed.resetByGateway();
        } else {
            request.pause();
        }
        EarlyResponseEnd.endWhenQuiet(request, () -> {
            if (!response.ended()) {
                response.reset(HTTP2_CANCEL);
            }
            return Future.succeededFuture();
        }, () -> {
            // The stream was reset in place of an end; nothing is left to reset behind it.
        });
    }

    /**
     * @param version the negotiated HTTP version of a request
     * @return {@code true} for HTTP/1.0 and HTTP/1.1
     */
    public static boolean isHttp1(HttpVersion version) {
        return version == HttpVersion.HTTP_1_0 || version == HttpVersion.HTTP_1_1;
    }

    /**
     * Answers a request the edge refuses before or instead of processing it — the admission or
     * draining {@code 503}, an executor rejection, an exhausted WebSocket relay budget or session relay
     * registry, a request on a WebSocket route that is no valid opening handshake — with the status and
     * no body. This writes the status only: whatever headers the response already carries go out with
     * it. A refusal before route selection is a bare status; the WebSocket route's refusals, decided
     * after route selection, have the route's security headers, their own headers and the pipeline's
     * {@code Set-Cookie} lines written by their caller first. Called on the event loop; the end passes
     * the one end rule ({@link #endResponse}), so an
     * HTTP/2 upload refused here has its open stream reset with {@code NO_ERROR} once its body stops
     * arriving or the time cap passes and the answer has been written.
     *
     * @param ctx    the refused request
     * @param status the status to answer with
     */
    public static void reject(RoutingContext ctx, int status) {
        HttpServerResponse response = ctx.response();
        if (!response.ended()) {
            response.setStatusCode(status);
            // A refusal is never a storable answer (see ErrorResponseWriter's problem document).
            response.putHeader(CACHE_CONTROL_HEADER, NO_STORE);
            endResponse(ctx, response::end);
        }
    }

    /**
     * Writes the pipeline's accumulated {@code Set-Cookie} values as distinct header lines.
     * {@code Set-Cookie} is legitimately multi-valued (RFC 6265 §3) — the session runtime can emit a
     * clearing cookie and a login-binding cookie on the same response — so each value gets its own
     * line and is never comma-joined into, or overwritten in, the single-valued stage-header map.
     *
     * @param response         the response under construction
     * @param setCookieHeaders the {@code Set-Cookie} values, each written as its own line
     */
    public static void applyStageSetCookies(HttpServerResponse response, List<String> setCookieHeaders) {
        setCookieHeaders.forEach(cookie -> response.headers().add(SET_COOKIE_HEADER, cookie));
    }
}
