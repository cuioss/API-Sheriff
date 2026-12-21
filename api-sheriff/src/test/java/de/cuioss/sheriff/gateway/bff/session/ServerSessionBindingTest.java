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
package de.cuioss.sheriff.gateway.bff.session;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.bff.session.SessionBinding.BoundSession;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding.DestroyResult;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding.IdpDestruction;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding.PersistResult;
import de.cuioss.sheriff.gateway.bff.session.SessionStore.DestroyOutcome;
import de.cuioss.sheriff.gateway.bff.session.SessionStore.ReplaceOutcome;
import de.cuioss.sheriff.gateway.testsupport.Awaits;
import lombok.experimental.Delegate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Tests for {@link ServerSessionBinding} — the regression net proving the seam adapter carries the
 * {@link SessionStore} semantics through unchanged: the opaque-handle cookie on bind, the
 * replace-in-place on persist (no destroy-then-create window), the lazy TTL eviction on resolve, and
 * the O(1) {@code sid}/{@code sub} destruction with its {@code SUPPORTED} capability.
 * <p>
 * It also pins the rule that keeps a terminated session terminated: persist updates a session the
 * store still holds and never creates one, so after a destroy by identity, by {@code sid} or by
 * {@code sub} it reports the session gone and nothing resolves. Bind stays the creating write.
 * <p>
 * And it pins the rule that keeps a widening a widening: persist writes only over the record the
 * caller names as its basis, so after a re-issuing write replaced that record it reports the update
 * superseded and the widened record stays. A re-issue that changed the handle alone does not
 * supersede, because the handle is store-side state, not a component of the record. The
 * {@code ConditionalDestroy} cases pin the same rule for the destruction a refused refresh makes: it
 * removes the session only while the store holds the record the caller read.
 * <p>
 * The cookie value is an opaque handle the binding mints, never the session id. The
 * {@code ReissuingWrite} cases cover the write of a step-up or a widening — a new cookie value, the
 * previous one resolving nothing, the same session — and the {@code IdleDeadline} cases the idle
 * timeout the store behind the binding enforces.
 */
class ServerSessionBindingTest {

    private static final Instant NOW = Instant.parse("2026-07-27T10:00:00Z");
    private static final Duration SESSION_TTL = Duration.ofHours(8);
    private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(30);
    private static final String SUB = "user-sub-1";
    private static final String SID = "idp-session-1";
    private static final Set<String> GRANTED_SCOPES = Set.of("openid", "profile", "orders:read");
    private static final String TERMINATIONS =
            "de.cuioss.sheriff.gateway.bff.session.ServerSessionBindingTest#terminations";

    private InMemorySessionStore store;
    private SessionCookieCodec cookieCodec;
    private ServerSessionBinding binding;

    @BeforeEach
    void setUp() {
        store = new InMemorySessionStore(16, IDLE_TIMEOUT, Integer.MAX_VALUE, sessionId -> {
        });
        cookieCodec = new SessionCookieCodec(SessionCookieCodec.DEFAULT_COOKIE_NAME, SESSION_TTL);
        binding = new ServerSessionBinding(store, cookieCodec);
    }

    private static SessionRecord session(String sessionId, String accessToken) {
        return SessionRecord.builder()
                .sessionId(sessionId)
                .accessToken(accessToken)
                .idToken("raw-id-token")
                .sub(SUB)
                .sid(SID)
                .expiresAt(NOW.plus(SESSION_TTL))
                .build();
    }

    private static SessionRecord scopedSession(String sessionId, String accessToken, Set<String> activeScopes,
            Set<String> grantedScopes) {
        return SessionRecord.builder()
                .sessionId(sessionId)
                .accessToken(accessToken)
                .idToken("raw-id-token")
                .sub(SUB)
                .sid(SID)
                .expiresAt(NOW.plus(SESSION_TTL))
                .activeScopes(activeScopes)
                .grantedScopes(grantedScopes)
                .build();
    }

    private static String cookieHeaderFor(String cookieValue) {
        return SessionCookieCodec.DEFAULT_COOKIE_NAME + "=" + cookieValue;
    }

    /** The request {@code Cookie} header a browser sends back for the single cookie a write returned. */
    private static String requestCookieOf(BoundSession bound) {
        assertEquals(1, bound.setCookieHeaders().size(), "the write returned exactly one session cookie");
        String setCookie = bound.setCookieHeaders().getFirst();
        return setCookie.substring(0, setCookie.indexOf(';'));
    }

