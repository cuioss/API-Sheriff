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
package de.cuioss.sheriff.gateway.edge.admission;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.config.model.EdgeHardeningConfig;
import de.cuioss.sheriff.gateway.edge.upstream.UpstreamGuards;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http2.DefaultHttp2FrameReader;
import io.netty.handler.codec.http2.DefaultHttp2HeadersDecoder;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2FrameAdapter;
import io.vertx.core.http.Http2ServerConfig;
import io.vertx.core.http.Http2Settings;
import io.vertx.core.http.HttpServerConfig;
import io.vertx.core.net.ServerSSLOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("EdgeHardeningOptions — inbound transport bounds and admission/drain limits")
class EdgeHardeningOptionsTest {

    private static final int MAX_HEADER_SIZE_BYTES = 16 * 1024;
    private static final int MAX_INITIAL_LINE_LENGTH_BYTES = 8 * 1024;
    private static final int MAX_CHUNK_SIZE_BYTES = 16 * 1024;
    private static final int IDLE_TIMEOUT_SECONDS = 60;
    private static final long DRAIN_TIMEOUT_MILLIS = 25_000L;

    /** A listener whose HTTP/2 initial settings are the given ones; HTTP/1.x is left at the defaults. */
    private static HttpServerConfig listenerWithSettings(Http2Settings settings) {
        HttpServerConfig options = new HttpServerConfig();
        options.setHttp2Config(new Http2ServerConfig().setInitialSettings(settings));
        return options;
    }

    @Test
    @DisplayName("clamps the plaintext listener framing to bounded header, line, and chunk sizes")
    void clampsPlaintextListenerFraming() {
        // Arrange
        EdgeHardeningOptions hardening = new EdgeHardeningOptions();
        HttpServerConfig options = new HttpServerConfig();

        // Act
        hardening.customizeHttpServer(options);

        // Assert — an over-long line, over-large header block, or over-large chunk is rejected by
        // the Vert.x codec before a request is ever admitted to the pipeline.
        assertEquals(MAX_HEADER_SIZE_BYTES, options.getHttp1Config().getMaxHeaderSize(),
                "The whole request header block is bounded to 16 KiB");
        assertEquals(MAX_INITIAL_LINE_LENGTH_BYTES, options.getHttp1Config().getMaxInitialLineLength(),
                "The HTTP/1.x request line is bounded to 8 KiB");
        assertEquals(MAX_CHUNK_SIZE_BYTES, options.getHttp1Config().getMaxChunkSize(),
                "A single chunked-transfer chunk is bounded to 16 KiB");
    }

    @ParameterizedTest(name = "admission cap {0} -> held-answer cap {1}, one source's share {2}")
    @CsvSource({"2048, 512, 64", "64, 16, 2", "63, 15, 1", "4, 1, 1"})
    @DisplayName("derives one source's share of the held-answer sub-budget as an eighth of it, never below one")
    void derivesTheHeldAnswerSourceShare(int admissionCap, int heldAnswerCap, int share) {
        EdgeHardeningOptions hardening = new EdgeHardeningOptions(new EdgeHardeningConfig(admissionCap, null));

        assertAll("the held-answer sub-budget and one source's share of it",
                () -> assertEquals(heldAnswerCap, hardening.heldAnswerCap()),
                () -> assertEquals(share, hardening.heldAnswerSourceShare()));
    }

    @Test
    @DisplayName("reaps a connection that carries no bytes for the 60-second idle window")
    void reapsIdleConnection() {
        // Arrange
        EdgeHardeningOptions hardening = new EdgeHardeningOptions();
        HttpServerConfig options = new HttpServerConfig();

        // Act
        hardening.customizeHttpServer(options);

        // Assert — a connection carrying no bytes for the window is closed. Any byte restarts the window,
        // so this frees idle connections only; the bound on open connections is the connection cap
        // quarkus.http.limits.max-connections (ShippedApplicationPropertiesTest, MainListenerConnectionCapTest).
        assertEquals(Duration.ofSeconds(IDLE_TIMEOUT_SECONDS), options.getTcpConfig().getIdleTimeout(),
                "A connection idle for 60 seconds is reaped");
    }

    @Test
    @DisplayName("applies the same transport bounds to the TLS listener as to the plaintext listener")
    void appliesSameBoundsToHttpsListener() {
        // Arrange
        EdgeHardeningOptions hardening = new EdgeHardeningOptions();
        HttpServerConfig options = new HttpServerConfig();

        // Act
        hardening.customizeHttpsServer(options, new ServerSSLOptions());

        // Assert — the customizer applies to every listener it reaches, TLS included.
        assertEquals(MAX_HEADER_SIZE_BYTES, options.getHttp1Config().getMaxHeaderSize(),
                "The TLS listener bounds the header block identically");
        assertEquals(MAX_INITIAL_LINE_LENGTH_BYTES, options.getHttp1Config().getMaxInitialLineLength(),
                "The TLS listener bounds the request line identically");
        assertEquals(MAX_CHUNK_SIZE_BYTES, options.getHttp1Config().getMaxChunkSize(),
                "The TLS listener bounds the chunk size identically");
        assertEquals(Duration.ofSeconds(IDLE_TIMEOUT_SECONDS), options.getTcpConfig().getIdleTimeout(),
                "The TLS listener reaps idle connections identically");
    }

