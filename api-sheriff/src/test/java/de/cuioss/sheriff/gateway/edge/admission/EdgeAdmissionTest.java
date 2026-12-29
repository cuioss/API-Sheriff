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

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import de.cuioss.sheriff.gateway.ApiSheriffLogMessages;
import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.sheriff.gateway.config.model.EdgeHardeningConfig;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.vertx.ext.web.RoutingContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Admission into the edge against its shutdown drain: once the drain has returned, no request is
 * admitted any more, a refused request leaves nothing behind for a later drain to wait for, and a
 * drain waits for every request admitted before it.
 * <p>
 * The order of the accesses in {@link EdgeAdmission#tryAdmit()} is pinned without a race: the admission
 * publishes its claim before it reads the draining flag. With the flag read first, an admission can pass
 * the check, the drain can read zero in flight and return, and the admission then completes after the
 * drain has finished. The case runs a complete drain at the moment the admission takes its permit, which
 * is between the two steps of that wrong order, so it fails every time instead of once in many rounds.
 * It does not cover a flag read between taking the permit and counting the request, nor the order inside
 * {@link EdgeAdmission#drain()}.
 * <p>
 * The held-answer sub-budget is pinned in {@link HeldAnswerSubBudget}: a hold swaps the general permit
 * for a held one, a full sub-budget changes nothing, and every permit and the in-flight count go back
 * exactly once. One source's share of it is pinned in {@link HeldAnswerSourceShare}.
 */
@DisplayName("EdgeAdmission — admission against the shutdown drain")
class EdgeAdmissionTest {

    /** The default admission budget, from the public constructor over the omitted-block defaults. */
    private static final EdgeHardeningOptions HARDENING = new EdgeHardeningOptions(EdgeHardeningConfig.defaults());

    /** An admission cap small enough to exhaust every pool; its held-answer sub-budget is one permit. */
    private static final int SMALL_CAP = 4;
    private static final EdgeHardeningOptions SMALL = new EdgeHardeningOptions(new EdgeHardeningConfig(SMALL_CAP, null));

    /** Far inside the fixed 25 s drain window, and far above the drain's 50 ms poll interval. */
    private static final Duration PROMPT = Duration.ofSeconds(5);

    /** How long the waiting case watches the drain hold on: several drain polls. */
    private static final Duration HELD = Duration.ofMillis(300);

    private static final int REFUSED_ATTEMPTS = 1_000;

    private final EdgeAdmission admission = new EdgeAdmission(HARDENING);

    @Test
    @DisplayName("refuses an admission once the drain has returned")
    void refusesAnAdmissionOnceTheDrainReturned() {
        boolean admittedBeforeTheDrain = admission.tryAdmit();
        admission.releaseAdmission(admission.armReleaseGuards(routingContext()));

        assertTimeoutPreemptively(PROMPT, admission::drain, "a drain with nothing in flight returns at once");
        boolean admittedAfterTheDrain = admission.tryAdmit();

        assertAll("an admission before and after the drain",
                () -> assertTrue(admittedBeforeTheDrain, "control: a request before the drain is admitted"),
                () -> assertFalse(admittedAfterTheDrain, "a request after the drain returned must be refused"));
    }

    @Test
    @DisplayName("a refused admission during the drain leaves no in-flight count behind")
    void refusedAdmissionLeavesNoInFlightCountBehind() {
        assertTimeoutPreemptively(PROMPT, admission::drain, "a drain with nothing in flight returns at once");

        long admittedWhileDraining = IntStream.range(0, REFUSED_ATTEMPTS).filter(_ -> admission.tryAdmit()).count();

        assertAll("refused admissions while draining",
                () -> assertEquals(0L, admittedWhileDraining, "every admission while draining is refused"),
                () -> assertTimeoutPreemptively(PROMPT, admission::drain,
                        "a second drain returns far inside its 25 s window: no refusal left a count to wait for"));
    }

    @Test
    @DisplayName("the drain waits while an admitted request is unreleased, and returns soon after its release")
    void drainWaitsForAnAdmittedRequestUntilItIsReleased() throws Exception {
        assertTrue(admission.tryAdmit(), "precondition: the request is admitted before the drain starts");
        Thread drain = Thread.ofPlatform().daemon().start(admission::drain);

        boolean returnedWhileHeld = drain.join(HELD);
        EdgeAdmission.Admitted released = admission.armReleaseGuards(routingContext());
        admission.releaseAdmission(released);
        boolean returnedAfterTheRelease = drain.join(PROMPT);

        assertAll("a drain over one admitted request",
                () -> assertFalse(returnedWhileHeld, "the drain must wait for the admitted request"),
                () -> assertTrue(released.released(), "the release takes the request's latch"),
                () -> assertTrue(returnedAfterTheRelease,
                        "the drain returns soon after the release, far inside its 25 s window"));
    }

    @Test
    @DisplayName("an admission is refused when the drain completes while it takes its permit")
    void admissionIsRefusedWhenTheDrainCompletesWhileItTakesItsPermit() {
        AtomicReference<EdgeAdmission> drained = new AtomicReference<>();
        Semaphore permits = new Semaphore(HARDENING.admissionCap()) {
            @Override
            public boolean tryAcquire() {
                drained.get().drain();
                return super.tryAcquire();
            }
        };
        drained.set(new EdgeAdmission(HARDENING, permits));

        boolean admitted = assertTimeoutPreemptively(PROMPT, () -> drained.get().tryAdmit(),
                "the drain has nothing in flight to wait for");

        assertAll("an admission overtaken by a complete drain",
                () -> assertFalse(admitted, "a request must not be admitted once the drain has returned"),
                () -> assertEquals(HARDENING.admissionCap(), permits.availablePermits(),
                        "the refusal hands its permit back"),
                () -> assertTimeoutPreemptively(PROMPT, () -> drained.get().drain(),
                        "the refusal left no in-flight count to wait for"));
    }

    /**
     * The record of a refusal: {@code WARN ApiSheriff-156} for the first refusal of a reason in a
     * {@link EdgeAdmission#REFUSAL_WARN_INTERVAL} window, nothing at {@code WARN} for the further ones,
     * and each reason with a window of its own. The clock is the test's, so no case waits for a window.
     */
    @Nested
    @EnableTestLogger
    @DisplayName("the record of a refused admission")
    class RefusalRecord {

        private final AtomicLong nanos = new AtomicLong(1_000L);
        private final EdgeAdmission small = new EdgeAdmission(SMALL, new Semaphore(SMALL_CAP), nanos::get);

        @Test
        @DisplayName("an exhausted cap is logged as ApiSheriff-156 with the cap reason, once per window")
        void exhaustedCapIsLoggedOncePerWindow() {
            IntStream.range(0, SMALL_CAP).forEach(_ -> assertTrue(small.tryAdmit(), "precondition: the cap admits"));

            boolean firstRefused = !small.tryAdmit();
            boolean secondRefused = !small.tryAdmit();

            assertAll("two refusals inside one window",
                    () -> assertTrue(firstRefused, "the request beyond the cap is refused"),
                    () -> assertTrue(secondRefused, "and so is the next"));
            LogAsserts.assertSingleLogMessagePresent(TestLogLevel.WARN, refusedRecord(EdgeAdmission.Refusal.CAP));
        }

        @Test
        @DisplayName("a refusal after the window has passed is logged again")
        void refusalAfterTheWindowIsLoggedAgain() {
            IntStream.range(0, SMALL_CAP).forEach(_ -> assertTrue(small.tryAdmit(), "precondition: the cap admits"));
            small.tryAdmit();
            nanos.addAndGet(EdgeAdmission.REFUSAL_WARN_INTERVAL.toNanos() - 1);
            small.tryAdmit();
            long inFirstWindow = warnCount(EdgeAdmission.Refusal.CAP);

            nanos.addAndGet(1);
            small.tryAdmit();

            assertAll("refusals on both sides of the window's end",
                    () -> assertEquals(1L, inFirstWindow, "one nanosecond before the window ends nothing more is logged"),
                    () -> assertEquals(2L, warnCount(EdgeAdmission.Refusal.CAP),
                            "the first refusal at the window's end is logged at WARN again"));
        }

        @Test
        @DisplayName("a refusal while draining is logged with the draining reason, in a window of its own")
        void drainingRefusalHasAWindowOfItsOwn() {
            IntStream.range(0, SMALL_CAP).forEach(_ -> assertTrue(small.tryAdmit(), "precondition: the cap admits"));
            boolean refusedAtTheCap = !small.tryAdmit();
            IntStream.range(0, SMALL_CAP)
                    .forEach(_ -> small.releaseAdmission(small.armReleaseGuards(routingContext())));
            assertTimeoutPreemptively(PROMPT, small::drain, "a drain with nothing in flight returns at once");

            boolean refusedWhileDraining = !small.tryAdmit();
            boolean refusedAgain = !small.tryAdmit();

            assertAll("one edge refusing for both reasons inside one window",
                    () -> assertTrue(refusedAtTheCap, "the request beyond the cap is refused"),
                    () -> assertTrue(refusedWhileDraining, "a request after the drain is refused"),
                    () -> assertTrue(refusedAgain, "and so is the next"),
                    () -> assertEquals(1L, warnCount(EdgeAdmission.Refusal.CAP), "the cap refusal is logged once"),
                    () -> assertEquals(1L, warnCount(EdgeAdmission.Refusal.DRAINING),
                            "the first draining refusal is logged although the cap's window is still open, "
                                    + "and the second one is not"));
        }

        @Test
        @DisplayName("a clock reading equal to the never-warned marker still opens one window only")
        void clockAtTheMarkerValueOpensOneWindow() {
            nanos.set(Long.MIN_VALUE);
            IntStream.range(0, SMALL_CAP).forEach(_ -> assertTrue(small.tryAdmit(), "precondition: the cap admits"));
            small.tryAdmit();

            nanos.incrementAndGet();
            small.tryAdmit();

            assertEquals(1L, warnCount(EdgeAdmission.Refusal.CAP),
                    "the refusal one nanosecond after a warning written at Long.MIN_VALUE is inside its window");
        }

        @Test
        @DisplayName("an admitted request writes no refusal record")
        void admittedRequestWritesNoRefusalRecord() {
            boolean admitted = small.tryAdmit();

            assertTrue(admitted, "a request within the cap is admitted");
            LogAsserts.assertNoLogMessagePresent(TestLogLevel.WARN, "ApiSheriff-156");
        }

        private static String refusedRecord(EdgeAdmission.Refusal refusal) {
            return ApiSheriffLogMessages.WARN.ADMISSION_REFUSED.format(refusal.token(), refusal.description(),
                    Long.toString(EdgeAdmission.REFUSAL_WARN_INTERVAL.toSeconds()));
        }

        private static long warnCount(EdgeAdmission.Refusal refusal) {
            return TestLoggerFactory.getTestHandler()
                    .resolveLogMessagesContaining(TestLogLevel.WARN, refusedRecord(refusal)).size();
        }
    }

    /**
     * The held-answer sub-budget: an answer held back on a timer moves from the general pool to a
     * sub-budget of its own ({@link EdgeAdmission#tryEnterHold}), and every permit and the in-flight
     * count go back exactly once whichever of the hold and the end handler comes first. The admission
     * cap here is {@value #SMALL_CAP}, so the sub-budget is a single permit and every pool can be
     * exhausted and counted through the public API.
     */
    @Nested
    @DisplayName("the held-answer sub-budget")
    class HeldAnswerSubBudget {

        private final EdgeAdmission small = new EdgeAdmission(SMALL);

        @Test
        @DisplayName("entering a hold hands the general permit back and takes the one held permit")
        void holdEntryReturnsTheGeneralPermitAndTakesAHeldOne() {
            List<Admitted> admitted = admitAll(small, SMALL_CAP);
            boolean admittedWhileFull = small.tryAdmit();

            boolean held = small.tryEnterHold(admitted.getFirst().ctx());
            boolean admittedAfterTheHold = small.tryAdmit();
            boolean secondHeld = small.tryEnterHold(admitted.get(1).ctx());

            assertAll("a hold against a full general pool",
                    () -> assertEquals(1, SMALL.heldAnswerCap(), "precondition: a single held permit"),
                    () -> assertFalse(admittedWhileFull, "precondition: the general pool is exhausted"),
                    () -> assertTrue(held, "the first hold takes the held permit"),
                    () -> assertTrue(admittedAfterTheHold, "the held request's general permit is free again"),
                    () -> assertFalse(secondHeld, "the sub-budget's single permit is taken"));
        }

        @Test
        @DisplayName("a full sub-budget refuses the hold and returns no permit")
        void fullSubBudgetRefusesWithoutSideEffects() {
            List<Admitted> admitted = admitAll(small, SMALL_CAP);
            assertTrue(small.tryEnterHold(admitted.getFirst().ctx()), "precondition: the held permit is taken");
            assertTrue(small.tryAdmit(), "precondition: the returned general permit is taken again");

            boolean refused = small.tryEnterHold(admitted.get(1).ctx());
            boolean admittedAfterTheRefusal = small.tryAdmit();
            Admitted refusedRequest = admitted.get(1);
            small.releaseAdmission(refusedRequest.released());
            long admittedAfterItsRelease = countAdmissions(small, SMALL_CAP);

            assertAll("a refused hold",
                    () -> assertFalse(refused, "the full sub-budget refuses the hold"),
                    () -> assertFalse(admittedAfterTheRefusal, "the refused hold handed no general permit back"),
                    () -> assertEquals(1L, admittedAfterItsRelease,
                            "the refused request still holds exactly its one general permit, returned at its end"));
        }

        @Test
        @DisplayName("the end handler after a hold returns the held permit once and never a second general permit")
        void endAfterHoldReturnsEachPermitExactlyOnce() {
            Admitted first = admit(small);
            Admitted second = admit(small);
            assertTrue(small.tryEnterHold(first.ctx()), "precondition: the first request's answer is held");

            small.releaseAdmission(first.released());
            small.releaseAdmission(first.released());
            long generalPermitsFree = countAdmissions(small, SMALL_CAP);
            boolean heldPermitBack = small.tryEnterHold(second.ctx());

            assertAll("the release of a held request, run twice",
                    () -> assertTrue(first.released().released(), "the end handler takes the in-flight latch"),
                    () -> assertEquals(SMALL_CAP - 1L, generalPermitsFree,
                            "the second request holds one general permit; the held request's went back once"),
                    () -> assertTrue(heldPermitBack, "the held permit went back at the end of the held answer"));
        }

        @Test
        @DisplayName("a hold entered after the end handler ran gives its held permit straight back")
        void holdEnteredAfterTheEndLeavesNothingBehind() {
            Admitted late = admit(small);
            Admitted other = admit(small);
            small.releaseAdmission(late.released());

            boolean lateHold = small.tryEnterHold(late.ctx());
            long generalPermitsFree = countAdmissions(small, SMALL_CAP);
            boolean heldPermitFree = small.tryEnterHold(other.ctx());

            assertAll("a hold entered too late",
                    () -> assertTrue(lateHold, "the held permit is taken"),
                    () -> assertEquals(SMALL_CAP - 1L, generalPermitsFree,
                            "the late hold returned no general permit the end handler had already returned"),
                    () -> assertTrue(heldPermitFree, "the late hold gave its held permit straight back"));
        }

        @Test
        @DisplayName("the drain waits for a held answer, and a repeated release decrements the in-flight count once")
        void drainWaitsForAHeldAnswer() throws Exception {
            Admitted held = admit(small);
            Admitted other = admit(small);
            assertTrue(small.tryEnterHold(held.ctx()), "precondition: the answer is held");
            Thread drain = Thread.ofPlatform().daemon().start(small::drain);

            boolean returnedWhileHeld = drain.join(HELD);
            small.releaseAdmission(held.released());
            small.releaseAdmission(held.released());
            boolean returnedWithOtherInFlight = drain.join(HELD);
            small.releaseAdmission(other.released());
            boolean returnedAfterBoth = drain.join(PROMPT);

            assertAll("a drain over a held answer",
                    () -> assertFalse(returnedWhileHeld, "a held answer is still in flight, its permit swap aside"),
                    () -> assertFalse(returnedWithOtherInFlight,
                            "the repeated release decremented the in-flight count once, so the other request is waited for"),
                    () -> assertTrue(returnedAfterBoth, "the drain returns once both requests are released"));
        }

        @Test
        @DisplayName("a request whose release guards were never armed cannot enter a hold")
        void unarmedRequestCannotEnterAHold() {
            assertTrue(small.tryAdmit(), "precondition: admitted, but without armed release guards");
            RoutingContext unarmed = routingContext();

            assertThrows(IllegalStateException.class, () -> small.tryEnterHold(unarmed));
        }
    }

    /**
     * One source's share of the held-answer sub-budget: a hold for a request carrying
     * {@link EdgeAdmission#HELD_SOURCE_KEY} also takes a unit of that source's share, a used-up share
     * refuses the hold without touching any permit, and the unit goes back exactly once with the held
     * permit. The admission cap here is {@value #SHARED_CAP}: a held-answer sub-budget of 16 permits and
     * a share of 2.
     */
    @Nested
    @DisplayName("one source's share of the held-answer sub-budget")
    class HeldAnswerSourceShare {

        private static final int SHARED_CAP = 64;
        private static final EdgeHardeningOptions SHARED = new EdgeHardeningOptions(new EdgeHardeningConfig(SHARED_CAP, null));
        private static final String SOURCE = "198.51.100.7";
        private static final String OTHER_SOURCE = "198.51.100.8";

        private final EdgeAdmission shared = new EdgeAdmission(SHARED);

        @Test
        @DisplayName("a source takes its share and is then refused, while other sources and floor-only holds are not")
        void sourceIsRefusedPastItsShareOthersAreNot() {
            int share = SHARED.heldAnswerSourceShare();
            List<Admitted> fromSource = admitAll(shared, share + 1);
            fromSource.forEach(request -> request.ctx().put(EdgeAdmission.HELD_SOURCE_KEY, SOURCE));
            Admitted fromOther = admit(shared);
            fromOther.ctx().put(EdgeAdmission.HELD_SOURCE_KEY, OTHER_SOURCE);
            Admitted floorOnly = admit(shared);

            long heldWithinTheShare = fromSource.subList(0, share).stream()
                    .filter(request -> shared.tryEnterHold(request.ctx())).count();
            boolean exhaustedAtTheShare = shared.heldShareExhausted(SOURCE);
            boolean heldPastTheShare = shared.tryEnterHold(fromSource.get(share).ctx());
            boolean otherHeld = shared.tryEnterHold(fromOther.ctx());
            boolean floorOnlyHeld = shared.tryEnterHold(floorOnly.ctx());

            assertAll("holds against one source's share",
                    () -> assertEquals(2, share, "precondition: an eighth of the 16 held permits"),
                    () -> assertEquals(share, heldWithinTheShare, "every hold within the share is entered"),
                    () -> assertTrue(exhaustedAtTheShare, "the share is used up once it is all held"),
                    () -> assertFalse(heldPastTheShare, "the source's next hold is refused"),
                    () -> assertTrue(otherHeld, "another source keeps its own share"),
                    () -> assertFalse(shared.heldShareExhausted(OTHER_SOURCE), "the other source has room left"),
                    () -> assertTrue(floorOnlyHeld, "a hold carrying no source counts against no share"));
        }

        @Test
        @DisplayName("a share refusal hands no general permit back and takes no held permit")
        void shareRefusalTouchesNoPermit() {
            int share = SHARED.heldAnswerSourceShare();
            List<Admitted> fromSource = admitAll(shared, share + 1);
            fromSource.forEach(request -> request.ctx().put(EdgeAdmission.HELD_SOURCE_KEY, SOURCE));
            fromSource.subList(0, share).forEach(request -> assertTrue(shared.tryEnterHold(request.ctx()),
                    "precondition: the share is taken"));
            List<Admitted> rest = admitAll(shared, SHARED_CAP - (share + 1));

            boolean refused = shared.tryEnterHold(fromSource.get(share).ctx());
            long generalPermitsFree = countAdmissions(shared, SHARED_CAP);
            long heldPermitsFree = rest.stream().filter(request -> shared.tryEnterHold(request.ctx())).count();

            assertAll("a hold refused by the source's share",
                    () -> assertFalse(refused, "the hold past the share is refused"),
                    () -> assertEquals(share, generalPermitsFree,
                            "only the share holds gave their general permits back, the refused request none"),
                    () -> assertEquals(SHARED.heldAnswerCap() - (long) share, heldPermitsFree,
                            "the refusal took none of the held permits the share holds left"));
        }

        @Test
        @DisplayName("a held answer's end returns its share unit exactly once, and the source may hold again")
        void endReturnsTheShareUnitOnce() {
            int share = SHARED.heldAnswerSourceShare();
            List<Admitted> fromSource = admitAll(shared, share + 2);
            fromSource.forEach(request -> request.ctx().put(EdgeAdmission.HELD_SOURCE_KEY, SOURCE));
            fromSource.subList(0, share).forEach(request -> assertTrue(shared.tryEnterHold(request.ctx()),
                    "precondition: the share is taken"));
            Admitted ended = fromSource.getFirst();

            shared.releaseAdmission(ended.released());
            shared.releaseAdmission(ended.released());
            boolean exhaustedAfterTheEnd = shared.heldShareExhausted(SOURCE);
            boolean heldAgain = shared.tryEnterHold(fromSource.get(share).ctx());
            boolean heldPastTheShareAgain = shared.tryEnterHold(fromSource.get(share + 1).ctx());

            assertAll("the release of one of the source's held answers, run twice",
                    () -> assertFalse(exhaustedAfterTheEnd, "the ended answer's unit is back"),
                    () -> assertTrue(heldAgain, "the source may hold one more answer"),
                    () -> assertFalse(heldPastTheShareAgain,
                            "the repeated release returned the unit once, so the share is used up again"));
        }

        @Test
        @DisplayName("a hold refused by the full sub-budget gives the source's unit straight back")
        void fullSubBudgetReturnsTheShareUnit() {
            EdgeAdmission small = new EdgeAdmission(SMALL);
            Admitted floorOnly = admit(small);
            Admitted fromSource = admit(small);
            fromSource.ctx().put(EdgeAdmission.HELD_SOURCE_KEY, SOURCE);
            assertTrue(small.tryEnterHold(floorOnly.ctx()), "precondition: the single held permit is taken");

            boolean refused = small.tryEnterHold(fromSource.ctx());
            boolean exhaustedAfterTheRefusal = small.heldShareExhausted(SOURCE);
            small.releaseAdmission(floorOnly.released());
            boolean heldOnceAPermitIsFree = small.tryEnterHold(fromSource.ctx());

            assertAll("a sourced hold against a full sub-budget",
                    () -> assertEquals(1, SMALL.heldAnswerSourceShare(), "precondition: a share of one"),
                    () -> assertFalse(refused, "the full sub-budget refuses the hold"),
                    () -> assertFalse(exhaustedAfterTheRefusal, "the refusal left the source's unit unused"),
                    () -> assertTrue(heldOnceAPermitIsFree, "the source's share is whole again"));
        }
    }

    /**
     * The WebSocket relay sub-budget and the session tracking of a relay: each is taken on the pipeline's
     * thread while the end handler may release the request on the event loop, and whichever comes first,
     * nothing stays taken.
     */
    @Nested
    @DisplayName("WebSocket relay sub-budget — nothing stays taken when the request was released first")
    class WebSocketRelaySubBudget {

        private final EdgeAdmission small = new EdgeAdmission(SMALL);

        @Test
        @DisplayName("a relay permit asked for after the end handler ran is refused and given straight back")
        void relayPermitTakenAfterTheReleaseIsGivenBack() {
            Admitted left = admit(small);
            small.releaseAdmission(left.released());

            boolean lateRelay = small.tryAcquireWebSocketRelay(left.ctx());
            long relayPermitsFree = countRelayPermits(small);

            assertAll("an upgrade whose client left before the relay permit was taken",
                    () -> assertFalse(lateRelay, "no relay is opened for a request already released"),
                    () -> assertEquals(SMALL.webSocketRelayCap(), relayPermitsFree,
                            "the sub-budget is whole: the late permit went straight back"));
        }

        @Test
        @DisplayName("a relay permit taken before the release is returned by it, once")
        void relayPermitTakenBeforeTheReleaseIsReturnedOnce() {
            Admitted relayed = admit(small);

            boolean taken = small.tryAcquireWebSocketRelay(relayed.ctx());
            small.releaseAdmission(relayed.released());
            small.releaseAdmission(relayed.released());
            long relayPermitsFree = countRelayPermits(small);

            assertAll("a relay released twice",
                    () -> assertTrue(taken, "the relay permit is taken while the request is in flight"),
                    () -> assertEquals(SMALL.webSocketRelayCap(), relayPermitsFree,
                            "the release returned the relay permit exactly once"));
        }

        @Test
        @DisplayName("a session tracking recorded after the end handler ran is stopped at once")
        void sessionTrackingRecordedAfterTheReleaseIsStopped() {
            SessionRelayRegistry registry = new SessionRelayRegistry(1, Clock.systemUTC());
            Admitted left = admit(small);
            small.releaseAdmission(left.released());
            SessionRelayRegistry.Tracked tracked = registry.track("session-a", Instant.MAX).orElseThrow();

            small.trackSessionRelay(left.ctx(), tracked);

            assertTrue(registry.track("session-b", Instant.MAX).isPresent(),
                    "the registry's one place is free again: the late tracking was stopped");
        }

        @Test
        @DisplayName("a session tracking recorded before the release is stopped by it")
        void sessionTrackingRecordedBeforeTheReleaseIsStoppedByIt() {
            SessionRelayRegistry registry = new SessionRelayRegistry(1, Clock.systemUTC());
            Admitted relayed = admit(small);
            SessionRelayRegistry.Tracked tracked = registry.track("session-a", Instant.MAX).orElseThrow();
            small.trackSessionRelay(relayed.ctx(), tracked);
            boolean fullWhileTracked = registry.track("session-b", Instant.MAX).isEmpty();

            small.releaseAdmission(relayed.released());

            assertAll("a tracked relay",
                    () -> assertTrue(fullWhileTracked, "control: the tracking holds the registry's one place"),
                    () -> assertTrue(registry.track("session-b", Instant.MAX).isPresent(),
                            "the release stopped the tracking"));
        }

        @Test
        @DisplayName("a request that was never admitted can take no relay permit and track no relay")
        void unarmedRequestTakesNothing() {
            RoutingContext unarmed = routingContext();
            SessionRelayRegistry.Tracked untracked = SessionRelayRegistry.untracked();

            assertAll("a request without admission state",
                    () -> assertThrows(IllegalStateException.class, () -> small.tryAcquireWebSocketRelay(unarmed)),
                    () -> assertThrows(IllegalStateException.class,
                            () -> small.trackSessionRelay(unarmed, untracked)));
        }

        /** Takes relay permits on freshly admitted requests until one is refused; returns how many were free. */
        private static long countRelayPermits(EdgeAdmission admission) {
            long free = 0;
            while (admission.tryAdmit() && admission.tryAcquireWebSocketRelay(arm(admission))) {
                free++;
            }
            return free;
        }

        private static RoutingContext arm(EdgeAdmission admission) {
            RoutingContext ctx = routingContext();
            admission.armReleaseGuards(ctx);
            return ctx;
        }
    }

    /** Admits one request and arms its release guards, as the edge root does. */
    private static Admitted admit(EdgeAdmission admission) {
        assertTrue(admission.tryAdmit(), "precondition: the request is admitted");
        RoutingContext ctx = routingContext();
        return new Admitted(ctx, admission.armReleaseGuards(ctx));
    }

    private static List<Admitted> admitAll(EdgeAdmission admission, int count) {
        List<Admitted> admitted = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            admitted.add(admit(admission));
        }
        return admitted;
    }

    /** Tries {@code attempts} admissions and returns how many succeeded — the general permits that were free. */
    private static long countAdmissions(EdgeAdmission admission, int attempts) {
        return IntStream.range(0, attempts).filter(_ -> admission.tryAdmit()).count();
    }

    /**
     * An admitted request and its in-flight latch.
     *
     * @param ctx      the request's context, carrying its armed release guards
     * @param released the in-flight latch {@link EdgeAdmission#armReleaseGuards} returned
     */
    private record Admitted(RoutingContext ctx, EdgeAdmission.Admitted released) {
    }

    /**
     * A {@link RoutingContext} backed by a map for {@code get} and {@code put}, the only calls the
     * admission makes on it; every other call fails the test.
     */
    private static RoutingContext routingContext() {
        Map<String, Object> data = new HashMap<>();
        return (RoutingContext) Proxy.newProxyInstance(RoutingContext.class.getClassLoader(),
                new Class<?>[]{RoutingContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "get" -> data.get(args[0]);
                    case "put" -> {
                        data.put((String) args[0], args[1]);
                        yield proxy;
                    }
                    default -> throw new AssertionError("the admission release must not call " + method.getName());
                });
    }
}
