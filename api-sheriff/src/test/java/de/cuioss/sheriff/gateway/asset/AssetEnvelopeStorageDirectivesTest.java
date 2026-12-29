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
package de.cuioss.sheriff.gateway.asset;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.http.StorageDirectiveHeaders;
import de.cuioss.test.generator.Generators;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The storage directives of an asset the envelope governs (QR-032): an authenticated asset is forced
 * to {@code Cache-Control: no-store}, and no field a cache obeys beside or in place of
 * {@code Cache-Control} may stay next to it.
 */
@DisplayName("AssetResponseEnvelope — storage directives of an authenticated asset")
class AssetEnvelopeStorageDirectivesTest {

    private static final String FILENAME = "report.txt";

    private static final Pattern BACKTICKED = Pattern.compile("`([A-Za-z][A-Za-z0-9-]*)`");

    private static Map<String, String> governed(AccessLevel access, Map<String, String> sourceHeaders) {
        return AssetResponseEnvelope.governedHeaders(FILENAME, access, sourceHeaders, Map.of(), false);
    }

    private static boolean carries(Map<String, String> headers, String name) {
        return headers.keySet().stream().anyMatch(name::equalsIgnoreCase);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "CDN-Cache-Control", "cdn-cache-control", "Cloudflare-CDN-Cache-Control", "Surrogate-Control",
            "Edge-Control", "Expires", "X-Accel-Expires", "Age"})
    @DisplayName("an authenticated asset keeps no field a cache obeys beside Cache-Control")
    void authenticatedAssetKeepsNoStorageDirective(String name) {
        // Arrange — the origin asks every cache it can address to store the protected asset
        Map<String, String> source = new LinkedHashMap<>();
        source.put(name, "max-age=600");
        source.put("Cache-Control", "public, max-age=600");

        // Act
        Map<String, String> governed = governed(AccessLevel.AUTHENTICATED, source);

        // Assert
        assertAll("the governed headers of a protected asset",
                () -> assertFalse(carries(governed, name),
                        () -> name + " would let a cache it targets store the asset despite no-store: " + governed),
                () -> assertEquals(AssetResponseEnvelope.NO_STORE, governed.get(AssetResponseEnvelope.CACHE_CONTROL)));
    }

    static Stream<String> namedStorageDirectives() {
        return StorageDirectiveHeaders.NAMED.stream().sorted();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("namedStorageDirectives")
    @DisplayName("an authenticated asset keeps no member of the named storage directives")
    void authenticatedAssetKeepsNoNamedStorageDirective(String name) {
        // Arrange — every member of the production set, so one added there is exercised here
        Map<String, String> source = Map.of(name, "max-age=600", "X-Trace", "kept");

        // Act
        Map<String, String> governed = governed(AccessLevel.AUTHENTICATED, source);

        // Assert
        assertAll("the governed headers of a protected asset",
                () -> assertFalse(carries(governed, name), () -> name + " survived: " + governed),
                () -> assertEquals("kept", governed.get("X-Trace"), "control: an ordinary header is kept"));
    }

    /** Every document that enumerates the origin-wide fields: its path, and the text that opens and closes the list. */
    static Stream<Arguments> originWideEnumerations() {
        return Stream.of(
                Arguments.of("doc/security-threat-model.adoc", "by which an answer binds the whole origin",
                        "that list is bounded by knowledge"),
                Arguments.of("doc/adr/0014-asset-serving-terminal-action.adoc",
                        "by which an answer binds the whole origin are stripped:", "The set is an enumeration"),
                Arguments.of("doc/architecture/terminal-actions-and-protocols.adoc", "and the origin-wide fields",
                        "hop-by-hop/framing"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("originWideEnumerations")
    @DisplayName("a document that enumerates the origin-wide statements names exactly the ones the envelope strips")
    void documentNamesTheOriginWideStatements(String path, String opens, String closes) throws Exception {
        // Arrange — the sentence of the document that enumerates the fields
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (!Files.exists(root.resolve(path))) {
            root = Objects.requireNonNull(root.getParent(), "no directory above the module holds " + path);
        }
        String document = Files.readString(root.resolve(path), StandardCharsets.UTF_8);
        int start = document.indexOf(opens);
        int end = document.indexOf(closes, start);
        assertTrue(start >= 0 && end > start, path + " no longer holds the origin-wide enumeration");

        // Act
        Set<String> documented = BACKTICKED.matcher(document.substring(start + opens.length(), end)).results()
                .map(match -> match.group(1).toLowerCase(Locale.ROOT)).collect(Collectors.toCollection(TreeSet::new));

        // Assert
        assertEquals(new TreeSet<>(AssetResponseEnvelope.ORIGIN_WIDE_STATEMENTS), documented,
                "the enumeration in " + path + " must match AssetResponseEnvelope.ORIGIN_WIDE_STATEMENTS");
    }

    static Stream<String> originWideStatements() {
        return AssetResponseEnvelope.ORIGIN_WIDE_STATEMENTS.stream().sorted();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("originWideStatements")
    @DisplayName("no asset keeps a member of the origin-wide statements")
    void assetKeepsNoMemberOfTheOriginWideStatements(String name) {
        // Arrange — every member of the production set, so one added there is exercised here
        Map<String, String> source = Map.of(name, "/", "X-Trace", "kept");

        // Act
        Map<String, String> governed = governed(AccessLevel.PUBLIC, source);

        // Assert
        assertAll("the governed headers of a public asset",
                () -> assertFalse(carries(governed, name), () -> name + " survived: " + governed),
                () -> assertEquals("kept", governed.get("X-Trace"), "control: an ordinary header is kept"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"GET", "HEAD", "GET,HEAD", "GET,POST", "POST,DELETE", ""})
    @DisplayName("the Allow value of an asset 405 names the served verbs the route admits")
    void allowNamesTheServedVerbsTheRouteAdmits(String routeMethods) {
        // Arrange
        Set<HttpMethod> routeAllowed = routeMethods.isEmpty() ? Set.of()
                : Arrays.stream(routeMethods.split(",")).map(HttpMethod::valueOf).collect(Collectors.toSet());
        String expected = Stream.of(HttpMethod.GET, HttpMethod.HEAD).filter(routeAllowed::contains)
                .map(Enum::name).collect(Collectors.joining(", "));

        // Act
        String allow = AssetResponseEnvelope.allowValueWithin(routeAllowed);

        // Assert
        assertAll("the Allow value within " + routeAllowed,
                () -> assertEquals(expected, allow),
                () -> assertEquals("GET, HEAD", AssetResponseEnvelope.ALLOWED_METHODS,
                        "control: the source's own value names both served verbs"));
    }

    @ParameterizedTest(name = "{0} within {1} is {2}")
    @CsvSource(delimiter = '|', value = {
            "GET, HEAD | GET,HEAD | GET, HEAD",
            "GET, HEAD | GET,POST | GET",
            "POST, DELETE | GET,POST | POST",
            "HEAD,GET,HEAD | GET,HEAD | HEAD, GET",
            "PURGE, get | GET | ''",
            "'' | GET | ''"})
    @DisplayName("an Allow value is narrowed to the verbs the route admits, and none is added")
    void allowValueIsNarrowedNeverWidened(String sourceAllow, String routeMethods, String expected) {
        // Arrange
        Set<HttpMethod> routeAllowed = Arrays.stream(routeMethods.split(",")).map(HttpMethod::valueOf)
                .collect(Collectors.toSet());

        // Act
        String allow = AssetResponseEnvelope.allowValueWithin(sourceAllow, routeAllowed);

        // Assert
        assertEquals(expected, allow);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"CDN-Cache-Control", "Surrogate-Control", "Expires"})
    @DisplayName("control: a public asset keeps the storage directives its origin sent")
    void publicAssetKeepsItsStorageDirectives(String name) {
        // Arrange
        String value = "max-age=" + Generators.integers(1, 9_999).next();

        // Act
        Map<String, String> governed = governed(AccessLevel.PUBLIC, Map.of(name, value));

        // Assert
        assertEquals(value, governed.get(name), "a public asset is the origin's to make cacheable");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "Service-Worker-Allowed", "service-worker-allowed", "Clear-Site-Data", "NEL", "Report-To",
            "Reporting-Endpoints", "Alt-Svc", "X-Accel-Redirect", "X-Sendfile"})
    @DisplayName("no asset keeps a field by which its source would bind the whole origin")
    void assetKeepsNoOriginWideStatement(String name) {
        // Arrange
        Map<String, String> source = Map.of(name, "/", "X-Trace", "kept");

        // Act
        Map<String, String> governed = governed(AccessLevel.PUBLIC, source);

        // Assert
        assertAll("the governed headers of a public asset",
                () -> assertFalse(carries(governed, name), () -> name + " speaks for the whole origin: " + governed),
                () -> assertEquals("kept", governed.get("X-Trace"), "control: an ordinary header is kept"));
    }

    @Test
    @DisplayName("control: an authenticated asset keeps a header that is no storage directive")
    void authenticatedAssetKeepsUnrelatedHeaders() {
        // Arrange — a name that merely resembles the targeted family, and plain metadata
        String trace = Generators.letterStrings(8, 16).next();
        Map<String, String> source = Map.of("X-Trace", trace, "ETag", "\"v1\"", "X-Cache-Controller", "yes");

        // Act
        Map<String, String> governed = governed(AccessLevel.AUTHENTICATED, source);

        // Assert
        assertAll("headers that say nothing about storing",
                () -> assertEquals(trace, governed.get("X-Trace")),
                () -> assertEquals("\"v1\"", governed.get("ETag")),
                () -> assertEquals("yes", governed.get("X-Cache-Controller"),
                        "only a name ending in -Cache-Control is a targeted field"));
    }
}
