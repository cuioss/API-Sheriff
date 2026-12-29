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
 * <p>
 * <strong>The image user.</strong> Kubernetes refuses an image whose {@code USER} is a name under
 * {@code securityContext.runAsNonRoot: true}, so every Dockerfile under {@code src/main/docker} must
 * declare a numeric user that is not root.
 * <p>
 * The paths are resolved from the module's base directory, which is Surefire's working directory, as
 * {@link BuildParentContractTest} does.
 */
@DisplayName("Container recipes: the management port is published on loopback and the image user is numeric")
class ContainerRecipeContractTest {

    private static final Path REACTOR_ROOT = Path.of("..");
    private static final Path IMAGE_GUIDE = REACTOR_ROOT.resolve("doc/user/container-image.adoc");
    private static final Path DOCKERFILES = Path.of("src/main/docker");

    /** A {@code -p} publication of container port 9000, capturing everything before that port. */
    private static final Pattern MANAGEMENT_PUBLICATION = Pattern.compile("-p\\s+(\\S*):9000(?![0-9])");
    private static final String LOOPBACK_BIND = "127.0.0.1:";
    private static final String LISTING_DELIMITER = "----";
    private static final Pattern USER_INSTRUCTION = Pattern.compile("^USER\\s+(\\S+)\\s*$");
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
    @DisplayName("The publication check accepts a loopback bind and rejects every other form")
    void publicationCheckControl() {
        List<String> block = List.of(LISTING_DELIMITER,
                "docker run -p 8443:8443 -p 9000:9000 \\",
                "  -p 127.0.0.1:9000:9000 -p 9443:9000 -p 0.0.0.0:9000:9000 -p 19000:90000 \\",
                LISTING_DELIMITER,
                "prose quoting `-p 9001:9000` outside a listing block");

        List<String> found = managementPublications(block);

        assertAll(
                () -> assertEquals(List.of("-p 9000:9000", "-p 127.0.0.1:9000:9000", "-p 9443:9000",
                                "-p 0.0.0.0:9000:9000"), found,
                        "every publication of container port 9000 in the listing block, and nothing else"),
                () -> assertTrue(isLoopbackBound("-p 127.0.0.1:9000:9000")),
                () -> assertTrue(isLoopbackBound("-p 127.0.0.1:9443:9000")),
                () -> assertFalse(isLoopbackBound("-p 9000:9000"), "no host address means every interface"),
                () -> assertFalse(isLoopbackBound("-p 9443:9000")),
                () -> assertFalse(isLoopbackBound("-p 0.0.0.0:9000:9000")));
    }

    @Test
    @DisplayName("Every shipped Dockerfile declares a numeric user that is not root")
    void dockerfilesDeclareANumericNonRootUser() throws Exception {
        List<String> declared = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        try (Stream<Path> files = Files.list(DOCKERFILES)) {
            for (Path dockerfile : files.filter(file -> file.getFileName().toString().startsWith("Dockerfile")).toList()) {
                List<String> users = usersOf(Files.readAllLines(dockerfile, StandardCharsets.UTF_8));
                String last = users.isEmpty() ? "<none>" : users.getLast();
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
                () -> assertFalse(isNumericNonRootUser("<none>")),
                () -> assertEquals(List.of("1001", "65532:65532"),
                        usersOf(List.of("FROM base", "# USER root", "USER 1001", "COPY a b", "USER 65532:65532"))));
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

    /** Every publication of container port 9000 on a line inside a listing block. */
    private static List<String> managementPublications(List<String> lines) {
        List<String> publications = new ArrayList<>();
        boolean inListing = false;
        for (String line : lines) {
            if (LISTING_DELIMITER.equals(line.strip())) {
                inListing = !inListing;
            } else if (inListing) {
                Matcher publication = MANAGEMENT_PUBLICATION.matcher(line);
                while (publication.find()) {
                    publications.add(publication.group());
                }
            }
        }
        return publications;
    }

    private static boolean isLoopbackBound(String publication) {
        Matcher parsed = MANAGEMENT_PUBLICATION.matcher(publication);
        return parsed.matches() && parsed.group(1).startsWith(LOOPBACK_BIND);
    }

    private static List<String> usersOf(List<String> dockerfileLines) {
        return dockerfileLines.stream()
                .map(USER_INSTRUCTION::matcher)
                .filter(Matcher::matches)
                .map(user -> user.group(1))
                .toList();
    }

    private static boolean isNumericNonRootUser(String user) {
        return NUMERIC_NON_ROOT_USER.matcher(user).matches();
    }
}
