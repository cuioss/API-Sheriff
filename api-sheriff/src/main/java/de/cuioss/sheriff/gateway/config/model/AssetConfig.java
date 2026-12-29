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

import java.util.Objects;


import lombok.Builder;
import org.jspecify.annotations.Nullable;

/**
 * The per-route {@code asset} terminal-action block (decision: ADR-0014).
 * <p>
 * An asset action serves static content through the gateway-owned
 * {@code AssetResponseEnvelope} instead of proxying to an upstream. A route
 * resolves to one terminal action: a route that declares an {@code asset} block is an asset
 * route, and upstream settings declared beside it are not used. The {@link Source source} discriminator selects where the bytes come
 * from:
 * <ul>
 *   <li>{@link Source#DIRECTORY} — a local directory / volume mount, served through
 *       path confinement ({@code directory} names the root; no classpath-embedded
 *       resources).</li>
 *   <li>{@link Source#UPSTREAM} — a secondary origin reached by the gateway's dedicated,
 *       SSRF-guarded asset fetch, not the proxy data plane ({@code upstream} names the
 *       topology alias).</li>
 * </ul>
 * The configuration values ({@code directory} / {@code upstream}) are lowercase; the
 * case-insensitive YAML binding maps them onto the {@link Source} constants.
 * <p>
 * A {@link Source#DIRECTORY} source may additionally declare an {@code index} file served for a
 * directory address and a {@code fallback} file served for an unknown extensionless path (the
 * single-page-application shape). Both are single file names; that they appear only on a
 * directory source and name exactly one segment is enforced by the configuration validator.
 *
 * @param source    the source discriminator (mandatory)
 * @param directory the local directory root, present for {@link Source#DIRECTORY}
 * @param upstream  the topology alias of the secondary origin, present for
 *                  {@link Source#UPSTREAM}
 * @param index     the directory index file name, {@code null} when omitted
 * @param fallback  the root-level fallback file name, {@code null} when omitted
 * @author API Sheriff Team
 * @since 1.0
 */
// cui-rewrite:disable AnnotationNewlineFormat
@Builder
public record AssetConfig(
Source source,
@Nullable String directory,
@Nullable String upstream,
@Nullable String index,
@Nullable String fallback) {

    /**
     * The asset content source (decision: ADR-0014).
     */
    public enum Source {

        /** A local directory / volume mount. */
        DIRECTORY,
        /** A secondary origin reached by the dedicated, SSRF-guarded asset fetch. */
        UPSTREAM
    }

    /**
     * Canonical constructor requiring {@code source}.
     */
    public AssetConfig {
        Objects.requireNonNull(source, "source");
    }
}
