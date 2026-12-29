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
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;


import de.cuioss.sheriff.gateway.config.NeutralPolicyConfigSource;
import de.cuioss.sheriff.gateway.config.model.EdgeHardeningConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Machine-asserts one half of the artifact-purity invariant: <strong>the packaged
 * {@code application.properties} declares no {@code %}-profile key</strong>. The shipped artifact
 * describes the product, not the harness that tests it — a {@code %it.} or {@code %dev.} branch puts
 * test material (in this repository's history, an integration-test truststore path <em>and its
 * password literal</em>) inside the file every production deployment receives, and it means the
 * configuration the tests exercise is not the configuration production runs.
 * <p>
 * <strong>Two details in this guard are load-bearing and must survive any refactoring.</strong>
 * <ul>
 * <li>It resolves the <em>packaged</em> file by path — {@code target/classes/application.properties}
 * — deliberately <em>not</em> through {@code getResourceAsStream("/application.properties")}. On the
 * Surefire classpath {@code target/test-classes} precedes {@code target/classes}, so the resource
 * call returns {@code src/test/resources/application.properties} instead: the guard would assert
 * against the test-profile file and pass green while the shipped artifact regressed. The
 * regular-file precondition below is the paired safeguard — a build-layout change fails loudly
 * rather than letting the guard pass over a file that is not there.</li>
 * <li>It keys on the <em>key</em>, never on "the line contains {@code %}".
 * {@code quarkus.log.file.format} legitimately carries {@code %d}, {@code %-5p} and {@code %s%e%n}
 * in its <em>value</em>, so a naive contains-check would false-positive on it forever and the guard
 * would be disabled within a week.</li>
 * </ul>
 * <p>
 * <strong>This guard is necessary but not sufficient, and a green result must not be over-read.</strong>
 * It sees {@code %}-prefixed keys in one file and nothing else. An <em>unprefixed</em> but
 * test-shaped key passes it while breaching the same intent — a {@code quarkus.tls.benchmark-idp.*}
 * bucket naming a benchmark-specific trust profile, or an IT-only issuer on the token extension's
 * namespace, are keys no production deployment has any use for, yet neither starts with {@code %}.
 * That is precisely why the {@code benchmark-idp} bucket was <em>relocated to the deployment that
 * names it</em> rather than merely un-prefixed: un-prefixing would have satisfied this guard while
 * leaving the test material in the shipped file. The second clause of the invariant — nothing
 * test-shaped in the shipped file, in any spelling — remains enforced by review. See
 * {@code doc/development/README.adoc}, section "Artifact Purity: No Test-Shaped Configuration in the
 * Shipped File".
 * <p>
 * The class also guards one packaging fact the native integration tests cannot observe: that
 * {@code quarkus.native.resources.includes} covers the built-in portal template. Of the same key it
 * guards that no glob matches a certificate, key or key-store file, and of
 * {@code quarkus.native.builder-image} that the image is pinned by tag and digest. It guards that
 * Quarkus' built-in HTTP server meters stay switched off.
 * <p>
 * And it guards the connection cap of the terminated listener: the shipped file must declare
 * {@code quarkus.http.limits.max-connections} at the value its derivation gives — twice the default
 * {@code edge_hardening.admission_cap}, so the cap lies above admission — because Quarkus applies no cap
 * at all when the key is absent.
 * Deleting the key turns this class red; {@code MainListenerConnectionCapTest} proves the key acts on
 * the listener.
 * <p>
 * For the management interface it guards the header-block and body keys the shipped file sets and the
 * idle-reap key it leaves unset, {@code quarkus.management.idle-timeout}, so that listener keeps the Quarkus
 * default idle reap.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@DisplayName("Shipped application.properties: artifact purity and native resource includes")
class ShippedApplicationPropertiesTest {

    /**
     * The PACKAGED file, resolved relative to the module basedir — Surefire's working directory. Not
     * {@code src/main/resources/...}: the packaged copy is what the artifact actually carries, so a
     * resource-filtering or profile-driven build step that reintroduced a branch would still be
     * caught here.
     */
    private static final Path PACKAGED_APPLICATION_PROPERTIES = Path.of("target/classes/application.properties");

