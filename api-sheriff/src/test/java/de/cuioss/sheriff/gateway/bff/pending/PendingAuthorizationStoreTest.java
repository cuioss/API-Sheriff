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
package de.cuioss.sheriff.gateway.bff.pending;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.stream.IntStream;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord.Widening;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.gateway.testsupport.SheriffDebugCapture;
import de.cuioss.sheriff.token.client.flow.FlowContext;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the D2b pending-authorization primitives: the bounded single-use
 * {@link InMemoryPendingAuthorizationStore} and its fair admission (expired records purged first, a
 * per-source cap with own-oldest eviction, refusal instead of foreign eviction at saturation), its
 * own-oldest eviction signal (every eviction counted, one {@code WARN} per eviction episode, ADR-0085), the
 * {@link PendingAuthorizationRecord} contract (single-use enforcement, TTL expiry, same-origin
 * return-URL validation, the login-versus-widening marker, the quota key), and the
 * security-critical cross-browser callback rejection (a valid {@code state} presented in a
 * browser without the matching binding cookie is refused).
 */
@EnableTestLogger(rootLevel = TestLogLevel.DEBUG)
@ExtendWith(SheriffDebugCapture.class)
class PendingAuthorizationStoreTest {

    private static final Instant T0 = Instant.parse("2026-07-23T10:00:00Z");
    private static final String GATEWAY_ORIGIN = "https://gw.example.com";
    private static final String SOURCE_A = "192.0.2.10";
    private static final String SOURCE_B = "198.51.100.20";
    private static final String SOURCE_C = "203.0.113.30";
    private static final int PER_SOURCE = InMemoryPendingAuthorizationStore.MAX_PENDING_PER_SOURCE;

    /** The event counter of a store whose test does not read the store's own events. */
    private static final Consumer<EventType> IGNORED_EVENTS = _ -> {
    };

    /** A store bounded to {@code maxEntries} whose own events this test does not read. */
    private static InMemoryPendingAuthorizationStore newStore(int maxEntries) {
        return new InMemoryPendingAuthorizationStore(maxEntries, IGNORED_EVENTS);
    }

    private static FlowContext flow() {
        return FlowContext.create(GATEWAY_ORIGIN + "/callback");
    }

    private static final List<String> REQUESTED_SCOPES = List.of("openid", "profile", "email", "orders:read");

    private static PendingAuthorizationRecord pendingRecord(String returnUrl, Instant createdAt) {
        return PendingAuthorizationRecord.create(flow(), returnUrl, REQUESTED_SCOPES, SOURCE_A, createdAt);
    }

    private static PendingAuthorizationRecord pendingFrom(String quotaKey, Instant createdAt) {
        return PendingAuthorizationRecord.create(flow(), "/app", REQUESTED_SCOPES, quotaKey, createdAt);
    }

    /** Consumes {@code pending} for its own flow's state — the callback the browser of that flow sends. */
    private static Optional<PendingAuthorizationRecord> consumeOwn(InMemoryPendingAuthorizationStore store,
            PendingAuthorizationRecord pending, Instant now) {
        return store.consume(pending.id(), pending.flowContext().state(), now);
    }

