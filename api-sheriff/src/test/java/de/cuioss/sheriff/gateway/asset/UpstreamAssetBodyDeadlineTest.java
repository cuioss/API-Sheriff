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
package de.cuioss.sheriff.gateway.asset;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import de.cuioss.sheriff.gateway.asset.UpstreamAssetSource.UpstreamFetcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/**
 * The read budget of the asset origin fetch covers the response <em>body</em> (QR-033): an origin
 * that sends its head and a part of the body and then stalls is given up at the budget, not when the
 * origin decides to go on.
 * <p>
 * The origin is a socket spoken to by hand, because the stall has to sit inside the body — after the
 * head and some body bytes have crossed — which is the one place the head-only delay of the sibling
 * {@link UpstreamAssetSourceHttpFetcherTest} does not reach.
 */
@DisplayName("UpstreamAssetSource.httpFetcher — the read budget covers the body")
class UpstreamAssetBodyDeadlineTest {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_BUDGET = Duration.ofMillis(300);
    /** Far longer than the budget and than {@link #GIVE_UP_CEILING}: a fetch that waits for it hangs. */
    private static final Duration STALL = Duration.ofSeconds(30);
    /** How long the case waits for the fetch to give up; many budgets, far less than the stall. */
    private static final Duration GIVE_UP_CEILING = Duration.ofSeconds(5);
    private static final int BODY_LENGTH = 100;
    private static final int SENT_BEFORE_STALL = 20;
    private static final long CAP = 4096;

    private ServerSocket origin;
    private ExecutorService originThreads;
    /** Released at the end of a case, so a stalled origin thread ends with it. */
    private final CountDownLatch released = new CountDownLatch(1);

    @BeforeEach
    void startOrigin() throws IOException {
        origin = new ServerSocket(0, 16, InetAddress.getLoopbackAddress());
        originThreads = Executors.newVirtualThreadPerTaskExecutor();
    }

    @AfterEach
    void stopOrigin() throws IOException {
        released.countDown();
        origin.close();
        originThreads.close();
    }

    /**
     * Serves one connection: the head announcing {@value #BODY_LENGTH} bytes, the first
     * {@value #SENT_BEFORE_STALL} of them, a pause of {@code pause}, then the rest.
     */
    private void serveOnce(Duration pause) {
        originThreads.submit(() -> {
            try (Socket connection = origin.accept()) {
                readRequestHead(connection.getInputStream());
                OutputStream out = connection.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + BODY_LENGTH + "\r\n\r\n"
                        + "x".repeat(SENT_BEFORE_STALL)).getBytes(StandardCharsets.US_ASCII));
                out.flush();
                if (!released.await(pause.toMillis(), TimeUnit.MILLISECONDS)) {
                    out.write("y".repeat(BODY_LENGTH - SENT_BEFORE_STALL).getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            }
            return null;
        });
    }

    private static void readRequestHead(InputStream in) throws IOException {
        int matched = 0;
        while (matched < 4) {
            int next = in.read();
            if (next < 0) {
                return;
            }
            boolean expected = matched % 2 == 0 ? next == '\r' : next == '\n';
            matched = expected ? matched + 1 : (next == '\r' ? 1 : 0);
        }
    }

    private URI target() {
        return URI.create("http://127.0.0.1:" + origin.getLocalPort() + "/assets/app.js");
    }

    @RepeatedTest(5)
    @DisplayName("an origin that stalls inside the body is given up at the read budget")
    void stalledBodyIsGivenUpAtTheBudget() throws Exception {
        // Arrange — head and 20 of 100 body bytes arrive at once, the rest not within the test
        serveOnce(STALL);
        UpstreamFetcher fetcher = UpstreamAssetSource.httpFetcher(CONNECT_TIMEOUT, READ_BUDGET, CAP);
        URI target = target();

        // Act — on a thread of its own, so a fetch that outlives the budget is observed, not waited for
        CompletableFuture<UpstreamFetcher.Fetched> fetch = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                fetch.complete(fetcher.fetch(target));
            } catch (IOException | RuntimeException failure) {
                fetch.completeExceptionally(failure);
            }
        });
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> fetch.get(GIVE_UP_CEILING.toMillis(), TimeUnit.MILLISECONDS),
                "the fetch must fail at its read budget instead of waiting out the origin's stall");

        // Assert
        assertInstanceOf(UpstreamAssetSource.UpstreamTimeoutException.class, failure.getCause(),
                "a body that stalls past the budget is a timeout");
    }

    @Test
    @DisplayName("control: a body that pauses within the read budget is delivered whole")
    void bodyPausingWithinTheBudgetIsDelivered() throws Exception {
        // Arrange — the same origin, pausing a fraction of a generous budget
        serveOnce(Duration.ofMillis(50));
        UpstreamFetcher fetcher = UpstreamAssetSource.httpFetcher(CONNECT_TIMEOUT, Duration.ofSeconds(10), CAP);

        // Act
        UpstreamFetcher.Fetched fetched = fetcher.fetch(target());

        // Assert
        assertAll("a slow but finishing origin",
                () -> assertEquals(200, fetched.status()),
                () -> assertEquals(BODY_LENGTH, fetched.body().length, "the whole body arrives"),
                () -> assertFalse(fetched.truncated()));
    }
}
