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

import java.util.Locale;
import java.util.Objects;
import java.util.Set;


import lombok.experimental.UtilityClass;

/**
 * The response headers a cache obeys <em>in place of, or beside,</em> {@code Cache-Control} when it
 * decides whether to store an answer — the names that must leave a response together with the
 * {@code Cache-Control} the gateway replaces by {@code no-store}.
 * <p>
 * A {@code no-store} written into {@code Cache-Control} does not reach every cache. A cache that is
 * the target of an RFC 9213 field ({@code CDN-Cache-Control}, a vendor's own
 * {@code Cloudflare-CDN-Cache-Control}, …) obeys that field and never reads {@code Cache-Control};
 * the two older fields outside that naming, {@code Surrogate-Control} and Akamai's
 * {@code Edge-Control}, and nginx's {@code X-Accel-Expires} work the same way. {@code Expires} and
 * {@code Age} are freshness statements of the source that describe an answer the gateway has decided
 * is not to be stored at all. So wherever the gateway forces {@code no-store} over what a source
 * proposed, every member named here is removed as well.
 * <p>
 * The asset paths read the set: the envelope of an authenticated asset
 * ({@code asset.AssetResponseEnvelope}) and an asset answer of an error status
 * ({@code edge.terminal.TerminalDispatch}). So does the relay of a proxied response the gateway adds a
 * cookie to ({@code edge.relay.ResponseStage}), over HTTP and gRPC. The failed relay's head shares the RFC 9213 suffix and
 * builds its removal list from {@link #NAMED}, adding the validators it must drop.
 * <p>
 * Stateless and thread-safe.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@UtilityClass
public class StorageDirectiveHeaders {

    /** The name suffix of every RFC 9213 targeted cache-control field, matched case-insensitively. */
    public static final String TARGETED_CACHE_CONTROL_SUFFIX = "-Cache-Control";

    /**
     * The freshness and cache-targeted fields outside the RFC 9213 naming, all lower case:
     * {@code Expires}, {@code Age}, nginx's {@code X-Accel-Expires}, {@code Surrogate-Control} and
     * Akamai's {@code Edge-Control}.
     */
    public static final Set<String> NAMED = Set.of("expires", "age", "x-accel-expires", "surrogate-control",
            "edge-control");

    /**
     * @param name a response header name
     * @return whether the name is an RFC 9213 targeted cache-control field — any name ending in
     *         {@value #TARGETED_CACHE_CONTROL_SUFFIX} with at least one character before it, in any
     *         letter case; plain {@code Cache-Control} is not one
     */
    public static boolean isTargetedCacheControl(String name) {
        Objects.requireNonNull(name, "name");
        int suffixStart = name.length() - TARGETED_CACHE_CONTROL_SUFFIX.length();
        return suffixStart > 0 && name.regionMatches(true, suffixStart, TARGETED_CACHE_CONTROL_SUFFIX, 0,
                TARGETED_CACHE_CONTROL_SUFFIX.length());
    }

    /**
     * @param name a response header name
     * @return whether a cache may obey the header beside or in place of {@code Cache-Control}: a
     *         {@link #NAMED} member or an {@linkplain #isTargetedCacheControl RFC 9213 targeted field},
     *         in any letter case
     */
    public static boolean defeatsNoStore(String name) {
        Objects.requireNonNull(name, "name");
        return NAMED.contains(name.toLowerCase(Locale.ROOT)) || isTargetedCacheControl(name);
    }
}
