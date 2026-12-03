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
package de.cuioss.sheriff.gateway.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.LogRecord;
import java.util.stream.Collectors;

import de.cuioss.http.client.adapter.RetryConfig;
import de.cuioss.sheriff.gateway.auth.IssuerKeySetStatus.KeySetState;
import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.sheriff.gateway.testsupport.LoopbackHost;
import de.cuioss.sheriff.token.commons.events.SecurityEventCounter;
import de.cuioss.sheriff.token.commons.transport.HttpJwksLoaderConfig;
import de.cuioss.sheriff.token.commons.transport.JwksType;
import de.cuioss.sheriff.token.commons.transport.LoaderStatus;
import de.cuioss.sheriff.token.validation.jwks.JwksLoader;
import de.cuioss.sheriff.token.validation.jwks.JwksLoaderFactory;
import de.cuioss.sheriff.token.validation.jwks.http.HttpJwksLoader;
import de.cuioss.sheriff.token.validation.jwks.key.KeyInfo;
import de.cuioss.sheriff.token.validation.test.InMemoryKeyMaterialHandler;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import mockwebserver3.Dispatcher;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.RecordedRequest;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests for {@link RetryingJwksLoader}: the gateway-owned loader records whether a key set was
 * loaded, reports the current delegate's own status in every state, reads a loaded key set the
 * delegate no longer reports usable as failed, answers every status read without a network
 * request, retries a failed load on a bounded exponential backoff driven by its scheduler alone, and
 * schedules at most one refresh per window when a lookup names a key id it does not hold.
 * <p>
 * The HTTP legs run the real library loader against a local JWKS endpoint on
 * {@link LoopbackHost#ADDRESS}; no test double framework is involved. Except for the one leg that pins
 * the production timing, every loader runs its retries on a per-test scheduler, so no retry outlives
 * its test.
 */
@EnableTestLogger
@DisplayName("RetryingJwksLoader — gateway-owned, non-fetching per-issuer key-set state")
class RetryingJwksLoaderTest {

    private static final String ISSUER_NAME = "primary";
    private static final String ISSUER = "https://issuer.example";
    private static final String JWKS_PATH = "/jwks";
    private static final long AWAIT_SECONDS = 10;
    private static final Duration REFRESH_INTERVAL = Duration.ofSeconds(3600);
    /** A first-retry delay no test outlives: the retry is scheduled but never runs. */
    private static final Duration NEVER_WITHIN_TEST = Duration.ofHours(1);
    /** A first-retry delay short enough for a retry sequence to complete within a test. */
    private static final Duration FAST = Duration.ofMillis(50);
    /** The unknown-key-id window of the loaders this fixture builds. */
    private static final Duration WINDOW = Duration.ofSeconds(30);
    /** A grace period no test outlives: a replaced delegate stays retired for the whole test. */
    private static final Duration GRACE = Duration.ofSeconds(300);
    private static final String WARN_UNKNOWN_KEY_ID = "Token rejected for issuer '" + ISSUER_NAME + "'";
    /** The identifier of the WARN an unanticipated refresh failure records. */
    private static final String WARN_REFRESH_FAILED =
            ConfigLogMessages.WARN.JWKS_REFRESH_FAILED.resolveIdentifierString();

    private MockWebServer server;
    /** The key set the endpoint serves; a test replaces it to play a signing-key change. */
    private final AtomicReference<String> jwksBody =
            new AtomicReference<>(InMemoryKeyMaterialHandler.createDefaultJwks());
    /** When set, the endpoint holds every response until the latch opens. */
    private final AtomicReference<CountDownLatch> responseGate = new AtomicReference<>();
    /**
     * The wall clock every loader built by this fixture reads. It supplies only the last-loaded
     * instant the unknown-key-id WARN reports; a test steps it to show that neither the window nor
     * the grace deadline follows it.
     */
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
    /**
     * The monotonic nanosecond reading every loader built by this fixture reads; a test advances it to
     * cross a window or a grace deadline. It starts at an arbitrary value, because only the difference
     * between two readings carries meaning.
     */
    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);
    /**
     * The per-test scheduler the loaders built by this fixture retry on; the one production-timing
     * test uses the shared production scheduler instead. It is held as the concrete pool so a test
     * can read its queue, and it drops a task from that queue the moment the task is cancelled, so
     * what is still scheduled is a fact read off the scheduler.
     */
    private ScheduledThreadPoolExecutor scheduler;
    private final AtomicInteger failuresBeforeSuccess = new AtomicInteger();

    @BeforeEach
    void startSchedulerAndServer() throws IOException {
        scheduler = new ScheduledThreadPoolExecutor(1);
        scheduler.setRemoveOnCancelPolicy(true);
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                CountDownLatch gate = responseGate.get();
                if (gate != null) {
                    gate.await(AWAIT_SECONDS, TimeUnit.SECONDS);
                }
                if (failuresBeforeSuccess.getAndDecrement() > 0) {
                    return new MockResponse.Builder().code(503).build();
                }
                return new MockResponse.Builder().code(200)
                        .addHeader("Content-Type", "application/json")
                        .body(jwksBody.get())
                        .build();
            }
        });
        server.start(InetAddress.getByName(LoopbackHost.ADDRESS), 0);
    }

    @AfterEach
    void stopServerAndScheduler() {
        // Stop the scheduler first so no retry can dial the server while it is closing.
        scheduler.shutdownNow();
        server.close();
    }

    private HttpJwksLoaderConfig httpConfig() {
        return HttpJwksLoaderConfig.builder()
                .issuerIdentifier(ISSUER)
                .jwksUrl(server.url(JWKS_PATH).toString())
                .allowInsecureHttp(true)
                .allowLoopbackEgress(true)
                .refreshIntervalSeconds(3600)
                .retryConfig(RetryConfig.builder().maxAttempts(1).build())
                .build();
    }

    /** An HTTP loader whose first retry is scheduled far beyond the test. */
    private RetryingJwksLoader httpLoader() {
        return httpLoader(NEVER_WITHIN_TEST, REFRESH_INTERVAL);
    }

    private RetryingJwksLoader httpLoader(Duration initialRetryDelay, Duration refreshInterval) {
        return loader(() -> JwksLoaderFactory.createHttpLoader(httpConfig()), refreshInterval, initialRetryDelay);
    }

    private RetryingJwksLoader loader(Supplier<JwksLoader> delegateFactory) {
        return loader(delegateFactory, REFRESH_INTERVAL, NEVER_WITHIN_TEST);
    }

    private RetryingJwksLoader loader(Supplier<JwksLoader> delegateFactory, Duration refreshInterval,
            Duration initialRetryDelay) {
        return loader(delegateFactory, refreshInterval, initialRetryDelay, WINDOW, GRACE);
    }

    /** The full fixture loader: the test's own scheduler and the test's own two clocks. */
    private RetryingJwksLoader loader(Supplier<JwksLoader> delegateFactory, Duration refreshInterval,
            Duration initialRetryDelay, Duration unknownKeyIdWindow, Duration keyRotationGracePeriod) {
        InstantSource clock = now::get;
        return new RetryingJwksLoader(ISSUER_NAME, delegateFactory, refreshInterval, unknownKeyIdWindow,
                keyRotationGracePeriod, initialRetryDelay, scheduler, clock, nanos::get);
    }

    /** Advances the monotonic clock alone by {@code elapsed}: the window and the grace deadline move. */
    private void tick(Duration elapsed) {
        nanos.addAndGet(elapsed.toNanos());
    }

    /** Lets {@code elapsed} pass on both clocks, as real time does when the wall clock does not step. */
    private void elapse(Duration elapsed) {
        tick(elapsed);
        now.set(now.get().plus(elapsed));
    }

    /**
     * Blocks until every task the test scheduler would have run within {@code horizon} has run: the
     * scheduler is single-threaded and runs delayed tasks in deadline order, so a barrier due after
     * {@code horizon} completes only once every earlier-due task has completed or was cancelled.
     */
    private void drainScheduler(Duration horizon) throws Exception {
        scheduler.schedule(() -> null, horizon.toMillis(), TimeUnit.MILLISECONDS)
                .get(AWAIT_SECONDS, TimeUnit.SECONDS);
    }

    /** Polls until a log line at {@code level} contains {@code part}; the retry logs off-thread. */
    private static void awaitLog(TestLogLevel level, String part) throws TimeoutException {
        Awaits.until(() -> {
            try {
                LogAsserts.assertLogMessagePresentContaining(level, part);
                return true;
            } catch (AssertionError _) {
                return false;
            }
        }, level + " log containing '" + part + "'", Awaits.CONNECT_CEILING_SECONDS);
    }

    /** The formatted WARN records logged so far that contain {@code part}, read off the test log handler. */
    private static List<String> warningsContaining(String part) {
        return TestLoggerFactory.getTestHandler()
                .resolveLogMessagesContaining(TestLogLevel.WARN, part)
                .stream()
                .map(LogRecord::getMessage)
                .toList();
    }

    /** The formatted unknown-key-id WARN records logged so far. */
    private static List<String> unknownKeyIdWarnings() {
        return warningsContaining(WARN_UNKNOWN_KEY_ID);
    }

    private static LoaderStatus initialise(RetryingJwksLoader loader) throws Exception {
        return loader.initJWKSLoader(new SecurityEventCounter()).get(AWAIT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * CWE-117: the issuer name is a free-form configured string, and ApiSheriff-129 fires from boot while
     * an identity provider is not up. A loader named with a line feed whose first load fails logs that
     * record with the name escaped, and no record of the loader's own logger carries the raw line feed.
     */
    @Test
    @DisplayName("an issuer name carrying a line feed reaches the retry WARN escaped")
    void escapesALineFeedInTheIssuerNameOfTheRetryWarning() throws Exception {
        failuresBeforeSuccess.set(1);
        RetryingJwksLoader loader = new RetryingJwksLoader("primary\nApiSheriff-200 forged",
                () -> JwksLoaderFactory.createHttpLoader(httpConfig()), REFRESH_INTERVAL, WINDOW, GRACE,
                NEVER_WITHIN_TEST, scheduler, now::get, nanos::get);

        try {
            initialise(loader);
            String retryWarning = ConfigLogMessages.WARN.JWKS_KEY_SET_RETRY.resolveIdentifierString();
            awaitLog(TestLogLevel.WARN, retryWarning);

            List<String> retries = warningsContaining(retryWarning);
            List<String> captured = Arrays.stream(TestLogLevel.values())
                    .flatMap(level -> TestLoggerFactory.getTestHandler().resolveLogMessages(level).stream())
                    .filter(logged -> RetryingJwksLoader.class.getName().equals(logged.getLoggerName()))
                    .map(LogRecord::getMessage)
                    .toList();
            assertAll("the retry WARN names the issuer escaped",
                    () -> assertTrue(retries.stream().anyMatch(message ->
                            message.contains("primary\\u000AApiSheriff-200 forged")), () -> "got: " + retries),
                    () -> assertFalse(captured.isEmpty(), "the loader's own records were captured"),
                    () -> assertTrue(captured.stream().noneMatch(message -> message != null
                                    && message.indexOf('\n') >= 0),
                            () -> "no record of the loader may carry a raw line feed: " + captured));
        } finally {
            loader.close();
        }
    }

    @Nested
    @DisplayName("first load over HTTP")
    class HttpFirstLoad {

        @Test
        @DisplayName("no state is claimed before the first load completes")
        void notLoadedBeforeInit() {
            // Arrange
            RetryingJwksLoader loader = httpLoader();

            // Act + Assert
            assertEquals(KeySetState.NOT_LOADED, loader.keySetState());
            assertNotEquals(LoaderStatus.OK, loader.getLoaderStatus(), "no key set, no OK");
        }

        @Test
        @DisplayName("a successful first load yields LOADED and OK")
        void successfulFirstLoad() throws Exception {
            // Arrange
            RetryingJwksLoader loader = httpLoader();

            // Act
            LoaderStatus status = initialise(loader);

            // Assert
            assertEquals(LoaderStatus.OK, status);
            assertEquals(KeySetState.LOADED, loader.keySetState());
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            Optional<KeyInfo> key = loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID);
            assertTrue(key.isPresent(), "the loaded key set answers key lookups through the wrapper");
            assertEquals(JwksType.HTTP, loader.getJwksType());
        }

        @Test
        @DisplayName("the key ids are empty before the first load and the loaded set's ids after it")
        void keyIdsFollowTheLoadedKeySet() throws Exception {
            // Arrange
            RetryingJwksLoader loader = httpLoader();
            Set<String> beforeLoad = loader.getKeyIds();

            // Act
            initialise(loader);
            int requestsAfterInit = server.getRequestCount();
            Set<String> afterLoad = loader.getKeyIds();

            // Assert
            assertTrue(beforeLoad.isEmpty(), "no key set is loaded yet, so no key ids");
            assertEquals(Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID), afterLoad);
            assertThrows(UnsupportedOperationException.class, () -> afterLoad.add("invented"),
                    "the key ids are an immutable snapshot");
            assertEquals(requestsAfterInit, server.getRequestCount(), "reading the key ids issues no fetch");
            loader.close();
        }

        @Test
        @DisplayName("a failed first load reports no key ids")
        void failedFirstLoadHasNoKeyIds() throws Exception {
            // Arrange
            RetryingJwksLoader loader = loader(FailingLoader::new);

            // Act
            loader.initJWKSLoader(new SecurityEventCounter()).handle((status, failure) -> status)
                    .get(AWAIT_SECONDS, TimeUnit.SECONDS);

            // Assert
            assertTrue(loader.getKeyIds().isEmpty());
            loader.close();
        }

        @Test
        @DisplayName("a failed first load yields FAILED and never OK")
        void failedFirstLoad() throws Exception {
            // Arrange
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = httpLoader();

            // Act
            LoaderStatus status = initialise(loader);

            // Assert
            assertNotEquals(LoaderStatus.OK, status, "a failed load is never reported OK");
            assertEquals(KeySetState.FAILED, loader.keySetState());
            assertNotEquals(LoaderStatus.OK, loader.getLoaderStatus());
            assertTrue(loader.retryPending(), "a failed first load schedules a retry");
        }

        @Test
        @DisplayName("a successful first load schedules no retry")
        void successfulFirstLoadSchedulesNoRetry() throws Exception {
            // Arrange
            RetryingJwksLoader loader = httpLoader();

            // Act
            initialise(loader);

            // Assert
            assertFalse(loader.retryPending());
        }

        @Test
        @DisplayName("a repeated init starts no second load and reports the current status")
        void repeatedInitStartsNothing() throws Exception {
            // Arrange
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = httpLoader();
            initialise(loader);
            int requestsAfterInit = server.getRequestCount();

            // Act
            LoaderStatus second = initialise(loader);

            // Assert
            assertNotEquals(LoaderStatus.OK, second);
            assertEquals(requestsAfterInit, server.getRequestCount(), "a second init must not fetch");
        }

        @Test
        @DisplayName("status reads never issue a request")
        void statusReadsDoNotFetch() throws Exception {
            // Arrange
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = httpLoader();
            initialise(loader);
            int requestsAfterInit = server.getRequestCount();

            // Act — a burst of the reads readiness and the library's issuer cache perform
            for (int i = 0; i < 50; i++) {
                loader.keySetState();
                loader.getLoaderStatus();
            }

            // Assert
            assertEquals(requestsAfterInit, server.getRequestCount(), "a status read must never fetch");
        }

        @Test
        @DisplayName("close releases the delegate and describes the loader without its URL")
        void closeAndToString() throws Exception {
            // Arrange — the endpoint never succeeds, so a retry episode is live and a re-dial is
            // already scheduled: there is something for close() to release. The loader retries on
            // the test's own scheduler, which this test alone has used, whose queue the test can
            // read, and which drops a task from that queue the moment it is cancelled. What is still
            // scheduled is then a fact read off the scheduler, not something inferred from a re-dial
            // failing to arrive within a wait. The fixture stops that scheduler after the test
            // whatever an assertion did, so a re-dial left queued for an hour is discarded with it.
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = httpLoader();
            initialise(loader);
            assertEquals(1, scheduler.getQueue().size(), "precondition: the re-dial is on the scheduler");
            int requestsBeforeClose = server.getRequestCount();

            // Act
            loader.close();

            // Assert — the release is observable on the scheduler rather than only on the loader's
            // own flag: the one re-dial it held is gone, so no later fetch can come from it. A
            // close() that rendered a tidy toString while leaving the retry scheduled would still
            // have it queued, which is the half the old assertDoesNotThrow(loader::close) could
            // not distinguish.
            assertTrue(scheduler.getQueue().isEmpty(), "a closed loader leaves no re-dial scheduled");
            assertEquals(requestsBeforeClose, server.getRequestCount(), "closing issues no fetch of its own");
            String rendered = loader.toString();
            assertTrue(rendered.contains(ISSUER_NAME));
            assertFalse(rendered.contains(String.valueOf(server.getPort())), "the JWKS URL is never rendered");
        }
    }

    /**
     * The wrapper reports the current delegate's status rather than a status of its own: a delegate
     * that loaded a key set and later stops reporting {@link LoaderStatus#OK} — what token-sheriff
     * 0.9.9's {@code HttpJwksLoader} does once an opt-in {@code maxStaleness} bound is exceeded — is
     * reported as it is, and its key-set state reads {@link KeySetState#FAILED}.
     * <p>
     * Two legs drive the degradation. The hand-written {@link SwitchableStatusLoader} flips its status
     * directly. The real library loader is degraded through its own refresh cycle: it is built on a
     * {@link CapturingRefreshScheduler} that records the periodic refresh task instead of running it, so
     * the test runs exactly one cycle on its own thread against an endpoint that has started failing,
     * after a {@code maxStaleness} of one millisecond has demonstrably passed on the wall clock the
     * library reads. Neither leg depends on a refresh interval elapsing.
     */
    @Nested
    @DisplayName("truthful status of a degraded delegate")
    class TruthfulStatus {

        /** The library's staleness bound for the real-loader leg: exceeded one millisecond after the load. */
        private static final Duration MAX_STALENESS = Duration.ofMillis(1);

        private final CapturingRefreshScheduler refreshScheduler = new CapturingRefreshScheduler();

        @AfterEach
        void stopRefreshScheduler() {
            refreshScheduler.shutdownNow();
        }

        /**
         * An HTTP loader config whose background refresh is captured by {@link #refreshScheduler}.
         *
         * @param maxStaleness the library's staleness bound, {@code null} for none
         */
        private HttpJwksLoaderConfig capturedRefreshConfig(@Nullable Duration maxStaleness) {
            HttpJwksLoaderConfig.HttpJwksLoaderConfigBuilder builder = HttpJwksLoaderConfig.builder()
                    .issuerIdentifier(ISSUER)
                    .jwksUrl(server.url(JWKS_PATH).toString())
                    .allowInsecureHttp(true)
                    .allowLoopbackEgress(true)
                    .refreshIntervalSeconds(3600)
                    .retryConfig(RetryConfig.builder().maxAttempts(1).build())
                    .scheduledExecutorService(refreshScheduler);
            if (maxStaleness != null) {
                builder.maxStaleness(maxStaleness);
            }
            return builder.build();
        }

        /** A wrapper over real library loaders built from {@code config}, each recorded in {@code built}. */
        private RetryingJwksLoader recordingLoader(Supplier<HttpJwksLoaderConfig> config,
                List<HttpJwksLoader> built) {
            return loader(() -> {
                HttpJwksLoader delegate = new HttpJwksLoader(config.get());
                built.add(delegate);
                return delegate;
            });
        }

        @Test
        @DisplayName("before the first load the wrapper reports the delegate's own status and reads NOT_LOADED")
        void notYetLoadedReportsTheDelegateStatus() {
            // Arrange
            List<HttpJwksLoader> built = new CopyOnWriteArrayList<>();
            RetryingJwksLoader loader = recordingLoader(RetryingJwksLoaderTest.this::httpConfig, built);

            // Act
            LoaderStatus status = loader.getLoaderStatus();

            // Assert
            assertEquals(built.getFirst().getLoaderStatus(), status, "the delegate's status, as it is");
            assertEquals(LoaderStatus.UNDEFINED, status, "a library loader not yet initialised is UNDEFINED");
            assertEquals(KeySetState.NOT_LOADED, loader.keySetState());
            loader.close();
        }

        @Test
        @DisplayName("while the first fetch is in flight the wrapper reports LOADING and reads NOT_LOADED")
        void loadingReportsTheDelegateStatus() throws Exception {
            // Arrange — the endpoint holds the first fetch until the test opens it
            List<HttpJwksLoader> built = new CopyOnWriteArrayList<>();
            RetryingJwksLoader loader = recordingLoader(RetryingJwksLoaderTest.this::httpConfig, built);
            CountDownLatch gate = new CountDownLatch(1);
            responseGate.set(gate);
            CompletableFuture<LoaderStatus> firstLoad;
            LoaderStatus whileLoading;
            KeySetState stateWhileLoading;
            try {
                // Act
                firstLoad = loader.initJWKSLoader(new SecurityEventCounter());
                Awaits.until(() -> built.getFirst().getLoaderStatus() == LoaderStatus.LOADING,
                        "the library loader to start its first fetch", Awaits.CONNECT_CEILING_SECONDS);
                whileLoading = loader.getLoaderStatus();
                stateWhileLoading = loader.keySetState();
            } finally {
                gate.countDown();
            }

            // Assert
            assertEquals(LoaderStatus.LOADING, whileLoading, "the delegate's LOADING, not a status of the wrapper's");
            assertEquals(KeySetState.NOT_LOADED, stateWhileLoading, "no load attempt has completed yet");
            assertEquals(LoaderStatus.OK, firstLoad.get(AWAIT_SECONDS, TimeUnit.SECONDS));
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            assertEquals(KeySetState.LOADED, loader.keySetState());
            loader.close();
        }

        @Test
        @DisplayName("a failed first load the library recovers by its own refresh reports OK, and reads FAILED until the wrapper's retry")
        void firstLoadRecoveredByTheLibraryRefreshReportsOk() throws Exception {
            // Arrange — the first fetch fails; the wrapper's retry is scheduled beyond the test
            failuresBeforeSuccess.set(1);
            List<HttpJwksLoader> built = new CopyOnWriteArrayList<>();
            RetryingJwksLoader loader = recordingLoader(() -> capturedRefreshConfig(null), built);
            assertNotEquals(LoaderStatus.OK, initialise(loader), "precondition: the first load failed");
            assertEquals(KeySetState.FAILED, loader.keySetState(), "precondition: the attempt is recorded failed");

            // Act — the library's own background refresh runs once and installs the keys
            refreshScheduler.runCapturedRefresh();

            // Assert — the issuer cache, which reads the status, re-admits the issuer at once; readiness,
            // which reads the recorded attempt, waits for the wrapper's own retry, which then records the
            // recovery instead of replacing the delegate
            assertEquals(LoaderStatus.OK, built.getFirst().getLoaderStatus(), "precondition: the library recovered");
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus(), "the recovered delegate's OK is reported as it is");
            assertEquals(KeySetState.FAILED, loader.keySetState(), "the recorded outcome is the last completed attempt");
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the recovered delegate answers from the keys it installed");
            assertTrue(loader.retryPending(), "the wrapper's retry sequence is still live");
            loader.close();
        }

        @Test
        @DisplayName("a retry that finds a failed first load recovered by the library's own refresh keeps that "
                + "delegate and ends the retry sequence")
        void retryKeepsADelegateTheLibraryRecovered() throws Exception {
            // Arrange — the first fetch fails and the wrapper's fast retry is scheduled. The test holds
            // the scheduler's one thread, so the retry cannot run before the library's own background
            // refresh has recovered the delegate
            failuresBeforeSuccess.set(1);
            List<HttpJwksLoader> built = new CopyOnWriteArrayList<>();
            RetryingJwksLoader loader = loader(() -> {
                HttpJwksLoader delegate = new HttpJwksLoader(capturedRefreshConfig(null));
                built.add(delegate);
                return delegate;
            }, REFRESH_INTERVAL, FAST);
            CountDownLatch release = new CountDownLatch(1);
            scheduler.submit(() -> release.await(AWAIT_SECONDS, TimeUnit.SECONDS));
            try {
                assertNotEquals(LoaderStatus.OK, initialise(loader), "precondition: the first load failed");
                assertTrue(loader.retryPending(), "precondition: the wrapper's retry is scheduled");
                refreshScheduler.runCapturedRefresh();
                assertEquals(LoaderStatus.OK, built.getFirst().getLoaderStatus(),
                        "precondition: the library recovered the delegate by its own refresh");
            } finally {
                release.countDown();
            }

            // Act — the wrapper's retry runs against the recovered delegate
            Awaits.until(() -> !loader.retryPending(), "the wrapper's retry to run", Awaits.CONNECT_CEILING_SECONDS);
            drainScheduler(FAST.multipliedBy(4));

            // Assert — the recovered delegate is kept: replacing it would close a delegate holding usable
            // keys and report a fresh one's LOADING, so the issuer cache would refuse a healthy issuer
            // for the length of a fetch, and for longer whenever that fetch failed
            assertEquals(1, built.size(), "the retry builds no fresh delegate over a recovered one");
            assertEquals(LoaderStatus.OK, built.getFirst().getLoaderStatus(), "the recovered delegate is not closed");
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            assertEquals(KeySetState.LOADED, loader.keySetState(),
                    "the recovery is recorded, so readiness counts the issuer loaded");
            assertFalse(loader.retryPending(), "the retry sequence ends at the recovered key set");
            assertEquals(2, server.getRequestCount(),
                    "the failed first load and the library's own refresh; the retry fetched nothing");
            awaitLog(TestLogLevel.INFO, "JWKS key set for issuer '" + ISSUER_NAME + "' loaded after 0 retry attempt(s)");
            loader.close();
        }

        @Test
        @DisplayName("while a retry's fresh delegate loads the wrapper reports that delegate's status, not OK")
        void retryDelegateLoadingReportsItsOwnStatus() throws Exception {
            // Arrange — the first fetch fails, and the fast retry's fetch is held at the endpoint. The
            // gate is installed when the retry builds its fresh delegate, before that delegate fetches,
            // so a test thread paused past the retry delay cannot let the retry load ungated
            failuresBeforeSuccess.set(1);
            List<HttpJwksLoader> built = new CopyOnWriteArrayList<>();
            CountDownLatch gate = new CountDownLatch(1);
            RetryingJwksLoader loader = loader(() -> {
                if (!built.isEmpty()) {
                    responseGate.set(gate);
                }
                HttpJwksLoader delegate = new HttpJwksLoader(httpConfig());
                built.add(delegate);
                return delegate;
            }, REFRESH_INTERVAL, FAST);
            LoaderStatus whileRetrying;
            KeySetState stateWhileRetrying;
            try {
                initialise(loader);

                // Act
                Awaits.until(() -> built.size() == 2 && built.get(1).getLoaderStatus() == LoaderStatus.LOADING,
                        "the retry's fresh delegate to start its fetch", Awaits.CONNECT_CEILING_SECONDS);
                whileRetrying = loader.getLoaderStatus();
                stateWhileRetrying = loader.keySetState();
            } finally {
                gate.countDown();
            }
            Awaits.until(() -> loader.keySetState() == KeySetState.LOADED, "the retry to load the key set",
                    Awaits.CONNECT_CEILING_SECONDS);

            // Assert
            assertEquals(LoaderStatus.LOADING, whileRetrying, "the fresh delegate's own status");
            assertEquals(KeySetState.FAILED, stateWhileRetrying, "the last completed attempt failed");
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus(), "the retried delegate's OK once it loaded");
            loader.close();
        }

        @Test
        @DisplayName("a closed wrapper reports the closed delegate's status, never a sticky OK")
        void closedReportsTheDelegateStatus() throws Exception {
            // Arrange
            List<HttpJwksLoader> built = new CopyOnWriteArrayList<>();
            RetryingJwksLoader loader = recordingLoader(RetryingJwksLoaderTest.this::httpConfig, built);
            initialise(loader);
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus(), "precondition: the key set is loaded");

            // Act
            loader.close();

            // Assert
            assertEquals(built.getFirst().getLoaderStatus(), loader.getLoaderStatus(), "the delegate's status, as it is");
            assertEquals(LoaderStatus.UNDEFINED, loader.getLoaderStatus(), "a closed library loader is UNDEFINED");
            assertEquals(KeySetState.FAILED, loader.keySetState(),
                    "a closed delegate holds no usable key set, so readiness counts it not loaded");
        }

        @Test
        @DisplayName("a loaded delegate that stops reporting OK is reported as it is, and reads FAILED")
        void degradedHandWrittenDelegateIsReportedTruthfully() throws Exception {
            // Arrange
            SwitchableStatusLoader delegate = new SwitchableStatusLoader();
            RetryingJwksLoader loader = loader(() -> delegate);
            initialise(loader);
            assertEquals(KeySetState.LOADED, loader.keySetState(), "precondition: the key set is loaded");

            // Act
            delegate.status.set(LoaderStatus.UNDEFINED);

            // Assert
            assertEquals(LoaderStatus.UNDEFINED, loader.getLoaderStatus(),
                    "the wrapper reports the delegate's current status, not a sticky OK");
            assertEquals(KeySetState.FAILED, loader.keySetState(),
                    "a loaded key set the delegate no longer reports usable reads as failed");
            loader.close();
        }

        @Test
        @DisplayName("the real library loader degraded past its staleness bound is reported as it is, and reads FAILED")
        void stalenessDegradedLibraryLoaderIsReportedTruthfully() throws Exception {
            // Arrange — serve the key set for the first load, then fail every later fetch
            List<HttpJwksLoader> built = new CopyOnWriteArrayList<>();
            RetryingJwksLoader loader = recordingLoader(() -> capturedRefreshConfig(MAX_STALENESS), built);
            initialise(loader);
            assertEquals(KeySetState.LOADED, loader.keySetState(), "precondition: the key set is loaded");
            Instant loadedAt = Instant.now();
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            Awaits.until(() -> Duration.between(loadedAt, Instant.now()).compareTo(MAX_STALENESS) > 0,
                    "the staleness bound to pass on the wall clock", Awaits.CONNECT_CEILING_SECONDS);

            // Act — one refresh cycle of the library loader, run on this thread
            refreshScheduler.runCapturedRefresh();

            // Assert
            HttpJwksLoader library = built.getLast();
            assertEquals(LoaderStatus.UNDEFINED, library.getLoaderStatus(),
                    "precondition: the library degraded its own status past the bound");
            assertEquals(LoaderStatus.UNDEFINED, loader.getLoaderStatus(),
                    "the wrapper reports the library's degraded status, not a sticky OK");
            assertEquals(KeySetState.FAILED, loader.keySetState(),
                    "a stale-degraded issuer reads as failed, so readiness counts it not loaded");
            loader.close();
        }

        @Test
        @DisplayName("a stale-degraded delegate still answers key lookups and key ids from the keys it holds")
        void stalenessDegradedDelegateStillAnswersFromItsHeldKeys() throws Exception {
            // Arrange — degrade the real library loader past its bound, as above
            RetryingJwksLoader loader = loader(() -> new HttpJwksLoader(capturedRefreshConfig(MAX_STALENESS)));
            initialise(loader);
            Instant loadedAt = Instant.now();
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            Awaits.until(() -> Duration.between(loadedAt, Instant.now()).compareTo(MAX_STALENESS) > 0,
                    "the staleness bound to pass on the wall clock", Awaits.CONNECT_CEILING_SECONDS);
            refreshScheduler.runCapturedRefresh();
            assertEquals(LoaderStatus.UNDEFINED, loader.getLoaderStatus(), "precondition: the delegate is degraded");
            int requestsBefore = server.getRequestCount();

            // Act
            Optional<KeyInfo> key = loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID);
            Set<String> keyIds = loader.getKeyIds();

            // Assert — the wrapper does not reject on its own: refusing a degraded issuer's tokens is the
            // library issuer cache's job, which reads the status reported above
            assertTrue(key.isPresent(), "the held key still resolves through the wrapper");
            assertEquals(Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID), keyIds, "the held key ids are reported");
            assertEquals(requestsBefore, server.getRequestCount(), "a lookup of a held key issues no fetch");
            loader.close();
        }
    }

    @Nested
    @DisplayName("first load from a file")
    class FileFirstLoad {

        @TempDir
        Path directory;

        @Test
        @DisplayName("a file source loads and reports LOADED")
        void fileSourceLoads() throws Exception {
            // Arrange
            Path jwks = Files.writeString(directory.resolve("jwks.json"), InMemoryKeyMaterialHandler.createDefaultJwks());
            RetryingJwksLoader loader = loader(() -> JwksLoaderFactory.createFileLoader(jwks.toString()));

            // Act
            LoaderStatus status = initialise(loader);

            // Assert
            assertEquals(LoaderStatus.OK, status);
            assertEquals(KeySetState.LOADED, loader.keySetState());
            assertEquals(JwksType.FILE, loader.getJwksType());
            assertDoesNotThrow(loader::close, "a file loader holds nothing to close");
        }
    }

    @Nested
    @DisplayName("outcome recording")
    class OutcomeRecording {

        @Test
        @DisplayName("a load that completes exceptionally is recorded as FAILED and reported as ERROR")
        void exceptionalLoadIsFailed() throws Exception {
            // Arrange
            RetryingJwksLoader loader = loader(FailingLoader::new);

            // Act
            LoaderStatus status = initialise(loader);

            // Assert
            assertEquals(LoaderStatus.ERROR, status);
            assertEquals(KeySetState.FAILED, loader.keySetState());
        }

        @Test
        @DisplayName("an outcome reported for a delegate that is no longer current is ignored")
        void staleOutcomeIsIgnored() {
            // Arrange
            RetryingJwksLoader loader = loader(FailingLoader::new);

            // Act
            loader.recordOutcome(new FailingLoader(), LoaderStatus.OK);

            // Assert
            assertEquals(KeySetState.NOT_LOADED, loader.keySetState(),
                    "a foreign delegate's success must not mark the current one loaded");
        }

        /**
         * The last-loaded instant the unknown-key-id WARN reports is the instant the wrapper recorded the
         * loaded outcome, read from its own clock: the library reports no instant of its own load. For a
         * failed first load the library recovered by its own background refresh, that is the instant of
         * the retry that found the delegate recovered — not the instant of the failed first load, and not
         * the earlier instant at which the library fetched the keys.
         */
        @Test
        @DisplayName("the last-loaded instant is the one the wrapper observed: a retry finding the library "
                + "recovered stamps its own instant")
        void lastLoadedIsTheInstantTheRetryObservedTheRecovery() throws Exception {
            // Arrange — the first load fails; the test holds the scheduler's one thread, so the fast retry
            // runs only after the delegate has recovered and the wall clock has moved on. A zero window
            // keeps the unknown-key-id WARN and schedules no refresh.
            RecoveringLoader delegate = new RecoveringLoader();
            RetryingJwksLoader loader = loader(() -> delegate, REFRESH_INTERVAL, FAST, Duration.ZERO, GRACE);
            Instant firstLoadAt = now.get();
            Instant retryAt = firstLoadAt.plusSeconds(30);
            CountDownLatch release = new CountDownLatch(1);
            scheduler.submit(() -> release.await(AWAIT_SECONDS, TimeUnit.SECONDS));
            try {
                assertEquals(LoaderStatus.ERROR, initialise(loader), "precondition: the first load failed");
                assertTrue(loader.retryPending(), "precondition: the wrapper's retry is scheduled");
                delegate.status.set(LoaderStatus.OK);
                now.set(retryAt);
            } finally {
                release.countDown();
            }
            Awaits.until(() -> loader.keySetState() == KeySetState.LOADED, "the retry to record the recovery",
                    Awaits.CONNECT_CEILING_SECONDS);

            // Act
            loader.getKeyInfo("invented");

            // Assert
            List<String> warnings = unknownKeyIdWarnings();
            assertEquals(1, warnings.size(), () -> "one WARN for the claimed window, got " + warnings);
            assertTrue(warnings.getFirst().contains("itself at " + retryAt + ";"),
                    "the stamp is the instant the retry observed the recovery: " + warnings.getFirst());
            assertFalse(warnings.getFirst().contains(firstLoadAt.toString()),
                    "the failed first load stamps nothing: " + warnings.getFirst());
            loader.close();
        }
    }

    @Nested
    @DisplayName("fast retry of a failed load")
    class FastRetry {

        @Test
        @DisplayName("a failed first load is retried until the key set loads, then reports OK")
        void failedLoadIsRetriedUntilLoaded() throws Exception {
            // Arrange — the endpoint fails twice, then serves the key set
            failuresBeforeSuccess.set(2);
            RetryingJwksLoader loader = httpLoader(FAST, REFRESH_INTERVAL);

            // Act
            LoaderStatus first = initialise(loader);
            Awaits.until(() -> loader.keySetState() == KeySetState.LOADED, "key set loaded by retry",
                    Awaits.CONNECT_CEILING_SECONDS);

            // Assert
            assertNotEquals(LoaderStatus.OK, first, "the first load failed");
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus(), "a key set loaded by a retry reports OK");
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the retried delegate answers key lookups through the wrapper");
            assertEquals(3, server.getRequestCount(), "one fetch per attempt: the first load and two retries");
            assertFalse(loader.retryPending(), "retries stop at the first loaded key set");
            awaitLog(TestLogLevel.WARN, "JWKS key set for issuer '" + ISSUER_NAME + "' not loaded — retrying in 50 ms");
            awaitLog(TestLogLevel.WARN, "JWKS key set for issuer '" + ISSUER_NAME + "' not loaded — retrying in 100 ms");
            awaitLog(TestLogLevel.INFO, "JWKS key set for issuer '" + ISSUER_NAME + "' loaded after 2 retry attempt(s)");
            loader.close();
        }

        @Test
        @DisplayName("a retry whose delegate cannot be built counts as a failed attempt and the sequence continues")
        void refusedRebuildIsAFailedAttempt() throws Exception {
            // Arrange — the endpoint fails the first load; the first retry's rebuild is refused with
            // the gateway's own config-assembly failure; the second retry builds and loads
            failuresBeforeSuccess.set(1);
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> {
                if (builds.incrementAndGet() == 2) {
                    throw new GatewayException(EventType.CONFIG_INVALID, "simulated tls_profile resolution failure");
                }
                return JwksLoaderFactory.createHttpLoader(httpConfig());
            }, REFRESH_INTERVAL, FAST);

            // Act
            initialise(loader);
            Awaits.until(() -> loader.keySetState() == KeySetState.LOADED, "key set loaded by the second retry",
                    Awaits.CONNECT_CEILING_SECONDS);

            // Assert
            assertEquals(3, builds.get(), "the first delegate, the refused rebuild and the successful one");
            assertEquals(2, server.getRequestCount(), "the refused rebuild issued no fetch");
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            awaitLog(TestLogLevel.WARN, "JWKS key set for issuer '" + ISSUER_NAME + "' not loaded — retrying in 100 ms");
            loader.close();
        }

        /**
         * A loader whose first load fails at the endpoint and whose first retry then fails at
         * {@code escape}, with a failure the loader does not anticipate; every other build yields an
         * ordinary HTTP delegate, and the endpoint serves the key set from the second fetch on.
         *
         * @param builds        counts every delegate the loader asks for
         * @param beforeFailing runs on the scheduler thread immediately before the failure is raised,
         *                      with the loader under test
         */
        private RetryingJwksLoader escapingLoader(RetryEscape escape, AtomicInteger builds,
                Consumer<RetryingJwksLoader> beforeFailing) {
            failuresBeforeSuccess.set(1);
            AtomicReference<RetryingJwksLoader> self = new AtomicReference<>();
            Runnable failing = () -> beforeFailing.accept(self.get());
            RetryingJwksLoader loader = loader(() -> switch (builds.incrementAndGet()) {
                case 1 -> escape == RetryEscape.REPLACED_DELEGATE_CLOSE_THROWS
                        ? closeFailingDelegate(failing)
                        : JwksLoaderFactory.createHttpLoader(httpConfig());
                case 2 -> firstRetryDelegate(escape, failing);
                default -> JwksLoaderFactory.createHttpLoader(httpConfig());
            }, REFRESH_INTERVAL, FAST);
            self.set(loader);
            return loader;
        }

        /** The delegate the first retry asks for, failing as {@code escape} prescribes. */
        private @Nullable JwksLoader firstRetryDelegate(RetryEscape escape, Runnable failing) {
            return switch (escape) {
                case FACTORY_YIELDS_NULL -> {
                    failing.run();
                    yield null;
                }
                case FACTORY_THROWS_UNCHECKED -> {
                    failing.run();
                    throw new UnsupportedOperationException("simulated unanticipated factory failure");
                }
                case FACTORY_THROWS_ERROR -> {
                    failing.run();
                    throw new LinkageError("simulated unanticipated factory error");
                }
                case REPLACED_DELEGATE_CLOSE_THROWS -> JwksLoaderFactory.createHttpLoader(httpConfig());
                case LOAD_START_THROWS -> new TrackedLoader(httpConfig()) {
                    @Override
                    public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
                        failing.run();
                        throw new UnsupportedOperationException("simulated failure to start the load");
                    }
                };
            };
        }

        /** A first delegate whose close, which the first retry performs, fails unanticipated. */
        private JwksLoader closeFailingDelegate(Runnable failing) {
            return new TrackedLoader(httpConfig()) {
                @Override
                public void close() {
                    super.close();
                    failing.run();
                    throw new UnsupportedOperationException("simulated failure to close the replaced delegate");
                }
            };
        }

        @ParameterizedTest
        @EnumSource(RetryEscape.class)
        @DisplayName("a retry that fails in a way nobody anticipated is followed by exactly one further retry")
        void unanticipatedRetryFailureContinuesTheSequence(RetryEscape escape) throws Exception {
            // Arrange — the endpoint fails the first load, the first retry fails at the escape point,
            // and the second retry builds an ordinary delegate that loads
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = escapingLoader(escape, builds, _ -> {
                // the loader stays open
            });

            // Act
            initialise(loader);
            Awaits.until(() -> loader.keySetState() == KeySetState.LOADED, "key set loaded by the second retry",
                    Awaits.CONNECT_CEILING_SECONDS);
            drainScheduler(FAST.multipliedBy(4));

            // Assert — the failed retry left one continuation behind, and only one: a second one would
            // have built a fourth delegate and logged a second 100 ms WARN
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the second retry's delegate answers key lookups through the wrapper");
            assertEquals(3, builds.get(), "the first delegate, the failed retry's and the second retry's");
            assertEquals(2, server.getRequestCount(), "the first load and the second retry; the failed one fetched nothing");
            assertEquals(1, warningsContaining("retrying in 100 ms").size(),
                    "exactly one continuation is scheduled from the failed retry");
            assertFalse(loader.retryPending(), "retries stop at the first loaded key set");
            loader.close();
        }

        @ParameterizedTest
        @EnumSource(RetryEscape.class)
        @DisplayName("a retry that fails in a way nobody anticipated after the loader was closed schedules nothing")
        void unanticipatedRetryFailureAfterCloseSchedulesNothing(RetryEscape escape) throws Exception {
            // Arrange — the loader is closed on the scheduler thread immediately before the failure is
            // raised: a close() racing the retry
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = escapingLoader(escape, builds, RetryingJwksLoader::close);

            // Act — the barrier is due long after the first retry, so the retry has run when it returns
            initialise(loader);
            drainScheduler(FAST.multipliedBy(6));

            // Assert
            assertEquals(2, builds.get(), "the first delegate and the failed retry's; nothing after the close");
            assertTrue(warningsContaining("retrying in 100 ms").isEmpty(), "a closed loader schedules no next attempt");
            assertTrue(scheduler.getQueue().isEmpty(), "nothing is left on the scheduler");
            assertFalse(loader.retryPending());
            assertEquals(1, server.getRequestCount(), "only the first load fetched");
        }

        @Test
        @DisplayName("with the production timing the key set arrives within seconds, far below the refresh interval")
        void productionTimingRecoversFarBelowRefreshInterval() throws Exception {
            // Arrange — the shared scheduler and the production first-retry delay of one second
            failuresBeforeSuccess.set(1);
            try (RetryingJwksLoader loader = new RetryingJwksLoader(ISSUER_NAME,
                         () -> JwksLoaderFactory.createHttpLoader(httpConfig()), REFRESH_INTERVAL, WINDOW, GRACE)) {
                long start = System.nanoTime();

                // Act
                initialise(loader);
                Awaits.until(() -> loader.keySetState() == KeySetState.LOADED, "key set loaded by retry",
                        Awaits.CONNECT_CEILING_SECONDS);

                // Assert — recovered after the one-second first retry, not after the 3600 s refresh interval
                Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
                assertTrue(elapsed.compareTo(Duration.ofSeconds(AWAIT_SECONDS)) < 0,
                        () -> "recovery took " + elapsed + ", the refresh interval is " + REFRESH_INTERVAL);
                assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            }
        }

        @Test
        @DisplayName("reads during an outage never fetch: only the scheduler does")
        void readsDuringOutageIssueNoFetch() throws Exception {
            // Arrange — the retry is scheduled but cannot fire within the test
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = httpLoader();
            initialise(loader);
            int requestsAfterInit = server.getRequestCount();

            // Act — a burst of the reads request threads, the issuer cache and readiness perform
            for (int i = 0; i < 100; i++) {
                loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID);
                loader.getLoaderStatus();
                loader.keySetState();
            }

            // Assert
            assertEquals(requestsAfterInit, server.getRequestCount(), "request traffic must never trigger a fetch");
            assertTrue(loader.retryPending(), "the one scheduled retry is still the only pending attempt");
        }

        @Test
        @DisplayName("close cancels a pending retry, so it never fetches again")
        void closeCancelsPendingRetry() throws Exception {
            // Arrange
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = httpLoader(FAST, REFRESH_INTERVAL);
            initialise(loader);
            assertTrue(loader.retryPending(), "precondition: a retry is scheduled");
            int requestsAfterInit = server.getRequestCount();

            // Act
            loader.close();
            drainScheduler(FAST.multipliedBy(4));

            // Assert — the cancelled retry was due long before the barrier and never ran
            assertFalse(loader.retryPending());
            assertEquals(requestsAfterInit, server.getRequestCount(), "a closed loader never fetches");
        }

        @Test
        @DisplayName("the retry delay never exceeds the issuer's refresh interval")
        void retryDelayIsBoundedByRefreshInterval() throws Exception {
            // Arrange — a refresh interval shorter than the second backoff step
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = httpLoader(FAST, Duration.ofMillis(80));

            // Act
            initialise(loader);

            // Assert — 50 ms, then 80 ms instead of the doubled 100 ms
            awaitLog(TestLogLevel.WARN, "retrying in 50 ms");
            awaitLog(TestLogLevel.WARN, "retrying in 80 ms");
            loader.close();
        }

        @Test
        @DisplayName("without a refresh interval the retry delay is capped at thirty seconds")
        void retryDelayWithoutRefreshIntervalIsCappedAtThirtySeconds() throws Exception {
            // Arrange — a first-retry delay above the cap and no refresh interval to bound it
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = loader(() -> JwksLoaderFactory.createHttpLoader(httpConfig()), Duration.ZERO,
                    Duration.ofMinutes(1));

            // Act
            initialise(loader);

            // Assert
            awaitLog(TestLogLevel.WARN, "retrying in 30000 ms");
            loader.close();
        }
    }

    @Nested
    @DisplayName("backoff schedule")
    class Backoff {

        @Test
        @DisplayName("the delay starts at the initial delay, doubles per retry and is capped")
        void delayDoublesAndIsCapped() {
            Duration initial = RetryingJwksLoader.INITIAL_RETRY_DELAY;
            Duration cap = RetryingJwksLoader.MAX_RETRY_DELAY;

            assertEquals(Duration.ofSeconds(1), RetryingJwksLoader.backoffDelay(1, initial, cap));
            assertEquals(Duration.ofSeconds(2), RetryingJwksLoader.backoffDelay(2, initial, cap));
            assertEquals(Duration.ofSeconds(4), RetryingJwksLoader.backoffDelay(3, initial, cap));
            assertEquals(Duration.ofSeconds(8), RetryingJwksLoader.backoffDelay(4, initial, cap));
            assertEquals(Duration.ofSeconds(16), RetryingJwksLoader.backoffDelay(5, initial, cap));
            assertEquals(Duration.ofSeconds(30), RetryingJwksLoader.backoffDelay(6, initial, cap));
            assertEquals(Duration.ofSeconds(30), RetryingJwksLoader.backoffDelay(1_000, initial, cap),
                    "a long outage stays at the cap and never overflows");
        }

        @Test
        @DisplayName("a cap below the initial delay wins from the first retry")
        void capBelowInitialWins() {
            assertEquals(Duration.ofMillis(500),
                    RetryingJwksLoader.backoffDelay(1, Duration.ofSeconds(1), Duration.ofMillis(500)));
        }
    }

    /**
     * The refresh an unknown key id schedules, and its publish rule: a fresh key set replaces the
     * loaded one exactly when its key ids include one that neither the loaded set nor a retired set
     * still inside its grace period held when the window was claimed, and the loaded set has not moved
     * since, whichever key id triggered the refresh. Every leg runs the real library loader against the
     * local endpoint, except the ones whose loaded delegate must report no key id or whose loaded key
     * set must move while a refresh's fetch is held, which use the hand-written
     * {@link MovingKeySetLoader}; the HTTP delegates are {@link TrackedLoader}s so a test can tell which
     * one was closed, both clocks are the fixture's own, and the refresh runs on the fixture's
     * scheduler. The window and the grace deadline are crossed on the monotonic clock; the wall clock is
     * stepped only to show that neither follows it.
     */
    @Nested
    @DisplayName("bounded refresh on an unknown key id")
    class UnknownKeyIdRefresh {

        /** The key id of the key set the endpoint serves after a signing-key change. */
        private static final String ROTATED_KEY_ID = "rotated-key";

        /** Every delegate the loader under test asked for, in build order. */
        private final List<TrackedLoader> built = new CopyOnWriteArrayList<>();

        private JwksLoader trackedDelegate() {
            TrackedLoader delegate = new TrackedLoader(httpConfig());
            built.add(delegate);
            return delegate;
        }

        private RetryingJwksLoader refreshingLoader() {
            return refreshingLoader(WINDOW, GRACE);
        }

        private RetryingJwksLoader refreshingLoader(Duration window, Duration grace) {
            return loader(this::trackedDelegate, REFRESH_INTERVAL, NEVER_WITHIN_TEST, window, grace);
        }

        /** The same key material under another key id: what a signing-key change publishes. */
        private void rotateSigningKey() {
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks()
                    .replace(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, ROTATED_KEY_ID));
        }

        /** A key set publishing the default key material once under each of {@code keyIds}. */
        private static String jwksWithKeyIds(String... keyIds) {
            String single = InMemoryKeyMaterialHandler.createDefaultJwks();
            int keysStart = single.indexOf('[') + 1;
            int keysEnd = single.lastIndexOf(']');
            String key = single.substring(keysStart, keysEnd);
            String keys = Arrays.stream(keyIds)
                    .map(keyId -> key.replace(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, keyId))
                    .collect(Collectors.joining(","));
            return single.substring(0, keysStart) + keys + single.substring(keysEnd);
        }

        private void awaitBuilt(int count) throws TimeoutException {
            Awaits.until(() -> built.size() >= count, count + " delegate build(s)", Awaits.CONNECT_CEILING_SECONDS);
        }

        private void awaitClosed(int index) throws TimeoutException {
            awaitBuilt(index + 1);
            Awaits.until(() -> built.get(index).closed.get(), "delegate " + index + " to be closed",
                    Awaits.CONNECT_CEILING_SECONDS);
        }

        /**
         * Waits until the refreshed key set is published <em>and</em> its refresh has settled. The key
         * becomes visible inside the refresh, before the in-flight flag is released, so a leg that
         * claims the next window right after visibility alone could find the flag still set and
         * schedule nothing.
         */
        private void awaitRotatedKeyPublished(RetryingJwksLoader loader) throws TimeoutException {
            Awaits.until(() -> loader.getKeyInfo(ROTATED_KEY_ID).isPresent() && !loader.refreshInProgress(),
                    "the refreshed key set to be published and its refresh to settle",
                    Awaits.CONNECT_CEILING_SECONDS);
        }

        /**
         * Asserts that a refresh which was discarded changed nothing: the fresh delegate is closed, the
         * first one still answers, the state is still loaded and no failed-load retry was started.
         */
        private void assertRefreshDiscarded(RetryingJwksLoader loader) throws Exception {
            awaitClosed(1);
            drainScheduler(Duration.ZERO);
            assertEquals(2, built.size(), "exactly one refresh was built");
            assertFalse(built.getFirst().closed.get(), "the loaded delegate stays open");
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the loaded delegate keeps answering");
            assertEquals(KeySetState.LOADED, loader.keySetState());
            assertFalse(loader.retryPending(), "a discarded refresh never starts the failed-load retry");
        }

        @Test
        @DisplayName("1000 lookups with 1000 distinct unknown key ids build one delegate per window, and warn once")
        void oneRefreshPerWindowWhateverTheKeyIds() throws Exception {
            // Arrange — the endpoint keeps serving the loaded key set, so every refresh is discarded
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            Instant loadedAt = now.get();
            elapse(Duration.ofSeconds(5));

            // Act — the first window
            for (int i = 0; i < 1000; i++) {
                assertTrue(loader.getKeyInfo("invented-" + i).isEmpty());
            }

            // Assert — one refresh, and the unchanged key set it fetched is discarded: however many
            // key ids triggered it, nothing changes
            assertRefreshDiscarded(loader);
            assertEquals(Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID), loader.getKeyIds(),
                    "the loaded key set stays published");
            // ... and one WARN, carrying the issuer name and the last-loaded instant only
            List<String> warnings = unknownKeyIdWarnings();
            assertEquals(1, warnings.size(), () -> "one WARN per window, got " + warnings);
            String warning = warnings.getFirst();
            assertTrue(warning.contains("itself at " + loadedAt + ";"), warning);
            assertFalse(warning.contains("invented-"), "the key id is never logged: " + warning);
            assertFalse(warning.contains(JWKS_PATH), "the JWKS url is never logged: " + warning);
            assertFalse(warning.contains(String.valueOf(server.getPort())), "the JWKS url is never logged: " + warning);

            // Act — one millisecond before the window ends nothing more is admitted
            elapse(WINDOW.minusMillis(1));
            for (int i = 1000; i < 2000; i++) {
                loader.getKeyInfo("invented-" + i);
            }
            drainScheduler(Duration.ZERO);
            assertEquals(2, built.size(), "a lookup inside the claimed window builds nothing");

            // Act — the second window admits exactly one more
            elapse(Duration.ofMillis(1));
            for (int i = 2000; i < 3000; i++) {
                loader.getKeyInfo("invented-" + i);
            }
            awaitClosed(2);
            drainScheduler(Duration.ZERO);

            // Assert
            assertEquals(3, built.size(), "the second window admits exactly one more refresh");
            loader.close();
        }

        @Test
        @DisplayName("a known key id triggers no refresh and no WARN")
        void knownKeyIdTriggersNothing() throws Exception {
            // Arrange
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);

            // Act
            for (int i = 0; i < 100; i++) {
                assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent());
            }
            drainScheduler(Duration.ZERO);

            // Assert
            assertEquals(1, built.size());
            assertTrue(unknownKeyIdWarnings().isEmpty(), "no unknown-key-id WARN is logged");
            loader.close();
        }

        @Test
        @DisplayName("a lookup before the first load completed triggers no refresh")
        void lookupBeforeFirstLoadTriggersNothing() throws Exception {
            // Arrange — never initialised, so no key set is loaded
            RetryingJwksLoader loader = refreshingLoader();

            // Act
            Optional<KeyInfo> key = loader.getKeyInfo("invented");
            drainScheduler(Duration.ZERO);

            // Assert
            assertTrue(key.isEmpty());
            assertEquals(1, built.size());
            assertTrue(unknownKeyIdWarnings().isEmpty(), "no unknown-key-id WARN is logged");
            loader.close();
        }

        @Test
        @DisplayName("no refresh starts while a failed-load retry is pending")
        void noRefreshWhileRetryPending() throws Exception {
            // Arrange — the first load failed, so the retry sequence owns the issuer
            failuresBeforeSuccess.set(Integer.MAX_VALUE);
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            assertTrue(loader.retryPending(), "precondition: a retry is scheduled");
            int requestsAfterInit = server.getRequestCount();

            // Act
            loader.getKeyInfo("invented");

            // Assert — nothing was handed to the scheduler beside the retry, and nothing was fetched
            assertEquals(1, scheduler.getQueue().size(), "only the retry is scheduled");
            assertEquals(1, built.size());
            assertEquals(requestsAfterInit, server.getRequestCount());
            assertTrue(unknownKeyIdWarnings().isEmpty(), "no unknown-key-id WARN is logged");
            loader.close();
        }

        @Test
        @DisplayName("a refresh whose load fails leaves the loaded delegate published and closes the fresh one")
        void failedRefreshChangesNothing() throws Exception {
            // Arrange
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            failuresBeforeSuccess.set(Integer.MAX_VALUE);

            // Act
            loader.getKeyInfo(ROTATED_KEY_ID);

            // Assert
            assertRefreshDiscarded(loader);
            loader.close();
        }

        @Test
        @DisplayName("a refresh holding no key id is never published over a loaded key set")
        void keylessRefreshChangesNothing() throws Exception {
            // Arrange — an empty key set holds no key id the loaded one lacks, so it gains nothing
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            jwksBody.set("{\"keys\":[]}");

            // Act
            loader.getKeyInfo(ROTATED_KEY_ID);

            // Assert
            assertRefreshDiscarded(loader);
            loader.close();
        }

        @Test
        @DisplayName("a key set published by an unknown-key-id refresh is reported with the fresh delegate's OK and reads LOADED")
        void publishedRefreshReportsTheFreshDelegateStatus() throws Exception {
            // Arrange
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();

            // Act
            loader.getKeyInfo("invented");
            awaitRotatedKeyPublished(loader);

            // Assert
            assertEquals(built.get(1).getLoaderStatus(), loader.getLoaderStatus(),
                    "the published delegate's status, as it is");
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            assertEquals(KeySetState.LOADED, loader.keySetState());
            loader.close();
        }

        @Test
        @DisplayName("a lookup reaching the wrapper over a degraded delegate can still claim a refresh, and a published "
                + "key set reports OK")
        void degradedIssuerIsReadmittedByAPublishedRefresh() throws Exception {
            // Arrange — a loaded delegate that has stopped reporting its key set usable. In production no
            // lookup reaches the wrapper for such an issuer: the library's issuer cache refuses its tokens
            // first (ADR-0063). This pins the wrapper's own mechanics, which do not depend on that
            SwitchableStatusLoader degraded = new SwitchableStatusLoader();
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> builds.incrementAndGet() == 1 ? degraded : trackedDelegate());
            initialise(loader);
            degraded.status.set(LoaderStatus.UNDEFINED);
            assertEquals(KeySetState.FAILED, loader.keySetState(), "precondition: the issuer reads degraded");
            rotateSigningKey();

            // Act
            loader.getKeyInfo("invented");
            Awaits.until(() -> loader.getKeyIds().contains(ROTATED_KEY_ID) && !loader.refreshInProgress(),
                    "the refreshed key set to be published", Awaits.CONNECT_CEILING_SECONDS);

            // Assert — the published delegate is current, reports OK and the issuer reads loaded again
            assertEquals(2, builds.get(), "the degraded delegate and exactly one refresh");
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus(), "the issuer is re-admitted");
            assertEquals(KeySetState.LOADED, loader.keySetState(), "readiness counts the issuer loaded again");
            loader.close();
        }

        @Test
        @DisplayName("a refresh claimed by an invented key id still publishes a key set holding a newly rotated key id")
        void inventedKeyIdRefreshPublishesANewlyRotatedKey() throws Exception {
            // Arrange — the endpoint did rotate, but the lookup that claims the window names a key id
            // it never published: the window is spent on the invented key id, and the genuine
            // rotation must not then wait for the next window to be picked up
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();

            // Act — wait until the refresh has settled either way; getKeyIds() never claims a window
            Optional<KeyInfo> triggering = loader.getKeyInfo("invented");
            awaitBuilt(2);
            Awaits.until(() -> loader.getKeyIds().contains(ROTATED_KEY_ID) || built.get(1).closed.get(),
                    "the refresh to settle", Awaits.CONNECT_CEILING_SECONDS);

            // Assert — the fresh key set holds a key id no held delegate holds, so it is published
            assertTrue(triggering.isEmpty(), "the lookup that triggers a refresh never waits for it");
            assertEquals(2, built.size(), "exactly one refresh was built");
            assertFalse(built.get(1).closed.get(), "the refreshed delegate is published, not discarded");
            assertEquals(Set.of(ROTATED_KEY_ID), loader.getKeyIds(), "the rotated key set is the current one");
            assertTrue(loader.getKeyInfo(ROTATED_KEY_ID).isPresent(), "the rotated key resolves after the refresh");
            assertTrue(loader.getKeyInfo("invented").isEmpty(), "the invented key id still resolves nothing");
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the replaced key set keeps answering inside the grace period");
            assertFalse(built.getFirst().closed.get(), "the replaced delegate is retired, not closed");
            loader.close();
        }

        @Test
        @DisplayName("a refresh claimed by an invented key id whose key set adds no key id is discarded")
        void inventedKeyIdRefreshWithoutANewKeyIdChangesNothing() throws Exception {
            // Arrange — the endpoint keeps serving the loaded key set
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            Set<String> beforeRefresh = loader.getKeyIds();

            // Act
            loader.getKeyInfo("invented");

            // Assert — an invented key id cannot displace the loaded key set with an unchanged one
            assertRefreshDiscarded(loader);
            assertEquals(beforeRefresh, loader.getKeyIds(), "the current key set is unchanged");
            loader.close();
        }

        @Test
        @DisplayName("a refresh whose key set only drops key ids leaves the loaded key set published")
        void dropOnlyRefreshChangesNothing() throws Exception {
            // Arrange — the loaded key set holds two key ids; the endpoint then drops one of them
            jwksBody.set(jwksWithKeyIds(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, ROTATED_KEY_ID));
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            Set<String> bothKeyIds = Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, ROTATED_KEY_ID);
            assertEquals(bothKeyIds, loader.getKeyIds(), "precondition: both key ids are loaded");
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks());

            // Act
            loader.getKeyInfo("invented");

            // Assert — a strict subset gains nothing, so it is discarded
            assertRefreshDiscarded(loader);
            assertEquals(bothKeyIds, loader.getKeyIds(), "the two-key-id set stays published");
            assertTrue(loader.getKeyInfo(ROTATED_KEY_ID).isPresent(), "the dropped key id still resolves");
            loader.close();
        }

        /**
         * Plays a fetch that the loaded key set outruns: the loaded delegate holds {@code basis} when
         * the window is claimed, the endpoint holds the refresh's response while the delegate's own
         * background refresh moves its key set to {@code moved}, and the endpoint then serves
         * {@code served}. Returns the loader once the refresh has settled.
         */
        private RetryingJwksLoader refreshOutrunByTheLoadedKeySet(Set<String> basis, Set<String> moved,
                String... served) throws Exception {
            MovingKeySetLoader loaded = new MovingKeySetLoader(basis);
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> builds.incrementAndGet() == 1 ? loaded : trackedDelegate());
            initialise(loader);
            assertEquals(basis, loader.getKeyIds(), "precondition: the basis is the loaded key set");
            jwksBody.set(jwksWithKeyIds(served));
            CountDownLatch gate = new CountDownLatch(1);
            responseGate.set(gate);
            int requestsBefore = server.getRequestCount();
            try {
                loader.getKeyInfo("invented");
                Awaits.until(() -> server.getRequestCount() > requestsBefore, "the refresh to reach the endpoint",
                        Awaits.CONNECT_CEILING_SECONDS);
                loaded.moveTo(moved);
            } finally {
                gate.countDown();
            }
            awaitClosed(0);
            drainScheduler(Duration.ZERO);
            assertEquals(2, builds.get(), "the loaded delegate and exactly one refresh");
            return loader;
        }

        @Test
        @DisplayName("a refresh fetched while the loaded key set dropped a key id is discarded and does not bring it back")
        void refreshOutrunByADropIsDiscarded() throws Exception {
            // Arrange — the loaded key set {A, B} moves to {B, C} while the fetch is held: the identity
            // provider added C and dropped A. The fetch carries {A, B, C}, the key set between those two
            // steps. It gains C against the basis {A, B}, so the key-id comparison alone would publish
            // it; only the check that the basis is still current keeps it from bringing A back
            String keyA = InMemoryKeyMaterialHandler.DEFAULT_KEY_ID;
            String keyC = "added-key";

            // Act
            RetryingJwksLoader loader = refreshOutrunByTheLoadedKeySet(Set.of(keyA, ROTATED_KEY_ID),
                    Set.of(ROTATED_KEY_ID, keyC), keyA, ROTATED_KEY_ID, keyC);

            // Assert — the basis no longer describes the current delegate, so the fetch is discarded
            assertEquals(Set.of(ROTATED_KEY_ID, keyC), loader.getKeyIds(), "the moved key set stays published");
            assertTrue(loader.getKeyInfo(keyA).isEmpty(), "the dropped key id is not brought back");
            assertEquals(KeySetState.LOADED, loader.keySetState());
            assertFalse(loader.retryPending(), "a discarded refresh never starts the failed-load retry");
            loader.close();
        }

        @Test
        @DisplayName("a refresh that gains a key id against its basis is discarded once the basis moved during the fetch")
        void refreshGainingAgainstAMovedBasisIsDiscarded() throws Exception {
            // Arrange — the fetch {A, B} gains B against the basis {A}, but the loaded key set moved
            // to {B, C} meanwhile, so publishing the fetch would bring the dropped A back
            String keyA = InMemoryKeyMaterialHandler.DEFAULT_KEY_ID;
            String keyC = "added-key";

            // Act
            RetryingJwksLoader loader = refreshOutrunByTheLoadedKeySet(Set.of(keyA),
                    Set.of(ROTATED_KEY_ID, keyC), keyA, ROTATED_KEY_ID);

            // Assert — the basis no longer describes the current delegate, so the fetch is discarded
            assertEquals(Set.of(ROTATED_KEY_ID, keyC), loader.getKeyIds(), "the moved key set stays published");
            assertTrue(loader.getKeyInfo(keyA).isEmpty(), "the dropped key id is not brought back");
            assertEquals(KeySetState.LOADED, loader.keySetState());
            assertFalse(loader.retryPending(), "a discarded refresh never starts the failed-load retry");
            loader.close();
        }

        @Test
        @DisplayName("a refresh whose key set adds a key id to the loaded ones is published")
        void supersetRefreshIsPublished() throws Exception {
            // Arrange — the endpoint keeps the loaded key id and adds a second one
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            jwksBody.set(jwksWithKeyIds(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, ROTATED_KEY_ID));

            // Act
            loader.getKeyInfo("invented");
            awaitRotatedKeyPublished(loader);
            drainScheduler(Duration.ZERO);

            // Assert
            assertEquals(Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, ROTATED_KEY_ID), loader.getKeyIds(),
                    "the superset is the published key set");
            assertEquals(2, built.size(), "the first delegate and exactly one refresh");
            assertFalse(built.get(1).closed.get(), "the published delegate stays open");
            loader.close();
        }

        @Test
        @DisplayName("a refresh whose key set holds only key ids of the retired delegate is discarded")
        void refreshHoldingOnlyRetiredKeyIdsChangesNothing() throws Exception {
            // Arrange — one replacement done: the rotated key set is current, the original one retired
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            // ... and the endpoint reverts to the original key set, which only the retired delegate holds
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks());

            // Act — an invented key id claims the next window
            tick(WINDOW);
            loader.getKeyInfo("invented");
            awaitClosed(2);
            drainScheduler(Duration.ZERO);

            // Assert — the reverted key set adds no key id beyond the held ones, so nothing changes
            assertEquals(3, built.size(), "the first delegate, the rotation and the discarded refresh");
            assertEquals(Set.of(ROTATED_KEY_ID), loader.getKeyIds(), "the current key set is unchanged");
            assertFalse(built.get(1).closed.get(), "the current delegate stays published");
            assertFalse(built.getFirst().closed.get(), "the retired delegate stays retired");
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the retired delegate keeps answering its own key id");
            loader.close();
        }

        @Test
        @DisplayName("a refresh holding a key id only an expired, not yet closed retired delegate holds is published")
        void refreshHoldingAnExpiredRetiredKeyIdIsPublished() throws Exception {
            // Arrange — one replacement done: the rotated key set is current, the original one retired
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            // ... the grace deadline passes on the monotonic clock, while the scheduler, which closes the
            // retired delegate only after the grace period of real time, has not run the retirement yet ...
            tick(GRACE);
            // ... and the endpoint serves the original key set again, which only that delegate holds
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks());

            // Act — an invented key id claims the next window. The original key id is not looked up
            // first, because that lookup would claim the window itself.
            loader.getKeyInfo("invented");
            awaitBuilt(3);
            Awaits.until(() -> loader.getKeyIds().contains(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID)
                    || built.get(2).closed.get(), "the refresh to settle", Awaits.CONNECT_CEILING_SECONDS);

            // Assert — the expired delegate answers no lookup, so its key id is not held, and the
            // refresh that serves it again is published
            assertFalse(built.get(2).closed.get(), "the refresh is published, not discarded");
            assertEquals(Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID), loader.getKeyIds(),
                    "the served key set is the current one");
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the key id the identity provider serves resolves again");
            assertTrue(built.getFirst().closed.get(), "the expired retired delegate is closed by the publication");
            assertTrue(loader.getKeyInfo(ROTATED_KEY_ID).isPresent(),
                    "the replaced rotated key set keeps answering inside its own grace period");
            loader.close();
        }

        @Test
        @DisplayName("a refresh holding only key ids the retired delegate held at the claim is discarded although its "
                + "grace period ended during the fetch")
        void refreshHoldingOnlyRetiredKeyIdsIsDiscardedWhenTheGracePeriodEndsDuringTheFetch() throws Exception {
            // Arrange — one replacement done: the rotated key set is current, the original one retired
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            // ... and the endpoint reverts to the original key set, which only the retired delegate
            // holds, and holds its next response back
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks());
            CountDownLatch gate = new CountDownLatch(1);
            responseGate.set(gate);
            int requestsBefore = server.getRequestCount();

            // Act — an invented key id claims the next window while the retired delegate still answers,
            // and the grace deadline passes on the monotonic clock while the fetch is held. The original
            // key id is not looked up afterwards, because that lookup would claim a window of its own.
            tick(WINDOW);
            try {
                loader.getKeyInfo("invented");
                Awaits.until(() -> server.getRequestCount() > requestsBefore, "the refresh to reach the endpoint",
                        Awaits.CONNECT_CEILING_SECONDS);
                tick(GRACE);
            } finally {
                gate.countDown();
            }
            Awaits.until(() -> !loader.refreshInProgress(), "the refresh to settle", Awaits.CONNECT_CEILING_SECONDS);

            // Assert — the basis was captured at the claim, when the retired delegate still held the key
            // id, so the reverted key set gains nothing although that delegate answers no lookup any more
            assertEquals(3, built.size(), "the first delegate, the rotation and the discarded refresh");
            assertTrue(built.get(2).closed.get(), "the refresh is discarded, not published");
            assertEquals(Set.of(ROTATED_KEY_ID), loader.getKeyIds(), "the current key set is unchanged");
            assertFalse(built.get(1).closed.get(), "the current delegate stays published");
            assertEquals(KeySetState.LOADED, loader.keySetState());
            assertFalse(loader.retryPending(), "a discarded refresh never starts the failed-load retry");
            loader.close();
        }

        @Test
        @DisplayName("a refresh holding a key id is published over a loaded delegate that reports no key id")
        void refreshIsPublishedOverAnIdLessKeySet() throws Exception {
            // Arrange — the first delegate loads OK but reports no key id; every later one is HTTP
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> builds.incrementAndGet() == 1
                    ? new MovingKeySetLoader(Set.of())
                    : trackedDelegate());
            initialise(loader);
            assertEquals(KeySetState.LOADED, loader.keySetState(), "precondition: the id-less key set is loaded");

            // Act
            loader.getKeyInfo("invented");
            Awaits.until(() -> loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the refreshed key set to be published", Awaits.CONNECT_CEILING_SECONDS);
            drainScheduler(Duration.ZERO);

            // Assert
            assertEquals(Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID), loader.getKeyIds(),
                    "a populated key set replaces one that reports no key id");
            assertEquals(2, builds.get(), "the id-less delegate and exactly one refresh");
            assertEquals(KeySetState.LOADED, loader.keySetState());
            loader.close();
        }

        @ParameterizedTest
        @EnumSource(RefreshBuildFailure.class)
        @DisplayName("a refresh that cannot be built changes nothing, the next window tries again, and only an unanticipated failure warns")
        void failedRefreshBuildChangesNothingAndReleasesTheRefresh(RefreshBuildFailure failure) throws Exception {
            // Arrange — the second build, which is the refresh, fails as the case prescribes
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> {
                if (builds.incrementAndGet() == 2) {
                    throw failure.raise();
                }
                return trackedDelegate();
            });
            initialise(loader);
            rotateSigningKey();

            // Act — the failed refresh, then a lookup in the next window
            loader.getKeyInfo(ROTATED_KEY_ID);
            drainScheduler(Duration.ZERO);
            boolean answeredAfterFailure = loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent();
            tick(WINDOW);
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Assert — the loaded delegate kept answering, and the next window's refresh ran, so the
            // failure left no in-flight claim behind
            assertTrue(answeredAfterFailure, "the loaded delegate keeps answering after a failed refresh build");
            assertEquals(3, builds.get(), "the first delegate, the failed refresh and the next window's one");
            // ... an anticipated refusal stays DEBUG, an unanticipated failure is reported exactly once,
            // and a report names the issuer only
            List<String> warnings = warningsContaining(WARN_REFRESH_FAILED);
            assertEquals(failure.expectedWarnings, warnings.size(),
                    () -> failure + " records " + failure.expectedWarnings + " unexpected-refresh-failure WARN(s), got "
                            + warnings);
            for (String warning : warnings) {
                assertTrue(warning.contains("'" + ISSUER_NAME + "'"), "the WARN names the issuer: " + warning);
                assertFalse(warning.contains(ROTATED_KEY_ID), "the WARN never carries the triggering key id");
                assertFalse(warning.contains(JWKS_PATH), "the WARN never carries the JWKS path");
                assertFalse(warning.contains(String.valueOf(server.getPort())), "the WARN never carries the JWKS port");
                assertFalse(warning.contains(failure.message), "the WARN never carries the failure's message");
            }
            loader.close();
        }

        @Test
        @DisplayName("a refresh delegate that is built but cannot be started is closed and does not switch the refresh off")
        void refreshDelegateThatCannotBeStartedIsClosedAndReleasesTheRefresh() throws Exception {
            // Arrange — the second delegate, which is the refresh, is built but refuses to start its load
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> {
                if (builds.incrementAndGet() != 2) {
                    return trackedDelegate();
                }
                TrackedLoader refusing = new TrackedLoader(httpConfig()) {
                    @Override
                    public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
                        throw new IllegalStateException("simulated failure to start the load");
                    }
                };
                built.add(refusing);
                return refusing;
            });
            initialise(loader);
            rotateSigningKey();

            // Act — the refresh that cannot be started, then a lookup in the next window
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitClosed(1);
            drainScheduler(Duration.ZERO);
            boolean answeredAfterFailure = loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent();
            tick(WINDOW);
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Assert — the built delegate was closed, and the next window's refresh ran
            assertTrue(answeredAfterFailure, "the loaded delegate keeps answering after a refresh that did not start");
            assertEquals(3, builds.get(), "the first delegate, the refresh that did not start and the next window's one");
            loader.close();
        }

        /** Asserts that every unexpected-refresh-failure WARN names the issuer and nothing of the failure. */
        private void assertRefreshFailureWarnings(int expected, String failureMessage) {
            List<String> warnings = warningsContaining(WARN_REFRESH_FAILED);
            assertEquals(expected, warnings.size(),
                    () -> expected + " unexpected-refresh-failure WARN(s) expected, got " + warnings);
            for (String warning : warnings) {
                assertTrue(warning.contains("'" + ISSUER_NAME + "'"), "the WARN names the issuer: " + warning);
                assertFalse(warning.contains(failureMessage), "the WARN never carries the failure's message");
                assertFalse(warning.contains(String.valueOf(server.getPort())), "the WARN never carries the JWKS port");
            }
        }

        @Test
        @DisplayName("a refresh whose settling fails before publication closes the fresh delegate, warns once and "
                + "does not switch the refresh off")
        void refreshWhoseSettlingFailsIsClosedAndReported() throws Exception {
            // Arrange — the second delegate, which is the refresh, loads and then fails the moment its
            // fetched key ids are read, which is the first thing settling the refresh does
            String failureMessage = "simulated failure to read the fetched key ids";
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> {
                if (builds.incrementAndGet() != 2) {
                    return trackedDelegate();
                }
                AtomicBoolean loaded = new AtomicBoolean();
                TrackedLoader failing = new TrackedLoader(httpConfig()) {
                    @Override
                    public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
                        return super.initJWKSLoader(securityEventCounter).thenApply(status -> {
                            loaded.set(true);
                            return status;
                        });
                    }

                    @Override
                    public Set<String> getKeyIds() {
                        if (loaded.get()) {
                            throw new UnsupportedOperationException(failureMessage);
                        }
                        return super.getKeyIds();
                    }
                };
                built.add(failing);
                return failing;
            });
            initialise(loader);
            rotateSigningKey();

            // Act — the refresh whose settling fails, then a lookup in the next window
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitBuilt(2);
            Awaits.until(() -> !loader.refreshInProgress(), "the failed refresh to settle",
                    Awaits.CONNECT_CEILING_SECONDS);
            boolean freshClosed = built.get(1).closed.get();
            boolean answeredAfterFailure = loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent();
            tick(WINDOW);
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Assert — the fresh delegate was not left open, the failure was reported once, and the next
            // window's refresh ran, so the failure left no in-flight claim behind
            assertTrue(freshClosed, "the refresh's fresh delegate is closed, not leaked");
            assertTrue(answeredAfterFailure, "the loaded delegate keeps answering after a failed settling");
            assertEquals(3, builds.get(), "the first delegate, the failed refresh and the next window's one");
            assertRefreshFailureWarnings(1, failureMessage);
            loader.close();
        }

        @Test
        @DisplayName("a refresh whose settling fails after publication keeps the published delegate open and warns once")
        void refreshWhoseSettlingFailsAfterPublicationKeepsThePublishedDelegate() throws Exception {
            // Arrange — the first delegate fails when it is closed, which the second publication does
            // when it closes the older retired delegate
            String failureMessage = "simulated failure to close the older retired delegate";
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> builds.incrementAndGet() != 1
                    ? trackedDelegate()
                    : closeFailingTrackedDelegate(failureMessage));
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            String secondRotation = "rotated-again";
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks()
                    .replace(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, secondRotation));

            // Act — the next window's refresh is published and then fails closing the older retired one
            tick(WINDOW);
            loader.getKeyInfo(secondRotation);
            Awaits.until(() -> loader.getKeyIds().contains(secondRotation) && !loader.refreshInProgress(),
                    "the second refresh to be published and settle", Awaits.CONNECT_CEILING_SECONDS);

            // Assert — the published delegate stays current and open; the failure was reported once
            assertEquals(3, builds.get(), "the first delegate and two refreshes");
            assertTrue(built.getFirst().closed.get(), "precondition: the older retired delegate's close ran");
            assertFalse(built.get(2).closed.get(), "a published delegate is never closed by a failed settling");
            assertEquals(Set.of(secondRotation), loader.getKeyIds(), "the second rotation is the current key set");
            assertTrue(loader.getKeyInfo(secondRotation).isPresent(), "the published delegate answers");
            assertRefreshFailureWarnings(1, failureMessage);
            loader.close();
        }

        @Test
        @DisplayName("a delegate replaced by a publication is still retired at its grace deadline when closing the "
                + "older retired delegate fails")
        void replacedDelegateIsRetiredAlthoughClosingTheOlderRetiredOneFails() throws Exception {
            // Arrange — the first delegate fails when it is closed, which the second publication does when it
            // closes the older retired delegate. The grace period is one the scheduler reaches within the
            // test, and long enough for both refreshes to settle before the first retirement could run.
            Duration grace = Duration.ofSeconds(3);
            String failureMessage = "simulated failure to close the older retired delegate";
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> builds.incrementAndGet() != 1
                    ? trackedDelegate()
                    : closeFailingTrackedDelegate(failureMessage), REFRESH_INTERVAL, NEVER_WITHIN_TEST, WINDOW, grace);
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            String secondRotation = "rotated-again";
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks()
                    .replace(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, secondRotation));

            // Act — the second publication retires the first refresh's delegate and fails closing the first one
            tick(WINDOW);
            loader.getKeyInfo(secondRotation);
            Awaits.until(() -> loader.getKeyIds().contains(secondRotation) && !loader.refreshInProgress(),
                    "the second refresh to be published and settle", Awaits.CONNECT_CEILING_SECONDS);
            boolean answersInsideItsGracePeriod = loader.getKeyInfo(ROTATED_KEY_ID).isPresent();
            tick(grace);

            // Assert — the replaced delegate answers until its deadline and is then closed on schedule: a
            // failing close of the older one must not leave it held as retired with no retirement scheduled
            assertRefreshFailureWarnings(1, failureMessage);
            assertTrue(built.getFirst().closed.get(), "precondition: the older retired delegate's close ran");
            assertTrue(answersInsideItsGracePeriod, "the replaced delegate answers inside its grace period");
            assertTrue(loader.getKeyInfo(ROTATED_KEY_ID).isEmpty(), "and stops answering at its grace deadline");
            awaitClosed(1);
            assertFalse(built.get(2).closed.get(), "the published delegate is untouched by the retirement");
            loader.close();
        }

        @Test
        @DisplayName("close closes the retired delegate although closing the current one fails, and reports the failure")
        void closeClosesTheRetiredDelegateAlthoughClosingTheCurrentOneFails() throws Exception {
            // Arrange — one replacement done: the first delegate is retired for the whole test, and the
            // current one, the refresh's, fails when it is closed
            String failureMessage = "simulated failure to close the current delegate";
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> builds.incrementAndGet() == 2
                    ? closeFailingTrackedDelegate(failureMessage)
                    : trackedDelegate());
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Act
            UnsupportedOperationException thrown = assertThrows(UnsupportedOperationException.class, loader::close,
                    "the failure is reported once every delegate's close was attempted");

            // Assert
            assertEquals(failureMessage, thrown.getMessage());
            assertTrue(built.get(1).closed.get(), "precondition: the current delegate's close ran");
            assertTrue(built.getFirst().closed.get(),
                    "the retired delegate is closed although closing the current one failed");
        }

        /** A tracked delegate whose close records itself and then fails with {@code failureMessage}. */
        private TrackedLoader closeFailingTrackedDelegate(String failureMessage) {
            TrackedLoader failingOnClose = new TrackedLoader(httpConfig()) {
                @Override
                public void close() {
                    super.close();
                    throw new UnsupportedOperationException(failureMessage);
                }
            };
            built.add(failingOnClose);
            return failingOnClose;
        }

        @Test
        @DisplayName("a failure capturing a refresh's basis never reaches the request thread and switches nothing off")
        void basisCaptureFailureStaysOffTheRequestThread() throws Exception {
            // Arrange — a loaded delegate that reports no key id, and fails reading its key ids while
            // the test says so; capturing a refresh's basis is what reads them on the request thread
            MovingKeySetLoader loaded = new MovingKeySetLoader(Set.of());
            AtomicInteger builds = new AtomicInteger();
            RetryingJwksLoader loader = loader(() -> builds.incrementAndGet() == 1 ? loaded : trackedDelegate());
            initialise(loader);
            assertEquals(KeySetState.LOADED, loader.keySetState(), "precondition: the key set is loaded");
            loaded.failKeyIdReads(true);

            // Act — the lookup claims the window and the basis capture fails
            Optional<KeyInfo> key = assertDoesNotThrow(() -> loader.getKeyInfo("invented"),
                    "the lookup is answered from the held key sets whatever capturing the basis does");
            drainScheduler(Duration.ZERO);
            boolean inFlightAfterFailure = loader.refreshInProgress();
            int buildsAfterFailure = builds.get();
            // ... then the delegate reads its key ids again and the next window's lookup claims a refresh
            loaded.failKeyIdReads(false);
            tick(WINDOW);
            loader.getKeyInfo("invented");
            Awaits.until(() -> loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent()
                            && !loader.refreshInProgress(), "the next window's refresh to be published",
                    Awaits.CONNECT_CEILING_SECONDS);

            // Assert
            assertTrue(key.isEmpty(), "the unknown key id resolves nothing");
            assertFalse(inFlightAfterFailure, "a failed capture leaves no refresh in flight");
            assertEquals(1, buildsAfterFailure, "a failed capture schedules no refresh");
            assertEquals(2, builds.get(), "the next window's refresh is built");
            assertRefreshFailureWarnings(1, MovingKeySetLoader.KEY_ID_READ_FAILURE);
            loader.close();
        }

        @Test
        @DisplayName("a refresh whose key set gains a key id is published and answers the next lookup")
        void refreshHoldingTheKeyIdIsPublished() throws Exception {
            // Arrange
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();

            // Act — the triggering lookup itself is answered from the key sets held at that moment
            Optional<KeyInfo> triggering = loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Assert
            assertTrue(triggering.isEmpty(), "the lookup that triggers a refresh never waits for it");
            assertEquals(2, built.size());
            assertEquals(KeySetState.LOADED, loader.keySetState());
            assertEquals(LoaderStatus.OK, loader.getLoaderStatus());
            assertFalse(built.get(1).closed.get(), "the published delegate stays open");
            loader.close();
        }

        @Test
        @DisplayName("after a refresh the key ids are the published set's only, and an earlier snapshot is unchanged")
        void keyIdsExcludeTheRetiredKeySet() throws Exception {
            // Arrange
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            Set<String> beforeRefresh = loader.getKeyIds();
            rotateSigningKey();

            // Act
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            Set<String> afterRefresh = loader.getKeyIds();

            // Assert
            assertEquals(Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID), beforeRefresh,
                    "a snapshot taken before the refresh is not changed by it");
            assertEquals(Set.of(ROTATED_KEY_ID), afterRefresh, "only the active key set's ids are reported");
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "the retired key set still resolves its key id inside the grace period");
            loader.close();
        }

        @Test
        @DisplayName("the replaced delegate answers its own key id until the grace deadline and is closed after it")
        void replacedDelegateAnswersUntilTheGraceDeadline() throws Exception {
            // Arrange — a grace period the scheduler reaches within the test. The deadline a lookup
            // honours is read from the fixture's monotonic clock; the closing of the replaced delegate
            // is run by the scheduler after the same period of real time, so the period is long enough
            // for the in-grace lookup below to run well before the scheduler gets there.
            Duration grace = Duration.ofSeconds(2);
            RetryingJwksLoader loader = refreshingLoader(WINDOW, grace);
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Act + Assert — inside the grace period the previous key id still verifies
            tick(grace.minusMillis(1));
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent(),
                    "a token signed with the replaced key is still accepted inside the grace period");

            // Act + Assert — at the deadline it no longer does, and the replaced delegate is closed
            tick(Duration.ofMillis(1));
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isEmpty(),
                    "the replaced key set stops answering at the grace deadline");
            awaitClosed(0);
            assertFalse(built.get(1).closed.get(), "the current delegate is untouched by the retirement");
            loader.close();
        }

        @Test
        @DisplayName("a grace period of zero closes the replaced delegate at once")
        void zeroGraceRetiresAtOnce() throws Exception {
            // Arrange
            RetryingJwksLoader loader = refreshingLoader(WINDOW, Duration.ZERO);
            initialise(loader);
            rotateSigningKey();

            // Act
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Assert
            awaitClosed(0);
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isEmpty(),
                    "without a grace period the replaced key set answers nothing");
            loader.close();
        }

        @Test
        @DisplayName("a second replacement inside the grace period closes the older retired delegate")
        void secondReplacementClosesTheOlderRetiredDelegate() throws Exception {
            // Arrange — one replacement done, its predecessor retired for the whole test
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            String secondRotation = "rotated-again";
            jwksBody.set(InMemoryKeyMaterialHandler.createDefaultJwks()
                    .replace(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID, secondRotation));

            // Act — the next window replaces the key set again
            tick(WINDOW);
            loader.getKeyInfo(secondRotation);
            Awaits.until(() -> loader.getKeyInfo(secondRotation).isPresent(), "the second refresh to be published",
                    Awaits.CONNECT_CEILING_SECONDS);

            // Assert — at most one retired delegate: the oldest is closed, its successor is retired
            awaitClosed(0);
            assertFalse(built.get(1).closed.get(), "the delegate replaced last is the retired one");
            assertTrue(loader.getKeyInfo(ROTATED_KEY_ID).isPresent(), "and still answers its own key id");
            loader.close();
        }

        @Test
        @DisplayName("a zero window logs the WARN once and builds nothing")
        void zeroWindowWarnsAndBuildsNothing() throws Exception {
            // Arrange — what a file source passes: nothing to fetch
            RetryingJwksLoader loader = refreshingLoader(Duration.ZERO, Duration.ZERO);
            initialise(loader);

            // Act
            for (int i = 0; i < 100; i++) {
                loader.getKeyInfo("invented-" + i);
            }
            drainScheduler(Duration.ZERO);

            // Assert — the WARN stays rate-limited although no refresh window is configured
            assertEquals(1, built.size(), "a disabled refresh builds no delegate");
            assertEquals(1, unknownKeyIdWarnings().size(), "one WARN, however many lookups");
            loader.close();
        }

        @Test
        @DisplayName("close closes the current, the retired and a still loading delegate")
        void closeClosesEveryHeldDelegate() throws Exception {
            // Arrange — one replacement done, so a current and a retired delegate exist ...
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);
            // ... and a second refresh whose response the endpoint holds, so it is still loading
            CountDownLatch gate = new CountDownLatch(1);
            responseGate.set(gate);
            int requestsBefore = server.getRequestCount();
            tick(WINDOW);
            loader.getKeyInfo("invented");
            Awaits.until(() -> server.getRequestCount() > requestsBefore, "the refresh to reach the endpoint",
                    Awaits.CONNECT_CEILING_SECONDS);

            // Act
            loader.close();

            // Assert
            try {
                assertEquals(3, built.size());
                assertTrue(built.get(0).closed.get(), "the retired delegate is closed");
                assertTrue(built.get(1).closed.get(), "the current delegate is closed");
                assertTrue(built.get(2).closed.get(), "the delegate still loading is closed");
            } finally {
                gate.countDown();
            }
        }

        @Test
        @DisplayName("a closed loader schedules no refresh")
        void closedLoaderSchedulesNothing() throws Exception {
            // Arrange
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            loader.close();

            // Act
            loader.getKeyInfo("invented");
            drainScheduler(Duration.ZERO);

            // Assert
            assertEquals(1, built.size());
            assertTrue(unknownKeyIdWarnings().isEmpty(), "no unknown-key-id WARN is logged");
        }

        @Test
        @DisplayName("a scheduler that refuses the refresh never fails the lookup")
        void refusedSchedulingStaysOffTheRequestThread() throws Exception {
            // Arrange — the scheduler is shut down, so it rejects every new task
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            scheduler.shutdown();

            // Act
            Optional<KeyInfo> key = assertDoesNotThrow(() -> loader.getKeyInfo("invented"),
                    "the lookup is answered from the held key sets whatever the scheduler does");

            // Assert
            assertTrue(key.isEmpty());
            assertEquals(1, built.size());
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent());
            loader.close();
        }

        @Test
        @DisplayName("the loader reports the window and the grace period it was built with")
        void reportsItsTiming() {
            // Arrange + Act
            RetryingJwksLoader loader = refreshingLoader(Duration.ofSeconds(7), Duration.ofSeconds(11));

            // Assert
            assertEquals(Duration.ofSeconds(7), loader.unknownKeyIdWindow());
            assertEquals(Duration.ofSeconds(11), loader.keyRotationGracePeriod());
            loader.close();
        }

        @Test
        @DisplayName("a backward wall-clock step neither re-opens nor extends a claimed window")
        void backwardWallClockStepMovesNoWindow() throws Exception {
            // Arrange — one window claimed; the endpoint keeps serving the loaded key set, so the
            // window's refresh is discarded
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            loader.getKeyInfo("invented-0");
            awaitClosed(1);
            drainScheduler(Duration.ZERO);

            // Act — the wall clock steps back by an hour inside the window
            now.set(now.get().minus(Duration.ofHours(1)));
            loader.getKeyInfo("invented-1");
            drainScheduler(Duration.ZERO);
            int builtInsideTheWindow = built.size();

            // Act — the window's length passes on the monotonic clock; the wall clock stays an hour back
            tick(WINDOW);
            loader.getKeyInfo("invented-2");
            awaitClosed(2);
            drainScheduler(Duration.ZERO);

            // Assert
            assertEquals(2, builtInsideTheWindow, "the step does not re-open the claimed window");
            assertEquals(3, built.size(),
                    "the window ends one window after its claim, not one window plus the step");
            assertEquals(2, unknownKeyIdWarnings().size(), "one WARN per window");
            loader.close();
        }

        @Test
        @DisplayName("a forward wall-clock step neither shortens the grace period nor opens the window early")
        void forwardWallClockStepMovesNoDeadline() throws Exception {
            // Arrange — one replacement done: the window is claimed and the replaced delegate retired
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Act — the wall clock steps forward past the grace period and the window together
            now.set(now.get().plus(GRACE).plus(WINDOW).plusSeconds(1));
            boolean retiredAnswers = loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isPresent();
            loader.getKeyInfo("invented");
            drainScheduler(Duration.ZERO);

            // Assert
            assertTrue(retiredAnswers, "the replaced key set still answers: the grace period is not cut short");
            assertEquals(2, built.size(), "the claimed window is not opened early: no refresh is built");
            assertEquals(1, unknownKeyIdWarnings().size(), "no second WARN inside the claimed window");

            // Act + Assert — the grace period ends once its length has passed on the monotonic clock.
            // That lookup falls into a new window, so it claims a refresh; the endpoint's key set equals
            // the loaded one, so the refresh is discarded. It is awaited so nothing is left running when
            // the loader closes.
            tick(GRACE);
            assertTrue(loader.getKeyInfo(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID).isEmpty(),
                    "the replaced key set stops answering at the monotonic grace deadline");
            awaitClosed(2);
            drainScheduler(Duration.ZERO);
            loader.close();
        }

        @Test
        @DisplayName("the WARN reports the wall-clock instant of the last load, whatever the monotonic clock reads")
        void warnReportsTheWallClockLastLoadedInstant() throws Exception {
            // Arrange — the refresh that replaces the key set loads at a known wall-clock instant
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            rotateSigningKey();
            Instant refreshedAt = now.get().plusSeconds(10);
            now.set(refreshedAt);
            loader.getKeyInfo(ROTATED_KEY_ID);
            awaitRotatedKeyPublished(loader);

            // Act — the next window is claimed after the wall clock stepped back by an hour
            tick(WINDOW);
            now.set(refreshedAt.minus(Duration.ofHours(1)));
            loader.getKeyInfo("invented");
            awaitClosed(2);
            drainScheduler(Duration.ZERO);

            // Assert — the second window's WARN names the instant the refresh loaded at
            List<String> warnings = unknownKeyIdWarnings();
            assertEquals(2, warnings.size(), () -> "one WARN per window, got " + warnings);
            String second = warnings.get(1);
            assertTrue(second.contains("itself at " + refreshedAt + ";"), second);
            loader.close();
        }

        @Test
        @DisplayName("a claimed window holds across a wrap of the nanosecond counter")
        void windowHoldsAcrossACounterWrap() throws Exception {
            // Arrange — the counter is half a window short of its wrap, so the claimed window ends past it
            nanos.set(Long.MAX_VALUE - WINDOW.toNanos() / 2);
            RetryingJwksLoader loader = refreshingLoader();
            initialise(loader);
            loader.getKeyInfo("invented-0");
            awaitClosed(1);
            drainScheduler(Duration.ZERO);

            // Act — still short of the wrap, inside the window
            tick(Duration.ofSeconds(1));
            loader.getKeyInfo("invented-1");
            drainScheduler(Duration.ZERO);
            int builtInsideTheWindow = built.size();

            // Act — past the wrap, one window after the claim
            tick(WINDOW.minusSeconds(1));
            loader.getKeyInfo("invented-2");
            awaitClosed(2);
            drainScheduler(Duration.ZERO);

            // Assert
            assertEquals(2, builtInsideTheWindow,
                    "a lookup inside the window builds nothing, although the window's end has wrapped");
            assertEquals(3, built.size(), "the window ends one window after its claim, across the wrap");
            loader.close();
        }
    }

    /**
     * Where a retry fails in a way the loader does not anticipate: every member raises a failure
     * outside the refusals the loader expects from its factory.
     */
    enum RetryEscape {
        /** The factory yields {@code null}, which the loader refuses with a NullPointerException. */
        FACTORY_YIELDS_NULL,
        /** The factory throws an unchecked exception of a type the loader does not name. */
        FACTORY_THROWS_UNCHECKED,
        /** The factory throws an error. */
        FACTORY_THROWS_ERROR,
        /** Closing the delegate the retry replaces throws. */
        REPLACED_DELEGATE_CLOSE_THROWS,
        /** The fresh delegate, already published, throws synchronously when its load is started. */
        LOAD_START_THROWS
    }

    /**
     * How an unknown-key-id refresh fails to be built, and how many unexpected-refresh-failure WARNs
     * that failure records.
     */
    enum RefreshBuildFailure {
        /** The gateway's own config-assembly refusal: anticipated, so it stays {@code DEBUG}. */
        ANTICIPATED_REFUSAL(0, "simulated tls_profile resolution failure",
            text -> new GatewayException(EventType.CONFIG_INVALID, text)),
        /** A type the loader does not name among the refusals it expects from the factory. */
        UNANTICIPATED(1, "simulated unanticipated factory failure", UnsupportedOperationException::new);

        /** The number of unexpected-refresh-failure WARNs the failure records. */
        final int expectedWarnings;
        /** The failure's message, which no WARN may carry. */
        final String message;
        private final Function<String, RuntimeException> failure;

        RefreshBuildFailure(int expectedWarnings, String message, Function<String, RuntimeException> failure) {
            this.expectedWarnings = expectedWarnings;
            this.message = message;
            this.failure = failure;
        }

        /** @return a fresh instance of the failure, for the factory to throw */
        RuntimeException raise() {
            return failure.apply(message);
        }
    }

    /** The real library HTTP loader, recording that it was closed. */
    private static class TrackedLoader extends HttpJwksLoader {

        private final AtomicBoolean closed = new AtomicBoolean();

        TrackedLoader(HttpJwksLoaderConfig config) {
            super(config);
        }

        @Override
        public void close() {
            closed.set(true);
            super.close();
        }
    }

    /**
     * A hand-written loader whose load succeeds and whose key ids a test sets and moves, playing the
     * delegate's own background refresh; it resolves no key, so a key id it reports never verifies a
     * token. Built with no key ids, it is a loaded delegate that reports none. A test can also make it
     * fail reading its key ids, playing a library loader that fails where nothing anticipates it.
     */
    private static final class MovingKeySetLoader implements JwksLoader {

        /** The message of the failure a key-id read raises while {@link #failKeyIdReads} is set. */
        static final String KEY_ID_READ_FAILURE = "simulated failure to read the key ids";

        private final AtomicReference<Set<String>> keyIds;
        private final AtomicBoolean failKeyIdReads = new AtomicBoolean();

        MovingKeySetLoader(Set<String> keyIds) {
            this.keyIds = new AtomicReference<>(Set.copyOf(keyIds));
        }

        /** Replaces the reported key ids, as the delegate's own background refresh would. */
        void moveTo(Set<String> next) {
            keyIds.set(Set.copyOf(next));
        }

        /** Makes every key-id read fail while {@code fail} is set. */
        void failKeyIdReads(boolean fail) {
            failKeyIdReads.set(fail);
        }

        @Override
        public Optional<KeyInfo> getKeyInfo(String kid) {
            return Optional.empty();
        }

        @Override
        public Set<String> getKeyIds() {
            if (failKeyIdReads.get()) {
                throw new UnsupportedOperationException(KEY_ID_READ_FAILURE);
            }
            return keyIds.get();
        }

        @Override
        public JwksType getJwksType() {
            return JwksType.HTTP;
        }

        @Override
        public Optional<String> getIssuerIdentifier() {
            return Optional.empty();
        }

        @Override
        public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
            return CompletableFuture.completedFuture(LoaderStatus.OK);
        }

        @Override
        public LoaderStatus getLoaderStatus() {
            return LoaderStatus.OK;
        }
    }

    /**
     * A hand-written loader whose load succeeds with one key id and whose reported status a test sets,
     * playing a library loader that later stops reporting its key set usable. It resolves no key, so a
     * key id it reports never verifies a token.
     */
    private static final class SwitchableStatusLoader implements JwksLoader {

        /** The status {@link #getLoaderStatus()} reports; a test moves it. */
        private final AtomicReference<LoaderStatus> status = new AtomicReference<>(LoaderStatus.OK);

        @Override
        public Optional<KeyInfo> getKeyInfo(String kid) {
            return Optional.empty();
        }

        @Override
        public Set<String> getKeyIds() {
            return Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID);
        }

        @Override
        public JwksType getJwksType() {
            return JwksType.HTTP;
        }

        @Override
        public Optional<String> getIssuerIdentifier() {
            return Optional.empty();
        }

        @Override
        public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
            return CompletableFuture.completedFuture(LoaderStatus.OK);
        }

        @Override
        public LoaderStatus getLoaderStatus() {
            return status.get();
        }
    }

    /**
     * The refresh executor handed to a real library loader: it records the periodic refresh task the
     * loader schedules instead of running it on the loader's interval, so a test runs one refresh cycle
     * on its own thread exactly when it chooses. The task is still scheduled, an interval ahead no test
     * reaches, so the loader's own cancellation of it on close works as in production.
     */
    private static final class CapturingRefreshScheduler extends ScheduledThreadPoolExecutor {

        private final AtomicReference<@Nullable Runnable> refresh = new AtomicReference<>();

        CapturingRefreshScheduler() {
            super(1);
            setRemoveOnCancelPolicy(true);
        }

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period,
                TimeUnit unit) {
            refresh.set(command);
            return super.scheduleAtFixedRate(command, initialDelay, period, unit);
        }

        /** Runs one cycle of the captured refresh task on the calling thread. */
        void runCapturedRefresh() {
            Runnable captured = refresh.get();
            assertNotNull(captured, "precondition: the library loader scheduled its background refresh");
            captured.run();
        }
    }

    /**
     * A hand-written loader whose load reports the status a test holds, starting at
     * {@link LoaderStatus#ERROR}; the test moves it to {@link LoaderStatus#OK}, playing the library
     * recovering a failed first load by its own background refresh. It reports one key id and resolves
     * no key, so every lookup is an unknown key id.
     */
    private static final class RecoveringLoader implements JwksLoader {

        /** The status the load and {@link #getLoaderStatus()} report; a test moves it. */
        private final AtomicReference<LoaderStatus> status = new AtomicReference<>(LoaderStatus.ERROR);

        @Override
        public Optional<KeyInfo> getKeyInfo(String kid) {
            return Optional.empty();
        }

        @Override
        public Set<String> getKeyIds() {
            return Set.of(InMemoryKeyMaterialHandler.DEFAULT_KEY_ID);
        }

        @Override
        public JwksType getJwksType() {
            return JwksType.HTTP;
        }

        @Override
        public Optional<String> getIssuerIdentifier() {
            return Optional.empty();
        }

        @Override
        public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
            return CompletableFuture.completedFuture(status.get());
        }

        @Override
        public LoaderStatus getLoaderStatus() {
            return status.get();
        }
    }

    /** A hand-written loader whose first load always completes exceptionally. */
    private static final class FailingLoader implements JwksLoader {

        @Override
        public Optional<KeyInfo> getKeyInfo(String kid) {
            return Optional.empty();
        }

        @Override
        public Set<String> getKeyIds() {
            return Set.of();
        }

        @Override
        public JwksType getJwksType() {
            return JwksType.HTTP;
        }

        @Override
        public Optional<String> getIssuerIdentifier() {
            return Optional.empty();
        }

        @Override
        public CompletableFuture<LoaderStatus> initJWKSLoader(SecurityEventCounter securityEventCounter) {
            return CompletableFuture.failedFuture(new IllegalStateException("simulated load failure"));
        }

        @Override
        public LoaderStatus getLoaderStatus() {
            return LoaderStatus.ERROR;
        }
    }
}