    @Test
    @DisplayName("applies the same transport bounds to the domain-socket listener as to the plaintext listener")
    void appliesSameBoundsToDomainSocketListener() {
        // Arrange — a listener announcing the unbounded Http2Settings stream default and the transport's
        // 8 KiB header list, so every pinned and derived bound has something to change
        HttpServerConfig domainSocket = listenerWithSettings(new Http2Settings()
                .setMaxConcurrentStreams(Http2Settings.DEFAULT_MAX_CONCURRENT_STREAMS));
        HttpServerConfig plaintext = listenerWithSettings(new Http2Settings()
                .setMaxConcurrentStreams(Http2Settings.DEFAULT_MAX_CONCURRENT_STREAMS));
        EdgeHardeningOptions hardening = new EdgeHardeningOptions();

        // Act — Quarkus calls customizeDomainSocketServer for an enabled domain-socket listener
        hardening.customizeDomainSocketServer(domainSocket);
        hardening.customizeHttpServer(plaintext);

        // Assert — the anchors are the documented values, and each matches the plaintext listener's
        Http2ServerConfig domainHttp2 = domainSocket.getHttp2Config();
        Http2Settings settings = domainHttp2.getInitialSettings();
        assertAll("the domain-socket listener carries every transport bound",
                () -> assertEquals(MAX_HEADER_SIZE_BYTES, settings.getMaxHeaderListSize(),
                        "the HTTP/2 header list is pinned at 16 KiB"),
                () -> assertEquals(100L, settings.getMaxConcurrentStreams(),
                        "the concurrent streams are lowered to the bound of 100"),
                () -> assertEquals(100 * settings.getInitialWindowSize(), domainHttp2.getConnectionWindowSize(),
                        "the connection window lets every admitted stream fill its own window"),
                () -> assertEquals(200, domainHttp2.getRstFloodMaxRstFramePerWindow(),
                        "the Rapid-Reset guard is pinned at 200 resets"),
                () -> assertEquals(Duration.ofSeconds(30), domainHttp2.getRstFloodWindowDuration(),
                        "the Rapid-Reset window is pinned at 30 seconds"),
                () -> assertEquals(MAX_HEADER_SIZE_BYTES, domainSocket.getHttp1Config().getMaxHeaderSize(),
                        "the HTTP/1.x header block is bounded to 16 KiB"),
                () -> assertEquals(MAX_INITIAL_LINE_LENGTH_BYTES,
                        domainSocket.getHttp1Config().getMaxInitialLineLength(),
                        "the HTTP/1.x request line is bounded to 8 KiB"),
                () -> assertEquals(MAX_CHUNK_SIZE_BYTES, domainSocket.getHttp1Config().getMaxChunkSize(),
                        "a chunked-transfer chunk is bounded to 16 KiB"),
                () -> assertEquals(Duration.ofSeconds(IDLE_TIMEOUT_SECONDS),
                        domainSocket.getTcpConfig().getIdleTimeout(),
                        "a connection idle for 60 seconds is reaped"),
                () -> assertEquals(plaintext.getHttp2Config().getInitialSettings(), settings,
                        "the announced HTTP/2 settings equal the plaintext listener's"),
                () -> assertEquals(plaintext.getHttp2Config().getConnectionWindowSize(),
                        domainHttp2.getConnectionWindowSize(),
                        "the connection window equals the plaintext listener's"));
    }

    @Test
    @DisplayName("bounds in-flight requests and WebSocket relays with the documented default budget")
    void exposesDefaultAdmissionBudget() {
        // Arrange — the no-arg construction is the documented defaults path a gateway that declares
        // no edge_hardening block resolves to
        EdgeHardeningOptions hardening = new EdgeHardeningOptions();

        // Act
        int admissionCap = hardening.admissionCap();
        int relayCap = hardening.webSocketRelayCap();

        // Assert — a request beyond the admission cap is rejected 503 before a virtual thread is
        // dispatched, so a flood cannot spawn unbounded virtual threads; the relay cap is a strictly
        // smaller sub-budget, so long-lived relays cannot consume the whole pool.
        assertEquals(EdgeHardeningConfig.DEFAULT_ADMISSION_CAP, admissionCap,
                "The admission cap is the documented default");
        assertEquals(EdgeHardeningConfig.DEFAULT_WEBSOCKET_RELAY_CAP, relayCap,
                "The WebSocket relay cap is the documented default");
        assertTrue(admissionCap > 0, "The admission cap must be a positive bound");
        assertTrue(relayCap > 0, "The WebSocket relay cap must be a positive bound");
        assertTrue(relayCap <= admissionCap,
                "The relay sub-budget must stay within the admission pool it draws from");
    }

    @Test
    @DisplayName("carries the operator-configured caps when the edge_hardening block declares them")
    void carriesOperatorConfiguredCaps() {
        // Arrange
        EdgeHardeningConfig configured = new EdgeHardeningConfig(64, 8);

        // Act
        EdgeHardeningOptions hardening = new EdgeHardeningOptions(configured);

        // Assert
        assertEquals(64, hardening.admissionCap(), "The declared admission_cap is carried through");
        assertEquals(8, hardening.webSocketRelayCap(), "The declared websocket_relay_cap is carried through");
    }

