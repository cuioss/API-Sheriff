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
package de.cuioss.sheriff.gateway.bff.challenge;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator;
import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage.RefreshResult;
import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage.ScopeRefresh;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * The per-request decision of the upstream-signalled step-up leg: what the edge does with an upstream
 * answer that carries a step-up challenge, for a request a session was let through with on a route whose
 * effective {@code auth} block declares {@code upstream_step_up: true}.
 * <p>
 * <strong>Refresh first, replay once.</strong> An RFC 6750 {@code insufficient_scope} challenge naming
 * scopes {@code s} is answered without the browser when all of the following hold:
 * <ul>
 *   <li>the request was dispatched without a body, so it can be sent to the upstream a second time
 *       exactly as it was sent the first time (ADR-0060 framing, no replay buffer anywhere). The edge's
 *       dispatch frames a {@code GET} or {@code HEAD} without a declared length as bodyless; every other
 *       request, an {@code OPTIONS} or {@code DELETE} without a declared length included, is framed as
 *       streamed and is never a replay candidate;</li>
 *   <li>a bearer was relayed for it ({@code auth.token_relay} is in force) — a request that carried no
 *       token has no token a refresh could replace;</li>
 *   <li>the request's {@code Cookie} header still resolves the session the request was relayed with —
 *       its access token is the one relayed. When the session stage re-bound the session on the way in,
 *       the header names the binding that re-bind rotated away, and a second exchange started from it
 *       would present a refresh token the identity provider has already retired;</li>
 *   <li>every member of {@code s} lies inside the session's granted scope set {@code S}.</li>
 * </ul>
 * The leg then makes exactly one call through the {@link ScopeRefresh} seam the session stage uses,
 * requesting the session's active set {@code A} united with {@code s}. That seam is the refresh
 * coordinator's scope-driven leg: it shares the coordinator's single-flight exclusion per session and its
 * record-named write, so a refresh that loses a race to a concurrent widening stores nothing, abandons the
 * rotated refresh token it obtained and reports {@link RefreshResult.NoSession no session}. The outcome
 * decides the answer:
 * <ul>
 *   <li>{@link RefreshResult.Mediate mediate} with a session whose active set carries every member of
 *       {@code s} and every scope the route needs ({@link Route#neededScopes()}) —
 *       {@link UpstreamDecision.Replay replay} the request once with the refreshed access token, emitting
 *       the re-bind's {@code Set-Cookie} lines;</li>
 *   <li>{@link RefreshResult.Mediate mediate} with a session still short of a member of {@code s} or of
 *       a route-needed scope — a processed refresh may narrow the active set — the browser leg, still
 *       emitting the re-bind's {@code Set-Cookie} lines. No request is replayed with a token short of
 *       what the route needs;</li>
 *   <li>{@link RefreshResult.SessionEnded session ended} — the refresh-failure answer together with the
 *       binding's clearing cookies;</li>
 *   <li>{@link RefreshResult.RequestFailed request failed} and {@link RefreshResult.NoSession no
 *       session} — the refresh-failure answer without a clearing cookie: nothing was destroyed, and a
 *       clearing cookie could delete a cookie the browser was just given by the widening that won.</li>
 * </ul>
 * The refresh-failure answer is {@code 401} {@code application/problem+json}
 * ({@link EventType#TOKEN_MISSING}) — the answer the session stage gives an API request a refresh left
 * without a token, under either {@code oidc.session.refresh.on_failure} policy. The challenged upstream
 * response is already in hand, so no login redirect is offered here.
 * <p>
 * <strong>The browser leg.</strong> Every other challenge — a scope outside {@code S}, a body-bearing
 * request, a request relayed without a bearer, a stale {@code Cookie} header, a refresh that did not
 * obtain the scopes, and every RFC 9470 {@code insufficient_user_authentication} challenge the session the
 * request was relayed with does not already satisfy — is answered
 * with the step-up problem instead of the upstream answer: {@code 403} {@code application/problem+json}
 * ({@link EventType#UPSTREAM_STEP_UP_REQUIRED}) whose one extension member, {@code step_up_url}, points
 * at the step-up endpoint on {@code oidc.step_up.path}:
 * <ul>
 *   <li>{@code {oidc.step_up.path}?scope={s}} for a scope challenge — the demanded tokens space-joined
 *       and percent-encoded;</li>
 *   <li>{@code {oidc.step_up.path}?acr_values={…}&max_age={…}} for an RFC 9470 challenge, each parameter
 *       present only when the challenge names it, {@code acr_values} percent-encoded.</li>
 * </ul>
 * Every {@code step_up_url} carries at least one parameter, so it reaches the endpoint's upstream-signalled
 * trigger and its completion page, never the route trigger a parameterless URL would be read as. An RFC 9470
 * challenge naming neither {@code acr_values} nor {@code max_age} never reaches the leg: the engine's parser
 * reads it as no challenge, so {@link UpstreamChallenge#parse} classifies it {@link UpstreamChallenge.None}
 * and the upstream answer is relayed.
 * The application opens that URL in a popup or a hidden iframe; the step-up endpoint widens or steps up
 * the live session and lands on a completion page that reports the outcome to the application. The URL
 * carries no request query, no token and no session id, and the problem carries no
 * {@code missing_scopes} member — that member names boot-configured scopes only. A gateway without
 * {@code oidc.step_up.path} — which boot validation refuses to combine with {@code upstream_step_up} —
 * answers the problem without the member.
 * <p>
 * <strong>The loop guard.</strong> This leg adds at most one refresh, at most one replay and at most one
 * step-up answer of its own to a challenged request — beside any refresh the session stage already made
 * for the same request before dispatch (the ADR-0057 scope-driven or near-expiry refresh):
 * <ul>
 *   <li>a scope challenge for scopes the relayed access token already carries — every member of
 *       {@code s} lies in the active set {@code A} of the session whose token was relayed — is answered
 *       the terminal {@code 403} {@link EventType#UPSTREAM_STEP_UP_REQUIRED} without a
 *       {@code step_up_url}, whether the request has a body or not: the upstream refuses a token that
 *       already holds what it asks for, so neither a refresh nor a widening can cure it, and a
 *       {@code step_up_url} would only send the application round the same loop;</li>
 *   <li>an RFC 9470 challenge the session whose access token was relayed already satisfies — judged by
 *       the {@link StepUpCoordinator.SilentSatisfaction} check the step-up coordinator uses: its
 *       {@code acr} among the demanded {@code acr_values} and its {@code auth_time} within the demanded
 *       {@code max_age} — is answered the same terminal {@code 403}: the upstream refused a token whose
 *       authentication already meets what it asks for, so a browser step-up would obtain nothing new;</li>
 *   <li>the answer to the one replay is read by {@link #decideReplayed} and never refreshed or replayed
 *       again: it is relayed when it carries no challenge, answered with the terminal {@code 403} when it
 *       challenges scopes the replayed token carries, and answered with the browser leg otherwise.</li>
 * </ul>
 * The terminal answer is recorded as {@link BffLogMessages.WARN#UPSTREAM_CHALLENGE_ALREADY_SATISFIED} the
 * first time per route id and challenge kind, and at {@code DEBUG} afterwards (ADR-0051).
 * <p>
 * <strong>Untrusted input.</strong> The scope names and the authentication context come from the
 * upstream; they passed the grammar and bounds of {@link UpstreamChallenge}, are compared against the
 * session's sets only, and reach the client only percent-encoded inside the gateway-built
 * {@code step_up_url} (ADR-0081). Nothing of the challenge, of a token or of the session is logged: the
 * diagnostics name the route id and the challenge kind alone.
 * <p>
 * Framework-free and thread-safe: the instance holds immutable collaborators and a concurrent latch of
 * the route and challenge kinds already recorded, bounded by the configured routes.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class UpstreamStepUp {

    private static final CuiLogger LOGGER = new CuiLogger(UpstreamStepUp.class);

    /** The problem extension member naming the URL the browser leg is started at. */
    public static final String STEP_UP_URL_MEMBER = "step_up_url";

    private static final String SCOPE_PARAMETER = "scope";
    private static final String ACR_VALUES_PARAMETER = "acr_values";
    private static final String MAX_AGE_PARAMETER = "max_age";

    private final SessionBinding sessionBinding;
    private final ScopeRefresh scopeRefresh;
    private final StepUpCoordinator.SilentSatisfaction sessionSatisfaction;
    private final @Nullable String stepUpPath;
    private final Clock clock;

    /**
     * The route and challenge kinds already recorded at {@code WARN} for a challenge the session already
     * satisfies. Bounded by the configured routes times the two challenge kinds.
     */
    private final Set<ReportedChallenge> satisfiedChallengesReported = ConcurrentHashMap.newKeySet();

    /** One latch entry: a route id and the {@code error} value of the challenge recorded for it. */
    private record ReportedChallenge(String routeId, String challengeKind) {
    }

    /**
     * Assembles the leg over the session runtime's own collaborators.
     *
     * @param sessionBinding the mode-neutral session binding the challenged request's session is
     *                       re-resolved through, and whose clearing cookies an ended session emits
     * @param scopeRefresh   the scope-driven refresh seam the session stage uses — the refresh
     *                       coordinator's scope-driven leg, or the pass-through binding when transparent
     *                       refresh is off, which sends every scope challenge to the browser leg
     * @param sessionSatisfaction the check whether a session already satisfies an RFC 9470 challenge — the
     *                       one the step-up coordinator is bound to; a satisfied verdict is answered the
     *                       terminal {@code 403}
     * @param stepUpPath     the configured {@code oidc.step_up.path} the {@code step_up_url} is built on;
     *                       {@code null} when none is configured, in which case the browser leg's problem
     *                       carries no {@code step_up_url}
     * @param clock          the reference clock (TTL anchor for session resolution and refresh, and the
     *                       instant a session's {@code auth_time} is judged at)
     */
    public UpstreamStepUp(SessionBinding sessionBinding, ScopeRefresh scopeRefresh,
            StepUpCoordinator.SilentSatisfaction sessionSatisfaction, @Nullable String stepUpPath, Clock clock) {
        this.sessionBinding = Objects.requireNonNull(sessionBinding, "sessionBinding");
        this.scopeRefresh = Objects.requireNonNull(scopeRefresh, "scopeRefresh");
        this.sessionSatisfaction = Objects.requireNonNull(sessionSatisfaction, "sessionSatisfaction");
        this.stepUpPath = stepUpPath;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Decides what the edge does with a challenged upstream answer.
     *
     * @param route         the selected route: it names the route in the diagnostics, and its needed scopes
     *                      decide whether a refreshed session may replay the request
     * @param challenge     the classified upstream challenge
     * @param cookieHeader  the raw request {@code Cookie} header value the session is re-resolved from,
     *                      may be absent
     * @param relayedBearer the access token relayed to the upstream as {@code Authorization: Bearer},
     *                      {@code null} when none was relayed ({@code auth.token_relay: false})
     * @param bodyless      whether the request was dispatched without a body
     * @return {@link UpstreamDecision#relay() relay} for {@link UpstreamChallenge.None}; otherwise a
     *         {@link UpstreamDecision.Replay replay} or an {@link UpstreamDecision.Answer answer}
     */
    public UpstreamDecision decide(Route route, UpstreamChallenge challenge, @Nullable String cookieHeader,
            @Nullable String relayedBearer, boolean bodyless) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(challenge, "challenge");
        return switch (challenge) {
            case UpstreamChallenge.None _ -> UpstreamDecision.relay();
            case UpstreamChallenge.InsufficientScope(Set<String> scopes) ->
                decideScope(route, scopes, cookieHeader, relayedBearer, bodyless);
            case UpstreamChallenge.InsufficientUserAuthentication(StepUpChallenge stepUp) ->
                decideAuthentication(route, stepUp, cookieHeader, relayedBearer);
        };
    }

    /**
     * Decides what the edge does with the answer to the one replay a {@link UpstreamDecision.Replay} made —
     * the loop guard. The answer is never refreshed or replayed again, whatever it carries:
     * <ul>
     *   <li>no step-up challenge — relayed as the client's one response (an empty result);</li>
     *   <li>an {@code insufficient_scope} challenge for scopes the replayed access token already carries
     *       ({@code replay.activeScopes()}) — the terminal {@code 403} without a {@code step_up_url}: the
     *       gateway relayed what the upstream asks for, so neither a refresh nor a widening can cure it;</li>
     *   <li>an {@code insufficient_scope} challenge for any other scope, and every RFC 9470 challenge — the
     *       browser leg, exactly as on a first answer.</li>
     * </ul>
     * The refresh's {@code Set-Cookie} lines the replay carried are the edge's to emit; an answer returned
     * here carries none of its own.
     *
     * @param route     the selected route, named in the diagnostics only
     * @param challenge the classified challenge of the replay's answer
     * @param replay    the replay whose answer is decided
     * @return the answer the client receives instead of the replay's answer; empty when the replay's
     *         answer is relayed
     */
    public Optional<UpstreamDecision.Answer> decideReplayed(Route route, UpstreamChallenge challenge,
            UpstreamDecision.Replay replay) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(challenge, "challenge");
        Objects.requireNonNull(replay, "replay");
        return switch (challenge) {
            case UpstreamChallenge.None _ -> Optional.empty();
            case UpstreamChallenge.InsufficientScope(Set<String> scopes)
            when replay.activeScopes().containsAll(scopes) ->
                Optional.of(alreadySatisfied(route, UpstreamChallenge.InsufficientScope.ERROR));
            case UpstreamChallenge.InsufficientScope(Set<String> scopes) ->
                Optional.of(browserStepUp(route, scopeQuery(scopes), List.of()));
            case UpstreamChallenge.InsufficientUserAuthentication(StepUpChallenge stepUp) ->
                Optional.of(browserStepUp(route, authenticationQuery(stepUp), List.of()));
        };
    }

    /**
     * The scope challenge: the terminal answer when the relayed token already carries the scopes, one
     * refresh and one replay when the request and the session allow it, the browser leg otherwise.
     */
    private UpstreamDecision decideScope(Route route, Set<String> scopes, @Nullable String cookieHeader,
            @Nullable String relayedBearer, boolean bodyless) {
        if (relayedBearer == null) {
            return browserStepUp(route, scopeQuery(scopes), List.of());
        }
        Instant now = clock.instant();
        Optional<SessionRecord> resolved = sessionBinding.resolve(cookieHeader, now);
        // The session whose access token was relayed: only its active set is what the upstream was shown.
        Optional<SessionRecord> relayedWith = resolved.filter(live -> relayedBearer.equals(live.accessToken()));
        if (relayedWith.isPresent() && relayedWith.get().activeScopes().containsAll(scopes)) {
            return alreadySatisfied(route, UpstreamChallenge.InsufficientScope.ERROR);
        }
        if (!bodyless) {
            return browserStepUp(route, scopeQuery(scopes), List.of());
        }
        if (resolved.isEmpty()) {
            // The session the request was let through with is gone by now — ended by something else
            // while the upstream answered. Nothing was destroyed here, so nothing is cleared.
            LOGGER.debug("Session of a challenged request on route '%s' no longer resolves — answering the "
                    + "refresh failure", route.id());
            return refreshFailure(route, List.of());
        }
        if (relayedWith.isEmpty() || !relayedWith.get().grantedScopes().containsAll(scopes)) {
            return browserStepUp(route, scopeQuery(scopes), List.of());
        }
        return refreshAndReplay(route, relayedWith.get(), scopes, cookieHeader, now);
    }

    /**
     * The RFC 9470 challenge: the terminal answer when the session whose access token was relayed already
     * satisfies it, the browser leg otherwise. A request relayed without a bearer, or whose {@code Cookie}
     * header no longer resolves the session it was relayed with, gets the browser leg.
     */
    private UpstreamDecision decideAuthentication(Route route, StepUpChallenge challenge,
            @Nullable String cookieHeader, @Nullable String relayedBearer) {
        if (relayedBearer != null) {
            Instant now = clock.instant();
            boolean satisfied = sessionBinding.resolve(cookieHeader, now)
                    .filter(live -> relayedBearer.equals(live.accessToken()))
                    .flatMap(relayedWith -> sessionSatisfaction.attempt(relayedWith, challenge, now))
                    .isPresent();
            if (satisfied) {
                return alreadySatisfied(route, StepUpChallengeParser.INSUFFICIENT_USER_AUTHENTICATION);
            }
        }
        return browserStepUp(route, authenticationQuery(challenge), List.of());
    }

    /**
     * The one refresh of a request, for the session's active set united with {@code scopes}, and what it
     * decides: the one replay, the browser leg, or the refresh-failure answer.
     */
    private UpstreamDecision refreshAndReplay(Route route, SessionRecord session, Set<String> scopes,
            @Nullable String cookieHeader, Instant now) {
        Set<String> requested = new TreeSet<>(session.activeScopes());
        requested.addAll(scopes);
        RefreshResult refreshed = scopeRefresh.refreshForScopes(session, cookieHeader, requested, now);
        return switch (refreshed) {
            case RefreshResult.Mediate(SessionBinding.BoundSession bound) -> {
                Set<String> refreshedActive = bound.session().activeScopes();
                if (refreshedActive.containsAll(scopes) && refreshedActive.containsAll(route.neededScopes())) {
                    LOGGER.debug("Upstream of route '%s' challenged a scope the refresh obtained — replaying the "
                            + "bodyless request once", route.id());
                    yield UpstreamDecision.replay(bound.session().accessToken(), refreshedActive,
                            bound.setCookieHeaders());
                }
                // Kept, but the refreshed active set lacks a challenged scope or a scope the route needs — a
                // narrower grant (a processed refresh may narrow the active set), a refresh that is backing
                // off, or no refresh path at all. The request is never replayed short of either set.
                yield browserStepUp(route, scopeQuery(scopes), bound.setCookieHeaders());
            }
            case RefreshResult.SessionEnded() -> refreshFailure(route, sessionBinding.clearingSetCookieHeaders());
            case RefreshResult.RequestFailed() -> refreshFailure(route, List.of());
            // A refresh that lost a race to a widening, or a session ended elsewhere meanwhile: nothing was
            // destroyed here, so nothing is cleared.
            case RefreshResult.NoSession() -> refreshFailure(route, List.of());
        };
    }

    /**
     * The loop guard's terminal answer to a challenge the session already satisfies: the step-up problem
     * without a {@code step_up_url}, since neither a refresh nor a browser step-up can cure a refusal of a
     * token that already holds what the upstream asks for. Recorded as
     * {@link BffLogMessages.WARN#UPSTREAM_CHALLENGE_ALREADY_SATISFIED} the first time per route and
     * challenge kind, at {@code DEBUG} afterwards.
     *
     * @param challengeKind the {@code error} value of the challenge, the only challenge text logged
     */
    private UpstreamDecision.Answer alreadySatisfied(Route route, String challengeKind) {
        if (satisfiedChallengesReported.add(new ReportedChallenge(route.id(), challengeKind))) {
            LOGGER.warn(BffLogMessages.WARN.UPSTREAM_CHALLENGE_ALREADY_SATISFIED, route.id(), challengeKind);
        } else {
            LOGGER.debug("Upstream of route '%s' answered a %s challenge the session already satisfies again — "
                    + "answering 403 without a step-up URL", route.id(), challengeKind);
        }
        return new UpstreamDecision.Answer(new GatewayException(EventType.UPSTREAM_STEP_UP_REQUIRED,
                "upstream challenged a request its session already satisfies on route " + route.id()), List.of());
    }

    /**
     * The browser leg: the step-up problem instead of the upstream answer, carrying the
     * {@code step_up_url} built from {@code query} and emitting {@code setCookies}.
     */
    private UpstreamDecision.Answer browserStepUp(Route route, String query, List<String> setCookies) {
        LOGGER.debug("Upstream of route '%s' answered a step-up challenge — answering the step-up instead of "
                + "relaying it", route.id());
        Map<String, Object> members = new LinkedHashMap<>();
        if (stepUpPath != null) {
            members.put(STEP_UP_URL_MEMBER, stepUpPath + "?" + query);
        }
        return new UpstreamDecision.Answer(new GatewayException(EventType.UPSTREAM_STEP_UP_REQUIRED,
                "upstream signalled a step-up challenge on route " + route.id(), members), setCookies);
    }

    /** The {@code step_up_url} query of a scope challenge: the tokens space-joined, percent-encoded. */
    private static String scopeQuery(Set<String> scopes) {
        return SCOPE_PARAMETER + "=" + percentEncoded(String.join(" ", scopes));
    }

    /**
     * The {@code step_up_url} query of an RFC 9470 challenge: {@code acr_values} percent-encoded and
     * {@code max_age}, each only when the challenge names it.
     */
    private static String authenticationQuery(StepUpChallenge challenge) {
        StringJoiner query = new StringJoiner("&");
        challenge.getAcrValues().ifPresent(acr -> query.add(ACR_VALUES_PARAMETER + "=" + percentEncoded(acr)));
        challenge.getMaxAge().ifPresent(maxAge -> query.add(MAX_AGE_PARAMETER + "=" + maxAge));
        return query.toString();
    }

    /**
     * Percent-encodes a query value: the form encoding of {@link URLEncoder}, with its {@code +} for a
     * space written as {@code %20}. A literal {@code +} is already {@code %2B} by then, so every
     * remaining {@code +} was a space.
     */
    private static String percentEncoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * The refresh-failure answer: {@code 401}, emitting {@code setCookies} — the binding's clearing cookies
     * for a session the refresh ended, nothing otherwise.
     */
    private static UpstreamDecision refreshFailure(Route route, List<String> setCookies) {
        return UpstreamDecision.answer(new GatewayException(EventType.TOKEN_MISSING,
                "Upstream-signalled token refresh failed for session route " + route.id()), setCookies);
    }
}
