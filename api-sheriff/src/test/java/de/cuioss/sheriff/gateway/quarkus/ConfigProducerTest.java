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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.LogRecord;
import java.util.stream.Stream;


import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.config.load.EnvSecretResolver;
import de.cuioss.sheriff.gateway.config.model.AssetConfig;
import de.cuioss.sheriff.gateway.config.model.EdgeHardeningConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.ResolvedAsset;
import de.cuioss.sheriff.gateway.config.model.ResolvedUpstream;
import de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport;
import de.cuioss.sheriff.gateway.edge.admission.EdgeHardeningOptions;
import de.cuioss.sheriff.gateway.portal.PortalCatalog;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.sheriff.gateway.testsupport.SheriffDebugCapture;
import de.cuioss.test.juli.LogAsserts;
import de.cuioss.test.juli.TestLogLevel;
import de.cuioss.test.juli.TestLoggerFactory;
import de.cuioss.test.juli.junit5.EnableTestLogger;
import io.quarkus.runtime.configuration.MemorySize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Tests for {@link ConfigProducer}: CDI bean assembly from a valid configuration
 * directory, the memoized single build, eager startup assembly, and the
 * {@code CONFIG_LOADED} INFO log record.
 */
@EnableTestLogger
class ConfigProducerTest {

    private static final String VALID_GATEWAY = """
            version: 1
            metadata:
              config_version: "2026-07-13"
            """;

    private static final String PASSTHROUGH_HOST = "payments.example.com";
    private static final String PASSTHROUGH_ALIAS = "PAYMENTS_BACKEND";
    private static final String PASSTHROUGH_ORIGIN = "https://payments.internal:8443";

    private static final String GATEWAY_WITH_PASSTHROUGH_SNI = """
            version: 1
            metadata:
              config_version: "2026-07-13"
            tls:
              passthrough_sni:
                "%s": "%s"
            """.formatted(PASSTHROUGH_HOST, PASSTHROUGH_ALIAS);

    /**
     * A gateway whose single anchor violates the ADR-0013 access→auth matrix: a
     * {@code type: bff} anchor declared {@code access: public} (a bff surface must be
     * {@code access: authenticated}). The document is schema-valid — both required
     * classification axes are present — so the violation is caught by
     * {@link de.cuioss.sheriff.gateway.config.validation.ConfigValidator}, not the schema,
     * which is what makes it exercise the startup-event validation path.
     */
    private static final String GATEWAY_WITH_MATRIX_VIOLATION = """
            version: 1
            metadata:
              config_version: "2026-07-13"
            anchors:
              portal:
                path_prefix: /portal
                type: bff
                access: public
            """;

    /**
     * A gateway with a single {@code type: asset} / {@code access: public} anchor. Paired with an
     * endpoint whose route declares (or omits) an {@code asset} block, it exercises the ADR-0014
     * terminal-action consistency rules on the startup-event path: the documents are schema-valid,
     * so the violation is caught by {@code ConfigValidator}, not the schema.
     */
    private static final String GATEWAY_WITH_ASSET_ANCHOR = """
            version: 1
            metadata:
              config_version: "2026-07-13"
            anchors:
              assets:
                path_prefix: /assets
                type: asset
                access: public
            """;

    /** A gateway declaring the operator-facing admission budget with both caps set. */
    private static final String GATEWAY_WITH_EDGE_HARDENING = """
            version: 1
            metadata:
              config_version: "2026-07-13"
            edge_hardening:
              admission_cap: 64
              websocket_relay_cap: 8
            """;

    /**
     * A gateway whose WebSocket sub-budget exceeds the admission pool it draws from. The document is
     * schema-valid — both members are integers at or above the schema minimum — so the violation is
     * caught by {@code ConfigValidator} at boot, not by the schema, which is what makes it exercise
     * the whole bind → validate chain for the new block.
     */
    private static final String GATEWAY_WITH_INVERTED_CAPS = """
            version: 1
            metadata:
              config_version: "2026-07-13"
            edge_hardening:
              admission_cap: 4
              websocket_relay_cap: 16
            """;

    /**
     * The framework ceiling every producer in this class is wired with. Deliberately small and
     * unrelated to the shipped {@code 64M} default: the check under test is the inequality between
     * the declared cap and the injected limit, so a tiny limit exercises it exactly and keeps the
     * fixture documents readable.
     */
    private static final long FRAMEWORK_LIMIT_BYTES = 1024L;

    /** An anchor declaring a body cap ABOVE {@link #FRAMEWORK_LIMIT_BYTES} — unreachable, so boot must abort. */
    private static final String GATEWAY_WITH_CAP_ABOVE_FRAMEWORK_LIMIT = gatewayDeclaringBodyCap(2048);

