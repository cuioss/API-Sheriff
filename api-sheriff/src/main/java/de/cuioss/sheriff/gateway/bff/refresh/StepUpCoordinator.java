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
 * ({@code acr_values} / {@code max_age}) and replay the original request. The gateway re-implements
 * <strong>no</strong> OAuth leg: the engine ({@code token-sheriff-client}) owns the RFC 9470
 * challenge grammar ({@link StepUpChallengeParser}) and the step-up authorization-request
 * construction ({@link StepUpHandler} — carrying the elevated {@code acr_values} / {@code max_age}
 * into the auth-code flow). This coordinator only orchestrates the gateway-side concerns.
 * <p>
 * The two-step orchestration:
 * <ol>
 *   <li><strong>Silent satisfaction first.</strong> The {@link SilentSatisfaction} seam attempts to
 *       satisfy the challenge without a user-interactive redirect (the current session may already
 *       meet the demanded context, or the IdP may elevate silently). When it succeeds the original
 *       request is {@linkplain StepUpOutcome#satisfied(SessionRecord) replayed} straight away with
 *       the elevated session.</li>
 *   <li><strong>Re-drive otherwise.</strong> When silent satisfaction is not possible the engine
 *       builds a step-up authorization request carrying the challenge's elevated parameters; the
 *       coordinator persists its transaction as a single-use {@link PendingAuthorizationRecord}
 *       (whose same-origin-validated return URL is the URL of the request being replayed), mints the
 *       browser-binding cookie, and {@linkplain StepUpOutcome#reDrive(String, List) re-drives} the
 *       browser through the auth-code flow — exactly the {@code LoginFlow} shape, only with the
 *       elevated parameters. The recorded return URL is same-origin-validated so the post-step-up
 *       redirect is never an open redirect.</li>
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
 * ({@link de.cuioss.sheriff.gateway.config.model.AuthConfig#effectiveUpstreamStepUp()}); that gate
 * is the runtime's concern, and the coordinator reads no enablement switch of its own.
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
    private final String gatewayOrigin;
    private final String defaultReturnUrl;
    private final Set<String> stepUpScopes;
    private final Clock clock;

    /**
     * Assembles the coordinator with the engine step-up seams and the gateway-side stores.
     * <p>
     * <strong>Step-up requested scope set (PLAN-20 residual).</strong> The engine builds the step-up
     * authorization request from the static base configuration, so its {@code scope} is always
     * {@code oidc.scopes}, whatever the session's active scope set is. The re-drive pending record
     * honestly records that static set as its requested scopes, which is what the callback falls back
     * to when the step-up access token carries no {@code scope} claim. Requesting the session's active
     * set on the step-up leg is PLAN-20's question (see ADR-0048's consequences).
     *
     * @param silentSatisfaction the silent-step-up seam (bound to the engine's silent elevation; a
     *                           test binds a fixed present/absent result)
     * @param stepUpInitiation   the engine step-up authorization seam (bound to
     *                           {@code StepUpHandler#initiate} and the push of the request it builds;
     *                           a test binds a hand-built request)
     * @param pendingStore       the single-use pending-authorization store the re-drive transaction
     *                           is persisted to
     * @param bindingCookieCodec the browser-binding cookie codec
     * @param gatewayOrigin      the gateway's own origin (the {@code redirect_uri} origin) used to
     *                           same-origin-validate the replay return URL
     * @param defaultReturnUrl   the resolved {@code oidc.login.default_return_url} ({@code /} when
     *                           unset): the replay target when no valid same-origin replay URL is
     *                           supplied
     * @param stepUpScopes       the scope set the step-up authorization request is built with (the
     *                           static {@code oidc.scopes}), recorded on every re-drive pending record
     * @param clock              the clock read once the step-up push returned, for the instant the
     *                           pending store purges expired records at
     */
    @SuppressWarnings("java:S107") // the coordinator's collaborators; each is a distinct seam or setting
    public StepUpCoordinator(SilentSatisfaction silentSatisfaction, StepUpInitiation stepUpInitiation,
            PendingAuthorizationStore pendingStore, BindingCookieCodec bindingCookieCodec, String gatewayOrigin,
            String defaultReturnUrl, Collection<String> stepUpScopes, Clock clock) {
        this.challengeParser = new StepUpChallengeParser();
        this.silentSatisfaction = Objects.requireNonNull(silentSatisfaction, "silentSatisfaction");
        this.stepUpInitiation = Objects.requireNonNull(stepUpInitiation, "stepUpInitiation");
        this.pendingStore = Objects.requireNonNull(pendingStore, "pendingStore");
        this.bindingCookieCodec = Objects.requireNonNull(bindingCookieCodec, "bindingCookieCodec");
        this.gatewayOrigin = Objects.requireNonNull(gatewayOrigin, "gatewayOrigin");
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
     * Coordinates a detected step-up challenge: attempts silent satisfaction, else re-drives the
     * auth-code flow with the challenge's elevated parameters and records the replay target.
     *
     * @param session   the live session whose upstream call was challenged
     * @param challenge the parsed RFC 9470 challenge (from {@link #detectChallenge})
     * @param replayUrl the URL of the request to replay after step-up (same-origin-validated)
     * @param quotaKey  the requester's canonical source, recorded on the re-drive pending record for the
     *                  store's per-source cap
     * @param now       the reference instant: the re-drive pending record's TTL anchor and the instant
     *                  of the silent attempt. The store's purge uses the admission-time clock reading
     *                  taken after the step-up push returned
     * @return {@link StepUpOutcome#satisfied(SessionRecord) satisfied} when silent elevation worked,
     *         otherwise {@link StepUpOutcome#reDrive(String, List) reDrive} carrying the redirect and
     *         the browser-binding {@code Set-Cookie}
     * @throws de.cuioss.sheriff.gateway.events.GatewayException with
     *                                                           {@code PENDING_AUTHORIZATION_SATURATED}
     *                                                           when a re-drive finds the pending store
     *                                                           full of live records
     */
    public StepUpOutcome coordinate(SessionRecord session, StepUpChallenge challenge, @Nullable String replayUrl,
            String quotaKey, Instant now) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(challenge, "challenge");
        Objects.requireNonNull(quotaKey, "quotaKey");
        Objects.requireNonNull(now, "now");

        Optional<SessionRecord> elevated = silentSatisfaction.attempt(session, challenge, now);
        if (elevated.isPresent()) {
            LOGGER.debug("Step-up challenge satisfied silently — replaying the original request");
            return StepUpOutcome.satisfied(elevated.get());
        }

        StepUpHandler.StepUpRequest request = stepUpInitiation.initiate(challenge);
        String returnUrl = replayUrl != null
                && PendingAuthorizationRecord.sameOrigin(replayUrl, gatewayOrigin)
                ? replayUrl : defaultReturnUrl;
        // The step-up request is built from the static base configuration, so the scope set it asked
        // for is stepUpScopes (the PLAN-20 residual), never the session's active set.
        PendingAuthorizationRecord pending = PendingAuthorizationRecord.create(request.context(), returnUrl,
                stepUpScopes, quotaKey, now);
        // The record's TTL runs from now; the store purges at a reading taken after the push returned, so
        // records that expired during the push do not count against the capacity.
        pendingStore.store(pending, clock.instant());
        LOGGER.debug("Step-up challenge requires re-authentication — re-driving the auth-code flow");
        List<String> setCookies = List.of(bindingCookieCodec.toSetCookieHeader(pending.id()));
        return StepUpOutcome.reDrive(request.authorizationUrl(), setCookies);
    }

    /**
     * The silent-step-up seam. The session runtime binds it to the engine's attempt to elevate the
     * authentication context without a user-interactive redirect (the current session may already
     * satisfy the demanded {@code acr}, or the IdP may elevate silently); a test binds a fixed
     * present/absent result. An empty result means a full user-interactive re-drive is required.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface SilentSatisfaction {

        /**
         * Attempts to satisfy the step-up challenge without a browser redirect.
         *
         * @param session   the live session being elevated
         * @param challenge the RFC 9470 challenge demanding a stronger authentication context
         * @param now       the reference instant
         * @return the elevated session when satisfied silently, empty when a re-drive is required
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
     * The framework-agnostic result of step-up coordination: either the challenge was
     * {@link Kind#SATISFIED} silently (replay the original request with the elevated session) or the
     * browser must be {@link Kind#RE_DRIVE re-driven} through the auth-code flow carrying the
     * browser-binding {@code Set-Cookie}. Token material never appears here.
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
            /** The challenge was satisfied silently — the original request is replayed. */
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
         * A silently-satisfied outcome carrying the elevated session for the replay.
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
         * @return {@code true} when the challenge was satisfied silently (the request is replayed)
         */
        public boolean isSatisfied() {
            return kind == Kind.SATISFIED;
        }
    }
}
