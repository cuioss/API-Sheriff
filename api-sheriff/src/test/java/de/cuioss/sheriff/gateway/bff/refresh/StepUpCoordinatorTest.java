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
package de.cuioss.sheriff.gateway.bff.refresh;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;


import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.InMemoryPendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord.Widening;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator.SilentSatisfaction;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator.StepUpInitiation;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator.StepUpOutcome;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.testsupport.SettableClock;
import de.cuioss.sheriff.token.client.flow.FlowContext;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.sheriff.token.client.flow.StepUpHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link StepUpCoordinator}: RFC 9470 step-up orchestration — challenge detection, the
 * already-satisfied answer, and the auth-code re-drive whose pending record is a widening record of the
 * live session, so its callback merges into that session and answers the completion page.
 * <p>
 * The engine step-up authorization and the already-satisfied check are driven through the
 * {@link StepUpInitiation} and {@link SilentSatisfaction} seams, so every path is exercised with
 * hand-built engine objects and no test-double framework. The step-up challenge parsing is the
 * engine's own ({@code StepUpChallengeParser}) and is exercised through {@code detectChallenge}.
 */
class StepUpCoordinatorTest {

    private static final Instant NOW = Instant.parse("2026-07-23T10:00:00Z");
    /** No time passes during a push unless a case moves it. */
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String GATEWAY_ORIGIN = "https://gw.example.com";
    private static final String STEP_UP_URL = "https://idp.example.com/authorize?acr_values=urn:example:gold";
    private static final String ACR = "urn:example:gold";
    private static final String SUBJECT = "sub-1";
    /** The injected {@code oidc.login.default_return_url}, distinct from {@code /}. */
    private static final String CONFIGURED_DEFAULT = "/home";
    /** The static {@code oidc.scopes} the step-up authorization request is built from. */
    private static final List<String> STEP_UP_SCOPES = List.of("openid", "profile", "email");
    /** The requester source the re-drive pending record is counted under. */
    private static final String QUOTA_KEY = "192.0.2.10";

    private InMemoryPendingAuthorizationStore pendingStore;
    private BindingCookieCodec bindingCodec;

    @BeforeEach
    void setUp() {
        pendingStore = new InMemoryPendingAuthorizationStore(8, _ -> {
        });
        bindingCodec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
    }

    private static SessionRecord session(String acr) {
        return SessionRecord.builder()
                .sessionId("session-1")
                .accessToken("access-current")
                .refreshToken("refresh-current")
                .idToken("id-current")
                .sub(SUBJECT)
                .sid(null)
                .expiresAt(NOW.plusSeconds(28800))
                .acr(acr)
                .authTime(null)
                .build();
    }

    private static StepUpChallenge challenge() {
        return new StepUpChallenge(ACR, null);
    }

    private StepUpCoordinator coordinator(SilentSatisfaction silent, StepUpInitiation initiation) {
        return new StepUpCoordinator(silent, initiation, pendingStore, bindingCodec, CONFIGURED_DEFAULT,
                STEP_UP_SCOPES, CLOCK);
    }

    /** The transaction context of the re-drive {@link #reDrivingCoordinator()} builds. */
    private final FlowContext reDriveContext = FlowContext.create(GATEWAY_ORIGIN + "/auth/callback");

    private StepUpCoordinator reDrivingCoordinator() {
        StepUpHandler.StepUpRequest request = new StepUpHandler.StepUpRequest(STEP_UP_URL, reDriveContext);
        return coordinator((s, c, now) -> Optional.empty(), c -> request);
    }

    private String recordIdFrom(StepUpOutcome outcome) {
        String cookieHeader = outcome.setCookieHeaders().getFirst().split(";", 2)[0];
        return bindingCodec.readBindings(cookieHeader).getFirst().recordId();
    }

