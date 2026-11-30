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
package de.cuioss.sheriff.gateway.integration;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Fast, no-Docker <em>surefire</em> test of the configuration {@link BffUpstreamStepUpIT} mounts, and
 * the producer of the set the offline check of {@code .github/workflows/config-validation.yml}
 * validates under the label {@code upstream-step-up}.
 * <p>
 * The gateway's descriptor is not committed: {@link BffUpstreamStepUpIT#assembleConfiguration(Path)}
 * derives it from the shared {@code sheriff-config/gateway.yaml} and assembles it with the shared tree
 * and the suite's one endpoint file. The workflow runs this test and validates the directory it leaves at
 * {@link BffUpstreamStepUpIT#OFFLINE_CHECK_SET}, so the offline check sees what the suite starts — one
 * derivation, not a second copy assembled by shell. This test pins what that derivation must yield: the
 * shared document with the gateway-origin triple moved to this gateway's origin and the
 * {@link BffUpstreamStepUpIT#REMOVED_BLOCKS} left out, every other block the shared document's own.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@DisplayName("Upstream step-up gateway — the configuration derived from the shared descriptor")
class UpstreamStepUpConfigurationTest {

    /** The module base directory (surefire runs with the module root as the working directory). */
    private static final Path MODULE = Path.of(System.getProperty("user.dir"));

    private static final Path SHARED_CONFIGURATION = MODULE.resolve("src/main/docker/sheriff-config");
    private static final String ENDPOINT_FILE = "bff-upstream-step-up.yaml";
    private static final String ORIGIN = "https://localhost:10479";

    @Test
    @DisplayName("assembles the offline-check set: the derived descriptor, the shared tree and the key-on endpoint file")
    void shouldAssembleTheOfflineCheckSet() throws Exception {
        // Arrange
        List<String> expectedEndpoints = new ArrayList<>(fileNames(SHARED_CONFIGURATION.resolve("endpoints")));
        expectedEndpoints.add(ENDPOINT_FILE);

        // Act
        Path assembled = BffUpstreamStepUpIT.assembleConfiguration(BffUpstreamStepUpIT.OFFLINE_CHECK_SET);

        // Assert
        Path derived = MODULE.resolve("target/sheriff-upstream-step-up/gateway.yaml");
        assertAll("the assembled offline-check set",
                () -> assertEquals(MODULE.resolve(BffUpstreamStepUpIT.OFFLINE_CHECK_SET).normalize(), assembled,
                        "the set lies where config-validation.yml reads it"),
                () -> assertEquals(Files.readString(derived), Files.readString(assembled.resolve("gateway.yaml")),
                        "the set's gateway.yaml is the derived descriptor"),
                () -> assertEquals(expectedEndpoints.stream().sorted().toList(),
                        fileNames(assembled.resolve("endpoints")),
                        "endpoints/ holds every shared endpoint file and the key-on one"),
                () -> assertTrue(Files.isRegularFile(assembled.resolve("topology.properties")),
                        "the shared topology resolves the UPSTREAM alias the endpoint file names"),
                () -> assertEquals(List.of(), BffUpstreamStepUpIT.jvmVerdict(assembled),
                        "the boot pipeline admits the set the offline check validates"));
    }

    @Test
    @DisplayName("derives the shared document with the origin moved and tls and portal left out, nothing else")
    void shouldDeriveTheSharedDocumentWithTheOriginMovedAndTwoBlocksRemoved() {
        // Arrange
        Map<String, Object> shared = OneOffGatewayContainers.loadDescriptor(BffUpstreamStepUpIT.SHARED_DESCRIPTOR);

        // Act
        Map<String, Object> derived = OneOffGatewayContainers.loadDescriptor(BffUpstreamStepUpIT.derivedDescriptor());

        // Assert
        Map<String, Object> oidc = child(derived, "oidc");
        Map<String, Object> session = child(oidc, "session");
        List<String> carried = shared.keySet().stream()
                .filter(key -> !BffUpstreamStepUpIT.REMOVED_BLOCKS.contains(key)).toList();
        assertAll("the derived descriptor",
                () -> assertEquals(List.of("tls", "portal"), BffUpstreamStepUpIT.REMOVED_BLOCKS,
                        "exactly the two blocks that change the instance are left out"),
                () -> assertFalse(derived.containsKey("tls"), "no tls block: passthrough_sni would start the SNI front"),
                () -> assertFalse(derived.containsKey("portal"), "no portal block: error_pages would answer with a page"),
                () -> assertEquals(carried, List.copyOf(derived.keySet()),
                        "every other top-level block is carried, in the shared document's order"),
                () -> assertEquals(shared.get("anchors"), derived.get("anchors"),
                        "the anchor set is the shared one, so every shared endpoint resolves"),
                () -> assertEquals(shared.get("token_validation"), derived.get("token_validation")),
                () -> assertEquals(ORIGIN + "/bff/callback", oidc.get("redirect_uri")),
                () -> assertEquals(ORIGIN + "/bff/logout/return", child(oidc, "logout").get("post_logout_redirect_uri")),
                () -> assertEquals(List.of(ORIGIN), child(session, "csrf").get("trusted_origins")),
                () -> assertEquals("/bff/step-up", child(oidc, "step_up").get("path"),
                        "boot validation admits upstream_step_up only with a step-up path"),
                () -> assertEquals("server", session.get("mode")),
                () -> assertEquals(Boolean.TRUE, child(session, "refresh").get("enabled"),
                        "the leg's refresh seam is the refresh coordinator's"),
                () -> assertEquals("integration-client", oidc.get("client_id")),
                () -> assertEquals(child(child(shared, "oidc"), "client_authentication"),
                        child(oidc, "client_authentication"), "the client-authentication key is the shared one"));
    }

    private static Map<String, Object> child(Map<String, Object> parent, String key) {
        return OneOffGatewayContainers.descriptorMapping(parent.get(key), key);
    }

    private static List<String> fileNames(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(entry -> entry.getFileName().toString()).sorted().toList();
        }
    }
}
