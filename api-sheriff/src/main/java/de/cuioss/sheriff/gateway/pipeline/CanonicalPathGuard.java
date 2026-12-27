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
package de.cuioss.sheriff.gateway.pipeline;

import java.util.Locale;
import java.util.Objects;


import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;

/**
 * D3b GW-01 single-canonical-path guard, run at stage 1.
 * <p>
 * The GW-01 threat is a decoding split: the gateway authorizes one interpretation of a path while
 * the upstream dispatches a different one, letting a request slip past route/verb-gate/auth/whitelist
 * checks. The guard closes the half of it no security profile may open: it rejects <strong>an encoded
 * path separator</strong> ({@code %2f} / {@code %2F}, and the encoded backslash {@code %5c} /
 * {@code %5C}) with a 400 {@link EventType#SECURITY_FILTER_VIOLATION}, under every profile, because
 * the {@code lenient} preset of cui-http admits both. The guard inspects the raw inbound path (before
 * normalization can hide the ambiguity) and additionally asserts that stage 1 recorded exactly one
 * {@link PipelineRequest#canonicalPath() canonical path}, which every later stage then consumes.
 * <p>
 * <strong>A path (matrix) parameter is not judged here.</strong> A {@code ;} in the path, written
 * literally or as {@code %3B} / {@code %3b}, is decided by the cui-http URL-path pipeline that
 * {@link BasicChecksStage} runs directly before this guard, under the gateway-wide security profile:
 * {@code strict} and {@code paranoid} refuse both spellings as {@code MATRIX_PARAMETER_DETECTED},
 * {@code lenient} admits both, as {@code SecurityConfiguration.lenient()} does (ADR-0024). A second
 * test of the raw path here would give the two spellings two answers.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class CanonicalPathGuard {

    private static final String ENCODED_SLASH = "%2f";
    private static final String ENCODED_BACKSLASH = "%5c";

    /**
     * Rejects ambiguous path encodings and asserts the single-canonical-path invariant.
     *
     * @param request the in-flight request context; its canonical path must be set (stage 1)
     * @throws GatewayException with {@link EventType#SECURITY_FILTER_VIOLATION} on an encoded
     *                          separator
     */
    public void process(PipelineRequest request) {
        Objects.requireNonNull(request, "request");
        String rawPath = request.requestPath();
        String lowered = rawPath.toLowerCase(Locale.ROOT);
        if (lowered.contains(ENCODED_SLASH)) {
            throw violation("encoded path separator %2f");
        }
        if (lowered.contains(ENCODED_BACKSLASH)) {
            throw violation("encoded backslash %5c");
        }
        if (request.canonicalPath() == null) {
            throw new IllegalStateException("Canonical path guard requires the canonical path resolved at stage 1");
        }
    }

    private static GatewayException violation(String detail) {
        return new GatewayException(EventType.SECURITY_FILTER_VIOLATION,
                "Non-canonical path rejected: " + detail);
    }
}