    /** The cookie handle carried by the single cookie a write returned. */
    private String handleOf(BoundSession bound) {
        return cookieCodec.readCookieHandle(requestCookieOf(bound)).orElseThrow();
    }

    /** The bound session a persist reported written, failing the test on any other result. */
    private static BoundSession writtenOf(PersistResult result) {
        return assertInstanceOf(PersistResult.Written.class, result, "the persist reports the update written")
                .bound();
    }

    @Test
    @DisplayName("Should store the session and hand the browser only the opaque handle on bind")
    void shouldBindSessionAndEmitOpaqueCookie() {
        // Arrange
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");

        // Act
        BoundSession bound = binding.bind(session, NOW);

        // Assert
        assertSame(session, bound.session(), "bind returns the session it stored");
        assertEquals(1, bound.setCookieHeaders().size(), "server mode emits exactly one session cookie");
        String setCookie = bound.setCookieHeaders().getFirst();
        String cookieHandle = handleOf(bound);
        assertEquals(cookieCodec.toSetCookieHeader(cookieHandle), setCookie,
                "the cookie is the landed hardened opaque-handle header, unchanged");
        assertFalse(setCookie.contains("access-token-1"), "no token material ever reaches the browser");
        assertEquals(Optional.of(session), store.resolve(cookieHandle, NOW),
                "the record is held server-side in the store");
    }

    @Test
    @DisplayName("Should never hand the browser the session id")
    void shouldNotEmitTheSessionId() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");

        BoundSession bound = binding.bind(session, NOW);

