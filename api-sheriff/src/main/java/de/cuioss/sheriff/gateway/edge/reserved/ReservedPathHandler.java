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
package de.cuioss.sheriff.gateway.edge.reserved;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;


import de.cuioss.sheriff.gateway.bff.csrf.CsrfDefence;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry;
import de.cuioss.sheriff.gateway.bff.reserved.ReservedPathRegistry.ReservedEndpoint;
import de.cuioss.sheriff.gateway.bff.reserved.StepUpEndpoint;
import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.edge.end.ResponseEnds;
import de.cuioss.sheriff.gateway.edge.error.ErrorResponseWriter;
import de.cuioss.sheriff.gateway.edge.error.RejectionReporter;
import de.cuioss.sheriff.gateway.edge.request.EdgeRequests;
import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.pipeline.PipelineRequest;
import de.cuioss.sheriff.gateway.portal.ErrorPageClassifier;
import de.cuioss.sheriff.gateway.portal.PortalEndpoint;
import de.cuioss.tools.logging.CuiLogger;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import org.jspecify.annotations.Nullable;

/**
 * Answers the gateway's own reserved paths, ahead of the route table: the OIDC reserved paths of the
 * BFF runtime, in either session mode (D2/D16), and the application portal's {@code portal.path}. Both
 * are matched after the stage-0/1 checks and the passthrough host guard and before route selection, so a
 * prefix route never swallows either.
 * <p>
 * Runs on the virtual thread — a reserved handler may reach the confidential-client engine and the
 * portal may reach the session store — and hops every response mutation back onto the event loop.
 * Thread-safe.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class ReservedPathHandler {

    private static final CuiLogger LOGGER = new CuiLogger(ReservedPathHandler.class);

    private static final String CLAIMS_PARAM = "claims";
    private static final String RETURN_URL_PARAM = "returnUrl";
    private static final String SCOPE_PARAM = "scope";
    private static final String ACR_VALUES_PARAM = "acr_values";
    private static final String MAX_AGE_PARAM = "max_age";
    private static final String STATE_PARAM = "state";
    private static final String COOKIE_HEADER = "Cookie";
    private static final String ORIGIN_HEADER = "Origin";
    private static final String SEC_FETCH_SITE_HEADER = "Sec-Fetch-Site";
    private static final String SEC_FETCH_MODE_HEADER = "Sec-Fetch-Mode";
    private static final String SEC_FETCH_DEST_HEADER = "Sec-Fetch-Dest";
    private static final String SEC_PURPOSE_HEADER = "Sec-Purpose";
    /** The legacy prefetch marker of a browser that predates {@code Sec-Purpose}. */
    private static final String PURPOSE_HEADER = "Purpose";
    /** The legacy prefetch marker some Firefox versions send instead of {@code Purpose}. */
    private static final String X_MOZ_HEADER = "X-Moz";
    private static final String PREFETCH = "prefetch";
    private static final String LOCATION_HEADER = "Location";
    private static final String SET_COOKIE_HEADER = "Set-Cookie";
    private static final int NOT_FOUND = 404;
    private static final int BAD_REQUEST = 400;
    private static final int FIRST_ERROR_STATUS = 400;

    private final ReservedPathRegistry reservedPathRegistry;
    private final BffRuntime bffRuntime;
    private final PortalEndpoint portalEndpoint;
    private final ErrorResponseWriter errorResponseWriter;
    private final RejectionReporter rejectionReporter;

    /**
     * @param reservedPathRegistry the OIDC reserved-path registry; empty (and inert) unless the global
     *                             {@code oidc} block declares a {@code redirect_uri}
     * @param bffRuntime           the BFF runtime, of either session mode, whose reserved-endpoint handlers serve the
     *                             carved-out OIDC paths; the {@linkplain BffRuntime#inert() inert}
     *                             runtime carves them out without serving them
     * @param portalEndpoint       the application portal's own reserved path; the
     *                             {@linkplain PortalEndpoint#inert() inert} endpoint never matches
     * @param errorResponseWriter  the writer a carved-out path and a failed callback are answered by
     * @param rejectionReporter    the reporter a refused back-channel logout is counted through
     */
    public ReservedPathHandler(ReservedPathRegistry reservedPathRegistry, BffRuntime bffRuntime,
            PortalEndpoint portalEndpoint, ErrorResponseWriter errorResponseWriter,
            RejectionReporter rejectionReporter) {
        this.reservedPathRegistry = Objects.requireNonNull(reservedPathRegistry, "reservedPathRegistry");
        this.bffRuntime = Objects.requireNonNull(bffRuntime, "bffRuntime");
        this.portalEndpoint = Objects.requireNonNull(portalEndpoint, "portalEndpoint");
        this.errorResponseWriter = Objects.requireNonNull(errorResponseWriter, "errorResponseWriter");
        this.rejectionReporter = Objects.requireNonNull(rejectionReporter, "rejectionReporter");
    }

    /**
     * Resolves and dispatches a reserved OIDC carve-out (D2/D16): a reserved endpoint is matched here,
     * ahead of the route table, so a proxy route such as {@code path_prefix: /bff} can never swallow
     * the exact {@code /bff/callback}. When the BFF runtime is {@linkplain BffRuntime#isActive() active}
     * — an {@code oidc} block with a {@code redirect_uri} and a recognised {@code session.mode},
     * {@code server} or {@code cookie} — the matched path is DISPATCHED to its handler. The runtime is
     * inert while the registry still matches only for an {@code oidc} block whose {@code redirect_uri}
     * comes without a recognised {@code session.mode}: the path is then carved out of proxy dispatch and
     * rendered {@code NO_ROUTE_MATCHED}. Without an {@code oidc.redirect_uri} that names a host the
     * registry is empty and never matches.
     *
     * @param ctx     the request
     * @param request the pipeline request, through the passthrough host guard
     * @return {@code true} when the request was a reserved path and has been handled (the caller must
     *         stop processing); {@code false} when no reserved path matched and normal routing continues
     */
    public boolean handleReservedPath(RoutingContext ctx, PipelineRequest request) {
        Optional<ReservedEndpoint> reserved =
                reservedPathRegistry.match(request.host(), EdgeRequests.requireCanonicalPath(request));
        if (reserved.isEmpty()) {
            return false;
        }
        if (bffRuntime.isActive()) {
            dispatchReserved(ctx, request, reserved.get());
        } else {
            LOGGER.debug("Reserved gateway path carved out of proxy dispatch: %s",
                    EdgeRequests.requireCanonicalPath(request));
            errorResponseWriter.renderProblem(ctx, request, EventType.NO_ROUTE_MATCHED);
        }
        return true;
    }

    /**
     * Answers the application portal's own reserved path. It runs immediately after
     * {@link #handleReservedPath} and before route selection: the stage-0/1 checks and the passthrough
     * host guard have already run, an OIDC reserved path has already won, and a prefix route covering
     * {@code portal.path} never sees the request. The match is exact and host-independent (see
     * {@link PortalEndpoint#matches}); the {@linkplain PortalEndpoint#inert() inert} endpoint never
     * matches.
     * <p>
     * The page is rendered here, on the virtual thread — session resolution may reach the session
     * store — and the response is written on the event loop by
     * {@link ErrorResponseWriter#writePortal}. The {@code notice} parameter is handed over in its raw,
     * still-encoded wire form, so only an exact vocabulary value is ever recognised.
     *
     * @param ctx     the request
     * @param request the pipeline request, past the OIDC reserved paths
     * @return {@code true} when the request addressed the portal path and has been answered (the
     *         caller must stop processing); {@code false} when normal routing continues
     */
    public boolean handlePortal(RoutingContext ctx, PipelineRequest request) {
        if (!portalEndpoint.matches(EdgeRequests.requireCanonicalPath(request))) {
            return false;
        }
        PortalEndpoint.PortalResponse response = portalEndpoint.handle(request.method(),
                EdgeRequests.firstRawQueryValue(request, PortalEndpoint.NOTICE_PARAM),
                request.firstHeader(COOKIE_HEADER).orElse(null), Instant.now());
        ErrorResponseWriter.writePortal(ctx, request, response, List.of());
        return true;
    }

    /**
     * Dispatches a matched reserved OIDC path (D16): extracts the raw request pieces each handler
     * consumes, drives the {@link BffRuntime#dispatch reserved dispatch}, and renders the normalized
     * response. Runs on the virtual thread (the handler may reach the confidential-client engine), then
     * hops the response mutation back onto the event loop like every other terminal path. The request's
     * pending quota key rides on the reserved request, so a login, step-up or callback re-drive counts
     * its pending record under the requester's source; a refusal of a saturated pending store
     * propagates as its {@code GatewayException} to the edge's rejection path.
     */
    private void dispatchReserved(RoutingContext ctx, PipelineRequest request, ReservedEndpoint kind) {
        String cookieHeader = request.firstHeader(COOKIE_HEADER).orElse(null);
        String method = ctx.request().method().name();
        // Back-channel logout is the ONE reserved path that still consumes a request body, so it is the
        // only kind that reads the eagerly buffered body here (and the only kind
        // ReservedBodyReader.needsReservedBodyRead buffers one for). The OIDC callback carries its
        // code/state in the query under response_mode=query and is handed ctx.request().query() below —
        // the genuinely raw, never map-collapsed query string the BFF-13 duplicate-parameter defence
        // re-parses.
        String rawFormBody = kind == ReservedEndpoint.BACKCHANNEL_LOGOUT ? ReservedBodyReader.readFormBody(ctx) : null;
        // Origin and the Fetch Metadata headers are the provenance the logout leg demands before it ends a
        // session, and the step-up endpoint's upstream-signalled trigger before it starts a step-up; every
        // other handler ignores them.
        CsrfDefence.FetchMetadata fetchMetadata = new CsrfDefence.FetchMetadata(
                request.firstHeader(SEC_FETCH_SITE_HEADER).orElse(null),
                request.firstHeader(SEC_FETCH_MODE_HEADER).orElse(null),
                request.firstHeader(SEC_FETCH_DEST_HEADER).orElse(null),
                speculativeMarker(request));
        StepUpEndpoint.UpstreamTrigger upstreamTrigger = new StepUpEndpoint.UpstreamTrigger(
                firstQueryParam(ctx, SCOPE_PARAM), firstQueryParam(ctx, ACR_VALUES_PARAM),
                firstQueryParam(ctx, MAX_AGE_PARAM));
        BffRuntime.ReservedHttpRequest reservedRequest = new BffRuntime.ReservedHttpRequest(
                ctx.request().query(), cookieHeader, request.firstHeader(ORIGIN_HEADER).orElse(null),
                fetchMetadata, firstQueryParam(ctx, CLAIMS_PARAM),
                firstQueryParam(ctx, RETURN_URL_PARAM), upstreamTrigger, firstQueryParam(ctx, STATE_PARAM),
                rawFormBody, method, bffRuntime.pendingQuotaKey(request));
        BffRuntime.ReservedHttpResponse response = bffRuntime.dispatch(kind, reservedRequest, Instant.now());
        if (isRefusedBackchannelLogout(kind, response)) {
            // The refusal is an outcome record, not a GatewayException, so nothing else meters it. The
            // rejection WARN is latched per reason; this counter is what carries the rate.
            rejectionReporter.reportRefusedBackchannelLogout(ctx);
        }
        renderReserved(ctx, request, kind, response);
    }

    /**
     * The speculative-load marker the logout and step-up navigation proofs read as
     * {@link CsrfDefence.FetchMetadata#purpose()}: the first {@code Sec-Purpose} value, or — when there is
     * none — a {@code prefetch} value, compared case-insensitively, among all values of the legacy
     * {@code Purpose} header, then of {@code X-Moz}, which a browser that predates {@code Sec-Purpose} sends
     * on a prefetch instead. Every value of a repeated legacy header is read, so a {@code prefetch}
     * after another value still marks the request.
     *
     * @param request the pipeline request whose headers are read
     * @return the marker, {@code null} when the request carries none
     */
    private static @Nullable String speculativeMarker(PipelineRequest request) {
        return request.firstHeader(SEC_PURPOSE_HEADER)
                .or(() -> prefetchValue(request, PURPOSE_HEADER))
                .or(() -> prefetchValue(request, X_MOZ_HEADER))
                .orElse(null);
    }

    private static Optional<String> prefetchValue(PipelineRequest request, String header) {
        return request.headerValues(header).stream().filter(PREFETCH::equalsIgnoreCase).findFirst();
    }

    /**
     * Writes a dispatched reserved path's normalized response. A failed OIDC callback — an error
     * status without a {@code Location} — negotiates an HTML error page
     * ({@link ErrorPageClassifier.Exit#CALLBACK_FAILURE}); its own {@code Set-Cookie} lines ride
     * on the page. Every other reserved outcome written here, the user-info JSON, the logout
     * confirmation page, the step-up completion page and every redirect included, is written in its
     * current shape.
     * <p>
     * <strong>One outcome is not written here at all</strong>: the {@code 404} of the client JWKS
     * endpoint's withheld form (client-secret mode, where there is no key set to publish). It is
     * handed to {@link ErrorResponseWriter#renderProblem} with {@link EventType#NO_ROUTE_MATCHED} — the
     * renderer and the event of a path no route matches — so the status, the media type, the body, the
     * headers and the HTML error-page negotiation are those of an unknown path by construction, not by
     * imitation. A {@code 404} written in a shape of its own would let an anonymous caller tell a
     * client-secret gateway from a gateway without the endpoint. The path stays reserved all the same:
     * the request was matched by the reserved-path registry and never reaches route selection.
     * <p>
     * <strong>An outcome's own headers win.</strong> A stage header — a gateway {@code security_headers}
     * entry among them — whose name, compared case-insensitively, the outcome sets itself is not written:
     * the outcome's value replaces it. The step-up completion page relies on this: its
     * {@code Content-Security-Policy} ({@code frame-ancestors 'self'}) and its
     * {@code X-Frame-Options: SAMEORIGIN} replace a configured {@code frame_deny} for that one response,
     * so a same-origin hidden iframe can host it while no other origin can frame it.
     */
    private void renderReserved(RoutingContext ctx, PipelineRequest request, ReservedEndpoint kind,
            BffRuntime.ReservedHttpResponse response) {
        if (isWithheldClientJwks(kind, response)) {
            errorResponseWriter.renderProblem(ctx, request, EventType.NO_ROUTE_MATCHED);
            return;
        }
        if (isFailedCallback(kind, response) && errorResponseWriter.answeredWithErrorPage(ctx, request,
                ErrorPageClassifier.classify(ErrorPageClassifier.Exit.CALLBACK_FAILURE), response.status(),
                response.setCookieHeaders())) {
            return;
        }
        Map<String, String> stageHeaders = withoutNamesOf(request.gatewayAuthoredResponseHeaders(),
                response.headers());
        List<String> stageSetCookies = request.responseSetCookies();
        ctx.vertx().runOnContext(v -> {
            HttpServerResponse httpResponse = ctx.response();
            if (httpResponse.ended()) {
                return;
            }
            httpResponse.setStatusCode(response.status());
            stageHeaders.forEach(httpResponse::putHeader);
            ResponseEnds.applyStageSetCookies(httpResponse, stageSetCookies);
            response.headers().forEach(httpResponse::putHeader);
            response.locationOptional().ifPresent(location -> httpResponse.putHeader(LOCATION_HEADER, location));
            // Multiple Set-Cookie headers must each be a distinct header line (never a comma-joined value).
            response.setCookieHeaders().forEach(cookie -> httpResponse.headers().add(SET_COOKIE_HEADER, cookie));
            ResponseEnds.endResponse(ctx,
                    () -> response.bodyOptional().map(httpResponse::end).orElseGet(httpResponse::end));
        });
    }

    /**
     * The stage headers minus every name, compared case-insensitively, the outcome sets itself — so the
     * outcome's value is the one written, whatever casing either side uses.
     */
    private static Map<String, String> withoutNamesOf(Map<String, String> stageHeaders,
            Map<String, String> outcomeHeaders) {
        if (outcomeHeaders.isEmpty()) {
            return stageHeaders;
        }
        Map<String, String> kept = new LinkedHashMap<>();
        stageHeaders.forEach((name, value) -> {
            if (outcomeHeaders.keySet().stream().noneMatch(name::equalsIgnoreCase)) {
                kept.put(name, value);
            }
        });
        return kept;
    }

    /**
     * @return {@code true} for a callback outcome answering an error status without a redirect
     */
    private static boolean isFailedCallback(ReservedEndpoint kind, BffRuntime.ReservedHttpResponse response) {
        return kind == ReservedEndpoint.CALLBACK && response.status() >= FIRST_ERROR_STATUS
                && response.locationOptional().isEmpty();
    }

    /**
     * @return {@code true} for the {@code 400} of a refused back-channel logout: an absent
     *         {@code logout_token} or a token the receiver rejected. The {@code 404} of the capability
     *         gate is not one — no token was read there
     */
    private static boolean isRefusedBackchannelLogout(ReservedEndpoint kind,
            BffRuntime.ReservedHttpResponse response) {
        return kind == ReservedEndpoint.BACKCHANNEL_LOGOUT && response.status() == BAD_REQUEST;
    }

    /**
     * @return {@code true} for the {@code 404} the client JWKS endpoint yields in its withheld form.
     *         The publishing form answers {@code 200} or {@code 405} only, so the status identifies
     *         the form
     */
    private static boolean isWithheldClientJwks(ReservedEndpoint kind, BffRuntime.ReservedHttpResponse response) {
        return kind == ReservedEndpoint.CLIENT_JWKS && response.status() == NOT_FOUND;
    }

    /**
     * Reads the first <em>decoded</em> value of a reserved-path query parameter ({@code claims},
     * {@code returnUrl}, {@code scope}, {@code acr_values}, {@code max_age}, {@code state}) from the
     * transport. The pipeline query carries the raw,
     * still-encoded pair sequence (ADR-0047), which is the wrong form for these consumers: they compare or
     * redirect on the value's meaning, so they read Vert.x's decoded view instead.
     * <p>
     * {@code returnUrl} is read one way for every kind, so the login-initiation and the step-up
     * endpoints receive the identical decoded target; each same-origin-validates it before it can
     * become a redirect location, and the raw pair has already passed the stage-1 checks, which run
     * before any reserved path is matched (ADR-0019).
     */
    private static @Nullable String firstQueryParam(RoutingContext ctx, String name) {
        return ctx.request().getParam(name);
    }
}