    /** Stores {@code count} records of {@code quotaKey} created and stored at {@code now}, oldest first. */
    private static List<PendingAuthorizationRecord> storeFrom(InMemoryPendingAuthorizationStore store,
            String quotaKey, int count, Instant now) {
        List<PendingAuthorizationRecord> stored = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            PendingAuthorizationRecord pending = pendingFrom(quotaKey, now);
            store.store(pending, now);
            stored.add(pending);
        }
        return stored;
    }

    @Nested
    @DisplayName("Bounded single-use in-memory store")
    class InMemoryStore {

        @Test
        @DisplayName("Should resolve a stored record exactly once (single-use consumption)")
        void shouldConsumeStoredRecordExactlyOnce() {
            InMemoryPendingAuthorizationStore store = newStore(16);
            PendingAuthorizationRecord stored = pendingRecord("/app", T0);
            store.store(stored, T0);

            Optional<PendingAuthorizationRecord> first = consumeOwn(store, stored, T0);
            Optional<PendingAuthorizationRecord> second = consumeOwn(store, stored, T0);

            assertTrue(first.isPresent(), "the first consumption resolves the record");
            assertEquals(stored.id(), first.get().id());
            assertTrue(second.isEmpty(), "single-use: the second consumption is refused");
        }

        @Test
        @DisplayName("Should consume a record only for its own state, leaving it untouched for another flow's state")
        void shouldConsumeOnlyForTheRecordsOwnState() {
            InMemoryPendingAuthorizationStore store = newStore(16);
            PendingAuthorizationRecord stored = pendingRecord("/app", T0);
            PendingAuthorizationRecord other = pendingRecord("/other", T0);
            store.store(stored, T0);
            store.store(other, T0);

            Optional<PendingAuthorizationRecord> foreign = store.consume(stored.id(), other.flowContext().state(), T0);
            Optional<PendingAuthorizationRecord> own = store.consume(stored.id(), stored.flowContext().state(), T0);

            assertTrue(foreign.isEmpty(), "another flow's state selects nothing under this id");
            assertTrue(own.isPresent(), "the mismatched attempt consumed nothing, so the record is still there");
            assertEquals(stored.id(), own.get().id());
            assertTrue(store.consume(other.id(), other.flowContext().state(), T0).isPresent(),
                    "the flow whose state was presented is untouched as well");
            assertEquals(0, store.size());
        }

        @Test
        @DisplayName("Should refuse a record consumed after its TTL has elapsed")
        void shouldRefuseExpiredRecord() {
            InMemoryPendingAuthorizationStore store = newStore(16);
            PendingAuthorizationRecord stored = pendingRecord("/app", T0);
            store.store(stored, T0);

            Instant afterTtl = T0.plus(PendingAuthorizationRecord.FIXED_TTL).plusSeconds(1);
            assertTrue(consumeOwn(store, stored, afterTtl).isEmpty(), "an expired record is refused");
        }

        @Test
        @DisplayName("Should resolve a record consumed within its TTL")
        void shouldResolveRecordWithinTtl() {
            InMemoryPendingAuthorizationStore store = newStore(16);
            PendingAuthorizationRecord stored = pendingRecord("/app", T0);
            store.store(stored, T0);

            assertTrue(consumeOwn(store, stored, T0.plusSeconds(1)).isPresent());
        }

        @Test
        @DisplayName("Should reject a null record or a null reference instant")
        void shouldRejectNullStoreArguments() {
            InMemoryPendingAuthorizationStore store = newStore(4);
            PendingAuthorizationRecord pending = pendingRecord("/app", T0);

            assertThrows(NullPointerException.class, () -> store.store(null, T0));
            assertThrows(NullPointerException.class, () -> store.store(pending, null));
            assertEquals(0, store.size(), "a rejected call stores nothing");
        }

        @Test
        @DisplayName("Should return empty for an unknown record id")
        void shouldReturnEmptyForUnknownId() {
            InMemoryPendingAuthorizationStore store = newStore(4);
            assertTrue(store.consume("nonexistent", "any-state", T0).isEmpty());
        }

        @Test
        @DisplayName("Should reject a non-positive capacity bound")
        void shouldRejectNonPositiveCapacity() {
            assertThrows(IllegalArgumentException.class, () -> newStore(0));
            assertThrows(IllegalArgumentException.class, () -> newStore(-1));
        }

        @Test
        @DisplayName("Should reject a missing event counter")
        void shouldRejectNullEventCounter() {
            assertThrows(NullPointerException.class, () -> new InMemoryPendingAuthorizationStore(4, null));
        }
    }

    @Nested
    @DisplayName("Fair admission — one source's flood never displaces another source's live record")
    class FairAdmission {

        @Test
        @DisplayName("Should keep source B's live record through a source-A flood beyond the global bound")
        void shouldKeepOtherSourceRecordThroughFlood() {
            int capacity = PER_SOURCE + 44;
            InMemoryPendingAuthorizationStore store = newStore(capacity);
            PendingAuthorizationRecord victim = pendingFrom(SOURCE_B, T0);
            store.store(victim, T0);

            List<PendingAuthorizationRecord> flood = storeFrom(store, SOURCE_A, capacity * 3, T0);

            assertEquals(PER_SOURCE + 1, store.size(),
                    "the flooding source holds only its own share; the store never grows past it");
            assertTrue(consumeOwn(store, victim, T0).isPresent(),
                    "the other source's live record survives a flood three times the global bound");
            assertTrue(consumeOwn(store, flood.getLast(), T0).isPresent(), "the newest flood record is kept");
        }

        @Test
        @DisplayName("Should purge every expired record before admitting a new one")
        void shouldPurgeExpiredRecordsFirst() {
            InMemoryPendingAuthorizationStore store = newStore(3);
            // The two older records are still live when the third is stored and expired by T0.
            Instant longAgo = T0.minus(PendingAuthorizationRecord.FIXED_TTL).minusSeconds(10);
            Instant recently = T0.minusSeconds(20);
            PendingAuthorizationRecord expiredA = pendingFrom(SOURCE_A, longAgo);
            PendingAuthorizationRecord expiredB = pendingFrom(SOURCE_B, longAgo);
            PendingAuthorizationRecord live = pendingFrom(SOURCE_C, recently);
            store.store(expiredA, longAgo);
            store.store(expiredB, longAgo);
            store.store(live, recently);
            PendingAuthorizationRecord incoming = pendingFrom(SOURCE_A, T0);

            store.store(incoming, T0);

            assertEquals(2, store.size(), "both expired records are gone, not only the one a single slot needs");
            assertTrue(consumeOwn(store, live, T0).isPresent(), "the live record is never evicted");
            assertTrue(consumeOwn(store, incoming, T0).isPresent());
        }

        @Test
        @DisplayName("Should purge an expired record stored behind a younger live one")
        void shouldPurgeExpiredRecordBehindYoungerLiveOne() {
            InMemoryPendingAuthorizationStore store = newStore(2);
            // createdAt is stamped before the push and the record is stored after it, so a login started
            // earlier can be stored later: insertion order is not createdAt order.
            Instant startedLater = T0.plusSeconds(60);
            PendingAuthorizationRecord younger = pendingFrom(SOURCE_A, startedLater);
            PendingAuthorizationRecord older = pendingFrom(SOURCE_B, T0);
            store.store(younger, startedLater);
            store.store(older, startedLater);
            Instant olderExpired = older.expiresAt();
            PendingAuthorizationRecord incoming = pendingFrom(SOURCE_C, olderExpired);

            assertDoesNotThrow(() -> store.store(incoming, olderExpired),
                    "the expired record frees its place although a live record was stored before it");

            assertEquals(2, store.size(), "the expired record was purged and the net-new record admitted");
            assertTrue(consumeOwn(store, older, olderExpired).isEmpty(), "the expired record is gone");
            assertTrue(consumeOwn(store, younger, olderExpired).isPresent(), "the live record is never evicted");
            assertTrue(consumeOwn(store, incoming, olderExpired).isPresent());
        }

        @Test
        @DisplayName("Should keep every index consistent when a record id is stored again")
        void shouldStayConsistentWhenIdIsStoredAgain() {
            InMemoryPendingAuthorizationStore store = newStore(10_000);
            PendingAuthorizationRecord earlier = pendingFrom(SOURCE_A, T0);
            Instant restoredAt = T0.plusSeconds(60);
            PendingAuthorizationRecord reused = PendingAuthorizationRecord.builder()
                    .id(earlier.id())
                    .flowContext(flow())
                    .returnUrl("/app")
                    .requestedScopes(Set.copyOf(REQUESTED_SCOPES))
                    .createdAt(restoredAt)
                    .ttl(PendingAuthorizationRecord.FIXED_TTL)
                    .quotaKey(SOURCE_B)
                    .build();
            store.store(earlier, T0);
            store.store(reused, restoredAt);
            Instant earlierExpired = earlier.expiresAt();
            PendingAuthorizationRecord incoming = pendingFrom(SOURCE_C, earlierExpired);

            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> store.store(incoming, earlierExpired),
                    "the replaced record's expiry entry must not stall the purge of the next store call");
            List<PendingAuthorizationRecord> fromA = storeFrom(store, SOURCE_A, PER_SOURCE, earlierExpired);

            assertEquals(PER_SOURCE + 2, store.size(),
                    "the re-stored id is held once, and source A holds exactly its quota beside it");
            assertTrue(consumeOwn(store, reused, earlierExpired).isPresent(),
                    "the live re-stored record survives both the purge and source A filling its quota");
            assertTrue(consumeOwn(store, fromA.getFirst(), earlierExpired).isPresent(),
                    "the replaced record no longer counts against source A, so A evicted none of its own");
            assertTrue(consumeOwn(store, incoming, earlierExpired).isPresent());
        }

        @Test
        @DisplayName("Should refuse a net-new record at capacity and leave every live record in place")
        void shouldRefuseAtSaturation() {
            InMemoryPendingAuthorizationStore store = newStore(3);
            PendingAuthorizationRecord fromA = pendingFrom(SOURCE_A, T0);
            PendingAuthorizationRecord fromB = pendingFrom(SOURCE_B, T0);
            PendingAuthorizationRecord fromC = pendingFrom(SOURCE_C, T0);
            store.store(fromA, T0);
            store.store(fromB, T0);
            store.store(fromC, T0);
            PendingAuthorizationRecord refused = pendingFrom("2001:db8::", T0);

            GatewayException thrown = assertThrows(GatewayException.class, () -> store.store(refused, T0));

            assertEquals(EventType.PENDING_AUTHORIZATION_SATURATED, thrown.getEventType());
            assertEquals(503, thrown.getEventType().httpStatus());
            assertEquals(3, store.size(), "nothing was evicted to make room");
            assertAll("every live record survives the refusal",
                    () -> assertTrue(consumeOwn(store, fromA, T0).isPresent()),
                    () -> assertTrue(consumeOwn(store, fromB, T0).isPresent()),
                    () -> assertTrue(consumeOwn(store, fromC, T0).isPresent()),
                    () -> assertTrue(consumeOwn(store, refused, T0).isEmpty(), "the refused record is not stored"));
        }

        @Test
        @DisplayName("Should let a source over its quota evict only its own oldest record")
        void shouldEvictOwnOldestOverQuota() {
            InMemoryPendingAuthorizationStore store = newStore(10_000);
            PendingAuthorizationRecord other = pendingFrom(SOURCE_B, T0);
            store.store(other, T0);
            List<PendingAuthorizationRecord> own = storeFrom(store, SOURCE_A, PER_SOURCE, T0);
            PendingAuthorizationRecord overQuota = pendingFrom(SOURCE_A, T0);

            store.store(overQuota, T0);

            assertEquals(PER_SOURCE + 1, store.size(), "the over-quota record caused no net growth");
            assertTrue(consumeOwn(store, own.getFirst(), T0).isEmpty(), "the source's own oldest record was evicted");
            assertTrue(consumeOwn(store, own.get(1), T0).isPresent(), "only the single oldest record was evicted");
            assertTrue(consumeOwn(store, overQuota, T0).isPresent());
            assertTrue(consumeOwn(store, other, T0).isPresent(), "the other source's record is untouched");
        }

        @Test
        @DisplayName("Should let a source at its quota replace its own oldest record while the store is saturated")
        void shouldReplaceOwnOldestAtSaturation() {
            InMemoryPendingAuthorizationStore store = newStore(PER_SOURCE + 1);
            PendingAuthorizationRecord other = pendingFrom(SOURCE_B, T0);
            store.store(other, T0);
            List<PendingAuthorizationRecord> own = storeFrom(store, SOURCE_A, PER_SOURCE, T0);
            PendingAuthorizationRecord replacing = pendingFrom(SOURCE_A, T0);

            assertDoesNotThrow(() -> store.store(replacing, T0),
                    "a source at its quota displaces its own record, so saturation does not refuse it");

            assertEquals(PER_SOURCE + 1, store.size());
            assertTrue(consumeOwn(store, other, T0).isPresent(), "the other source's record is not evicted");
            assertTrue(consumeOwn(store, own.getFirst(), T0).isEmpty(), "the source's own oldest made room");
            assertTrue(consumeOwn(store, replacing, T0).isPresent());
        }

        @Test
        @DisplayName("Should release a source's slot when one of its records is consumed")
        void shouldReleaseSlotOnConsume() {
            InMemoryPendingAuthorizationStore store = newStore(PER_SOURCE + 1);
            PendingAuthorizationRecord other = pendingFrom(SOURCE_B, T0);
            store.store(other, T0);
            List<PendingAuthorizationRecord> own = storeFrom(store, SOURCE_A, PER_SOURCE, T0);
            assertTrue(consumeOwn(store, own.get(PER_SOURCE / 2), T0).isPresent(), "precondition: one slot freed");
            PendingAuthorizationRecord intoFreedSlot = pendingFrom(SOURCE_A, T0);
            PendingAuthorizationRecord overQuota = pendingFrom(SOURCE_A, T0);

            store.store(intoFreedSlot, T0);
            boolean oldestKeptAfterFreedSlot = store.size() == PER_SOURCE + 1;
            store.store(overQuota, T0);

            assertTrue(oldestKeptAfterFreedSlot, "the record filling the freed slot evicted nothing");
            assertTrue(consumeOwn(store, other, T0).isPresent(),
                    "with the slot released the source evicts its own oldest, never the other source's record");
            assertTrue(consumeOwn(store, own.getFirst(), T0).isEmpty(),
                    "the second record over the freed slot displaced the source's own oldest");
            assertTrue(consumeOwn(store, own.get(1), T0).isPresent(), "only one own record was displaced");
            assertTrue(consumeOwn(store, intoFreedSlot, T0).isPresent());
            assertTrue(consumeOwn(store, overQuota, T0).isPresent());
        }

        @Test
        @DisplayName("Should keep a refused source free to store again once a record frees up")
        void shouldAdmitAgainAfterConsume() {
            InMemoryPendingAuthorizationStore store = newStore(1);
            PendingAuthorizationRecord first = pendingFrom(SOURCE_A, T0);
            store.store(first, T0);
            PendingAuthorizationRecord refused = pendingFrom(SOURCE_B, T0);
            GatewayException thrown = assertThrows(GatewayException.class, () -> store.store(refused, T0));
            assertEquals(EventType.PENDING_AUTHORIZATION_SATURATED, thrown.getEventType(),
                    "precondition: the store is saturated");
            consumeOwn(store, first, T0);
            PendingAuthorizationRecord retried = pendingFrom(SOURCE_B, T0);

            store.store(retried, T0);

            assertTrue(consumeOwn(store, retried, T0).isPresent(), "the retry is admitted into the freed capacity");
        }
    }

    @Nested
    @DisplayName("Saturation logging — one WARN per episode, no request data")
    class SaturationLogging {

        private List<LogRecord> saturationWarnings() {
            String identifier = BffLogMessages.WARN.PENDING_AUTHORIZATION_STORE_SATURATED.resolveIdentifierString();
            return SheriffDebugCapture.capturedRecords().stream()
                    .filter(captured -> Level.WARNING.equals(captured.getLevel()))
                    .filter(captured -> SheriffDebugCapture.rendered(captured).contains(identifier))
                    .toList();
        }

        private List<LogRecord> storeRecords() {
            return SheriffDebugCapture.capturedRecords().stream()
                    .filter(captured -> InMemoryPendingAuthorizationStore.class.getName()
                            .equals(captured.getLoggerName()))
                    .toList();
        }

        @Test
        @DisplayName("Should log the WARN once per saturation episode and again for the next episode")
        void shouldLogOncePerEpisode() {
            InMemoryPendingAuthorizationStore store = newStore(1);
            PendingAuthorizationRecord held = pendingFrom(SOURCE_A, T0);
            store.store(held, T0);

            IntStream.range(0, 3).forEach(attempt -> {
                PendingAuthorizationRecord refused = pendingFrom(SOURCE_B, T0);
                assertThrows(GatewayException.class, () -> store.store(refused, T0));
            });
            int firstEpisode = saturationWarnings().size();
            long debugRefusals = storeRecords().stream().filter(captured -> Level.FINE.equals(captured.getLevel()))
                    .count();
            consumeOwn(store, held, T0);
            store.store(pendingFrom(SOURCE_C, T0), T0);
            PendingAuthorizationRecord nextEpisode = pendingFrom(SOURCE_B, T0);
            assertThrows(GatewayException.class, () -> store.store(nextEpisode, T0));

            assertEquals(1, firstEpisode, "three refusals of one episode log the WARN once");
            assertEquals(2, debugRefusals, "the further refusals of the episode stay at DEBUG");
            assertEquals(2, saturationWarnings().size(),
                    "draining below half the capacity ends the episode, so the next saturation warns again");
        }

        @Test
        @DisplayName("Should re-arm the WARN only after the store drained below half its capacity")
        void shouldReArmOnlyBelowHalfCapacity() {
            InMemoryPendingAuthorizationStore store = newStore(4);
            List<PendingAuthorizationRecord> held = new ArrayList<>(storeFrom(store, SOURCE_A, 4, T0));
            PendingAuthorizationRecord firstRefused = pendingFrom(SOURCE_B, T0);
            assertThrows(GatewayException.class, () -> store.store(firstRefused, T0));
            int afterFirstRefusal = saturationWarnings().size();

            consumeOwn(store, held.removeFirst(), T0);
            held.addAll(storeFrom(store, SOURCE_A, 1, T0));
            PendingAuthorizationRecord refusedAfterOneFreedSlot = pendingFrom(SOURCE_B, T0);
            assertThrows(GatewayException.class, () -> store.store(refusedAfterOneFreedSlot, T0));
            int afterOneFreedSlot = saturationWarnings().size();

            consumeOwn(store, held.removeFirst(), T0);
            consumeOwn(store, held.removeFirst(), T0);
            held.addAll(storeFrom(store, SOURCE_A, 2, T0));
            PendingAuthorizationRecord refusedAfterDrainToHalf = pendingFrom(SOURCE_B, T0);
            assertThrows(GatewayException.class, () -> store.store(refusedAfterDrainToHalf, T0));
            int afterDrainToHalf = saturationWarnings().size();

            consumeOwn(store, held.removeFirst(), T0);
            consumeOwn(store, held.removeFirst(), T0);
            consumeOwn(store, held.removeFirst(), T0);
            storeFrom(store, SOURCE_A, 3, T0);
            PendingAuthorizationRecord refusedAfterDrainBelowHalf = pendingFrom(SOURCE_B, T0);
            assertThrows(GatewayException.class, () -> store.store(refusedAfterDrainBelowHalf, T0));
            int afterDrainBelowHalf = saturationWarnings().size();

            assertAll("the latch re-arms by hysteresis, not on a single freed slot",
                    () -> assertEquals(1, afterFirstRefusal, "the first refusal of the episode warns"),
                    () -> assertEquals(1, afterOneFreedSlot,
                            "a freed slot refilled by one insert is the same episode, so no second WARN"),
                    () -> assertEquals(1, afterDrainToHalf, "a store drained to exactly half is still the same episode"),
                    () -> assertEquals(2, afterDrainBelowHalf,
                            "a store drained below half its capacity ends the episode, so the next saturation warns"));
        }

        @Test
        @DisplayName("Should log neither the quota key, the state, the nonce nor the record id")
        void shouldLogNoRequestData() {
            InMemoryPendingAuthorizationStore store = newStore(1);
            PendingAuthorizationRecord held = pendingFrom(SOURCE_A, T0);
            store.store(held, T0);
            PendingAuthorizationRecord refused = pendingFrom(SOURCE_B, T0);

            PendingAuthorizationRecord laterRefused = pendingFrom(SOURCE_C, T0);
            assertThrows(GatewayException.class, () -> store.store(refused, T0));
            assertThrows(GatewayException.class, () -> store.store(laterRefused, T0));

            assertEquals(1, saturationWarnings().size(), "precondition: the saturation WARN was logged");
            SheriffDebugCapture.assertDebugIsCaptured(InMemoryPendingAuthorizationStore.class);
            List<String> lines = storeRecords().stream().map(SheriffDebugCapture::rendered).toList();
            Map<String, String> requestData = Map.of(
                    "refused quota key", SOURCE_B,
                    "held quota key", SOURCE_A,
                    "later quota key", SOURCE_C,
                    "state", refused.flowContext().state(),
                    "nonce", refused.flowContext().nonce(),
                    "refused record id", refused.id(),
                    "held record id", held.id());
            assertAll("no request data in a store log record of any level", requestData.entrySet().stream()
                    .map(datum -> (Executable) () -> assertEquals(0,
                            lines.stream().filter(line -> line.contains(datum.getValue())).count(),
                            "log records carrying the " + datum.getKey())));
        }
    }

    @Nested
    @DisplayName("Own-oldest eviction signal — counted every time, one WARN per episode, no request data")
    class OwnOldestEvictionSignal {

        private static final int OVER_SHARE = 3;
        private static final int BELOW_HALF_SHARE = PER_SOURCE / 2 - 1;

        private List<LogRecord> evictionWarnings() {
            // The number is written out so that renumbering the record turns these assertions red.
            String identifier = "ApiSheriff-154";
            return SheriffDebugCapture.capturedRecords().stream()
                    .filter(captured -> Level.WARNING.equals(captured.getLevel()))
                    .filter(captured -> SheriffDebugCapture.rendered(captured).contains(identifier))
                    .toList();
        }

        private List<LogRecord> storeRecords() {
            return SheriffDebugCapture.capturedRecords().stream()
                    .filter(captured -> InMemoryPendingAuthorizationStore.class.getName()
                            .equals(captured.getLoggerName()))
                    .toList();
        }

        private long evictionDebugLines() {
            return storeRecords().stream()
                    .filter(captured -> Level.FINE.equals(captured.getLevel()))
                    .filter(captured -> SheriffDebugCapture.rendered(captured).contains("oldest record was evicted"))
                    .count();
        }

        /** Stores one more record of the full source {@code held} belongs to, which evicts its oldest. */
        private void evictOwnOldest(InMemoryPendingAuthorizationStore store, List<PendingAuthorizationRecord> held) {
            assertEquals(PER_SOURCE, held.size(), "precondition: the source holds its full share");
            PendingAuthorizationRecord incoming = pendingFrom(held.getFirst().quotaKey(), T0);
            store.store(incoming, T0);
            held.removeFirst();
            held.add(incoming);
        }

        /** Consumes the oldest of {@code held} until {@code remaining} records are left. */
        private void consumeDownTo(InMemoryPendingAuthorizationStore store, List<PendingAuthorizationRecord> held,
                int remaining) {
            while (held.size() > remaining) {
                assertTrue(consumeOwn(store, held.removeFirst(), T0).isPresent(), "precondition: the record is live");
            }
        }

        @Test
        @DisplayName("Should count every own-oldest eviction and log the WARN once, DEBUG for the rest")
        void shouldCountEveryEvictionAndWarnOnce() {
            List<EventType> counted = new ArrayList<>();
            InMemoryPendingAuthorizationStore store = new InMemoryPendingAuthorizationStore(10_000, counted::add);
            storeFrom(store, SOURCE_A, PER_SOURCE, T0);
            List<EventType> countedUpToShare = List.copyOf(counted);
            int warningsUpToShare = evictionWarnings().size();

            storeFrom(store, SOURCE_A, OVER_SHARE, T0);

            assertAll("each eviction is counted, the episode warns once",
                    () -> assertEquals(List.of(), countedUpToShare,
                            "filling a source's share up to the cap evicts nothing, so nothing is counted"),
                    () -> assertEquals(0, warningsUpToShare, "no eviction, no WARN"),
                    () -> assertEquals(
                            Collections.nCopies(OVER_SHARE, EventType.PENDING_AUTHORIZATION_OWN_OLDEST_EVICTED),
                            counted, "every own-oldest eviction is counted once, under its own event"),
                    () -> assertEquals(1, evictionWarnings().size(), "the evictions of one episode log the WARN once"),
                    () -> assertEquals(OVER_SHARE - 1, evictionDebugLines(),
                            "the further evictions of the episode stay at DEBUG"),
                    () -> assertEquals(PER_SOURCE, store.size(), "the evictions caused no net growth"));
        }

        @Test
        @DisplayName("Should count nothing when a net-new record is refused at saturation")
        void shouldCountNothingOnSaturationRefusal() {
            List<EventType> counted = new ArrayList<>();
            InMemoryPendingAuthorizationStore store = new InMemoryPendingAuthorizationStore(1, counted::add);
            store.store(pendingFrom(SOURCE_A, T0), T0);
            PendingAuthorizationRecord refused = pendingFrom(SOURCE_B, T0);

            assertThrows(GatewayException.class, () -> store.store(refused, T0));

            assertTrue(counted.isEmpty(), "a refusal is the saturation event, not an own-oldest eviction");
            assertEquals(0, evictionWarnings().size(), "a refusal logs no eviction WARN");
        }

        @Test
        @DisplayName("Should keep the episode open while any source holds half its share, and re-arm once none does")
        void shouldReArmOnlyOnceNoSourceHoldsHalfItsShare() {
            List<EventType> counted = new ArrayList<>();
            InMemoryPendingAuthorizationStore store = new InMemoryPendingAuthorizationStore(10_000, counted::add);
            List<PendingAuthorizationRecord> fromA = new ArrayList<>(storeFrom(store, SOURCE_A, PER_SOURCE, T0));
            evictOwnOldest(store, fromA);
            int afterFirstEviction = evictionWarnings().size();

            consumeDownTo(store, fromA, PER_SOURCE - 1);
            fromA.addAll(storeFrom(store, SOURCE_A, 1, T0));
            evictOwnOldest(store, fromA);
            int afterOneFreedSlot = evictionWarnings().size();

            List<PendingAuthorizationRecord> fromB = new ArrayList<>(storeFrom(store, SOURCE_B, PER_SOURCE / 2, T0));
            consumeDownTo(store, fromA, BELOW_HALF_SHARE);
            fromA.addAll(storeFrom(store, SOURCE_A, PER_SOURCE - fromA.size(), T0));
            evictOwnOldest(store, fromA);
            int whileOtherSourceHoldsHalf = evictionWarnings().size();

            consumeDownTo(store, fromB, BELOW_HALF_SHARE);
            consumeDownTo(store, fromA, BELOW_HALF_SHARE);
            fromA.addAll(storeFrom(store, SOURCE_A, PER_SOURCE - fromA.size(), T0));
            evictOwnOldest(store, fromA);
            int afterNoSourceHeldHalf = evictionWarnings().size();

            assertAll("the eviction latch re-arms by hysteresis over every source's share",
                    () -> assertEquals(1, afterFirstEviction, "the first eviction of the episode warns"),
                    () -> assertEquals(1, afterOneFreedSlot,
                            "a source freeing one slot and refilling it stays in the episode, so no second WARN"),
                    () -> assertEquals(1, whileOtherSourceHoldsHalf,
                            "another source still holds half its share, so the episode stays open"),
                    () -> assertEquals(2, afterNoSourceHeldHalf,
                            "once no source holds half its share the episode ends, so the next eviction warns"),
                    () -> assertEquals(4, counted.size(), "every eviction is counted, whether it warned or not"));
        }

        @Test
        @DisplayName("Should log neither the quota key, the state, the nonce nor a record id on eviction")
        void shouldLogNoRequestDataOnEviction() {
            InMemoryPendingAuthorizationStore store = newStore(10_000);
            List<PendingAuthorizationRecord> fromA = new ArrayList<>(storeFrom(store, SOURCE_A, PER_SOURCE, T0));
            PendingAuthorizationRecord firstEvicted = fromA.getFirst();
            evictOwnOldest(store, fromA);
            PendingAuthorizationRecord secondEvicted = fromA.getFirst();
            evictOwnOldest(store, fromA);
            PendingAuthorizationRecord incoming = fromA.getLast();

            assertEquals(1, evictionWarnings().size(), "precondition: the eviction WARN was logged");
            assertEquals(1, evictionDebugLines(), "precondition: the further eviction was logged at DEBUG");
            List<String> lines = storeRecords().stream().map(SheriffDebugCapture::rendered).toList();
            Map<String, String> requestData = Map.of(
                    "quota key", SOURCE_A,
                    "state", incoming.flowContext().state(),
                    "nonce", incoming.flowContext().nonce(),
                    "first evicted record id", firstEvicted.id(),
                    "second evicted record id", secondEvicted.id(),
                    "incoming record id", incoming.id());
            assertAll("no request data in an eviction log record of any level", requestData.entrySet().stream()
                    .map(datum -> (Executable) () -> assertEquals(0,
                            lines.stream().filter(line -> line.contains(datum.getValue())).count(),
                            "log records carrying the " + datum.getKey())));
        }
    }

    @Nested
    @DisplayName("Cross-browser callback rejection (binding cookie required)")
    class CrossBrowserRejection {

        @Test
        @DisplayName("Should refuse a callback that carries no binding cookie even with a stored record")
        void shouldRefuseCallbackWithoutBindingCookie() {
            InMemoryPendingAuthorizationStore store = newStore(8);
            BindingCookieCodec codec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
            PendingAuthorizationRecord stored = pendingRecord("/app", T0);
            store.store(stored, T0);

            // A different browser presents a valid 'state' but carries no binding cookie.
            assertTrue(codec.readBindings(null).isEmpty(),
                    "no binding cookie -> no record id -> the callback resolves no record");

            // The record is untouched — only the originating browser can consume it.
            assertTrue(consumeOwn(store, stored, T0).isPresent(),
                    "the cookie-less cross-browser callback never consumed the record");
        }

        @Test
        @DisplayName("Should resolve the record for the originating browser that carries the binding cookie")
        void shouldResolveForOriginatingBrowser() {
            InMemoryPendingAuthorizationStore store = newStore(8);
            BindingCookieCodec codec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
            PendingAuthorizationRecord stored = pendingRecord("/app", T0);
            store.store(stored, T0);

            String cookieHeader = codec.toSetCookieHeader(stored.id(), null).split(";", 2)[0];
            List<BindingCookieCodec.Binding> bindings = codec.readBindings(cookieHeader);

            assertEquals(1, bindings.size());
            assertTrue(store.consume(bindings.getFirst().recordId(), stored.flowContext().state(), T0).isPresent(),
                    "the originating browser's binding cookie resolves the record");
        }
    }

    @Nested
    @DisplayName("Record contract")
    class RecordContract {

        @Test
        @DisplayName("Should generate a distinct, non-blank unguessable id per record")
        void shouldGenerateDistinctIds() {
            assertNotEquals(PendingAuthorizationRecord.newId(), PendingAuthorizationRecord.newId());
            assertFalse(PendingAuthorizationRecord.newId().isBlank());
        }

        @Test
        @DisplayName("Should wrap the engine FlowContext and expose the gateway fields")
        void shouldWrapFlowContextAndGatewayFields() {
            FlowContext flow = flow();
            PendingAuthorizationRecord pending = PendingAuthorizationRecord.create(flow, "/dashboard",
                    REQUESTED_SCOPES, SOURCE_B, T0);

            assertSame(flow, pending.flowContext(), "the record wraps the engine DTO, never re-invents it");
            assertEquals("/dashboard", pending.returnUrl());
            assertEquals(Set.copyOf(REQUESTED_SCOPES), pending.requestedScopes());
            assertEquals(SOURCE_B, pending.quotaKey(), "the record carries the requester's quota key");
            assertEquals(T0, pending.createdAt());
            assertEquals(PendingAuthorizationRecord.FIXED_TTL, pending.ttl());
            assertEquals(T0.plus(PendingAuthorizationRecord.FIXED_TTL), pending.expiresAt());
        }

        @Test
        @DisplayName("Should retain the requested scope set through the store")
        void shouldRetainRequestedScopesThroughStore() {
            InMemoryPendingAuthorizationStore store = newStore(4);
            PendingAuthorizationRecord stored = pendingRecord("/app", T0);
            store.store(stored, T0);

            PendingAuthorizationRecord consumed = consumeOwn(store, stored, T0).orElseThrow();

            assertEquals(Set.copyOf(REQUESTED_SCOPES), consumed.requestedScopes(),
                    "the callback reads the requested set back as its fallback for the session's active scopes");
        }

        @Test
        @DisplayName("Should collapse duplicated requested scopes and hold them immutably")
        void shouldNormalizeRequestedScopes() {
            List<String> requested = new ArrayList<>(List.of("openid", "orders:read", "openid"));
            PendingAuthorizationRecord pending = PendingAuthorizationRecord.create(flow(), "/app", requested, SOURCE_A,
                    T0);
            requested.add("profile");

            assertEquals(Set.of("openid", "orders:read"), pending.requestedScopes(),
                    "duplicates collapse and later changes to the caller's collection do not leak in");
            Set<String> held = pending.requestedScopes();
            assertThrows(UnsupportedOperationException.class, () -> held.add("email"));
        }

        @Test
        @DisplayName("Should accept an empty requested scope set")
        void shouldAcceptEmptyRequestedScopes() {
            PendingAuthorizationRecord pending = PendingAuthorizationRecord.create(flow(), "/app", List.of(), SOURCE_A,
                    T0);

            assertTrue(pending.requestedScopes().isEmpty());
        }

        @Test
        @DisplayName("Should treat the TTL boundary as expired (inclusive)")
        void shouldTreatTtlBoundaryAsExpired() {
            PendingAuthorizationRecord pending = pendingRecord("/app", T0);
            assertFalse(pending.isExpired(pending.expiresAt().minusNanos(1)));
            assertTrue(pending.isExpired(pending.expiresAt()), "expiry is inclusive of the boundary");
        }

        @Test
        @DisplayName("Should reject a null mandatory component")
        void shouldRejectNullComponents() {
            Duration ttl = Duration.ofMinutes(1);
            FlowContext flow = flow();
            Set<String> scopes = Set.of("openid");
            assertThrows(NullPointerException.class,
                    () -> new PendingAuthorizationRecord(null, flow, "/a", scopes, T0, ttl, SOURCE_A, null));
            assertThrows(NullPointerException.class,
                    () -> new PendingAuthorizationRecord("id", null, "/a", scopes, T0, ttl, SOURCE_A, null));
            assertThrows(NullPointerException.class,
                    () -> new PendingAuthorizationRecord("id", flow, null, scopes, T0, ttl, SOURCE_A, null));
            assertThrows(NullPointerException.class,
                    () -> new PendingAuthorizationRecord("id", flow, "/a", null, T0, ttl, SOURCE_A, null),
                    "the requested scope set is mandatory — the callback falls back to it");
            assertThrows(NullPointerException.class,
                    () -> new PendingAuthorizationRecord("id", flow, "/a", scopes, null, ttl, SOURCE_A, null));
            assertThrows(NullPointerException.class,
                    () -> new PendingAuthorizationRecord("id", flow, "/a", scopes, T0, null, SOURCE_A, null));
            assertThrows(NullPointerException.class,
                    () -> new PendingAuthorizationRecord("id", flow, "/a", scopes, T0, ttl, null, null),
                    "the quota key is mandatory — the store counts every record under one");
            assertThrows(NullPointerException.class,
                    () -> PendingAuthorizationRecord.create(flow, "/a", null, SOURCE_A, T0));
            assertThrows(NullPointerException.class,
                    () -> PendingAuthorizationRecord.create(flow, "/a", scopes, null, T0));
        }

        @Test
        @DisplayName("Should accept an absent widening marker — a plain login record")
        void shouldAcceptAbsentWidening() {
            PendingAuthorizationRecord pending = new PendingAuthorizationRecord("id", flow(), "/a", Set.of("openid"),
                    T0, PendingAuthorizationRecord.FIXED_TTL, SOURCE_A, null);

            assertNull(pending.widening());
        }

        @Test
        @DisplayName("Should create a plain login record without a widening marker")
        void shouldCreateLoginWithoutWidening() {
            assertNull(pendingRecord("/app", T0).widening(), "create(...) always yields a plain login");
        }

        @Test
        @DisplayName("Should render neither the id, the quota key nor the flow secrets in toString")
        void shouldRedactToString() {
            FlowContext flow = flow();
            PendingAuthorizationRecord login = PendingAuthorizationRecord.create(flow, "/app", REQUESTED_SCOPES,
                    SOURCE_B, T0);
            PendingAuthorizationRecord widening = PendingAuthorizationRecord.createWidening(flow(), "/orders",
                    REQUESTED_SCOPES, new Widening("user-sub-1", Widening.Attempt.SILENT, Widening.Landing.OPENER,
                            Widening.Purpose.SCOPE, null),
                    SOURCE_C, T0);

            String rendered = login.toString();
            String renderedWidening = widening.toString();

            assertAll("only createdAt, ttl and the widening flag are rendered",
                    () -> assertFalse(rendered.contains(login.id()), "the binding-cookie id is never rendered"),
                    () -> assertFalse(renderedWidening.contains(widening.id()),
                            "the binding-cookie id is never rendered"),
                    () -> assertFalse(rendered.contains("id="), "no id field is rendered at all"),
                    () -> assertTrue(rendered.contains(T0.toString()), "createdAt is rendered"),
                    () -> assertTrue(rendered.contains(PendingAuthorizationRecord.FIXED_TTL.toString()),
                            "the ttl is rendered"),
                    () -> assertTrue(rendered.contains("widening=false"), "a plain login renders no widening"),
                    () -> assertTrue(renderedWidening.contains("widening=true"), "a widening is flagged"),
                    () -> assertFalse(rendered.contains(SOURCE_B), "the quota key is never rendered"),
                    () -> assertFalse(renderedWidening.contains(SOURCE_C), "the quota key is never rendered"),
                    () -> assertFalse(renderedWidening.contains("user-sub-1"), "the widening subject is not rendered"),
                    () -> assertFalse(rendered.contains(flow.state()), "the state is never rendered"),
                    () -> assertFalse(rendered.contains(flow.nonce()), "the nonce is never rendered"),
                    () -> assertFalse(rendered.contains(flow.pkceChallenge().codeVerifier()),
                            "the PKCE verifier is never rendered"),
                    () -> assertFalse(rendered.contains("flowContext"), "the flow context is not rendered at all"));
        }
    }

    @Nested
    @DisplayName("Widening record")
    class WideningRecord {

        private static final String SUBJECT = "user-sub-1";
        /** The {@code acr_values} / {@code max_age} an RFC 9470 step-up record carries. */
        private static final StepUpChallenge DEMAND = new StepUpChallenge("urn:example:gold", 300);

        private static Widening widening(Widening.Attempt attempt) {
            return new Widening(SUBJECT, attempt, Widening.Landing.NAVIGATION, Widening.Purpose.SCOPE, null);
        }

        /** The demand a widening of {@code purpose} carries: the step-up's, or none for a scope widening. */
        private static @Nullable StepUpChallenge demandFor(Widening.Purpose purpose) {
            return purpose == Widening.Purpose.AUTHENTICATION ? DEMAND : null;
        }

        @ParameterizedTest(name = "landing {0}, purpose {1} round-trips through the store")
        @CsvSource({"NAVIGATION, SCOPE", "OPENER, SCOPE", "OPENER, AUTHENTICATION"})
        @DisplayName("Should round-trip a widening record through the store with its subject, attempt, landing, purpose and demand")
        void shouldRoundTripWideningRecord(Widening.Landing landing, Widening.Purpose purpose) {
            InMemoryPendingAuthorizationStore store = newStore(4);
            FlowContext flow = flow();
            Widening marker = new Widening(SUBJECT, Widening.Attempt.SILENT, landing, purpose, demandFor(purpose));
            PendingAuthorizationRecord stored = PendingAuthorizationRecord.createWidening(flow, "/orders",
                    REQUESTED_SCOPES, marker, SOURCE_C, T0);
            store.store(stored, T0);

            PendingAuthorizationRecord consumed = consumeOwn(store, stored, T0.plusSeconds(1)).orElseThrow();

            assertEquals(marker, consumed.widening(),
                    "the callback reads the live identity, the attempt, the landing and the purpose back");
            assertSame(flow, consumed.flowContext());
            assertEquals("/orders", consumed.returnUrl());
            assertEquals(Set.copyOf(REQUESTED_SCOPES), consumed.requestedScopes());
            assertEquals(SOURCE_C, consumed.quotaKey(), "a widening record is counted under its requester too");
            assertEquals(PendingAuthorizationRecord.FIXED_TTL, consumed.ttl(),
                    "a widening record expires as fast as a login record");
            assertTrue(consumeOwn(store, stored, T0).isEmpty(), "a widening record is single-use too");
        }

        @Test
        @DisplayName("Should record the interactive attempt and a fresh id per widening record")
        void shouldRecordInteractiveAttempt() {
            PendingAuthorizationRecord silent = PendingAuthorizationRecord.createWidening(flow(), "/orders",
                    REQUESTED_SCOPES, widening(Widening.Attempt.SILENT), SOURCE_A, T0);
            PendingAuthorizationRecord interactive = PendingAuthorizationRecord.createWidening(flow(), "/orders",
                    REQUESTED_SCOPES, widening(Widening.Attempt.INTERACTIVE), SOURCE_A, T0);

            assertEquals(Widening.Attempt.INTERACTIVE, interactive.widening().attempt());
            assertNotEquals(silent.id(), interactive.id());
        }

        @Test
        @DisplayName("Should reject a widening marker without a subject, an attempt, a landing or a purpose")
        void shouldRejectIncompleteWidening() {
            FlowContext flow = flow();
            Widening complete = widening(Widening.Attempt.SILENT);

            assertThrows(NullPointerException.class, () -> new Widening(null, Widening.Attempt.SILENT,
                    Widening.Landing.NAVIGATION, Widening.Purpose.SCOPE, null));
            assertThrows(NullPointerException.class,
                    () -> new Widening(SUBJECT, null, Widening.Landing.NAVIGATION, Widening.Purpose.SCOPE, null));
            assertThrows(NullPointerException.class,
                    () -> new Widening(SUBJECT, Widening.Attempt.SILENT, null, Widening.Purpose.SCOPE, null));
            assertThrows(NullPointerException.class,
                    () -> new Widening(SUBJECT, Widening.Attempt.SILENT, Widening.Landing.NAVIGATION, null, null));
            assertThrows(NullPointerException.class, () -> PendingAuthorizationRecord.createWidening(flow,
                    "/orders", REQUESTED_SCOPES, null, SOURCE_A, T0));
            assertThrows(NullPointerException.class, () -> PendingAuthorizationRecord.createWidening(flow,
                    "/orders", null, complete, SOURCE_A, T0));
            assertThrows(NullPointerException.class, () -> PendingAuthorizationRecord.createWidening(flow,
                    "/orders", REQUESTED_SCOPES, complete, null, T0));
        }

        @Test
        @DisplayName("Should reject a step-up without a demand and a scope widening with one")
        void shouldRejectADemandThatDoesNotMatchThePurpose() {
            assertThrows(IllegalArgumentException.class, () -> new Widening(SUBJECT, Widening.Attempt.INTERACTIVE,
                            Widening.Landing.OPENER, Widening.Purpose.AUTHENTICATION, null),
                    "a step-up without a demand would merge its result unverified");
            assertThrows(IllegalArgumentException.class, () -> new Widening(SUBJECT, Widening.Attempt.SILENT,
                            Widening.Landing.NAVIGATION, Widening.Purpose.SCOPE, DEMAND),
                    "a scope widening demands no authentication");
        }

        @Test
        @DisplayName("Should carry every component but the attempt over to another attempt")
        void shouldCarryEverythingButTheAttempt() {
            Widening silent = new Widening(SUBJECT, Widening.Attempt.SILENT, Widening.Landing.OPENER,
                    Widening.Purpose.AUTHENTICATION, DEMAND);

            assertEquals(new Widening(SUBJECT, Widening.Attempt.INTERACTIVE, Widening.Landing.OPENER,
                    Widening.Purpose.AUTHENTICATION, DEMAND), silent.withAttempt(Widening.Attempt.INTERACTIVE));
        }

        @Test
        @DisplayName("Should count a step-up widening record against the per-source cap of 256 like a login")
        void shouldCountAStepUpWideningAgainstThePerSourceCap() {
            int cap = InMemoryPendingAuthorizationStore.MAX_PENDING_PER_SOURCE;
            InMemoryPendingAuthorizationStore store = new InMemoryPendingAuthorizationStore(cap * 2, _ -> {
            });
            PendingAuthorizationRecord stepUp = PendingAuthorizationRecord.createWidening(flow(), "/",
                    REQUESTED_SCOPES, new Widening(SUBJECT, Widening.Attempt.INTERACTIVE, Widening.Landing.OPENER,
                            Widening.Purpose.AUTHENTICATION, DEMAND),
                    SOURCE_A, T0);
            store.store(stepUp, T0);
            for (int i = 1; i < cap; i++) {
                store.store(PendingAuthorizationRecord.create(flow(), "/app", REQUESTED_SCOPES, SOURCE_A, T0), T0);
            }
            assertEquals(cap, store.size(), "precondition: the step-up record and the logins fill the source's share");
            PendingAuthorizationRecord oneTooMany = PendingAuthorizationRecord.create(flow(), "/app",
                    REQUESTED_SCOPES, SOURCE_A, T0);

            store.store(oneTooMany, T0);

            assertAll("the step-up record is the source's oldest, so the source's next record evicts it",
                    () -> assertEquals(cap, store.size(), "one source never holds more than its share"),
                    () -> assertTrue(consumeOwn(store, stepUp, T0).isEmpty(),
                            "the step-up record was counted under its source and evicted as its oldest"),
                    () -> assertTrue(consumeOwn(store, oneTooMany, T0).isPresent(),
                            "the newest record of the source is admitted"));
        }
    }

    @Nested
    @DisplayName("Return-URL same-origin validation")
    class ReturnUrlValidation {

        @ParameterizedTest(name = "same-origin return URL \"{0}\" is accepted")
        @ValueSource(strings = {"/", "/dashboard", "/app/page?x=1", "https://gw.example.com/app",
                "https://gw.example.com:443/app", "HTTPS://GW.EXAMPLE.COM/app"})
        @DisplayName("Should accept a gateway-relative path or a same-origin absolute URL")
        void shouldAcceptSameOrigin(String returnUrl) {
            assertTrue(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE));
        }

        @ParameterizedTest(name = "off-origin return URL \"{0}\" is rejected")
        @ValueSource(strings = {"//evil.example.com", "https://evil.example.com/app",
                "https://gw.example.com:8443/app", "http://gw.example.com/app", "javascript:alert(1)"})
        @DisplayName("Should reject a schema-relative, cross-origin, or non-http(s) return URL")
        void shouldRejectOffOrigin(String returnUrl) {
            assertFalse(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE));
        }

        @ParameterizedTest(name = "backslash-authority return URL \"{0}\" is rejected")
        @ValueSource(strings = {"/\\evil.example.com", "/\\/evil.example.com", "\\evil.example.com",
                "\\\\evil.example.com", "/app\\x"})
        @DisplayName("Should reject a backslash-authority return URL (browsers normalize \\ to /)")
        void shouldRejectBackslashAuthority(String returnUrl) {
            assertFalse(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE),
                    "a backslash the browser normalizes to / must never yield a protocol-relative open redirect");
        }

        @ParameterizedTest(name = "control-character return URL \"{0}\" is rejected")
        @ValueSource(strings = {"/\t/evil.example.com", "/\n/evil.example.com", "/\r/evil.example.com",
                "/\t\t/evil.example.com", "/app\0", "https://gw.example.com/\t/app"})
        @DisplayName("Should reject a return URL carrying a control character (browsers strip tab/newline)")
        void shouldRejectControlCharacters(String returnUrl) {
            assertFalse(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE),
                    "a tab or newline the browser strips must never yield a protocol-relative open redirect");
        }

        @Test
        @DisplayName("Should reject a null or blank return URL")
        void shouldRejectNullOrBlank() {
            assertFalse(PendingAuthorizationRecord.sameOrigin(null, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE));
            assertFalse(PendingAuthorizationRecord.sameOrigin("   ", GATEWAY_ORIGIN, PathParameterPolicy.REFUSE));
        }

        /**
         * The path spellings the shared {@code LocationPathReview} refuses and the earlier,
         * private {@code sameOrigin} check admitted (issue #323): the encoded separators in both cases,
         * double encoding, and the dot segments in their {@code %2E}/{@code %2e} and literal spellings.
         * Each is a path only; the tests below put it on the gateway-relative form and on the
         * same-origin absolute form.
         */
        static Stream<String> reviewRefusedPaths() {
            return Stream.of("/%2F%2Fevil.example.com", "/%2f%2fevil.example.com", "/app/x%2Fy", "/app/x%2fy",
                    "/%5Cevil.example.com", "/%5cevil.example.com", "/%252F%252Fevil.example.com",
                    "/%2E%2E/admin", "/%2e%2e/admin", "/app/%2E/b", "/app/%2e/b", "/app/./b", "/app/../admin",
                    "/app/..");
        }

        @ParameterizedTest(name = "review-refused gateway-relative return URL \"{0}\" is rejected")
        @MethodSource("reviewRefusedPaths")
        @DisplayName("Should reject a gateway-relative return URL whose path the shared Location review refuses")
        void shouldRejectReviewRefusedRelativePath(String path) {
            assertFalse(PendingAuthorizationRecord.sameOrigin(path, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE),
                    "an encoded separator, double encoding or dot segment in the path is refused exactly as "
                            + "the redirect action and the upstream Location mapping refuse it");
        }

        @ParameterizedTest(name = "review-refused same-origin absolute return URL with path \"{0}\" is rejected")
        @MethodSource("reviewRefusedPaths")
        @DisplayName("Should reject a same-origin absolute return URL whose path the shared Location review refuses")
        void shouldRejectReviewRefusedAbsolutePath(String path) {
            String returnUrl = GATEWAY_ORIGIN + path;

            assertFalse(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE),
                    "the origin matches, but the path is one the shared review refuses");
        }

        /**
         * A matrix parameter in the path follows the caller's policy, in the literal and in both
         * percent-encoded spellings; a {@code ;} after the {@code ?} is never the path's. The spellings
         * are literals on purpose.
         */
        @ParameterizedTest(name = "matrix-parameter return URL \"{0}\" follows the policy")
        @ValueSource(strings = {"/app;jsessionid=0A1B/page", "/app%3Bv=1/page", "/app%3bv=1/page?x=1",
                "https://gw.example.com/app;v=1", "https://gw.example.com/app%3Bv=1#top"})
        @DisplayName("Should reject a matrix parameter under REFUSE and accept it under ADMIT")
        void shouldFollowThePolicyForAMatrixParameter(String returnUrl) {
            assertAll(returnUrl,
                    () -> assertFalse(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN,
                            PathParameterPolicy.REFUSE), "the gateway would answer a request for it 400"),
                    () -> assertTrue(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN,
                            PathParameterPolicy.ADMIT), "a lenient gateway serves the path"));
        }

        @ParameterizedTest(name = "return URL \"{0}\" is rejected although path parameters are admitted")
        @ValueSource(strings = {"//evil.example.com;x", "https://evil.example.com/app;v=1", "/app;x/../admin",
                "/app/..;/admin", "/app;x%2fy", "/\\evil.example.com;x"})
        @DisplayName("Should keep every other refusal under ADMIT")
        void shouldKeepEveryOtherRefusalUnderAdmit(String returnUrl) {
            assertFalse(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.ADMIT),
                    "admitting the ';' relaxes no origin guard");
        }

        @ParameterizedTest(name = "return URL \"{0}\" is accepted under either policy")
        @ValueSource(strings = {"/app/items?a=1;b=2", "/app/items?next=%3B"})
        @DisplayName("Should accept a ';' in the query under either policy")
        void shouldAcceptASemicolonInTheQuery(String returnUrl) {
            assertAll(returnUrl,
                    () -> assertTrue(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN,
                            PathParameterPolicy.REFUSE)),
                    () -> assertTrue(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN,
                            PathParameterPolicy.ADMIT)));
        }

        @ParameterizedTest(name = "review-refused path before a query or fragment \"{0}\" is rejected")
        @ValueSource(strings = {"/%2F%2Fevil.example.com?next=/app", "/app/../admin#top",
                "https://gw.example.com/%5Cevil.example.com?x=1"})
        @DisplayName("Should reject a refused path even when a query or fragment follows it")
        void shouldRejectReviewRefusedPathBeforeQuery(String returnUrl) {
            assertFalse(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE));
        }

        @ParameterizedTest(name = "path-only scope: return URL \"{0}\" is accepted")
        @ValueSource(strings = {"/app/items?next=%2Fx", "/app/items?next=%5Cx", "/app/items?next=%252F",
                "/app/items#%2F%2Fx", "/app/items?next=/../x", "https://gw.example.com/app/items?next=%2Fx",
                "https://gw.example.com", "https://gw.example.com?next=%2Fx",
                "https://gw.example.com/app/v1.2/file.txt", "/app/.well-known"})
        @DisplayName("Should accept an encoded value outside the path and dot runs that are not dot segments")
        void shouldAcceptReviewOutsideThePath(String returnUrl) {
            assertTrue(PendingAuthorizationRecord.sameOrigin(returnUrl, GATEWAY_ORIGIN, PathParameterPolicy.REFUSE),
                    "the review is scoped to the path: a query or fragment cannot form an authority");
        }
    }
}
