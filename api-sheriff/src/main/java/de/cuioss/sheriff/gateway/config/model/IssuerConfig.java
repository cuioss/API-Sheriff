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
package de.cuioss.sheriff.gateway.config.model;

import java.util.List;
import java.util.Objects;


import lombok.Builder;
import org.jspecify.annotations.Nullable;

/**
 * A single {@code token_validation.issuers[]} entry.
 *
 * @param name     the unique issuer label used in logs and metrics (mandatory)
 * @param issuer   the expected {@code iss} claim (mandatory)
 * @param audience the expected {@code aud} claim, {@code null} when omitted
 * @param jwks     the key material for signature verification, {@code null} when omitted
 * @author API Sheriff Team
 * @since 1.0
 */
// cui-rewrite:disable AnnotationNewlineFormat
@Builder
public record IssuerConfig(String name, String issuer, @Nullable String audience, @Nullable Jwks jwks) {

    /**
     * Canonical constructor requiring the mandatory fields.
     */
    public IssuerConfig {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(issuer, "issuer");
    }

    /**
     * Key material for signature verification.
     * <p>
     * The admitted range quoted for each refresh key below is rendered from the bound boot validation
     * enforces — {@link de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules.JwksRefreshKey},
     * applied by
     * {@link de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#validateJwksRefresh} —
     * rather than restated here, so the documented range cannot drift from the enforced one.
     *
     * @param source            the key source ({@code http} / {@code file}), mandatory
     * @param url                the JWKS URL (for {@code source: http}), {@code null} otherwise
     * @param file               the JWKS file path (for {@code source: file}), {@code null}
     *                           otherwise
     * @param allowedEgressHosts the SSRF egress allowlist for {@code source: http}, empty
     *                           when omitted. token-sheriff's {@code EgressPolicy.secureDefault()}
     *                           refuses a JWKS URL resolving to a loopback, link-local,
     *                           site-local, any-local, multicast, or unique-local address,
     *                           except for the hosts this allowance exempts (threat model
     *                           GW-05 / BFF-07). An empty list means: derive the single host of
     *                           {@code jwks.url} and exempt that host. A non-empty list is
     *                           authoritative and host-exact: each entry exempts exactly one
     *                           host, the {@code jwks.url} host is never added to it, and
     *                           there is no wildcard form.
     * @param tlsProfile         the name of the logical trust profile the JWKS client uses
     *                           to verify the IdP's server certificate, {@code null} when omitted.
     *                           This is a name in API Sheriff's own vocabulary, deliberately
     *                           carrying no trust material and no runtime detail: the
     *                           deployment binds the name to concrete trust anchors, and one
     *                           mapping component resolves it. Omitted means the JWKS client
     *                           uses the JVM's default trust store, which is correct for a
     *                           public-CA IdP. Name a profile when the IdP presents a
     *                           certificate from an internal or corporate CA.
     * @param refreshIntervalSeconds
     *                           the interval, in seconds, at which the JWKS client re-fetches
     *                           the key set in the background ({@code source: http} only),
     *                           {@code null} when omitted. Omitted keeps the token library's
     *                           default of 600 seconds. Admitted range:
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#REFRESH_INTERVAL_MIN_SECONDS}
     *                           to
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#REFRESH_INTERVAL_MAX_SECONDS}.
     *                           Declared on a {@code source: file} issuer it is refused at boot,
     *                           because a file source has no refresh.
     * @param keyRotationGracePeriodSeconds
     *                           how long, in seconds, a key set replaced by a rotation keeps
     *                           verifying tokens signed with its keys ({@code source: http} only),
     *                           {@code null} when omitted. Omitted keeps the token library's
     *                           default of 300 seconds. Admitted range:
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#KEY_ROTATION_GRACE_PERIOD_MIN_SECONDS}
     *                           to
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#KEY_ROTATION_GRACE_PERIOD_MAX_SECONDS},
     *                           where the lower bound retires the replaced keys at once. Declared on
     *                           a {@code source: file} issuer it is refused at boot.
     * @param unknownKidRefreshWindowSeconds
     *                           the per-issuer window, in seconds, within which a token naming an
     *                           unknown key id triggers at most one JWKS fetch
     *                           ({@code source: http} only), {@code null} when omitted. Omitted
     *                           resolves to 30 seconds. Admitted range:
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#UNKNOWN_KID_REFRESH_WINDOW_MIN_SECONDS}
     *                           to
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#UNKNOWN_KID_REFRESH_WINDOW_MAX_SECONDS}.
     *                           Declared on a {@code source: file} issuer it is refused at boot.
     * @param maxStalenessSeconds
     *                           the opt-in bound, in seconds, on how long the issuer's loaded key
     *                           set stays usable while every background refresh fails
     *                           ({@code source: http} only), {@code null} when omitted. Omitted
     *                           switches the bound off: the token library's default, which keeps
     *                           serving the loaded keys indefinitely while refreshes fail. Admitted
     *                           range:
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#MAX_STALENESS_MIN_SECONDS}
     *                           to
     *                           {@value de.cuioss.sheriff.gateway.config.validation.rule.TokenValidationRules#MAX_STALENESS_MAX_SECONDS}.
     *                           Declared on a {@code source: file} issuer it is refused at boot. Staleness is
     *                           checked once per refresh cycle, after a cycle that installed no keys,
     *                           so the issuer degrades at the first failed cycle after the bound has
     *                           passed; a bound below the effective refresh interval therefore behaves
     *                           like one equal to it, and fails closed sooner without weakening
     *                           validation. A bound of at least three refresh intervals is
     *                           recommended, so a single failed refresh does not degrade the issuer.
     *                           The trade-off is availability: a degraded issuer keeps its keys but is
     *                           rejected fail-closed and counts as not loaded for readiness, which in
     *                           a single-issuer deployment takes the gateway out of rotation exactly
     *                           when no issuer can validate; the next refresh that installs usable
     *                           keys re-admits it.
     * @author API Sheriff Team
     * @since 1.0
     */
    // cui-rewrite:disable AnnotationNewlineFormat
    @Builder
    public record Jwks(
    String source,
    @Nullable String url,
    @Nullable String file,
    List<String> allowedEgressHosts,
    @Nullable String tlsProfile,
    @Nullable Integer refreshIntervalSeconds,
    @Nullable Integer keyRotationGracePeriodSeconds,
    @Nullable Integer unknownKidRefreshWindowSeconds,
    @Nullable Integer maxStalenessSeconds) {

        /**
         * Canonical constructor requiring {@code source} and defensively copying the
         * egress allowlist — an absent list normalizes to {@link List#of()}, which means
         * the single host of {@code jwks.url} is derived as the egress allowance.
         */
        public Jwks {
            Objects.requireNonNull(source, "source");
            allowedEgressHosts = allowedEgressHosts == null ? List.of() : List.copyOf(allowedEgressHosts);
        }
    }
}
