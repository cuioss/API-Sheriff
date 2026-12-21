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

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;


import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.sheriff.token.client.flow.StepUpHandler;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * RFC 9470 step-up orchestration for a {@code require: session} route (D7) — the gateway-side
 * handling of an upstream {@code insufficient_user_authentication} challenge.
 * <p>
 * When a mediated upstream answers {@code 401} with a
 * {@code WWW-Authenticate: Bearer error="insufficient_user_authentication"} challenge (RFC 9470),
 * the gateway must obtain a token that satisfies the demanded authentication context
 * ({@code acr_values} / {@code max_age}). The gateway re-implements
 * <strong>no</strong> OAuth leg: the engine ({@code token-sheriff-client}) owns the RFC 9470
 * challenge grammar ({@link StepUpChallengeParser}) and the step-up authorization-request
 * construction ({@link StepUpHandler} — carrying the elevated {@code acr_values} / {@code max_age}
 * into the auth-code flow). This coordinator only orchestrates the gateway-side concerns.
 * <p>
 * The two-step orchestration:
 * <ol>
 *   <li><strong>Already satisfied first.</strong> The {@link SilentSatisfaction} seam reports whether
 *       the live session already meets the challenge — its {@code acr} among the demanded
 *       {@code acr_values} and its {@code auth_time} within the demanded {@code max_age}. When it does,
 *       the outcome is {@linkplain StepUpOutcome#satisfied(SessionRecord) satisfied}: no browser re-drive
 *       is owed, no pending record is stored and no cookie is minted. Such a session holds the very token
 *       the upstream refused, so neither a re-drive nor a replay of that token can cure the refusal: the
 *       upstream-signalled step-up leg answers a challenge the session satisfies with its terminal
 *       {@code 403} and issues no {@code step_up_url} for it, and the step-up endpoint answers a satisfied
 *       outcome with the completion page instead of a redirect.</li>
 *   <li><strong>Re-drive otherwise.</strong> When the session does not satisfy the challenge the engine
 *       builds a step-up authorization request carrying the challenge's elevated parameters; the
 *       coordinator persists its transaction as a single-use <em>widening</em>
 *       {@link PendingAuthorizationRecord} of purpose
 *       {@link PendingAuthorizationRecord.Widening.Purpose#AUTHENTICATION} that names the live
 *       session's {@code sub}, the {@link PendingAuthorizationRecord.Widening.Landing#OPENER}
 *       landing and the challenge itself as the
 *       {@linkplain PendingAuthorizationRecord.Widening#stepUpDemand() demanded authentication}, mints
 *       the browser-binding cookie, and
 *       {@linkplain StepUpOutcome#reDrive(String, List) re-drives} the browser through the auth-code
 *       flow. The callback first verifies the new ID token against that recorded demand through the
 *       engine's {@code StepUpResultVerifier} and refuses a result that does not satisfy it; a satisfying
 *       result is merged into the live session — same session id, the subject re-checked, the new
 *       {@code acr} and {@code auth_time} taken — instead of minting a new session, and the callback
 *       answers the completion page instead of redirecting. The record
 *       is issued for the {@link PendingAuthorizationRecord.Widening.Attempt#INTERACTIVE interactive}
 *       attempt: the step-up request carries no {@code prompt=none}, so a refusal is terminal and no
 *       further attempt is owed.</li>
 * </ol>
 * <strong>The re-drive location is a pushed-request redirect (ADR-0058).</strong> The runtime pushes
 * the step-up authorization request before this coordinator sees it, so the location carries
 * {@code client_id} and {@code request_uri} only and the elevated {@code acr_values} / {@code max_age}
 * travel in the pushed request. A failed push propagates out of the {@link StepUpInitiation} seam as
 * a {@code 502} refusal: {@link #coordinate} calls the seam before it stores the pending record, so
 * nothing is stored and no cookie is minted for a request that was never pushed.
 * <p>
 * <strong>A saturated pending store refuses the re-drive.</strong> The re-drive pending record carries
 * the requester's quota key; when the store is full of live records it refuses the record with
 * {@link de.cuioss.sheriff.gateway.events.EventType#PENDING_AUTHORIZATION_SATURATED}, which propagates
 * out of {@link #coordinate} after the push and before any cookie is minted, and the edge answers it
 * {@code 503} with {@code Retry-After}. The store judges "live" at a clock reading taken after the push
 * returned, so records that expired during the push's round trip free their places first; the new
 * record's own lifetime still runs from the caller's {@code now}.
 * <p>
 * The class is framework-agnostic — it consumes a raw {@code WWW-Authenticate} header value and
 * returns a {@link StepUpOutcome} the edge renders, so it is unit-testable without a container or a
 * live IdP. It is reached only from the upstream-signalled step-up leg, which runs on a route whose
 * effective {@code auth} block declares {@code upstream_step_up: true}
 * ({@link de.cuioss.sheriff.gateway.config.model.AuthConfig#effectiveUpstreamStepUp()}): the step-up
 * endpoint starts the re-drive when the browser follows the {@code step_up_url} that leg answered an
 * RFC 9470 challenge with. That gate is the runtime's concern, and the coordinator reads no
 * enablement switch of its own.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class StepUpCoordinator {

    private static final CuiLogger LOGGER = new CuiLogger(StepUpCoordinator.class);

    private final StepUpChallengeParser challengeParser;
    private final SilentSatisfaction silentSatisfaction;
    private final StepUpInitiation stepUpInitiation;
    private final PendingAuthorizationStore pendingStore;
    private final BindingCookieCodec bindingCookieCodec;
    private final String defaultReturnUrl;
    private final Set<String> stepUpScopes;
    private final Clock clock;

    /**
     * Assembles the coordinator with the engine step-up seams and the gateway-side stores.
     * <p>
     * <strong>Step-up requested scope set (ADR-0086).</strong> The engine builds the step-up
     * authorization request from the static base configuration, so its {@code scope} is always
     * {@code oidc.scopes}, whatever the session's active scope set is. The re-drive pending record
     * honestly records that static set as its requested scopes, which is what the callback falls back
     * to when the step-up access token carries no {@code scope} claim. ADR-0086 accepts this: a session
     * widened beyond those scopes is narrowed back to them by such a step-up and widened again by the
     * next route that needs more.
     *
     * @param silentSatisfaction the already-satisfied seam (bound to the runtime's local comparison of
     *                           the session's {@code acr} and {@code auth_time} against the challenge; a
     *                           test binds a fixed present/absent result)
     * @param stepUpInitiation   the engine step-up authorization seam (bound to
     *                           {@code StepUpHandler#initiate} and the push of the request it builds;
     *                           a test binds a hand-built request)
     * @param pendingStore       the single-use pending-authorization store the re-drive transaction
     *                           is persisted to
     * @param bindingCookieCodec the browser-binding cookie codec
     * @param defaultReturnUrl   the resolved {@code oidc.login.default_return_url} ({@code /} when
     *                           unset), recorded as the re-drive record's return URL. The record's
     *                           {@link PendingAuthorizationRecord.Widening.Landing#OPENER} landing means
     *                           the callback never redirects to it
     * @param stepUpScopes       the scope set the step-up authorization request is built with (the
     *                           static {@code oidc.scopes}), recorded on every re-drive pending record
     * @param clock              the clock read once the step-up push returned, for the instant the
     *                           pending store purges expired records at
     */
    public StepUpCoordinator(SilentSatisfaction silentSatisfaction, StepUpInitiation stepUpInitiation,
            PendingAuthorizationStore pendingStore, BindingCookieCodec bindingCookieCodec, String defaultReturnUrl,
            Collection<String> stepUpScopes, Clock clock) {
        this.challengeParser = new StepUpChallengeParser();
        this.silentSatisfaction = Objects.requireNonNull(silentSatisfaction, "silentSatisfaction");
        this.stepUpInitiation = Objects.requireNonNull(stepUpInitiation, "stepUpInitiation");
        this.pendingStore = Objects.requireNonNull(pendingStore, "pendingStore");
        this.bindingCookieCodec = Objects.requireNonNull(bindingCookieCodec, "bindingCookieCodec");
        this.defaultReturnUrl = Objects.requireNonNull(defaultReturnUrl, "defaultReturnUrl");
        this.stepUpScopes = Set.copyOf(Objects.requireNonNull(stepUpScopes, "stepUpScopes"));
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Parses an upstream {@code WWW-Authenticate} header for an RFC 9470
     * {@code insufficient_user_authentication} challenge (the engine owns the grammar).
     *
     * @param wwwAuthenticate the upstream response's raw {@code WWW-Authenticate} header value, may be absent
     * @return the parsed step-up challenge, or empty when the header carries no step-up challenge
     */
    public Optional<StepUpChallenge> detectChallenge(@Nullable String wwwAuthenticate) {
        if (wwwAuthenticate == null || wwwAuthenticate.isBlank()) {
            return Optional.empty();
        }
        return challengeParser.parse(wwwAuthenticate);
    }

    /**
     * Coordinates a detected step-up challenge: answers satisfied when the live session already meets it,
     * else re-drives the auth-code flow with the challenge's elevated parameters for a merge into the
     * live session.
     *
     * @param session      the live session whose upstream call was challenged
     * @param challenge    the parsed RFC 9470 challenge
     * @param cookieHeader the raw {@code Cookie} header of the request starting the step-up, may be absent:
     *                     the binding cookie is set in a slot it does not hold, so a flow already in flight
     *                     in this browser keeps its proof
     * @param quotaKey     the requester's canonical source, recorded on the re-drive pending record for the
     *                     store's per-source cap
     * @param now          the reference instant: the re-drive pending record's TTL anchor and the instant
     *                     the session's {@code auth_time} is judged against {@code max_age} at. The store's
     *                     purge uses the admission-time clock reading taken after the step-up push returned
     * @return {@link StepUpOutcome#satisfied(SessionRecord) satisfied}, with no pending record stored and
     *         no cookie, when the session already meets the challenge; otherwise
     *         {@link StepUpOutcome#reDrive(String, List) reDrive} carrying the redirect and the
     *         browser-binding {@code Set-Cookie}
     * @throws de.cuioss.sheriff.gateway.events.GatewayException with
     *                                                           {@code PENDING_AUTHORIZATION_SATURATED}
     *                                                           when a re-drive finds the pending store
     *                                                           full of live records
     */
    public StepUpOutcome coordinate(SessionRecord session, StepUpChallenge challenge, @Nullable String cookieHeader,
            String quotaKey, Instant now) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(challenge, "challenge");
        Objects.requireNonNull(quotaKey, "quotaKey");
        Objects.requireNonNull(now, "now");

        Optional<SessionRecord> elevated = silentSatisfaction.attempt(session, challenge, now);
        if (elevated.isPresent()) {
            LOGGER.debug("Step-up challenge already satisfied — no browser re-drive owed");
            return StepUpOutcome.satisfied(elevated.get());
        }

        StepUpHandler.StepUpRequest request = stepUpInitiation.initiate(challenge);
        // The step-up request is built from the static base configuration, so the scope set it asked
        // for is stepUpScopes (accepted by ADR-0086), never the session's active set. The record is a
        // widening of the live session: the callback merges into it, checks the subject, and answers
        // the completion page, so the default return URL is recorded and never redirected to. The challenge
        // itself is recorded as the demand the callback verifies the new ID token against before merging.
        PendingAuthorizationRecord.Widening widening = new PendingAuthorizationRecord.Widening(session.sub(),
                PendingAuthorizationRecord.Widening.Attempt.INTERACTIVE,
                PendingAuthorizationRecord.Widening.Landing.OPENER,
                PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION, challenge);
        PendingAuthorizationRecord pending = PendingAuthorizationRecord.createWidening(request.context(),
                defaultReturnUrl, stepUpScopes, widening, quotaKey, now);
        // The record's TTL runs from now; the store purges at a reading taken after the push returned, so
        // records that expired during the push do not count against the capacity.
        pendingStore.store(pending, clock.instant());
        LOGGER.debug("Step-up challenge requires re-authentication — re-driving the auth-code flow");
        List<String> setCookies = List.of(bindingCookieCodec.toSetCookieHeader(pending.id(), cookieHeader));
        return StepUpOutcome.reDrive(request.authorizationUrl(), setCookies);
    }

    /**
     * The already-satisfied seam. The session runtime binds it to a local comparison: the session
     * satisfies the challenge when its {@code acr} is one of the demanded {@code acr_values} (or none are
     * demanded) and, when a {@code max_age} is demanded, its {@code auth_time} is known and no older than
     * {@code max_age} at the reference instant. Nothing is sent to the identity provider. A test binds a
     * fixed present/absent result.
     * <p>
     * A present result means no browser re-drive is owed. It never means the refused request may be
     * replayed: the session already held the token the upstream refused, so the caller answers without
     * one — the upstream-signalled leg with its terminal {@code 403}, the step-up endpoint with the
     * completion page. An empty result means a user-interactive re-drive is required.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface SilentSatisfaction {

        /**
         * Reports whether the session already satisfies the step-up challenge.
         *
         * @param session   the live session the challenge was raised against
         * @param challenge the RFC 9470 challenge demanding a stronger authentication context
         * @param now       the reference instant the session's {@code auth_time} is judged at
         * @return the session when it already satisfies the challenge, empty when a re-drive is required
         */
        Optional<SessionRecord> attempt(SessionRecord session, StepUpChallenge challenge, Instant now);
    }

    /**
     * The engine step-up authorization seam. The session runtime binds it to the engine's
     * {@code StepUpHandler#initiate} and the push of the request it builds; a test binds a hand-built
     * request. The engine carries the challenge's {@code acr_values} / {@code max_age} into the
     * authorization request; keeping the confidential-client wiring behind the seam decouples the
     * coordinator from it.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface StepUpInitiation {

        /**
         * Builds the step-up authorization request (URL + transaction context) for the challenge.
         *
         * @param challenge the RFC 9470 challenge whose elevated parameters drive the request
         * @return the engine step-up request (authorization URL + transaction {@code FlowContext})
         */
        StepUpHandler.StepUpRequest initiate(StepUpChallenge challenge);
    }

    /**
     * The framework-agnostic result of step-up coordination: either the challenge is already
     * {@link Kind#SATISFIED} (no browser re-drive is owed) or the browser must be
     * {@link Kind#RE_DRIVE re-driven} through the auth-code flow carrying the browser-binding
     * {@code Set-Cookie}. Token material never appears here.
     *
     * @param kind             which of the two step-up outcomes occurred
     * @param session          the elevated session, {@code null} for anything but {@link Kind#SATISFIED}
     * @param location         the step-up redirect target, {@code null} for anything but {@link Kind#RE_DRIVE}
     * @param setCookieHeaders the browser-binding {@code Set-Cookie} header values, empty when satisfied
     * @author API Sheriff Team
     * @since 1.0
     */
    // cui-rewrite:disable AnnotationNewlineFormat
    public record StepUpOutcome(
    Kind kind,
    @Nullable SessionRecord session,
    @Nullable String location,
    List<String> setCookieHeaders) {

        /**
         * The two terminal states of a step-up coordination.
         *
         * @author API Sheriff Team
         * @since 1.0
         */
        public enum Kind {
            /**
             * The session already satisfies the challenge — no browser re-drive is owed, and the token the
             * upstream refused is not replayed: the caller answers without the upstream.
             */
            SATISFIED,
            /** The browser is re-driven through the auth-code flow with the elevated parameters. */
            RE_DRIVE
        }

        /**
         * Canonical constructor rejecting an absent kind and defensively copying the cookies.
         */
        public StepUpOutcome {
            Objects.requireNonNull(kind, "kind");
            setCookieHeaders = setCookieHeaders == null ? List.of() : List.copyOf(setCookieHeaders);
        }

        /**
         * A satisfied outcome carrying the session that already meets the challenge.
         *
         * @param session the session whose authentication context now satisfies the challenge
         * @return the satisfied outcome
         */
        public static StepUpOutcome satisfied(SessionRecord session) {
            Objects.requireNonNull(session, "session");
            return new StepUpOutcome(Kind.SATISFIED, session, null, List.of());
        }

        /**
         * A re-drive outcome carrying the step-up redirect and the browser-binding {@code Set-Cookie}.
         *
         * @param location         the step-up authorization URL to redirect the browser to
         * @param setCookieHeaders the browser-binding {@code Set-Cookie} header values
         * @return the re-drive outcome
         */
        public static StepUpOutcome reDrive(String location, List<String> setCookieHeaders) {
            Objects.requireNonNull(location, "location");
            return new StepUpOutcome(Kind.RE_DRIVE, null, location, setCookieHeaders);
        }

        /**
         * @return {@code true} when the challenge is already satisfied (no browser re-drive is owed)
         */
        public boolean isSatisfied() {
            return kind == Kind.SATISFIED;
        }
    }
}
