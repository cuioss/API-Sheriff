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
package de.cuioss.sheriff.gateway.edge.terminal;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The precedence between the headers a stage authored for the gateway and the governed headers of an
 * asset source (QR-031), decided in one place: {@link TerminalDispatch#assetResponseHeaders}.
 */
@DisplayName("TerminalDispatch — which header of an asset answer wins")
class TerminalDispatchAssetHeadersTest {

    @Test
    @DisplayName("Should let the gateway-authored header win over the source's, whatever its letter case")
    void shouldLetTheGatewayHeaderWin() {
        Map<String, String> merged = TerminalDispatch.assetResponseHeaders(
                Map.of("Content-Security-Policy", "default-src 'self'", "X-Frame-Options", "DENY"),
                Map.of("content-security-policy", "default-src *", "x-frame-options", "ALLOWALL"));

        assertAll(
                () -> assertEquals("default-src 'self'", merged.get("Content-Security-Policy")),
                () -> assertEquals("DENY", merged.get("X-Frame-Options")),
                () -> assertEquals(2, merged.size(), "one line per name, not one per spelling"));
    }

    @Test
    @DisplayName("Should keep the envelope's Content-Type, nosniff and no-store against a stage header")
    void shouldKeepWhatTheEnvelopeDecides() {
        Map<String, String> merged = TerminalDispatch.assetResponseHeaders(
                Map.of("Content-Type", "text/html", "X-Content-Type-Options", "off", "Cache-Control", "public"),
                Map.of("Content-Type", "text/css; charset=utf-8", "X-Content-Type-Options", "nosniff",
                        "Cache-Control", "no-store"));

        assertAll(
                () -> assertEquals("text/css; charset=utf-8", merged.get("Content-Type")),
                () -> assertEquals("nosniff", merged.get("X-Content-Type-Options")),
                () -> assertEquals("no-store", merged.get("Cache-Control"),
                        "the no-store of an authenticated asset is never loosened"));
    }

    @Test
    @DisplayName("Should let a stage Cache-Control replace a source value that is not no-store")
    void shouldReplaceACacheableSourceValue() {
        Map<String, String> merged = TerminalDispatch.assetResponseHeaders(
                Map.of("Cache-Control", "no-cache"), Map.of("Cache-Control", "public, max-age=600"));

        assertEquals("no-cache", merged.get("Cache-Control"));
    }

    @Test
    @DisplayName("Should merge Vary instead of replacing it")
    void shouldMergeVary() {
        Map<String, String> merged = TerminalDispatch.assetResponseHeaders(
                Map.of("Vary", "Origin"), Map.of("Vary", "Accept-Encoding"));

        assertEquals("Accept-Encoding, Origin", merged.get("Vary"));
    }

    @Test
    @DisplayName("Should carry a header only one side names")
    void shouldCarryWhatOnlyOneSideNames() {
        Map<String, String> merged = TerminalDispatch.assetResponseHeaders(
                Map.of("Strict-Transport-Security", "max-age=1"), Map.of("ETag", "\"v1\""));

        assertEquals(Map.of("Strict-Transport-Security", "max-age=1", "ETag", "\"v1\""), Map.copyOf(merged));
    }
}
