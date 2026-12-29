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
package de.cuioss.sheriff.gateway.asset;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.Map;

import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.test.generator.Generators;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The storage directives of an asset the envelope governs (QR-032): an authenticated asset is forced
 * to {@code Cache-Control: no-store}, and no field a cache obeys beside or in place of
 * {@code Cache-Control} may stay next to it.
 */
@DisplayName("AssetResponseEnvelope — storage directives of an authenticated asset")
class AssetEnvelopeStorageDirectivesTest {

    private static final String FILENAME = "report.txt";

    private static Map<String, String> governed(AccessLevel access, Map<String, String> sourceHeaders) {
        return AssetResponseEnvelope.governedHeaders(FILENAME, access, sourceHeaders, Map.of(), false);
    }

    private static boolean carries(Map<String, String> headers, String name) {
        return headers.keySet().stream().anyMatch(name::equalsIgnoreCase);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "CDN-Cache-Control", "cdn-cache-control", "Cloudflare-CDN-Cache-Control", "Surrogate-Control",
            "Edge-Control", "Expires", "X-Accel-Expires", "Age"})
    @DisplayName("an authenticated asset keeps no field a cache obeys beside Cache-Control")
    void authenticatedAssetKeepsNoStorageDirective(String name) {
        // Arrange — the origin asks every cache it can address to store the protected asset
        Map<String, String> source = new LinkedHashMap<>();
        source.put(name, "max-age=600");
        source.put("Cache-Control", "public, max-age=600");

        // Act
        Map<String, String> governed = governed(AccessLevel.AUTHENTICATED, source);

        // Assert
        assertAll("the governed headers of a protected asset",
                () -> assertFalse(carries(governed, name),
                        () -> name + " would let a cache it targets store the asset despite no-store: " + governed),
                () -> assertEquals(AssetResponseEnvelope.NO_STORE, governed.get(AssetResponseEnvelope.CACHE_CONTROL)));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"CDN-Cache-Control", "Surrogate-Control", "Expires"})
    @DisplayName("control: a public asset keeps the storage directives its origin sent")
    void publicAssetKeepsItsStorageDirectives(String name) {
        // Arrange
        String value = "max-age=" + Generators.integers(1, 9_999).next();

        // Act
        Map<String, String> governed = governed(AccessLevel.PUBLIC, Map.of(name, value));

        // Assert
        assertEquals(value, governed.get(name), "a public asset is the origin's to make cacheable");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "Service-Worker-Allowed", "service-worker-allowed", "Clear-Site-Data", "NEL", "Report-To",
            "Reporting-Endpoints", "Alt-Svc", "X-Accel-Redirect", "X-Sendfile"})
    @DisplayName("no asset keeps a field by which its source would bind the whole origin")
    void assetKeepsNoOriginWideStatement(String name) {
        // Arrange
        Map<String, String> source = Map.of(name, "/", "X-Trace", "kept");

        // Act
        Map<String, String> governed = governed(AccessLevel.PUBLIC, source);

        // Assert
        assertAll("the governed headers of a public asset",
                () -> assertFalse(carries(governed, name), () -> name + " speaks for the whole origin: " + governed),
                () -> assertEquals("kept", governed.get("X-Trace"), "control: an ordinary header is kept"));
    }

    @Test
    @DisplayName("control: an authenticated asset keeps a header that is no storage directive")
    void authenticatedAssetKeepsUnrelatedHeaders() {
        // Arrange — a name that merely resembles the targeted family, and plain metadata
        String trace = Generators.letterStrings(8, 16).next();
        Map<String, String> source = Map.of("X-Trace", trace, "ETag", "\"v1\"", "X-Cache-Controller", "yes");

        // Act
        Map<String, String> governed = governed(AccessLevel.AUTHENTICATED, source);

        // Assert
        assertAll("headers that say nothing about storing",
                () -> assertEquals(trace, governed.get("X-Trace")),
                () -> assertEquals("\"v1\"", governed.get("ETag")),
                () -> assertEquals("yes", governed.get("X-Cache-Controller"),
                        "only a name ending in -Cache-Control is a targeted field"));
    }
}
