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

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;


import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("ResolvedUpstream — the base path is held in its wire form")
class ResolvedUpstreamTest {

    @ParameterizedTest(name = "[{0}] is held as [{1}]")
    @CsvSource(delimiter = '|', value = {
            "                | ''",
            "''              | ''",
            "/               | /",
            "/base           | /base",
            "/base/          | /base/",
            "base            | base",
            "//cdn.example/x | //cdn.example/x",
            "/a;v=1/b+c      | /a;v=1/b+c",
            "/base%20dir     | /base%20dir",
            "/a%2Fb          | /a%2Fb",
            "/base dir       | /base%20dir",
            "/Jürgen         | /J%C3%BCrgen",
            "/100%           | /100%25",
            "/a%20b/c d      | /a%20b/c%20d",
            "/a%2541/ü       | /a%2541/%C3%BC",
            "/a%20b/50%/c d  | /a%2520b/50%25/c%20d",
            "/a?b            | /a%3Fb",
            "/a#b%20c        | /a%23b%20c",
            "/a?b c          | /a%3Fb%20c",
            "/100%/a dir     | /100%25/a%20dir"})
    @DisplayName("an escape is kept, and what cannot stand in a URI path is encoded")
    void holdsTheWireForm(@Nullable String configured, String expected) {
        ResolvedUpstream upstream = new ResolvedUpstream("https", "origin.example", 443, configured);

        assertAll(
                () -> assertEquals(expected, upstream.basePath()),
                () -> assertDoesNotThrow(() -> new URI("https://origin.example/" + upstream.basePath())),
                () -> assertEquals(upstream, new ResolvedUpstream("https", "origin.example", 443, upstream.basePath()),
                        "an already encoded base path is not encoded a second time"));
    }
}