    /**
     * A store full at the caller's {@code now} whose one record expires while the step-up push is in
     * flight — the clock is moved past that expiry inside the initiation seam. The re-drive must let the
     * store purge at the reading taken after the push, so it is admitted, while the new record's
     * lifetime still runs from the caller's {@code now}.
     */
    @Test
    @DisplayName("Should admit the re-drive when the held record expired during the push, its TTL anchored at now")
    void shouldAdmitReDriveWhenTheHeldRecordExpiredDuringThePush() {
        InMemoryPendingAuthorizationStore full = new InMemoryPendingAuthorizationStore(1, _ -> {
        });
        FlowContext context = FlowContext.create(GATEWAY_ORIGIN + "/auth/callback");
        Instant heldCreatedAt = NOW.minus(PendingAuthorizationRecord.FIXED_TTL).plusSeconds(1);
        full.store(PendingAuthorizationRecord.create(context, "/held", STEP_UP_SCOPES, "198.51.100.20",
                heldCreatedAt), heldCreatedAt);
        SettableClock clock = new SettableClock(NOW);
        StepUpHandler.StepUpRequest request = new StepUpHandler.StepUpRequest(STEP_UP_URL, context);
        StepUpCoordinator coordinator = new StepUpCoordinator((s, c, now) -> Optional.empty(), c -> {
            clock.set(NOW.plusSeconds(2));
            return request;
        }, full, bindingCodec, CONFIGURED_DEFAULT, STEP_UP_SCOPES, clock);

        StepUpOutcome outcome = coordinator.coordinate(session(null), challenge(), null, QUOTA_KEY, NOW);

        PendingAuthorizationRecord stored = full.consume(recordIdFrom(outcome), context.state(), NOW).orElseThrow();
        assertAll("admitted at the post-push reading, anchored at the caller's now",
                () -> assertEquals(NOW, stored.createdAt(), "the push latency does not move the TTL anchor"),
                () -> assertEquals(NOW.plus(PendingAuthorizationRecord.FIXED_TTL), stored.expiresAt()));
    }

    @Nested
    @DisplayName("Challenge detection")
    class Detection {

        @Test
        @DisplayName("Should detect an RFC 9470 insufficient_user_authentication challenge")
        void shouldDetectChallenge() {
            StepUpCoordinator coordinator = reDrivingCoordinator();

            Optional<StepUpChallenge> detected = coordinator.detectChallenge(
                    "Bearer error=\"insufficient_user_authentication\", acr_values=\"" + ACR + "\"");

            assertTrue(detected.isPresent(), "the upstream step-up challenge is parsed");
            assertEquals(Optional.of(ACR), detected.get().getAcrValues());
        }

        @Test
        @DisplayName("Should return empty for a null, blank, or non-step-up WWW-Authenticate header")
        void shouldReturnEmptyForNonChallenge() {
            StepUpCoordinator coordinator = reDrivingCoordinator();

            assertTrue(coordinator.detectChallenge(null).isEmpty());
            assertTrue(coordinator.detectChallenge("   ").isEmpty());
            assertTrue(coordinator.detectChallenge("Bearer realm=\"api\"").isEmpty(),
                    "an ordinary bearer challenge is not a step-up challenge");
        }
    }

    /**
     * A session that already satisfies the challenge holds the token the upstream refused: no re-drive is
     * owed, so nothing is pushed, nothing is stored and no cookie is minted. The matched control that the
     * store does count a re-drive's record is {@code FailingSeam#shouldStoreOneRecordWhenTheSeamYieldsARequest}.
     */
    @Nested
    @DisplayName("Already satisfied")
    class Satisfied {

        @Test
        @DisplayName("Should answer satisfied with no push, no pending record and no cookie")
        void shouldAnswerSatisfiedWithoutReDrive() {
            SessionRecord satisfying = session(ACR);
            StepUpCoordinator coordinator = coordinator((s, c, now) -> Optional.of(s),
                    c -> {
                        throw new IllegalStateException("re-drive must not be attempted when the challenge is met");
                    });

            StepUpOutcome outcome = coordinator.coordinate(satisfying, challenge(), null, QUOTA_KEY, NOW);

            assertAll("no browser re-drive is owed",
                    () -> assertTrue(outcome.isSatisfied()),
                    () -> assertEquals(StepUpOutcome.Kind.SATISFIED, outcome.kind()),
                    () -> assertSame(satisfying, outcome.session(), "the session that meets the challenge is reported"),
                    () -> assertNull(outcome.location(), "no identity-provider redirect"),
                    () -> assertTrue(outcome.setCookieHeaders().isEmpty(), "no browser-binding cookie"),
                    () -> assertEquals(0, pendingStore.size(), "no pending record"));
        }

