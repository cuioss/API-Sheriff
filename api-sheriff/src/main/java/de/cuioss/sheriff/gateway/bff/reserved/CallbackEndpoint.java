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

import java.io.Serial;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.login.LoginFlow.LoginRedirect;
import de.cuioss.sheriff.gateway.bff.login.SessionWidening;
import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationStore;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.gateway.bff.session.SessionRecord;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.sheriff.token.client.flow.AuthorizationCodeFlow;
import de.cuioss.sheriff.token.client.flow.CallbackParameters;
import de.cuioss.sheriff.token.client.flow.FlowContext;
import de.cuioss.sheriff.token.client.flow.StepUpChallengeParser.StepUpChallenge;
import de.cuioss.sheriff.token.client.flow.StepUpResultVerifier;
import de.cuioss.sheriff.token.commons.error.TokenSheriffException;
import de.cuioss.sheriff.token.validation.domain.claim.ClaimValue;
import de.cuioss.sheriff.token.validation.domain.token.AccessTokenContent;
import de.cuioss.sheriff.token.validation.domain.token.IdTokenContent;
import de.cuioss.sheriff.token.validation.domain.token.TokenContent;
import de.cuioss.tools.logging.CuiLogger;
import org.jspecify.annotations.Nullable;

/**
 * The OIDC auth-code callback endpoint ({@code oidc.redirect_uri}) — the browser-facing landing
 * of the code flow (D2/D2b/D2c). Framework-agnostic by construction (it consumes a raw parameter
 * string and a raw {@code Cookie} header and returns a {@link CallbackOutcome} the edge renders),
 * so it carries no JAX-RS/Vert.x coupling and is unit-testable without a container.
 * <p>
 * <strong>Query-mode callback.</strong> The gateway requests every authorization request with
 * {@code response_mode=query} (the engine's per-call {@code ResponseMode.QUERY}, see
 * {@link de.cuioss.sheriff.gateway.bff.login.ScopedEngineFlows}), so
 * after a successful login the IdP answers a {@code 302} that navigates the browser to the
 * {@code redirect_uri} with the {@code code}/{@code state} in the query string. That top-level GET
 * navigation is the only callback shape on which the browser sends the {@code SameSite=Lax}
 * browser-binding cookie the {@code 403} branch below requires; the engine's built-in
 * {@code response_mode=form_post} produced a cross-site POST instead, on which a Lax cookie is
 * dropped, so every real-browser login dead-ended there. The edge therefore hands this endpoint the
 * raw query, and no body is read for the callback path at all.
 * <p>
 * <strong>Callback HPP defence (BFF-13) — verified on the query path.</strong> The endpoint parses
 * the <em>raw</em> parameter string with {@link CallbackParameters#parse(String)} — never
 * {@link CallbackParameters#of(java.util.Map)}: only the raw parse lets the engine re-detect a
 * duplicated {@code code}/{@code state} (the Keycloak CVE-2026-9689 class), which a collapsed map
 * cannot. The defence was re-verified end to end for the query shape rather than assumed to carry
 * over: the edge populates {@code ReservedHttpRequest.rawQuery} from the genuinely raw Vert.x
 * {@code HttpServerRequest.query()} — the untouched request-target query string, not a
 * first-value-wins projection of the parsed parameter map — and
 * {@code BffRuntime.callbackParameters} feeds exactly that string to the same {@code parse}. No
 * stage between the edge and this endpoint collapses, reorders or de-duplicates the query, so a
 * duplicated {@code code} or {@code state} still reaches {@code parse} and is still rejected
 * {@code 400}. {@code parse} refuses every repeated parameter name, not {@code code} and {@code state}
 * alone, so a callback that repeats {@code iss}, {@code error} or a parameter the gateway never reads is
 * answered the same {@code 400}.
 * <p>
 * <strong>Accepted tradeoff — the code travels in the URL.</strong> {@code response_mode=query}
 * places the authorization code in the callback URL, exposing it to the {@code Referer} header, to
 * proxy / CDN and server access logs, and to browser history. That exposure is the standard reason
 * {@code form_post} is preferred; it is accepted here <em>deliberately, by operator decision</em>,
 * because it is what makes the browser-facing flow work at all. It is bounded — not removed — by
 * PKCE (the engine always emits {@code code_challenge}/{@code code_challenge_method} and refuses a
 * provider that does not advertise {@code S256}, so a leaked code is not redeemable without the
 * gateway-held verifier), by the single-use, short-lived nature of the code at the token endpoint,
 * and by the binding-cookie + {@code state} double-check this endpoint performs below, which
 * rejects {@code 403} a code replayed from a different browser even while it is still live. The
 * full statement of the tradeoff lives on {@link de.cuioss.sheriff.gateway.bff.login.ScopedEngineFlows}.
 * <p>
 * <strong>Browser binding (D2b), one proof per flow.</strong> The pending-authorization record is
 * resolved by the unguessable id a {@link BindingCookieCodec browser-binding cookie} carries, never by
 * the returned {@code state} alone: a callback replayed in a different browser (which carries no
 * binding cookie) is rejected {@code 403} even with a valid {@code state}. A browser holds one binding
 * slot per flow in flight, so the request may prove several records; the returned {@code state} picks
 * among exactly those. Each record is consumed only when the {@code state} is its own (constant-time,
 * atomically in the store), so a callback is honoured only when <em>both</em> a binding cookie proves
 * the record <em>and</em> the {@code state} matches it. A callback that returns another flow's
 * {@code state}, or a forged one, is refused {@code 403} and consumes nothing: every flow it does not
 * match still completes. Success and an opener refusal clear the slot of the consumed record only, never
 * another flow's proof, and the interactive re-drive of a silent widening takes over that same slot.
 * <p>
 * <strong>Engine-driven exchange.</strong> The endpoint hands the record's engine
 * {@code FlowContext} and the parsed parameters to the {@link CodeExchange} seam — the session
 * runtime binds it to {@link AuthorizationCodeFlow#exchange}, so the engine owns the code
 * exchange, PKCE, and {@code state}/{@code nonce}/{@code iss} validation (fail-closed). The seam
 * keeps the endpoint decoupled from the confidential-client wiring (discovery metadata, client
 * authentication) and unit-testable without a live token endpoint. On success the endpoint builds
 * the {@link SessionRecord} — <strong>including the refresh token the exchange returned</strong>,
 * which is what makes the session refreshable at all (see {@code completeLogin}) — and binds it to
 * the browser through the mode-neutral {@link SessionBinding} seam — emitting whatever
 * {@code Set-Cookie} that binding produces rather than building one itself — clears the
 * now-consumed binding cookie (single-use), and redirects the browser to the record's
 * same-origin-validated return URL.
 * <p>
 * <strong>A login replaces the session the browser already had.</strong> When the callback request
 * still carries a cookie that resolves a live session, that session is destroyed through
 * {@link SessionBinding#destroy} before the new one is bound — whether it belongs to the same subject
 * or to another. A browser therefore holds at most one session of this gateway, and a session
 * established before the login cannot outlive it. In server mode the earlier session is removed from
 * the store; in cookie mode there is nothing held to remove, and the new cookie replaces the earlier
 * one in the browser. A widening callback is the opposite case and keeps its session (below). If the
 * new session then cannot be bound, the answer is the {@code 500} described above and carries no
 * cookie: in server mode the browser is left without a session, in cookie mode it still holds the
 * cookie it presented.
 * <p>
 * <strong>Active scope set.</strong> The new session's active scope set {@code A} — the {@code scope}
 * every later near-expiry refresh grant sends — is the access token's granted {@code scope} claim, or
 * the scope set the authorization request asked for (recorded on the pending record) when the token
 * carries no {@code scope} claim. A fresh login sets the session's granted scope set {@code S} to
 * that same derived set ({@code S = A} at login): at this point the IdP has granted exactly what the
 * token carries, and nothing more.
 * <p>
 * <strong>The refresh token never reaches the browser in the clear.</strong> It is a component of
 * the {@link SessionRecord}, so it lives wherever the active binding puts that record: server-side
 * in the store under an opaque handle in server mode, and inside the AES-256-GCM sealed value in
 * cookie mode. Neither the redirect nor the {@link CallbackOutcome} carries token material, and
 * {@link SessionRecord#toString()} redacts it, so it cannot reach a log line or a stack trace.
 * Whether it is retained at all is the operator's {@code oidc.session.refresh.enabled} switch,
 * applied one layer out where the {@link CodeExchange} seam is bound.
 * <p>
 * <strong>IdP error responses are answered after the binding check.</strong> An error response is
 * honoured only once the binding cookie has resolved the pending record and the returned
 * {@code state} has matched it (constant time), so a forged error from another browser can never
 * drive a widening re-drive. For a plain login the error is answered {@code 400}.
 * <p>
 * <strong>Widening callbacks.</strong> A pending record created by {@link SessionWidening} belongs to
 * a live session widening its scopes, and its callback is answered differently from a login:
 * <ul>
 *   <li><strong>Error, silent attempt.</strong> {@code login_required}, {@code interaction_required},
 *       {@code consent_required} or {@code account_selection_required} re-drives exactly one
 *       interactive attempt through {@link SessionWidening#redriveInteractive}, with the same return
 *       URL and scopes, answered as a {@code 302} carrying a new binding cookie. The re-drive stores a
 *       new pending record counted under the callback request's quota key; when the pending store is
 *       full of live records it raises
 *       {@link de.cuioss.sheriff.gateway.events.EventType#PENDING_AUTHORIZATION_SATURATED} out of
 *       {@link #handle}, no binding cookie is set, the live session is unchanged, and the edge answers
 *       {@code 503} with {@code Retry-After: 30}, whatever the widening's landing. The re-drive pushes
 *       its request before it stores anything; when that push fails (the identity provider refuses it, or it times out or fails in transport), the
 *       {@code 502} {@link EventType#UPSTREAM_ERROR} refusal of
 *       {@link de.cuioss.sheriff.gateway.bff.login.ScopedEngineFlows} propagates out of {@link #handle}
 *       for a {@code NAVIGATION} widening, and the edge answers {@code 502}; an {@code OPENER} widening
 *       is answered the refused completion page instead (below).</li>
 *   <li><strong>Any other error, or any error on the interactive attempt</strong>, is terminal:
 *       {@code 403}, no {@code Set-Cookie}, the live session unchanged and no further redirect.</li>
 *   <li><strong>Success.</strong> The live session is resolved from the request {@code Cookie}
 *       ({@code 403} when there is none); the new ID token's {@code sub}, the live session's
 *       {@code sub} and the one the widening was issued for must all agree ({@code 403} otherwise —
 *       a session is never swapped to another identity); and the grant must carry every scope the
 *       widening sought beyond the session's granted set ({@code 403} otherwise, so a narrower grant
 *       can never send the browser round the widening again). The grant is then merged into the
 *       <em>live</em> session, which keeps its {@code sessionId}, {@code sessionNonce},
 *       {@code expiresAt} and — unless the record is an RFC 9470 step-up, see below — {@code authTime},
 *       takes the new access, refresh and ID tokens and the new {@code acr}, and sets both {@code A}
 *       and {@code S} to the granted scope. It is written
 *       through {@link SessionBinding#persistReissuingCookie} — the updating write that also
 *       re-issues the cookie value the browser holds and, like {@code persist}, never creates a
 *       session — and the browser is redirected to the recorded return URL with the cookies that
 *       write returned. A write that reports the session gone is answered like a missing live
 *       session: a terminal {@code 403}, no {@code Location}, no {@code Set-Cookie}, nothing stored
 *       (see below). A write the binding cannot hold answers {@code 500}, like a bind failure on
 *       login.</li>
 * </ul>
 * <strong>The landing of a widening.</strong> A widening record carries a
 * {@linkplain PendingAuthorizationRecord.Widening.Landing landing}. A
 * {@link PendingAuthorizationRecord.Widening.Landing#NAVIGATION NAVIGATION} widening — the re-drive of a
 * navigation to a session route — is answered the {@code 302} to the recorded return URL described above.
 * An {@link PendingAuthorizationRecord.Widening.Landing#OPENER OPENER} widening — started by the step-up
 * endpoint for an upstream's challenge — is answered the {@link StepUpCompletionPage completion page}
 * with the {@code completed} outcome instead, a {@code 200} carrying the same cookies the redirect would
 * have carried; it never redirects to the API URL the upstream refused.
 * <p>
 * <strong>An opener learns of a refusal too.</strong> Every terminal refusal of an
 * {@link PendingAuthorizationRecord.Widening.Landing#OPENER OPENER} widening — an IdP error the widening
 * does not re-drive ({@code invalid_scope}, {@code access_denied}, an interaction-needed error on the
 * interactive attempt, …), a failed code exchange or token validation, validated tokens without a subject,
 * a subject mismatch, a callback without a live session, a grant still lacking a sought scope, a step-up
 * result that does not satisfy the demanded authentication, a session terminated before the write, and a
 * push of the interactive re-drive that fails — is
 * answered the completion page with the {@code refused} outcome, a {@code 200} carrying only the clear of
 * the consumed record's binding slot, instead of the bare {@code 400} / {@code 403} / {@code 502} a
 * {@code NAVIGATION} widening gets. It is the same refusal: nothing is written, the live session stays
 * exactly as it was, and the WARN records below are emitted unchanged. A refused re-drive push stores
 * nothing either, because the push precedes the pending store; it is recorded as the step-up endpoint
 * records a push refused at the step-up start — {@code ApiSheriff-132} by the push's own latch, and one
 * fixed-text {@code DEBUG} line here. The interaction-needed re-drive of a silent attempt is not a refusal
 * and stays a {@code 302}, so a popup carries the user on to the interactive attempt. A merge the binding
 * cannot hold stays the {@code 500} of a failed write, and a saturated pending store on the re-drive stays
 * the bare {@code 503}, for an {@code OPENER} widening as for a {@code NAVIGATION} one.
 * <p>
 * <strong>An RFC 9470 step-up merges like a widening, once its result is verified.</strong> A widening
 * record of purpose {@link PendingAuthorizationRecord.Widening.Purpose#AUTHENTICATION AUTHENTICATION} is
 * the re-drive of the step-up coordinator, and it carries the {@code acr_values} / {@code max_age} the
 * challenge demanded ({@link PendingAuthorizationRecord.Widening#stepUpDemand()}). Its callback is checked
 * exactly as a scope widening is — the same subject checks, the same scope check — and then, before the
 * merged session is built, the engine's {@link StepUpResultVerifier} checks the <em>new</em> ID token
 * against that recorded demand: an {@code acr} outside the demanded values, a missing {@code acr}, or an
 * {@code auth_time} missing or older than the demanded {@code max_age} is refused through the same terminal
 * refusal as every other — {@code 403} or the {@code refused} completion page, nothing written, the live
 * session unchanged — and recorded once as {@code ApiSheriff-131} with the reason
 * {@code step-up-not-satisfied}. The demand is judged on the new token only; the session's own {@code acr}
 * is never consulted. A satisfying result is merged with the same updating write, and the merged session
 * additionally takes the new ID token's {@code auth_time} (its own when the token carries none), beside
 * the new {@code acr} every merge takes. The session keeps its id, so a stronger authentication never
 * destroys the session it strengthens.
 * <strong>A widening re-issues the cookie and keeps the session.</strong> The step-up endpoint and the
 * scope widening both land here, so this one write covers both. In server mode the browser receives a
 * new cookie value and the value it presented stops resolving at once; the session is the same
 * session — same id, same authentication time, same absolute expiry, still ended by a back-channel
 * logout. In cookie mode the session is re-sealed with its nonce carried verbatim, so its derived
 * identity does not change either.
 * <p>
 * <strong>A terminated session is not brought back by the merge.</strong> In server mode a logout or
 * a validated back-channel logout may destroy the session between the resolve above and the
 * write. The binding then writes nothing and reports the session gone; the callback answers
 * {@code 403} with no {@code Location} and no {@code Set-Cookie} and records
 * {@code ApiSheriff-131} with the reason {@code session-terminated}. The tokens of the refused grant
 * are dropped, exactly as the other refusals drop theirs — they are stored nowhere and are not
 * revoked. In cookie mode the binding holds no state a logout could have removed, cannot observe
 * one, and re-seals the merged session; that limit is the stateless variant's and is documented
 * with it.
 * <p>
 * <strong>The merged granted set is what this grant returned.</strong> {@code S} becomes the granted
 * scope itself, never the union with what an earlier grant returned. A scope the identity provider
 * has stopped granting therefore leaves {@code S} on the merge, the next request needing it seeks it
 * <em>beyond</em> {@code S}, and a grant that again lacks it is refused {@code 403} by the check
 * above — the browser is not redirected a further time.
 * <p>
 * <strong>The merged session follows the identity-provider session of the grant.</strong> It takes
 * the {@code sid} of the new ID token when that token carries one, and keeps its own otherwise. The
 * tokens it now holds belong to the identity-provider session that answered the widening, which is
 * not necessarily the one the gateway session was created from; indexing the session under that
 * {@code sid} is what lets a back-channel logout for it find the session. In server mode the store
 * re-indexes the session on the write, so a logout token naming the previous {@code sid} no longer
 * matches it.
 * <p>
 * The merge is a check-then-act on the live session: a concurrent refresh may rotate its tokens
 * between the resolve and the write. Between those two writers the last one wins over two IdP-fresh
 * token sets of the same identity; the identity is re-checked on the resolved record, never taken
 * from the pending record alone. A termination is not a writer in that sense: in server mode it wins
 * over the merge, as described above.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class CallbackEndpoint {

    private static final CuiLogger LOGGER = new CuiLogger(CallbackEndpoint.class);

    private static final int BAD_REQUEST = 400;
    private static final int FORBIDDEN = 403;
    private static final int INTERNAL_ERROR = 500;
    private static final int FOUND = 302;

    private static final String CLAIM_SID = "sid";
    private static final String CLAIM_ACR = "acr";
    private static final String CLAIM_AUTH_TIME = "auth_time";
    private static final String CLAIM_SCOPE = "scope";
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /**
     * The IdP errors on a silent widening attempt that owe exactly one interactive re-drive: the four
     * errors OpenID Connect Core 1.0 §3.1.2.6 defines for a {@code prompt=none} request that cannot
     * complete without the user.
     */
    private static final Set<String> INTERACTION_NEEDED = Set.of("login_required", "interaction_required",
            "consent_required", "account_selection_required");

    /**
     * The closed set of OAuth 2.0 / OIDC authorization-error codes a widening refusal may name in its
     * log line. Any other value is IdP- or attacker-supplied free text and is logged as
     * {@link #REASON_OTHER}.
     */
    private static final Set<String> KNOWN_AUTHORIZATION_ERRORS = Set.of("invalid_scope", "access_denied",
            "login_required", "interaction_required", "consent_required", "account_selection_required",
            "invalid_request", "unauthorized_client", "unsupported_response_type", "server_error",
            "temporarily_unavailable");
    private static final String REASON_OTHER = "other";
    private static final String REASON_SCOPE_NOT_GRANTED = "scope-not-granted";

    /**
     * The bounded reason recorded when the session a widening was about to be merged into was
     * terminated between the callback's resolve and its write — reported by a binding that can
     * observe it (server mode).
     */
    private static final String REASON_SESSION_TERMINATED = "session-terminated";

    /**
     * The bounded reason recorded when the new ID token of an RFC 9470 step-up does not satisfy the
     * demand the step-up was started for — an {@code acr} outside the demanded {@code acr_values}, a
     * missing {@code acr}, or an {@code auth_time} missing or older than the demanded {@code max_age}.
     * The engine verifier's own message is never logged at {@code WARN}.
     */
    private static final String REASON_STEP_UP_NOT_SATISFIED = "step-up-not-satisfied";

    private final CodeExchange codeExchange;
    private final PendingAuthorizationStore pendingStore;
    private final BindingCookieCodec bindingCookieCodec;
    private final SessionBinding sessionBinding;
    private final Duration sessionTtl;
    private final SessionWidening sessionWidening;
    private final StepUpCompletionPage completionPage;
    private final StepUpResultVerifier stepUpResultVerifier;
    private final IssuerCheck issuerCheck;

    /**
     * Assembles the callback endpoint with the exchange seam and the gateway-side collaborators it drives.
     *
     * @param codeExchange         the engine code-exchange seam (bound to {@link AuthorizationCodeFlow#exchange})
     * @param issuerCheck          the RFC 9207 {@code iss} check an identity-provider error response
     *                             passes before it is honoured
     * @param pendingStore         the single-use pending-authorization store
     * @param bindingCookieCodec   the browser-binding cookie codec
     * @param sessionBinding       the mode-neutral session binding
     * @param sessionTtl           the absolute session lifetime from login
     * @param sessionWidening      the widening coordinator the single interactive re-drive of a silent
     *                             widening goes through; required, because a widening pending record
     *                             can only exist once it has run
     * @param completionPage       the page a widening with the
     *                             {@link PendingAuthorizationRecord.Widening.Landing#OPENER OPENER}
     *                             landing is answered with
     * @param stepUpResultVerifier the engine's RFC 9470 result check the new ID token of a step-up is
     *                             verified with against the recorded demand before anything is merged;
     *                             its clock is the instant a demanded {@code max_age} is judged at
     */
    // Each parameter is one independent collaborator of the callback; a parameter object would only
    // regroup the runtime's wiring without removing one.
    @SuppressWarnings("java:S107")
    public CallbackEndpoint(CodeExchange codeExchange, IssuerCheck issuerCheck,
            PendingAuthorizationStore pendingStore, BindingCookieCodec bindingCookieCodec,
            SessionBinding sessionBinding, Duration sessionTtl,
            SessionWidening sessionWidening, StepUpCompletionPage completionPage,
            StepUpResultVerifier stepUpResultVerifier) {
        this.codeExchange = Objects.requireNonNull(codeExchange, "codeExchange");
        this.issuerCheck = Objects.requireNonNull(issuerCheck, "issuerCheck");
        this.pendingStore = Objects.requireNonNull(pendingStore, "pendingStore");
        this.bindingCookieCodec = Objects.requireNonNull(bindingCookieCodec, "bindingCookieCodec");
        this.sessionBinding = Objects.requireNonNull(sessionBinding, "sessionBinding");
        this.sessionTtl = Objects.requireNonNull(sessionTtl, "sessionTtl");
        this.sessionWidening = Objects.requireNonNull(sessionWidening, "sessionWidening");
        this.completionPage = Objects.requireNonNull(completionPage, "completionPage");
        this.stepUpResultVerifier = Objects.requireNonNull(stepUpResultVerifier, "stepUpResultVerifier");
    }

    /**
     * Handles one OIDC callback: validates the binding, then either answers an IdP error response or
     * drives the engine exchange and creates the session (login) or merges into the live session
     * (widening), and returns the browser response.
     *
     * @param rawParameters the raw callback parameter string — the untouched query string of the
     *                      {@code response_mode=query} GET callback, never map-collapsed (BFF-13)
     * @param cookieHeader the raw request {@code Cookie} header value, may be absent
     * @param quotaKey     the callback request's quota key, the key the pending record of an
     *                     interactive widening re-drive is counted under
     * @param now         the reference instant (TTL anchor for pending resolution and session expiry)
     * @return the redirect outcome on success or on the interactive re-drive of a silent widening, the
     *         completion page on the success or the terminal refusal of an
     *         {@link PendingAuthorizationRecord.Widening.Landing#OPENER OPENER} widening, a
     *         {@code 400}/{@code 403} error outcome when the callback is rejected or any other widening is
     *         refused, or a {@code 500} error outcome when the validated session could not be bound
     *         or persisted (e.g. the sealed cookie-mode value exceeds the cookie-size budget)
     * @throws GatewayException with {@code PENDING_AUTHORIZATION_SATURATED} when an interactive re-drive
     *                          finds the pending store full of live records, and with {@code UPSTREAM_ERROR}
     *                          when the pushed request of the interactive re-drive of a {@code NAVIGATION}
     *                          widening fails
     */
    public CallbackOutcome handle(String rawParameters, @Nullable String cookieHeader, String quotaKey,
            Instant now) {
        Objects.requireNonNull(rawParameters, "rawParameters");
        Objects.requireNonNull(quotaKey, "quotaKey");
        Objects.requireNonNull(now, "now");

        CallbackParameters params;
        try {
            params = CallbackParameters.parse(rawParameters);
        } catch (IllegalArgumentException duplicateInjection) {
            // BFF-13: parse() rejects every repeated parameter name, a duplicated code/state among them
            // (RFC 9700 §4.7.3 parameter injection — the Keycloak CVE-2026-9689 class). Only the raw
            // parse can detect this; of(Map) cannot.
            LOGGER.debug(duplicateInjection, "OIDC callback rejected — duplicate query parameter (BFF-13)");
            return CallbackOutcome.error(BAD_REQUEST);
        }
        if (isBlank(params.state())) {
            LOGGER.debug("OIDC callback missing state parameter");
            return CallbackOutcome.error(BAD_REQUEST);
        }

        List<BindingCookieCodec.Binding> bindings = bindingCookieCodec.readBindings(cookieHeader);
        if (bindings.isEmpty()) {
            LOGGER.debug("OIDC callback without a browser-binding cookie — rejected");
            return CallbackOutcome.error(FORBIDDEN);
        }

        Optional<Consumed> consumed = consumeProven(bindings, Objects.requireNonNull(params.state(), "state"), now);
        if (consumed.isEmpty()) {
            LOGGER.debug("OIDC callback binding cookies prove no live pending record of the returned state — rejected");
            return CallbackOutcome.error(FORBIDDEN);
        }
        PendingAuthorizationRecord pending = consumed.get().pending();
        int slot = consumed.get().slot();

        // Only now — a binding cookie proved the record and the state matched it — is an IdP error
        // response honoured, so a forged error from another browser can never drive a re-drive.
        if (params.hasError()) {
            if (!cameFromTheIssuer(params)) {
                return refuse(pending.widening(), slot, BAD_REQUEST);
            }
            return answerError(params, pending, slot, quotaKey, now);
        }

        AuthorizationCodeFlow.AuthenticationResult result;
        try {
            result = codeExchange.exchange(pending.flowContext(), params);
        } catch (TokenSheriffException | ExchangeFailedException engineFailure) {
            // The engine reports a token response without an ID token, and provider metadata without a
            // token endpoint, as a plain IllegalStateException, which the runtime's binding of the seam
            // hands over as an ExchangeFailedException. Both are a failed exchange like any other: the
            // documented 400, never the 500 of an unexpected failure. An IllegalStateException thrown
            // outside the engine call is not caught here and stays an unexpected failure.
            LOGGER.debug(engineFailure, "OIDC callback code exchange / token validation failed");
            return refuse(pending.widening(), slot, BAD_REQUEST);
        }
        PendingAuthorizationRecord.Widening widening = pending.widening();
        return widening == null ? completeLogin(result, pending, slot, cookieHeader, now)
                : completeWidening(result, pending, widening, slot, cookieHeader, now);
    }

    /**
     * Whether an identity-provider error response passes the RFC 9207 {@code iss} check the engine
     * applies to a success response inside the code exchange. An error response reaches no exchange, so
     * without this check its {@code iss} would go unread while its {@code error} decides between the
     * interactive re-drive of a silent widening and a terminal refusal. A response naming another
     * issuer, or naming none although the provider metadata announces the parameter, is not honoured:
     * it is refused like a failed exchange, and the consumed pending record stays consumed.
     */
    private boolean cameFromTheIssuer(CallbackParameters params) {
        try {
            issuerCheck.verify(params);
            return true;
        } catch (TokenSheriffException issuerFailure) {
            LOGGER.debug(issuerFailure, "OIDC callback error response failed the RFC 9207 iss check — not honoured");
            return false;
        }
    }

    /**
     * Consumes the record of the returned {@code state} among the records the request's binding cookies
     * prove, in slot order. Each attempt is one atomic store operation that removes a record only for its
     * own {@code state}, so the records of the other flows stay stored.
     */
    private Optional<Consumed> consumeProven(List<BindingCookieCodec.Binding> bindings, String state, Instant now) {
        for (BindingCookieCodec.Binding binding : bindings) {
            Optional<PendingAuthorizationRecord> resolved = pendingStore.consume(binding.recordId(), state, now);
            if (resolved.isPresent()) {
                return Optional.of(new Consumed(resolved.get(), binding.slot()));
            }
        }
        return Optional.empty();
    }

    /** A consumed pending record and the binding slot whose cookie proved it. */
    private record Consumed(PendingAuthorizationRecord pending, int slot) {
    }

    /**
     * Answers an IdP error response on an already-bound callback: {@code 400} for a login; for a
     * widening, exactly one interactive re-drive when a silent attempt needs interaction, otherwise a
     * terminal {@code 403} leaving the live session unchanged. A refused push of that re-drive is the
     * terminal refusal of an {@code OPENER} widening; for a {@code NAVIGATION} widening it propagates as
     * the {@code 502} {@link EventType#UPSTREAM_ERROR}. A saturated pending store propagates for both.
     */
    private CallbackOutcome answerError(CallbackParameters params, PendingAuthorizationRecord pending, int slot,
            String quotaKey, Instant now) {
        String error = params.error();
        String reason = error != null && KNOWN_AUTHORIZATION_ERRORS.contains(error) ? error : REASON_OTHER;
        PendingAuthorizationRecord.Widening widening = pending.widening();
        if (widening == null) {
            LOGGER.debug("OIDC callback carried an IdP error response for a login (%s)", reason);
            return CallbackOutcome.error(BAD_REQUEST);
        }
        if (widening.attempt() == PendingAuthorizationRecord.Widening.Attempt.SILENT
                && INTERACTION_NEEDED.contains(reason)) {
            LoginRedirect redrive;
            try {
                // The interactive attempt takes over the consumed record's slot, displacing no other proof.
                redrive = sessionWidening.redriveInteractive(pending, slot, quotaKey, now);
            } catch (GatewayException failure) {
                if (failure.getEventType() != EventType.UPSTREAM_ERROR
                        || widening.landing() != PendingAuthorizationRecord.Widening.Landing.OPENER) {
                    throw failure;
                }
                // The push precedes the pending store: nothing was stored, no cookie minted, the session
                // untouched. Any failed push (the identity provider's refusal, a timeout or a transport error)
                // reaches the opener as the refused page, as at the step-up start.
                LOGGER.debug("Interactive re-drive push of an opener widening failed — refused");
                return refuse(widening, slot, FORBIDDEN);
            }
            LOGGER.debug("Silent session widening needs interaction (%s) — re-driving one interactive attempt",
                    reason);
            return CallbackOutcome.redirect(redrive.authorizationUrl(), redrive.setCookieHeaders());
        }
        LOGGER.warn(BffLogMessages.WARN.SESSION_WIDENING_REFUSED, reason);
        return refuse(widening, slot, FORBIDDEN);
    }

    /**
     * The terminal refusal of a callback, which leaves the live session untouched: for an
     * {@link PendingAuthorizationRecord.Widening.Landing#OPENER OPENER} widening the completion page with
     * the {@code refused} outcome, carrying only the clear of the consumed record's own binding slot; for a
     * login and a {@link PendingAuthorizationRecord.Widening.Landing#NAVIGATION NAVIGATION} widening the
     * bare error status.
     *
     * @param widening the pending record's widening, {@code null} for a login
     * @param slot     the binding slot whose cookie proved the consumed record
     * @param status   the error status a record without the opener landing is answered with
     */
    private CallbackOutcome refuse(PendingAuthorizationRecord.@Nullable Widening widening, int slot, int status) {
        if (widening != null && widening.landing() == PendingAuthorizationRecord.Widening.Landing.OPENER) {
            return CallbackOutcome.page(completionPage.render(StepUpCompletionPage.Outcome.REFUSED),
                    List.of(bindingCookieCodec.toClearingSetCookieHeader(slot)));
        }
        return CallbackOutcome.error(status);
    }

    /**
     * Merges a successful widening grant into the live session the request carries, after checking
     * that it is the same identity, that the grant carries the scopes the widening sought and — for an
     * RFC 9470 step-up — that the new ID token satisfies the recorded demand. The
     * merge is written through the binding's re-issuing updating write, so a session the binding
     * reports gone at that point is refused instead of being created anew, and the cookies that write
     * produced are the ones the redirect or the completion page carries. Every refusal goes through
     * {@link #refuse}, so an opener widening learns of it from the completion page.
     */
    private CallbackOutcome completeWidening(AuthorizationCodeFlow.AuthenticationResult result,
            PendingAuthorizationRecord pending, PendingAuthorizationRecord.Widening widening, int slot,
            @Nullable String cookieHeader, Instant now) {
        AccessTokenContent accessToken = result.accessToken();
        IdTokenContent idToken = result.idToken();
        Optional<String> subject = idToken.getSubject().or(accessToken::getSubject);
        if (subject.isEmpty()) {
            LOGGER.debug("OIDC widening callback validated tokens carried no subject — rejected");
            return refuse(widening, slot, BAD_REQUEST);
        }
        Optional<SessionRecord> resolvedLive = sessionBinding.resolve(cookieHeader, now);
        if (resolvedLive.isEmpty()) {
            LOGGER.debug("OIDC widening callback carried no live session — rejected");
            return refuse(widening, slot, FORBIDDEN);
        }
        SessionRecord live = resolvedLive.get();
        // The identity is re-checked on the resolved record, never taken from the pending record alone.
        if (!live.sub().equals(subject.get()) || !live.sub().equals(widening.sub())) {
            LOGGER.warn(BffLogMessages.WARN.SESSION_WIDENING_IDENTITY_MISMATCH);
            return refuse(widening, slot, FORBIDDEN);
        }

        Set<String> granted = activeScopes(accessToken, pending);
        Set<String> sought = new TreeSet<>(pending.requestedScopes());
        sought.removeAll(live.grantedScopes());
        if (!granted.containsAll(sought)) {
            // A narrower grant merged into the session would leave the route's scope missing and send
            // the browser round the widening again — refuse instead, the session unchanged.
            LOGGER.warn(BffLogMessages.WARN.SESSION_WIDENING_REFUSED, REASON_SCOPE_NOT_GRANTED);
            return refuse(widening, slot, FORBIDDEN);
        }
        if (!satisfiesStepUpDemand(widening, idToken)) {
            // An RFC 9470 step-up whose new ID token does not meet the demand it was started for would
            // merge a weaker or staler authentication than the upstream asked for — refuse instead, the
            // session unchanged. The demand is checked on the NEW token; the session keeps no live acr.
            LOGGER.warn(BffLogMessages.WARN.SESSION_WIDENING_REFUSED, REASON_STEP_UP_NOT_SATISFIED);
            return refuse(widening, slot, FORBIDDEN);
        }
        // The merged tokens belong to the identity-provider session that answered this widening, so the
        // session is indexed under that session's sid; an ID token carrying none leaves its own in place.
        String grantSid = claim(idToken, CLAIM_SID);
        SessionRecord merged = SessionRecord.builder()
                .sessionId(live.sessionId())
                .accessToken(accessToken.getRawToken())
                .refreshToken(result.refreshToken())
                .idToken(idToken.getRawToken())
                .sub(live.sub())
                .sid(grantSid != null ? grantSid : live.sid())
                .expiresAt(live.expiresAt())
                .acr(claim(idToken, CLAIM_ACR))
                .authTime(mergedAuthTime(idToken, widening, live))
                .sessionNonce(live.sessionNonce())
                .activeScopes(granted)
                // S is what this grant returned, never the union with an earlier one: a scope the
                // identity provider stopped granting leaves S here, so the next request for it seeks it
                // beyond S and a grant lacking it again is refused above instead of merged.
                .grantedScopes(granted)
                .build();
        Optional<SessionBinding.BoundSession> persisted;
        try {
            // The re-issuing updating write: it never creates a session, so a session a logout
            // destroyed since the resolve above is not brought back by this merge, and it replaces
            // the cookie value the browser holds. The session keeps its identity.
            persisted = sessionBinding.persistReissuingCookie(merged, now);
        } catch (IllegalStateException persistFailure) {
            // As on login: the grant was valid, but the binding cannot hold the merged session (for
            // example the sealed cookie-mode value outgrew the cookie-size budget). The live session
            // is left as it was; only the binding's own bounded reason is logged.
            LOGGER.debug(persistFailure, "OIDC widening callback could not persist the widened session");
            return CallbackOutcome.error(INTERNAL_ERROR);
        }
        if (persisted.isEmpty()) {
            // The session was terminated between the resolve and the persist (server mode: a logout or
            // a back-channel logout). Nothing was written, so it stays terminated; the answer is the
            // one a callback without a live session gets, and the grant's tokens are dropped unstored.
            LOGGER.warn(BffLogMessages.WARN.SESSION_WIDENING_REFUSED, REASON_SESSION_TERMINATED);
            return refuse(widening, slot, FORBIDDEN);
        }

        Set<String> added = new TreeSet<>(granted);
        added.removeAll(live.grantedScopes());
        LOGGER.info(BffLogMessages.INFO.SESSION_WIDENED, String.join(" ", added));
        List<String> setCookies = new ArrayList<>(persisted.get().setCookieHeaders());
        setCookies.add(bindingCookieCodec.toClearingSetCookieHeader(slot));
        if (widening.landing() == PendingAuthorizationRecord.Widening.Landing.OPENER) {
            // The step-up was started for an upstream's challenge from a popup or a hidden iframe: the
            // opener learns the outcome from the page and retries; nothing is redirected to.
            return CallbackOutcome.page(completionPage.render(StepUpCompletionPage.Outcome.COMPLETED), setCookies);
        }
        return CallbackOutcome.redirect(pending.returnUrl(), setCookies);
    }

    /**
     * Whether the grant of a widening satisfies the authentication the widening demanded. A scope widening
     * demands none. An RFC 9470 step-up hands its recorded demand and the grant's new ID token to the
     * engine's {@link StepUpResultVerifier}, which refuses an {@code acr} outside the demanded
     * {@code acr_values}, a missing {@code acr}, and an {@code auth_time} that is missing, unparsable or
     * older than the demanded {@code max_age}. The verifier's message is fixed text and is logged at
     * {@code DEBUG} only.
     */
    private boolean satisfiesStepUpDemand(PendingAuthorizationRecord.Widening widening, IdTokenContent idToken) {
        StepUpChallenge demand = widening.stepUpDemand();
        if (demand == null) {
            return true;
        }
        try {
            stepUpResultVerifier.verify(demand, idToken);
            return true;
        } catch (TokenSheriffException unsatisfied) {
            LOGGER.debug(unsatisfied, "OIDC step-up callback result does not satisfy the demanded authentication");
            return false;
        }
    }

    /**
     * The authentication time of the merged session: an RFC 9470 step-up re-authenticated the subject, so
     * it takes the new ID token's {@code auth_time}, falling back to the session's own when the token
     * carries none; a scope widening keeps the session's own.
     */
    private static @Nullable Instant mergedAuthTime(IdTokenContent idToken,
            PendingAuthorizationRecord.Widening widening, SessionRecord live) {
        if (widening.purpose() != PendingAuthorizationRecord.Widening.Purpose.AUTHENTICATION) {
            return live.authTime();
        }
        Instant stepped = claimEpochSeconds(idToken, CLAIM_AUTH_TIME);
        return stepped != null ? stepped : live.authTime();
    }

    /**
     * Completes a login: ends the session the request still carries, then binds the new one.
     */
    private CallbackOutcome completeLogin(AuthorizationCodeFlow.AuthenticationResult result,
            PendingAuthorizationRecord pending, int slot, @Nullable String cookieHeader, Instant now) {
        AccessTokenContent accessToken = result.accessToken();
        IdTokenContent idToken = result.idToken();
        Optional<String> subject = idToken.getSubject().or(accessToken::getSubject);
        if (subject.isEmpty()) {
            LOGGER.debug("OIDC callback validated tokens carried no subject — rejected");
            return CallbackOutcome.error(BAD_REQUEST);
        }

        // A fresh login: the granted set S starts equal to the active set A.
        Set<String> loginScopes = activeScopes(accessToken, pending);
        SessionRecord session = SessionRecord.builder()
                .sessionId(SessionRecord.newSessionId())
                .accessToken(accessToken.getRawToken())
                // The refresh token the authorization server issued alongside the validated tokens.
                // It is load-bearing rather than decorative: TokenRefreshCoordinator.refresh returns on
                // its very first guard when session.refreshToken() is null, BEFORE any logging, so a
                // session created without it can never be refreshed. Leaving it out is
                // what made a near-expiry refresh silently never fire and an IdP-revoked session keep
                // answering 200. null stays a normal outcome: an authorization server legitimately
                // grants no refresh token, and SessionRecord documents the component as nullable.
                .refreshToken(result.refreshToken())
                .idToken(idToken.getRawToken())
                .sub(subject.get())
                .sid(claim(idToken, CLAIM_SID))
                .expiresAt(now.plus(sessionTtl))
                .acr(claim(idToken, CLAIM_ACR))
                .authTime(claimEpochSeconds(idToken, CLAIM_AUTH_TIME))
                .activeScopes(loginScopes)
                .grantedScopes(loginScopes)
                .build();
        // A login never leaves an earlier session behind: the session the request's cookie still
        // resolves is ended before the new one is bound, whoever it belonged to. It is ended first, so
        // a binding at its capacity bound regains that session's place for the new one.
        Optional<SessionRecord> previous = sessionBinding.resolve(cookieHeader, now);
        if (previous.isPresent()) {
            sessionBinding.destroy(previous.get());
            LOGGER.debug("OIDC callback ended the session the request carried before binding the new one");
        }
        SessionBinding.BoundSession bound;
        try {
            bound = sessionBinding.bind(session, now);
        } catch (IllegalStateException bindFailure) {
            // bind() is documented to throw when the binding cannot hold the session: the stateless
            // cookie binding refuses a sealed value beyond the browser-safe cookie-size budget (a
            // realistic outcome for a large ID token or claim set), and the server binding refuses at
            // store capacity. The exchange itself succeeded and the caller did nothing wrong, so this
            // is an honest gateway-side 500 rather than a 4xx — and it must not escape handle() as an
            // unhandled exception. Only the binding's own bounded reason is logged; the session's
            // token material never reaches the log or the response.
            LOGGER.debug(bindFailure, "OIDC callback could not bind the new session — login not completed");
            return CallbackOutcome.error(INTERNAL_ERROR);
        }

        List<String> setCookies = new ArrayList<>(bound.setCookieHeaders());
        setCookies.add(bindingCookieCodec.toClearingSetCookieHeader(slot));
        return CallbackOutcome.redirect(pending.returnUrl(), setCookies);
    }

    /**
     * Derives the granted scope set: the scope the access token was granted, or
     * — when the token carries no {@code scope} claim — the set the authorization request asked for,
     * as recorded on the pending record. The granted scope is authoritative because the identity
     * provider may narrow or widen the request; the requested set is the only other honest source.
     * <p>
     * The claim is read from the validated token's claim map rather than through
     * {@code AccessTokenContent#getScopes()}, so an absent claim is an ordinary fallback rather than an
     * exception. A list-typed claim is taken element by element; a plain-string claim is split on
     * whitespace (RFC 6749 §3.3), and each element is split the same way so no scope name can carry the
     * delimiter.
     */
    private static Set<String> activeScopes(AccessTokenContent accessToken, PendingAuthorizationRecord pending) {
        ClaimValue value = accessToken.getClaims().get(CLAIM_SCOPE);
        if (value == null) {
            return pending.requestedScopes();
        }
        List<String> listed = value.getAsList();
        List<String> candidates;
        if (listed != null && !listed.isEmpty()) {
            candidates = listed;
        } else {
            String original = value.getOriginalString();
            candidates = original == null ? List.of() : List.of(original);
        }
        Set<String> granted = new LinkedHashSet<>();
        for (String candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            for (String scope : WHITESPACE.split(candidate.strip())) {
                if (!scope.isEmpty()) {
                    granted.add(scope);
                }
            }
        }
        return granted.isEmpty() ? pending.requestedScopes() : Set.copyOf(granted);
    }

    private static @Nullable String claim(TokenContent token, String name) {
        ClaimValue value = token.getClaims().get(name);
        if (value == null) {
            return null;
        }
        String original = value.getOriginalString();
        return original == null || original.isBlank() ? null : original;
    }

    private static @Nullable Instant claimEpochSeconds(TokenContent token, String name) {
        String raw = claim(token, name);
        if (raw == null) {
            return null;
        }
        try {
            return Instant.ofEpochSecond(Long.parseLong(raw.trim()));
        } catch (NumberFormatException | DateTimeException _) {
            // An IdP-supplied auth_time is external input: it may not parse as a long, and a value
            // that does parse can still exceed Instant's range (DateTimeException is NOT a
            // NumberFormatException). Either way the claim is simply absent, never a 500.
            return null;
        }
    }

    private static boolean isBlank(@Nullable String value) {
        return value == null || value.isBlank();
    }

    /**
     * The engine code-exchange seam. The session runtime binds it to the engine as
     * {@code (context, params) -> authorizationCodeFlow.exchange(providerMetadata, context, params,
     * clientAuthentication)}; a test binds it to a hand-built result. Keeping the confidential-client
     * wiring (provider metadata, client authentication) behind the seam decouples the endpoint from
     * it and makes the success and exchange-failure paths unit-testable without a live token endpoint.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface CodeExchange {

        /**
         * Exchanges the callback for validated tokens: the engine performs the code exchange and the
         * {@code state}/{@code nonce}/{@code iss} + token validation, fail-closed.
         *
         * @param context the pending record's engine transaction context (owns state/nonce/PKCE)
         * @param params  the parsed callback parameters (from the raw, never map-collapsed query — BFF-13)
         * @return the validated access + ID token result, carrying the refresh token the
         *         authorization server issued alongside them (the record's {@code refreshToken}
         *         component is {@code null} when it issued none, or when the runtime's binding of
         *         this seam dropped it because {@code oidc.session.refresh.enabled} is off)
         * @throws de.cuioss.sheriff.token.commons.error.TokenSheriffException when the exchange or
         *         token validation fails (invalid state/nonce, IdP error, signature/claim failure)
         * @throws ExchangeFailedException when the engine fails the exchange with an
         *         {@link IllegalStateException}: a token response without an ID token, or provider
         *         metadata without a token endpoint
         */
        AuthorizationCodeFlow.AuthenticationResult exchange(FlowContext context, CallbackParameters params);
    }

    /**
     * A code exchange the engine failed with an {@link IllegalStateException}. The engine reports a
     * token response without an ID token, and provider metadata without a token endpoint, that way
     * and not as its own exception type. The binding of {@link CodeExchange} translates exactly the
     * engine call, so the endpoint can answer the documented {@code 400} for it without also catching
     * an {@link IllegalStateException} thrown outside that call, which stays an unexpected failure.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public static final class ExchangeFailedException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * @param cause the engine's failure
         */
        public ExchangeFailedException(IllegalStateException cause) {
            super("The engine failed the code exchange", cause);
        }
    }

    /**
     * The RFC 9207 {@code iss} check of an identity-provider <em>error</em> response. The runtime binds
     * it to the engine's own {@code IssValidator} with the configured issuer and the provider
     * metadata's {@code authorization_response_iss_parameter_supported}, the inputs the engine's code
     * exchange checks a success response with; a test binds it to a stub.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface IssuerCheck {

        /**
         * Verifies the {@code iss} parameter of a callback that carries an {@code error}.
         *
         * @param params the parsed callback parameters
         * @throws de.cuioss.sheriff.token.commons.error.TokenSheriffException when {@code iss} names
         *         another issuer, when it is absent although the provider metadata announces the
         *         parameter, or when the provider metadata cannot be resolved
         */
        void verify(CallbackParameters params);
    }

    /**
     * The framework-agnostic result of a callback: a {@code 302} redirect carrying
     * {@code Set-Cookie} headers, the {@code 200} completion page of an
     * {@link PendingAuthorizationRecord.Widening.Landing#OPENER OPENER} widening carrying its fixed
     * headers and the {@code Set-Cookie} headers, or an error status with no body semantics for the edge
     * to render. Token material never appears here — only the opaque cookie headers, the redirect
     * location and the fixed page.
     *
     * @param status           the HTTP status the edge returns
     * @param location         the redirect target, {@code null} for the page and for an error
     * @param body             the rendered completion page, {@code null} for a redirect and for an error
     * @param headers          the page's fixed response headers, empty for a redirect and for an error
     * @param setCookieHeaders the {@code Set-Cookie} header values to emit, empty for an error
     * @author API Sheriff Team
     * @since 1.0
     */
    // cui-rewrite:disable AnnotationNewlineFormat
    public record CallbackOutcome(int status, @Nullable String location, @Nullable String body,
    Map<String, String> headers, List<String> setCookieHeaders) {

        /**
         * Canonical constructor defensively copying the headers in order and the cookies.
         */
        public CallbackOutcome {
            headers = headers == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            setCookieHeaders = setCookieHeaders == null ? List.of() : List.copyOf(setCookieHeaders);
        }

        /**
         * A {@code 302} redirect.
         *
         * @param location         the redirect target
         * @param setCookieHeaders the {@code Set-Cookie} header values to emit
         * @return the redirect outcome
         */
        public static CallbackOutcome redirect(String location, List<String> setCookieHeaders) {
            Objects.requireNonNull(location, "location");
            return new CallbackOutcome(FOUND, location, null, Map.of(), setCookieHeaders);
        }

        /**
         * The {@code 200} completion page.
         *
         * @param page             the rendered completion page
         * @param setCookieHeaders the {@code Set-Cookie} header values to emit
         * @return the page outcome
         */
        public static CallbackOutcome page(StepUpCompletionPage.Page page, List<String> setCookieHeaders) {
            Objects.requireNonNull(page, "page");
            return new CallbackOutcome(StepUpCompletionPage.STATUS, null, page.body(), page.headers(),
                    setCookieHeaders);
        }

        /**
         * An error outcome carrying no redirect and no cookies.
         *
         * @param status the error status ({@code 400} / {@code 403} rejected, {@code 500} unbindable)
         * @return the error outcome
         */
        public static CallbackOutcome error(int status) {
            return new CallbackOutcome(status, null, null, Map.of(), List.of());
        }

        /**
         * @return {@code true} when this outcome is a redirect
         */
        public boolean isRedirect() {
            return status == FOUND;
        }
    }
}