    @ParameterizedTest(name = "admission_cap {0} -> held-answer cap {1}")
    @CsvSource({"2048, 512", "64, 16", "8, 2", "7, 1", "4, 1", "3, 1", "1, 1"})
    @DisplayName("derives the held-answer sub-budget as a quarter of the admission cap, never below one")
    void derivesTheHeldAnswerCapFromTheAdmissionCap(int admissionCap, int expectedHeldAnswerCap) {
        EdgeHardeningOptions hardening = new EdgeHardeningOptions(new EdgeHardeningConfig(admissionCap, null));

        int heldAnswerCap = hardening.heldAnswerCap();

        assertAll("the held-answer sub-budget of admission_cap " + admissionCap,
                () -> assertEquals(expectedHeldAnswerCap, heldAnswerCap, "a quarter of the admission cap, at least 1"),
                () -> assertTrue(heldAnswerCap <= admissionCap, "the sub-budget stays inside the pool it leaves"));
    }

    @Test
    @DisplayName("derives the held-answer sub-budget from the admission cap alone, whatever relay cap is declared")
    void heldAnswerCapIgnoresTheDeclaredRelayCap() {
        EdgeHardeningOptions hardening = new EdgeHardeningOptions(new EdgeHardeningConfig(64, 2));

        assertAll("a declared relay cap beside the admission cap",
                () -> assertEquals(2, hardening.webSocketRelayCap(), "precondition: the relay cap is declared"),
                () -> assertEquals(16, hardening.heldAnswerCap(),
                        "the held-answer sub-budget has no key of its own and follows the admission cap"));
    }

    @Test
    @DisplayName("falls back per member, deriving an omitted relay cap from the declared admission cap")
    void fallsBackPerOmittedMember() {
        // Arrange — only the admission cap is declared, and it is raised above the default
        EdgeHardeningConfig partial = new EdgeHardeningConfig(4096, null);

        // Act
        EdgeHardeningOptions hardening = new EdgeHardeningOptions(partial);

        // Assert — the omitted member resolves to a quarter of the effective admission cap, so the
        // documented three-quarters-for-HTTP reservation scales with the pool instead of staying
        // pinned to DEFAULT_WEBSOCKET_RELAY_CAP
        assertEquals(4096, hardening.admissionCap(), "The declared admission_cap is carried through");
        assertEquals(1024, hardening.webSocketRelayCap(),
                "An omitted websocket_relay_cap resolves to a quarter of the effective admission_cap");
    }

    @Test
    @DisplayName("keeps a lowered admission cap valid, deriving a relay sub-budget that stays inside it")
    void derivesRelayCapBelowALoweredAdmissionCap() {
        // Arrange — the operator lowers only the admission cap, well below the shipped relay default
        EdgeHardeningConfig partial = new EdgeHardeningConfig(64, null);

        // Act
        EdgeHardeningOptions hardening = new EdgeHardeningOptions(partial);

        // Assert — the derived sub-budget must never exceed the pool it draws from, otherwise the
        // boot-time validator would refuse a block the configuration contract documents as valid
        assertEquals(64, hardening.admissionCap(), "The declared admission_cap is carried through");
        assertEquals(16, hardening.webSocketRelayCap(),
                "An omitted websocket_relay_cap resolves to a quarter of the lowered admission_cap");
        assertTrue(hardening.webSocketRelayCap() <= hardening.admissionCap(),
                "The relay sub-budget must stay within the admission pool it draws from");
    }

    @Test
    @DisplayName("bounds a reserved-path body at the same 16 KiB inbound unit as the header block")
    void exposesReservedBodyCeilingDerivedFromHeaderBound() {
        // Arrange
        EdgeHardeningOptions hardening = new EdgeHardeningOptions();
        HttpServerConfig options = new HttpServerConfig();
        hardening.customizeHttpServer(options);

        // Act
        long reservedBodyMax = hardening.reservedBodyMaxBytes();

        // Assert — the ceiling is DERIVED from the header-block bound rather than restated as its own
        // literal, so the gateway's single 16 KiB inbound-unit bound cannot drift into two constants.
        assertEquals(options.getHttp1Config().getMaxHeaderSize(), reservedBodyMax,
                "The reserved-body ceiling is derived from the 16 KiB header-block bound, not a second literal");
        assertTrue(reservedBodyMax > 0L, "The reserved-body ceiling must be a positive bound");
    }

    @Test
    @DisplayName("bounds the graceful-drain wait below the Quarkus shutdown window")
    void exposesBoundedDrainTimeout() {
        // Arrange
        EdgeHardeningOptions hardening = new EdgeHardeningOptions();

        // Act
        long drainMillis = hardening.drainTimeoutMillis();

        // Assert — the drain timeout is a positive, bounded wait kept below the Quarkus default
        // 30-second shutdown timeout so the drain completes within the shutdown window.
        assertEquals(DRAIN_TIMEOUT_MILLIS, drainMillis, "The drain timeout is the documented secure default");
        assertTrue(drainMillis > 0L, "The drain timeout must be a positive bound");
        assertTrue(drainMillis < 30_000L, "The drain timeout must stay below the 30s Quarkus shutdown window");
    }

