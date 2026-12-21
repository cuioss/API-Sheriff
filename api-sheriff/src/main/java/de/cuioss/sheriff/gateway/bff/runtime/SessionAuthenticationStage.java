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
package de.cuioss.sheriff.gateway.bff.runtime;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;


import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.pipeline.PipelineRequest;
import de.cuioss.sheriff.gateway.pipeline.QueryParameter;
import de.cuioss.sheriff.gateway.pipeline.SecurityHeadersStage;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * Stage 4 — the {@code require: session} runtime (D4), the server-session counterpart of the
 * offline bearer validation in {@code AuthenticationStage}. It replaces the boot-time rejection the
 * boot-time route assembly used to raise for session routes.
 * <p>
 * For a request selected onto a {@code require: session} route the stage:
 * <ol>
 *   <li>resolves the request's live {@link SessionRecord} through the mode-neutral
 *       {@link SessionBinding} seam (an expired / unknown / unreadable session is treated as
 *       unauthenticated) — no opaque session id appears in this stage's contract, so the stage is
 *       identical for a server-side store and for a stateless binding;</li>
 *   <li>on a live session, offers it to the single-flight {@link TokenRefresh} refresh seam (the D9
 *       hook — the seam owns the near-expiry decision, single-flight coalescing, and rotation; the
 *       unwired binding returns the session unchanged) and acts on the {@link RefreshResult} it
 *       returns:
 *       <ul>
 *         <li>{@link RefreshResult.Mediate mediate} — emits any {@code Set-Cookie} the seam returns, so
 *             a binding that re-binds on refresh reaches the browser on the same response, and
 *             continues with the session;</li>
 *         <li>{@link RefreshResult.SessionEnded session ended} — the seam itself ended the session, so the
 *             stage clears the browser's copy and then applies the refresh-failure response;</li>
 *         <li>{@link RefreshResult.RequestFailed request failed} — the session is still live but this
 *             request has no valid token to mediate, so the stage applies the refresh-failure response
 *             <em>without</em> clearing the cookie: the next request can still use the session.</li>
 *         <li>{@link RefreshResult.NoSession no session for this request} — the seam ended nothing: it
 *             could not resolve a session from this request's {@code Cookie} header a second time, a
 *             concurrent widening or step-up superseded its write, or — in server mode — something else
 *             (a logout, a back-channel logout, a login callback, an expiry sweep or an eviction) had
 *             already ended the session. The session may well be alive under a cookie value a step-up
 *             re-issued meanwhile, or a login callback may have given the browser a replacement
 *             session's cookie, so the stage applies the refresh-failure response <em>without</em> a
 *             clearing cookie: a clearing cookie here could delete the cookie the browser has just been
 *             given.</li>
 *       </ul>
 *       The refresh-failure response is the {@link OnFailure} policy
 *       ({@code oidc.session.refresh.on_failure}): {@link OnFailure#REAUTHENTICATE} re-drives the same
 *       negotiation as a missing session, {@link OnFailure#REJECT} answers {@code 401}
 *       {@code application/problem+json} for every request, navigation included;</li>
 *   <li>compares the session's active scope set {@code A} ({@link SessionRecord#activeScopes()})
 *       against the route's {@link Route#neededScopes() neededScopes} and obtains what is
 *       missing before anything is relayed (see <em>Scope enforcement</em> below);</li>
 *   <li>records the mediated access token on the request for automatic upstream injection as
 *       {@code Authorization: Bearer} ({@link PipelineRequest#mediatedBearer(String)} — never an
 *       operator-configured header) — but only when the route's effective {@code auth.token_relay}
 *       is {@code true} (the default). With {@code token_relay: false} the session is still
 *       resolved, refreshed, scope-checked and required, so the unauthenticated
 *       {@code 302}/{@code 401} negotiation and the scope enforcement are unchanged, yet no bearer is
 *       recorded and the upstream receives no {@code Authorization} header. The token material is
 *       never disclosed to the browser up to this point; the forward stage renders the bearer and the
 *       session cookie never crosses. The token recorded here is sender-constrained, and the
 *       constraint is not forwarded — see the next paragraph.</li>
 *   <li>reports the access to the binding ({@link SessionBinding#recordAccess}) and adds any cookie it
 *       returns to the response cookies — see <em>Idle timeout</em> below.</li>
 * </ol>
 * <strong>Idle timeout.</strong> A session ends when it has not been accessed for the idle timeout, and
 * this stage is the one place an access is counted: once per request, at the point the request is let
 * through to its route. A request that is refused, redirected into a login or a widening, or left
 * without a token by a refresh is not an access. The binding's {@code resolve} enforces the deadline,
 * so an idle-expired session reaches this stage as no session at all and is answered like any
 * unauthenticated request, with no clearing cookie. A long-lived response — a WebSocket, a stream —
 * counts as the one access at its start and does not keep the session alive afterwards.
 * <p>
 * <strong>A WebSocket relay ends with its session.</strong> The stage records the session a request was
 * let through with ({@link PipelineRequest#admittingSession()}); the edge closes a WebSocket relay
 * opened for that request at the session's absolute expiry and, where the session binding holds the
 * session server-side, when the session is destroyed or evicted. The passing of the idle deadline
 * closes nothing by itself: a relay is closed when the idle-expired session is evicted, which only a
 * server-side store does. A streamed HTTP or gRPC response is not closed by a session end.
 * <p>
 * <strong>The mediated access token is DPoP-bound, and the binding ends at the gateway
 * (ADR-0058).</strong> Every access token the gateway obtains is bound to its DPoP proof key, so that
 * token carries a {@code cnf} claim whose {@code jkt} member names that key. The gateway forwards it
 * as {@code Authorization: Bearer} and sends no DPoP proof with it: the proof key never leaves the
 * gateway, and a proof is valid for one request to one address. The sender constraint therefore holds
 * between the gateway and the identity provider only. An upstream must not check {@code cnf}: it
 * receives no proof to check it against, and one that enforces the claim rejects every request. With
 * {@code auth.token_relay: false} the question does not arise, because no token is forwarded at all.
 * <p>
 * An <strong>unauthenticated</strong> request is content-negotiated: a <em>navigation</em> request
 * (its {@code Accept} offers {@code text/html}) is redirected {@code 302} into the auth-code flow via
 * the {@link LoginInitiation} seam (short-circuiting the pipeline), requesting the selected route's
 * {@link Route#neededScopes() neededScopes}; anything else (an XHR / API call)
 * gets {@code 401} {@code application/problem+json} via {@link EventType#TOKEN_MISSING}.
 * <p>
 * <strong>Both negotiated answers name {@code Accept} in {@code Vary}.</strong> The unauthenticated
 * challenge and the missing-scope answer below are each chosen by the request's {@code Accept}, so the
 * stage merges {@code Accept} into the response's {@code Vary}
 * ({@link SecurityHeadersStage#addVary}) before it reads the header: the redirect and the problem
 * document alike carry it, and a shared cache cannot hand a browser's {@code 302} to an API client or
 * the reverse. A refresh failure answered under {@link OnFailure#REJECT} is not negotiated and gets no
 * {@code Accept} in its {@code Vary}.
 * <p>
 * <strong>A refused login or widening start.</strong> Both navigation redirects store a pending
 * record counted under the request's quota key, which the stage derives through
 * {@link PendingQuotaKeys} and hands to the seam. When the pending store is full of live records the
 * seam raises {@link EventType#PENDING_AUTHORIZATION_SATURATED}; the stage lets it propagate, so the
 * navigation is answered {@code 503} with {@code Retry-After} instead of the {@code 302}, and no
 * binding cookie is set. The refusal deliberately stays outside the pre-trust uniform-{@code 404}
 * closed set: the session branch already discloses the route by the {@code 302} into the identity
 * provider it answers any other unauthenticated navigation with, so an honest {@code 503} reveals
 * nothing new.
 * <p>
 * <strong>Scope enforcement.</strong> A session route never reaches its upstream with a session
 * that lacks a scope the route needs. On every request — whatever {@code auth.token_relay} says,
 * and before any bearer is recorded — the stage computes {@code missing = neededScopes − A}:
 * <ul>
 *   <li><strong>nothing missing</strong> — the request continues with no additional identity-provider
 *       call;</li>
 *   <li><strong>everything missing lies inside the granted scope set {@code S}</strong>
 *       ({@link SessionRecord#grantedScopes()}) — exactly one call through the {@link ScopeRefresh}
 *       seam, requesting {@code A ∪ missing}. A session that then carries every needed scope is
 *       relayed and the re-bind's cookies are emitted; an ended session or a request left without a
 *       token is answered exactly as on the near-expiry leg; a kept session that still lacks a scope
 *       is treated like a scope outside {@code S}. Navigation and API calls alike take this
 *       path;</li>
 *   <li><strong>a missing scope lies outside {@code S}</strong>, or the refresh did not obtain the
 *       set — a <em>navigation</em> is redirected {@code 302} through the {@link WideningInitiation}
 *       seam, which widens the live session, requesting {@code S ∪ neededScopes} (a silent attempt first)
 *       and returns to the requested URL; anything else gets {@code 403}
 *       {@code application/problem+json} via {@link EventType#SCOPE_MISSING}, carrying the problem
 *       extension members {@value #MISSING_SCOPES_MEMBER} (the missing scope names, sorted) and — only
 *       when {@code oidc.step_up.path} is configured — {@value #STEP_UP_URL_MEMBER}, the same-origin
 *       URL a browser follows to widen the session for the refused request, naming the request's
 *       canonical path without its query. The request is never relayed.</li>
 * </ul>
 * Every name in {@value #MISSING_SCOPES_MEMBER} is drawn from the route's boot-configured
 * {@code neededScopes}, never from a token.
 * <p>
 * One case skips the refresh although everything missing lies inside {@code S}: when the near-expiry
 * leg has just re-bound the session with a new cookie, the request's own {@code Cookie} header still
 * names the binding that leg rotated away, so a second exchange started from it would present a
 * refresh token the identity provider has already retired. Such a request is treated like a scope
 * outside {@code S}; the next request carries the new cookie and is refreshed normally.
 * <p>
 * The stage is framework-agnostic and driven entirely through its collaborators and seams, so it is
 * unit-testable without a container or a live IdP. The engine-side and edge-side wiring is supplied by the
 * session runtime; the seams keep this stage decoupled from that wiring.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class SessionAuthenticationStage {

    private static final CuiLogger LOGGER = new CuiLogger(SessionAuthenticationStage.class);

    /**
     * The RFC 9457 problem extension member naming the scopes a refused session request lacks: a
     * JSON array of scope names, sorted, every one drawn from the route's boot-configured
     * {@code neededScopes}.
     */
    public static final String MISSING_SCOPES_MEMBER = "missing_scopes";

    /**
     * The RFC 9457 problem extension member naming the same-origin URL that widens the live session
     * for the refused request: the configured {@code oidc.step_up.path} with the refused request's
     * canonical path as its percent-encoded {@code returnUrl} parameter. The request's query is never
     * part of it: a problem body member carries no raw request text (ADR-0081), and a query can carry a
     * client's secret. Absent when no step-up path is configured.
     */
    public static final String STEP_UP_URL_MEMBER = "step_up_url";

    private static final String COOKIE_HEADER = "Cookie";
    private static final String ACCEPT_HEADER = "Accept";
    private static final String LOCATION_HEADER = "Location";
    private static final String TEXT_HTML = "text/html";
    private static final String RETURN_URL_QUERY = "?returnUrl=";
    private static final int FOUND = 302;

    private final SessionBinding sessionBinding;
    private final TokenRefresh tokenRefresh;
    private final ScopeRefresh scopeRefresh;
    private final LoginInitiation loginInitiation;
    private final WideningInitiation wideningInitiation;
    private final PendingQuotaKeys pendingQuotaKeys;
    private final OnFailure onFailure;
    private final @Nullable String stepUpPath;
    private final Clock clock;

    /**
     * Assembles the stage with the session binding, the engine / edge seams and the refresh-failure
     * policy.
     *
     * @param sessionBinding     the mode-neutral session binding resolving the request's live session
     * @param tokenRefresh       the single-flight near-expiry refresh seam (the D9 hook)
     * @param scopeRefresh       the scope-driven refresh seam obtaining needed scopes that lie inside
     *                           the session's granted scope set
     * @param loginInitiation    the auth-code-flow initiation seam for a navigation redirect
     * @param wideningInitiation the session-widening seam a navigation is redirected through when a
     *                           needed scope is not obtained by a refresh
     * @param pendingQuotaKeys   the derivation of the quota key a navigation's pending record is counted
     *                           under, handed to both initiation seams
     * @param onFailure          the resolved {@code oidc.session.refresh.on_failure} policy applied when
     *                           a refresh leaves the request without a token to mediate
     * @param stepUpPath         the configured {@code oidc.step_up.path} named as
     *                           {@value #STEP_UP_URL_MEMBER} on a {@code 403}, {@code null} when the path
     *                           is not configured — the member is then omitted
     * @param clock              the reference clock (TTL anchor for session resolution and refresh)
     */
    // Each parameter is one independently bound seam or policy of the stage, assembled once by
    // BffRuntimeProducer; a parameter object would only regroup them without removing one.
    @SuppressWarnings("java:S107")
    public SessionAuthenticationStage(SessionBinding sessionBinding, TokenRefresh tokenRefresh,
            ScopeRefresh scopeRefresh, LoginInitiation loginInitiation, WideningInitiation wideningInitiation,
            PendingQuotaKeys pendingQuotaKeys, OnFailure onFailure, @Nullable String stepUpPath, Clock clock) {
        this.sessionBinding = Objects.requireNonNull(sessionBinding, "sessionBinding");
        this.tokenRefresh = Objects.requireNonNull(tokenRefresh, "tokenRefresh");
        this.scopeRefresh = Objects.requireNonNull(scopeRefresh, "scopeRefresh");
        this.loginInitiation = Objects.requireNonNull(loginInitiation, "loginInitiation");
        this.wideningInitiation = Objects.requireNonNull(wideningInitiation, "wideningInitiation");
        this.pendingQuotaKeys = Objects.requireNonNull(pendingQuotaKeys, "pendingQuotaKeys");
        this.onFailure = Objects.requireNonNull(onFailure, "onFailure");
        this.stepUpPath = stepUpPath;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs the session runtime for the selected {@code require: session} route.
     *
     * @param request the in-flight request; its route must be selected (stage 2)
     * @throws GatewayException {@code 401} when an unauthenticated non-navigation request is
     *                          challenged or a refresh failure is rejected under
     *                          {@link OnFailure#REJECT}; {@code 403} when a non-navigation request's
     *                          session lacks a needed scope it did not obtain by a refresh;
     *                          {@code 503} ({@link EventType#PENDING_AUTHORIZATION_SATURATED}) when a
     *                          navigation's login or widening start finds the pending store full of
     *                          live records
     */
    public void process(PipelineRequest request) {
        Objects.requireNonNull(request, "request");
        Route route = requireSelectedRoute(request);
        Instant now = clock.instant();
        String cookieHeader = request.firstHeader(COOKIE_HEADER).orElse(null);

        Optional<SessionRecord> resolved = sessionBinding.resolve(cookieHeader, now);
        if (resolved.isEmpty()) {
            challengeUnauthenticated(request, route, now);
            return;
        }

        RefreshResult refreshed = tokenRefresh.refreshIfNeeded(resolved.get(), cookieHeader, now);
        // A pattern switch over the sealed result: javac rejects it the moment a further disposition appears.
        switch (refreshed) {
            case RefreshResult.Mediate(SessionBinding.BoundSession bound) -> {
                emitSetCookies(request, bound.setCookieHeaders());
                enforceScopes(request, route, bound, cookieHeader, now);
            }
            case RefreshResult.SessionEnded() -> endSession(request, route, now);
            case RefreshResult.RequestFailed() ->
                // The identity provider never processed the refresh and the access token has expired: the
                // session is still live, so the cookie is deliberately NOT cleared — the next request can
                // retry the refresh once the back-off has elapsed.
                challengeRefreshFailure(request, route, now);
            case RefreshResult.NoSession() ->
                // The seam ended nothing. The browser may already hold a re-issued cookie for the same,
                // living session, or a login callback's cookie for a replacement session, so no clearing
                // cookie is sent: it could delete that new cookie.
                challengeRefreshFailure(request, route, now);
        }
    }

    /**
     * The scope enforcement every session request passes before anything is relayed: compares the
     * session's active scope set against the route's needed scopes, and obtains what is missing by a
     * refresh inside the granted set or by a widening outside it.
     *
     * @param mediated     the session the near-expiry leg mediates from, plus the cookies its re-bind
     *                     produced (already emitted by the caller)
     * @param cookieHeader the raw request {@code Cookie} header value the session was resolved from
     */
    private void enforceScopes(PipelineRequest request, Route route, SessionBinding.BoundSession mediated,
            @Nullable String cookieHeader, Instant now) {
        SessionRecord session = mediated.session();
        Set<String> missing = missingScopes(route, session);
        if (missing.isEmpty()) {
            relay(request, route, session, cookieHeader, now);
            return;
        }
        // A re-bind that produced a cookie rotated the binding the request's own Cookie header names,
        // so that header can no longer start a second exchange (see the class documentation).
        boolean cookieHeaderCurrent = mediated.setCookieHeaders().isEmpty();
        if (!cookieHeaderCurrent || !session.grantedScopes().containsAll(missing)) {
            widenOrRefuse(request, route, session, missing, now);
            return;
        }
        // Everything missing lies inside S: one refresh requesting A ∪ missing.
        Set<String> requested = new TreeSet<>(session.activeScopes());
        requested.addAll(missing);
        RefreshResult scoped = scopeRefresh.refreshForScopes(session, cookieHeader, requested, now);
        switch (scoped) {
            case RefreshResult.Mediate(SessionBinding.BoundSession bound) -> {
                emitSetCookies(request, bound.setCookieHeaders());
                SessionRecord kept = bound.session();
                Set<String> stillMissing = missingScopes(route, kept);
                if (stillMissing.isEmpty()) {
                    relay(request, route, kept, cookieHeader, now);
                } else {
                    // The session is kept but the refresh did not obtain the set — a narrower grant, a
                    // refresh that is backing off, or no refresh path at all. It is never relayed short.
                    widenOrRefuse(request, route, kept, stillMissing, now);
                }
            }
            case RefreshResult.SessionEnded() -> endSession(request, route, now);
            case RefreshResult.RequestFailed() -> challengeRefreshFailure(request, route, now);
            // As on the near-expiry leg: nothing was destroyed, so nothing is cleared.
            case RefreshResult.NoSession() -> challengeRefreshFailure(request, route, now);
        }
    }

    /**
     * Lets a session that carries every needed scope through, and counts the request as an access.
     * {@code token_relay: false} keeps the session fully in force — resolved, refreshed, scope-checked
     * and required — but withholds the access token from the upstream: no {@code Authorization}.
     * <p>
     * This is the only place an access is reported to the binding, so it is the only place the idle
     * deadline moves. Every path that does not end here — a challenge, a redirect, a refusal — leaves
     * the deadline where it was. Any cookie the binding returns for the access joins the response
     * cookies; the edge writes them on the response head before the upstream is contacted.
     */
    private void relay(PipelineRequest request, Route route, SessionRecord session,
            @Nullable String cookieHeader, Instant now) {
        if (route.effectiveAuth().effectiveTokenRelay()) {
            request.mediatedBearer(session.accessToken());
        }
        // The edge ties a long-lived relay opened for this request to the session's end.
        request.admittingSession(session.sessionId(), session.expiresAt());
        emitSetCookies(request, sessionBinding.recordAccess(session, cookieHeader, now));
    }

    /**
     * Answers a request whose session lacks a needed scope no refresh obtained. A navigation is
     * redirected into a widening of the live session; anything else is refused {@code 403}. Either way
     * no bearer is recorded and the request never reaches the upstream.
     */
    private void widenOrRefuse(PipelineRequest request, Route route, SessionRecord session,
            Set<String> missing, Instant now) {
        // The redirect and the 403 are chosen by Accept, so both name it in Vary.
        SecurityHeadersStage.addVary(request, ACCEPT_HEADER);
        if (acceptsHtml(request)) {
            LoginChallenge challenge = wideningInitiation.initiate(session, returnUrl(request),
                    route.neededScopes(), request.firstHeader(COOKIE_HEADER).orElse(null),
                    pendingQuotaKeys.quotaKeyOf(request), now);
            request.responseHeaders().put(LOCATION_HEADER, challenge.location());
            emitSetCookies(request, challenge.setCookieHeaders());
            request.shortCircuit(FOUND);
            LOGGER.debug("Session lacks a needed scope on session route %s — redirecting into a session widening",
                    route.id());
            return;
        }
        Map<String, Object> problemExtensions = new LinkedHashMap<>();
        // Sorted, and drawn from the route's boot-configured neededScopes — never from the token.
        problemExtensions.put(MISSING_SCOPES_MEMBER, List.copyOf(new TreeSet<>(missing)));
        if (stepUpPath != null) {
            // The path only, never the query: a problem body member must not carry raw request text
            // (ADR-0081), and a query can hold a client's secret. The navigation widening above keeps
            // the query because its return URL is a redirect target, not a body member.
            problemExtensions.put(STEP_UP_URL_MEMBER,
                    stepUpPath + RETURN_URL_QUERY + URLEncoder.encode(requestPath(request), StandardCharsets.UTF_8));
        }
        throw new GatewayException(EventType.SCOPE_MISSING,
                "Session missing a needed scope for session route " + route.id(), problemExtensions);
    }

    /**
     * The needed scopes the session's active scope set does not carry — a subset of the route's
     * boot-configured {@code neededScopes}, so it never holds a name taken from a token. A satisfied
     * session, the case every ordinary request takes, is answered without allocating.
     */
    private static Set<String> missingScopes(Route route, SessionRecord session) {
        Set<String> needed = route.neededScopes();
        if (session.activeScopes().containsAll(needed)) {
            return Set.of();
        }
        Set<String> missing = new TreeSet<>(needed);
        missing.removeAll(session.activeScopes());
        return missing;
    }

    /**
     * Answers a request whose session a refresh seam reported ended. The seam itself ended it: the
     * identity provider rejected the refresh token (including a replayed one under strict rotation),
     * the gateway refused a redeemed response, the binding could not hold the rotated session, or the
     * request presented a refresh token whose session the seam had already ended (a retained or replayed
     * cookie). A session something else ended while the refresh was in flight is not reported here but as
     * no session, which clears nothing. Mediating the pre-refresh token would keep serving an ended
     * session, so the
     * clearing cookies drop the browser's stale copies first — every cookie the binding sets, which in
     * cookie mode is the session cookie and its activity cookie. On the reauthenticate navigation
     * branch the login challenge adds its own binding cookie for a DIFFERENT cookie name, so all of them
     * must reach the browser on this one response — hence the multi-valued Set-Cookie accumulator
     * rather than a single-valued header slot.
     */
    private void endSession(PipelineRequest request, Route route, Instant now) {
        emitSetCookies(request, sessionBinding.clearingSetCookieHeaders());
        challengeRefreshFailure(request, route, now);
    }

    /**
     * Appends every supplied {@code Set-Cookie} value to the request's multi-valued Set-Cookie
     * accumulator. Appending — never a single-valued put, never a {@code findFirst()} truncation —
     * is what keeps BOTH the clearing cookie and the login-challenge cookie alive on the
     * ended-session navigation path: the clearing cookie is what drops the browser's copy of a
     * session the gateway just destroyed, so losing it would leave an ended session cookie in place.
     */
    private static void emitSetCookies(PipelineRequest request, List<String> setCookieHeaders) {
        setCookieHeaders.forEach(request::addResponseSetCookie);
    }

    /**
     * Applies the {@link OnFailure} policy to a request a refresh left without a token to mediate.
     */
    private void challengeRefreshFailure(PipelineRequest request, Route route, Instant now) {
        switch (onFailure) {
            case REAUTHENTICATE -> challengeUnauthenticated(request, route, now);
            case REJECT -> throw new GatewayException(EventType.TOKEN_MISSING,
                    "Token refresh failed for require:session route " + route.id() + " (on_failure: reject)");
        }
    }

    private void challengeUnauthenticated(PipelineRequest request, Route route, Instant now) {
        // The redirect and the 401 are chosen by Accept, so both name it in Vary.
        SecurityHeadersStage.addVary(request, ACCEPT_HEADER);
        if (acceptsHtml(request)) {
            // The login requests exactly what this route needs — the one boot-derived neededScopes the
            // bearer check also reads — so requesting and checking can never drift apart.
            // The request's own cookies: a flow already in flight in this browser keeps its binding proof.
            LoginChallenge challenge = loginInitiation.initiate(returnUrl(request), route.neededScopes(),
                    request.firstHeader(COOKIE_HEADER).orElse(null), pendingQuotaKeys.quotaKeyOf(request), now);
            request.responseHeaders().put(LOCATION_HEADER, challenge.location());
            emitSetCookies(request, challenge.setCookieHeaders());
            request.shortCircuit(FOUND);
            LOGGER.debug("Unauthenticated navigation on require:session route %s — redirecting into login",
                    route.id());
            return;
        }
        throw new GatewayException(EventType.TOKEN_MISSING,
                "No live session for require:session route " + route.id());
    }

    private static boolean acceptsHtml(PipelineRequest request) {
        return request.headerValues(ACCEPT_HEADER).stream()
                .anyMatch(value -> value.toLowerCase(Locale.ROOT).contains(TEXT_HTML));
    }

    /**
     * The return target: the canonical path plus, when the request carried a query, a
     * {@code ?} and the raw query rebuilt from {@link PipelineRequest#queryParameters()}. The pairs
     * are the raw, still-percent-encoded wire bytes in wire order, so the rebuilt query is
     * byte-identical to the inbound one — repeated and interleaved names keep their order, a bare
     * name stays bare (never {@code name=}), and no pair is decoded or re-encoded. No {@code ?} is
     * appended when there is no query.
     */
    private static String returnUrl(PipelineRequest request) {
        String path = requestPath(request);
        List<QueryParameter> query = request.queryParameters();
        if (query.isEmpty()) {
            return path;
        }
        StringJoiner rawQuery = new StringJoiner("&", path + "?", "");
        for (QueryParameter pair : query) {
            rawQuery.add(pair.value() == null ? pair.name() : pair.name() + "=" + pair.value());
        }
        return rawQuery.toString();
    }

    /**
     * The request's canonical path, or its raw request path when no canonical path was recorded — never
     * its query.
     */
    private static String requestPath(PipelineRequest request) {
        String canonicalPath = request.canonicalPath();
        return canonicalPath != null ? canonicalPath : request.requestPath();
    }

    private static Route requireSelectedRoute(PipelineRequest request) {
        Route route = request.selectedRoute();
        if (route == null) {
            throw new IllegalStateException("Session authentication requires the route selected at stage 2");
        }
        return route;
    }

    /**
     * The single-flight near-expiry refresh seam (the D9 hook). The session runtime binds it to the
     * refresh coordinator, which owns the near-expiry decision, single-flight coalescing per session,
     * and refresh-token rotation. The unwired binding returns the session unchanged with no cookies.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface TokenRefresh {

        /**
         * Returns the session to mediate from, refreshing its mediated token when near expiry.
         *
         * @param session      the resolved live session
         * @param cookieHeader the raw request {@code Cookie} header value the session was resolved
         *                     from, so the coordinator can re-resolve it under single-flight
         *                     exclusion; may be absent
         * @param now          the reference instant
         * @return {@link RefreshResult.Mediate mediate} carrying the session to mediate from — the
         *         same one, or a refreshed copy carrying the rotated token material — plus any
         *         {@code Set-Cookie} the re-bind produced; {@link RefreshResult.SessionEnded session
         *         ended} when the seam itself ended the session;
         *         {@link RefreshResult.RequestFailed request failed} when the session is kept but this
         *         request has no valid token; or {@link RefreshResult.NoSession no session} when the seam
         *         ended nothing — {@code cookieHeader} resolved no session a second time, a concurrent
         *         widening or step-up superseded its write, or the session was already ended by something
         *         else
         */
        RefreshResult refreshIfNeeded(SessionRecord session, @Nullable String cookieHeader, Instant now);
    }

    /**
     * The scope-driven refresh seam: obtains needed scopes that are missing from the session's active
     * scope set but lie inside its granted scope set, by a refresh grant requesting exactly the set
     * it is given. The session runtime binds it to the refresh coordinator's scope-driven leg, which
     * shares the near-expiry leg's single-flight exclusion; with transparent refresh switched off it
     * binds a pass-through that returns the session unchanged.
     * <p>
     * The seam reports only what became of the session. Whether the returned session carries the
     * requested set is decided by the stage, which compares it against the route's needed scopes again
     * — so a binding can never cause an under-scoped session to be relayed.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface ScopeRefresh {

        /**
         * Refreshes the session's mediated token requesting {@code requestedScopes}.
         *
         * @param session         the live session, lacking a member of {@code requestedScopes}
         * @param cookieHeader    the raw request {@code Cookie} header value the session was resolved
         *                        from, so the coordinator can re-resolve it under single-flight
         *                        exclusion; may be absent
         * @param requestedScopes the scope set the grant requests — the session's active scope set
         *                        united with the route's missing scopes
         * @param now             the reference instant
         * @return {@link RefreshResult.Mediate mediate} carrying the session that was kept — refreshed
         *         and carrying the set, or unchanged or narrower when the set was not obtained — plus
         *         any {@code Set-Cookie} the re-bind produced; {@link RefreshResult.SessionEnded session
         *         ended} when the seam itself ended the session;
         *         {@link RefreshResult.RequestFailed request failed} when the session is kept but this
         *         request has no valid token; or {@link RefreshResult.NoSession no session} when the seam
         *         ended nothing — {@code cookieHeader} resolved no session a second time, a concurrent
         *         widening or step-up superseded its write, or the session was already ended by something
         *         else
         */
        RefreshResult refreshForScopes(SessionRecord session, @Nullable String cookieHeader,
                Set<String> requestedScopes, Instant now);
    }

    /**
     * What a refresh seam — {@link TokenRefresh} or {@link ScopeRefresh} — decided for one request.
     * Sealed, so the stage's switches over it are checked for exhaustiveness.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public sealed interface RefreshResult {

        /**
         * @param boundSession the kept session plus the re-bind's {@code Set-Cookie} values
         * @return the mediate result
         */
        static RefreshResult mediate(SessionBinding.BoundSession boundSession) {
            return new Mediate(boundSession);
        }

        /**
         * @return the result for a session the seam itself ended
         */
        static RefreshResult sessionEnded() {
            return new SessionEnded();
        }

        /**
         * @return the result for a kept session whose request has no valid token to mediate
         */
        static RefreshResult requestFailed() {
            return new RequestFailed();
        }

        /**
         * @return the result for a request left without a session by a seam that ended nothing
         */
        static RefreshResult noSession() {
            return new NoSession();
        }

        /**
         * The session is kept: emit the re-bind's cookies.
         *
         * @param boundSession the kept session plus the re-bind's {@code Set-Cookie} values
         * @author API Sheriff Team
         * @since 1.0
         */
        record Mediate(SessionBinding.BoundSession boundSession) implements RefreshResult {

            /**
             * Canonical constructor rejecting an absent bound session.
             */
            public Mediate {
                Objects.requireNonNull(boundSession, "boundSession");
            }
        }

        /**
         * The seam itself ended the session: clear the browser's session cookie, then apply the
         * {@link OnFailure} policy.
         *
         * @author API Sheriff Team
         * @since 1.0
         */
        record SessionEnded() implements RefreshResult {
        }

        /**
         * The session is kept but this request has no valid token: apply the {@link OnFailure} policy
         * without clearing the session cookie.
         *
         * @author API Sheriff Team
         * @since 1.0
         */
        record RequestFailed() implements RefreshResult {
        }

        /**
         * The request has no session to mediate from and the seam ended nothing: its {@code Cookie}
         * header resolved no session when the seam resolved it again, a concurrent widening or step-up
         * superseded the seam's write, or — in server mode — something else had already ended the
         * session while the refresh was in flight. Apply the {@link OnFailure} policy
         * <strong>without</strong> a clearing cookie.
         * <p>
         * It is deliberately not {@link SessionEnded}. In server mode a step-up or a scope widening
         * re-issues the cookie value while the session lives on, so a request still in flight with the
         * previous value resolves nothing although nothing ended; and a login callback in the same
         * browser replaces the session and sets a new cookie. A clearing cookie on this answer could
         * reach the browser after either response and delete the cookie the browser was just given. A
         * session that really ended — expired, logged out — needs no clearing cookie either: the stage
         * sends none for a request that resolves no session in the first place.
         *
         * @author API Sheriff Team
         * @since 1.0
         */
        record NoSession() implements RefreshResult {
        }
    }

    /**
     * The resolved {@code oidc.session.refresh.on_failure} policy: how a request is answered when a
     * refresh leaves it without a token to mediate.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public enum OnFailure {

        /**
         * The default ({@code reauthenticate}, also when the key is omitted): the same negotiation as a
         * missing session — a navigation is redirected into login, anything else gets {@code 401}.
         */
        REAUTHENTICATE,

        /** {@code reject}: {@code 401} {@code application/problem+json} for every request, navigation included. */
        REJECT
    }

    /**
     * The auth-code-flow initiation seam for a navigation redirect. The session runtime binds it to
     * the login flow (which drives the engine authorization, persists the pending record, and mints
     * the browser-binding cookie); a test binds it to a hand-built challenge.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface LoginInitiation {

        /**
         * Initiates a fresh login for an unauthenticated navigation request.
         *
         * @param returnUrl the post-login return target (the path the browser was navigating to, plus
         *                  its raw query verbatim when it carried one)
         * @param scopes       the scope set the login requests — the selected route's
         *                     {@link Route#neededScopes() neededScopes}
         * @param cookieHeader the request's raw {@code Cookie} header, may be absent — the binding cookie
         *                     is set in a slot it does not hold
         * @param quotaKey     the request's quota key ({@link PendingQuotaKeys}), the key the pending
         *                     record is counted under
         * @param now          the reference instant (the pending record's TTL anchor)
         * @return the redirect target and the browser-binding {@code Set-Cookie}
         * @throws GatewayException with {@link EventType#PENDING_AUTHORIZATION_SATURATED} when the
         *                          pending store is full of live records
         */
        LoginChallenge initiate(String returnUrl, Collection<String> scopes, @Nullable String cookieHeader,
                String quotaKey, Instant now);
    }

    /**
     * The session-widening seam for a navigation whose live session lacks a needed scope no refresh
     * obtained. The session runtime binds it to the runtime's widening coordinator, starting with a
     * silent attempt: the identity provider is asked for the session's granted scopes united with
     * {@code neededScopes}, and the callback merges the grant into the live session and returns the
     * browser to {@code returnUrl}. A test binds it to a hand-built challenge.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface WideningInitiation {

        /**
         * Initiates a widening of the live session.
         *
         * @param live         the live session to widen
         * @param returnUrl    the target the browser returns to after the widening (the path it was
         *                     navigating to, plus its raw query verbatim when it carried one)
         * @param neededScopes the selected route's {@link Route#neededScopes() neededScopes}
         * @param cookieHeader the request's raw {@code Cookie} header, may be absent — the binding cookie
         *                     is set in a slot it does not hold
         * @param quotaKey     the request's quota key ({@link PendingQuotaKeys}), the key the pending
         *                     record is counted under
         * @param now          the reference instant (the pending record's TTL anchor)
         * @return the redirect target and the browser-binding {@code Set-Cookie}
         * @throws GatewayException with {@link EventType#PENDING_AUTHORIZATION_SATURATED} when the
         *                          pending store is full of live records
         */
        LoginChallenge initiate(SessionRecord live, String returnUrl, Set<String> neededScopes,
                @Nullable String cookieHeader, String quotaKey, Instant now);
    }

    /**
     * The framework-agnostic result of a login or widening initiation: the {@code 302} redirect target
     * and the browser-binding {@code Set-Cookie} header(s) to emit. Token material never appears here.
     *
     * @param location         the IdP authorization URL to redirect the browser to
     * @param setCookieHeaders the browser-binding {@code Set-Cookie} header values (the binding cookie of
     *                         this flow's slot)
     * @author API Sheriff Team
     * @since 1.0
     */
    public record LoginChallenge(String location, List<String> setCookieHeaders) {

        /**
         * Canonical constructor rejecting an absent location and defensively copying the cookies.
         */
        public LoginChallenge {
            Objects.requireNonNull(location, "location");
            setCookieHeaders = setCookieHeaders == null ? List.of() : List.copyOf(setCookieHeaders);
        }
    }
}
