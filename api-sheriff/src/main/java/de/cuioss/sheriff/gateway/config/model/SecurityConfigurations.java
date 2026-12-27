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

import de.cuioss.http.security.config.SecurityConfiguration;
import de.cuioss.http.security.config.SecurityConfigurationBuilder;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * The single seeding seam for the cui-http {@link SecurityConfiguration}: the one place in this
 * project that enumerates the record's component set when copying a policy.
 * <p>
 * <strong>Why a shared class rather than a private helper.</strong> {@link SecurityConfiguration#builder()}
 * starts from {@code defaults()} — the dropped {@code default} preset — so a caller that overrides one
 * dimension and omits the rest silently reverts every other dimension to that policy. Overriding a
 * single dimension safely therefore requires copying <em>all</em> components first. That copy is
 * needed in two packages: the {@code edge} package resolves a route's declared
 * {@code security_filter} limits and the two pre-route header-value carve-outs, and the
 * {@code pipeline} package derives the matching post-route carve-outs from the route's own policy. A
 * second, hand-written component list is exactly the defect class this seam exists to prevent — an
 * omitted component is invisible at the call site and shows up only as a validator that quietly
 * stopped applying.
 * <p>
 * The class touches the cui-http configuration API only and carries no framework dependency, as
 * the pre-boot rule requires of this package (ADR-0062).
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@UtilityClass
public class SecurityConfigurations {

    /**
     * Returns a {@link SecurityConfigurationBuilder} carrying every component of {@code preset}, so a
     * caller overriding one dimension leaves the other twenty-nine on the preset's values. Copies the
     * record's full component set deliberately: an omitted component would silently fall back to the
     * {@code defaults()} policy the builder starts from.
     *
     * @param preset the policy every component is copied from; never {@code null}
     * @return a builder pre-loaded with {@code preset}'s complete component set
     */
    public static SecurityConfigurationBuilder builderSeededFrom(SecurityConfiguration preset) {
        return SecurityConfiguration.builder()
                .maxPathLength(preset.maxPathLength())
                .allowDoubleEncoding(preset.allowDoubleEncoding())
                .maxParameterNameLength(preset.maxParameterNameLength())
                .maxParameterValueLength(preset.maxParameterValueLength())
                .maxHeaderNameLength(preset.maxHeaderNameLength())
                .maxHeaderValueLength(preset.maxHeaderValueLength())
                .maxCookieNameLength(preset.maxCookieNameLength())
                .maxCookieValueLength(preset.maxCookieValueLength())
                .maxBodySize(preset.maxBodySize())
                .allowNullBytes(preset.allowNullBytes())
                .allowControlCharacters(preset.allowControlCharacters())
                .allowLineBreaksInParameterValues(preset.allowLineBreaksInParameterValues())
                .allowEncodedLineBreaksInHeadersAndCookies(preset.allowEncodedLineBreaksInHeadersAndCookies())
                .allowEncodedPathSeparators(preset.allowEncodedPathSeparators())
                .allowExtendedAscii(preset.allowExtendedAscii())
                .allowPathParameters(preset.allowPathParameters())
                .normalizeUnicode(preset.normalizeUnicode())
                .caseSensitiveComparison(preset.caseSensitiveComparison())
                .failOnSuspiciousPatterns(preset.failOnSuspiciousPatterns())
                .requireSecureCookies(preset.requireSecureCookies())
                .requireHttpOnlyCookies(preset.requireHttpOnlyCookies())
                .maxParameterCount(preset.maxParameterCount())
                .maxHeaderCount(preset.maxHeaderCount())
                .maxCookieCount(preset.maxCookieCount())
                .allowedHeaderNames(preset.allowedHeaderNames())
                .blockedHeaderNames(preset.blockedHeaderNames())
                .allowedContentTypes(preset.allowedContentTypes())
                .blockedContentTypes(preset.blockedContentTypes())
                .blockedPathPatterns(preset.blockedPathPatterns())
                .blockedParameterNames(preset.blockedParameterNames());
    }

    /**
     * Applies the gateway-wide {@code security_defaults.allow_extended_ascii} override to a resolved
     * profile preset.
     * <p>
     * The override is <strong>gateway-wide by necessity</strong>: the pre-route floor validates the
     * path and every header value under the baseline before any route is selected, so a per-route
     * relaxation could never reach those components. It is therefore applied uniformly — to the
     * baseline and to every route's resolved preset — which also keeps a route that declares nothing
     * equal to the baseline, so the post-route re-run stays skipped for it.
     *
     * @param preset             the resolved profile preset; never {@code null}
     * @param allowExtendedAscii the declared override, {@code null} when omitted
     * @return {@code preset} itself when the key is omitted or already matches the preset, otherwise a
     *         copy differing from {@code preset} in {@code allowExtendedAscii} alone
     */
    public static SecurityConfiguration withDeclaredCharacterPolicy(SecurityConfiguration preset,
            @Nullable Boolean allowExtendedAscii) {
        if (allowExtendedAscii == null || allowExtendedAscii == preset.allowExtendedAscii()) {
            return preset;
        }
        return builderSeededFrom(preset).allowExtendedAscii(allowExtendedAscii).build();
    }
}
