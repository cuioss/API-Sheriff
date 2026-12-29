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

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import de.cuioss.sheriff.gateway.ApiSheriffLogMessages;
import de.cuioss.sheriff.gateway.bff.session.SessionRelayRegistry;
import de.cuioss.tools.logging.CuiLogger;
import io.vertx.ext.web.RoutingContext;
import org.jspecify.annotations.Nullable;

/**
 * Admission into the edge and its drain on shutdown: three permit pools, the in-flight count, and the
 * bounded drain that waits for in-flight requests on {@code SIGTERM}.
 * <ol>
 *   <li>The general pool, sized by the {@linkplain EdgeHardeningOptions#admissionCap() admission cap}:
 *       every request is admitted under one of its permits before a virtual thread is dispatched.</li>
 *   <li>The {@linkplain EdgeHardeningOptions#webSocketRelayCap() WebSocket relay sub-budget}: an
 *       upgrade takes one of its permits <em>in addition to</em> its general permit and holds both for
 *       the relay's lifetime.</li>
 *   <li>The {@linkplain EdgeHardeningOptions#heldAnswerCap() held-answer sub-budget}: an answer about
 *       to be held back on a timer takes one of its permits <em>instead of</em> its general permit
 *       when one is free ({@link #tryEnterHold}), so an answer that took a held permit no longer
 *       occupies the general pool. An answer refused a held permit keeps its general permit for as
 *       long as it waits.</li>
 * </ol>
 * A request that hands its general permit back on entering a hold stays counted in flight until its
 * response ends, so the drain still waits for its held answer.
 * <p>
 * <strong>One source's share of the held-answer sub-budget.</strong> An answer the {@code delay} action
 * holds for a tripped source carries that source on its context ({@link #HELD_SOURCE_KEY}); entering
 * its hold also takes one unit of the source's
 * {@linkplain EdgeHardeningOptions#heldAnswerSourceShare() share}, and the unit is returned exactly
 * once, together with the held permit. A source whose share is used up is refused the hold, and
 * {@link #heldShareExhausted} lets the source gate refuse its further requests before admission. The
 * per-source counts live in a map that holds a source only while at least one of its held answers
 * waits, so it never holds more entries than the sub-budget has permits.
 * <p>
 * Thread-safe: the permits are semaphores, the in-flight count is atomic, the per-source counts are
 * updated atomically per key, the draining flag is volatile, and every per-request release is latched
 * so it happens exactly once — the general permit, the in-flight count and each sub-budget permit
 * behind a latch of its own. The volatile flag alone
 * does not keep a request from being admitted after the drain has finished; that guarantee comes from
 * the order of the accesses — {@link #tryAdmit()} publishes its claim before it reads the flag, and
 * {@link #drain()} sets the flag before it reads the in-flight count.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class EdgeAdmission {

    private static final CuiLogger LOGGER = new CuiLogger(EdgeAdmission.class);

    /** Holds the {@link Admitted} state of a request, stashed by the edge root's {@code handle} on the
     * event loop, before the virtual-thread hop, so a terminal path that runs <em>after</em> the hop —
     * where only the {@link RoutingContext} is in scope — can still release the permit exactly once. The
     * WebSocket relay is the one such path: a completed upgrade takes the connection over, so the HTTP
     * end handler never fires and {@code TerminalDispatch.dispatchWebSocket} must hand the relay its own
     * release callback. Nothing else of the admission lives on the context: the context's data is a plain
     * map, and the end handler on the event loop and the pipeline on its virtual thread would otherwise
     * read and write it at once. */
    public static final String ADMISSION_GUARD_KEY = "sheriff.admissionguard";
    /** Holds the source an answer held by the {@code delay} action is held for, stashed by
     * {@link SourceGate} before the answer is armed. A hold entered for a request carrying it counts
     * against that source's share of the held-answer sub-budget; a request without it — the uniform
     * {@code 404}'s floor alone — counts against no share. Written and read by the thread that writes
     * the answer, never by the end handler. */
    public static final String HELD_SOURCE_KEY = "sheriff.heldsource";
    private static final long DRAIN_POLL_INTERVAL_MILLIS = 50L;

    /**
     * The window within which {@link ApiSheriffLogMessages.WARN#ADMISSION_REFUSED} is logged at most
     * once per {@link Refusal reason}; every further refusal for that reason inside the window is a
     * {@code DEBUG} diagnostic.
     */
    public static final Duration REFUSAL_WARN_INTERVAL = Duration.ofSeconds(60);

    private static final long NEVER_WARNED = Long.MIN_VALUE;

    /**
     * Why {@link #tryAdmit()} refused a request. Each reason carries the fixed token and the fixed
     * description {@link ApiSheriffLogMessages.WARN#ADMISSION_REFUSED} logs; neither describes anything
     * the client sent.
     *
     * @since 1.0
     */
    public enum Refusal {

        /** Every permit of the general pool was in use. */
        CAP("cap", "every permit of edge_hardening.admission_cap is in use"),

        /** The edge drains for shutdown and admits nothing any more. */
        DRAINING("draining", "the gateway is shutting down and admits no further request");

        private final String token;
        private final String description;

        Refusal(String token, String description) {
            this.token = token;
            this.description = description;
        }

        /**
         * @return the fixed, lower-case token of this reason
         */
        public String token() {
            return token;
        }

        /**
         * @return the fixed description of this reason
         */
        public String description() {
            return description;
        }
    }

    private final EdgeHardeningOptions hardening;
    private final Semaphore admission;
    /**
     * The WebSocket relay sub-budget: acquired <em>in addition to</em> {@link #admission}, never
     * instead of it. A relay holds its general admission permit for the connection's whole lifetime,
     * so without this second bound a handful of long-lived relays would consume the general pool and
     * starve ordinary HTTP traffic — trading the permit leak for a slow squeeze.
     */
    private final Semaphore webSocketRelayAdmission;
    /**
     * The held-answer sub-budget: acquired <em>instead of</em> {@link #admission} by an answer that
     * waits on a timer, while one of its permits is free. Without it every held answer would keep its
     * general permit for the whole wait. Only the answers that took one of its permits are kept off
     * the general pool: once it is full, an answer refused a held permit waits under its general
     * permit, and the answers waiting at once stay within the admission cap plus this sub-budget.
     */
    private final Semaphore heldAnswerAdmission;
    /** How many answers held for one tripped source may wait at once. */
    private final int heldAnswerSourceShare;
    /** The held answers waiting per source; a source is present only while its count is positive. */
    private final ConcurrentMap<Object, Integer> heldPerSource = new ConcurrentHashMap<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final LongSupplier nanoClock;
    /** When each refusal reason was last logged at {@code WARN}, on {@link #nanoClock}. */
    private final Map<Refusal, AtomicLong> lastWarnNanos = new EnumMap<>(Refusal.class);
    private volatile boolean draining;

    /**
     * @param hardening the edge transport / admission bounds the three permit pools, the per-source
     *                  share of the held-answer sub-budget and the drain window are sized from
     */
    public EdgeAdmission(EdgeHardeningOptions hardening) {
        this(hardening, new Semaphore(Objects.requireNonNull(hardening, "hardening").admissionCap()));
    }

    /**
     * Takes the general permit pool from the caller, so that a test can act at the exact moment
     * {@link #tryAdmit()} takes a permit.
     *
     * @param hardening the bounds, as for the public constructor
     * @param admission the general permit pool, holding {@link EdgeHardeningOptions#admissionCap()} permits
     */
    EdgeAdmission(EdgeHardeningOptions hardening, Semaphore admission) {
        this(hardening, admission, System::nanoTime);
    }

    /**
     * Takes the clock of the refusal warn window from the caller as well, so that a test can move it.
     *
     * @param hardening the bounds, as for the public constructor
     * @param admission the general permit pool, holding {@link EdgeHardeningOptions#admissionCap()} permits
     * @param nanoClock the monotonic clock the {@link #REFUSAL_WARN_INTERVAL} window is measured on
     */
    EdgeAdmission(EdgeHardeningOptions hardening, Semaphore admission, LongSupplier nanoClock) {
        this.hardening = Objects.requireNonNull(hardening, "hardening");
        this.admission = Objects.requireNonNull(admission, "admission");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        for (Refusal refusal : Refusal.values()) {
            lastWarnNanos.put(refusal, new AtomicLong(NEVER_WARNED));
        }
        this.webSocketRelayAdmission = new Semaphore(hardening.webSocketRelayCap());
        this.heldAnswerAdmission = new Semaphore(hardening.heldAnswerCap());
        this.heldAnswerSourceShare = hardening.heldAnswerSourceShare();
    }

    /**
     * Admits one request: refused while the edge drains or once the admission cap is exhausted, so a
     * flood is answered {@code 503} rather than spawning unbounded virtual threads. An admitted
     * request holds one general permit and counts as in flight until {@link #releaseAdmission}.
     * <p>
     * The claim is published before the draining flag is read: the permit is acquired and the
     * in-flight count incremented first, and only then is {@code draining} checked. When the flag is
     * set, both are undone and the request is refused. {@link #drain()} does the mirror image — it sets
     * the flag and then reads the in-flight count. Because every one of these accesses is volatile or
     * atomic, the two sides cannot miss each other: either this method sees the flag and withdraws its
     * claim, or the drain sees the claim and waits for its release. Reading the flag first, as a
     * pre-check, would reopen the window in which a request passes the check, the drain reads zero in
     * flight and returns, and the request is admitted after the drain has finished.
     * <p>
     * A request refused this way holds a permit and an in-flight count for the moment between the
     * increment and the undo, so a concurrent drain may wait one poll interval longer; nothing is left
     * behind.
     * <p>
     * Every refusal is logged: {@link ApiSheriffLogMessages.WARN#ADMISSION_REFUSED} for the first refusal
     * of its {@link Refusal reason} in a {@link #REFUSAL_WARN_INTERVAL} window, a {@code DEBUG} line for
     * every further one. The caller answers the refused request {@code 503} and counts it; this class
     * holds no meter.
     *
     * @return {@code true} when the request was admitted
     */
    public boolean tryAdmit() {
        if (!admission.tryAcquire()) {
            logRefusal(Refusal.CAP);
            return false;
        }
        inFlight.incrementAndGet();
        if (draining) {
            inFlight.decrementAndGet();
            admission.release();
            logRefusal(Refusal.DRAINING);
            return false;
        }
        return true;
    }

    /**
     * Logs one refusal: at {@code WARN} when its reason's warn window is open, at {@code DEBUG}
     * otherwise. The last-warn time is advanced with a compare-and-set, so of two concurrent refusals
     * at most one wins the window. Neither line carries anything of the request.
     */
    private void logRefusal(Refusal refusal) {
        AtomicLong lastWarn = lastWarnNanos.get(refusal);
        long now = nanoClock.getAsLong();
        long last = lastWarn.get();
        boolean windowOpen = last == NEVER_WARNED || now - last >= REFUSAL_WARN_INTERVAL.toNanos();
        // A clock reading equal to the marker is stored one nanosecond later, so the marker never
        // stands for a warning that was written.
        if (windowOpen && lastWarn.compareAndSet(last, now == NEVER_WARNED ? now + 1 : now)) {
            LOGGER.warn(ApiSheriffLogMessages.WARN.ADMISSION_REFUSED, refusal.token(), refusal.description(),
                    Long.toString(REFUSAL_WARN_INTERVAL.toSeconds()));
        } else {
            LOGGER.debug("Request refused at admission (%s)", refusal.token());
        }
    }

    /**
     * Creates the {@link Admitted} state of a request {@link #tryAdmit()} has just admitted and stashes
     * it under {@link #ADMISSION_GUARD_KEY}. Called on the event loop, before the virtual-thread hop, so
     * the state is published to every later reader by that hop.
     *
     * @param ctx the admitted request
     * @return the request's admission state, which every release site hands to {@link #releaseAdmission}
     */
    public Admitted armReleaseGuards(RoutingContext ctx) {
        Admitted admitted = new Admitted();
        ctx.put(ADMISSION_GUARD_KEY, admitted);
        return admitted;
    }

    /**
     * Moves an admitted request whose answer is about to be held back on a timer from the general pool
     * to the held-answer sub-budget: one held permit is taken with a single atomic
     * {@link Semaphore#tryAcquire()}, recorded on the request's {@link Admitted} state — only on this
     * acquired path — and the request's general permit is returned at once, behind the general-permit
     * latch, so the end handler cannot return it a second time. The request stays counted in flight until
     * its response ends, so {@link #drain()} still waits for the held answer.
     * <p>
     * A request carrying a {@link #HELD_SOURCE_KEY} also takes one unit of that source's share first;
     * the unit is returned with the held permit, by the same latch.
     * <p>
     * When the sub-budget, or the source's share of it, is full nothing changes and {@code false} is
     * returned: the caller refuses the hold instead of holding, and the request keeps its general
     * permit.
     * <p>
     * A response that has already been released — its end handler ran before the hold was entered —
     * gives the held permit straight back, so a hold entered too late leaves nothing behind.
     *
     * @param ctx the admitted request whose answer is to be held
     * @return {@code true} when the held permit was taken and the general permit handed back;
     *         {@code false} when the held-answer sub-budget or the source's share of it is full
     * @throws IllegalStateException when the request carries no admission state — it was not admitted
     *                               through {@link #armReleaseGuards}
     */
    public boolean tryEnterHold(RoutingContext ctx) {
        Admitted admitted = ctx.get(ADMISSION_GUARD_KEY);
        if (admitted == null) {
            throw new IllegalStateException("A hold can only be entered by a request whose release guards were armed");
        }
        Object source = ctx.get(HELD_SOURCE_KEY);
        if (source != null && !tryTakeShare(source)) {
            return false;
        }
        if (!heldAnswerAdmission.tryAcquire()) {
            if (source != null) {
                returnShare(source);
            }
            return false;
        }
        admitted.heldShareSource.set(source);
        admitted.heldPermit.set(Admitted.TAKEN);
        returnGeneralPermit(admitted);
        if (admitted.released()) {
            // The response ended before the hold was entered; its release may have run before the held
            // permit was recorded, so the one taken here is returned now.
            releaseHeldAnswerPermit(admitted);
        }
        return true;
    }

    /**
     * Whether a source has used up its {@linkplain EdgeHardeningOptions#heldAnswerSourceShare() share}
     * of the held-answer sub-budget: as many of its answers as the share allows are waiting now. Read on
     * the event loop by the source gate before admission, so a tripped source's further requests are
     * refused there rather than processed and then refused a hold.
     *
     * @param source the source, as stashed under {@link #HELD_SOURCE_KEY}
     * @return {@code true} when no further answer held for {@code source} may wait now
     */
    public boolean heldShareExhausted(Object source) {
        Integer held = heldPerSource.get(source);
        return held != null && held >= heldAnswerSourceShare;
    }

    /**
     * Acquires the WebSocket relay sub-permit for an upgrade, <em>in addition to</em> the general
     * permit the request already holds, and records it on the request's {@link Admitted} state — only on
     * the acquired path, since every release site reads that record to decide whether there is a
     * sub-permit to return.
     * <p>
     * A request that has already been released — its client left, and the end handler ran, before the
     * upgrade got here — is refused, and the sub-permit taken for it is given straight back. Without
     * that, a dial that then failed would end a response that had ended already, no release would
     * follow, and the sub-permit would stay taken until restart.
     *
     * @param ctx the upgrade request
     * @return {@code true} when the sub-permit was acquired; {@code false} when the relay sub-budget
     *         is exhausted or the request has already been released
     * @throws IllegalStateException when the request carries no admission state — it was not admitted
     *                               through {@link #armReleaseGuards}
     */
    public boolean tryAcquireWebSocketRelay(RoutingContext ctx) {
        Admitted admitted = ctx.get(ADMISSION_GUARD_KEY);
        if (admitted == null) {
            throw new IllegalStateException("A relay can only be opened by a request whose release guards were armed");
        }
        if (!webSocketRelayAdmission.tryAcquire()) {
            return false;
        }
        admitted.relayPermit.set(Admitted.TAKEN);
        if (admitted.released()) {
            // Recorded first, read second: a release that runs from here on sees the record, and one
            // that ran before it is seen here.
            releaseWebSocketRelayPermit(admitted);
            return false;
        }
        return true;
    }

    /**
     * Records the handle a WebSocket upgrade is tracked under with the session it was let through with,
     * so that every site that returns the admission permit stops the tracking too (see
     * {@link #releaseAdmission}) and a tracked relay is released exactly where its permit is. A request
     * that has already been released has the tracking stopped at once.
     *
     * @param ctx          the upgrade request
     * @param sessionRelay the handle the session relay registry returned for it
     * @throws IllegalStateException when the request carries no admission state
     */
    public void trackSessionRelay(RoutingContext ctx, SessionRelayRegistry.Tracked sessionRelay) {
        Admitted admitted = ctx.get(ADMISSION_GUARD_KEY);
        if (admitted == null) {
            throw new IllegalStateException("A relay can only be tracked for a request whose release guards were armed");
        }
        admitted.sessionRelay.set(Objects.requireNonNull(sessionRelay, "sessionRelay"));
        if (admitted.released()) {
            sessionRelay.release();
        }
    }

    /**
     * Releases this request's admission permits and decrements the in-flight counter exactly once,
     * guarded by the request's in-flight latch so the normal end-handler path, the executor-rejection
     * rollback path and the WebSocket relay-teardown callback (see
     * {@code TerminalDispatch.dispatchWebSocket}) can all call it without double-counting.
     * <p>
     * The general permit and the WebSocket relay sub-permit are an ordered pair that must be returned
     * together: a request that acquired both would otherwise strand the sub-permit whenever the
     * general permit is released by a different site than the relay callback (the upstream-dial
     * failure ends the HTTP response, so the end handler gets there first). Both are therefore
     * released here, each behind its own idempotence latch.
     * <p>
     * A WebSocket relay tracked with its session stops being tracked here too, for the same reason: the
     * registry entry then leaves on every path the permit does — the relay's teardown, a failed client
     * upgrade, a failed upstream dial, a refused relay budget — and cannot outlive the relay.
     * <p>
     * A request whose answer was held returned its general permit at hold entry; the general-permit
     * latch it shares with {@link #tryEnterHold} keeps this method from returning it again, and the held
     * permit is returned here instead, behind its own latch.
     * <p>
     * <strong>The in-flight latch is set first, and every sub-permit is looked for after it.</strong> A
     * hold, a relay sub-permit or a session tracking taken concurrently is recorded before its taker reads
     * the latch. So either this method sees the record, or the taker sees the latch and gives back what
     * it took (see {@link #tryEnterHold}, {@link #tryAcquireWebSocketRelay} and
     * {@link #trackSessionRelay}); looking for a sub-permit before setting the latch would leave a gap in
     * which each side misses the other.
     *
     * @param admitted the request's admission state, as {@link #armReleaseGuards} returned it
     */
    public void releaseAdmission(Admitted admitted) {
        if (admitted.released.compareAndSet(false, true)) {
            returnGeneralPermit(admitted);
            inFlight.decrementAndGet();
        }
        SessionRelayRegistry.Tracked sessionRelay = admitted.sessionRelay.get();
        if (sessionRelay != null) {
            // Idempotent, and a no-op once the session itself has ended.
            sessionRelay.release();
        }
        releaseWebSocketRelayPermit(admitted);
        releaseHeldAnswerPermit(admitted);
    }

    /**
     * Stops admitting new requests and drains in-flight ones within the bounded
     * {@linkplain EdgeHardeningOptions#drainTimeoutMillis() drain window}, so the shutdown completes
     * cleanly within the Quarkus shutdown timeout. Returns early, with the interrupt flag restored,
     * when the waiting thread is interrupted.
     */
    public void drain() {
        draining = true;
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(hardening.drainTimeoutMillis());
        while (inFlight.get() > 0 && System.nanoTime() < deadline) {
            try {
                Thread.sleep(DRAIN_POLL_INTERVAL_MILLIS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        LOGGER.debug("Edge drain finished; in-flight=%s", inFlight.get());
    }

    /**
     * Returns the WebSocket relay sub-permit exactly once, and only for a request that actually
     * acquired one: a request that took none — an HTTP or gRPC request, or a refused upgrade — has
     * nothing to return.
     */
    private void releaseWebSocketRelayPermit(Admitted admitted) {
        if (admitted.relayPermit.compareAndSet(Admitted.TAKEN, Admitted.RETURNED)) {
            webSocketRelayAdmission.release();
        }
    }

    /**
     * Returns the held-answer sub-permit exactly once, and only for a request that actually acquired
     * one: an answer that was never held, or a hold that was refused, has nothing to return. A hold
     * entered for a request carrying a {@link #HELD_SOURCE_KEY} took a unit of that source's share with
     * the permit and recorded the source it took it from; that unit is returned behind the same latch,
     * to that source and never to whatever {@link #HELD_SOURCE_KEY} names by then.
     */
    private void releaseHeldAnswerPermit(Admitted admitted) {
        if (admitted.heldPermit.compareAndSet(Admitted.TAKEN, Admitted.RETURNED)) {
            heldAnswerAdmission.release();
            Object source = admitted.heldShareSource.get();
            if (source != null) {
                returnShare(source);
            }
        }
    }

    /**
     * Takes one unit of {@code source}'s share, atomically for that source.
     *
     * @return {@code true} when the unit was taken; {@code false} when the share is used up
     */
    private boolean tryTakeShare(Object source) {
        AtomicBoolean taken = new AtomicBoolean();
        heldPerSource.compute(source, (key, held) -> {
            int count = held == null ? 0 : held;
            if (count >= heldAnswerSourceShare) {
                return held;
            }
            taken.set(true);
            return count + 1;
        });
        return taken.get();
    }

    /** Returns one unit of {@code source}'s share; the source leaves the map with its last unit. */
    private void returnShare(Object source) {
        heldPerSource.computeIfPresent(source, (key, held) -> held > 1 ? held - 1 : null);
    }

    /** Returns the general admission permit exactly once, behind the request's general-permit latch. */
    private void returnGeneralPermit(Admitted admitted) {
        if (admitted.generalPermitReturned.compareAndSet(false, true)) {
            admission.release();
        }
    }

    /**
     * What one admitted request holds of the admission, and what it has given back. One instance is
     * created per request on the event loop ({@link #armReleaseGuards}) and then shared by the end
     * handler there and the pipeline on its virtual thread, so every member is atomic; the request's
     * context carries the instance and nothing else of the admission.
     * <p>
     * Opaque to callers but for {@link #released()}: only {@link EdgeAdmission} takes and returns permits.
     *
     * @since 1.0
     */
    public static final class Admitted {

        private static final int NOT_TAKEN = 0;
        private static final int TAKEN = 1;
        private static final int RETURNED = 2;

        /** The in-flight latch: set by the first {@link #releaseAdmission}. */
        private final AtomicBoolean released = new AtomicBoolean();
        /** Separate from {@link #released}: a held answer returns its general permit at hold entry while
         * the request stays in flight until its response ends. */
        private final AtomicBoolean generalPermitReturned = new AtomicBoolean();
        private final AtomicInteger relayPermit = new AtomicInteger(NOT_TAKEN);
        private final AtomicInteger heldPermit = new AtomicInteger(NOT_TAKEN);
        /** The source whose share unit was taken with the held permit, or {@code null}. */
        private final AtomicReference<@Nullable Object> heldShareSource = new AtomicReference<>();
        private final AtomicReference<SessionRelayRegistry.@Nullable Tracked> sessionRelay = new AtomicReference<>();

        private Admitted() {
            // created by armReleaseGuards only
        }

        /**
         * @return whether the request has been released: its response ended, its dispatch was refused or
         *         its relay was torn down
         */
        public boolean released() {
            return released.get();
        }
    }
}
