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
package de.cuioss.sheriff.gateway.bff.reserved;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;


import de.cuioss.sheriff.gateway.bff.challenge.UpstreamChallenge;
import de.cuioss.sheriff.gateway.bff.csrf.CsrfDefence;
import de.cuioss.sheriff.gateway.bff.login.LoginFlow.LoginRedirect;
import de.cuioss.sheriff.gateway.bff.login.ReturnTargetScopes;
import de.cuioss.sheriff.gateway.bff.login.SessionWidening;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord.Widening;
import de.cuioss.sheriff.gateway.bff.refresh.StepUpCoordinator;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * The step-up reserved endpoint ({@code oidc.step_up.path}) — one of the gateway's reserved paths. It
 * is registered exactly like the other browser-facing reserved endpoints (exact match, on the OIDC
 * host, resolved by the {@link ReservedPathRegistry} <em>before</em> the proxy route table). It has two
 * triggers on the one path, told apart by the query the request carries:
 * <ul>
 *   <li><strong>The route trigger</strong> ({@link #handle}) — a {@code returnUrl} parameter. It is the
 *       target of the {@code step_up_url} a session route names when it refuses a non-navigation request
 *       for a scope the live session does not carry. A navigation to it widens the live session for the
 *       route behind the given return URL, then lands the browser back on that URL. Everything below up
 *       to the upstream-signalled trigger describes this trigger.</li>
 *   <li><strong>The upstream-signalled trigger</strong> ({@link #handleUpstream}) — a {@code scope}
 *       parameter, or an {@code acr_values} and/or {@code max_age} parameter, instead. It is the target
 *       of the {@code step_up_url} the upstream-signalled step-up leg answers an upstream's challenge
 *       with, and it always lands on the {@link StepUpCompletionPage completion page}.</li>
 * </ul>
 * The two are told apart by the parameters alone, so a request carrying none of them — the bare path,
 * or the path followed by an empty query — is the route trigger. Every {@code step_up_url} the leg emits
 * carries at least one parameter — an RFC 9470 challenge naming neither {@code acr_values} nor
 * {@code max_age} is read as no challenge and relayed (see
 * {@link de.cuioss.sheriff.gateway.bff.challenge.UpstreamStepUp}) — so a popup the application opens on a
 * {@code step_up_url} always reaches the upstream-signalled trigger and its completion page.
 * <p>
 * <strong>Live session only.</strong> The endpoint widens an existing session; it never starts one.
 * Without a live session it answers {@code 401} {@code application/problem+json} — no IdP redirect,
 * no pending record, no cookie. The rejection is logged exactly as {@link UserInfoEndpoint} logs its
 * own no-session {@code 401}: one fixed-text {@code DEBUG} line that interpolates no value, so neither
 * the return URL, the cookie, a token nor a session id reaches the log.
 * <p>
 * <strong>Return-URL safety (never an open redirect).</strong> The {@code returnUrl} parameter is
 * same-origin-validated through {@link PendingAuthorizationRecord#sameOrigin}; an
 * absent, cross-origin, schema-relative ({@code //host}), backslash-authority or unparseable target
 * falls back to the configured {@code oidc.login.default_return_url}, exactly as a login does.
 * <p>
 * <strong>What is requested.</strong> The needed set of the target route is resolved by
 * {@link ReturnTargetScopes} — the single derivation the login-initiation endpoint uses. Two outcomes
 * follow, both {@code 302}:
 * <ul>
 *   <li>the needed set lies inside the session's granted-scope set {@code S}: a redirect straight to
 *       the return URL, because the route itself then obtains the missing scopes by a refresh inside
 *       the grant — no IdP authorization round trip is owed;</li>
 *   <li>otherwise: a redirect into {@link SessionWidening#initiate} as a
 *       {@link Widening.Attempt#SILENT silent} attempt for {@code S ∪ needed} — the same
 *       {@code prompt=none}-first, then exactly one interactive attempt, sequence a navigation to the
 *       route is widened through.</li>
 * </ul>
 * <p>
 * <strong>The widening request is pushed (ADR-0058).</strong> The redirect a widening yields carries
 * {@code client_id} and {@code request_uri} only; the scope set and {@code prompt=none} travel in the
 * pushed request. A push that fails is raised out of {@link #handle} as the {@code 502} refusal of
 * {@link de.cuioss.sheriff.gateway.bff.login.ScopedEngineFlows}, before a pending record is
 * stored and before a cookie is set; the live session is left as it was.
 * <p>
 * <strong>Refused when the pending store is full.</strong> The widening's pending record is counted
 * under the request's quota key. When the pending store already holds its capacity of live records,
 * the widening raises {@link de.cuioss.sheriff.gateway.events.EventType#PENDING_AUTHORIZATION_SATURATED}
 * out of {@link #handle} after the push; no cookie is set, the live session is left as it was, and the
 * edge answers {@code 503} with {@code Retry-After: 30}.
 * <p>
 * <strong>The upstream-signalled trigger.</strong> The query names what the upstream asked for, and a
 * query is something any page can put in a link, so the trigger is held to more than the route trigger:
 * <ol>
 *   <li>The request must carry the same-origin navigation proof
 *       ({@link CsrfDefence#provesTrustedStepUpNavigation}): a document or iframe navigation, no
 *       speculative load, and a trusted {@code Origin} or {@code Sec-Fetch-Site: same-origin}. A
 *       cross-site link or frame cannot start a widening for a scope it chose.</li>
 *   <li>It must carry a live session.</li>
 *   <li>The parameters are read again with the grammar and bounds of {@link UpstreamChallenge}: a
 *       {@code scope} under the RFC 6749 {@code scope-token} grammar within the same token count and
 *       length bounds, an {@code acr_values} / {@code max_age} pair through the engine's RFC 9470
 *       parser. A request naming both a scope and an authentication context is refused.</li>
 * </ol>
 * A request failing any of them is answered the completion page with the {@code refused} outcome — no
 * identity-provider redirect, no pending record, no cookie, the live session untouched. Otherwise:
 * <ul>
 *   <li>a {@code scope} starts a {@link Widening.Attempt#SILENT silent} widening of the live session for
 *       {@code S ∪ scope}, whose callback answers the completion page
 *       ({@link Widening.Landing#OPENER}) instead of redirecting;</li>
 *   <li>an authentication context starts the {@link StepUpCoordinator} re-drive, whose pending record is
 *       a widening record of the live session with the same landing, so its callback merges into the
 *       session rather than replacing it. A challenge the session already satisfies needs no re-drive
 *       and is answered the completion page with the {@code completed} outcome.</li>
 * </ul>
 * <strong>A refused push is signalled to the opener.</strong> When the identity provider refuses the
 * pushed request — a {@code 400 invalid_request} for a scope it does not know or has not assigned to the
 * client, or any other failure of the push — the {@code 502} refusal of
 * {@link de.cuioss.sheriff.gateway.bff.login.ScopedEngineFlows} (recorded {@code ApiSheriff-132} by its
 * latch) is not propagated: the trigger answers the completion page with the {@code refused} outcome. The
 * push precedes the pending store, so no pending record exists, no cookie is set and the live session is
 * left as it was. A saturated pending store still propagates out of {@link #handleUpstream} exactly as it
 * does out of {@link #handle}. Nothing the trigger logs carries the scope text, the authentication context,
 * a cookie, a token or a session id.
 * <p>
 * The endpoint is framework-agnostic (raw query parameters, a raw {@code Cookie} header and the
 * request's provenance headers in, a {@link StepUpOutcome} the edge renders out — no JAX-RS/Vert.x
 * coupling), so it is unit-testable without a container; the session runtime wires it to the
 * request/response edge.
 * <p>
 * <strong>Thread safety.</strong> Immutable; the collaborators are safe for concurrent use. One
 * instance serves every request of a runtime.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class StepUpEndpoint {

    private static final CuiLogger LOGGER = new CuiLogger(StepUpEndpoint.class);

    private static final int FOUND = 302;
    private static final int UNAUTHORIZED = 401;

    private static final String CACHE_CONTROL = "Cache-Control";
    private static final String NO_STORE = "no-store";
    private static final String CONTENT_TYPE = "Content-Type";
    private static final String PROBLEM_JSON = "application/problem+json";

    /** The most digits a {@code max_age} parameter may carry; nine always fit an {@code int}. */
    private static final int MAX_AGE_MAX_DIGITS = 9;

    private final SessionWidening sessionWidening;
    private final SessionBinding sessionBinding;
    private final ReturnTargetScopes returnTargetScopes;
    private final String gatewayOrigin;
    private final PathParameterPolicy pathParameters;
    private final String defaultReturnUrl;
    private final CsrfDefence stepUpDefence;
    private final StepUpCoordinator stepUpCoordinator;
    private final StepUpCompletionPage completionPage;

    /**
     * Assembles the step-up endpoint with the runtime's single widening coordinator, the
     * session-resolution seam and the collaborators of the upstream-signalled trigger.
     *
     * @param sessionWidening    the runtime's widening coordinator — the same instance the callback
     *                           re-drives the interactive attempt through
     * @param sessionBinding     the mode-neutral session binding resolving the request's live session
     * @param returnTargetScopes the boot-built resolver mapping the return target to the scope set its
     *                           route needs
     * @param gatewayOrigin      the gateway's own origin (the {@code redirect_uri} origin) used to
     *                           same-origin-validate the return URL
     * @param pathParameters     whether the gateway-wide security profile admits a matrix parameter
     *                           ({@code ;}) in a request path, and so in a return URL
     * @param defaultReturnUrl   the resolved {@code oidc.login.default_return_url} ({@code /} when
     *                           unset): the landing when no valid same-origin return URL is supplied
     * @param stepUpDefence      the defence whose step-up navigation proof the upstream-signalled
     *                           trigger demands — the session CSRF defence that also trusts the gateway's
     *                           own origin
     * @param stepUpCoordinator  the RFC 9470 step-up coordinator the trigger re-drives an authentication
     *                           context through
     * @param completionPage     the page the trigger and its callback land on
     */
    // Each parameter is one distinct collaborator or setting of the two triggers; a parameter object
    // would only regroup the runtime producer's wiring without removing one.
    @SuppressWarnings("java:S107")
    public StepUpEndpoint(SessionWidening sessionWidening, SessionBinding sessionBinding,
            ReturnTargetScopes returnTargetScopes, String gatewayOrigin, PathParameterPolicy pathParameters,
            String defaultReturnUrl, CsrfDefence stepUpDefence, StepUpCoordinator stepUpCoordinator, StepUpCompletionPage completionPage) {
        this.sessionWidening = Objects.requireNonNull(sessionWidening, "sessionWidening");
        this.sessionBinding = Objects.requireNonNull(sessionBinding, "sessionBinding");
        this.returnTargetScopes = Objects.requireNonNull(returnTargetScopes, "returnTargetScopes");
        this.gatewayOrigin = Objects.requireNonNull(gatewayOrigin, "gatewayOrigin");
        this.pathParameters = Objects.requireNonNull(pathParameters, "pathParameters");
        this.defaultReturnUrl = Objects.requireNonNull(defaultReturnUrl, "defaultReturnUrl");
        this.stepUpDefence = Objects.requireNonNull(stepUpDefence, "stepUpDefence");
        this.stepUpCoordinator = Objects.requireNonNull(stepUpCoordinator, "stepUpCoordinator");
        this.completionPage = Objects.requireNonNull(completionPage, "completionPage");
    }

    /**
     * Serves one step-up request: resolves the live session, validates the return URL, and either
     * redirects straight back to it or starts a silent widening of the live session.
     *
     * @param returnUrl    the raw {@code returnUrl} target the browser asked to be widened for, may be
     *                     absent
     * @param cookieHeader the raw request {@code Cookie} header value, may be absent
     * @param quotaKey     the request's quota key, the key a widening's pending record is counted under
     * @param now          the reference instant (session-resolution TTL anchor and the widening pending
     *                     record's TTL anchor)
     * @return a {@code 401} {@code application/problem+json} without a live session; otherwise a
     *         {@code 302} straight to the validated return URL (no cookies) when its route's needed
     *         scopes lie inside the granted set, or to the IdP authorization URL carrying the binding
     *         {@code Set-Cookie} for a silent widening
     * @throws de.cuioss.sheriff.gateway.events.GatewayException with
     *                                                           {@code PENDING_AUTHORIZATION_SATURATED}
     *                                                           when a widening finds the pending store
     *                                                           full of live records
     */
    public StepUpOutcome handle(@Nullable String returnUrl, @Nullable String cookieHeader, String quotaKey,
            Instant now) {
        Objects.requireNonNull(quotaKey, "quotaKey");
        Objects.requireNonNull(now, "now");

        Optional<SessionRecord> session = sessionBinding.resolve(cookieHeader, now);
        if (session.isEmpty()) {
            LOGGER.debug("step-up request without a live session — 401 problem+json, no IdP redirect");
            return StepUpOutcome.unauthenticated();
        }
        SessionRecord live = session.get();

        String target = returnUrl != null && PendingAuthorizationRecord.sameOrigin(returnUrl, gatewayOrigin, pathParameters)
                ? returnUrl : defaultReturnUrl;
        Set<String> needed = returnTargetScopes.resolve(target);
        if (live.grantedScopes().containsAll(needed)) {
            LOGGER.debug("step-up target needs no scope outside the granted set — redirecting straight back");
            return StepUpOutcome.redirect(target, List.of());
        }

        LoginRedirect widening = sessionWidening.initiate(live, target, needed, Widening.Landing.NAVIGATION,
                cookieHeader, quotaKey, now);
        LOGGER.debug("step-up target needs a scope outside the granted set — starting a silent widening");
        return StepUpOutcome.redirect(widening.authorizationUrl(), widening.setCookieHeaders());
    }

    /**
     * Serves one upstream-signalled step-up request: demands the same-origin navigation proof and a live
     * session, reads the requested scope or authentication context again, and starts a widening or an RFC
     * 9470 step-up of the live session whose callback lands on the completion page.
     *
     * @param trigger       the request's {@code scope}, {@code acr_values} and {@code max_age} parameters,
     *                      at least one of them present
     * @param origin        the request's first {@code Origin} header value, may be absent
     * @param fetchMetadata the request's Fetch Metadata headers and speculative-load marker
     * @param cookieHeader  the raw request {@code Cookie} header value, may be absent
     * @param quotaKey      the request's quota key, the key the pending record is counted under
     * @param now           the reference instant (session-resolution TTL anchor and the pending record's
     *                      TTL anchor)
     * @return the completion page with the {@code refused} outcome when the proof, the live session or a
     *         readable parameter set is missing, or when the identity provider refuses the pushed request;
     *         the completion page with the {@code completed} outcome when the session already satisfies the
     *         authentication context; otherwise a {@code 302} to the identity provider carrying the binding
     *         {@code Set-Cookie}
     * @throws GatewayException with {@code PENDING_AUTHORIZATION_SATURATED} when the pending store is full
     *                          of live records
     */
    public StepUpOutcome handleUpstream(UpstreamTrigger trigger, @Nullable String origin,
            CsrfDefence.FetchMetadata fetchMetadata, @Nullable String cookieHeader, String quotaKey, Instant now) {
        Objects.requireNonNull(trigger, "trigger");
        Objects.requireNonNull(fetchMetadata, "fetchMetadata");
        Objects.requireNonNull(quotaKey, "quotaKey");
        Objects.requireNonNull(now, "now");

        // Judged first: a request without the proof learns nothing about the session.
        if (!stepUpDefence.provesTrustedStepUpNavigation(origin, fetchMetadata)) {
            LOGGER.debug("upstream-signalled step-up without a same-origin navigation proof — refused");
            return refused();
        }
        Optional<SessionRecord> session = sessionBinding.resolve(cookieHeader, now);
        if (session.isEmpty()) {
            LOGGER.debug("upstream-signalled step-up without a live session — refused, no IdP redirect");
            return refused();
        }
        try {
            return start(session.get(), challengeOf(trigger), cookieHeader, quotaKey, now);
        } catch (GatewayException failure) {
            if (failure.getEventType() != EventType.UPSTREAM_ERROR) {
                throw failure;
            }
            // The push precedes the pending store: nothing was stored, no cookie minted, the session untouched.
            LOGGER.debug("upstream-signalled step-up push refused by the identity provider — refused");
            return refused();
        }
    }

    /**
     * Starts the widening or the RFC 9470 re-drive the read challenge names, or refuses an unreadable one.
     * A refused push propagates as the {@code 502} {@link EventType#UPSTREAM_ERROR} refusal for
     * {@link #handleUpstream} to answer.
     */
    private StepUpOutcome start(SessionRecord live, UpstreamChallenge challengeRead, @Nullable String cookieHeader,
            String quotaKey, Instant now) {
        return switch (challengeRead) {
            case UpstreamChallenge.InsufficientScope(Set<String> scopes) -> {
                LoginRedirect widening = sessionWidening.initiate(live, null, scopes, Widening.Landing.OPENER,
                        cookieHeader, quotaKey, now);
                LOGGER.debug("upstream-signalled step-up for a scope — starting a silent widening");
                yield StepUpOutcome.redirect(widening.authorizationUrl(), widening.setCookieHeaders());
            }
            case UpstreamChallenge.InsufficientUserAuthentication(StepUpChallenge challenge) -> {
                StepUpCoordinator.StepUpOutcome stepUp = stepUpCoordinator.coordinate(live, challenge, cookieHeader,
                        quotaKey, now);
                if (stepUp.isSatisfied()) {
                    LOGGER.debug("upstream-signalled step-up already satisfied by the session — completed");
                    yield StepUpOutcome.page(completionPage.render(StepUpCompletionPage.Outcome.COMPLETED),
                            List.of());
                }
                LOGGER.debug("upstream-signalled step-up for an authentication context — re-driving the IdP");
                yield StepUpOutcome.redirect(Objects.requireNonNull(stepUp.location(), "location"),
                        stepUp.setCookieHeaders());
            }
            case UpstreamChallenge.None _ -> {
                LOGGER.debug("upstream-signalled step-up with unreadable parameters — refused");
                yield refused();
            }
        };
    }

    /** The completion page with the {@code refused} outcome, setting no cookie. */
    private StepUpOutcome refused() {
        return StepUpOutcome.page(completionPage.render(StepUpCompletionPage.Outcome.REFUSED), List.of());
    }

    /**
     * Reads the trigger's parameters again under the grammar and bounds of {@link UpstreamChallenge}:
     * a {@code scope} alone through {@link UpstreamChallenge.InsufficientScope#of(String)}, an
     * authentication context alone as the RFC 9470 challenge it was built from, through
     * {@link UpstreamChallenge#parse}. Both kinds at once, and anything that does not read, is
     * {@link UpstreamChallenge.None}.
     */
    private static UpstreamChallenge challengeOf(UpstreamTrigger trigger) {
        String scope = trigger.scope();
        boolean authentication = trigger.acrValues() != null || trigger.maxAge() != null;
        if (scope != null) {
            return authentication ? UpstreamChallenge.None.INSTANCE
                    : UpstreamChallenge.InsufficientScope.of(scope).map(UpstreamChallenge.class::cast)
                    .orElse(UpstreamChallenge.None.INSTANCE);
        }
        String maxAge = trigger.maxAge();
        if (maxAge != null && !isMaxAge(maxAge)) {
            return UpstreamChallenge.None.INSTANCE;
        }
        StringBuilder header = new StringBuilder("Bearer error=\"")
                .append(UpstreamChallenge.InsufficientUserAuthentication.ERROR).append('"');
        String acrValues = trigger.acrValues();
        if (acrValues != null) {
            header.append(", acr_values=").append(quoted(acrValues));
        }
        if (maxAge != null) {
            header.append(", max_age=").append(maxAge);
        }
        return UpstreamChallenge.parse(UpstreamChallenge.InsufficientUserAuthentication.STATUS,
                List.of(header.toString()));
    }

    /** Whether a {@code max_age} parameter is a plain decimal of at most {@value #MAX_AGE_MAX_DIGITS} digits. */
    private static boolean isMaxAge(String maxAge) {
        return !maxAge.isEmpty() && maxAge.length() <= MAX_AGE_MAX_DIGITS
                && maxAge.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    /** Renders a value as an RFC 9110 quoted string, escaping {@code "} and {@code \}. */
    private static String quoted(String value) {
        StringBuilder quoted = new StringBuilder(value.length() + 2).append('"');
        value.chars().forEach(c -> {
            if (c == '"' || c == '\\') {
                quoted.append('\\');
            }
            quoted.append((char) c);
        });
        return quoted.append('"').toString();
    }

    /**
     * The query parameters of the upstream-signalled trigger, each decoded and each absent when the
     * request does not carry it.
     *
     * @param scope     the {@code scope} parameter — space-separated scope tokens
     * @param acrValues the {@code acr_values} parameter of an RFC 9470 challenge
     * @param maxAge    the {@code max_age} parameter of an RFC 9470 challenge
     * @author API Sheriff Team
     * @since 1.0
     */
    // cui-rewrite:disable AnnotationNewlineFormat
    public record UpstreamTrigger(@Nullable String scope, @Nullable String acrValues, @Nullable String maxAge) {

        /** A request carrying none of the parameters — one for the route trigger. */
        public static final UpstreamTrigger ABSENT = new UpstreamTrigger(null, null, null);

        /**
         * @return {@code true} when the request carries at least one of the parameters, so it is served
         *         by the upstream-signalled trigger rather than the route trigger
         */
        public boolean isPresent() {
            return scope != null || acrValues != null || maxAge != null;
        }

        /**
         * Overridden so the parameter values — page-chosen text — never reach a log line.
         *
         * @return which of the parameters are present
         */
        @Override
        public String toString() {
            return "UpstreamTrigger[scope=%s, acrValues=%s, maxAge=%s]".formatted(scope != null, acrValues != null,
                    maxAge != null);
        }
    }

    /**
     * The framework-agnostic result of a step-up request: a {@code 302} redirect (straight to the
     * validated return URL, or to the IdP authorization URL carrying the browser-binding
     * {@code Set-Cookie}), the {@code 401} {@code application/problem+json} answer to a route-trigger
     * request without a live session, or the {@code 200} completion page of the upstream-signalled
     * trigger. No token material ever appears here — only the opaque binding-cookie header, the redirect
     * location, a fixed problem body and the fixed completion page.
     *
     * @param status           the HTTP status the edge returns ({@code 200}, {@code 302} or {@code 401})
     * @param location         the redirect target, present only for a redirect
     * @param body             the RFC 9457 problem body, empty for a redirect and for the page
     * @param html             the rendered completion page, present only for the page
     * @param headers          the fixed response headers the edge emits verbatim, empty for a redirect
     * @param setCookieHeaders the {@code Set-Cookie} header values to emit — the binding cookie on a
     *                         widening, empty otherwise
     * @author API Sheriff Team
     * @since 1.0
     */
    // The marker below suppresses AnnotationNewlineFormat for this declaration, for the reason
    // BffRuntime.ReservedHttpRequest documents: the recipe would split @Nullable from its component.
    // cui-rewrite:disable AnnotationNewlineFormat
    public record StepUpOutcome(
    int status,
    @Nullable String location,
    Map<String, Object> body,
    @Nullable String html,
    Map<String, String> headers,
    List<String> setCookieHeaders) {

        /**
         * Canonical constructor defensively copying the body, headers and cookies into immutable
         * collections.
         */
        public StepUpOutcome {
            body = body == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(body));
            headers = headers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            setCookieHeaders = setCookieHeaders == null ? List.of() : List.copyOf(setCookieHeaders);
        }

        /**
         * A {@code 302} redirect carrying the {@code Set-Cookie} headers.
         *
         * @param location         the redirect target
         * @param setCookieHeaders the {@code Set-Cookie} header values to emit
         * @return the redirect outcome
         */
        public static StepUpOutcome redirect(String location, List<String> setCookieHeaders) {
            Objects.requireNonNull(location, "location");
            return new StepUpOutcome(FOUND, location, Map.of(), null, Map.of(), setCookieHeaders);
        }

        /**
         * The {@code 200} completion page carrying its fixed headers and the {@code Set-Cookie} headers.
         *
         * @param page             the rendered completion page
         * @param setCookieHeaders the {@code Set-Cookie} header values to emit
         * @return the page outcome
         */
        public static StepUpOutcome page(StepUpCompletionPage.Page page, List<String> setCookieHeaders) {
            Objects.requireNonNull(page, "page");
            return new StepUpOutcome(StepUpCompletionPage.STATUS, null, Map.of(), page.body(), page.headers(),
                    setCookieHeaders);
        }

        /**
         * The {@code 401} {@code application/problem+json} answer to a request without a live
         * session, uncacheable. It is <strong>never</strong> a redirect: without a session there is
         * nothing to widen, and starting a login here would turn the step-up path into a second login
         * entry point.
         *
         * @return the unauthenticated outcome
         */
        public static StepUpOutcome unauthenticated() {
            Map<String, Object> problem = new LinkedHashMap<>();
            problem.put("type", "about:blank");
            problem.put("title", "No live session");
            problem.put("status", UNAUTHORIZED);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put(CACHE_CONTROL, NO_STORE);
            headers.put(CONTENT_TYPE, PROBLEM_JSON);
            return new StepUpOutcome(UNAUTHORIZED, null, problem, null, headers, List.of());
        }

        /**
         * @return {@code true} when this outcome is a redirect
         */
        public boolean isRedirect() {
            return status == FOUND;
        }
    }
}
