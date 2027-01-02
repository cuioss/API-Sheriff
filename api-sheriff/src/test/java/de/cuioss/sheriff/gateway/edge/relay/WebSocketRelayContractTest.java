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
package de.cuioss.sheriff.gateway.edge.relay;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;


import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.edge.relay.WebSocketRelayStage.RelayObserver;
import de.cuioss.sheriff.gateway.edge.upstream.UpstreamFailureMapper;
import de.cuioss.sheriff.gateway.events.GatewayEventCounter;
import de.cuioss.sheriff.gateway.forward.JudgedHeaders;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.http.ServerWebSocket;
import io.vertx.core.http.UpgradeRejectedException;
import io.vertx.core.http.WebSocket;
import io.vertx.core.http.WebSocketClient;
import io.vertx.core.http.WebSocketClientOptions;
import io.vertx.core.http.WebSocketConnectOptions;
import io.vertx.core.http.WebSocketFrame;
import io.vertx.core.http.WebSocketFrameType;
import io.vertx.core.net.NetServer;
import io.vertx.core.net.NetSocket;
import io.vertx.ext.web.Router;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The wire contract of an established {@link WebSocketRelayStage} relay, driven over live sockets
 * with peers that misbehave on purpose: a peer that does not read, a peer that floods control frames,
 * a fragment that ends inside a character, an upstream that never answers its handshake or closes
 * without closing its connection.
 * <p>
 * Every test stands up a relay-only front server — one route handing the request straight to a fresh
 * stage, as {@code WebSocketRelayStageTest} does — against an upstream of its own. Where the Vert.x
 * WebSocket client cannot produce the bytes a case needs, the client side is a plain socket speaking
 * the framing by hand.
 */
@EnableGeneratorController
@DisplayName("WebSocketRelayStage — wire contract against peers that misbehave")
@Tag("isolated-fork")
class WebSocketRelayContractTest {

    /** The largest payload a control frame may carry. */
    private static final int CONTROL_PAYLOAD = 125;

    /** How much a flooding client may send before the flood counts as never held back. */
    private static final long FLOOD_CEILING_BYTES = 96L * 1024 * 1024;

    /** How long a sender must be refused every byte before it counts as held back. */
    private static final long STALL_MILLIS = 1_500;

    /** Frames of this size, sent {@link #STREAM_FRAMES} times, outgrow every socket buffer on the way. */
    private static final int STREAM_FRAME_BYTES = 16 * 1024;
    private static final int STREAM_FRAMES = 2_000;
    /**
     * A stream frame as the gateway writes it to the client: its payload behind the two-byte head and
     * the two-byte length an unmasked frame of that size carries.
     */
    private static final int STREAM_FRAME_WIRE_BYTES = STREAM_FRAME_BYTES + 4;

    /** The payload of one frame of a data flood. */
    private static final int FLOOD_FRAME_BYTES = 60_000;

    /** How many frames the upstream reads between two holds, round after round. */
    private static final int[] HOLD_STEPS = {1, 2, 3, 4, 1, 2, 3, 4};

    /** A socket buffer that holds less than one frame of the flood. */
    private static final int SMALL_SOCKET_BUFFER = 16 * 1024;

    /** The idle timeout of a relay that is to end while it is held back. */
    private static final int HELD_IDLE_SECONDS = 2;

    /** Far below Vert.x's closing timeout of ten seconds, which ends a close nobody completes. */
    private static final long CLOSE_COMPLETION_CEILING_MILLIS = 5_000;
    /**
     * How long the relay may take to end the connection of a client that never reads: the idle
     * timeout, the relay's closing deadline and a margin, well below the idle timeout of a listener.
     */
    private static final long NEVER_READING_CEILING_MILLIS = 25_000;

    private static final String SUBPROTOCOL = "graphql-transport-ws";

