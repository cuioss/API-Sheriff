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
package de.cuioss.sheriff.gateway.edge.relay;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("ResponseStage — the Vary of a relayed answer (QR-051)")
class ResponseStageVaryTest {

    @ParameterizedTest(name = "upstream [{0}] + gateway [{1}] = [{2}]")
    @CsvSource(delimiter = '|', value = {
            "Accept-Encoding         | Origin                 | Accept-Encoding, Origin",
            "Accept-Encoding, Cookie | Origin                 | Accept-Encoding, Cookie, Origin",
            "origin                  | Origin                 | origin",
            "Accept                  | Origin, Accept         | Accept, Origin",
            "*                       | Origin                 | *"})
    @DisplayName("Should append the gateway's names to the upstream's, once each")
    void shouldMergeOneUpstreamLine(String upstream, String gateway, String expected) {
        assertEquals(expected, ResponseStage.mergedVary(List.of(upstream), gateway));
    }

    @Test
    @DisplayName("Should read every upstream Vary line")
    void shouldReadEveryLine() {
        assertEquals("Accept-Encoding, Cookie, Origin",
                ResponseStage.mergedVary(List.of("Accept-Encoding", "Cookie"), "Origin"));
    }

    @Test
    @DisplayName("Should let a wildcard on any line stand for the whole field")
    void shouldLetAWildcardStand() {
        assertEquals("*", ResponseStage.mergedVary(List.of("Accept-Encoding", " * "), "Origin"));
    }

    @Test
    @DisplayName("Should carry the gateway's value alone when the upstream sent no Vary")
    void shouldCarryTheGatewayValueAlone() {
        assertEquals("Origin", ResponseStage.mergedVary(List.of(), "Origin"));
    }
}
