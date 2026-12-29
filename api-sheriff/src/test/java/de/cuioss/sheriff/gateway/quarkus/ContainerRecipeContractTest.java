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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;


import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins two things an operator copies from this repository and no running test observes: how the
 * documented {@code docker run} recipes publish the management port, and which user the shipped
 * Dockerfiles declare.
 * <p>
 * <strong>The management port.</strong> The management interface carries no authentication, so a
 * recipe that publishes container port 9000 as {@code -p 9000:9000} hands the health payload and every
 * metric to whoever reaches the host. Every such publication in a listing block of {@code README.adoc}
 * and of the documents under {@code doc/} must therefore name the loopback address, and the image guide
 * must say why. Only listing blocks are read: prose may quote the unbound form to warn against it.
 * A publication is read in the spellings Docker and Compose accept: {@code -p} and {@code --publish},
 * with a space, an equals sign or nothing before the value, with or without quotes and a
 * {@code /tcp} suffix, a bare container port, and an entry of a Compose {@code ports:} list, with or
 * without a trailing comment.
 * <p>
 * <strong>What it does not see.</strong> A recipe that exposes the port without naming it:
 * {@code -P} / {@code --publish-all}, {@code --network host}, a port range that contains 9000, a value
 * continued on the next line, a Kubernetes {@code hostPort}, and anything outside a {@code ----} listing
 * block or outside an AsciiDoc document. None is used by a document today.
 * <p>
 * <strong>The image user.</strong> Kubernetes refuses an image whose {@code USER} is a name under
 * {@code securityContext.runAsNonRoot: true}, so every Dockerfile under {@code src/main/docker} must
 * declare a numeric user that is not root. The instruction is read without regard to case or
 * indentation, and from the last build stage alone: an earlier stage's user does not carry over.
 * <p>
 * The paths are resolved from the module's base directory, which is Surefire's working directory, as
 * {@link BuildParentContractTest} does.
 */
@DisplayName("Container recipes: the management port is published on loopback and the image user is numeric")
class ContainerRecipeContractTest {

    private static final Path REACTOR_ROOT = Path.of("..");
    private static final Path IMAGE_GUIDE = REACTOR_ROOT.resolve("doc/user/container-image.adoc");
    private static final Path DOCKERFILES = Path.of("src/main/docker");

    /** The value of a {@code -p} or {@code --publish} option, quotes included. */
    private static final Pattern PUBLISH_OPTION = Pattern
            .compile("(?<![\\w-])(?:--publish|-p)(?:\\s+|=)?([\"']?[\\w.:\\[\\]/]+[\"']?)");
    /** An entry of a Compose {@code ports:} list in its short form. */
    private static final Pattern COMPOSE_PORT_ENTRY = Pattern
            .compile("^\\s*-\\s+([\"']?[\\d.:\\[\\]/a-z]+[\"']?)\\s*(?:#.*)?$");
    private static final String MANAGEMENT_PORT = "9000";
    private static final List<String> LOOPBACK_BINDS = List.of("127.0.0.1:", "[::1]:");
    private static final String LISTING_DELIMITER = "----";
    private static final String NO_USER = "<none>";
    private static final Pattern USER_INSTRUCTION = Pattern.compile("(?i)^\\s*USER\\s+(\\S+)\\s*$");
    private static final Pattern NUMERIC_NON_ROOT_USER = Pattern.compile("[1-9][0-9]*(:[0-9]+)?");

    /** The documents whose recipes publish the management port today; each must still be read. */
    private static final List<String> RECIPE_DOCUMENTS = List.of(
            "README.adoc", "doc/user/container-image.adoc", "doc/user/context-path.adoc");

    @Test
    @DisplayName("Every documented recipe publishes the management port on the loopback address")
    void recipesPublishTheManagementPortOnLoopback() throws Exception {
        List<String> publications = new ArrayList<>();
        List<String> unbound = new ArrayList<>();
        for (Path document : documents()) {
            for (String publication : managementPublications(Files.readAllLines(document, StandardCharsets.UTF_8))) {
                String located = REACTOR_ROOT.relativize(document) + ": " + publication;
                publications.add(located);
                if (!isLoopbackBound(publication)) {
                    unbound.add(located);
                }
            }
        }

        assertAll("the management-port publications of the documented recipes",
                () -> assertEquals(List.of(), RECIPE_DOCUMENTS.stream()
                                .filter(name -> publications.stream().noneMatch(found -> found.startsWith(name + ": ")))
                                .toList(),
                        "control: each of these documents holds at least one publication this test read"),
                () -> assertEquals(List.of(), unbound, "the management interface carries no authentication, so a "
                        + "recipe must publish container port 9000 as -p 127.0.0.1:<port>:9000, never on every "
                        + "host interface"));
    }