    /** An anchor declaring a body cap exactly AT {@link #FRAMEWORK_LIMIT_BYTES} — reachable, so boot is clean. */
    private static final String GATEWAY_WITH_CAP_AT_FRAMEWORK_LIMIT = gatewayDeclaringBodyCap(1024);

    /** An enabled proxy endpoint whose {@code base_url} alias is the single format argument. */
    private static final String PROXY_ENDPOINT = """
            endpoint:
              id: web
              enabled: true
              base_url: %s
              auth:
                require: none
              routes:
                - id: proxied
                  match:
                    path_prefix: /web
            """;

    private static String gatewayDeclaringBodyCap(int maxBodyBytes) {
        return """
                version: 1
                metadata:
                  config_version: "2026-07-13"
                anchors:
                  uploads:
                    path_prefix: /uploads
                    type: proxy
                    access: public
                    security_filter:
                      max_body_bytes: %d
                """.formatted(maxBodyBytes);
    }

    @TempDir
    Path configDir;

    private void writeTopology(String aliasLine) throws IOException {
        Files.writeString(configDir.resolve("topology.properties"), aliasLine);
    }

    private void writeEndpoint(String yaml) throws IOException {
        Files.createDirectories(configDir.resolve("endpoints"));
        Files.writeString(configDir.resolve("endpoints/web.yaml"), yaml);
    }

    private ConfigProducer producerForGateway(String gatewayYaml) throws IOException {
        Files.writeString(configDir.resolve("gateway.yaml"), gatewayYaml);
        ConfigProducer producer = new ConfigProducer();
        producer.configDir = configDir.toString();
        producer.frameworkBodyLimit = MemorySize.of(FRAMEWORK_LIMIT_BYTES);
        return producer;
    }

    private ConfigProducer producerForValidConfig() throws IOException {
        return producerForGateway(VALID_GATEWAY);
    }

    @Test
    void shouldProduceBeansFromValidConfig() throws Exception {
        ConfigProducer producer = producerForValidConfig();

        GatewayConfig gateway = producer.gatewayConfig();
        RouteTable routeTable = producer.routeTable();

        assertEquals(1, gateway.version(), "the bound gateway should carry the configured version");
        assertNotNull(routeTable, "the route table bean should be produced");
        assertTrue(routeTable.routes().isEmpty(), "a config with no endpoints yields an empty route table");
    }

