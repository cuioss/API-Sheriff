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

import static org.junit.jupiter.api.Assertions.*;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The cases a live socket does not produce: a leg whose channel is missing, closed, or not a Vert.x
 * connection. What a pause does to a live leg is driven over sockets in
 * {@link WebSocketRelayContractTest}.
 */
@DisplayName("ConnectionReads — a leg without a Vert.x connection is left alone")
class ConnectionReadsTest {

    @Test
    @DisplayName("Should report no pause for a missing channel")
    void shouldTakeAMissingChannel() {
        assertAll(
                () -> assertFalse(ConnectionReads.pause(null)),
                () -> assertDoesNotThrow(() -> ConnectionReads.resume(null)));
    }

    @Test
    @DisplayName("Should report no pause for a channel Vert.x does not own, and leave its auto-read alone")
    void shouldLeaveAForeignChannelAlone() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            boolean paused = ConnectionReads.pause(channel);
            ConnectionReads.resume(channel);

            assertAll(
                    () -> assertFalse(paused, "there is no Vert.x connection to pause"),
                    () -> assertTrue(channel.config().isAutoRead(), "the auto-read setting is never written"));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    @DisplayName("Should report no pause for a closed channel")
    void shouldTakeAClosedChannel() {
        EmbeddedChannel channel = new EmbeddedChannel();
        channel.close();

        assertFalse(ConnectionReads.pause(channel));
    }
}