    private static final String NATIVE_RESOURCE_INCLUDES = "quarkus.native.resources.includes";

    private static final String NATIVE_BUILDER_IMAGE = "quarkus.native.builder-image";

    private static final String HTTP_SERVER_BINDER = "quarkus.micrometer.binder.http-server.enabled";

    /** An image reference carrying a tag and the digest that tag is pinned to. */
    private static final Pattern DIGEST_PINNED_REFERENCE = Pattern
            .compile("[a-z0-9][a-z0-9._/-]*:[A-Za-z0-9._-]+@sha256:[0-9a-f]{64}");

    /** The file types the gateway ships as a native resource: its schemas and the portal page. */
    private static final List<String> SHIPPED_RESOURCE_TYPES = List.of(".json", ".html");

    /** Classpath locations of key material, at the root and below it, in the usual spellings. */
    private static final List<String> KEY_MATERIAL_RESOURCES = List.of(
            "server.p12", "certificates/server.p12", "a/b/keystore.p12",
            "ca.crt", "certificates/ca.crt",
            "server.key", "certificates/server.key",
            "tls.pem", "certificates/tls.pem",
            "trust.jks", "certificates/trust.jks",
            "store.pfx", "certificates/store.pfx");

    private static final String MAX_CONNECTIONS = "quarkus.http.limits.max-connections";

    private static final String MANAGEMENT_MAX_HEADER_SIZE = "quarkus.management.limits.max-header-size";

    private static final String MANAGEMENT_MAX_BODY_SIZE = "quarkus.management.limits.max-body-size";

    private static final String MANAGEMENT_IDLE_TIMEOUT = "quarkus.management.idle-timeout";

    /** The shipped connection cap as a multiple of the default admission cap (the documented headroom). */
    private static final int CONNECTION_CAP_HEADROOM_FACTOR = 2;

    /** The built-in portal template's classpath location, as loaded by {@code PortalRenderer.builtIn()}. */
    private static final String BUILT_IN_PORTAL_TEMPLATE = "portal/portal.html";

    @Test
    @DisplayName("The packaged file declares no %-profile key")
    void packagedFileDeclaresNoProfileKey() throws Exception {
        assertTrue(Files.isRegularFile(PACKAGED_APPLICATION_PROPERTIES),
                () -> "expected the packaged properties file at " + PACKAGED_APPLICATION_PROPERTIES.toAbsolutePath()
                        + " (module basedir is Surefire's working directory). It is missing, so this guard would "
                        + "otherwise assert over nothing — fix the build layout rather than relaxing the guard, and "
                        + "do NOT reach for getResourceAsStream(\"/application.properties\"): target/test-classes "
                        + "precedes target/classes on the test classpath, so that call resolves the TEST properties "
                        + "file and the guard would pass green against the wrong artifact.");

        List<String> offendingKeys = profileKeysIn(Files.readAllLines(PACKAGED_APPLICATION_PROPERTIES));

        assertTrue(offendingKeys.isEmpty(),
                () -> "the shipped artifact declares " + offendingKeys.size() + " %-profile key(s): " + offendingKeys
                        + ". The shipped application.properties describes the product, not the harness that tests "
                        + "it — a profile branch ships test material to every production deployment and means the "
                        + "configuration the tests exercise is not the one production runs. Remove each key by the "
                        + "shape that fits: delete it outright when the product never reads that surface, relocate "
                        + "it to the deployment that names it when the material is genuinely needed, or flip the "
                        + "shipped default when the branch existed only to correct a default that was wrong "
                        + "unconfigured. Do NOT delete a branch while leaving the default it was correcting. See "
                        + "doc/development/README.adoc, section \"Artifact Purity: No Test-Shaped Configuration in "
                        + "the Shipped File\".");
    }

