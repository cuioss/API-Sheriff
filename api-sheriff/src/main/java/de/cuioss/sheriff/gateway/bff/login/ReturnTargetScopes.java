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

import java.net.URI;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;


import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.http.PathParameterPolicy;
import de.cuioss.sheriff.gateway.routing.Route;
import de.cuioss.sheriff.gateway.routing.RouteMatcher;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import org.jspecify.annotations.Nullable;

/**
 * Resolves the scope set for a return target, from the route the browser will land on.
 * <p>
 * A login started through the login-initiation endpoint has no selected route of its own — the
 * only hint of what the session is for is the post-login {@code returnUrl}. This resolver maps that
 * target onto the boot-built route table: when the same-origin, canonicalized path of the target
 * selects a route whose effective auth is not {@code none}, the target resolves to that route's
 * {@link Route#neededScopes() neededScopes} — the same single derivation the session stage
 * and the bearer check enforce. In every other case it resolves to {@code oidc.scopes}:
 * <ul>
 *   <li>no {@code returnUrl}, a blank one, or one that fails the same-origin check
 *       ({@link PendingAuthorizationRecord#sameOrigin}) — cross-origin, schema-relative, backslash
 *       authority, unparseable, or a path the shared {@code Location} review refuses (an encoded
 *       separator, double encoding, a dot segment in either spelling, or — unless the gateway-wide
 *       security profile is {@code lenient} — a matrix parameter, a {@code ;} written literally or
 *       as {@code %3B}, which the gateway's stage-1 floor would answer {@code 400} as a navigation);</li>
 *   <li>no route matches the path;</li>
 *   <li>the matched route is {@code require: none}.</li>
 * </ul>
 * <p>
 * <strong>Matching.</strong> The target is matched the way stage-2 route selection would match a
 * {@code GET} navigation to it on the gateway host: the routes are walked in the route table's
 * exact-first, then longest-prefix-first order, the first match wins, and the query part of the
 * target never takes part. An interior run of {@code /} is folded to one first, as stage-1
 * normalization folds it on the inbound path, so {@code /app//reports} is matched as
 * {@code /app/reports}. A route declaring {@code match.headers} is skipped, because a header
 * matcher cannot be evaluated for a request that has not happened yet — it is treated as
 * non-matching rather than guessed.
 * <p>
 * The resolved set is never an authorization decision. That decision is the session route's own:
 * a session established from a target that resolved to {@code oidc.scopes} is compared against the
 * route's {@code neededScopes} when it arrives there — it is not relayed short of one.
 * <p>
 * <strong>Thread safety.</strong> Immutable once built at boot; safe for concurrent use.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class ReturnTargetScopes {

    private static final String ROOT_PATH = "/";

    /** A run of two or more {@code /} — an empty path segment stage-1 normalization drops. */
    private static final Pattern SLASH_RUN = Pattern.compile("/{2,}");

    private final List<Candidate> candidates;
    private final String gatewayOrigin;
    private final PathParameterPolicy pathParameters;
    private final @Nullable String gatewayHost;
    private final Set<String> oidcScopes;

    /**
     * Builds the resolver over the frozen route table.
     *
     * @param routeTable    the boot-built route table, in selection order
     * @param gatewayOrigin the gateway's own origin (the {@code redirect_uri} origin) — both the
     *                      same-origin reference and the host a target is matched on
     * @param pathParameters whether the gateway-wide security profile admits a matrix parameter
     *                      ({@code ;}) in a request path, and so in a return target
     * @param oidcScopes    the configured {@code oidc.scopes}
     */
    public ReturnTargetScopes(RouteTable routeTable, String gatewayOrigin, PathParameterPolicy pathParameters,
            Collection<String> oidcScopes) {
        Objects.requireNonNull(routeTable, "routeTable");
        this.gatewayOrigin = Objects.requireNonNull(gatewayOrigin, "gatewayOrigin");
        this.pathParameters = Objects.requireNonNull(pathParameters, "pathParameters");
        this.gatewayHost = URI.create(gatewayOrigin).getHost();
        this.oidcScopes = Set.copyOf(Objects.requireNonNull(oidcScopes, "oidcScopes"));
        this.candidates = routeTable.routes().stream().map(Candidate::from).toList();
    }

    /**
     * Resolves the scope set for the return target {@code returnUrl}.
     *
     * @param returnUrl the return target the browser asked for, may be absent
     * @return the matched authenticated route's {@code neededScopes}, or {@code oidc.scopes} in
     *         every other case; never {@code null}
     */
    public Set<String> resolve(@Nullable String returnUrl) {
        if (!PendingAuthorizationRecord.sameOrigin(returnUrl, gatewayOrigin, pathParameters)) {
            return oidcScopes;
        }
        return canonicalPath(Objects.requireNonNull(returnUrl, "returnUrl"))
                .flatMap(this::select)
                .filter(candidate -> candidate.require() != Require.NONE)
                .map(Candidate::neededScopes)
                .orElse(oidcScopes);
    }

    private Optional<Candidate> select(String path) {
        return candidates.stream()
                .filter(candidate -> candidate.matcher().matchHeaderNames().isEmpty())
                .filter(candidate -> candidate.matcher().matches(path, HttpMethod.GET, gatewayHost, Map.of()))
                .findFirst();
    }

    /**
     * The decoded path of an already same-origin-validated target, the query and fragment discarded,
     * with every run of {@code /} folded to a single {@code /}. Empty when the target does not parse.
     * A matrix parameter is not judged here: {@code sameOrigin} has refused it in either spelling
     * unless the gateway-wide profile admits it, and where it does, the decoded path carries the
     * {@code ;} live and is matched as written, exactly as stage-2 selection matches the request.
     * <p>
     * {@link PendingAuthorizationRecord#sameOrigin} has already refused every encoded separator and
     * every dot segment, in either spelling, through the shared {@code Location} review — but it
     * refuses only a <em>leading</em> {@code //}, so an interior empty segment ({@code /app//reports})
     * reaches this method. Stage-1 normalization drops such empty segments before route selection, so
     * folding them here is the one remaining step that makes the result the path stage-2 selection
     * would see.
     */
    private static Optional<String> canonicalPath(String returnUrl) {
        URI target;
        try {
            target = URI.create(returnUrl);
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
        String rawPath = target.getRawPath();
        if (rawPath == null || rawPath.isEmpty()) {
            return Optional.of(ROOT_PATH);
        }
        return Optional.of(SLASH_RUN.matcher(target.getPath()).replaceAll(ROOT_PATH));
    }

    /**
     * One route reduced to what resolution reads: its compiled matcher, its effective
     * {@code require}, and its materialized {@code neededScopes}.
     */
    private record Candidate(RouteMatcher matcher, Require require, Set<String> neededScopes) {

        static Candidate from(Route route) {
            return new Candidate(route.matcher(), route.effectiveAuth().require(), route.neededScopes());
        }
    }
}