        @Test
        @DisplayName("Should judge the session and the challenge at the caller's instant")
        void shouldJudgeAtTheCallersInstant() {
            SessionRecord live = session(ACR);
            StepUpChallenge challenge = challenge();
            List<Object> judged = new ArrayList<>();
            StepUpCoordinator coordinator = coordinator((s, c, now) -> {
                judged.addAll(List.of(s, c, now));
                return Optional.of(s);
            }, c -> {
                throw new IllegalStateException("never reached");
            });

            coordinator.coordinate(live, challenge, null, QUOTA_KEY, NOW);

            assertEquals(List.of(live, challenge, NOW), judged,
                    "the check sees the live session, the challenge and the caller's now, once");
        }
    }

    @Nested
    @DisplayName("Auth-code re-drive")
    class ReDrive {

        @Test
        @DisplayName("Should re-drive to the engine step-up URL and set the browser-binding cookie")
        void shouldReDriveWhenSilentFails() {
            StepUpCoordinator coordinator = reDrivingCoordinator();

            StepUpOutcome outcome = coordinator.coordinate(session("urn:example:silver"), challenge(), null,
                    QUOTA_KEY, NOW);

            assertFalse(outcome.isSatisfied());
            assertEquals(StepUpOutcome.Kind.RE_DRIVE, outcome.kind());
            assertEquals(STEP_UP_URL, outcome.location());
            assertEquals(1, outcome.setCookieHeaders().size(), "the browser-binding cookie is minted for the re-drive");
        }

        @Test
        @DisplayName("Should persist a widening record naming the live subject, the opener landing and the demand")
        void shouldPersistAWideningRecordOfTheLiveSession() {
            StepUpCoordinator coordinator = reDrivingCoordinator();
            StepUpChallenge challenge = challenge();

            StepUpOutcome outcome = coordinator.coordinate(session("urn:example:silver"), challenge, null,
                    QUOTA_KEY, NOW);

            PendingAuthorizationRecord pending = pendingStore.consume(recordIdFrom(outcome), reDriveContext.state(), NOW).orElseThrow();
            assertAll("the callback merges into the live session and answers the completion page",
                    () -> assertEquals(new Widening(SUBJECT, Widening.Attempt.INTERACTIVE, Widening.Landing.OPENER,
                                    Widening.Purpose.AUTHENTICATION, challenge), pending.widening(),
                            "a widening record of the live subject — never a plain login that mints a new session"),
                    () -> assertEquals(challenge, pending.widening().stepUpDemand(),
                            "the challenge's acr_values / max_age are recorded as the demand the callback verifies"),
                    () -> assertEquals(QUOTA_KEY, pending.quotaKey(), "the re-drive record is counted under its requester"),
                    () -> assertEquals(CONFIGURED_DEFAULT, pending.returnUrl(),
                            "the default is recorded; an opener landing never redirects to it"));
        }

        @Test
        @DisplayName("Should record the configured step-up scope set on the re-drive pending record")
        void shouldRecordStepUpScopes() {
            StepUpCoordinator coordinator = reDrivingCoordinator();
            SessionRecord scopedSession = SessionRecord.builder()
                    .sessionId("session-1").accessToken("access-current").idToken("id-current").sub(SUBJECT)
                    .expiresAt(NOW.plusSeconds(28800)).activeScopes(Set.of("openid", "profile", "email", "orders:read"))
                    .build();

            StepUpOutcome outcome = coordinator.coordinate(scopedSession, challenge(), null, QUOTA_KEY, NOW);

            PendingAuthorizationRecord pending = pendingStore.consume(recordIdFrom(outcome), reDriveContext.state(), NOW).orElseThrow();
            assertEquals(Set.copyOf(STEP_UP_SCOPES), pending.requestedScopes(),
                    "the step-up request is built from the static oidc.scopes, so that is the set it records — "
                            + "not the session's active set (accepted by ADR-0086)");
        }
    }

