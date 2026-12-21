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
package de.cuioss.sheriff.gateway.edge.assembly;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;


import de.cuioss.sheriff.gateway.bff.pending.BindingCookieCodec;
import de.cuioss.sheriff.gateway.bff.pending.PendingAuthorizationRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins the arithmetic behind the pre-route {@code Cookie} header headroom to the real binding cookie,
 * so a changed cookie name or record-id width fails here rather than silently shrinking the room left
 * for the proxied applications' own cookies.
 *
 * @author API Sheriff Team
 */
@DisplayName("SecurityPostures cookie header headroom")
class SecurityPosturesHeadroomTest {

    @Test
    @DisplayName("a binding slot beyond the first adds exactly what the codec puts on the wire")
    void shouldMatchThePerSlotNumberToTheCodecOutput() {
        // Arrange
        BindingCookieCodec codec = new BindingCookieCodec(PendingAuthorizationRecord.FIXED_TTL);
        int lastSlot = BindingCookieCodec.SLOT_COUNT - 1;
        String setCookie = codec.toSetCookieHeader(lastSlot, PendingAuthorizationRecord.newId());

        // Act
        String pair = setCookie.substring(0, setCookie.indexOf(';'));
        int onTheWire = "; ".length() + pair.length();

        // Assert
        assertEquals(SecurityPostures.BINDING_SLOT_HEADER_BYTES, onTheWire,
                () -> "one more binding slot adds '; ' plus '" + pair + "' to the Cookie header");
    }

    @Test
    @DisplayName("the headroom grows by one slot's bytes for every slot beyond the first")
    void shouldScaleTheHeadroomWithTheSlotCount() {
        // Arrange
        int slotsBeyondTheFirst = BindingCookieCodec.SLOT_COUNT - 1;

        // Act
        int expected = SecurityPostures.BASE_HEADROOM_BYTES
                + slotsBeyondTheFirst * SecurityPostures.BINDING_SLOT_HEADER_BYTES;

        // Assert
        assertAll(
                () -> assertEquals(SecurityPostures.COOKIE_HEADER_OVERHEAD_BYTES, expected),
                () -> assertEquals(512, SecurityPostures.BASE_HEADROOM_BYTES,
                        "the headroom one binding cookie always had"));
    }
}