    @Test
    @DisplayName("The image guide states that the management port carries no authentication")
    void imageGuideStatesTheMissingAuthentication() throws Exception {
        String guide = Files.readString(IMAGE_GUIDE, StandardCharsets.UTF_8);

        assertTrue(guide.contains("The management interface carries no authentication"),
                "doc/user/container-image.adoc must tell the operator that port 9000 is unauthenticated, beside "
                        + "the recipes that publish it");
    }

    @Test
    @DisplayName("The publication check finds every spelling of a published port 9000 in a listing block")
    void publicationSpellingControl() {
        List<String> block = List.of(LISTING_DELIMITER,
                "docker run -p 8443:8443 -p 9000:9000 \\",
                "  -p 127.0.0.1:9000:9000 -p 9443:9000 -p 0.0.0.0:9000:9000 -p 19000:90000 \\",
                "  --publish 9001:9000 --publish=9002:9000 -p9003:9000 -p=9004:9000 -p 9000 \\",
                "  -p \"9005:9000\" -p 9006:9000/tcp -p [::]:9007:9000 -p [::1]:9008:9000 -p 9000:8080",
                "    ports:",
                "      - \"9009:9000\"",
                "      - \"127.0.0.1:9000:9000\"",
                "      - \"9011:9000\" # management",
                "      - 8443:8443",
                LISTING_DELIMITER,
                "prose quoting `-p 9010:9000` outside a listing block");

        List<String> found = managementPublications(block);

        assertEquals(List.of("9000:9000", "127.0.0.1:9000:9000", "9443:9000", "0.0.0.0:9000:9000", "9001:9000",
                        "9002:9000", "9003:9000", "9004:9000", "9000", "9005:9000", "9006:9000", "[::]:9007:9000",
                        "[::1]:9008:9000", "9009:9000", "127.0.0.1:9000:9000", "9011:9000"), found,
                "every publication of container port 9000 in the listing block, and nothing else: not port "
                        + "90000, not host port 9000 mapped to another container port, not the prose line");
    }

    @Test
    @DisplayName("The loopback check accepts a loopback address alone")
    void loopbackControl() {
        assertAll(
                () -> assertTrue(isLoopbackBound("127.0.0.1:9000:9000")),
                () -> assertTrue(isLoopbackBound("127.0.0.1:9443:9000")),
                () -> assertTrue(isLoopbackBound("[::1]:9000:9000")),
                () -> assertFalse(isLoopbackBound("9000:9000"), "no host address means every interface"),
                () -> assertFalse(isLoopbackBound("9000"), "a bare container port is published on every interface"),
                () -> assertFalse(isLoopbackBound("9443:9000")),
                () -> assertFalse(isLoopbackBound("0.0.0.0:9000:9000")),
                () -> assertFalse(isLoopbackBound("[::]:9000:9000")),
                () -> assertFalse(isLoopbackBound("127.0.0.10:9000:9000"), "another address that starts alike"));
    }

    @Test
    @DisplayName("Every shipped Dockerfile declares a numeric user that is not root")
    void dockerfilesDeclareANumericNonRootUser() throws Exception {
        List<String> declared = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        try (Stream<Path> files = Files.list(DOCKERFILES)) {
            for (Path dockerfile : files.filter(file -> file.getFileName().toString().startsWith("Dockerfile")).toList()) {
                String last = finalUserOf(Files.readAllLines(dockerfile, StandardCharsets.UTF_8));
                declared.add(dockerfile.getFileName() + ": " + last);
                if (!isNumericNonRootUser(last)) {
                    refused.add(dockerfile.getFileName() + ": USER " + last);
                }
            }
        }

        assertAll("the user each Dockerfile leaves the image with",
                () -> assertTrue(declared.stream().anyMatch(entry -> entry.startsWith("Dockerfile.native: ")),
                        () -> "control: the production Dockerfile was read — found " + declared),
                () -> assertEquals(List.of(), refused, "the last USER of a Dockerfile must be a numeric uid other "
                        + "than 0: Kubernetes refuses a named user under runAsNonRoot, and an image without a "
                        + "USER runs as root"));
    }