    /**
     * The built-in portal template is loaded from the classpath at runtime by the standalone portal
     * renderer, so nothing at build time records it and the native image carries it only through
     * {@code quarkus.native.resources.includes}. The native integration tests run with an operator
     * {@code template_dir} and cannot observe the built-in file, so its inclusion is asserted here.
     */
    @Test
    @DisplayName("The native resource includes cover the built-in portal template")
    void nativeResourceIncludesCoverBuiltInPortalTemplate() throws Exception {
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(PACKAGED_APPLICATION_PROPERTIES, StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }
        String includes = shipped.getProperty(NATIVE_RESOURCE_INCLUDES, "");

        assertTrue(Files.isRegularFile(Path.of("target/classes").resolve(BUILT_IN_PORTAL_TEMPLATE)),
                () -> "expected the packaged built-in portal template at target/classes/" + BUILT_IN_PORTAL_TEMPLATE);
        assertTrue(anyGlobMatches(includes, BUILT_IN_PORTAL_TEMPLATE),
                () -> NATIVE_RESOURCE_INCLUDES + "=" + includes + " includes no glob matching "
                        + BUILT_IN_PORTAL_TEMPLATE + " — the native image would boot without the built-in portal "
                        + "template, and PortalRenderer.builtIn() would refuse startup there");
    }

    /**
     * The terminated listener's connection cap. Quarkus bounds open connections only when
     * {@code quarkus.http.limits.max-connections} is set, so an absent key is an unbounded listener.
     * The value is derived rather than chosen: it is a multiple of the default admission cap, so on
     * HTTP/1.1, where one request needs one connection, admission has room to answer its {@code 503}
     * while a connection slot remains. The headroom is not a guarantee: enough idle keep-alive
     * connections can still fill the cap (see the Connection cap row of
     * {@code doc/user/edge-security.adoc}).
     */
    @Test
    @DisplayName("The packaged file caps the terminated listener's open connections above the default admission cap")
    void packagedFileDeclaresTheConnectionCap() throws Exception {
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(PACKAGED_APPLICATION_PROPERTIES, StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }

        String declared = shipped.getProperty(MAX_CONNECTIONS);

        assertAll("the connection cap of the terminated listener",
                () -> assertNotNull(declared, () -> MAX_CONNECTIONS + " is not declared in the shipped "
                        + "application.properties, so Quarkus applies no connection cap and the terminated "
                        + "listener holds any number of connections open"),
                () -> assertTrue(Integer.parseInt(declared) > EdgeHardeningConfig.DEFAULT_ADMISSION_CAP,
                        () -> "the cap " + declared + " must lie above the default edge_hardening.admission_cap "
                                + EdgeHardeningConfig.DEFAULT_ADMISSION_CAP + ", or on HTTP/1.1 the cap closes "
                                + "connections before admission can answer 503"),
                () -> assertEquals(String.valueOf(CONNECTION_CAP_HEADROOM_FACTOR
                                * EdgeHardeningConfig.DEFAULT_ADMISSION_CAP), declared,
                        "the cap is the documented multiple of the default edge_hardening.admission_cap"),
                () -> assertEquals("4096", declared,
                        "the literal value the Connection cap row of doc/user/edge-security.adoc and the "
                                + "nofile advice derived from it document"));
    }

    /**
     * The management interface's header-block bound. No {@code HttpServerConfigCustomizer} reaches the
     * management listener, so {@code quarkus.management.limits.max-header-size} is the one way to bound it,
     * and without the key the listener keeps the Quarkus default of 20 KiB. It is held at the main
     * listener's 16 KiB; {@code ManagementListenerTransportTest} proves the key acts on the listener.
     */
    @Test
    @DisplayName("The packaged file bounds the management interface's header block at the main listener's 16 KiB")
    void packagedFileDeclaresTheManagementHeaderBlockBound() throws Exception {
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(PACKAGED_APPLICATION_PROPERTIES, StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }

        assertEquals("16K", shipped.getProperty(MANAGEMENT_MAX_HEADER_SIZE),
                () -> MANAGEMENT_MAX_HEADER_SIZE + " must stay declared at 16K in the shipped application.properties, "
                        + "or the management listener keeps the 20 KiB Quarkus default above the main listener's bound");
    }

