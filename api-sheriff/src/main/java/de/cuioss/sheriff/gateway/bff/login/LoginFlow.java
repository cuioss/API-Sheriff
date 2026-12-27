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
package de.cuioss.sheriff.gateway.bff.login;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;


import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationStore;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.token.client.flow.AuthorizationCodeFlow;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * The confidential-client login initiation (D1/D2/D2b) — the browser-facing start of the OIDC
 * auth-code flow, the mirror of {@link de.cuioss.sheriff.gateway.bff.reserved.CallbackEndpoint}.
 * <p>
 * The gateway re-implements <strong>no</strong> OAuth leg: the engine owns PKCE ({@code S256}),
 * {@code state}, {@code nonce}, and the authorization-URL construction. {@link LoginFlow} only
 * orchestrates the gateway-side concerns — it asks the engine to {@linkplain AuthorizationInitiation
 * authorize} (yielding the authorization URL and the transaction {@code FlowContext}), persists the
 * context as a single-use {@link PendingAuthorizationRecord}, sets the short-lived {@code __Host-}
 * browser-binding cookie carrying the record id, and redirects the browser to the IdP. The binding
 * cookie ties the in-flight login to this browser so the later callback cannot be replayed in
 * another (the pre-session analogue of the session cookie). It is set in a binding slot the start
 * request's {@code Cookie} header does not hold ({@link BindingCookieCodec#freeSlot}), so a step-up or
 * another login already in flight in the same browser keeps its own proof.
 * <p>
 * The post-login return URL is same-origin-validated ({@link PendingAuthorizationRecord#sameOrigin})
 * before it is recorded — an absent, cross-origin or unparseable target falls back to the configured
 * {@linkplain #defaultReturnUrl() default return URL} ({@code oidc.login.default_return_url}, {@code /}
 * when unset), so the post-login redirect is never an open redirect. A same-origin target is recorded
 * verbatim, query included. The engine authorization is reached through
 * the {@link AuthorizationInitiation} seam, keeping the flow decoupled from the confidential-client
 * wiring (discovery metadata) and unit-testable without a live IdP.
 * <p>
 * <strong>Requested scope.</strong> Every initiation names the scope set the login requests, and the
 * flow forwards it to the seam unchanged. The caller supplies the set: the session stage passes the
 * selected route's {@code neededScopes}, the login-initiation endpoint the set
 * {@link ReturnTargetScopes} resolves for the return target. The runtime binds the seam to
 * {@link ScopedEngineFlows}, which asks the engine for an authorization request whose {@code scope} is
 * exactly that set (ADR-0083). The same set is recorded on the {@link PendingAuthorizationRecord}, so
 * the callback can fall back to it when the access token carries no {@code scope} claim.
 * <p>
 * <strong>The authorization URL is a pushed-request redirect (ADR-0058).</strong> The URL the seam
 * yields carries {@code client_id} and {@code request_uri} and nothing else. The engine pushes the
 * request ({@code AuthorizationCodeFlow.authorizePushed}) before this flow sees it, so the requested
 * scope set, {@code state}, {@code nonce}, the PKCE challenge and {@code response_mode=query} travel
 * in the pushed request and not in that redirect. A failed push propagates out of the seam as the
 * {@code 502} refusal {@link ScopedEngineFlows} translates it into: {@link #initiate} calls the seam first,
 * so the failure is raised before the pending record is stored and before the binding cookie is set,
 * and no login is left half-started.
 * <p>
 * <strong>A saturated pending store refuses the login.</strong> The pending record carries the
 * requester's quota key, and {@link PendingAuthorizationStore#store} refuses a net-new record with
 * {@link de.cuioss.sheriff.gateway.events.EventType#PENDING_AUTHORIZATION_SATURATED} when the store is
 * full of live records. That refusal propagates out of {@link #initiate} like the {@code 502} path —
 * after the push, before the binding cookie is set — and the edge answers it {@code 503} with
 * {@code Retry-After}. The store judges "live" at a clock reading taken after the push returned, not
 * at the caller's {@code now}, so records that expired during the push's round trip free their places
 * first; the new record's own lifetime still runs from {@code now}.
 * <p>
 * <strong>Response mode.</strong> The pushed request carries {@code response_mode=query}, which
 * {@link ScopedEngineFlows} requests from the engine per call ({@code ResponseMode.QUERY}) — see that
 * class for the accepted code-in-the-URL tradeoff. That is what makes the later callback a top-level
 * GET navigation, the only shape on which the
 * browser sends the {@code SameSite=Lax} binding cookie this flow sets here. The mode is therefore
 * not incidental to the binding cookie — the two are one design.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class LoginFlow {

    private static final CuiLogger LOGGER = new CuiLogger(LoginFlow.class);

    private final AuthorizationInitiation authorization;
    private final PendingAuthorizationStore pendingStore;
    private final BindingCookieCodec bindingCookieCodec;
    private final String gatewayOrigin;
    private final PathParameterPolicy pathParameters;
    private final String defaultReturnUrl;
    private final Clock clock;

    /**
     * Assembles the login flow with the engine authorization seam and the gateway-side stores.
     *
     * @param authorization      the engine authorization seam (bound to {@link ScopedEngineFlows#authorize},
     *                           which pushes the request and yields its redirect)
     * @param pendingStore       the single-use pending-authorization store
     * @param bindingCookieCodec the browser-binding cookie codec
     * @param gatewayOrigin      the gateway's own origin (the {@code redirect_uri} origin) used to
     *                           same-origin-validate the post-login return URL
     * @param pathParameters     whether the gateway-wide security profile admits a matrix parameter
     *                           ({@code ;}) in a request path, and so in a return URL
     * @param defaultReturnUrl   the resolved {@code oidc.login.default_return_url} ({@code /} when
     *                           unset): the post-login landing when no valid same-origin return URL
     *                           is supplied
     * @param clock              the clock read once the authorization push returned, for the instant
     *                           the pending store purges expired records at
     */
    public LoginFlow(AuthorizationInitiation authorization, PendingAuthorizationStore pendingStore,
            BindingCookieCodec bindingCookieCodec, String gatewayOrigin, PathParameterPolicy pathParameters,
            String defaultReturnUrl, Clock clock) {
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.pendingStore = Objects.requireNonNull(pendingStore, "pendingStore");
        this.bindingCookieCodec = Objects.requireNonNull(bindingCookieCodec, "bindingCookieCodec");
        this.gatewayOrigin = Objects.requireNonNull(gatewayOrigin, "gatewayOrigin");
        this.pathParameters = Objects.requireNonNull(pathParameters, "pathParameters");
        this.defaultReturnUrl = Objects.requireNonNull(defaultReturnUrl, "defaultReturnUrl");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * @return the configured post-login landing used when no valid same-origin return URL is
     *         supplied ({@code oidc.login.default_return_url}, {@code /} when unset)
     */
    public String defaultReturnUrl() {
        return defaultReturnUrl;
    }

    /**
     * Initiates a login: drives the engine authorization for the requested scope set, persists the
     * transaction, sets the binding cookie, and redirects the browser to the IdP.
     *
     * @param requestedReturnUrl the post-login return target the browser asked for, may be absent
     * @param scopes             the scope set the login requests — the selected route's
     *                           {@code neededScopes}, or {@code oidc.scopes} when no route applies;
     *                           forwarded to the {@link AuthorizationInitiation} seam verbatim
     * @param cookieHeader       the raw {@code Cookie} header of the request starting the login, may be
     *                           absent: the binding cookie is set in a slot it does not hold, so a flow
     *                           already in flight in this browser keeps its proof
     * @param quotaKey           the requester's canonical source, recorded on the pending record for
     *                           the store's per-source cap
     * @param now                the reference instant: the pending record's TTL anchor, so the push's
     *                           latency never extends the record's lifetime. The store purges expired
     *                           records at the admission-time clock reading taken after the push
     *                           returned, so a record that expired during the push frees its place
     * @return the redirect to the IdP authorization URL carrying the binding {@code Set-Cookie}
     * @throws de.cuioss.sheriff.gateway.events.GatewayException with
     *                                                           {@code PENDING_AUTHORIZATION_SATURATED}
     *                                                           when the pending store is full of live
     *                                                           records; no binding cookie is set
     */
    public LoginRedirect initiate(@Nullable String requestedReturnUrl, Collection<String> scopes,
            @Nullable String cookieHeader, String quotaKey, Instant now) {
        Objects.requireNonNull(scopes, "scopes");
        Objects.requireNonNull(quotaKey, "quotaKey");
        Objects.requireNonNull(now, "now");
        AuthorizationCodeFlow.AuthorizationRedirect redirect = authorization.authorize(scopes);
        String returnUrl = requestedReturnUrl != null
                && PendingAuthorizationRecord.sameOrigin(requestedReturnUrl, gatewayOrigin, pathParameters)
                ? requestedReturnUrl : defaultReturnUrl;
        // The requested set rides the pending record so the callback can fall back to it when the
        // issued access token carries no scope claim.
        PendingAuthorizationRecord pending = PendingAuthorizationRecord.create(redirect.context(), returnUrl, scopes,
                quotaKey, now);
        // The record's TTL runs from now; the store purges at a reading taken after the push returned, so
        // records that expired during the push do not count against the capacity.
        pendingStore.store(pending, clock.instant());
        LOGGER.debug("Initiated OIDC login; pending record persisted, redirecting to the IdP");
        List<String> setCookies = List.of(bindingCookieCodec.toSetCookieHeader(pending.id(), cookieHeader));
        return new LoginRedirect(redirect.authorizationUrl(), setCookies);
    }

    /**
     * The engine authorization seam. The session runtime binds it to the per-scope-set engine seam
     * (ADR-0083); a test binds it to a hand-built redirect. Keeping the discovery-metadata wiring
     * behind the seam decouples the flow from it and makes the initiation path unit-testable without
     * a live IdP.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface AuthorizationInitiation {

        /**
         * Builds the authorization URL and the transaction context (PKCE/state/nonce owned by the
         * engine) for a fresh login requesting {@code scopes}.
         *
         * @param scopes the scope set the authorization request's {@code scope} parameter carries
         * @return the engine's authorization redirect (URL + transaction {@code FlowContext})
         */
        AuthorizationCodeFlow.AuthorizationRedirect authorize(Collection<String> scopes);
    }

    /**
     * A {@code 302} redirect to the IdP
     * authorization URL, carrying the browser-binding {@code Set-Cookie} header.
     *
     * @param authorizationUrl the IdP authorization endpoint URL to redirect the browser to
     * @param setCookieHeaders the {@code Set-Cookie} header values to emit (the binding cookie)
     * @author API Sheriff Team
     * @since 1.0
     */
    public record LoginRedirect(String authorizationUrl, List<String> setCookieHeaders) {

        /**
         * Canonical constructor rejecting an absent URL and defensively copying the cookies.
         */
        public LoginRedirect {
            Objects.requireNonNull(authorizationUrl, "authorizationUrl");
            setCookieHeaders = setCookieHeaders == null ? List.of() : List.copyOf(setCookieHeaders);
        }
    }
}