    @Test
    @DisplayName("The user check accepts a numeric uid and rejects a name, root and a missing instruction")
    void userCheckControl() {
        assertAll(
                () -> assertTrue(isNumericNonRootUser("65532:65532")),
                () -> assertTrue(isNumericNonRootUser("1001")),
                () -> assertFalse(isNumericNonRootUser("nonroot"), "a name cannot be proven non-root"),
                () -> assertFalse(isNumericNonRootUser("nonroot:nonroot")),
                () -> assertFalse(isNumericNonRootUser("0"), "uid 0 is root"),
                () -> assertFalse(isNumericNonRootUser("0:0")),
                () -> assertFalse(isNumericNonRootUser(NO_USER)),
                () -> assertFalse(isNumericNonRootUser("${UID}"), "a variable cannot be proven non-root"),
                () -> assertEquals("65532:65532",
                        finalUserOf(List.of("FROM base", "# USER root", "USER 1001", "COPY a b", "USER 65532:65532"))),
                () -> assertEquals("root", finalUserOf(List.of("FROM base", "USER 1001", "user root")),
                        "the instruction is read whatever its case"),
                () -> assertEquals("0", finalUserOf(List.of("FROM base", "USER 1001", "  USER 0")),
                        "and whatever its indentation"),
                () -> assertEquals(NO_USER, finalUserOf(List.of("FROM build AS build", "USER 1001", "from runtime", "COPY a b")),
                        "the user of an earlier stage does not carry over to the last one"),
                () -> assertEquals(NO_USER, finalUserOf(List.of("FROM scratch AS build", "USER 1001", "FROM\tscratch")),
                        "a tab after FROM starts a stage as a space does"),
                () -> assertEquals("1001", finalUserOf(List.of("FROM base", "USER 1001", "FROMAGE 1")),
                        "a word that only starts with FROM starts none"));
    }

    /** README.adoc and every AsciiDoc document under doc/, the ADRs included. */
    private static List<Path> documents() throws IOException {
        List<Path> documents = new ArrayList<>();
        documents.add(REACTOR_ROOT.resolve("README.adoc"));
        try (Stream<Path> tree = Files.walk(REACTOR_ROOT.resolve("doc"))) {
            documents.addAll(tree.filter(file -> file.getFileName().toString().endsWith(".adoc")).toList());
        }
        return documents;
    }

    /** The value of every publication of container port 9000 on a line inside a listing block. */
    private static List<String> managementPublications(List<String> lines) {
        List<String> publications = new ArrayList<>();
        boolean inListing = false;
        for (String line : lines) {
            if (LISTING_DELIMITER.equals(line.strip())) {
                inListing = !inListing;
            } else if (inListing) {
                publishedValuesOf(line).stream()
                        .filter(ContainerRecipeContractTest::publishesTheManagementPort)
                        .forEach(publications::add);
            }
        }
        return publications;
    }

    /** The port mappings one line declares, as an option of {@code docker run} or as a Compose list entry. */
    private static List<String> publishedValuesOf(String line) {
        List<String> values = new ArrayList<>();
        Matcher option = PUBLISH_OPTION.matcher(line);
        while (option.find()) {
            values.add(unquoted(option.group(1)));
        }
        Matcher entry = COMPOSE_PORT_ENTRY.matcher(line);
        if (entry.matches()) {
            values.add(unquoted(entry.group(1)));
        }
        return values;
    }

    private static String unquoted(String value) {
        String bare = value.replace("\"", "").replace("'", "");
        int protocol = bare.indexOf('/');
        return protocol < 0 ? bare : bare.substring(0, protocol);
    }

    /** Whether the container port of a mapping, its last part, is the management port. */
    private static boolean publishesTheManagementPort(String mapping) {
        return MANAGEMENT_PORT.equals(mapping.substring(mapping.lastIndexOf(':') + 1));
    }

    private static boolean isLoopbackBound(String mapping) {
        return LOOPBACK_BINDS.stream().anyMatch(mapping::startsWith);
    }

    /** The last {@code USER} of the last build stage, or {@link #NO_USER} when that stage declares none. */
    private static String finalUserOf(List<String> dockerfileLines) {
        String user = NO_USER;
        for (String line : dockerfileLines) {
            Matcher instruction = USER_INSTRUCTION.matcher(line);
            if (startsABuildStage(line)) {
                user = NO_USER;
            } else if (instruction.matches()) {
                user = instruction.group(1);
            }
        }
        return user;
    }

    /** Whether a line is a {@code FROM} instruction, whatever its case and the whitespace after it. */
    private static boolean startsABuildStage(String line) {
        String instruction = line.strip();
        return instruction.length() > 4 && instruction.regionMatches(true, 0, "FROM", 0, 4)
                && Character.isWhitespace(instruction.charAt(4));
    }

    private static boolean isNumericNonRootUser(String user) {
        return NUMERIC_NON_ROOT_USER.matcher(user).matches();
    }
}