    /**
     * The request-body idle timeout: how long a proxied dispatch holding an upstream connection may go
     * without request-body progress. A fixed gateway constant, below the upstream guard's timeout so the
     * dispatch is ended as the request's before the guard would end it as the upstream's.
     */
    @Nested
    @DisplayName("request-body idle timeout")
    class RequestBodyIdleTimeout {

        /** The fixed value, restated as a literal so that a change to it is noticed here. */
        private static final long REQUEST_BODY_IDLE_TIMEOUT_MILLIS = 10_000L;
        /** The fixed request-body deadline the two-argument test-only constructor keeps. */
        private static final long REQUEST_BODY_DEADLINE_MILLIS = 25_000L;

        @Test
        @DisplayName("is the fixed 10,000 ms, whatever the edge_hardening block declares")
        void isTheFixedTenSeconds() {
            assertEquals(REQUEST_BODY_IDLE_TIMEOUT_MILLIS, new EdgeHardeningOptions().requestBodyIdleTimeoutMillis(),
                    "The request-body idle timeout is the fixed gateway constant");
            assertEquals(REQUEST_BODY_IDLE_TIMEOUT_MILLIS,
                    new EdgeHardeningOptions(new EdgeHardeningConfig(64, 8)).requestBodyIdleTimeoutMillis(),
                    "No edge_hardening member reaches the request-body idle timeout");
        }

        @Test
        @DisplayName("stays below the upstream guard's whole-dispatch timeout")
        void staysBelowTheUpstreamGuardTimeout() {
            long guardTimeoutMillis = TimeUnit.SECONDS.toMillis(UpstreamGuards.UPSTREAM_TIMEOUT_SECONDS);

            assertTrue(new EdgeHardeningOptions().requestBodyIdleTimeoutMillis() < guardTimeoutMillis,
                    "A body that stopped arriving must be ended before the guard would end the dispatch as an "
                            + "upstream timeout");
        }

        @ParameterizedTest(name = "{0} ms")
        @ValueSource(longs = {0L, -1L})
        @DisplayName("the test-only constructor refuses a timeout that is not positive")
        void constructorForTestsRefusesANonPositiveTimeout(long timeoutMillis) {
            EdgeHardeningConfig defaults = EdgeHardeningConfig.defaults();

            assertThrows(IllegalArgumentException.class, () -> new EdgeHardeningOptions(defaults, timeoutMillis));
        }

        @ParameterizedTest(name = "{0} ms")
        @ValueSource(longs = {REQUEST_BODY_DEADLINE_MILLIS, REQUEST_BODY_DEADLINE_MILLIS + 1})
        @DisplayName("the test-only constructor refuses a timeout not shorter than the fixed 25,000 ms deadline")
        void constructorForTestsRefusesATimeoutNotBelowTheFixedDeadline(long timeoutMillis) {
            EdgeHardeningConfig defaults = EdgeHardeningConfig.defaults();

            assertThrows(IllegalArgumentException.class, () -> new EdgeHardeningOptions(defaults, timeoutMillis));
        }

        @ParameterizedTest(name = "deadline {0} ms")
        @ValueSource(longs = {300L, 299L})
        @DisplayName("the test-only constructor refuses a deadline not longer than a 300 ms idle timeout")
        void constructorForTestsRefusesADeadlineNotLongerThanTheTimeout(long deadlineMillis) {
            EdgeHardeningConfig defaults = EdgeHardeningConfig.defaults();

            assertThrows(IllegalArgumentException.class,
                    () -> new EdgeHardeningOptions(defaults, 300L, deadlineMillis));
        }

        @Test
        @DisplayName("the test-only constructor carries a deadline just longer than the idle timeout")
        void constructorForTestsCarriesTheGivenDeadline() {
            EdgeHardeningOptions hardening = new EdgeHardeningOptions(EdgeHardeningConfig.defaults(), 300L, 301L);

            assertAll("the test-only construction with both bounds",
                    () -> assertEquals(300L, hardening.requestBodyIdleTimeoutMillis()),
                    () -> assertEquals(301L, hardening.requestBodyDeadlineMillis()));
        }

        @Test
        @DisplayName("the test-only constructor carries the given timeout and the same admission budget")
        void constructorForTestsCarriesTheGivenTimeout() {
            EdgeHardeningOptions hardening = new EdgeHardeningOptions(new EdgeHardeningConfig(64, 8), 300L);

            assertAll("the test-only construction",
                    () -> assertEquals(300L, hardening.requestBodyIdleTimeoutMillis()),
                    () -> assertEquals(64, hardening.admissionCap()),
                    () -> assertEquals(8, hardening.webSocketRelayCap()));
        }
    }

    /**
     * The inbound HTTP/2 concurrent-stream bound: an unbounded or larger announced value is lowered to
     * 100 streams per connection, a lower one is kept, and the connection window follows the result.
     */
    @Nested
    @DisplayName("inbound HTTP/2 concurrent-stream bound")
    class ConcurrentStreamBound {

        /** The bound, restated as a literal so that a change to it is noticed here. */
        private static final long MAX_CONCURRENT_STREAMS = 100L;

        /** 100 concurrent streams of the default 65,535-byte stream window each. */
        private static final int BOUNDED_CONNECTION_WINDOW_BYTES = 6_553_500;