    /**
     * The management interface's body bound. No management route reads a request body, so without
     * {@code quarkus.management.limits.max-body-size} the body handler on every management route would
     * buffer up to the 10 MiB Quarkus default for nothing. It is held at 32 KiB, the smallest power of two
     * above every body the form and chunk bounds must see to answer on their own terms;
     * {@code ManagementListenerTransportTest} proves the key acts on the listener.
     */
    @Test
    @DisplayName("The packaged file bounds the management interface's request body at 32 KiB")
    void packagedFileDeclaresTheManagementBodyBound() throws Exception {
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(PACKAGED_APPLICATION_PROPERTIES, StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }

        assertEquals("32K", shipped.getProperty(MANAGEMENT_MAX_BODY_SIZE),
                () -> MANAGEMENT_MAX_BODY_SIZE + " must stay declared at 32K in the shipped application.properties, "
                        + "or every management route buffers a request body up to the 10 MiB Quarkus default");
    }

    /**
     * The access log's shipped defaults (ADR-0088): off, with the gateway's fixed pattern. These are the
     * values in force when {@code NeutralPolicyConfigSource} projects nothing, so the default must be off
     * and the pattern must be the one definition the source projects — a shipped {@code true}, or a
     * pattern drifting from {@link NeutralPolicyConfigSource#ACCESS_LOG_LINE_PATTERN}, turns this red.
     */
    @Test
    @DisplayName("The packaged file ships the access log off, with the gateway's fixed pattern")
    void packagedFileShipsTheAccessLogOffWithTheFixedPattern() throws Exception {
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(PACKAGED_APPLICATION_PROPERTIES, StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }

        assertAll("the shipped access-log defaults",
                () -> assertEquals("false", shipped.getProperty(NeutralPolicyConfigSource.ACCESS_LOG_ENABLED),
                        "the access log must ship off: gateway.yaml's access_log.enabled is the one switch"),
                () -> assertEquals(NeutralPolicyConfigSource.ACCESS_LOG_LINE_PATTERN,
                        shipped.getProperty(NeutralPolicyConfigSource.ACCESS_LOG_PATTERN),
                        "the shipped pattern must be the one the projection writes, or a boot without a readable "
                                + "gateway.yaml would log a different line"));
    }

    /**
     * The management interface's idle reap. {@code quarkus.management.idle-timeout} is not part of the
     * {@code quarkus.management.limits.*} family the shipped file bounds the management listener through,
     * and the shipped file leaves it unset, so the listener runs with the Quarkus default unless the
     * deployment sets the key. The control reads the header-block key the file does set from the same
     * loaded properties, so an empty or unread file cannot pass the absence assertion.
     */
    @Test
    @DisplayName("The packaged file leaves the management interface's idle reap at the Quarkus default")
    void packagedFileSetsNoManagementIdleTimeout() throws Exception {
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(PACKAGED_APPLICATION_PROPERTIES, StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }

        assertAll("the management interface's idle reap",
                () -> assertNotNull(shipped.getProperty(MANAGEMENT_MAX_HEADER_SIZE),
                        () -> "control: the loaded file must carry " + MANAGEMENT_MAX_HEADER_SIZE
                                + ", or the absence below is read from a file that was not loaded"),
                () -> assertNull(shipped.getProperty(MANAGEMENT_IDLE_TIMEOUT),
                        () -> MANAGEMENT_IDLE_TIMEOUT + " is declared in the shipped application.properties, so"
                                + " the management interface no longer reaps idle connections at the Quarkus"
                                + " default the EdgeHardeningOptions documentation states"));
    }

    /**
     * The image bakes in no certificate and no key ({@code doc/user/container-image.adoc}). A
     * certificate or key glob in {@code quarkus.native.resources.includes} would copy any such file that
     * ever reached the classpath, from this module or from a dependency, into the executable, so the
     * list must match none of the usual spellings at any depth. The control below shows that the matcher
     * does report such a glob.
     */
    @Test
    @DisplayName("The native resource includes match no certificate, key or key-store file")
    void nativeResourceIncludesMatchNoKeyMaterial() throws Exception {
        String includes = shipped().getProperty(NATIVE_RESOURCE_INCLUDES, "");

        List<String> matched = KEY_MATERIAL_RESOURCES.stream()
                .filter(resource -> anyGlobMatches(includes, resource))
                .toList();

        assertAll("the globs of " + NATIVE_RESOURCE_INCLUDES + "=" + includes,
                () -> assertFalse(includes.isBlank(), "control: the key is declared, so the list read is the shipped one"),
                () -> assertEquals(List.of(), matched, "a glob that matches key material would bake any such file "
                        + "on the classpath into the native image, against the guarantee that the image carries "
                        + "no certificate"),
                () -> assertEquals(List.of(), globsOfOtherTypes(includes), "every glob must end in one of the "
                        + "file types the gateway ships as a resource, " + SHIPPED_RESOURCE_TYPES + ": a list of "
                        + "forbidden spellings cannot name every key-store type, a list of allowed ones can"));
    }