    /**
     * The runtime binds the step-up seam to the engine request followed by the push of that request
     * (ADR-0058), so a push that fails surfaces here as a throwing seam. The coordinator calls the
     * seam before it stores anything.
     */
    @Nested
    @DisplayName("A failing step-up seam")
    class FailingSeam {

        @Test
        @DisplayName("Should propagate the seam's failure, store no pending record and yield no binding cookie")
        void shouldStoreNothingWhenTheSeamThrows() {
            GatewayException refusal =
                    new GatewayException(EventType.UPSTREAM_ERROR, "Pushed authorization request refused (push-failed)");
            StepUpCoordinator coordinator = coordinator((s, c, now) -> Optional.empty(), c -> {
                throw refusal;
            });
            SessionRecord session = session("urn:example:silver");
            StepUpChallenge challenge = challenge();

            GatewayException thrown = assertThrows(GatewayException.class,
                    () -> coordinator.coordinate(session, challenge, null, QUOTA_KEY, NOW));

            assertSame(refusal, thrown, "the refusal reaches the caller as it was raised — no outcome, so no Set-Cookie");
            assertEquals(0, pendingStore.size(), "nothing is stored for a request that was never pushed");
        }

        @Test
        @DisplayName("Should store exactly one pending record when the seam yields a request (matched control)")
        void shouldStoreOneRecordWhenTheSeamYieldsARequest() {
            StepUpOutcome outcome =
                    reDrivingCoordinator().coordinate(session("urn:example:silver"), challenge(), null, QUOTA_KEY, NOW);

            assertEquals(1, pendingStore.size(), "the store does count a record, so the zero above is observed");
            assertEquals(1, outcome.setCookieHeaders().size(), "and the re-drive carries the binding cookie");
        }
    }

    @Nested
    @DisplayName("Argument and outcome contracts")
    class Contracts {

        @Test
        @DisplayName("Should reject null session, challenge, quota key and instant")
        void shouldRejectNullArguments() {
            StepUpCoordinator coordinator = reDrivingCoordinator();
            var validSession = session(ACR);
            var validChallenge = challenge();

            assertThrows(NullPointerException.class,
                    () -> coordinator.coordinate(null, validChallenge, null, QUOTA_KEY, NOW));
            assertThrows(NullPointerException.class,
                    () -> coordinator.coordinate(validSession, null, null, QUOTA_KEY, NOW));
            assertThrows(NullPointerException.class,
                    () -> coordinator.coordinate(validSession, validChallenge, null, null, NOW));
            assertThrows(NullPointerException.class,
                    () -> coordinator.coordinate(validSession, validChallenge, null, QUOTA_KEY, null));
        }

        @Test
        @DisplayName("Should reject an absent step-up scope set")
        void shouldRejectNullStepUpScopes() {
            SilentSatisfaction silent = (s, c, now) -> Optional.empty();
            StepUpInitiation initiation = c -> {
                throw new IllegalStateException("never reached");
            };

            assertThrows(NullPointerException.class, () -> new StepUpCoordinator(silent, initiation, pendingStore,
                    bindingCodec, CONFIGURED_DEFAULT, null, CLOCK));
        }

        @Test
        @DisplayName("Should reject an absent clock")
        void shouldRejectNullClock() {
            SilentSatisfaction silent = (s, c, now) -> Optional.empty();
            StepUpInitiation initiation = c -> {
                throw new IllegalStateException("never reached");
            };

            assertThrows(NullPointerException.class, () -> new StepUpCoordinator(silent, initiation, pendingStore,
                    bindingCodec, CONFIGURED_DEFAULT, STEP_UP_SCOPES, null));
        }

        @Test
        @DisplayName("Should expose a satisfied outcome without a location or cookies")
        void shouldExposeSatisfiedFactory() {
            StepUpOutcome satisfied = StepUpOutcome.satisfied(session(ACR));

            assertTrue(satisfied.isSatisfied());
            assertNull(satisfied.location());
            assertTrue(satisfied.setCookieHeaders().isEmpty());
        }
    }
}
