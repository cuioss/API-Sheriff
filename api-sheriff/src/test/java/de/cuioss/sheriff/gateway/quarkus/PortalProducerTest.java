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
package de.cuioss.sheriff.gateway.quarkus;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.LogRecord;

import de.cuioss.sheriff.gateway.ApiSheriffLogMessages;
import de.cuioss.sheriff.gateway.bff.runtime.BffRuntime;
import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.PortalConfig;
import de.cuioss.sheriff.gateway.portal.PortalCatalog;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the boot log of {@link PortalProducer}: the {@code portal.template_dir} it builds the renderer
 * over is a free-form configured string, so neither the {@code PORTAL_TEMPLATE_REFUSED} abort record — nor
 * the refusal logged with it — nor the {@code PORTAL_ENABLED} record may carry a control character from it
 * raw (CWE-117). The escaping happens where {@code PortalRenderer} composes the location; these cases
 * observe it where an operator meets it, in the boot log.
 */
@EnableTestLogger
@DisplayName("PortalProducer — the template location in the boot log is escaped")
class PortalProducerTest {

    private static final String FORGED_LINE = "ApiSheriff-200 forged";

    @TempDir
    Path root;

    private static PortalProducer producerFor(String templateDir) {
        PortalConfig portal = PortalConfig.builder().path("/portal").title("Portal").templateDir(templateDir).build();
        GatewayConfig gateway = GatewayConfig.builder().version(1).portal(portal).build();
        return new PortalProducer(gateway, PortalCatalog.empty(), BffRuntime.inert(), "/");
    }

    @Test
    @DisplayName("A line feed in template_dir reaches the abort record and the logged refusal escaped")
    void escapesALineFeedInTheRefusedTemplateLocation() {
        PortalProducer producer = producerFor(root.resolve("templates").toString() + "\n" + FORGED_LINE);

        assertThrows(IllegalStateException.class, producer::portalEndpoint,
                "a template directory without portal.html refuses the boot");

        String identifier = ConfigLogMessages.ERROR.PORTAL_TEMPLATE_REFUSED.resolveIdentifierString();
        List<LogRecord> refusals = errorRecords().stream()
                .filter(captured -> captured.getMessage() != null && captured.getMessage().startsWith(identifier))
                .toList();
        assertAll("PORTAL_TEMPLATE_REFUSED",
                () -> assertEquals(1, refusals.size(), () -> "exactly one abort record: " + errorRecords()),
                () -> assertTrue(refusals.getFirst().getMessage().contains("templates\\u000A" + FORGED_LINE),
                        refusals.getFirst().getMessage()),
                () -> assertNotNull(refusals.getFirst().getThrown(), "the refusal is logged with the record"),
                () -> assertTrue(refusals.getFirst().getThrown().getMessage().contains("templates\\u000A" + FORGED_LINE),
                        refusals.getFirst().getThrown().getMessage()),
                () -> assertTrue(errorRecords().stream().noneMatch(PortalProducerTest::carriesARawLineFeed),
                        () -> "no ERROR record or logged throwable may carry a raw line feed: " + errorRecords()));
    }

    @Test
    @DisplayName("An escape character in the template directory reaches PORTAL_ENABLED escaped")
    void escapesAnEscapeCharacterInTheEnabledTemplateSource() throws IOException {
        Path templateDir = createDirectory(root, "templates" + (char) 0x1B + "dir");
        assumeTrue(templateDir != null, "the file system refuses an escape character in a directory name");
        Files.writeString(templateDir.resolve("portal.html"), "<h1>{title}</h1>", StandardCharsets.UTF_8);

        producerFor(templateDir.toString()).portalEndpoint();

        String identifier = ApiSheriffLogMessages.INFO.PORTAL_ENABLED.resolveIdentifierString();
        List<String> enabled = TestLoggerFactory.getTestHandler().resolveLogMessages(TestLogLevel.INFO).stream()
                .map(LogRecord::getMessage)
                .filter(message -> message != null && message.startsWith(identifier))
                .toList();
        assertAll("PORTAL_ENABLED",
                () -> assertEquals(1, enabled.size(), () -> "exactly one enabled record: " + enabled),
                () -> assertTrue(enabled.getFirst().contains("templates\\u001Bdir"), enabled.getFirst()),
                () -> assertEquals(-1, enabled.getFirst().indexOf(0x1B), "no raw escape character in the record"));
    }

    private static List<LogRecord> errorRecords() {
        return TestLoggerFactory.getTestHandler().resolveLogMessages(TestLogLevel.ERROR);
    }

    private static boolean carriesARawLineFeed(LogRecord captured) {
        String message = captured.getMessage();
        Throwable thrown = captured.getThrown();
        return (message != null && message.indexOf('\n') >= 0)
                || (thrown != null && thrown.getMessage() != null && thrown.getMessage().indexOf('\n') >= 0);
    }

    /** Creates {@code name} under {@code parent}; {@code null} when the file system refuses the name. */
    private static @Nullable Path createDirectory(Path parent, String name) {
        try {
            return Files.createDirectory(parent.resolve(name));
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }
}
