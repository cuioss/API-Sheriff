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


import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage.RefreshResult;
import de.cuioss.sheriff.gateway.bff.runtime.SessionAuthenticationStage.ScopeRefresh;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.routing.Route;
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
 *       {@code s} — {@link UpstreamDecision.Replay replay} the request once with the refreshed access
 *       token, emitting the re-bind's {@code Set-Cookie} lines;</li>
 *   <li>{@link RefreshResult.Mediate mediate} with a session still short of a member of {@code s} — the
 *       browser leg, still emitting the re-bind's {@code Set-Cookie} lines;</li>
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
 * obtain the scopes, and every RFC 9470 {@code insufficient_user_authentication} challenge — is answered
 * with the step-up problem instead of the upstream answer: {@code 403} {@code application/problem+json}
 * ({@link EventType#UPSTREAM_STEP_UP_REQUIRED}) whose one extension member, {@code step_up_url}, points
 * at the step-up endpoint on {@code oidc.step_up.path}:
 * <ul>
 *   <li>{@code {oidc.step_up.path}?scope={s}} for a scope challenge — the demanded tokens space-joined
 *       and percent-encoded;</li>
 *   <li>{@code {oidc.step_up.path}?acr_values={…}&max_age={…}} for an RFC 9470 challenge, each parameter
 *       present only when the challenge names it, {@code acr_values} percent-encoded.</li>
 * </ul>
 * The application opens that URL in a popup or a hidden iframe; the step-up endpoint widens or steps up
 * the live session and lands on a completion page that reports the outcome to the application. The URL
 * carries no request query, no token and no session id, and the problem carries no
 * {@code missing_scopes} member — that member names boot-configured scopes only. A gateway without
 * {@code oidc.step_up.path} — which boot validation refuses to combine with {@code upstream_step_up} —
 * answers the problem without the member.
 * <p>
 * <strong>Untrusted input.</strong> The scope names and the authentication context come from the
 * upstream; they passed the grammar and bounds of {@link UpstreamChallenge}, are compared against the
 * session's sets only, and reach the client only percent-encoded inside the gateway-built
 * {@code step_up_url} (ADR-0081). Nothing of the challenge, of a token or of the session is logged: the
 * diagnostics name the route id alone.
 * <p>
 * Framework-free and thread-safe: the instance holds immutable collaborators only.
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
    private final @Nullable String stepUpPath;
    private final Clock clock;

    /**
     * Assembles the leg over the session runtime's own collaborators.
     *
     * @param sessionBinding the mode-neutral session binding the challenged request's session is
     *                       re-resolved through, and whose clearing cookies an ended session emits
     * @param scopeRefresh   the scope-driven refresh seam the session stage uses — the refresh
     *                       coordinator's scope-driven leg, or the pass-through binding when transparent
     *                       refresh is off, which sends every scope challenge to the browser leg
     * @param stepUpPath     the configured {@code oidc.step_up.path} the {@code step_up_url} is built on;
     *                       {@code null} when none is configured, in which case the browser leg's problem
     *                       carries no {@code step_up_url}
     * @param clock          the reference clock (TTL anchor for session resolution and refresh)
     */
    public UpstreamStepUp(SessionBinding sessionBinding, ScopeRefresh scopeRefresh, @Nullable String stepUpPath,
            Clock clock) {
        this.sessionBinding = Objects.requireNonNull(sessionBinding, "sessionBinding");
        this.scopeRefresh = Objects.requireNonNull(scopeRefresh, "scopeRefresh");
        this.stepUpPath = stepUpPath;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Decides what the edge does with a challenged upstream answer.
     *
     * @param route         the selected route, named in the diagnostics only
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
                browserStepUp(route, authenticationQuery(stepUp), List.of());
        };
    }

    /**
     * The scope challenge: one refresh and one replay when the request and the session allow it, the
     * browser leg otherwise.
     */
    private UpstreamDecision decideScope(Route route, Set<String> scopes, @Nullable String cookieHeader,
            @Nullable String relayedBearer, boolean bodyless) {
        if (!bodyless || relayedBearer == null) {
            return browserStepUp(route, scopeQuery(scopes), List.of());
        }
        Instant now = clock.instant();
        Optional<SessionRecord> resolved = sessionBinding.resolve(cookieHeader, now);
        if (resolved.isEmpty()) {
            // The session the request was let through with is gone by now — ended by something else
            // while the upstream answered. Nothing was destroyed here, so nothing is cleared.
            LOGGER.debug("Session of a challenged request on route '%s' no longer resolves — answering the "
                    + "refresh failure", route.id());
            return refreshFailure(route, List.of());
        }
        SessionRecord session = resolved.get();
        if (!relayedBearer.equals(session.accessToken()) || !session.grantedScopes().containsAll(scopes)) {
            return browserStepUp(route, scopeQuery(scopes), List.of());
        }
        Set<String> requested = new TreeSet<>(session.activeScopes());
        requested.addAll(scopes);
        RefreshResult refreshed = scopeRefresh.refreshForScopes(session, cookieHeader, requested, now);
        return switch (refreshed) {
            case RefreshResult.Mediate(SessionBinding.BoundSession bound) -> {
                if (bound.session().activeScopes().containsAll(scopes)) {
                    LOGGER.debug("Upstream of route '%s' challenged a scope the refresh obtained — replaying the "
                            + "bodyless request once", route.id());
                    yield UpstreamDecision.replay(bound.session().accessToken(), bound.setCookieHeaders());
                }
                // Kept, but the refresh did not obtain the set — a narrower grant, a refresh that is
                // backing off, or no refresh path at all. The request is never replayed short.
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
     * The browser leg: the step-up problem instead of the upstream answer, carrying the
     * {@code step_up_url} built from {@code query} and emitting {@code setCookies}.
     */
    private UpstreamDecision browserStepUp(Route route, String query, List<String> setCookies) {
        LOGGER.debug("Upstream of route '%s' answered a step-up challenge — answering the step-up instead of "
                + "relaying it", route.id());
        Map<String, Object> members = new LinkedHashMap<>();
        if (stepUpPath != null) {
            members.put(STEP_UP_URL_MEMBER, stepUpPath + "?" + query);
        }
        return UpstreamDecision.answer(new GatewayException(EventType.UPSTREAM_STEP_UP_REQUIRED,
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