    @Test
    @DisplayName("The type check accepts the shipped file types alone")
    void resourceTypeControl() {
        assertAll(
                () -> assertEquals(List.of(), globsOfOtherTypes("schema/*.json,portal/*.html")),
                () -> assertEquals(List.of("tls/*.p12", "certs/**", "**/*.P12", "keys/*.der", "**/*"),
                        globsOfOtherTypes("schema/*.json,tls/*.p12,certs/**, **/*.P12 ,keys/*.der,**/*"),
                        "another key-store type, another case and a glob without a file type are all reported"),
                () -> assertEquals(List.of("a.json.key"), globsOfOtherTypes("a.json.key"),
                        "the type is the end of the glob, not a part of it"));
    }

    @Test
    @DisplayName("The key-material matcher reports the globs the shipped list once carried")
    void keyMaterialMatcherControl() {
        String formerIncludes = "**/*.p12,**/*.crt,**/*.key,schema/*.json";
        assertAll(
                () -> assertTrue(anyGlobMatches(formerIncludes, "certificates/server.p12")),
                () -> assertTrue(anyGlobMatches(formerIncludes, "certificates/ca.crt")),
                () -> assertTrue(anyGlobMatches(formerIncludes, "certificates/server.key")),
                () -> assertFalse(anyGlobMatches("schema/*.json,portal/*.html", "certificates/server.key")));
    }

    /**
     * With {@code quarkus.native.container-build=true} the builder image compiles the executable the
     * release lane signs. A tag can be moved at the registry, so the reference carries the digest as well,
     * as the runtime base image and every workflow action do.
     */
    @Test
    @DisplayName("The native builder image is pinned by tag and digest")
    void nativeBuilderImageIsPinnedByDigest() throws Exception {
        String builderImage = shipped().getProperty(NATIVE_BUILDER_IMAGE, "");

        assertTrue(isDigestPinned(builderImage),
                () -> NATIVE_BUILDER_IMAGE + "=" + builderImage + " must name the image as <name>:<tag>@sha256:<64 hex>, "
                        + "or the image that compiles the released executable is whatever the tag serves that day. "
                        + "Move the pin with .claude/skills/release/check-image-pins.py --write");
    }

    @Test
    @DisplayName("The digest-pin check accepts a tag with a digest and rejects a tag alone")
    void digestPinControl() {
        String image = "quay.io/quarkus/ubi9-quarkus-mandrel-builder-image";
        assertAll(
                () -> assertTrue(isDigestPinned(image + ":jdk-25@sha256:" + "a".repeat(64))),
                () -> assertFalse(isDigestPinned(image + ":jdk-25"), "a tag alone is mutable"),
                () -> assertFalse(isDigestPinned(image + "@sha256:" + "a".repeat(64)), "a digest without its tag is unreadable"),
                () -> assertFalse(isDigestPinned(image + ":jdk-25@sha256:" + "a".repeat(63)), "a short digest is no digest"),
                () -> assertFalse(isDigestPinned("")));
    }

    /**
     * Quarkus' built-in HTTP server meters label a request with its raw path and query string on this
     * gateway's one catch-all route, so the shipped file switches the binder off.
     * {@code ManagementMetricsRequestLabelTest} proves on a live gateway that the key acts.
     */
    @Test
    @DisplayName("The packaged file switches Quarkus' built-in HTTP server meters off")
    void packagedFileSwitchesTheHttpServerBinderOff() throws Exception {
        assertEquals("false", shipped().getProperty(HTTP_SERVER_BINDER),
                () -> HTTP_SERVER_BINDER + " must stay declared false in the shipped application.properties, or "
                        + "http.server.requests publishes the raw path and query string of requests as its uri label");
    }

