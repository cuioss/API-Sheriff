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
package de.cuioss.sheriff.gateway.config.validation.rule;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.time.Duration;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link RuleSupport#escapedCauseChain}: the copy of a failure's cause chain a boot refusal
 * attaches, so the printed chain carries no raw third-party message (CWE-117) while still naming each
 * original class and keeping its frames.
 */
@DisplayName("RuleSupport.escapedCauseChain — a cause chain carrying only escaped text")
class RuleSupportEscapedCauseChainTest {

    @Test
    @DisplayName("Every link keeps its class name and frames and carries its message escaped")
    void everyLinkIsEscapedAndKeepsClassAndFrames() {
        IOException root = new IOException("disk ApiSheriff-201 forged");
        UncheckedIOException failure = new UncheckedIOException("load\nApiSheriff-200 forged", root);

        Throwable copy = RuleSupport.escapedCauseChain(failure);

        StringWriter printed = new StringWriter();
        copy.printStackTrace(new PrintWriter(printed));
        assertAll("the escaped chain",
                () -> assertEquals(UncheckedIOException.class.getName() + ": load\\u000AApiSheriff-200 forged",
                        copy.toString()),
                () -> assertArrayEquals(failure.getStackTrace(), copy.getStackTrace()),
                () -> assertEquals(IOException.class.getName() + ": disk\\u2028ApiSheriff-201 forged",
                        copy.getCause().toString()),
                () -> assertArrayEquals(root.getStackTrace(), copy.getCause().getStackTrace()),
                () -> assertNull(copy.getCause().getCause(), "the copy ends where the original chain ends"),
                () -> assertTrue(printed.toString().lines().noneMatch(line -> line.startsWith("ApiSheriff-")),
                        () -> "no printed line may start with a forged record: " + printed),
                () -> assertEquals(-1, printed.toString().indexOf(' '), "no raw line separator is printed"));
    }

    @Test
    @DisplayName("A link without a message renders as its class name alone, as the original does")
    void linkWithoutMessageRendersAsItsClassName() {
        IllegalStateException failure = new IllegalStateException();

        Throwable copy = RuleSupport.escapedCauseChain(failure);

        assertAll("the message-less link",
                () -> assertEquals(failure.toString(), copy.toString()),
                () -> assertNull(copy.getMessage()));
    }

    @Test
    @DisplayName("A cyclic cause chain is copied once around and terminates")
    void cyclicChainTerminates() {
        IllegalStateException first = new IllegalStateException("first");
        IllegalArgumentException second = new IllegalArgumentException("second", first);
        first.initCause(second);

        Throwable copy = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> RuleSupport.escapedCauseChain(first));

        assertAll("each link once, then the end",
                () -> assertEquals(first.toString(), copy.toString()),
                () -> assertEquals(second.toString(), copy.getCause().toString()),
                () -> assertNull(copy.getCause().getCause(), "the link back to the start ends the copy"));
    }
}
