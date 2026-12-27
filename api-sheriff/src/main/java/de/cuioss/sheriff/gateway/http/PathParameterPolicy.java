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
package de.cuioss.sheriff.gateway.http;

import de.cuioss.http.security.config.SecurityConfiguration;

/**
 * Whether {@link LocationPathReview} admits a path (matrix) parameter — a {@code ;} in a path
 * segment, written literally or as {@code %3B} / {@code %3b} — in a path it reviews.
 * <p>
 * It is the one input of that review that follows the inbound configuration; every other refusal
 * stays on the fixed {@code strict} policy. The reason is consistency with the request path, not a
 * relaxation of the origin guard: a path parameter cannot name another origin, and a gateway that
 * admits {@code /app;jsessionid=1} on a request must be able to send a browser there, while a
 * gateway that answers such a request {@code 400} must not.
 * <ul>
 *   <li>A path a <em>client will request</em> — a configured redirect {@code location}, a portal
 *       entry, the BFF return URL, the mapping of an upstream {@code Location} — is reviewed under
 *       the policy of the <strong>gateway-wide</strong> security profile ({@link #of}), because the
 *       pre-route path check that will judge the request runs under that profile and no other
 *       (ADR-0024).</li>
 *   <li>A path the <em>gateway itself serves</em> — a reserved OIDC path, {@code portal.path} — is
 *       always reviewed under {@link #REFUSE}: it is matched by exact equality, and a hop that
 *       strips path parameters would see another path.</li>
 * </ul>
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public enum PathParameterPolicy {

    /** A {@code ;} in the path is refused, in either spelling. */
    REFUSE,

    /** A {@code ;} in the path is admitted, in either spelling; every other refusal is unchanged. */
    ADMIT;

    /**
     * The policy of the gateway-wide inbound configuration: {@link #ADMIT} exactly when the pre-route
     * path check admits a path parameter, which of the cui-http presets only
     * {@link SecurityConfiguration#lenient()} does.
     *
     * @param gatewayBaseline the gateway-wide resolved cui-http configuration, or the preset it is
     *                        seeded from; never {@code null}
     * @return the policy a path a client will request is reviewed under
     */
    public static PathParameterPolicy of(SecurityConfiguration gatewayBaseline) {
        return gatewayBaseline.allowPathParameters() ? ADMIT : REFUSE;
    }
}