    private static Properties shipped() throws IOException {
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(PACKAGED_APPLICATION_PROPERTIES, StandardCharsets.UTF_8)) {
            shipped.load(reader);
        }
        return shipped;
    }

    private static boolean isDigestPinned(String reference) {
        return DIGEST_PINNED_REFERENCE.matcher(reference).matches();
    }

    @Test
    @DisplayName("The include matcher accepts a covering glob and rejects a non-covering one")
    void includeMatcherControl() {
        assertAll(
                () -> assertTrue(anyGlobMatches("schema/*.json,portal/*.html", BUILT_IN_PORTAL_TEMPLATE)),
                () -> assertFalse(anyGlobMatches("**/*.p12,schema/*.json,templates/*.html", BUILT_IN_PORTAL_TEMPLATE)),
                () -> assertFalse(anyGlobMatches("", BUILT_IN_PORTAL_TEMPLATE)));
    }

    /** The globs of a comma-separated include list that do not end in a shipped resource type. */
    private static List<String> globsOfOtherTypes(String commaSeparatedGlobs) {
        return Arrays.stream(commaSeparatedGlobs.split(","))
                .map(String::strip)
                .filter(glob -> !glob.isEmpty())
                .filter(glob -> SHIPPED_RESOURCE_TYPES.stream().noneMatch(glob::endsWith))
                .toList();
    }

    private static boolean anyGlobMatches(String commaSeparatedGlobs, String resource) {
        Path candidate = Path.of(resource);
        return Arrays.stream(commaSeparatedGlobs.split(","))
                .map(String::strip)
                .filter(glob -> !glob.isEmpty())
                .anyMatch(glob -> FileSystems.getDefault().getPathMatcher("glob:" + glob).matches(candidate));
    }

    /**
     * Matched positive/negative control over the detector itself. Without it the primary assertion
     * above is unfalsifiable-by-inspection: it is green today because the file is clean, and it would
     * be equally green if the key extraction were broken and flagged nothing at all.
     */
    @Test
    @DisplayName("The detector flags a %-profile KEY and ignores % inside a value")
    void detectorFlagsProfileKeysAndIgnoresPercentInsideValues() {
        List<String> lines = List.of(
                "# a comment naming %it.sheriff.token.issuers.it-static.url",
                "! a bang comment naming %dev.quarkus.log.file.enabled",
                "",
                "quarkus.log.file.format=%d{yyyy-MM-dd HH:mm:ss,SSS z} %-5p [%c{3.}] (%t) %s%e%n",
                "quarkus.arc.exclude-types=de.cuioss.sheriff.token.quarkus.health.*",
                "quarkus.log.file.path=${LOG_FILE_PATH:/quarkus.log}",
                "%it.sheriff.token.issuers.it-static.url=https://keycloak:8443/realms/it",
                "%dev.quarkus.log.file.enabled:false");

        List<String> offendingKeys = profileKeysIn(lines);

        assertEquals(
                List.of("%it.sheriff.token.issuers.it-static.url", "%dev.quarkus.log.file.enabled"), offendingKeys,
                "the detector must flag a %-profile key whichever separator declares it, must not be fooled by a "
                        + "% inside a VALUE (quarkus.log.file.format) or inside a comment, and must not truncate a "
                        + "key at a colon that belongs to the value (quarkus.log.file.path)");
    }

    /**
     * The {@code %}-profile-prefixed keys among the supplied property lines, in file order. Blank
     * lines and both comment forms the properties format accepts ({@code #} and {@code !}) are
     * skipped.
     */
    private static List<String> profileKeysIn(List<String> lines) {
        return lines.stream()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#") && !line.startsWith("!"))
                .map(ShippedApplicationPropertiesTest::keyOf)
                .filter(key -> key.startsWith("%"))
                .toList();
    }

    /**
     * The key of a property line: everything before the first UNESCAPED {@code =} or {@code :}, or
     * the whole line when it carries no separator. A backslash escapes the following character, so a
     * key may legitimately contain {@code \=} or {@code \:}.
     */
    private static String keyOf(String line) {
        int index = 0;
        while (index < line.length()) {
            char current = line.charAt(index);
            if (current == '\\') {
                index += 2;
            } else if (current == '=' || current == ':') {
                return line.substring(0, index).strip();
            } else {
                index++;
            }
        }
        return line.strip();
    }
}