    private Vertx vertx;
    private WebSocketClient dialer;
    private WebSocketClient wsClient;
    private final List<HttpServer> servers = new ArrayList<>();
    private final List<NetServer> netServers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        dialer = vertx.createWebSocketClient();
        wsClient = vertx.createWebSocketClient();
    }

    @AfterEach
    void tearDown() throws Exception {
        Awaits.teardown(wsClient.close(), "the WebSocket client to close");
        // The servers before the dialer: a raw upstream that keeps its connection open after a close frame
        // would otherwise hold the dialer's leg for the Vert.x closing timeout.
        for (HttpServer server : servers) {
            Awaits.teardown(server.close(), "a test server to close");
        }
        for (NetServer server : netServers) {
            Awaits.teardown(server.close(), "a raw test server to close");
        }
        Awaits.teardown(dialer.close(), "the relay's dialer to close");
        Awaits.teardown(vertx.close(), "Vert.x to close");
    }

    @Nested
    @DisplayName("backpressure — a peer that does not read holds the relay back")
    class Backpressure {

        @Test
        @DisplayName("a client that floods pings and reads nothing is held back")
        void pingFloodFromANonReadingClientIsHeldBack() throws Exception {
            // Arrange
            int relayPort = relayOver(echoUpstream(_ -> {
            }));

            // Act
            try (RawClient client = RawClient.upgrade(relayPort, List.of())) {
                Flood flood = client.floodWithoutReading(maskedPing());

                // Assert
                assertTrue(flood.heldBack(), "the relay stopped reading the flood after "
                        + flood.bytesSent() + " bytes; a relay that reads on answers every ping into a queue "
                        + "nobody empties");
            }
        }

        @Test
        @DisplayName("a client that reads its pongs is not held back")
        void pingsFromAReadingClientAllPass() throws Exception {
            // Arrange
            AtomicInteger pingsAtUpstream = new AtomicInteger();
            int relayPort = relayOver(echoUpstream(frame -> {
                if (frame.isPing()) {
                    pingsAtUpstream.incrementAndGet();
                }
            }));
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");
            AtomicInteger pongs = new AtomicInteger();
            socket.pongHandler(_ -> pongs.incrementAndGet());
            int pings = 500;

            // Act
            for (int index = 0; index < pings; index++) {
                socket.writePing(Buffer.buffer("p" + index));
            }

            // Assert
            Awaits.until(() -> pingsAtUpstream.get() == pings && pongs.get() >= pings,
                    "every ping to reach the upstream and to be answered", 30);
            assertAll("pings of a client that reads",
                    () -> assertEquals(pings, pingsAtUpstream.get(), "every ping reached the upstream"),
                    () -> assertTrue(pongs.get() >= pings, "every ping was answered"));
        }

        @Test
        @DisplayName("a flooding client stays held back while its upstream reads a little and stops, again and again")
        void floodStaysHeldBackAcrossRepeatedHolds() throws Exception {
            // Arrange — an upstream that reads only as many frames as the test lets it
            AtomicReference<ServerWebSocket> upstreamLeg = new AtomicReference<>();
            AtomicInteger received = new AtomicInteger();
            AtomicInteger readUntil = new AtomicInteger();
            HttpServerOptions smallReceiveBuffer = new HttpServerOptions().setReceiveBufferSize(SMALL_SOCKET_BUFFER);
            int upstreamPort = listen(vertx.createHttpServer(smallReceiveBuffer).webSocketHandler(ws -> {
                ws.pause();
                ws.frameHandler(_ -> {
                    if (received.incrementAndGet() >= readUntil.get()) {
                        ws.pause();
                    }
                });
                upstreamLeg.set(ws);
            }));
            // Small buffers on the upstream leg: one frame the upstream reads makes room for about one
            // frame, so the relay resumes and is held again at once, with the client's frames queued.
            Awaits.teardown(dialer.close(), "the default dialer to close");
            dialer = vertx.createWebSocketClient(new WebSocketClientOptions().setSendBufferSize(SMALL_SOCKET_BUFFER));
            int relayPort = relayOver(upstreamPort);
            ByteBuffer frames = maskedBinaryFrames(FLOOD_FRAME_BYTES, 16);
            List<String> rounds = new ArrayList<>();
            Flood flood;

            // Act — every step frees a little room, so the relay resumes and is held again with frames queued
            try (RawClient client = RawClient.upgrade(relayPort, List.of())) {
                flood = client.flood(frames);
                rounds.add("first hold: " + flood);
                for (int step : HOLD_STEPS) {
                    if (!flood.heldBack()) {
                        break;
                    }
                    int target = received.get() + step;
                    readUntil.set(target);
                    upstreamLeg.get().resume();
                    Awaits.until(() -> received.get() >= target, "the upstream to read " + step + " more frames", 30);
                    flood = client.flood(frames);
                    rounds.add("after " + step + " frames read: " + flood);
                }
            }
            // The client is gone while the relay still holds queued frames for the upstream, which it
            // hands over only as fast as the small socket buffers allow. The upstream ends the relay
            // from its side, so nothing of it is left for the teardown to wait for.
            readUntil.set(Integer.MAX_VALUE);
            upstreamLeg.get().resume();
            upstreamLeg.get().close();
            Awaits.until(() -> upstreamLeg.get().isClosed(), "the upstream leg to close", 30);
            Flood last = flood;

            // Assert
            assertTrue(last.heldBack(), "the relay read the flood on without bound once it had resumed with "
                    + "frames still queued: " + rounds);
        }

        @Test
        @DisplayName("a relay closed while it is held back completes the close with a client that answers it")
        void closeWhileHeldBackCompletesWithAClientThatAnswers() throws Exception {
            // Arrange — the upstream reads nothing, and the relay gives an idle relay up after two seconds
            AtomicReference<ServerWebSocket> upstreamLeg = new AtomicReference<>();
            int upstreamPort = listen(vertx.createHttpServer().webSocketHandler(ws -> {
                ws.pause();
                upstreamLeg.set(ws);
            }));
            int relayPort = relayOver(upstreamPort, WebSocketRelayStage.UPSTREAM_HANDSHAKE_TIMEOUT_MILLIS,
                    HELD_IDLE_SECONDS);
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");
            AtomicLong closeFrameNanos = new AtomicLong();
            AtomicLong closedNanos = new AtomicLong();
            socket.frameHandler(frame -> {
                if (frame.isClose()) {
                    closeFrameNanos.compareAndSet(0, System.nanoTime());
                }
            });
            socket.closeHandler(_ -> closedNanos.set(System.nanoTime()));
            FramePump pump = new FramePump(socket);

            // Act — held back, the relay sees no frame, so its idle timer ends it
            pump.start();
            boolean heldBack = pump.awaitHeldBack();
            Awaits.until(() -> closedNanos.get() != 0, "the client's leg to close", 30);
            long closeTookMillis = TimeUnit.NANOSECONDS.toMillis(closedNanos.get() - closeFrameNanos.get());
            // The upstream reads from here on, so its own leg can close with the test.
            upstreamLeg.get().resume();

            // Assert
            assertAll("a relay that ends while it is held back",
                    () -> assertTrue(heldBack, "the client was held back"),
                    () -> assertNotEquals(0L, closeFrameNanos.get(), "the client received the relay's close frame"),
                    () -> assertTrue(closeTookMillis < CLOSE_COMPLETION_CEILING_MILLIS, "the close took "
                            + closeTookMillis + " ms from the relay's close frame: a relay that leaves the leg "
                            + "paused never reads the client's answer and waits out the closing timeout"));
        }

        @Test
        @DisplayName("a relay closed while it is held back ends the connection of a client that never reads")
        void closeWhileHeldBackEndsAClientThatNeverReads() throws Exception {
            // Arrange — the relay gives an idle relay up after two seconds
            int relayPort = relayOver(echoUpstream(_ -> {
            }), WebSocketRelayStage.UPSTREAM_HANDSHAKE_TIMEOUT_MILLIS, HELD_IDLE_SECONDS);

            // Act — the client floods pings and reads nothing, neither a pong nor the relay's close
            // frame, and goes on sending for as long as the relay takes a byte
            try (RawClient client = RawClient.upgrade(relayPort, List.of())) {
                // One buffer for both phases: the flood can stop inside a frame, and the probe goes on from
                // that byte, so the relay is never sent a malformed frame it would close the connection for.
                ByteBuffer pings = RawClient.repeated(maskedPing());
                Flood flood = client.flood(pings);
                long closedAfterMillis = client.millisUntilClosedWhileSending(pings, NEVER_READING_CEILING_MILLIS);

                // Assert
                assertAll("a relay that ended against a client that reads nothing",
                        () -> assertTrue(flood.heldBack(), "the client was held back"),
                        () -> assertTrue(closedAfterMillis >= 0, "the relay never closed the client's connection within "
                                + NEVER_READING_CEILING_MILLIS + " ms: its close frame waits for a peer that takes "
                                + "nothing, and nothing else ends the connection"));
            }
        }

        @Test
        @DisplayName("an upstream that does not read holds the client back, and every frame arrives once it reads")
        void nonReadingUpstreamHoldsTheClientBack() throws Exception {
            // Arrange
            AtomicReference<ServerWebSocket> upstreamLeg = new AtomicReference<>();
            List<Integer> received = new CopyOnWriteArrayList<>();
            int upstreamPort = listen(vertx.createHttpServer().webSocketHandler(ws -> {
                ws.pause();
                ws.frameHandler(frame -> received.add(frame.binaryData().getInt(0)));
                upstreamLeg.set(ws);
            }));
            int relayPort = relayOver(upstreamPort);
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");
            FramePump pump = new FramePump(socket);

            // Act
            pump.start();
            boolean heldBack = pump.awaitHeldBack();
            int sentWhileHeld = pump.sent();
            upstreamLeg.get().resume();
            Awaits.until(() -> received.size() == STREAM_FRAMES, "every frame to reach the upstream", 60);

            // Assert
            assertAll("a relay whose upstream stopped reading",
                    () -> assertTrue(heldBack, "the client was held back after " + sentWhileHeld + " frames"),
                    () -> assertEquals(sequence(STREAM_FRAMES), List.copyOf(received),
                            "every frame arrived once, in order, after the upstream read again"));
        }

        @Test
        @DisplayName("a client that does not read holds the upstream back, and every byte arrives once it reads")
        void nonReadingClientHoldsTheUpstreamBack() throws Exception {
            // Arrange
            AtomicReference<FramePump> upstreamPump = new AtomicReference<>();
            int upstreamPort = listen(vertx.createHttpServer().webSocketHandler(ws -> {
                FramePump pump = new FramePump(ws);
                upstreamPump.set(pump);
                pump.start();
            }));
            int relayPort = relayOver(upstreamPort);

            // Act
            try (RawClient client = RawClient.upgrade(relayPort, List.of())) {
                Awaits.until(() -> upstreamPump.get() != null, "the upstream to accept the relay's dial", 30);
                boolean heldBack = upstreamPump.get().awaitHeldBack();
                int sentWhileHeld = upstreamPump.get().sent();
                int read = client.readStreamFrames(STREAM_FRAMES);

                // Assert
                assertAll("a relay whose client stopped reading",
                        () -> assertTrue(heldBack, "the upstream was held back after " + sentWhileHeld + " frames"),
                        () -> assertEquals(STREAM_FRAMES, upstreamPump.get().sent(),
                                "the upstream sent every frame once the client read again"),
                        () -> assertEquals(STREAM_FRAMES, read,
                                "the client read every frame whole, once and in the order it was sent"));
            }
        }
    }

    @Nested
    @DisplayName("frames — relayed byte for byte")
    class Frames {

        @Test
        @DisplayName("a text fragment that ends inside a character keeps its bytes")
        void fragmentEndingInsideACharacterKeepsItsBytes() throws Exception {
            // Arrange — "é" is C3 A9; the first fragment ends between the two bytes
            List<Recorded> atUpstream = new CopyOnWriteArrayList<>();
            int relayPort = relayOver(echoUpstream(frame -> atUpstream.add(Recorded.of(frame))));

            // Act
            try (RawClient client = RawClient.upgrade(relayPort, List.of())) {
                client.write(maskedFrame(0x01, false, new byte[]{(byte) 0xC3}));
                client.write(maskedFrame(0x00, true, new byte[]{(byte) 0xA9}));
                Awaits.until(() -> atUpstream.size() == 2, "both fragments to reach the upstream", 30);
            }

            // Assert
            assertAll("the fragments the upstream received",
                    () -> assertEquals(WebSocketFrameType.TEXT, atUpstream.getFirst().type()),
                    () -> assertFalse(atUpstream.getFirst().isFinal(), "the first fragment is not final"),
                    () -> assertArrayEquals(new byte[]{(byte) 0xC3}, atUpstream.getFirst().payload().getBytes(),
                            "the first fragment keeps the lead byte of the character"),
                    () -> assertEquals(WebSocketFrameType.CONTINUATION, atUpstream.get(1).type()),
                    () -> assertTrue(atUpstream.get(1).isFinal(), "the continuation is final"),
                    () -> assertArrayEquals(new byte[]{(byte) 0xA9}, atUpstream.get(1).payload().getBytes()));
        }

        @Test
        @DisplayName("an unfragmented text message keeps its text")
        void unfragmentedTextIsRelayedUnchanged() throws Exception {
            // Arrange
            String text = "grüße-" + Generators.letterStrings(4, 24).next();
            int relayPort = relayOver(echoUpstream(_ -> {
            }));
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");
            CompletableFuture<String> echoed = new CompletableFuture<>();
            socket.textMessageHandler(echoed::complete);

            // Act
            socket.writeTextMessage(text);

            // Assert
            assertEquals(text, Awaits.connect(echoed, "the echo"));
        }

        @Test
        @DisplayName("a binary frame of the largest relayed size keeps every byte")
        void largestBinaryFrameIsRelayedUnchanged() throws Exception {
            // Arrange
            byte[] payload = new byte[WebSocketRelayStage.MAX_FRAME_BYTES];
            for (int index = 0; index < payload.length; index++) {
                payload[index] = (byte) (index * 31);
            }
            CompletableFuture<byte[]> atUpstream = new CompletableFuture<>();
            int relayPort = relayOver(echoUpstream(frame -> {
                if (frame.isBinary()) {
                    atUpstream.complete(frame.binaryData().getBytes());
                }
            }));
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");

            // Act
            socket.writeFrame(WebSocketFrame.binaryFrame(Buffer.buffer(payload), true));

            // Assert
            assertArrayEquals(payload, Awaits.connect(atUpstream, "the binary frame at the upstream"));
        }

        @Test
        @DisplayName("a frame one byte above the largest relayed size ends the relay")
        void frameAboveTheLargestSizeEndsTheRelay() throws Exception {
            // Arrange
            int relayPort = relayOver(echoUpstream(_ -> {
            }));
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");
            CompletableFuture<Void> closed = new CompletableFuture<>();
            socket.closeHandler(closed::complete);

            // Act
            socket.writeFrame(WebSocketFrame.binaryFrame(
                    Buffer.buffer(new byte[WebSocketRelayStage.MAX_FRAME_BYTES + 1]), true));

            // Assert
            Awaits.connect(closed, "the relay to close after the oversized frame");
            assertTrue(socket.isClosed());
        }

        @Test
        @DisplayName("a ping is answered by exactly one pong")
        void pingIsAnsweredByOnePong() throws Exception {
            // Arrange
            AtomicInteger pingsAtUpstream = new AtomicInteger();
            int relayPort = relayOver(echoUpstream(frame -> {
                if (frame.isPing()) {
                    pingsAtUpstream.incrementAndGet();
                }
            }));
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");
            List<String> pongs = new CopyOnWriteArrayList<>();
            socket.pongHandler(pong -> pongs.add(pong.toString(StandardCharsets.UTF_8)));
            CompletableFuture<String> echoed = new CompletableFuture<>();
            socket.textMessageHandler(echoed::complete);
            List<String> payloads = List.of("one", "two", "three");

            // Act — the text frame travels behind the pings and their answers, in both directions
            payloads.forEach(payload -> socket.writePing(Buffer.buffer(payload)));
            socket.writeTextMessage("after-the-pings");
            Awaits.connect(echoed, "the text frame behind the pings to come back");

            // Assert
            assertAll("the answers to three pings",
                    () -> assertEquals(payloads, List.copyOf(pongs), "one pong per ping, in order"),
                    () -> assertEquals(payloads.size(), pingsAtUpstream.get(),
                            "every ping still reached the upstream"));
        }

        @Test
        @DisplayName("an unsolicited pong still crosses the relay")
        void unsolicitedPongIsRelayed() throws Exception {
            // Arrange
            CompletableFuture<String> pongAtUpstream = new CompletableFuture<>();
            int relayPort = relayOver(echoUpstream(frame -> {
                if (frame.type() == WebSocketFrameType.PONG) {
                    pongAtUpstream.complete(frame.binaryData().toString(StandardCharsets.UTF_8));
                }
            }));
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");

            // Act
            socket.writePong(Buffer.buffer("heartbeat"));

            // Assert
            assertEquals("heartbeat", Awaits.connect(pongAtUpstream, "the unsolicited pong at the upstream"));
        }
    }

    @Nested
    @DisplayName("handshake — what belongs to one hop stays on it")
    class Handshake {

        @Test
        @DisplayName("a subprotocol the upstream selects is offered to it and returned to the client")
        void subprotocolIsNegotiatedThroughTheRelay() throws Exception {
            // Arrange
            int upstreamPort = listen(vertx.createHttpServer(
                    new HttpServerOptions().setWebSocketSubProtocols(List.of(SUBPROTOCOL)))
                    .webSocketHandler(ws -> ws.textMessageHandler(ws::writeTextMessage)));
            int relayPort = relayOver(upstreamPort);

            // Act
            WebSocket socket = Awaits.connect(
                    wsClient.connect(relayOptions(relayPort).addSubProtocol(SUBPROTOCOL)),
                    "the upgrade with a subprotocol");

            // Assert
            assertEquals(SUBPROTOCOL, socket.subProtocol());
        }

        @Test
        @DisplayName("a subprotocol the upstream does not select is not confirmed to the client")
        void unselectedSubprotocolIsNotConfirmed() throws Exception {
            // Arrange — this upstream knows no subprotocol and selects none
            int relayPort = relayOver(echoUpstream(_ -> {
            }));

            // Act
            ExecutionException refused = assertThrows(ExecutionException.class, () -> Awaits.connect(
                    wsClient.connect(relayOptions(relayPort).addSubProtocol(SUBPROTOCOL)),
                    "the upgrade with a subprotocol the upstream does not know"));

            // Assert
            UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class, refused.getCause());
            assertEquals(502, rejected.getStatus(), "the upstream confirmed no subprotocol, so no relay is opened");
        }

        @Test
        @DisplayName("a client that offers compression still relays, and the offer does not reach the upstream")
        void compressionOfferStaysOnTheClientHop() throws Exception {
            // Arrange — the upstream accepts permessage-deflate from whoever offers it
            AtomicReference<String> extensionsAtUpstream = new AtomicReference<>("unset");
            int upstreamPort = listen(vertx.createHttpServer(
                    new HttpServerOptions().setPerMessageWebSocketCompressionSupported(true))
                    .webSocketHandler(ws -> {
                        extensionsAtUpstream.set(ws.headers().get("Sec-WebSocket-Extensions"));
                        ws.textMessageHandler(ws::writeTextMessage);
                    }));
            int relayPort = relayOver(upstreamPort);
            WebSocketClient compressing = vertx.createWebSocketClient(
                    new WebSocketClientOptions().setTryUsePerMessageCompression(true));
            try {
                WebSocket socket = Awaits.connect(compressing.connect(relayOptions(relayPort)), "the upgrade");
                CompletableFuture<String> echoed = new CompletableFuture<>();
                socket.textMessageHandler(echoed::complete);

                // Act
                socket.writeTextMessage("compressible-compressible-compressible");

                // Assert
                assertAll("a relay whose client offered compression",
                        () -> assertEquals("compressible-compressible-compressible",
                                Awaits.connect(echoed, "the echo through the relay")),
                        () -> assertNull(extensionsAtUpstream.get(),
                                "the client's extension offer belongs to its own hop"));
            } finally {
                Awaits.teardown(compressing.close(), "the compressing client to close");
            }
        }

        @Test
        @DisplayName("an upstream that accepts the connection and never answers the handshake is a 504")
        void silentUpstreamIsATimeout() throws Exception {
            // Arrange
            int silentPort = listen(vertx.createNetServer().connectHandler(_ -> {
                // accepts, and never answers
            }));
            int relayPort = relayOver(silentPort, 500);

            // Act
            ExecutionException refused = assertThrows(ExecutionException.class,
                    () -> wsClient.connect(relayOptions(relayPort)).toCompletionStage().toCompletableFuture()
                            .get(10, TimeUnit.SECONDS));

            // Assert
            UpgradeRejectedException rejected = assertInstanceOf(UpgradeRejectedException.class, refused.getCause());
            assertEquals(504, rejected.getStatus());
        }
    }

    @Nested
    @DisplayName("close — a close frame ends the relay on both legs")
    class Close {

        @Test
        @DisplayName("a close frame of a running relay closes the client, though the upstream keeps its connection open")
        void upstreamCloseFrameOfARunningRelayClosesTheClient() throws Exception {
            // Arrange — the close frame follows well after the handshake, when the relay is wired
            int upstreamPort = listen(vertx.createNetServer().connectHandler(socket -> {
                acceptThenSend(socket, new byte[0]);
                vertx.setTimer(1_500, _ -> socket.write(Buffer.buffer(new byte[]{(byte) 0x88, 0x02, 0x03, (byte) 0xE9})));
            }));
            int relayPort = relayOver(upstreamPort);

            // Act
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");

            // Assert — within a few seconds, far below the Vert.x closing timeout of the upstream leg
            Awaits.until(socket::isClosed, "the client to be told the close", 5);
            assertEquals((short) 1001, socket.closeStatusCode(), "the client is told the close, with the upstream's code");
        }

        @Test
        @DisplayName("an upstream that sends a close frame and keeps its connection open closes the client")
        void upstreamCloseFrameClosesTheClient() throws Exception {
            // Arrange
            int upstreamPort = listen(vertx.createNetServer().connectHandler(
                    socket -> acceptThenSend(socket, new byte[]{(byte) 0x88, 0x02, 0x03, (byte) 0xE9})));
            int relayPort = relayOver(upstreamPort);

            // Act
            WebSocket socket = Awaits.connect(wsClient.connect(relayOptions(relayPort)), "the upgrade");

            // Assert — within a few seconds, far below the Vert.x closing timeout of the upstream leg
            Awaits.until(socket::isClosed, "the client to be told the close", 5);
            assertEquals((short) 1001, socket.closeStatusCode(), "the client is told the close, with the upstream's code");
        }
    }

    // ---------------------------------------------------------------- fixture

    /** An upstream that echoes text messages and shows every frame it receives to {@code onFrame}. */
    private int echoUpstream(Consumer<WebSocketFrame> onFrame) throws Exception {
        return listen(vertx.createHttpServer().webSocketHandler(ws -> ws.frameHandler(frame -> {
            onFrame.accept(frame);
            if (frame.isText() && frame.isFinal()) {
                ws.writeTextMessage(frame.textData());
            }
        })));
    }

    private int listen(HttpServer server) throws Exception {
        servers.add(Awaits.connect(server.listen(0, LoopbackHost.ADDRESS), "a test server to listen"));
        return server.actualPort();
    }

    private int listen(NetServer server) throws Exception {
        netServers.add(Awaits.connect(server.listen(0, LoopbackHost.ADDRESS), "a raw test server to listen"));
        return server.actualPort();
    }

    /** A relay-only front server over the upstream on {@code upstreamPort}; returns its port. */
    private int relayOver(int upstreamPort) throws Exception {
        return relayOver(upstreamPort, WebSocketRelayStage.UPSTREAM_HANDSHAKE_TIMEOUT_MILLIS);
    }

    private int relayOver(int upstreamPort, long handshakeTimeoutMillis) throws Exception {
        return relayOver(upstreamPort, handshakeTimeoutMillis, 300);
    }

    private int relayOver(int upstreamPort, long handshakeTimeoutMillis, int idleSeconds) throws Exception {
        Route route = Route.builder()
                .id("relay-contract")
                .protocol(Protocol.WEBSOCKET)
                .match(MatchConfig.builder().pathPrefix("/relay").build())
                .effectiveAuth(AuthConfig.builder().require(Require.NONE).build())
                .upstream(new ResolvedUpstream("http", LoopbackHost.ADDRESS, upstreamPort, ""))
                .effectiveWebSocketIdleTimeoutSeconds(idleSeconds)
                .build();
        WebSocketRelayStage stage = new WebSocketRelayStage(dialer,
                new UpstreamFailureMapper(new GatewayEventCounter()), new GatewayEventCounter(), RelayObserver.NO_OP,
                JudgedHeaders.of(List.of(route)), handshakeTimeoutMillis);
        Router router = Router.router(vertx);
        router.route().handler(ctx -> {
            ctx.request().pause();
            // A forward-all route: every request header the client sent is handed to the relay.
            Map<String, String> forwarded = new LinkedHashMap<>();
            ctx.request().headers().forEach(header -> forwarded.put(header.getKey(), header.getValue()));
            forwarded.remove("Host");
            stage.relay(ctx, Vertx.currentContext(), route, forwarded, Map.of(), "/", () -> {
            }, SessionRelayRegistry.untracked());
        });
        return listen(vertx.createHttpServer().requestHandler(router));
    }

    private static WebSocketConnectOptions relayOptions(int port) {
        return new WebSocketConnectOptions().setHost(LoopbackHost.ADDRESS).setPort(port).setURI("/relay");
    }

    private static List<Integer> sequence(int count) {
        List<Integer> sequence = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            sequence.add(index);
        }
        return sequence;
    }

    /** One masked ping frame carrying the largest control payload, under the all-zero mask. */
    private static byte[] maskedPing() {
        return maskedFrame(0x09, true, new byte[CONTROL_PAYLOAD]);
    }

    /** A client frame of at most 125 payload bytes under the all-zero mask, which leaves the payload as it is. */
    private static byte[] maskedFrame(int opcode, boolean isFinal, byte[] payload) {
        byte[] frame = new byte[6 + payload.length];
        frame[0] = (byte) ((isFinal ? 0x80 : 0x00) | opcode);
        frame[1] = (byte) (0x80 | payload.length);
        System.arraycopy(payload, 0, frame, 6, payload.length);
        return frame;
    }

    /**
     * A client binary frame of {@code payloadBytes} zero bytes (126 to 65,535) under the all-zero mask,
     * repeated to fill a buffer a flood writes from.
     */
    private static ByteBuffer maskedBinaryFrames(int payloadBytes, int frames) {
        int frameBytes = 8 + payloadBytes;
        ByteBuffer batch = ByteBuffer.allocate(frameBytes * frames);
        for (int index = 0; index < frames; index++) {
            batch.put(index * frameBytes, (byte) 0x82).put(index * frameBytes + 1, (byte) (0x80 | 126))
                    .putShort(index * frameBytes + 2, (short) payloadBytes);
        }
        return batch;
    }

    /** Answers a raw upstream's WebSocket handshake, then writes {@code afterHandshake} and keeps the socket open. */
    private static void acceptThenSend(NetSocket socket, byte[] afterHandshake) {
        Buffer request = Buffer.buffer();
        socket.handler(chunk -> {
            request.appendBuffer(chunk);
            String head = request.toString(StandardCharsets.ISO_8859_1);
            if (!head.contains("\r\n\r\n")) {
                return;
            }
            socket.handler(_ -> {
                // whatever the relay sends afterwards is left unread and unanswered
            });
            String key = head.lines().filter(line -> line.toLowerCase(Locale.ROOT).startsWith("sec-websocket-key:"))
                    .map(line -> line.substring(line.indexOf(':') + 1).trim()).findFirst().orElseThrow();
            socket.write(String.join("\r\n", "HTTP/1.1 101 Switching Protocols", "Upgrade: websocket",
                    "Connection: Upgrade", "Sec-WebSocket-Accept: " + acceptFor(key), "", ""));
            socket.write(Buffer.buffer(afterHandshake));
        });
    }

    private static String acceptFor(String key) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-1 is a mandatory JDK algorithm", missing);
        }
    }

    /** What an upstream recorded of one frame. */
    private record Recorded(WebSocketFrameType type, boolean isFinal, Buffer payload) {

        static Recorded of(WebSocketFrame frame) {
            return new Recorded(frame.type(), frame.isFinal(), frame.binaryData().copy());
        }
    }

    /** How a flood ended. */
    private record Flood(boolean heldBack, long bytesSent) {
    }

    /**
     * Writes {@link #STREAM_FRAMES} numbered binary frames to a WebSocket as fast as its write queue
     * takes them, and waits for the queue to drain in between.
     */
    private final class FramePump {

        private final WebSocket socket;
        private final AtomicInteger sent = new AtomicInteger();
        private final AtomicLong lastWriteNanos = new AtomicLong(System.nanoTime());

        FramePump(WebSocket socket) {
            this.socket = socket;
        }

        void start() {
            vertx.runOnContext(_ -> pump());
        }

        private void pump() {
            while (sent.get() < STREAM_FRAMES && !socket.writeQueueFull()) {
                Buffer payload = Buffer.buffer(STREAM_FRAME_BYTES).appendInt(sent.get())
                        .appendBytes(new byte[STREAM_FRAME_BYTES - Integer.BYTES]);
                socket.writeFrame(WebSocketFrame.binaryFrame(payload, true));
                sent.incrementAndGet();
                lastWriteNanos.set(System.nanoTime());
            }
            if (sent.get() < STREAM_FRAMES) {
                socket.drainHandler(_ -> pump());
            }
        }

        int sent() {
            return sent.get();
        }

        /** @return whether the pump stopped short of its last frame and wrote nothing for {@link #STALL_MILLIS} */
        boolean awaitHeldBack() {
            Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(50))
                    .until(() -> sent.get() >= STREAM_FRAMES || System.nanoTime() - lastWriteNanos.get()
                            >= TimeUnit.MILLISECONDS.toNanos(STALL_MILLIS));
            return sent.get() < STREAM_FRAMES;
        }
    }

    /** A WebSocket client on a plain socket: it upgrades by hand and then writes and reads raw bytes. */
    private static final class RawClient implements AutoCloseable {

        private final SocketChannel channel;

        private RawClient(SocketChannel channel) {
            this.channel = channel;
        }

        static RawClient upgrade(int port, List<String> extraHeaderLines) throws IOException {
            SocketChannel channel = SocketChannel.open(new InetSocketAddress(LoopbackHost.ADDRESS, port));
            StringBuilder request = new StringBuilder(String.join("\r\n", "GET /relay HTTP/1.1", "Host: relay.test",
                    "Upgrade: websocket", "Connection: Upgrade", "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==",
                    "Sec-WebSocket-Version: 13", ""));
            extraHeaderLines.forEach(line -> request.append(line).append("\r\n"));
            request.append("\r\n");
            channel.write(ByteBuffer.wrap(request.toString().getBytes(StandardCharsets.ISO_8859_1)));
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            InputStream in = channel.socket().getInputStream();
            while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                int next = in.read();
                if (next < 0) {
                    throw new IOException("the relay closed before answering the upgrade: " + head);
                }
                head.write(next);
            }
            if (!head.toString(StandardCharsets.ISO_8859_1).startsWith("HTTP/1.1 101")) {
                throw new IOException("the relay refused the upgrade: " + head);
            }
            return new RawClient(channel);
        }

        void write(byte[] bytes) throws IOException {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
        }

        /**
         * Writes {@code frame} over and over without ever reading, until the peer takes no byte for
         * {@link #STALL_MILLIS} or {@link #FLOOD_CEILING_BYTES} have been sent.
         */
        Flood floodWithoutReading(byte[] frame) throws IOException {
            return flood(repeated(frame));
        }

        /** A buffer of sixty-four copies of {@code frame}, positioned at its start. */
        static ByteBuffer repeated(byte[] frame) {
            byte[] batch = new byte[frame.length * 64];
            for (int offset = 0; offset < batch.length; offset += frame.length) {
                System.arraycopy(frame, 0, batch, offset, frame.length);
            }
            return ByteBuffer.wrap(batch);
        }

        /**
         * Writes {@code buffer} over and over from its position without ever reading, until the peer
         * takes no byte for {@link #STALL_MILLIS} or {@link #FLOOD_CEILING_BYTES} have been sent. The
         * buffer keeps its position, so a further call goes on inside the frame the last one stopped in.
         */
        Flood flood(ByteBuffer buffer) throws IOException {
            channel.configureBlocking(false);
            long sent = 0;
            long lastProgressNanos = System.nanoTime();
            // The selector waits for the socket to take bytes again; closing it frees the channel for
            // the blocking reads that follow.
            try (Selector writable = Selector.open()) {
                channel.register(writable, SelectionKey.OP_WRITE);
                while (sent < FLOOD_CEILING_BYTES) {
                    if (!buffer.hasRemaining()) {
                        buffer.rewind();
                    }
                    int written = channel.write(buffer);
                    if (written > 0) {
                        sent += written;
                        lastProgressNanos = System.nanoTime();
                    } else if (System.nanoTime() - lastProgressNanos >= TimeUnit.MILLISECONDS.toNanos(STALL_MILLIS)) {
                        return new Flood(true, sent);
                    } else {
                        writable.select(5);
                        writable.selectedKeys().clear();
                    }
                }
            }
            return new Flood(false, sent);
        }

        /**
         * Goes on writing {@code buffer} from its position without ever reading, for as long as the peer
         * takes bytes, until the peer has closed the connection. The buffer keeps its position from an
         * earlier {@link #flood}, so the stream of frames is never broken.
         *
         * @return the milliseconds until a write failed because the connection is gone, {@code -1} when
         *         it was still there after {@code ceilingMillis}
         */
        long millisUntilClosedWhileSending(ByteBuffer buffer, long ceilingMillis) {
            long startNanos = System.nanoTime();
            try (Selector writable = Selector.open()) {
                channel.configureBlocking(false);
                channel.register(writable, SelectionKey.OP_WRITE);
                while (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos) < ceilingMillis) {
                    if (!buffer.hasRemaining()) {
                        buffer.rewind();
                    }
                    if (channel.write(buffer) == 0) {
                        // Waits until the socket takes bytes again or reports the close.
                        writable.select(20);
                        writable.selectedKeys().clear();
                    }
                }
            } catch (IOException _) {
                return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            }
            return -1;
        }

        /**
         * Reads {@code frames} stream frames and checks each one: an unmasked final binary frame of
         * {@link #STREAM_FRAME_BYTES} payload bytes whose first four bytes hold its position in the
         * stream. Returns how many frames arrived whole and in order; it stops at the first frame that
         * is not the expected one, and at the end of the stream.
         */
        int readStreamFrames(int frames) throws IOException {
            channel.configureBlocking(true);
            channel.socket().setSoTimeout(30_000);
            InputStream in = channel.socket().getInputStream();
            int expectedHead = 0x8200_0000 | 126 << 16 | STREAM_FRAME_BYTES;
            for (int index = 0; index < frames; index++) {
                byte[] frame = in.readNBytes(STREAM_FRAME_WIRE_BYTES);
                if (frame.length < STREAM_FRAME_WIRE_BYTES) {
                    return index;
                }
                ByteBuffer wire = ByteBuffer.wrap(frame);
                if (wire.getInt() != expectedHead || wire.getInt() != index) {
                    return index;
                }
            }
            return frames;
        }

        @Override
        public void close() throws IOException {
            channel.close();
        }
    }
}