        private static HttpServerConfig listenerAnnouncing(long maxConcurrentStreams) {
            return listenerWithSettings(new Http2Settings().setMaxConcurrentStreams(maxConcurrentStreams));
        }

        /**
         * Listeners announcing a stream limit at or below the bound, each with the limit it must keep:
         * two explicit values and the default 65,535-byte stream window.
         */
        static Stream<Arguments> listenersAtOrBelowTheBound() {
            return Stream.of(
                    Arguments.of(Named.of("7 streams", listenerAnnouncing(7L)), 7L),
                    Arguments.of(Named.of("50 streams", listenerAnnouncing(50L)), 50L),
                    Arguments.of(Named.of("100 streams", listenerAnnouncing(MAX_CONCURRENT_STREAMS)),
                            MAX_CONCURRENT_STREAMS));
        }

        @ParameterizedTest(name = "{0} streams")
        @ValueSource(longs = {Http2Settings.DEFAULT_MAX_CONCURRENT_STREAMS, 250L})
        @DisplayName("lowers an unbounded or larger listener to 100 streams and a 6,553,500-byte connection window")
        void lowersAnUnboundedOrLargerValueToTheBound(long maxConcurrentStreams) {
            HttpServerConfig options = listenerAnnouncing(maxConcurrentStreams);

            new EdgeHardeningOptions().customizeHttpServer(options);

            assertAll("a listener announcing " + maxConcurrentStreams + " streams",
                    () -> assertEquals(MAX_CONCURRENT_STREAMS,
                            options.getHttp2Config().getInitialSettings().getMaxConcurrentStreams(),
                            "An unbounded or larger announced value is lowered to 100 concurrent streams"),
                    () -> assertEquals(BOUNDED_CONNECTION_WINDOW_BYTES,
                            options.getHttp2Config().getConnectionWindowSize(),
                            "The connection window is derived from the bounded 100 streams x 65,535 bytes"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("listenersAtOrBelowTheBound")
        @DisplayName("keeps a listener's stream limit at or below 100, and the connection window follows it")
        void keepsAValueAtOrBelowTheBound(HttpServerConfig options, long keptStreams) {
            new EdgeHardeningOptions().customizeHttpServer(options);

            assertAll("a listener keeping " + keptStreams + " streams",
                    () -> assertEquals(keptStreams,
                            options.getHttp2Config().getInitialSettings().getMaxConcurrentStreams(),
                            "A value at or below the bound is kept"),
                    () -> assertEquals(keptStreams * 65_535,
                            options.getHttp2Config().getConnectionWindowSize(),
                            "The connection window is the kept stream count x 65,535 bytes"));
        }

        @Test
        @DisplayName("bounds the TLS listener's streams and window exactly as the plaintext listener's")
        void boundsTheTlsListenerIdentically() {
            HttpServerConfig unbounded = listenerAnnouncing(Http2Settings.DEFAULT_MAX_CONCURRENT_STREAMS);
            HttpServerConfig atBound = listenerAnnouncing(MAX_CONCURRENT_STREAMS);

            new EdgeHardeningOptions().customizeHttpsServer(unbounded, new ServerSSLOptions());
            new EdgeHardeningOptions().customizeHttpsServer(atBound, new ServerSSLOptions());

            assertAll("an unbounded and a 100-stream TLS listener",
                    () -> assertEquals(MAX_CONCURRENT_STREAMS,
                            unbounded.getHttp2Config().getInitialSettings().getMaxConcurrentStreams(),
                            "The TLS listener is lowered to 100 concurrent streams identically"),
                    () -> assertEquals(BOUNDED_CONNECTION_WINDOW_BYTES,
                            unbounded.getHttp2Config().getConnectionWindowSize(),
                            "The TLS listener sizes its connection window identically"),
                    () -> assertEquals(BOUNDED_CONNECTION_WINDOW_BYTES,
                            atBound.getHttp2Config().getConnectionWindowSize(),
                            "A TLS listener at the bound sizes its window to every stream's window"));
        }
    }

    /**
     * The inbound HTTP/2 header-list bound: the decoded header list of one request, {@code CONTINUATION}
     * frames included, is bounded like the HTTP/1.1 header block. Every listener the customizer reaches
     * announces exactly 16 KiB, whatever it announced before — a larger or unbounded value is lowered, and a lower one,
     * the transport default of 8 KiB included, is raised, so the announced bound is the documented one.
     */
    @Nested
    @DisplayName("inbound HTTP/2 header-list bound")
    class HeaderListBound {

        /** The largest value a SETTINGS parameter can carry (2^32-1): no header-list limit at all. */
        private static final long UNBOUNDED_HEADER_LIST_SIZE = 0xFFFFFFFFL;

        /** The transport's own default announce, restated so a change to it is noticed here. */
        private static final long TRANSPORT_DEFAULT_HEADER_LIST_SIZE = 8_192L;

        private static HttpServerConfig listenerAnnouncing(long maxHeaderListSize) {
            return listenerWithSettings(new Http2Settings().setMaxHeaderListSize(maxHeaderListSize));
        }

        @ParameterizedTest(name = "{0} bytes")
        @ValueSource(longs = {UNBOUNDED_HEADER_LIST_SIZE, 32_768L, MAX_HEADER_SIZE_BYTES + 1L})
        @DisplayName("lowers an unbounded or larger announced header list to the 16 KiB header-block bound")
        void lowersAnUnboundedOrLargerValueToTheBound(long maxHeaderListSize) {
            HttpServerConfig options = listenerAnnouncing(maxHeaderListSize);

            new EdgeHardeningOptions().customizeHttpServer(options);

            assertEquals(MAX_HEADER_SIZE_BYTES,
                    options.getHttp2Config().getInitialSettings().getMaxHeaderListSize(),
                    "A header list of " + maxHeaderListSize + " bytes is lowered to the 16 KiB bound");
        }

        @ParameterizedTest(name = "{0} bytes")
        @ValueSource(longs = {1_024L, TRANSPORT_DEFAULT_HEADER_LIST_SIZE, MAX_HEADER_SIZE_BYTES - 1L,
                MAX_HEADER_SIZE_BYTES})
        @DisplayName("announces exactly 16 KiB on a listener announcing that bound or less")
        void pinsAValueAtOrBelowTheBound(long maxHeaderListSize) {
            HttpServerConfig options = listenerAnnouncing(maxHeaderListSize);

            new EdgeHardeningOptions().customizeHttpServer(options);

            assertEquals(MAX_HEADER_SIZE_BYTES,
                    options.getHttp2Config().getInitialSettings().getMaxHeaderListSize(),
                    "A header list of " + maxHeaderListSize + " bytes is set to the documented 16 KiB bound");
        }

        @Test
        @DisplayName("announces 16 KiB, not the 8 KiB transport default, on a listener left at the Vert.x defaults")
        void pinsTheVertxDefaultListener() {
            HttpServerConfig options = new HttpServerConfig();

            new EdgeHardeningOptions().customizeHttpServer(options);

            assertAll("a listener left at the Vert.x defaults",
                    () -> assertEquals(TRANSPORT_DEFAULT_HEADER_LIST_SIZE,
                            new Http2Settings().getMaxHeaderListSize(),
                            "precondition: the transport default announce is 8 KiB"),
                    () -> assertEquals(MAX_HEADER_SIZE_BYTES,
                            options.getHttp2Config().getInitialSettings().getMaxHeaderListSize(),
                            "The default listener announces the documented 16 KiB bound"));
        }

        @Test
        @DisplayName("announces 16 KiB on the TLS listener exactly as on the plaintext listener")
        void pinsTheTlsListenerIdentically() {
            HttpServerConfig unbounded = listenerAnnouncing(UNBOUNDED_HEADER_LIST_SIZE);
            HttpServerConfig lower = listenerAnnouncing(4_096L);
            HttpServerConfig vertxDefault = new HttpServerConfig();

            new EdgeHardeningOptions().customizeHttpsServer(unbounded, new ServerSSLOptions());
            new EdgeHardeningOptions().customizeHttpsServer(lower, new ServerSSLOptions());
            new EdgeHardeningOptions().customizeHttpsServer(vertxDefault, new ServerSSLOptions());

            assertAll("an unbounded, a lower and a default TLS listener",
                    () -> assertEquals(MAX_HEADER_SIZE_BYTES,
                            unbounded.getHttp2Config().getInitialSettings().getMaxHeaderListSize(),
                            "The TLS listener lowers an unbounded announce to 16 KiB"),
                    () -> assertEquals(MAX_HEADER_SIZE_BYTES,
                            lower.getHttp2Config().getInitialSettings().getMaxHeaderListSize(),
                            "The TLS listener raises a lower announce to 16 KiB"),
                    () -> assertEquals(MAX_HEADER_SIZE_BYTES,
                            vertxDefault.getHttp2Config().getInitialSettings().getMaxHeaderListSize(),
                            "The TLS listener left at the Vert.x defaults announces 16 KiB"));
        }
    }

    /**
     * The compressed header-block bound that ends a connection: the HTTP/2 codec ends the connection with
     * a {@code GOAWAY} naming an error once the compressed header block of one request, {@code CONTINUATION}
     * frames included, runs past 1.25 times the announced header-list bound — 20 KiB at the 16 KiB bound —
     * while a block up to that size whose decoded list passes the bound costs its stream only
     * ({@code 431} and a reset).
     * <p>
     * The factor is the transport's, not a gateway constant: the codec derives the threshold from the
     * {@code SETTINGS_MAX_HEADER_LIST_SIZE} a listener announces. The cases therefore feed header blocks
     * to the frame reader the listener's codec builds for exactly the settings this customizer applies,
     * one byte either side of 20 KiB, so a change of the factor — or of the bound it multiplies — turns
     * one of them red.
     */
    @Nested
    @DisplayName("inbound HTTP/2 compressed header-block GOAWAY bound")
    class CompressedHeaderBlockBound {

        /** 1.25 times the 16 KiB header-list bound, restated as a literal so that a change to it is noticed here. */
        private static final int GOAWAY_HEADER_BLOCK_BYTES = 20 * 1024;

        private static final int HEADERS = 0x1;
        private static final int CONTINUATION = 0x9;
        private static final int FLAG_END_STREAM = 0x1;
        private static final int FLAG_END_HEADERS = 0x4;
        private static final int STREAM_ID = 1;

        private EmbeddedChannel channel;

        @BeforeEach
        void openChannel() {
            channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        }

        @AfterEach
        void closeChannel() {
            channel.finishAndReleaseAll();
        }

        @Test
        @DisplayName("a compressed header block of exactly 20 KiB costs its stream only (431), not the connection")
        void aBlockOfExactlyOneAndAQuarterTimesTheBoundCostsItsStreamOnly() {
            Http2Exception failure = assertThrows(Http2Exception.class,
                    () -> readHeaderBlockOf(GOAWAY_HEADER_BLOCK_BYTES));

            assertAll("a compressed header block of exactly 20 KiB",
                    () -> assertTrue(Http2Exception.isStreamError(failure),
                            () -> "the block must cost its stream only, but ended the connection: " + failure),
                    () -> assertInstanceOf(Http2Exception.HeaderListSizeException.class, failure,
                            "the stream is refused for its decoded header list, which the edge answers 431"));
        }

        @Test
        @DisplayName("a compressed header block one byte over 20 KiB ends the connection with GOAWAY naming an error")
        void aBlockOverOneAndAQuarterTimesTheBoundEndsTheConnection() {
            Http2Exception failure = assertThrows(Http2Exception.class,
                    () -> readHeaderBlockOf(GOAWAY_HEADER_BLOCK_BYTES + 1));

            assertAll("a compressed header block one byte over 20 KiB",
                    () -> assertFalse(Http2Exception.isStreamError(failure),
                            () -> "the block must end the connection, but cost its stream only: " + failure),
                    () -> assertNotEquals(Http2Error.NO_ERROR, failure.error(),
                            "the GOAWAY names an error, not a graceful shutdown"));
        }

        /**
         * Feeds one request header block of exactly {@code compressedBytes} — a {@code HEADERS} frame of the
         * listener's maximum frame size and a {@code CONTINUATION} frame ending the block — to the frame
         * reader the listener's HTTP/2 codec builds for the settings this customizer announces.
         */
        private void readHeaderBlockOf(int compressedBytes) throws Http2Exception {
            HttpServerConfig options = new HttpServerConfig();
            new EdgeHardeningOptions().customizeHttpServer(options);
            Http2Settings announced = options.getHttp2Config().getInitialSettings();
            byte[] block = literalHeaderBlockOf(compressedBytes);
            int firstFragment = announced.getMaxFrameSize();
            assertTrue(block.length > firstFragment, "precondition: the block needs a CONTINUATION frame");
            ByteBuf frames = Unpooled.buffer()
                    .writeBytes(frame(HEADERS, FLAG_END_STREAM, Arrays.copyOfRange(block, 0, firstFragment)))
                    .writeBytes(frame(CONTINUATION, FLAG_END_HEADERS,
                            Arrays.copyOfRange(block, firstFragment, block.length)));
            try (DefaultHttp2FrameReader reader = new DefaultHttp2FrameReader(
                         new DefaultHttp2HeadersDecoder(true, announced.getMaxHeaderListSize()))) {
                reader.maxFrameSize(announced.getMaxFrameSize());
                reader.readFrame(channel.pipeline().firstContext(), frames, new Http2FrameAdapter());
            } finally {
                frames.release();
            }
        }

        /**
         * One header field {@code x} encoded as a literal without indexing, new name, no Huffman coding
         * (RFC 7541 §6.2.2), whose value is sized so the whole block is exactly {@code compressedBytes}.
         */
        private static byte[] literalHeaderBlockOf(int compressedBytes) {
            // 0x00, the name length 1, the name, then the value length as a 7-bit-prefix integer whose
            // continuation takes 3 bytes for any value length between 16,511 and 2,097,278.
            int valueLength = compressedBytes - 3 - 4;
            int rest = valueLength - 0x7f;
            assertTrue(rest >= 1 << 14 && rest < 1 << 21, "precondition: the value length takes 4 bytes");
            byte[] block = new byte[compressedBytes];
            int at = 0;
            block[at++] = 0x00;
            block[at++] = 0x01;
            block[at++] = 'x';
            block[at++] = 0x7f;
            block[at++] = (byte) (rest & 0x7f | 0x80);
            block[at++] = (byte) (rest >>> 7 & 0x7f | 0x80);
            block[at++] = (byte) (rest >>> 14);
            Arrays.fill(block, at, block.length, (byte) 'a');
            return block;
        }

        /** One frame on stream {@value #STREAM_ID}: the 9-byte frame header followed by {@code payload}. */
        private static byte[] frame(int type, int flags, byte[] payload) {
            ByteBuf frame = Unpooled.buffer(9 + payload.length)
                    .writeMedium(payload.length)
                    .writeByte(type)
                    .writeByte(flags)
                    .writeInt(STREAM_ID)
                    .writeBytes(payload);
            try {
                return ByteBufUtil.getBytes(frame);
            } finally {
                frame.release();
            }
        }
    }

    /**
     * The per-connection Rapid-Reset guard: pinned at the transport's own default of 200 client-sent
     * {@code RST_STREAM} frames per 30-second window, set explicitly so a change of that default cannot
     * move it, and never raised.
     */
    @Nested
    @DisplayName("inbound HTTP/2 Rapid-Reset guard")
    class RapidResetGuard {

        /** The pinned values, restated as literals so that a change to them is noticed here. */
        private static final int MAX_RST_FRAMES_PER_WINDOW = 200;
        private static final int WINDOW_SECONDS = 30;

        @Test
        @DisplayName("pins 200 client resets per 30-second window on the plaintext and the TLS listener")
        void pinsTheGuardOnEveryListener() {
            HttpServerConfig plaintext = new HttpServerConfig();
            HttpServerConfig tls = new HttpServerConfig();

            new EdgeHardeningOptions().customizeHttpServer(plaintext);
            new EdgeHardeningOptions().customizeHttpsServer(tls, new ServerSSLOptions());

            assertAll("the pinned Rapid-Reset guard",
                    () -> assertEquals(MAX_RST_FRAMES_PER_WINDOW,
                            plaintext.getHttp2Config().getRstFloodMaxRstFramePerWindow(),
                            "The plaintext listener allows at most 200 client resets per window"),
                    () -> assertEquals(Duration.ofSeconds(WINDOW_SECONDS),
                            plaintext.getHttp2Config().getRstFloodWindowDuration(),
                            "The plaintext listener counts resets over a 30-second window"),
                    () -> assertEquals(MAX_RST_FRAMES_PER_WINDOW,
                            tls.getHttp2Config().getRstFloodMaxRstFramePerWindow(),
                            "The TLS listener allows at most 200 client resets per window"),
                    () -> assertEquals(Duration.ofSeconds(WINDOW_SECONDS),
                            tls.getHttp2Config().getRstFloodWindowDuration(),
                            "The TLS listener counts resets over a 30-second window"));
        }

        @Test
        @DisplayName("keeps the guard at the transport's own default rather than a raised limit (ADR-0066)")
        void pinsTheTransportDefault() {
            HttpServerConfig options = new HttpServerConfig();

            new EdgeHardeningOptions().customizeHttpServer(options);

            Http2ServerConfig transportDefault = new Http2ServerConfig();
            assertAll("the guard equals the transport default",
                    () -> assertEquals(transportDefault.getRstFloodMaxRstFramePerWindow(),
                            options.getHttp2Config().getRstFloodMaxRstFramePerWindow(),
                            "The reset count is the transport's own default"),
                    () -> assertEquals(transportDefault.getRstFloodWindowDuration(),
                            options.getHttp2Config().getRstFloodWindowDuration(),
                            "The window length is the transport's own default"));
        }

        @Test
        @DisplayName("lowers a listener configured with a raised reset limit and a longer window back to the pin")
        void overridesARaisedListenerConfiguration() {
            HttpServerConfig raised = listenerWithSettings(new Http2Settings());
            raised.getHttp2Config()
                    .setRstFloodMaxRstFramePerWindow(10_000)
                    .setRstFloodWindowDuration(Duration.ofMinutes(5));

            new EdgeHardeningOptions().customizeHttpServer(raised);

            assertAll("a raised listener configuration is pinned back",
                    () -> assertEquals(MAX_RST_FRAMES_PER_WINDOW,
                            raised.getHttp2Config().getRstFloodMaxRstFramePerWindow(),
                            "A raised reset limit is pinned back to 200"),
                    () -> assertEquals(Duration.ofSeconds(WINDOW_SECONDS),
                            raised.getHttp2Config().getRstFloodWindowDuration(),
                            "A changed window length is pinned back to 30 seconds"));
        }
    }

    /**
     * The inbound HTTP/2 connection window, derived from the stream settings the listener announces so
     * every stream it admits at once can fill its own window.
     */
    @Nested
    @DisplayName("inbound HTTP/2 connection window")
    class ConnectionWindow {

        @Test
        @DisplayName("follows the stream settings the listener actually announces")
        void followsTheListenersOwnStreamSettings() {
            HttpServerConfig options = listenerWithSettings(
                    new Http2Settings().setMaxConcurrentStreams(7).setInitialWindowSize(1_000));

            new EdgeHardeningOptions().customizeHttpServer(options);

            assertEquals(7_000, options.getHttp2Config().getConnectionWindowSize(),
                    "7 concurrent streams of 1,000 bytes each need a 7,000-byte connection window");
        }

        @Test
        @DisplayName("caps the window at 2^31-1 when 100 stream windows would exceed it")
        void capsTheWindowWhenEveryStreamsWindowExceedsTheMaximum() {
            HttpServerConfig options = listenerWithSettings(new Http2Settings()
                    .setMaxConcurrentStreams(100L)
                    .setInitialWindowSize(Integer.MAX_VALUE));

            new EdgeHardeningOptions().customizeHttpServer(options);

            assertEquals(Integer.MAX_VALUE, options.getHttp2Config().getConnectionWindowSize(),
                    "RFC 9113 section 6.9.1 bounds a flow-control window at 2^31-1");
        }

        @Test
        @DisplayName("never sizes the window below one stream window")
        void neverSizesTheWindowBelowOneStreamWindow() {
            HttpServerConfig options = listenerWithSettings(
                    new Http2Settings().setMaxConcurrentStreams(0).setInitialWindowSize(1_000));

            new EdgeHardeningOptions().customizeHttpServer(options);

            assertEquals(1_000, options.getHttp2Config().getConnectionWindowSize(),
                    "A listener admitting no concurrent stream still keeps one stream window for the connection");
        }
    }
}
