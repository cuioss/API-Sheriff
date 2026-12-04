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

import lombok.Builder;
import org.jspecify.annotations.Nullable;

/**
 * The global {@code access_log} block of {@code gateway.yaml} — the one switch of the per-request
 * access log on the main listener (ADR-0088).
 * <p>
 * The block carries the switch and nothing else. The line the log writes is a fixed, gateway-owned
 * pattern that is deliberately not configurable: method, path without the query string, protocol,
 * status, body bytes, duration and the authentication branch, and never a query string, a header or
 * cookie value or the remote address. An omitted block, like {@code enabled: false}, writes no line.
 * <p>
 * The switch reaches Quarkus through {@code config.NeutralPolicyConfigSource}, which projects it onto
 * {@code quarkus.http.access-log.enabled} together with the fixed pattern before CDI exists, because
 * Quarkus builds its access-log handler from configuration alone.
 *
 * @param enabled {@code true} writes one access-log line per request; {@code false} writes none
 * @author API Sheriff Team
 * @since 1.0
 */
@Builder
public record AccessLogConfig(boolean enabled) {

    /**
     * Answers whether a gateway document switches the access log on.
     *
     * @param accessLog the declared block, {@code null} when the document omits it
     * @return {@code true} only when the block is declared with {@code enabled: true}
     */
    public static boolean switchedOn(@Nullable AccessLogConfig accessLog) {
        return accessLog != null && accessLog.enabled();
    }
}
