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
package de.cuioss.sheriff.gateway.forward;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;


import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig.HeaderMatcher;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.testsupport.ConfigFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("JudgedHeaders — no value crosses that the gateway did not judge")
class JudgedHeadersTest {

    private static final ResolvedUpstream UPSTREAM = new ResolvedUpstream("https", "origin.example", 443, "");
    private static final List<String> TWO_LINES = List.of("first", "second");

    /** Two routes of one table, of which the second alone matches on a header. */
    private final JudgedHeaders judged = JudgedHeaders.of(List.of(
            ConfigFixtures.route("plain", "/plain").upstream(UPSTREAM).build(),
            ConfigFixtures.route("matching", "/api").match(MatchConfig.builder().pathPrefix("/api")
                    .headers(List.of(new HeaderMatcher("X-Variant", null, "beta"))).build()).upstream(UPSTREAM).build()));

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"X-Variant", "x-variant", "X-VARIANT", "Authorization", "sec-fetch-site",
            "Sec-Fetch-Mode", "Sec-Fetch-Dest"})
    @DisplayName("a judged header crosses as its first line, in any letter case")
    void judgedHeaderCrossesAsItsFirstLine(String name) {
        assertAll(
                () -> assertEquals(List.of("first"), judged.crossing(name, TWO_LINES)),
                () -> assertEquals(List.of(), judged.crossing(name, List.of())),
                () -> assertFalse(judged.isOtherSpelling(name), "the judged name itself stays"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"X-List", "Accept", "X-Variants", "XVariant"})
    @DisplayName("any other header crosses with every line")
    void otherHeaderCrossesWhole(String name) {
        assertAll(
                () -> assertEquals(TWO_LINES, judged.crossing(name, TWO_LINES)),
                () -> assertFalse(judged.isOtherSpelling(name)));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"X_Variant", "x_variant", "Sec_Fetch_Site", "sec-fetch_mode"})
    @DisplayName("another '-'/'_' spelling of a judged name is recognised")
    void otherSpellingIsRecognised(String name) {
        assertTrue(judged.isOtherSpelling(name));
    }

    @Test
    @DisplayName("another spelling of a fetch-metadata name never crosses, even where a route matches on it")
    void otherSpellingOfAFixedNameNeverCrosses() {
        JudgedHeaders matchedSpelling = JudgedHeaders.of(List.of(ConfigFixtures.route("matching", "/api")
                .match(MatchConfig.builder().pathPrefix("/api")
                        .headers(List.of(new HeaderMatcher("Sec_Fetch_Site", null, "cross-site"))).build())
                .upstream(UPSTREAM).build()));

        assertAll(
                () -> assertTrue(matchedSpelling.isOtherSpelling("Sec_Fetch_Site")),
                () -> assertFalse(matchedSpelling.isOtherSpelling("Sec-Fetch-Site")));
    }
}