        String setCookie = bound.setCookieHeaders().getFirst();
        assertNotEquals(session.sessionId(), handleOf(bound), "the cookie value is not the session id");
        assertFalse(setCookie.contains(session.sessionId()), "the session id appears nowhere in the Set-Cookie");
        assertTrue(binding.resolve(cookieHeaderFor(session.sessionId()), NOW).isEmpty(),
                "a request presenting the session id as the cookie value resolves nothing");
    }

    @Test
    @DisplayName("Should mint a distinct 256-bit handle per bind")
    void shouldMintDistinctHandles() {
        BoundSession first = binding.bind(session(SessionRecord.newSessionId(), "access-token-1"), NOW);
        BoundSession second = binding.bind(session(SessionRecord.newSessionId(), "access-token-2"), NOW);

        assertNotEquals(handleOf(first), handleOf(second), "two sessions never share a handle");
        assertEquals(43, handleOf(first).length(), "32 random bytes, base64url without padding");
    }

    @Test
    @DisplayName("Should read the session cookie back to the stored session on resolve")
    void shouldResolveSessionFromCookieHeader() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        BoundSession bound = binding.bind(session, NOW);

        Optional<SessionRecord> resolved = binding.resolve(requestCookieOf(bound), NOW);

        assertEquals(Optional.of(session), resolved);
    }

    @Test
    @DisplayName("Should resolve empty when the request carries no session cookie")
    void shouldResolveEmptyWithoutCookie() {
        assertTrue(binding.resolve(null, NOW).isEmpty(), "an absent Cookie header carries no session");
        assertTrue(binding.resolve("other=value", NOW).isEmpty(), "an unrelated cookie carries no session");
    }

    @Test
    @DisplayName("Should resolve empty for a cookie value the store does not know")
    void shouldResolveEmptyForUnknownSessionId() {
        assertTrue(binding.resolve(cookieHeaderFor(SessionRecord.newSessionId()), NOW).isEmpty());
    }

    @Test
    @DisplayName("Should evict and report absent an expired session on resolve (lazy TTL)")
    void shouldEvictExpiredSessionOnResolve() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        BoundSession bound = binding.bind(session, NOW);
        Instant afterExpiry = session.expiresAt().plusSeconds(1);

        Optional<SessionRecord> resolved = binding.resolve(requestCookieOf(bound), afterExpiry);

        assertTrue(resolved.isEmpty(), "an expired session resolves as absent");
        assertTrue(store.resolve(handleOf(bound), NOW).isEmpty(),
                "the expired session was evicted from the store, not merely hidden");
        assertEquals(0, store.size());
    }

    @Test
    @DisplayName("Should replace the live session's record in place on persist, with no new cookie")
    void shouldReplaceOnPersistWithoutNewCookie() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        BoundSession created = binding.bind(session, NOW);
        SessionRecord rotated = session(session.sessionId(), "access-token-2");

        PersistResult persisted = binding.persist(session, rotated, NOW);

        BoundSession bound = writtenOf(persisted);
        assertSame(rotated, bound.session());
        assertTrue(bound.setCookieHeaders().isEmpty(),
                "the opaque handle is unchanged, so the browser needs no new Set-Cookie");
        assertEquals(Optional.of(rotated), store.resolve(handleOf(created), NOW),
                "the rotated record replaced the previous one under the same handle");
        assertEquals(1, store.size(), "the update added no entry");
    }

    @Test
    @DisplayName("Should hand back the record the store held on destroy, not the snapshot the caller resolved")
    void shouldReturnTheRecordTheStoreHeldOnDestroy() {
        SessionRecord resolvedSnapshot = session(SessionRecord.newSessionId(), "access-token-1");
        BoundSession created = binding.bind(resolvedSnapshot, NOW);
        SessionRecord rotated = session(resolvedSnapshot.sessionId(), "access-token-2");
        assertInstanceOf(PersistResult.Written.class, binding.persist(resolvedSnapshot, rotated, NOW),
                "precondition: a refresh replaced the record after the caller resolved it");

        Optional<SessionRecord> destroyed = binding.destroy(resolvedSnapshot);

        assertAll("destroy after a rotation the caller did not see",
                () -> assertEquals(Optional.of(rotated), destroyed,
                        "the result is the record the store removed, carrying the rotated token material"),
                () -> assertNotEquals(Optional.of(resolvedSnapshot), destroyed,
                        "the caller's resolve-time snapshot is not handed back"),
                () -> assertTrue(binding.resolve(requestCookieOf(created), NOW).isEmpty(),
                        "the session no longer resolves"),
                () -> assertEquals(0, store.size(), "the session is removed from the store"));
    }

    @Test
    @DisplayName("Should hand back nothing on destroy when the session was already terminated")
    void shouldReturnEmptyOnDestroyOfATerminatedSession() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        binding.bind(session, NOW);
        assertEquals(1, binding.destroyBySid(SID), "precondition: a back-channel logout ended the session");

        Optional<SessionRecord> destroyed = binding.destroy(session);

        assertTrue(destroyed.isEmpty(), "the store held nothing to remove, so nothing is handed back");
        assertEquals(0, store.size(), "the store is unchanged");
    }

    @Test
    @DisplayName("Should hand back nothing on destroy of a session that was never bound")
    void shouldReturnEmptyOnDestroyOfANeverBoundSession() {
        SessionRecord live = session(SessionRecord.newSessionId(), "access-token-1");
        binding.bind(live, NOW);
        SessionRecord neverBound = session(SessionRecord.newSessionId(), "access-token-2");

        Optional<SessionRecord> destroyed = binding.destroy(neverBound);

        assertTrue(destroyed.isEmpty(), "no record is held under the never-bound session's id");
        assertEquals(1, store.size(), "an unrelated session is left in place");
    }

    static Stream<Arguments> terminations() {
        BiConsumer<ServerSessionBinding, SessionRecord> byIdentity = SessionBinding::destroy;
        BiConsumer<ServerSessionBinding, SessionRecord> bySid = (target, session) -> target.destroyBySid(SID);
        BiConsumer<ServerSessionBinding, SessionRecord> bySub = (target, session) -> target.destroyBySub(SUB);
        return Stream.of(Arguments.of("destroy", byIdentity), Arguments.of("destroyBySid", bySid),
                Arguments.of("destroyBySub", bySub));
    }

    @ParameterizedTest(name = "after {0}, persist reports the session gone")
    @MethodSource("terminations")
    @DisplayName("Should report a terminated session gone on persist and never bring it back")
    void shouldReportTerminatedSessionGoneOnPersist(String label,
            BiConsumer<ServerSessionBinding, SessionRecord> termination) {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        BoundSession created = binding.bind(session, NOW);
        termination.accept(binding, session);

        PersistResult persisted = binding.persist(session, session(session.sessionId(), "access-token-2"), NOW);

        assertSame(PersistResult.gone(), persisted,
                () -> "after " + label + " the update must report the session gone");
        assertTrue(binding.resolve(requestCookieOf(created), NOW).isEmpty(),
                () -> "the session terminated by " + label + " stays unresolvable");
        assertEquals(0, store.size(), "nothing was written back into the store");
    }

    @Test
    @DisplayName("Should report a session gone on persist when it was never bound")
    void shouldReportUnboundSessionGoneOnPersist() {
        SessionRecord neverBound = session(SessionRecord.newSessionId(), "access-token-1");

        PersistResult persisted = binding.persist(neverBound, session(neverBound.sessionId(), "access-token-2"),
                NOW);

        assertSame(PersistResult.gone(), persisted, "persist is the updating write and never creates a session");
        assertEquals(0, store.size());
    }

    @Test
    @DisplayName("Should still create a session through bind after a persist was refused")
    void shouldStillCreateThroughBind() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        PersistResult refused = binding.persist(session, session, NOW);

        BoundSession bound = binding.bind(session, NOW);

        assertSame(PersistResult.gone(), refused, "the persist before the bind created nothing");
        assertEquals(1, bound.setCookieHeaders().size(), "bind is the creating write and emits the session cookie");
        assertEquals(Optional.of(session), binding.resolve(requestCookieOf(bound), NOW));
    }

    @Test
    @DisplayName("Should keep the session resolvable throughout a persist (no destroy-then-create window)")
    void shouldNotDropTheSessionWhilePersisting() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        SessionRecord rotated = session(session.sessionId(), "access-token-2");
        try (ExecutorService concurrentRequest = Executors.newSingleThreadExecutor()) {
            WriteObservingStore observingStore = new WriteObservingStore(store, concurrentRequest);
            ServerSessionBinding observedBinding = new ServerSessionBinding(observingStore, cookieCodec);
            String requestCookie = requestCookieOf(observedBinding.bind(session, NOW));
            observingStore.resolveAroundEveryWrite(() -> observedBinding.resolve(requestCookie, NOW));

            PersistResult persisted = observedBinding.persist(session, rotated, NOW);

            assertInstanceOf(PersistResult.Written.class, persisted, "the live session is updated");
            assertEquals(List.of(Optional.of(session), Optional.of(rotated)), observingStore.resolved(),
                    "a concurrent resolve must never miss a rotating session: the persist makes one store "
                            + "write, and a request resolving on another thread sees the previous record "
                            + "before it and the rotated one after it");
        }
    }

    /**
     * A {@link SessionStore} that, around every write the binding makes, parks the writing thread and
     * runs one resolve on a second thread before letting the write — and after it, the caller — go on.
     * <p>
     * That is every point at which another request can interleave with a {@code persist}: before the
     * binding's first store write, between two of them, and after the last. A binding that destroyed
     * the session and created it again would be caught between its two writes, where the resolve finds
     * nothing. What happens <em>inside</em> one store write is not observed here; that each store
     * operation is atomic is {@code InMemorySessionStoreTest}'s subject.
     * <p>
     * The hand-over is a submitted task whose result the writing thread waits for, so no thread sleeps
     * and the interleaving is the same on every run.
     */
    private static final class WriteObservingStore implements SessionStore {

        @Delegate(excludes = Writes.class)
        private final SessionStore delegate;
        private final ExecutorService secondThread;
        private final List<Optional<SessionRecord>> resolved = new ArrayList<>();
        private @Nullable Callable<Optional<SessionRecord>> concurrentResolve;

        private WriteObservingStore(SessionStore delegate, ExecutorService secondThread) {
            this.delegate = delegate;
            this.secondThread = secondThread;
        }

        /** From now on, runs {@code resolve} on the second thread before and after every write. */
        void resolveAroundEveryWrite(Callable<Optional<SessionRecord>> resolve) {
            concurrentResolve = resolve;
        }

        /** @return what the second thread resolved, in the order it resolved it */
        List<Optional<SessionRecord>> resolved() {
            return List.copyOf(resolved);
        }

        @Override
        public void create(SessionRecord session, String cookieHandle, Instant now) {
            aroundWrite(() -> {
                delegate.create(session, cookieHandle, now);
                return true;
            });
        }

        @Override
        public ReplaceOutcome replaceIfCurrent(SessionRecord basis, SessionRecord replacement) {
            return aroundWrite(() -> delegate.replaceIfCurrent(basis, replacement));
        }

        @Override
        public boolean replaceAndReissueHandle(SessionRecord session, String newCookieHandle) {
            return aroundWrite(() -> delegate.replaceAndReissueHandle(session, newCookieHandle));
        }

        @Override
        public Optional<SessionRecord> destroyById(String sessionId) {
            return aroundWrite(() -> delegate.destroyById(sessionId));
        }

        @Override
        public DestroyOutcome destroyIfCurrent(SessionRecord basis) {
            return aroundWrite(() -> delegate.destroyIfCurrent(basis));
        }

        @Override
        public int destroyBySid(String sid) {
            return aroundWrite(() -> delegate.destroyBySid(sid));
        }

        @Override
        public int destroyBySub(String sub) {
            return aroundWrite(() -> delegate.destroyBySub(sub));
        }

        private <T> T aroundWrite(Supplier<T> write) {
            resolveOnSecondThread();
            T result = write.get();
            resolveOnSecondThread();
            return result;
        }

        private void resolveOnSecondThread() {
            Callable<Optional<SessionRecord>> resolve = concurrentResolve;
            if (resolve == null) {
                return;
            }
            try {
                resolved.add(Awaits.connect(secondThread.submit(resolve), "the concurrent resolve to return"));
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while the concurrent resolve was running");
            } catch (ExecutionException | TimeoutException e) {
                throw new AssertionError("the concurrent resolve did not return a result", e);
            }
        }

        /** The store writes {@link WriteObservingStore} implements itself rather than delegating. */
        private interface Writes {

            void create(SessionRecord session, String cookieHandle, Instant now);

            ReplaceOutcome replaceIfCurrent(SessionRecord basis, SessionRecord replacement);

            boolean replaceAndReissueHandle(SessionRecord session, String newCookieHandle);

            Optional<SessionRecord> destroyById(String sessionId);

            DestroyOutcome destroyIfCurrent(SessionRecord basis);

            int destroyBySid(String sid);

            int destroyBySub(String sub);
        }
    }

    @Test
    @DisplayName("Should carry the granted scope set S through bind and resolve")
    void shouldKeepGrantedScopesAcrossBindAndResolve() {
        SessionRecord session = scopedSession(SessionRecord.newSessionId(), "access-token-1",
                Set.of("openid"), GRANTED_SCOPES);
        BoundSession created = binding.bind(session, NOW);

        SessionRecord resolved = binding.resolve(requestCookieOf(created), NOW).orElseThrow();

        assertEquals(GRANTED_SCOPES, resolved.grantedScopes(), "S is held server-side with the session");
        assertEquals(Set.of("openid"), resolved.activeScopes(), "A and S stay independent");
    }

    @Test
    @DisplayName("Should carry the granted scope set S through persist and resolve")
    void shouldKeepGrantedScopesAcrossPersistAndResolve() {
        SessionRecord session = scopedSession(SessionRecord.newSessionId(), "access-token-1",
                GRANTED_SCOPES, GRANTED_SCOPES);
        BoundSession created = binding.bind(session, NOW);
        SessionRecord refreshed = scopedSession(session.sessionId(), "access-token-2", Set.of("openid"),
                GRANTED_SCOPES);

        PersistResult persisted = binding.persist(session, refreshed, NOW);
        SessionRecord resolved = binding.resolve(requestCookieOf(created), NOW).orElseThrow();

        assertInstanceOf(PersistResult.Written.class, persisted, "the live session is updated");
        assertEquals(Set.of("openid"), resolved.activeScopes(), "the persisted A reaches the next request");
        assertEquals(GRANTED_SCOPES, resolved.grantedScopes(), "the persisted S reaches the next request");
    }

    @Test
    @DisplayName("Should destroy the session by its identity")
    void shouldDestroySession() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
        BoundSession created = binding.bind(session, NOW);

        binding.destroy(session);

        assertTrue(store.resolve(handleOf(created), NOW).isEmpty());
        assertEquals(0, store.size());
    }

    @Test
    @DisplayName("Should tolerate destroying a session that is already gone")
    void shouldTolerateDestroyingAnAbsentSession() {
        SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");

        binding.destroy(session);

        assertEquals(0, store.size(), "destroy of an absent session is a no-op");
    }

    @Test
    @DisplayName("Should destroy every session carrying the IdP sid")
    void shouldDestroyBySid() {
        binding.bind(session(SessionRecord.newSessionId(), "access-token-1"), NOW);
        binding.bind(session(SessionRecord.newSessionId(), "access-token-2"), NOW);

        assertEquals(2, binding.destroyBySid(SID), "both sessions share the IdP sid");
        assertEquals(0, binding.destroyBySid(SID), "a repeated back-channel logout destroys nothing more");
    }

    @Test
    @DisplayName("Should destroy every session for the subject")
    void shouldDestroyBySub() {
        binding.bind(session(SessionRecord.newSessionId(), "access-token-1"), NOW);
        binding.bind(session(SessionRecord.newSessionId(), "access-token-2"), NOW);

        assertEquals(2, binding.destroyBySub(SUB));
        assertEquals(0, binding.destroyBySub(SUB));
    }

    @Test
    @DisplayName("Should report SUPPORTED IdP-driven destruction — the store holds the secondary index")
    void shouldReportSupportedIdpDestruction() {
        assertEquals(IdpDestruction.SUPPORTED, binding.idpDestruction());
    }

    @Test
    @DisplayName("Should clear the session cookie through the landed clearing header")
    void shouldClearSessionCookie() {
        assertEquals(List.of(cookieCodec.toClearingSetCookieHeader()), binding.clearingSetCookieHeaders(),
                "server mode sets one cookie, so it clears exactly one");
        assertTrue(binding.clearingSetCookieHeaders().getFirst().contains("Max-Age=0"));
    }

    @Nested
    @DisplayName("Re-issuing write (step-up and scope widening)")
    class ReissuingWrite {

        @Test
        @DisplayName("Should return a new cookie value and stop resolving the previous one at once")
        void shouldReissueTheCookieValue() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);
            SessionRecord widened = session(session.sessionId(), "access-token-2");

            BoundSession reissued = binding.persistReissuingCookie(widened, NOW)
                    .orElseThrow(() -> new AssertionError("a live session is updated"));

            assertSame(widened, reissued.session());
            assertNotEquals(handleOf(created), handleOf(reissued), "the browser is handed a new cookie value");
            assertNotEquals(session.sessionId(), handleOf(reissued), "the new value is not the session id either");
            assertEquals(Optional.of(widened), binding.resolve(requestCookieOf(reissued), NOW),
                    "the new cookie resolves the updated session");
            assertTrue(binding.resolve(requestCookieOf(created), NOW).isEmpty(),
                    "the previous cookie value resolves nothing from the re-issue on");
        }

        @Test
        @DisplayName("Should keep the session the same session: id, absolute expiry and a single store entry")
        void shouldKeepTheSession() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            binding.bind(session, NOW);

            BoundSession reissued = binding
                    .persistReissuingCookie(session(session.sessionId(), "access-token-2"), NOW).orElseThrow();

            SessionRecord resolved = binding.resolve(requestCookieOf(reissued), NOW).orElseThrow();
            assertEquals(session.sessionId(), resolved.sessionId(), "the session id is unchanged");
            assertEquals(session.expiresAt(), resolved.expiresAt(), "the absolute expiry is unchanged");
            assertEquals(1, store.size(), "the re-issue created no second session");
        }

        @Test
        @DisplayName("Should give the re-issued cookie the remaining lifetime and the login cookie the full one")
        void shouldCarryRemainingLifetimeAsMaxAge() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);
            Instant threeHoursIn = NOW.plus(Duration.ofHours(3));
            store.recordAccess(session.sessionId(), threeHoursIn);

            BoundSession reissued = binding
                    .persistReissuingCookie(session(session.sessionId(), "access-token-2"), threeHoursIn)
                    .orElseThrow();

            assertTrue(created.setCookieHeaders().getFirst().contains("; Max-Age=28800;"),
                    "the login cookie carries the full ttl of eight hours");
            assertTrue(reissued.setCookieHeaders().getFirst().contains("; Max-Age=18000;"),
                    "the re-issued cookie carries the five hours the session still has");
            assertEquals(cookieCodec.toSetCookieHeader(handleOf(reissued), Duration.ofHours(5)),
                    reissued.setCookieHeaders().getFirst(), "it is otherwise the same hardened header");
        }

        @ParameterizedTest(name = "after {0}, the re-issuing write reports the session gone")
        @MethodSource(TERMINATIONS)
        @DisplayName("Should report a terminated session gone on the re-issuing write and create nothing")
        void shouldReportTerminatedSessionGone(String label,
                BiConsumer<ServerSessionBinding, SessionRecord> termination) {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);
            termination.accept(binding, session);

            Optional<BoundSession> reissued = binding
                    .persistReissuingCookie(session(session.sessionId(), "access-token-2"), NOW);

            assertTrue(reissued.isEmpty(), () -> "after " + label + " the write must report the session gone");
            assertTrue(binding.resolve(requestCookieOf(created), NOW).isEmpty(),
                    () -> "the session terminated by " + label + " stays unresolvable");
            assertEquals(0, store.size(), "no session was created and no cookie handed out");
        }

        @Test
        @DisplayName("Should report a session gone on the re-issuing write when it was never bound")
        void shouldReportUnboundSessionGone() {
            SessionRecord neverBound = session(SessionRecord.newSessionId(), "access-token-1");

            Optional<BoundSession> reissued = binding.persistReissuingCookie(neverBound, NOW);

            assertTrue(reissued.isEmpty(), "the re-issuing write is an updating write and never creates a session");
            assertEquals(0, store.size());
        }

        @ParameterizedTest(name = "{0} ends a session whose cookie was re-issued")
        @MethodSource(TERMINATIONS)
        @DisplayName("Should end a re-issued session through every destruction path")
        void shouldEndReissuedSession(String label, BiConsumer<ServerSessionBinding, SessionRecord> termination) {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            binding.bind(session, NOW);
            SessionRecord widened = session(session.sessionId(), "access-token-2");
            BoundSession reissued = binding.persistReissuingCookie(widened, NOW).orElseThrow();

            termination.accept(binding, widened);

            assertTrue(binding.resolve(requestCookieOf(reissued), NOW).isEmpty(),
                    () -> label + " reaches the session whatever cookie value currently resolves to it");
            assertEquals(0, store.size());
        }

        @Test
        @DisplayName("Should leave the re-issued cookie in force when a refresh of the re-issued record persists afterwards")
        void shouldKeepReissuedCookieAcrossLaterPersist() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);
            SessionRecord widened = session(session.sessionId(), "access-token-2");
            BoundSession reissued = binding.persistReissuingCookie(widened, NOW).orElseThrow();
            SessionRecord rotated = session(session.sessionId(), "access-token-3");

            PersistResult persisted = binding.persist(widened, rotated, NOW);

            assertInstanceOf(PersistResult.Written.class, persisted, "the refresh finds the session by its stable id");
            assertEquals(Optional.of(rotated), binding.resolve(requestCookieOf(reissued), NOW));
            assertTrue(binding.resolve(requestCookieOf(created), NOW).isEmpty(),
                    "the refresh did not put the previous cookie value back");
        }

        @Test
        @DisplayName("Should report a refresh superseded and keep the widened record when the re-issue landed after the refresh resolved")
        void shouldReportRefreshSupersededByReissue() {
            SessionRecord resolvedByRefresh = scopedSession(SessionRecord.newSessionId(), "access-token-1",
                    Set.of("openid"), Set.of("openid"));
            BoundSession created = binding.bind(resolvedByRefresh, NOW);
            SessionRecord widened = scopedSession(resolvedByRefresh.sessionId(), "access-token-2", GRANTED_SCOPES,
                    GRANTED_SCOPES);
            BoundSession reissued = binding.persistReissuingCookie(widened, NOW).orElseThrow();
            SessionRecord rotatedFromStale = scopedSession(resolvedByRefresh.sessionId(), "access-token-3",
                    Set.of("openid"), Set.of("openid"));

            PersistResult persisted = binding.persist(resolvedByRefresh, rotatedFromStale, NOW);

            assertAll("a refresh computed from the record before the widening",
                    () -> assertSame(PersistResult.superseded(), persisted,
                            "the binding reports the record replaced since the refresh resolved it"),
                    () -> assertEquals(Optional.of(widened), binding.resolve(requestCookieOf(reissued), NOW),
                            "nothing was written: the widened record and its scopes stay"),
                    () -> assertTrue(binding.resolve(requestCookieOf(created), NOW).isEmpty(),
                            "and the previous cookie value is not put back"),
                    () -> assertEquals(1, store.size(), "the session lives on as one entry"));
        }

        @Test
        @DisplayName("Should not supersede a refresh when the re-issue changed the cookie handle and not the record")
        void shouldNotSupersedeOnHandleOnlyReissue() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            binding.bind(session, NOW);
            BoundSession reissued = binding.persistReissuingCookie(session, NOW).orElseThrow();
            SessionRecord rotated = session(session.sessionId(), "access-token-2");

            PersistResult persisted = binding.persist(session, rotated, NOW);

            assertInstanceOf(PersistResult.Written.class, persisted,
                    "the handle is store-side state, so a re-issue of it alone leaves the caller's basis current");
            assertEquals(Optional.of(rotated), binding.resolve(requestCookieOf(reissued), NOW));
        }
    }

    @Nested
    @DisplayName("Conditional destroy (the destruction of a refused refresh)")
    class ConditionalDestroy {

        @Test
        @DisplayName("Should destroy the session and report DESTROYED when the store still holds the record the caller read")
        void shouldDestroyCurrentRecord() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);

            DestroyResult destroyed = binding.destroyIfCurrent(session);

            assertEquals(DestroyResult.DESTROYED, destroyed);
            assertTrue(binding.resolve(requestCookieOf(created), NOW).isEmpty(), "the session no longer resolves");
            assertEquals(0, store.size(), "the session is removed from the store");
        }

        @Test
        @DisplayName("Should keep the widened session and report SUPERSEDED when a re-issue replaced the record the caller read")
        void shouldKeepSessionAWideningReplaced() {
            SessionRecord resolvedByRefresh = scopedSession(SessionRecord.newSessionId(), "access-token-1",
                    Set.of("openid"), Set.of("openid"));
            binding.bind(resolvedByRefresh, NOW);
            SessionRecord widened = scopedSession(resolvedByRefresh.sessionId(), "access-token-2", GRANTED_SCOPES,
                    GRANTED_SCOPES);
            BoundSession reissued = binding.persistReissuingCookie(widened, NOW).orElseThrow();

            DestroyResult destroyed = binding.destroyIfCurrent(resolvedByRefresh);

            assertAll("a destruction computed from the record before the widening",
                    () -> assertEquals(DestroyResult.SUPERSEDED, destroyed),
                    () -> assertEquals(Optional.of(widened), binding.resolve(requestCookieOf(reissued), NOW),
                            "nothing was destroyed: the widened record stays under its re-issued cookie"),
                    () -> assertEquals(1, store.size(), "the session lives on as one entry"));
        }

        @ParameterizedTest(name = "after {0}, the conditional destroy reports the session gone")
        @MethodSource(TERMINATIONS)
        @DisplayName("Should report GONE when the session was already terminated")
        void shouldReportTerminatedSessionGone(String label,
                BiConsumer<ServerSessionBinding, SessionRecord> termination) {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            binding.bind(session, NOW);
            termination.accept(binding, session);

            DestroyResult destroyed = binding.destroyIfCurrent(session);

            assertEquals(DestroyResult.GONE, destroyed, () -> "after " + label + " there is no session to destroy");
            assertEquals(0, store.size(), "the store is unchanged");
        }
    }

    @Nested
    @DisplayName("Idle deadline")
    class IdleDeadline {

        @Test
        @DisplayName("Should report a session absent once it was idle for the idle timeout")
        void shouldEndIdleSession() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);
            Instant idleDeadline = NOW.plus(IDLE_TIMEOUT);

            assertTrue(binding.resolve(requestCookieOf(created), idleDeadline.minusSeconds(1)).isPresent(),
                    "resolving does not count as an access, and the session is live up to the deadline");
            assertTrue(binding.resolve(requestCookieOf(created), idleDeadline).isEmpty(),
                    "the session ends at the idle deadline although its absolute lifetime runs on");
            assertEquals(0, store.size(), "the idle session was evicted");
        }

        @Test
        @DisplayName("Should move the idle deadline on a recorded access and return no cookie for it")
        void shouldMoveDeadlineOnRecordedAccess() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);
            Instant access = NOW.plus(Duration.ofMinutes(20));

            List<String> cookies = binding.recordAccess(session, requestCookieOf(created), access);

            assertTrue(cookies.isEmpty(), "the last access lives in the store, so the browser needs no cookie");
            assertTrue(binding.resolve(requestCookieOf(created), NOW.plus(IDLE_TIMEOUT)).isPresent(),
                    "the deadline measured from the login no longer applies");
            assertTrue(binding.resolve(requestCookieOf(created), access.plus(IDLE_TIMEOUT)).isEmpty(),
                    "the session ends one idle timeout after the recorded access");
        }

        @Test
        @DisplayName("Should record an access for a request that still carried the previous cookie value")
        void shouldRecordAccessByStableSessionId() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            BoundSession created = binding.bind(session, NOW);
            BoundSession reissued = binding
                    .persistReissuingCookie(session(session.sessionId(), "access-token-2"), NOW).orElseThrow();
            Instant access = NOW.plus(Duration.ofMinutes(20));

            binding.recordAccess(session, requestCookieOf(created), access);

            assertTrue(binding.resolve(requestCookieOf(reissued), NOW.plus(IDLE_TIMEOUT)).isPresent(),
                    "the access is keyed on the session id, so it reached the session under its new handle");
        }

        @Test
        @DisplayName("Should not move the idle deadline by a refresh write or a re-issue")
        void shouldNotCountAnUpdatingWriteAsAccess() {
            SessionRecord session = session(SessionRecord.newSessionId(), "access-token-1");
            binding.bind(session, NOW);
            Instant later = NOW.plus(Duration.ofMinutes(20));

            writtenOf(binding.persist(session, session(session.sessionId(), "access-token-2"), later));
            BoundSession reissued = binding
                    .persistReissuingCookie(session(session.sessionId(), "access-token-3"), later).orElseThrow();

            assertTrue(binding.resolve(requestCookieOf(reissued), NOW.plus(IDLE_TIMEOUT)).isEmpty(),
                    "neither updating write is an access: idleness is still measured from the login");
        }
    }
}
