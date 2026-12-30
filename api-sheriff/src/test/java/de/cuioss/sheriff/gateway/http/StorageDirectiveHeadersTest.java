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

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("StorageDirectiveHeaders — the fields a cache obeys beside Cache-Control")
class StorageDirectiveHeadersTest {

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "CDN-Cache-Control", "cdn-cache-control", "Cloudflare-CDN-Cache-Control", "X-Cache-Control",
            "Expires", "EXPIRES", "Age", "X-Accel-Expires", "Surrogate-Control", "edge-control"})
    @DisplayName("Should name every field that would defeat a no-store")
    void shouldNameTheDefeatingFields(String name) {
        assertTrue(StorageDirectiveHeaders.defeatsNoStore(name));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "Cache-Control", "-Cache-Control", "ETag", "Last-Modified", "X-Cache-Controller", "Vary", "Pragma"})
    @DisplayName("Should leave every other header alone")
    void shouldLeaveOtherHeadersAlone(String name) {
        assertFalse(StorageDirectiveHeaders.defeatsNoStore(name));
    }

    @Test
    @DisplayName("Should tell a targeted field from plain Cache-Control")
    void shouldTellTargetedFromPlain() {
        assertAll(
                () -> assertTrue(StorageDirectiveHeaders.isTargetedCacheControl("CDN-Cache-Control")),
                () -> assertFalse(StorageDirectiveHeaders.isTargetedCacheControl("Cache-Control"),
                        "plain Cache-Control is the field the gateway rewrites, not one it removes"),
                () -> assertFalse(StorageDirectiveHeaders.isTargetedCacheControl("Expires")));
    }

    @Test
    @DisplayName("Should refuse a null name")
    void shouldRefuseNull() {
        assertAll(
                () -> assertThrows(NullPointerException.class, () -> StorageDirectiveHeaders.defeatsNoStore(null)),
                () -> assertThrows(NullPointerException.class,
                        () -> StorageDirectiveHeaders.isTargetedCacheControl(null)));
    }
}