    @Test
    void shouldProduceTheConfiguredAdmissionBudget() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_EDGE_HARDENING);

        EdgeHardeningOptions hardening = producer.edgeHardeningOptions();

        assertEquals(64, hardening.admissionCap(),
                "the declared edge_hardening.admission_cap reaches the edge");
        assertEquals(8, hardening.webSocketRelayCap(),
                "the declared edge_hardening.websocket_relay_cap reaches the edge");
    }

    @Test
    void shouldProduceTheDefaultAdmissionBudgetWhenTheBlockIsOmitted() throws Exception {
        ConfigProducer producer = producerForValidConfig();

        EdgeHardeningOptions hardening = producer.edgeHardeningOptions();

        assertEquals(EdgeHardeningConfig.DEFAULT_ADMISSION_CAP, hardening.admissionCap(),
                "an omitted edge_hardening block preserves the documented default admission cap");
        assertEquals(EdgeHardeningConfig.DEFAULT_WEBSOCKET_RELAY_CAP, hardening.webSocketRelayCap(),
                "an omitted edge_hardening block preserves the documented default relay cap");
    }

    @Test
    void shouldRefuseBootWhenTheRelayCapExceedsTheAdmissionCap() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_INVERTED_CAPS);

        assertThrows(IllegalStateException.class, () -> producer.onStartup(null),
                "a relay sub-budget larger than the admission pool aborts boot rather than serving");
    }

    /**
     * The fail-closed framework-limit check: a declared {@code max_body_bytes} above the Vert.x
     * ceiling is unreachable, because Quarkus rejects the oversize request in a root handler in
     * front of the gateway router. Rather than let that mismatch stay silent, boot aborts through
     * the same collected-violation path, and the violation names the Quarkus key the operator must
     * raise — so the ERROR record is actionable without reading the source.
     */
    @Test
    void shouldRefuseBootWhenADeclaredBodyCapExceedsTheFrameworkLimit() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_CAP_ABOVE_FRAMEWORK_LIMIT);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> producer.onStartup(null),
                "a declared body cap above the framework limit must abort boot rather than be silently clipped");

        assertTrue(exception.getMessage().contains("Refusing to start"),
                "the abort should carry the refusing-to-start summary");
        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR,
                "quarkus.http.limits.max-body-size");
    }

    /**
     * The boundary of the same inequality: a declared cap exactly AT the framework limit is
     * reachable, so it must boot clean. This pins the comparison as {@code >} rather than
     * {@code >=} — the shipped configuration deliberately sets the floor equal to the largest
     * declared cap, so an off-by-one here would refuse every default deployment.
     */
    @Test
    void shouldBootWhenTheDeclaredBodyCapEqualsTheFrameworkLimit() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_CAP_AT_FRAMEWORK_LIMIT);

        assertDoesNotThrow(() -> producer.onStartup(null),
                "a declared cap equal to the framework limit is reachable and must boot clean");
        assertNotNull(producer.gatewayConfig(), "beans should be available after startup assembly");
    }

    /**
     * The CWE-117 sink: every violation record renders its file, pointer and message through
     * {@code RuleSupport.renderForLog}, because not every stage escapes what it echoes. The schema
     * refuses an anchor name outside {@code ^[a-z][a-z0-9_-]*$} — a line feed included, even a trailing
     * one — and its refusal names the configured key verbatim, so only the sink keeps that line feed
     * out of the boot log. The refusal text is localised by the JVM, so only the key is asserted.
     */
    @Test
    void shouldEscapeAControlCharacterTheSchemaEchoesFromAConfiguredKey() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_MATRIX_VIOLATION.replace("portal:",
                "\"por\\ntal\":"));

        assertThrows(IllegalStateException.class, () -> producer.onStartup(null),
                "the schema refusal of the anchor name must refuse the boot");

        List<String> records = violationRecords();
        assertAll("violation records",
                () -> assertTrue(records.stream().anyMatch(message -> message.contains("por\\u000Atal")),
                        () -> "the schema refusal must name the key escaped by the sink: " + records),
                () -> assertTrue(records.stream().allMatch(message -> message.chars()
                                .noneMatch(Character::isISOControl)),
                        () -> "no record may carry a raw control character: " + records));
    }

    /**
     * The other half of the sink contract: a validation rule already echoes a configured value through
     * {@code RuleSupport.renderForMessage}, and the sink must pass that rendering through unchanged
     * rather than escape the escape. A cookie name in a {@code cookies.allow} list carries no schema
     * pattern, so a line feed in it reaches the RFC 6265 cookie-name rule, which echoes it escaped.
     */
    @Test
    void shouldPassARulesEscapedEchoThroughTheSinkUnchanged() throws Exception {
        ConfigProducer producer = producerForGateway("""
                version: 1
                metadata:
                  config_version: "2026-07-13"
                cookies:
                  allow:
                    - "a\\nb"
                """);

        assertThrows(IllegalStateException.class, () -> producer.onStartup(null),
                "the refused cookie name must refuse the boot");

        List<String> records = violationRecords();
        assertAll("violation records",
                () -> assertTrue(records.stream().anyMatch(message -> message.contains("'a\\u000Ab'")),
                        () -> "the record must carry the rule's escaping unchanged: " + records),
                () -> assertTrue(records.stream().noneMatch(message -> message.contains("\\u005C")),
                        () -> "no part may be escaped twice: " + records),
                () -> assertTrue(records.stream().allMatch(message -> message.chars()
                                .noneMatch(Character::isISOControl)),
                        () -> "no record may carry a raw control character: " + records));
    }

    /**
     * The sink escapes what can forge or disguise a log line, not what is merely outside ASCII. A
     * configured key the schema refuses is echoed into its refusal, so the record carries a printable
     * non-ASCII letter as the operator wrote it — the offline report prints the same — while a bidi
     * override in the same key is escaped. The two keys differ in that one character only.
     */
    @Test
    void shouldLogAPrintableNonAsciiKeyAsWrittenAndEscapeABidiOverride() throws Exception {
        ConfigProducer printable = producerForGateway(GATEWAY_WITH_MATRIX_VIOLATION.replace("portal:",
                "\"portäl\":"));
        assertThrows(IllegalStateException.class, () -> printable.onStartup(null),
                "the schema refusal of the anchor name must refuse the boot");
        List<String> printableRecords = violationRecords();

        ConfigProducer bidi = producerForGateway(GATEWAY_WITH_MATRIX_VIOLATION.replace("portal:",
                "\"port" + (char) 0x202E + "l\":"));
        assertThrows(IllegalStateException.class, () -> bidi.onStartup(null),
                "the schema refusal of the anchor name must refuse the boot");
        List<String> bidiRecords = violationRecords();

        assertAll("violation records",
                () -> assertTrue(printableRecords.stream().anyMatch(message -> message.contains("portäl")),
                        () -> "a printable non-ASCII letter must reach the record unescaped: " + printableRecords),
                () -> assertTrue(printableRecords.stream().noneMatch(message -> message.contains("\\u00E4")),
                        () -> "a printable non-ASCII letter must not be escaped: " + printableRecords),
                () -> assertTrue(bidiRecords.stream().anyMatch(message -> message.contains("port\\u202El")),
                        () -> "a bidi override must reach the record escaped: " + bidiRecords),
                () -> assertTrue(bidiRecords.stream().noneMatch(message -> message.indexOf(0x202E) >= 0),
                        () -> "no record may carry the raw bidi override: " + bidiRecords));
    }

    /**
     * Printable text passes the sink's escaper unchanged whatever its script: a letter with a
     * diacritic, the em dash the gateway's own refusal messages use, CJK ideographs and an emoji
     * written as a valid surrogate pair. Both renderings share the one escaper.
     */
    @Test
    void shouldRenderPrintableNonAsciiTextUnchanged() {
        String printable = "café — 日本 😀 naïve";

        assertAll("printable non-ASCII text",
                () -> assertEquals(printable, RuleSupport.renderForLog(printable),
                        "the uncapped log rendering keeps printable text as written"),
                () -> assertEquals(printable, RuleSupport.renderForMessage(printable),
                        "the capped message rendering keeps printable text as written"));
    }

    /**
     * Every character that can break a log line or disguise its text is escaped as {@code \\uXXXX}:
     * the ISO controls (C0 and C1), the line and paragraph separators, the format characters — the
     * bidi overrides and isolates, the zero-width characters, the byte order mark and the tag
     * characters outside the Basic Multilingual Plane — and an unpaired surrogate, high or low.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("forgingCharacters")
    void shouldEscapeEveryCharacterThatCanForgeOrDisguiseALine(String name, String character, String escaped) {
        String value = "a" + character + "b";

        assertAll(name,
                () -> assertEquals("a" + escaped + "b", RuleSupport.renderForLog(value), "the log rendering"),
                () -> assertEquals("a" + escaped + "b", RuleSupport.renderForMessage(value),
                        "the message rendering"));
    }

    static Stream<Arguments> forgingCharacters() {
        return Stream.of(
                Arguments.of("carriage return", "\r", "\\u000D"),
                Arguments.of("line feed", "\n", "\\u000A"),
                Arguments.of("tab", "\t", "\\u0009"),
                Arguments.of("escape", String.valueOf((char) 0x1B), "\\u001B"),
                Arguments.of("delete", String.valueOf((char) 0x7F), "\\u007F"),
                Arguments.of("next line (C1)", String.valueOf((char) 0x85), "\\u0085"),
                Arguments.of("line separator", String.valueOf((char) 0x2028), "\\u2028"),
                Arguments.of("paragraph separator", String.valueOf((char) 0x2029), "\\u2029"),
                Arguments.of("right-to-left override", String.valueOf((char) 0x202E), "\\u202E"),
                Arguments.of("left-to-right isolate", String.valueOf((char) 0x2066), "\\u2066"),
                Arguments.of("zero-width space", String.valueOf((char) 0x200B), "\\u200B"),
                Arguments.of("byte order mark", String.valueOf((char) 0xFEFF), "\\uFEFF"),
                Arguments.of("tag character (supplementary format)", new String(Character.toChars(0xE0041)),
                        "\\uDB40\\uDC41"),
                Arguments.of("lone high surrogate", String.valueOf((char) 0xD83D), "\\uD83D"),
                Arguments.of("lone low surrogate", String.valueOf((char) 0xDE00), "\\uDE00"),
                Arguments.of("reversed surrogate pair", String.valueOf((char) 0xDE00) + (char) 0xD83D,
                        "\\uDE00\\uD83D"));
    }

    /**
     * The message rendering caps the input at 60 characters. A cap that falls between the two halves
     * of a surrogate pair leaves the high half without its partner in the rendering, so that half is
     * escaped rather than emitted as an unpaired surrogate.
     */
    @Test
    void shouldEscapeAHighSurrogateTheMessageCapSeparatesFromItsPair() {
        String value = "x".repeat(59) + "😀";

        assertEquals("x".repeat(59) + "\\uD83D...", RuleSupport.renderForMessage(value));
    }

    private static List<String> violationRecords() {
        String identifier = ConfigLogMessages.ERROR.CONFIG_VALIDATION_FAILED.resolveIdentifierString();
        return SheriffDebugCapture.capturedRecords().stream()
                .map(LogRecord::getMessage)
                .filter(message -> message != null && message.startsWith(identifier)).toList();
    }

    @Test
    void shouldLogConfigLoadedOnSuccess() throws Exception {
        ConfigProducer producer = producerForValidConfig();

        producer.gatewayConfig();

        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.INFO, "Configuration loaded successfully");
    }

    /**
     * The CWE-117 escaping of the {@code CONFIG_LOADED} record: {@code metadata.config_version} is a
     * free-form string the schema constrains by type only, so a line feed in it would otherwise forge a
     * second boot log line. A YAML double-quoted {@code \n} is a real line feed in the bound value; the
     * record carries its six-character {@code \}{@code u000A} escape instead, and the bound value itself
     * stays as written.
     */
    @Test
    void shouldEscapeALineFeedInTheConfigVersionOfTheLoadedRecord() throws Exception {
        Files.writeString(configDir.resolve("gateway.yaml"), """
                version: 1
                metadata:
                  config_version: "1.0\\nApiSheriff-200 forged"
                """);
        ConfigProducer producer = new ConfigProducer();
        producer.configDir = configDir.toString();
        producer.frameworkBodyLimit = MemorySize.of(FRAMEWORK_LIMIT_BYTES);
        producer.resolvedAccessLogEnabled = false;
        producer.resolvedAccessLogPattern = "common";

        producer.onStartup(null);

        List<String> infoMessages = TestLoggerFactory.getTestHandler().resolveLogMessages(TestLogLevel.INFO).stream()
                .map(LogRecord::getMessage).toList();
        assertAll("CONFIG_LOADED record",
                () -> LogAsserts.assertLogMessagePresentContaining(TestLogLevel.INFO,
                        "config_version='1.0\\u000AApiSheriff-200 forged'"),
                () -> assertTrue(infoMessages.stream().noneMatch(message -> message.indexOf('\n') >= 0),
                        () -> "no INFO record may carry a raw line feed: " + infoMessages),
                () -> assertEquals("1.0\nApiSheriff-200 forged", producer.gatewayConfig().metadata().configVersion(),
                        "only the log rendering is escaped; the bound value stays as configured"));
    }

    /**
     * {@code metadata.config_version} is the audit stamp of the loaded configuration, so the
     * {@code CONFIG_LOADED} record carries it whole: two long stamps may differ only at their end.
     */
    @Test
    void shouldKeepTheWholeConfigVersionInTheLoadedRecord() throws Exception {
        String stamp = "release-" + "0".repeat(80) + "-tail";
        Files.writeString(configDir.resolve("gateway.yaml"), """
                version: 1
                metadata:
                  config_version: "%s"
                """.formatted(stamp));
        ConfigProducer producer = new ConfigProducer();
        producer.configDir = configDir.toString();
        producer.frameworkBodyLimit = MemorySize.of(FRAMEWORK_LIMIT_BYTES);
        producer.resolvedAccessLogEnabled = false;
        producer.resolvedAccessLogPattern = "common";

        producer.onStartup(null);

        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.INFO, "config_version='" + stamp + "'");
    }

    @Test
    void shouldBuildOnceAndCacheTheResult() throws Exception {
        ConfigProducer producer = producerForValidConfig();

        GatewayConfig first = producer.gatewayConfig();
        GatewayConfig second = producer.gatewayConfig();

        assertSame(first, second, "the pipeline should be assembled once and cached");
    }

    /**
     * The eager half of the startup contract: assembly happens <em>at</em> the startup event, not
     * lazily on the first bean accessor. The distinction is load-bearing — a lazily-assembled pipeline
     * surfaces a misconfiguration as a runtime failure on the first request instead of refusing to
     * boot — and it is invisible to "onStartup did not throw", which a no-op body satisfies equally.
     * The {@code CONFIG_LOADED} record is emitted by {@code buildOnce}, so observing it while no
     * accessor has been called yet is what pins the assembly to the startup event.
     */
    @Test
    void shouldAssembleEagerlyOnStartupForValidConfig() throws Exception {
        ConfigProducer producer = producerForValidConfig();

        producer.onStartup(null);

        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.INFO, "Configuration loaded successfully");
    }

    @Test
    void shouldNotFailBootWhenDisabledEndpointAliasIsUnresolvable() throws Exception {
        ConfigProducer producer = producerForValidConfig();
        Files.createDirectories(configDir.resolve("endpoints"));
        Files.writeString(configDir.resolve("endpoints/disabled.yaml"), """
                endpoint:
                  id: disabled
                  enabled: false
                  base_url: MISSING_ALIAS
                  auth:
                    require: none
                  routes:
                    - id: disabled-route
                      match:
                        path_prefix: /disabled
                        methods: ["GET"]
                """);

        assertDoesNotThrow(() -> producer.onStartup(null),
                "a disabled endpoint whose base_url alias resolves to nothing must not fail boot");
        assertTrue(producer.routeTable().routes().isEmpty(),
                "a disabled endpoint contributes no route to the assembled table");
    }

    /**
     * Pins the {@code tls.passthrough_sni} wiring at {@code ConfigProducer}: the map is
     * host -> alias, so the producer must hand the map's <em>values</em> (the aliases) to
     * {@link de.cuioss.sheriff.gateway.config.topology.TopologyResolver}'s
     * {@code additionalAliases}, never its {@code keySet()} (the SNI hosts).
     * <p>
     * The alias is resolvable via {@code topology.properties} while the host key is not a
     * topology alias at all, which is what makes this test discriminating: with the
     * correct {@code values()} wiring the alias resolves and the boot is clean, whereas a
     * {@code keySet()} swap would hand the resolver the host, leave the alias unresolved,
     * and trip {@code ConfigValidator}'s unresolved-passthrough-alias rule — failing this
     * test. Asserting on an <em>unresolvable</em> alias instead would be vacuous: the
     * resolver skips unresolved additional aliases silently, so the validator reports the
     * same violation under either wiring.
     */
    @Test
    void shouldResolvePassthroughSniAliasValueRatherThanHostKey() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_PASSTHROUGH_SNI);
        Files.writeString(configDir.resolve("topology.properties"),
                "%s=%s%n".formatted(PASSTHROUGH_ALIAS, PASSTHROUGH_ORIGIN));

        assertDoesNotThrow(() -> producer.onStartup(null),
                "the passthrough_sni alias value must reach the topology resolver and resolve");
        assertNotNull(producer.gatewayConfig(), "beans should be available after startup assembly");
    }

    @Test
    void shouldFailBootWhenPassthroughSniAliasIsUnresolvable() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_PASSTHROUGH_SNI);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> producer.onStartup(null),
                "an unresolvable passthrough_sni alias should abort startup");

        assertTrue(exception.getMessage().contains("Refusing to start"),
                "the abort should carry the refusing-to-start summary");
    }

    /**
     * The fail-closed access→auth matrix (ADR-0013) must be enforced on the eager
     * startup-event path, not only through a direct {@code ConfigValidator} call: a
     * matrix-violating anchor aborts boot through {@code onStartup} → {@code buildOnce}
     * → {@code ConfigValidator.validate}. The bff+public anchor is schema-valid, so
     * reaching the abort proves the validator ran at startup, and the annotated ERROR
     * record confirms it was the matrix rule that tripped.
     */
    @Test
    void shouldFailBootThroughStartupEventWhenAccessAuthMatrixIsViolated() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_MATRIX_VIOLATION);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> producer.onStartup(null),
                "a matrix-violating anchor must abort boot on the startup-event path");

        assertTrue(exception.getMessage().contains("Refusing to start"),
                "the abort should carry the refusing-to-start summary");
        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR,
                "is type 'bff' and must declare access: authenticated");
    }

    /**
     * The ADR-0014 terminal-action consistency rules must fire on the eager startup-event path: an
     * asset-type anchor whose route declares no {@code asset} block aborts boot through
     * {@code onStartup} → {@code buildOnce} → {@code ConfigValidator.validate}. The documents are
     * schema-valid (the route is a well-formed proxy route), so reaching the abort proves the
     * validator ran at startup, and the annotated ERROR record confirms the terminal-action rule
     * tripped.
     */
    @Test
    void shouldFailBootThroughStartupEventWhenAssetAnchorRouteHasNoAssetAction() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_ASSET_ANCHOR);
        writeTopology("WEB_BACKEND=https://web.internal:8443\n");
        writeEndpoint("""
                endpoint:
                  id: web
                  enabled: true
                  base_url: WEB_BACKEND
                  anchor: assets
                  auth:
                    require: none
                  routes:
                    - id: noasset
                      match:
                        path_prefix: /assets
                        methods: ["GET"]
                """);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> producer.onStartup(null),
                "an asset-anchor route with no asset action must abort boot");

        assertTrue(exception.getMessage().contains("Refusing to start"),
                "the abort should carry the refusing-to-start summary");
        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR, "declares no asset terminal action");
    }

    /**
     * A valid asset route assembles cleanly through the startup path, and its terminal action is
     * materialized onto the resolved route — the end-to-end YAML → {@code AssetConfig} →
     * {@code ResolvedAsset} binding through {@code onStartup}.
     */
    @Test
    void shouldAssembleAssetRouteThroughStartupEvent() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_ASSET_ANCHOR);
        writeTopology("WEB_BACKEND=https://web.internal:8443\n");
        writeEndpoint("""
                endpoint:
                  id: web
                  enabled: true
                  base_url: WEB_BACKEND
                  anchor: assets
                  auth:
                    require: none
                  routes:
                    - id: bundle
                      match:
                        path_prefix: /assets
                        methods: ["GET"]
                      asset:
                        source: directory
                        directory: /srv/assets
                """);

        assertDoesNotThrow(() -> producer.onStartup(null),
                "a valid asset route must assemble without failing startup");
        RouteTable table = producer.routeTable();
        assertEquals(1, table.routes().size(), "the asset route is merged into the table");
        assertNotNull(table.routes().getFirst().asset(),
                "the asset terminal action is materialized onto the resolved route");
    }

    /**
     * AS-4 end to end: an endpoint that carries only an asset route declares no {@code base_url} and
     * no {@code topology.properties} exists at all. The whole boot chain — schema, topology
     * resolution, validation and route-table assembly — must accept it, because {@code base_url} is
     * mandatory only for an endpoint carrying a proxy route.
     */
    @Test
    void shouldBootAnAssetOnlyEndpointWithoutBaseUrl() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_ASSET_ANCHOR);
        writeEndpoint("""
                endpoint:
                  id: web
                  enabled: true
                  anchor: assets
                  auth:
                    require: none
                  routes:
                    - id: bundle
                      match:
                        path_prefix: /assets
                        methods: ["GET"]
                      asset:
                        source: directory
                        directory: /srv/assets
                """);

        assertDoesNotThrow(() -> producer.onStartup(null),
                "an asset-only endpoint without base_url must boot");
        RouteTable table = producer.routeTable();
        assertEquals(1, table.routes().size(), "the asset route is merged into the table");
        assertNotNull(table.routes().getFirst().asset(), "the route resolves its asset terminal action");
        assertTrue(producer.resolvedTopology().aliases().isEmpty(),
                "no alias is resolved for an endpoint that declares no base_url");
    }

    /**
     * The negative leg of the same rule on the startup path: an endpoint carrying a proxy route
     * without {@code base_url} is schema-valid (the key is no longer schema-required) and must be
     * refused by the validator, naming the endpoint.
     */
    @Test
    void shouldFailBootWhenAProxyRouteEndpointDeclaresNoBaseUrl() throws Exception {
        ConfigProducer producer = producerForValidConfig();
        writeEndpoint("""
                endpoint:
                  id: web
                  enabled: true
                  auth:
                    require: none
                  routes:
                    - id: proxied
                      match:
                        path_prefix: /web
                """);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> producer.onStartup(null),
                "a proxy-route endpoint without base_url must abort boot");

        assertTrue(exception.getMessage().contains("Refusing to start"),
                "the abort should carry the refusing-to-start summary");
        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR,
                "endpoint 'web' declares proxy route(s) but no base_url");
    }

    /**
     * A {@code source: upstream} asset route (the {@code /assets/cdn} shape from the integration
     * config) whose upstream alias is declared in {@code topology.properties} must assemble cleanly
     * through the startup path. An asset route's upstream is a per-route topology reference that the
     * proxy-oriented {@code base_url} collection does not see, so {@code ConfigProducer} has to gather
     * it into the topology-resolution set — otherwise a well-formed upstream asset route is rejected
     * as unresolved. Asserting the decomposed upstream is materialized onto the route proves the alias
     * reached the resolver and resolved (ADR-0014).
     */
    @Test
    void shouldAssembleUpstreamAssetRouteWhenAliasIsDeclaredInTopology() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_ASSET_ANCHOR);
        writeTopology("""
                WEB_BACKEND=https://web.internal:8443
                ASSET_ORIGIN=http://asset-origin:80
                """);
        writeEndpoint("""
                endpoint:
                  id: web
                  enabled: true
                  base_url: WEB_BACKEND
                  anchor: assets
                  auth:
                    require: none
                  routes:
                    - id: assets-upstream
                      match:
                        path_prefix: /assets
                      asset:
                        source: upstream
                        upstream: ASSET_ORIGIN
                """);

        assertDoesNotThrow(() -> producer.onStartup(null),
                "an upstream asset route whose alias is declared in the topology must assemble without failing startup");
        RouteTable table = producer.routeTable();
        assertEquals(1, table.routes().size(), "the upstream asset route is merged into the table");
        ResolvedAsset asset = table.routes().getFirst().asset();
        assertNotNull(asset, "the asset terminal action is materialized onto the resolved route");
        assertEquals(AssetConfig.Source.UPSTREAM, asset.source(), "the resolved asset carries the upstream source");
        ResolvedUpstream upstream = asset.upstream();
        assertNotNull(upstream, "the ASSET_ORIGIN alias resolved onto the asset action");
        assertEquals("asset-origin", upstream.host(), "the ASSET_ORIGIN alias decomposed to the declared host");
        assertEquals(80, upstream.port(), "the ASSET_ORIGIN alias decomposed to the declared port");
    }

    /**
     * The exact failure CI surfaced: a {@code source: upstream} asset route whose upstream alias is
     * NOT declared in {@code topology.properties} must abort boot on the startup-event path with the
     * ADR-0014 topology-resolution violation. The endpoint's own {@code base_url} alias IS declared,
     * so the sole unresolved reference is the asset upstream — proving the asset alias is validated
     * against the resolved topology, not merely the endpoints' {@code base_url} set, and that the
     * violation is reported through {@code onStartup} → {@code buildOnce} → {@code ConfigValidator}.
     */
    @Test
    void shouldFailBootThroughStartupEventWhenUpstreamAssetAliasIsUndeclared() throws Exception {
        ConfigProducer producer = producerForGateway(GATEWAY_WITH_ASSET_ANCHOR);
        writeTopology("WEB_BACKEND=https://web.internal:8443\n");
        writeEndpoint("""
                endpoint:
                  id: web
                  enabled: true
                  base_url: WEB_BACKEND
                  anchor: assets
                  auth:
                    require: none
                  routes:
                    - id: assets-upstream
                      match:
                        path_prefix: /assets
                      asset:
                        source: upstream
                        upstream: ASSET_ORIGIN
                """);

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> producer.onStartup(null),
                "an upstream asset route whose alias is absent from the topology must abort boot");

        assertTrue(exception.getMessage().contains("Refusing to start"),
                "the abort should carry the refusing-to-start summary");
        LogAsserts.assertLogMessagePresentContaining(TestLogLevel.ERROR,
                "upstream alias 'ASSET_ORIGIN' does not resolve in the topology");
    }

    /**
     * A catalog endpoint whose {@code enabled} value is a placeholder falling back to
     * {@code enabledDefault}. The variable name is deliberately one no environment defines, so the
     * default is what resolves — the same {@code ${VAR:-default}} path an operator's
     * {@code ENDPOINT_<ID>_ENABLED} toggle travels.
     */
    private void writeCatalogEndpoint(String id, String enabledDefault) throws IOException {
        Files.createDirectories(configDir.resolve("endpoints"));
        Files.writeString(configDir.resolve("endpoints/" + id + ".yaml"), """
                endpoint:
                  id: %1$s
                  enabled: ${SHERIFF_TEST_UNDEFINED_%2$s_ENABLED:-%3$s}
                  auth:
                    require: none
                  catalog:
                    title: %1$s title
                    entry: /%1$s/
                  routes:
                    - id: %1$s-home
                      match:
                        path: /%1$s
                      redirect:
                        location: /%1$s/
                        status: 302
                """.formatted(id, id.toUpperCase(Locale.ROOT), enabledDefault));
    }

    @Test
    void shouldPublishTheCatalogOfTheEnabledEndpointsOnly() throws Exception {
        ConfigProducer producer = producerForValidConfig();
        writeCatalogEndpoint("orders", "true");
        writeCatalogEndpoint("hidden", "false");

        producer.onStartup(null);
        PortalCatalog catalog = producer.portalCatalog();

        assertEquals(List.of(new PortalCatalog.Entry("orders title", null, "/orders/", null)), catalog.entries(),
                "the endpoint disabled through its enabled placeholder must be absent from the catalog");
        assertEquals(1, producer.routeTable().routes().size(),
                "the catalog and the route table are derived from the same enabled endpoint list");
    }

    @Test
    void shouldPublishAnEmptyCatalogWithoutCatalogEndpoints() throws Exception {
        ConfigProducer producer = producerForValidConfig();

        assertTrue(producer.portalCatalog().entries().isEmpty());
    }

    /**
     * An unresolvable topology alias aborts boot through the one violation path every pipeline
     * refusal shares: one {@code ApiSheriff-200} entry naming {@code topology.properties} and the
     * alias, then the {@code ApiSheriff-201} summary counting it.
     */
    @Test
    void shouldReportAnUnresolvableTopologyAliasAsAViolationEntry() throws Exception {
        ConfigProducer producer = producerForValidConfig();
        writeEndpoint(PROXY_ENDPOINT.formatted("MISSING_ALIAS"));

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> producer.onStartup(null),
                "an unresolvable enabled-endpoint alias must abort boot");

        assertEquals("Refusing to start — 1 configuration violation(s)", exception.getMessage());
        LogAsserts.assertLogMessagePresent(TestLogLevel.ERROR,
                ConfigLogMessages.ERROR.CONFIG_VALIDATION_FAILED.format("topology.properties", "MISSING_ALIAS",
                        "Unresolved topology alias 'MISSING_ALIAS' referenced by enabled endpoint 'web'"));
        LogAsserts.assertLogMessagePresent(TestLogLevel.ERROR,
                ConfigLogMessages.ERROR.CONFIG_STARTUP_ABORTED.format("1 configuration violation(s)"));
    }

    /**
     * The boot resolves placeholders through the producer's {@code secretResolver} field — the same
     * injection seam the offline configuration check's parity test drives — not through a resolver
     * it builds privately over the process environment.
     */
    @Test
    void shouldResolvePlaceholdersThroughTheInjectedSecretResolver() throws Exception {
        ConfigProducer producer = producerForValidConfig();
        producer.secretResolver = new EnvSecretResolver(
                Map.of("SHERIFF_TEST_PRODUCER_WEB_URL", "https://injected.internal:7443")::get);
        writeTopology("WEB_BACKEND=${SHERIFF_TEST_PRODUCER_WEB_URL}\n");
        writeEndpoint(PROXY_ENDPOINT.formatted("WEB_BACKEND"));

        producer.onStartup(null);

        ResolvedUpstream upstream = producer.resolvedTopology().lookup("WEB_BACKEND").orElseThrow();
        assertEquals("injected.internal", upstream.host(), "the injected lookup supplied the topology value");
        assertEquals(7443, upstream.port());
    }
}
