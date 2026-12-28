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
package de.cuioss.sheriff.gateway.testsupport;

import java.util.List;
import java.util.logging.Level;

import de.cuioss.sheriff.gateway.ApiSheriffLogMessages;
import de.cuioss.test.juli.TestLoggerFactory;

/**
 * Reads how often a circuit breaker opened from the record the gateway writes for it
 * ({@code ApiSheriff-103}). The event counter does not say it: {@code UPSTREAM_CIRCUIT_OPEN} counts the
 * requests an open breaker refused, and a breaker that opened and refused nobody counts none.
 * <p>
 * The test class enables the test logger ({@code @EnableTestLogger}).
 */
public final class BreakerLog {

    private static final String OPENED = ApiSheriffLogMessages.WARN.CIRCUIT_BREAKER_OPEN.resolveIdentifierString();

    private BreakerLog() {
        // static helper only
    }

    /**
     * @return how many times a breaker's opening has been logged since the test logger was last reset
     */
    public static long openings() {
        // A copy: the handler's list guards a copy, not an iteration, and a breaker may log meanwhile.
        return List.copyOf(TestLoggerFactory.getTestHandler().getRecords()).stream()
                .filter(captured -> Level.WARNING.equals(captured.getLevel()))
                .filter(captured -> String.valueOf(captured.getMessage()).contains(OPENED))
                .count();
    }
}
