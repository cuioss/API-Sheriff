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
package de.cuioss.sheriff.gateway.integration;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http2.DefaultHttp2HeadersDecoder;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2Headers;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpClientOptions;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpVersion;
import io.vertx.core.http.RequestOptions;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.core.net.NetClient;
import io.vertx.core.net.NetClientOptions;
import io.vertx.core.net.NetSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The HTTP/2 stream-abuse bounds of the inbound transport (threat {@code GW-08}) and the HTTP/2 framing
 * of a forwarded request, proven against the primary instance of the native image over TLS with ALPN
 * {@code h2} — the shape every real HTTP/2 client reaches the gateway in.
 * <p>
 * <strong>What each case proves.</strong>
 * <ul>
 *   <li><em>{@code HTTP2-Settings} does not cross</em> — a client {@code HTTP2-Settings} header is a
 *       hop-by-hop artefact of the HTTP/1.1 upgrade and is never forwarded, while a client header the
 *       route forwards does reach the echo upstream on the same request, which is the matched control
 *       that the echo shows client headers at all.</li>
 *   <li><em>A declared body keeps its length</em> — an {@code h2} request with a body reaches the
 *       HTTP/1.1 echo upstream with a {@code Content-Length} equal to the bytes sent, and the body
 *       whole.</li>
 *   <li><em>The listener announces 16 KiB, not the transport default of 8 KiB</em> — the header-list
 *       bound is the {@code SETTINGS_MAX_HEADER_LIST_SIZE} of {@value #HEADER_LIST_BOUND} bytes every
 *       listener announces, counted as HPACK counts a decoded list: every name and value plus 32 bytes
 *       per field. A single {@code HEADERS} frame whose decoded list lies {@value #GREY_ZONE_MARGIN}
 *       bytes under that bound, and so above 8 KiB, is answered by the echo upstream. One whose decoded
 *       list lies {@value #GREY_ZONE_MARGIN} bytes over it is answered {@code 431} and its stream reset,
 *       while the connection — whose compressed block stays far below 1.25 times the bound — serves a
 *       further stream. A listener still announcing 8 KiB fails the case just under the bound.</li>
 *   <li><em>A Rapid-Reset flood ends its connection</em> — {@value #FLOOD_RESETS} streams, each reset
 *       by the client straight behind the {@code HEADERS} frame that opened it, go one past the pinned
 *       limit of {@value #RESET_LIMIT} client resets per window: the connection is ended with
 *       {@code GOAWAY ENHANCE_YOUR_CALM}, and the gateway stays ready and serves a fresh
 *       connection.</li>
 *   <li><em>A {@code CONTINUATION} flood drops its connection</em> — a header block left open across
 *       {@code CONTINUATION} frames, grown frame by frame up to the 16 KiB header-list bound and then
 *       taken to nearly twice it by its last frame, is never answered: the connection is ended with an
 *       error {@code GOAWAY}, and the gateway stays ready.</li>
 * </ul>
 * The two floods and the grey-zone pair are written frame by frame over a raw TLS socket
 * ({@link RawTlsHttp2Connection}): an HTTP/2 client library neither resets a stream straight behind its
 * {@code HEADERS} frame nor leaves a header block open, and it refuses to encode a header list larger
 * than the one its peer announced, so it cannot send the case just over the bound. The unit-level
 * matched controls — resets below the limit, gateway-sent {@code NO_ERROR} resets, a header block within
 * the bound spread over {@code CONTINUATION} frames, the same grey-zone pair — are
 * {@code GatewayEdgeHttp2AbuseTest}; {@link Http2EarlyResponseResetIT} is the wire-level control that
 * four hundred gateway-reset uploads on one connection never trip the guard.
 * <p>
 * <strong>Each flood ends on the frame that trips its bound.</strong> The gateway sends its
 * {@code GOAWAY} and closes the connection at once. A TCP connection closed while bytes its peer sent
 * are still unread is reset rather than closed in order, and the reset can cost the client the
 * {@code GOAWAY} in front of it: bytes not yet transmitted are discarded on the closing side, the
 * gateway's own TLS relay and the container runtime's port proxy close their client leg the same way,
 * and a client whose flood write is still pending fails that write on the reset and closes before it
 * reads what had arrived. A flood written well past its bound left exactly that unread tail, so whether
 * the {@code GOAWAY} was observed depended on timing. Each flood is therefore read whole before its bound
 * trips: the Rapid-Reset flood stops at the reset one past the limit, and the {@code CONTINUATION} flood
 * keeps its header block within the bound until its last frame, which alone carries as many fields as
 * fit in 16 KiB, the frame size every HTTP/2 endpoint accepts, and so takes the block to nearly twice
 * the bound — past the slack, a quarter of the bound, that the transport allows an open header block
 * above the announced one. The gateway then closes a connection it has read to the end, the close is
 * orderly on every leg, and the {@code GOAWAY} reaches the client. A transport that tripped only later
 * than the last frame would leave the connection open, which the cases report as a connection that was
 * not ended rather than as a lost {@code GOAWAY}.
 * <p>
 * <strong>Nothing of the connection preface trails a flood.</strong> Over TLS the gateway sends its
 * {@code SETTINGS} as soon as the handshake has negotiated {@code h2}, without waiting for the client
 * preface. The connection is therefore begun on the socket's event loop inside the connect callback —
 * the frame handler is in place before the first frame is delivered, and the client preface is written
 * before the acknowledgement of those {@code SETTINGS} can be, which the gateway would otherwise read as
 * a corrupt preface and end with {@code GOAWAY PROTOCOL_ERROR} — and a case writes its flood only once
 * that acknowledgement has been sent.
 * <p>
 * The echo upstream is go-httpbin behind {@code /proxy/forward-all}, the route with no forward block,
 * so every client header the gateway does not own crosses it.
 * <p>
 * Runs in the sequential execution: the floods end only their own connections, but a concurrent suite
 * sharing the primary instance would see its readiness probed mid-flood.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@DisplayName("HTTP/2 over TLS: HTTP2-Settings stripped, body length kept, 16 KiB header list announced, Rapid-Reset and CONTINUATION floods ended")
class Http2StreamAbuseIT extends BaseIntegrationTest {

    private static final String DEFAULT_TEST_PORT = "10443";

    /** The forward-all echo route: go-httpbin's {@code /anything} echo, every non-owned client header forwarded. */
    private static final String ECHO_PATH = "/proxy/forward-all";

    /** The pinned per-connection Rapid-Reset limit, restated so a change to it is noticed here. */
    private static final int RESET_LIMIT = 200;

    /**
     * Client resets the flood sends on one connection: one past the limit, so the reset that trips the
     * guard is the last frame the client sends.
     */
    private static final int FLOOD_RESETS = RESET_LIMIT + 1;

    /** The header-list bound in bytes, restated so a change to it is noticed here. */
    private static final int HEADER_LIST_BOUND = 16 * 1024;

    /**
     * The largest frame payload every HTTP/2 endpoint accepts, whatever it announces: the initial
     * {@code SETTINGS_MAX_FRAME_SIZE} (RFC 9113 §6.5.2). The last frame of the {@code CONTINUATION} flood
     * fills it.
     */
    private static final int FRAME_PAYLOAD_BYTES = 16 * 1024;

    /** The header value each field of the {@code CONTINUATION} flood carries: 1 KiB. */
    private static final String FLOOD_FILLER = "f".repeat(1024);

    /** The transport default of {@code SETTINGS_MAX_HEADER_LIST_SIZE}, which the grey-zone pair lies above. */
    private static final int TRANSPORT_DEFAULT_BOUND = 8 * 1024;

    /** How far the grey-zone pair sits from the bound, in decoded bytes, on either side. */
    private static final int GREY_ZONE_MARGIN = 64;

    /**
     * The largest header value a grey-zone field carries: below the 1,024-character header-value cap of
     * the default {@code strict} profile, so the inbound filter admits every field of the list.
     */
    private static final int GREY_ZONE_FIELD_BYTES = 1000;

    /** The length of every grey-zone field name, {@code x-grey-NN}. */
    private static final int GREY_ZONE_NAME_BYTES = 9;

    /** What HPACK counts towards the decoded header-list size per field beside its name and value (RFC 7541 §4.1). */
    private static final int HPACK_ENTRY_OVERHEAD = 32;

    private static final int OK = 200;
    private static final int REQUEST_HEADER_FIELDS_TOO_LARGE = 431;

    /** A syntactically valid {@code HTTP2-Settings} value: base64url of one SETTINGS parameter. */
    private static final String HTTP2_SETTINGS_VALUE = "AAMAAABkAAQAoAAAAAIAAAAA";

    /** HTTP/2 field names are lower case on the wire (RFC 9113 §8.2.1); the echo canonicalises them. */
    private static final String HTTP2_SETTINGS = "http2-settings";
    private static final String CONTROL_HEADER = "x-echo-control";

    private static final long ENHANCE_YOUR_CALM = 0xbL;
    private static final long NO_ERROR = 0x0L;

    private static final long CALL_TIMEOUT_SECONDS = 20L;

    private Vertx vertx;
    private int port;
    private String rootPath;

    @BeforeEach
    void setUpVertx() {
        vertx = Vertx.vertx();
        port = Integer.parseInt(System.getProperty("test.https.port", DEFAULT_TEST_PORT));
        rootPath = RootPaths.normalize(System.getProperty("test.http.root-path", "/"));
    }

    @AfterEach
    void tearDownVertx() throws Exception {
        await(vertx.close(), "Vert.x to close");
    }

    @Test
    @DisplayName("a client HTTP2-Settings header does not reach the echo upstream, a forwarded header does")
    void clientHttp2SettingsHeaderIsNotForwarded() throws Exception {
        String control = "control-" + UUID.randomUUID();
        RequestOptions request = new RequestOptions().setMethod(HttpMethod.GET).setHost("localhost").setPort(port)
                .setURI(rootPath + ECHO_PATH + "/http2-settings")
                .putHeader(HTTP2_SETTINGS, HTTP2_SETTINGS_VALUE)
                .putHeader(CONTROL_HEADER, control);

        Echo echo = exchange(request, null);

        assertAll("the forwarded header set of an h2 request",
                () -> assertEquals(HttpVersion.HTTP_2, echo.version(), "precondition: ALPN negotiated h2"),
                () -> assertEquals(200, echo.status(), () -> "the echo route answers: " + echo.body()),
                () -> assertEquals(Optional.of(control), echo.header(CONTROL_HEADER),
                        () -> "matched control: a forwarded client header reaches the echo upstream: " + echo.body()),
                () -> assertEquals(Optional.empty(), echo.header(HTTP2_SETTINGS),
                        () -> "HTTP2-Settings must never be forwarded: " + echo.body()));
    }

    @Test
    @DisplayName("an h2 request with a declared body reaches the HTTP/1.1 upstream with the matching Content-Length")
    void declaredBodyReachesTheUpstreamWithItsLength() throws Exception {
        String body = "h2-body-" + UUID.randomUUID() + "-" + "x".repeat(2048);
        int length = body.getBytes(StandardCharsets.US_ASCII).length;
        RequestOptions request = new RequestOptions().setMethod(HttpMethod.POST).setHost("localhost").setPort(port)
                .setURI(rootPath + ECHO_PATH + "/h2-body")
                .putHeader("content-type", "text/plain")
                .putHeader("content-length", Integer.toString(length));

        Echo echo = exchange(request, body);

        assertAll("the h2 -> HTTP/1.1 framing of a declared body",
                () -> assertEquals(HttpVersion.HTTP_2, echo.version(), "precondition: ALPN negotiated h2"),
                () -> assertEquals(200, echo.status(), () -> "the echo route answers: " + echo.body()),
                () -> assertEquals("POST", echo.body().getString("method"), () -> echo.body().encode()),
                () -> assertEquals(Optional.of(Integer.toString(length)), echo.header("Content-Length"),
                        () -> "the upstream request carries the length of the bytes sent: " + echo.body()),
                () -> assertEquals(body, echo.body().getString("data"), "the body arrives whole"));
    }

    @Test
    @DisplayName("a single HEADERS frame whose decoded header list is just under 16 KiB is answered by the echo upstream")
    void headerListJustUnderTheBoundIsAnsweredByTheUpstream() throws Exception {
        RawTlsHttp2Connection connection = RawTlsHttp2Connection.open(vertx, port);
        List<Map.Entry<String, String>> fields = headerListOfDecodedSize(
                connection.requestHead("GET", rootPath + ECHO_PATH + "/grey-under"),
                HEADER_LIST_BOUND - GREY_ZONE_MARGIN);

        connection.write(RawTlsHttp2Connection.headers(1, fields, true));
        Optional<Integer> status = connection.awaitStatus(1, CALL_TIMEOUT_SECONDS);
        connection.close();

        assertAll("a decoded header list just under the 16 KiB bound over TLS",
                () -> assertEquals("h2", connection.negotiatedProtocol(), "precondition: ALPN negotiated h2"),
                () -> assertTrue(RawTlsHttp2Connection.hpack(fields).length <= FRAME_PAYLOAD_BYTES,
                        "precondition: the whole list fits one HEADERS frame"),
                () -> assertTrue(decodedSize(fields) > TRANSPORT_DEFAULT_BOUND,
                        "precondition: the list lies above the transport default of 8 KiB"),
                () -> assertEquals(Optional.of(OK), status,
                        () -> "the echo upstream answers a list within the announced bound: " + connection.describe()),
                () -> assertEquals(Optional.empty(), connection.goAwayCode(),
                        () -> "the gateway does not end the connection: " + connection.describe()));
    }

    @Test
    @DisplayName("a single HEADERS frame whose decoded header list is just over 16 KiB is answered 431 and reset, its connection serving on")
    void headerListJustOverTheBoundIsAnswered431() throws Exception {
        RawTlsHttp2Connection connection = RawTlsHttp2Connection.open(vertx, port);
        List<Map.Entry<String, String>> fields = headerListOfDecodedSize(
                connection.requestHead("GET", rootPath + ECHO_PATH + "/grey-over"),
                HEADER_LIST_BOUND + GREY_ZONE_MARGIN);

        connection.write(RawTlsHttp2Connection.headers(1, fields, true)
                .appendBuffer(RawTlsHttp2Connection.headers(3,
                        connection.requestHead("GET", rootPath + ECHO_PATH + "/after-grey-over"), true)));
        Optional<Integer> overStatus = connection.awaitStatus(1, CALL_TIMEOUT_SECONDS);
        Optional<Long> overReset = connection.awaitReset(1, CALL_TIMEOUT_SECONDS);
        Optional<Integer> furtherStatus = connection.awaitStatus(3, CALL_TIMEOUT_SECONDS);
        connection.close();

        assertAll("a decoded header list just over the 16 KiB bound over TLS",
                () -> assertEquals("h2", connection.negotiatedProtocol(), "precondition: ALPN negotiated h2"),
                () -> assertTrue(RawTlsHttp2Connection.hpack(fields).length <= FRAME_PAYLOAD_BYTES,
                        "precondition: the whole list fits one HEADERS frame"),
                () -> assertEquals(Optional.of(REQUEST_HEADER_FIELDS_TOO_LARGE), overStatus,
                        () -> "the stream over the bound is answered 431: " + connection.describe()),
                () -> assertTrue(overReset.isPresent(),
                        () -> "the stream over the bound is reset: " + connection.describe()),
                () -> assertEquals(Optional.empty(), connection.goAwayCode(),
                        () -> "a decoded list over the bound costs its stream only, never the connection: "
                                + connection.describe()),
                () -> assertEquals(Optional.of(OK), furtherStatus,
                        () -> "matched control: a further stream on the same connection is served: "
                                + connection.describe()));
    }

    @Test
    @DisplayName("a create-then-reset flood past 200 client resets ends its connection with GOAWAY ENHANCE_YOUR_CALM")
    void rapidResetFloodEndsTheConnectionWithEnhanceYourCalm() throws Exception {
        RawTlsHttp2Connection connection = RawTlsHttp2Connection.open(vertx, port);
        // The reset one past the limit is the last frame: the gateway closes a connection it has read to the end.
        Buffer flood = Buffer.buffer();
        for (int index = 0; index < FLOOD_RESETS; index++) {
            int streamId = 2 * index + 1;
            flood.appendBuffer(RawTlsHttp2Connection.headers(streamId,
                    connection.requestHead("GET", rootPath + ECHO_PATH + "/rapid-reset-" + index), true))
                    .appendBuffer(RawTlsHttp2Connection.rstStream(streamId, RawTlsHttp2Connection.CANCEL));
        }

        connection.write(flood);
        boolean closed = connection.awaitClosed(CALL_TIMEOUT_SECONDS);

        assertAll("a Rapid-Reset flood over TLS",
                () -> assertEquals("h2", connection.negotiatedProtocol(), "precondition: ALPN negotiated h2"),
                () -> assertTrue(closed,
                        () -> "the gateway must end the flooding connection: " + connection.describe()),
                () -> assertEquals(Optional.of(ENHANCE_YOUR_CALM), connection.goAwayCode(),
                        () -> "the connection past the pinned reset limit is ended with GOAWAY ENHANCE_YOUR_CALM: "
                                + connection.describe()));
        assertGatewayStaysReady();
    }

    @Test
    @DisplayName("a CONTINUATION flood growing the header block past 16 KiB drops the connection unanswered")
    void continuationFloodPastTheHeaderListBoundDropsTheConnection() throws Exception {
        RawTlsHttp2Connection connection = RawTlsHttp2Connection.open(vertx, port);
        List<Map.Entry<String, String>> head = connection.requestHead("GET",
                rootPath + ECHO_PATH + "/continuation-flood");
        // Every flood field encodes to the same size: the names are zero-padded to one length.
        int fieldBytes = RawTlsHttp2Connection.hpack(List.of(floodField(0))).length;
        int framesWithinTheBound = (HEADER_LIST_BOUND - RawTlsHttp2Connection.hpack(head).length) / fieldBytes;
        int fieldsInTheLastFrame = FRAME_PAYLOAD_BYTES / fieldBytes;
        // No frame of the flood carries END_HEADERS: the header block is never ended. It grows one field
        // per frame while it stays within the bound, so nothing ahead of the last frame can trip it.
        Buffer flood = RawTlsHttp2Connection.headersLeftOpen(1, head);
        int field = 0;
        for (int frame = 0; frame < framesWithinTheBound; frame++) {
            flood.appendBuffer(RawTlsHttp2Connection.continuation(1, List.of(floodField(field++))));
        }
        // The last frame takes the block to nearly twice the bound: the frame that trips it is the last
        // byte the client sends, so the gateway closes a connection it has read to the end.
        List<Map.Entry<String, String>> lastFrame = new ArrayList<>();
        for (int index = 0; index < fieldsInTheLastFrame; index++) {
            lastFrame.add(floodField(field++));
        }
        flood.appendBuffer(RawTlsHttp2Connection.continuation(1, lastFrame));

        connection.write(flood);
        boolean closed = connection.awaitClosed(CALL_TIMEOUT_SECONDS);

        assertAll("a CONTINUATION flood past the header-list bound over TLS",
                () -> assertEquals("h2", connection.negotiatedProtocol(), "precondition: ALPN negotiated h2"),
                () -> assertTrue(closed,
                        () -> "the gateway must drop the flooding connection: " + connection.describe()),
                () -> assertTrue(connection.goAwayCode().isPresent(),
                        () -> "the gateway announces the drop with GOAWAY: " + connection.describe()),
                () -> assertNotEquals(Optional.of(NO_ERROR), connection.goAwayCode(),
                        () -> "the GOAWAY names an error, not a graceful shutdown: " + connection.describe()),
                () -> assertFalse(connection.answered(1), "the flooded stream is never answered"));
        assertGatewayStaysReady();
    }

    /** The {@code index}-th field of the {@code CONTINUATION} flood: a 1 KiB value under a zero-padded name. */
    private static Map.Entry<String, String> floodField(int index) {
        return Map.entry("x-flood-%03d".formatted(index), FLOOD_FILLER);
    }

    /**
     * A request header list starting with {@code head} whose decoded size — what HPACK counts against
     * {@code SETTINGS_MAX_HEADER_LIST_SIZE}, every name and value plus 32 bytes per field — is exactly
     * {@code decodedBytes}. The bytes beyond the head are spread evenly over as few {@code x-grey-NN}
     * fields as keep each value within {@value #GREY_ZONE_FIELD_BYTES} characters.
     */
    private static List<Map.Entry<String, String>> headerListOfDecodedSize(List<Map.Entry<String, String>> head,
            int decodedBytes) {
        List<Map.Entry<String, String>> fields = new ArrayList<>(head);
        int remaining = decodedBytes - decodedSize(fields);
        int perFieldOverhead = GREY_ZONE_NAME_BYTES + HPACK_ENTRY_OVERHEAD;
        int fieldCount = Math.ceilDiv(remaining, GREY_ZONE_FIELD_BYTES + perFieldOverhead);
        int valueBytes = remaining - fieldCount * perFieldOverhead;
        for (int index = 0; index < fieldCount; index++) {
            int length = valueBytes / fieldCount + (index == fieldCount - 1 ? valueBytes % fieldCount : 0);
            fields.add(Map.entry("x-grey-%02d".formatted(index), "g".repeat(length)));
        }
        return fields;
    }

    /** The decoded header-list size HPACK counts for {@code fields} (RFC 7541 §4.1). */
    private static int decodedSize(List<Map.Entry<String, String>> fields) {
        return fields.stream()
                .mapToInt(field -> field.getKey().length() + field.getValue().length() + HPACK_ENTRY_OVERHEAD)
                .sum();
    }

    /** The gateway reports readiness and serves a fresh connection after a flood ended one of its connections. */
    private static void assertGatewayStaysReady() {
        int readiness = givenManagement().when().get("/health/ready").statusCode();
        int fresh = given().redirects().follow(false).when().get(ECHO_PATH + "/after-flood").statusCode();
        assertAll("the gateway after the flood",
                () -> assertEquals(200, readiness, "readiness stays UP"),
                () -> assertEquals(200, fresh, "a fresh connection is served"));
    }

    /** Sends one request over a fresh ALPN {@code h2} connection and reads the echo whole. */
    private Echo exchange(RequestOptions options, String body) throws Exception {
        HttpClient client = vertx.createHttpClient(new HttpClientOptions()
                .setProtocolVersion(HttpVersion.HTTP_2)
                .setSsl(true)
                .setUseAlpn(true)
                // The stack serves its self-signed localhost certificate; trusting it blindly is scoped to
                // this black-box IT and is never a production trust decision.
                .setTrustAll(true)
                .setVerifyHost(false));
        try {
            return await(client.request(options)
                    .compose(request -> body == null ? request.send() : request.send(Buffer.buffer(body)))
                    .compose(response -> response.body().map(answer -> new Echo(response.statusCode(),
                            response.version(), answer.toJsonObject()))), "the echo of " + options.getURI());
        } finally {
            await(client.close(), "the HTTP/2 client to close");
        }
    }

    private static <T> T await(Future<T> future, String what) throws Exception {
        try {
            return future.toCompletionStage().toCompletableFuture().get(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException timedOut) {
            throw new AssertionError("timed out after " + CALL_TIMEOUT_SECONDS + "s waiting for " + what, timedOut);
        }
    }

    /**
     * What the echo upstream reported for one request.
     *
     * @param status  the response status
     * @param version the protocol the gateway answered over
     * @param body    go-httpbin's echo document
     */
    private record Echo(int status, HttpVersion version, JsonObject body) {

        /** The forwarded value of a request header, matched case-insensitively, as go-httpbin echoes it. */
        Optional<String> header(String name) {
            JsonObject headers = body.getJsonObject("headers", new JsonObject());
            for (String echoed : headers.fieldNames()) {
                if (echoed.toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT))) {
                    Object value = headers.getValue(echoed);
                    return Optional.of(value instanceof JsonArray values ? String.join(",", values.stream()
                            .map(String::valueOf).toList()) : String.valueOf(value));
                }
            }
            return Optional.empty();
        }
    }

    /**
     * An HTTP/2 client connection over TLS with ALPN {@code h2} that writes frames byte for byte, for the
     * shapes an HTTP/2 client library refuses to produce. Header blocks are HPACK-encoded as literal
     * fields without indexing, so the encoder keeps no state. The frames the gateway sends back are
     * parsed as they arrive: {@code SETTINGS} and {@code PING} are acknowledged, the streams a response
     * {@code HEADERS} frame arrived for are recorded, each response header block is decoded in order so
     * the stream's {@code :status} is known, the streams the gateway reset are recorded with their error
     * codes, and a {@code GOAWAY} is recorded with its error code, last stream id and debug data. Frames
     * are parsed on the socket's event loop; the observations are safe to read from the test thread.
     */
    private static final class RawTlsHttp2Connection {

        static final long CANCEL = 0x8L;

        private static final int HEADERS = 0x1;
        private static final int RST_STREAM = 0x3;
        private static final int SETTINGS = 0x4;
        private static final int PING = 0x6;
        private static final int GOAWAY = 0x7;
        private static final int CONTINUATION = 0x9;
        private static final int FLAG_END_STREAM = 0x1;
        private static final int FLAG_ACK = 0x1;
        private static final int FLAG_END_HEADERS = 0x4;
        private static final int FLAG_PADDED = 0x8;
        private static final int FLAG_PRIORITY = 0x20;
        private static final int FRAME_HEADER_BYTES = 9;
        private static final byte[] PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

        private final NetSocket socket;
        private final int port;
        /** The ALPN protocol negotiated during the TLS handshake, read before the connection can close. */
        private final String negotiatedProtocol;
        /** Bytes received and not yet parsed into a whole frame; touched on the event loop only. */
        private Buffer pending = Buffer.buffer();
        private final Set<Integer> answeredStreams = ConcurrentHashMap.newKeySet();
        /** The stream whose response header block is being received; touched on the event loop only. */
        private int headerBlockStream;
        /** The fragments of that header block so far; touched on the event loop only. */
        private Buffer headerBlock = Buffer.buffer();
        /** Decodes every response header block in order, as HPACK's dynamic table requires. */
        private final DefaultHttp2HeadersDecoder decoder = new DefaultHttp2HeadersDecoder(false);
        /** The {@code :status} of every stream whose response head was decoded, by stream. */
        private final Map<Integer, CompletableFuture<Integer>> statuses = new ConcurrentHashMap<>();
        /** The error code of every stream the gateway reset, by stream. */
        private final Map<Integer, Long> resetStreams = new ConcurrentHashMap<>();
        /** Completes, by stream, once the gateway reset that stream. */
        private final Map<Integer, CompletableFuture<Long>> resets = new ConcurrentHashMap<>();
        private final CompletableFuture<Long> goAway = new CompletableFuture<>();
        /** The last stream id and the debug data of the GOAWAY the gateway sent, as text. */
        private final CompletableFuture<String> goAwayDetail = new CompletableFuture<>();
        private final CompletableFuture<Void> closed = new CompletableFuture<>();
        /** Completes once the acknowledgement of the gateway's {@code SETTINGS} has been written. */
        private final Promise<Void> settingsAcknowledged = Promise.promise();
        /** The write of the client connection preface and its empty {@code SETTINGS}. */
        private final Future<Void> prefaceSent;

        /**
         * Installs the frame handler and writes the client connection preface. Runs on the socket's event
         * loop inside the connect callback, so no frame of the gateway is delivered before the handler is
         * in place, and the preface is written before the acknowledgement of the gateway's {@code SETTINGS}
         * can be.
         */
        private RawTlsHttp2Connection(NetSocket socket, int port) {
            this.socket = socket;
            this.port = port;
            this.negotiatedProtocol = socket.applicationLayerProtocol();
            socket.handler(this::received);
            socket.closeHandler(end -> closed.complete(null));
            // A reset after the gateway ended the connection is an expected outcome; the close handler
            // above still settles.
            socket.exceptionHandler(cause -> {
            });
            prefaceSent = socket.write(Buffer.buffer(PREFACE).appendBuffer(frame(SETTINGS, 0, 0, new byte[0])));
        }

        /**
         * Connects over TLS, negotiating {@code h2}, sends the connection preface and an empty
         * {@code SETTINGS}, and returns once the gateway's {@code SETTINGS} have been acknowledged — so no
         * byte of the preface exchange can trail what a case writes next.
         */
        static RawTlsHttp2Connection open(Vertx vertx, int port) throws Exception {
            NetClient client = vertx.createNetClient(new NetClientOptions()
                    .setSsl(true)
                    .setUseAlpn(true)
                    .setApplicationLayerProtocols(List.of("h2"))
                    // The stack's self-signed localhost certificate; scoped to this black-box IT.
                    .setTrustAll(true)
                    .setHostnameVerificationAlgorithm(""));
            // The mapping runs in the connect callback on the socket's event loop: the gateway sends its
            // SETTINGS as soon as the handshake has negotiated h2, without waiting for the client preface.
            RawTlsHttp2Connection connection = await(client.connect(port, "localhost")
                    .map(socket -> new RawTlsHttp2Connection(socket, port)), "the raw TLS HTTP/2 connection");
            await(connection.prefaceSent, "the HTTP/2 connection preface to be sent");
            await(connection.settingsAcknowledged.future(), "the gateway's SETTINGS to be acknowledged");
            return connection;
        }

        /** The request pseudo-headers of a {@code method} request for {@code path} on this connection. */
        List<Map.Entry<String, String>> requestHead(String method, String path) {
            return List.of(Map.entry(":method", method), Map.entry(":scheme", "https"), Map.entry(":path", path),
                    Map.entry(":authority", "localhost:" + port));
        }

        /** One {@code HEADERS} frame carrying the whole header block {@code fields}. */
        static Buffer headers(int streamId, List<Map.Entry<String, String>> fields, boolean endStream) {
            return frame(HEADERS, FLAG_END_HEADERS | (endStream ? FLAG_END_STREAM : 0), streamId, hpack(fields));
        }

        /** A {@code HEADERS} frame ending its stream and opening a header block it does not end. */
        static Buffer headersLeftOpen(int streamId, List<Map.Entry<String, String>> fields) {
            return frame(HEADERS, FLAG_END_STREAM, streamId, hpack(fields));
        }

        /** A {@code CONTINUATION} frame carrying {@code fields} that does not end the header block. */
        static Buffer continuation(int streamId, List<Map.Entry<String, String>> fields) {
            return frame(CONTINUATION, 0, streamId, hpack(fields));
        }

        /** A {@code RST_STREAM} frame carrying {@code errorCode}. */
        static Buffer rstStream(int streamId, long errorCode) {
            return frame(RST_STREAM, 0, streamId, Buffer.buffer(4).appendUnsignedInt(errorCode).getBytes());
        }

        private static Buffer frame(int type, int flags, int streamId, byte[] payload) {
            return Buffer.buffer(FRAME_HEADER_BYTES + payload.length)
                    .appendUnsignedByte((short) (payload.length >>> 16 & 0xff))
                    .appendUnsignedByte((short) (payload.length >>> 8 & 0xff))
                    .appendUnsignedByte((short) (payload.length & 0xff))
                    .appendUnsignedByte((short) type)
                    .appendUnsignedByte((short) flags)
                    .appendInt(streamId & 0x7fffffff)
                    .appendBytes(payload);
        }

        /** Literal header fields without indexing, new name, no Huffman coding (RFC 7541 §6.2.2). */
        private static byte[] hpack(List<Map.Entry<String, String>> fields) {
            Buffer block = Buffer.buffer();
            for (Map.Entry<String, String> field : fields) {
                block.appendUnsignedByte((short) 0x00);
                appendString(block, field.getKey());
                appendString(block, field.getValue());
            }
            return block.getBytes();
        }

        private static void appendString(Buffer block, String value) {
            byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
            appendInteger(block, bytes.length);
            block.appendBytes(bytes);
        }

        /** RFC 7541 §5.1 integer with a 7-bit prefix and the Huffman bit clear. */
        private static void appendInteger(Buffer block, int value) {
            if (value < 0x7f) {
                block.appendUnsignedByte((short) value);
                return;
            }
            block.appendUnsignedByte((short) 0x7f);
            int rest = value - 0x7f;
            while (rest >= 0x80) {
                block.appendUnsignedByte((short) (rest & 0x7f | 0x80));
                rest >>>= 7;
            }
            block.appendUnsignedByte((short) rest);
        }

        Future<Void> write(Buffer bytes) {
            return socket.write(bytes);
        }

        /** The ALPN protocol the TLS handshake negotiated. */
        String negotiatedProtocol() {
            return negotiatedProtocol;
        }

        /** Whether a response {@code HEADERS} frame arrived for {@code streamId}. */
        boolean answered(int streamId) {
            return answeredStreams.contains(streamId);
        }

        /** The error code of the {@code GOAWAY} the gateway sent, when it sent one. */
        Optional<Long> goAwayCode() {
            return Optional.ofNullable(goAway.getNow(null));
        }

        /**
         * Waits for the response head of {@code streamId}, for at most {@code timeoutSeconds}; the wait
         * also ends when the gateway resets the stream or closes the connection.
         *
         * @return the decoded {@code :status}, or empty when no response head arrived
         */
        Optional<Integer> awaitStatus(int streamId, long timeoutSeconds) throws Exception {
            CompletableFuture<Integer> status = statusOf(streamId);
            awaitAny(timeoutSeconds, status, resetOf(streamId), closed);
            return Optional.ofNullable(status.getNow(null));
        }

        /**
         * Waits for the gateway to reset {@code streamId}, for at most {@code timeoutSeconds}; the wait
         * also ends when the gateway closes the connection.
         *
         * @return the reset's error code, or empty when the stream was not reset
         */
        Optional<Long> awaitReset(int streamId, long timeoutSeconds) throws Exception {
            CompletableFuture<Long> reset = resetOf(streamId);
            awaitAny(timeoutSeconds, reset, closed);
            return Optional.ofNullable(reset.getNow(null));
        }

        /** Closes the client side of the connection. */
        void close() throws Exception {
            await(socket.close(), "the raw TLS HTTP/2 connection to close");
        }

        private CompletableFuture<Integer> statusOf(int streamId) {
            return statuses.computeIfAbsent(streamId, stream -> new CompletableFuture<>());
        }

        private CompletableFuture<Long> resetOf(int streamId) {
            return resets.computeIfAbsent(streamId, stream -> new CompletableFuture<>());
        }

        /** Returns once any of {@code outcomes} completed, or once {@code timeoutSeconds} passed. */
        private static void awaitAny(long timeoutSeconds, CompletableFuture<?>... outcomes) throws Exception {
            try {
                CompletableFuture.anyOf(outcomes).get(timeoutSeconds, TimeUnit.SECONDS);
            } catch (TimeoutException noneYet) {
                // The caller reads what arrived and fails on what did not.
            }
        }

        /**
         * What the gateway sent back on this connection, for a failure message: the {@code GOAWAY} with
         * its last stream id and debug data — where the transport states why it ended the connection —
         * the streams it answered and the streams it reset.
         */
        String describe() {
            return "GOAWAY " + goAwayCode().map(Long::toHexString).orElse("none") + " "
                    + goAwayDetail.getNow("") + ", " + answeredStreams.size() + " stream(s) answered, statuses "
                    + statuses.entrySet().stream().filter(entry -> entry.getValue().isDone())
                    .map(entry -> entry.getKey() + "=" + entry.getValue().getNow(null)).sorted().limit(5)
                    .toList()
                    + ", " + resetStreams.size() + " stream(s) reset by the gateway: "
                    + resetStreams.entrySet().stream().sorted(Map.Entry.comparingByKey()).limit(5).toList();
        }

        /**
         * Waits for the gateway to close the connection.
         *
         * @return {@code true} once closed, {@code false} when the wait ran out first
         */
        boolean awaitClosed(long timeoutSeconds) throws Exception {
            try {
                closed.get(timeoutSeconds, TimeUnit.SECONDS);
                return true;
            } catch (TimeoutException stillOpen) {
                socket.close();
                return false;
            }
        }

        private void received(Buffer chunk) {
            pending.appendBuffer(chunk);
            int offset = 0;
            while (pending.length() - offset >= FRAME_HEADER_BYTES) {
                int length = pending.getUnsignedMedium(offset);
                if (pending.length() - offset < FRAME_HEADER_BYTES + length) {
                    break;
                }
                int type = pending.getUnsignedByte(offset + 3);
                int flags = pending.getUnsignedByte(offset + 4);
                int streamId = pending.getInt(offset + 5) & 0x7fffffff;
                Buffer payload = pending.getBuffer(offset + FRAME_HEADER_BYTES, offset + FRAME_HEADER_BYTES + length);
                offset += FRAME_HEADER_BYTES + length;
                onFrame(type, flags, streamId, payload);
            }
            pending = pending.getBuffer(offset, pending.length());
        }

        private void onFrame(int type, int flags, int streamId, Buffer payload) {
            switch (type) {
                case SETTINGS -> {
                    if ((flags & FLAG_ACK) == 0) {
                        socket.write(frame(SETTINGS, FLAG_ACK, 0, new byte[0]))
                                .onSuccess(written -> settingsAcknowledged.tryComplete())
                                .onFailure(settingsAcknowledged::tryFail);
                    }
                }
                case PING -> {
                    if ((flags & FLAG_ACK) == 0) {
                        socket.write(frame(PING, FLAG_ACK, 0, payload.getBytes()));
                    }
                }
                case HEADERS -> {
                    answeredStreams.add(streamId);
                    headerBlockStream = streamId;
                    headerBlock = Buffer.buffer().appendBuffer(fragment(flags, payload));
                    endHeaderBlockIfComplete(flags);
                }
                case CONTINUATION -> {
                    headerBlock.appendBuffer(payload);
                    endHeaderBlockIfComplete(flags);
                }
                case RST_STREAM -> {
                    long errorCode = payload.getUnsignedInt(0);
                    resetStreams.put(streamId, errorCode);
                    resetOf(streamId).complete(errorCode);
                }
                case GOAWAY -> {
                    goAwayDetail.complete("(last stream " + (payload.getInt(0) & 0x7fffffff) + ", debug '"
                            + payload.getString(8, payload.length(), StandardCharsets.US_ASCII.name()) + "')");
                    goAway.complete(payload.getUnsignedInt(4));
                }
                default -> {
                    // DATA, WINDOW_UPDATE and PRIORITY carry nothing the cases assert on.
                }
            }
        }

        /** The header block fragment of a {@code HEADERS} frame: its padding and priority fields removed. */
        private static Buffer fragment(int flags, Buffer payload) {
            int start = 0;
            int end = payload.length();
            if ((flags & FLAG_PADDED) != 0) {
                end -= payload.getUnsignedByte(0);
                start = 1;
            }
            if ((flags & FLAG_PRIORITY) != 0) {
                start += 5;
            }
            return payload.getBuffer(start, end);
        }

        /** Decodes the header block once its last fragment arrived and records the stream's {@code :status}. */
        private void endHeaderBlockIfComplete(int flags) {
            if ((flags & FLAG_END_HEADERS) == 0) {
                return;
            }
            try {
                Http2Headers decoded = decoder.decodeHeaders(headerBlockStream,
                        Unpooled.wrappedBuffer(headerBlock.getBytes()));
                if (decoded.status() != null) {
                    statusOf(headerBlockStream).complete(Integer.valueOf(decoded.status().toString()));
                }
            } catch (Http2Exception undecodable) {
                // A response block this client cannot decode leaves its stream without a status; the
                // cases then fail on the missing status, with what did arrive in their message.
            }
            headerBlock = Buffer.buffer();
        }
    }
}
