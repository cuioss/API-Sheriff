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

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;


import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import org.jspecify.annotations.Nullable;

/**
 * The exact-match registry of the gateway's reserved OIDC endpoints (D2).
 * <p>
 * The BFF variants carve up to eight gateway-owned paths out of the proxy route table — the
 * {@code oidc.redirect_uri} callback, the RP-initiated {@code oidc.logout.path}, its
 * {@code post_logout_redirect_uri} return leg, the {@code oidc.logout.backchannel_path}
 * receiver, the {@code oidc.user_info.path} session/user-info fold (D11), the
 * {@code oidc.login.path} login-initiation fold (D12), the {@code oidc.step_up.path}
 * session-widening entry point, and the {@code oidc.client_authentication.jwks_path} client JWKS
 * endpoint. Each is matched <strong>exactly</strong> (never by prefix). Six of the eight are
 * matched <strong>only on the OIDC host</strong> (the host of {@code oidc.redirect_uri}); the other
 * two — the back-channel logout receiver and the client JWKS endpoint — are matched on
 * <strong>every</strong> host, for the reason {@link #match(String, String)} documents. The gateway
 * edge consults this registry <em>before</em> the route table, so a proxy route such as
 * {@code path_prefix: /bff} can never swallow the exact {@code /bff/callback}: the reserved path
 * is resolved here first and the prefix route never sees it.
 * <p>
 * <strong>A reserved path is an exact-match carve-out, not an anchor.</strong> It claims one path on
 * the OIDC host (on every host for the back-channel logout and client JWKS paths — see
 * {@link #match(String, String)}) and nothing beneath it: no namespace, no prefix, no anchor-level auth floor or
 * security filter. The {@code /bff/*} spelling the samples use is a naming convention that nothing
 * validates — every reserved path is operator-configurable, and a sibling path such as
 * {@code /bff/other} that no key names is not reserved and is routed by the route table like any
 * other request.
 * <p>
 * The client JWKS path is the one reserved path that needs no declaration: an {@code oidc} block
 * with a {@code redirect_uri} that names none reserves the default path. It is reserved in both
 * client-authentication modes — the registry does not read the mode; what the endpoint answers in
 * each mode is {@link ClientJwksEndpoint}'s concern.
 * <p>
 * The registry is built once at boot from the frozen {@link OidcConfig}. When no {@code oidc}
 * block (or no {@code redirect_uri}) is configured the registry is {@linkplain #isEmpty() empty}
 * and {@link #match(String, String)} never matches — the pure-proxy gateway is unchanged. The
 * type is framework-agnostic (raw host/path strings only, no JAX-RS/Vert.x coupling), so it is
 * unit-testable without a container.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class ReservedPathRegistry {

    /**
     * The kind of reserved gateway endpoint an exact host+path match resolves to. The runtime
     * handler for each kind is wired by the session runtime; this registry only classifies the
     * carve-out.
     */
    public enum ReservedEndpoint {

        /** The {@code oidc.redirect_uri} OIDC auth-code callback. */
        CALLBACK,

        /** The RP-initiated {@code oidc.logout.path}. */
        LOGOUT,

        /** The {@code post_logout_redirect_uri} return leg of RP-initiated logout. */
        LOGOUT_RETURN,

        /** The {@code oidc.logout.backchannel_path} back-channel logout receiver. */
        BACKCHANNEL_LOGOUT,

        /** The {@code oidc.user_info.path} session/user-info fold endpoint (D11). */
        USER_INFO,

        /** The {@code oidc.login.path} login-initiation fold endpoint (D12). */
        LOGIN,

        /**
         * The {@code oidc.step_up.path} session-widening entry point — the target of a session route's
         * {@code step_up_url}.
         */
        STEP_UP,

        /**
         * The {@code oidc.client_authentication.jwks_path} client JWKS endpoint, at which the
         * identity provider fetches the gateway's client-authentication public key.
         */
        CLIENT_JWKS
    }

    /**
     * The kinds an identity provider dials server-to-server, and which are therefore matched on
     * every host rather than on the OIDC host only — see {@link #match(String, String)}.
     */
    private static final Set<ReservedEndpoint> MATCHED_ON_EVERY_HOST =
            Set.of(ReservedEndpoint.BACKCHANNEL_LOGOUT, ReservedEndpoint.CLIENT_JWKS);

    private final @Nullable String oidcHost;
    private final Map<String, ReservedEndpoint> endpointsByPath;

    private ReservedPathRegistry(@Nullable String oidcHost, Map<String, ReservedEndpoint> endpointsByPath) {
        this.oidcHost = oidcHost;
        this.endpointsByPath = Map.copyOf(endpointsByPath);
    }

    /**
     * Builds the registry from the global {@code oidc} block. The OIDC host and the callback path
     * are derived from {@code oidc.redirect_uri}; without a {@code redirect_uri} there is no OIDC
     * host to bind reserved paths to, so the registry is empty.
     *
     * @param config the global OIDC configuration, {@code null} when the gateway serves no BFF variant
     * @return the reserved-path registry — {@linkplain #isEmpty() empty} when no OIDC callback is configured
     */
    public static ReservedPathRegistry from(@Nullable OidcConfig config) {
        if (config == null) {
            return new ReservedPathRegistry(null, Map.of());
        }
        String host = redirectUri(config).map(URI::getHost).orElse(null);
        if (host == null) {
            return new ReservedPathRegistry(null, Map.of());
        }
        return new ReservedPathRegistry(host, pathsOf(config));
    }

    /**
     * Derives the configured reserved OIDC path set <strong>host-independently</strong>: every path
     * the {@code oidc} block reserves, through the same normalisation {@link #from(OidcConfig)}
     * registers them with. The boot-time configuration validator uses it to refuse another
     * gateway-owned exact path — the application portal's {@code portal.path} — that would collide
     * with a reserved OIDC path; comparing without the host is deliberate, because such a path
     * matches on any host and would therefore shadow, or be shadowed by, the OIDC carve-out.
     * <p>
     * Wherever {@link #from(OidcConfig)} yields a non-empty registry, every returned path
     * {@linkplain #match(String, String) matches} it on the OIDC host.
     *
     * @param config the global OIDC configuration, {@code null} when the gateway serves no BFF variant
     * @return the reserved paths in declaration order, empty without an {@code oidc} block
     */
    public static Set<String> reservedPaths(@Nullable OidcConfig config) {
        if (config == null) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(pathsOf(config).keySet()));
    }

    /**
     * Resolves, <strong>host-independently</strong>, the kind a path is reserved as — through the same
     * derivation {@link #from(OidcConfig)} registers the paths with. Where two keys of the
     * {@code oidc} block name the same path, the kind returned is the one that derivation keeps: the
     * first registration.
     * <p>
     * The boot-time configuration validator uses it to detect that the client JWKS path is already
     * claimed by another reserved endpoint: the JWKS path is registered last, so it resolves to
     * {@link ReservedEndpoint#CLIENT_JWKS} exactly when no other key names the same path.
     *
     * @param config the global OIDC configuration, {@code null} when the gateway serves no BFF variant
     * @param path   the path to resolve
     * @return the kind {@code path} is reserved as, empty when the {@code oidc} block does not
     *         reserve it
     */
    public static Optional<ReservedEndpoint> reservedKind(@Nullable OidcConfig config, String path) {
        if (config == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(pathsOf(config).get(path));
    }

    /**
     * Resolves, <strong>host-independently</strong>, the path one reserved endpoint's key derives to —
     * the path the registry registers that endpoint under, before a path another key already claimed
     * is dropped. It is the one derivation {@link #from(OidcConfig)} registers every path with: the
     * callback path is the path component of {@code oidc.redirect_uri}, the client JWKS path is
     * {@link OidcConfig#effectiveClientJwksPath()}, and every other key contributes the absolute path
     * component of its value.
     * <p>
     * The boot-time configuration validator uses it to hold every reserved path to the canonical form
     * and to refuse two keys whose paths coincide, judging exactly what the runtime would register.
     *
     * @param config   the global OIDC configuration
     * @param endpoint the reserved endpoint whose key is read
     * @return the path the key derives to, empty when the key is omitted or its value is blank,
     *         relative or unparseable and therefore registers nothing
     */
    public static Optional<String> registeredPath(OidcConfig config, ReservedEndpoint endpoint) {
        return derivedPath(config, endpoint, URI::getPath);
    }

    /**
     * Resolves, <strong>host-independently</strong>, the path one reserved endpoint's key names as a
     * browser sends it — the <em>raw</em>, still percent-encoded path. It is the same derivation as
     * {@link #registeredPath(OidcConfig, ReservedEndpoint)}, differing in one respect only: the path
     * component of a full URI ({@code oidc.redirect_uri}, a full-URI
     * {@code oidc.logout.post_logout_redirect_uri}) is taken undecoded ({@link URI#getRawPath()})
     * instead of decoded ({@link URI#getPath()}). A bare absolute path is taken verbatim by both.
     * <p>
     * The two differ exactly when the URI's path carries a percent sign. The browser then sends the
     * raw spelling, which the edge's canonical-path guard judges before the request reaches this
     * registry, and which it refuses when it carries a percent-encoded {@code /} or {@code \}. The
     * boot-time configuration validator therefore holds the raw path to the canonical form when it
     * carries such a separator, and the decoded one the registry registers otherwise.
     *
     * @param config   the global OIDC configuration
     * @param endpoint the reserved endpoint whose key is read
     * @return the raw path the key names, empty exactly when
     *         {@link #registeredPath(OidcConfig, ReservedEndpoint)} is empty
     */
    public static Optional<String> rawPath(OidcConfig config, ReservedEndpoint endpoint) {
        return derivedPath(config, endpoint, URI::getRawPath);
    }

    /**
     * The one derivation behind {@link #registeredPath} and {@link #rawPath}: every key's
     * {@linkplain #toPath(String, Function) absolute path component}, the path of a full URI read
     * through {@code component}.
     */
    private static Optional<String> derivedPath(OidcConfig config, ReservedEndpoint endpoint,
            Function<URI, @Nullable String> component) {
        return switch (endpoint) {
            case CALLBACK -> redirectUri(config).map(component).filter(ReservedPathRegistry::isAbsolutePath);
            case LOGOUT -> pathOf(config.logout(), OidcConfig.Logout::path, component);
            case LOGOUT_RETURN -> pathOf(config.logout(), OidcConfig.Logout::postLogoutRedirectUri, component);
            case BACKCHANNEL_LOGOUT -> pathOf(config.logout(), OidcConfig.Logout::backchannelPath, component);
            case USER_INFO -> pathOf(config.userInfo(), OidcConfig.UserInfo::path, component);
            case LOGIN -> pathOf(config.login(), OidcConfig.Login::path, component);
            case STEP_UP -> pathOf(config.stepUp(), OidcConfig.StepUp::path, component);
            case CLIENT_JWKS -> toPath(config.effectiveClientJwksPath(), component);
        };
    }

    /**
     * The single derivation of the reserved path map shared by {@link #from(OidcConfig)},
     * {@link #reservedPaths(OidcConfig)} and {@link #reservedKind(OidcConfig, String)}: every
     * endpoint's {@linkplain #registeredPath(OidcConfig, ReservedEndpoint) registered path} in
     * {@link ReservedEndpoint} declaration order — the callback path of {@code redirect_uri} first,
     * then the logout, logout-return, back-channel, user-info, login and step-up paths, and last the
     * effective client JWKS path — keeping the first registration for a path. The client JWKS path is
     * registered last, so it resolves to {@link ReservedEndpoint#CLIENT_JWKS} exactly when no other
     * key names the same path.
     */
    private static Map<String, ReservedEndpoint> pathsOf(OidcConfig config) {
        Map<String, ReservedEndpoint> paths = new LinkedHashMap<>();
        for (ReservedEndpoint endpoint : ReservedEndpoint.values()) {
            registeredPath(config, endpoint).ifPresent(path -> paths.putIfAbsent(path, endpoint));
        }
        return paths;
    }

    private static Optional<URI> redirectUri(OidcConfig config) {
        String redirectUri = config.redirectUri();
        return redirectUri == null ? Optional.empty() : parseUri(redirectUri);
    }

    /**
     * The {@linkplain #toPath(String, Function) absolute path component} of the value one key of a
     * sub-block holds; an absent block, an omitted key and a blank, relative or unparseable value all
     * contribute nothing.
     */
    private static <T> Optional<String> pathOf(@Nullable T block, Function<T, @Nullable String> key,
            Function<URI, @Nullable String> component) {
        if (block == null) {
            return Optional.empty();
        }
        String value = key.apply(block);
        return value == null ? Optional.empty() : toPath(value, component);
    }

    /**
     * Resolves the reserved endpoint for a request, matching the path <strong>exactly</strong>. A
     * prefix that merely contains a reserved path (e.g. {@code /bff} against the reserved
     * {@code /bff/callback}) never matches — that is precisely the carve-out this registry
     * guarantees.
     * <p>
     * <strong>The six browser-facing endpoints additionally require the request host to be the OIDC
     * host</strong> (the host of {@code oidc.redirect_uri}). That is right for all six, because each
     * of them is reached by a <em>browser</em> at the origin the gateway published to it: the callback,
     * the login initiation, the step-up widening, the RP-initiated logout and its return leg, and the
     * user-info fold are all navigations or fetches from the session's own origin, so a request for one
     * of those paths
     * arriving on a different virtual host is not the browser and must fall through to the proxy route
     * table.
     * <p>
     * <strong>{@link ReservedEndpoint#BACKCHANNEL_LOGOUT} and {@link ReservedEndpoint#CLIENT_JWKS} are
     * matched on every host, and that asymmetry is the contract rather than a relaxation of
     * it.</strong> They are the two reserved endpoints no browser needs to reach: the identity provider
     * dials both server-to-server, at whatever address the relying party registered — its
     * {@code backchannel_logout_uri} for the one, its client key-set URL for the other — and that
     * address is routinely an internal one, a container or service name on the network the two share,
     * while the OIDC host is the public name the browser uses. Requiring the two to coincide makes both
     * silently unreachable in exactly those deployments. The back-channel {@code POST} is delivered,
     * answered {@code 404} by the proxy route table because no route claims the reserved path, and the
     * session it was meant to destroy survives with no diagnostic on either side. The key-set
     * {@code GET} is answered {@code 404} the same way, the identity provider cannot verify the client
     * assertion, and every login fails. Host-gating the browser endpoints and not these two is
     * therefore the faithful rule, not an exception to it.
     * <p>
     * Widening the host for these two paths costs no authorization. The back-channel receiver rejects
     * anything that is not a JWKS-signature-verified logout token carrying the expected
     * {@code iss}/{@code aud}, so reaching it on a second host confers nothing a caller could not
     * already attempt on the first. The client JWKS endpoint publishes a public key and reads no input,
     * so there is nothing a second host could add to what it discloses. What the widening does cost is
     * the ability to proxy either configured path on another virtual host — the same price ADR-0018
     * already records for the reserved paths on the OIDC host, now paid on all of them for these two
     * paths.
     *
     * @param host the request host authority (without port), may be {@code null}
     * @param path the single canonical request path, may be {@code null} before canonicalization
     * @return the reserved endpoint when the path matches exactly and the host requirement for that
     *         endpoint is met; empty otherwise
     */
    public Optional<ReservedEndpoint> match(@Nullable String host, @Nullable String path) {
        if (path == null) {
            return Optional.empty();
        }
        ReservedEndpoint endpoint = endpointsByPath.get(path);
        if (endpoint == null) {
            return Optional.empty();
        }
        if (MATCHED_ON_EVERY_HOST.contains(endpoint)) {
            return Optional.of(endpoint);
        }
        if (host == null || oidcHost == null || !oidcHost.equalsIgnoreCase(host)) {
            return Optional.empty();
        }
        return Optional.of(endpoint);
    }

    /**
     * Convenience predicate over {@link #match(String, String)} for the edge carve-out check.
     *
     * @param host the request host authority (without port), may be {@code null}
     * @param path the single canonical request path, may be {@code null}
     * @return {@code true} when the request targets a reserved gateway endpoint
     */
    public boolean isReserved(@Nullable String host, @Nullable String path) {
        return match(host, path).isPresent();
    }

    /**
     * @return {@code true} when no reserved endpoint is registered (no OIDC callback configured)
     */
    public boolean isEmpty() {
        return endpointsByPath.isEmpty();
    }

    /**
     * Normalizes a configured value to its absolute path component: a full URI ({@code https://…})
     * contributes the path {@code component} reads from it — decoded for the path the registry
     * registers, raw for the path a browser sends — and a bare absolute path ({@code /bff/logout}) is
     * taken verbatim. A blank, relative, or unparseable value contributes nothing.
     * {@code oidc.logout.path} and {@code oidc.logout.backchannel_path} are held to the path form before
     * they reach this method (see {@code ReservedPathRules#validateCallbackAndLogoutPaths}), so a full URI
     * there is refused at startup and never normalized here; the URI-valued keys ({@code redirect_uri},
     * {@code post_logout_redirect_uri}) are.
     */
    private static Optional<String> toPath(String value, Function<URI, @Nullable String> component) {
        if (value.isBlank()) {
            return Optional.empty();
        }
        if (value.contains("://")) {
            return parseUri(value).map(component).filter(ReservedPathRegistry::isAbsolutePath);
        }
        return isAbsolutePath(value) ? Optional.of(value) : Optional.empty();
    }

    private static Optional<URI> parseUri(String value) {
        try {
            return Optional.of(URI.create(value.trim()));
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }

    private static boolean isAbsolutePath(@Nullable String path) {
        return path != null && path.startsWith("/");
    }
}
