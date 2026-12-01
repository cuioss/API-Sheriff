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

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import io.restassured.response.Response;

/**
 * The shared harness for integration tests that boot a gateway as a one-off {@code docker run}
 * container instead of as a compose service — among them the gateways whose readiness is {@code DOWN}
 * by design for some or all of their life, which the compose readiness gate in
 * {@code start-integration-container.sh} would refuse.
 * <p>
 * It carries the docker process plumbing, the port and network lookups, the readiness and log polls,
 * the wait for a gateway that refuses its start to exit ({@link #awaitExit(String)}), the bearer-gated
 * asset probe and the token mint, so each such test states only its own topology and legs. Every gateway it starts runs the {@value #IMAGE} image the compose stack runs. It starts two
 * shapes of gateway:
 * <ul>
 *   <li>{@link #startGateway(String, String, Path, int)} — a bearer-only gateway over one standalone
 *       {@code gateway.yaml} beside exactly one shared endpoint file
 *       ({@code sheriff-config/endpoints/assets-secure.yaml}) and no {@code topology.properties};</li>
 *   <li>{@link #startBffGateway(BffGateway)} — a BFF gateway over the <em>shared</em>
 *       {@code sheriff-config} directory with one overlay descriptor, exactly as a compose variant
 *       instance is mounted. {@link #startBffGatewayWithSigningKeys(BffGateway, List)} is the same
 *       gateway with the stack's signing-key directory mounted as well.</li>
 * </ul>
 * Both shapes publish alike: the application listener on a fixed host port on every interface (see
 * {@link #applicationPortPublication(int)}), the management port on a fixed host port on loopback,
 * derived from the application port (see {@link #managementPortPublication(int)}). No gateway this
 * harness starts takes a host port docker assigns.
 * <p>
 * <strong>The publication rule.</strong> No container this harness starts may carry two loopback
 * publications, or one loopback publication while it is attached to two networks: on Rancher Desktop
 * under WSL 2 either shape leaves a host port number dead once the container is removed. Every start
 * path refuses both before it calls docker — see
 * {@link #assertLeavesNoDeadHostPort(String, List, int)}.
 * <p>
 * A rig of its own — a gateway beside a stub or a proxy on a dedicated docker network — starts the
 * second shape through {@link #startBffGateway(BffGateway, List, List)}, which adds read-only bind
 * mounts, a configuration directory assembled below {@code target/} by
 * {@link #assembleConfigurationDirectory(Path, Path, List)} and process arguments, and builds its
 * surroundings with the network and auxiliary-container helpers.
 * <p>
 * A suite that needs a compose instance's behaviour on a gateway of its own — because it counts the
 * records of the gateway log, and a compose instance's log also holds whatever every other suite on
 * that instance caused — derives the descriptor with
 * {@link #writeDerivedDescriptor(String, Path, String, int)} and counts the records of the gateway's
 * own container output with {@link #gatewayLogLineCount(String, String...)} and
 * {@link #awaitGatewayLogLineCountAbove(String, long, Duration, String...)}.
 * <p>
 * Not instantiable; every member is a stateless static helper. Docker container names are global to
 * the docker daemon, so callers give each container a unique name.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
final class OneOffGatewayContainers {

    /** The image every gateway instance in this stack runs, and the one each one-off gateway runs. */
    static final String IMAGE = "api-sheriff:distroless";

    /** The docker fixture tree, relative to the module root failsafe runs in. */
    static final Path DOCKER = Path.of("src", "main", "docker");

    /** The certificate directory every gateway mounts at {@code /app/certificates}. */
    static final Path CERTIFICATES = DOCKER.resolve("certificates");

    /**
     * The bearer-gated directory asset every bearer-only one-off gateway fetches; served from the
     * mounted assets.
     */
    static final String SECURE_ASSET = "/secure-assets/app.css";

    /** WARN — a load attempt produced no key set and a retry was scheduled. */
    static final String RETRY_SCHEDULED_RECORD = "ApiSheriff-129";

    /** The configuration directory every compose gateway mounts at {@code /app/sheriff-config}. */
    private static final Path SHERIFF_CONFIG = DOCKER.resolve("sheriff-config");

    /** The module's build directory; the only place a configuration directory may be assembled. */
    private static final Path BUILD_DIRECTORY = Path.of("target");

    private static final String DESCRIPTOR_FILE = "gateway.yaml";
    private static final String ENDPOINTS_DIRECTORY = "endpoints";

    private static final String CONFIGURATION_MOUNT = "/app/sheriff-config";
    private static final String CERTIFICATES_MOUNT = "/app/certificates";
    private static final String ASSETS_MOUNT = "/app/assets";
    private static final String DEMO_MOUNT = "/app/demo";

    /** The container paths a one-off BFF gateway mounts itself; no extra mount may reach into one. */
    private static final List<String> HARNESS_MOUNTS =
            List.of(CONFIGURATION_MOUNT, CERTIFICATES_MOUNT, ASSETS_MOUNT, DEMO_MOUNT);

    private static final Path ASSETS_SECURE_ENDPOINT =
            SHERIFF_CONFIG.resolve(Path.of("endpoints", "assets-secure.yaml"));
    private static final Path ASSETS = DOCKER.resolve("assets");

    /** The signing-key directory every compose gateway mounts at {@code /app/signing-keys}. */
    private static final Path SIGNING_KEYS = DOCKER.resolve("signing-keys");

    /** Where a gateway that mounts the signing-key directory finds it. */
    private static final String SIGNING_KEYS_MOUNT = "/app/signing-keys";

    /**
     * Where a one-off gateway finds a sealing key file of its test's own (see
     * {@link #writeSealingKeyFile(Path, String)}): outside every directory the harness mounts, and
     * outside {@value #SIGNING_KEYS_MOUNT}, whose committed sealing keys belong to the compose instances.
     */
    static final String SEALING_KEY_IN_CONTAINER = "/app/sealing-key/cookie-sealing.key";

    /** Readable by the gateway image's own user, which is not the uid the build runs as. */
    private static final String KEY_FILE_MODE = "rw-r--r--";

    /** The demo SPA the {@code /assets/demo} route of the shared configuration serves, as compose mounts it. */
    private static final Path DEMO_SPA = Path.of("..", "demo-client", "src", "main", "resources", "spa");

    /** The host-published Keycloak origin the test JVM can reach (compose {@code 1443 -> 8443}). */
    private static final String KEYCLOAK_ORIGIN = "https://localhost:1443";

    /** The compose service whose network a one-off container joins to reach the real Keycloak. */
    private static final String KEYCLOAK_SERVICE = "keycloak";

    private static final String PUBLISH_OPTION = "-p";
    private static final String LONG_PUBLISH_OPTION = "--publish";
    private static final String NETWORK_OPTION = "--network";

    /**
     * The distance between a one-off gateway's fixed application host port and its fixed management
     * host port: application port {@code 10464} pairs with management port {@code 19464}. See
     * {@link #managementHostPort(int)}.
     */
    static final int MANAGEMENT_PORT_OFFSET = 9000;

    /** The host-address prefixes of a publication that is bound to loopback. */
    private static final List<String> LOOPBACK_HOSTS = List.of("127.", "localhost:", "[::1]:");

    /** The rule {@link #assertLeavesNoDeadHostPort(String, List, int)} enforces, for its failure messages. */
    private static final String DEAD_PORT_RULE = "On Rancher Desktop under WSL 2 a container with two loopback "
            + "publications, or with one loopback publication on two networks, leaves a host port number dead "
            + "once it is removed. Publish at most one port on loopback, and none on a container that joins a "
            + "second network; see doc/development/integration-test-topology.adoc.";

    private static final String READINESS_CHECK = "gateway-readiness";

    private static final long POLL_INTERVAL_MILLIS = 500L;

    /** Upper bound on one readiness request, connection and answer each. */
    private static final int READINESS_REQUEST_TIMEOUT_SECONDS = 5;

    /** Upper bound on any single docker call. */
    private static final long DOCKER_TIMEOUT_SECONDS = 60L;

    private OneOffGatewayContainers() {
        // static helpers only
    }

    // ---------------------------------------------------------------------------------------------
    // Gateway lifecycle
    // ---------------------------------------------------------------------------------------------

    /**
     * Starts a one-off gateway over a standalone descriptor. The environment mirrors a compose gateway
     * instance whose descriptor declares no {@code passthrough_sni}, so Quarkus terminates TLS directly
     * on 8443. The application listener is published on {@code applicationHostPort} on every interface
     * and the management port on its fixed loopback partner, {@link #managementHostPort(int)} — one
     * loopback publication, as {@link #assertLeavesNoDeadHostPort(String, List, int)} demands.
     * <p>
     * The descriptor must be readable by others before the container starts, and this is asserted
     * rather than assumed: the image runs as its own non-root user, whose uid differs from the build's,
     * and the descriptor is bind-mounted as a single file, so a mode readable by its owner only makes
     * the gateway refuse its own configuration at boot. Without the assertion that surfaces only as an
     * opaque "no public port published" once the exited container is probed.
     *
     * @param gateway             the unique container name
     * @param network             the docker network the container joins
     * @param descriptor          the standalone {@code gateway.yaml} mounted as the gateway's global
     *                            document; must carry {@link PosixFilePermission#OTHERS_READ}, since
     *                            the gateway image reads it as a different uid than the build that
     *                            wrote or checked it out
     * @param applicationHostPort the fixed host port the application listener is published on, on every
     *                            interface; unique among the gateways that can run at the same time.
     *                            It also fixes the management host port
     */
    static void startGateway(String gateway, String network, Path descriptor, int applicationHostPort) {
        startGateway(gateway, network, descriptor, applicationHostPort, List.of());
    }

    /**
     * Starts a one-off gateway exactly as {@link #startGateway(String, String, Path, int)} does, with
     * further environment entries handed to the gateway process — such as a Quarkus runtime setting a
     * suite proves acts in the native image, which no descriptor key reaches.
     *
     * @param gateway             the unique container name
     * @param network             the docker network the container joins
     * @param descriptor          the standalone {@code gateway.yaml}; must carry
     *                            {@link PosixFilePermission#OTHERS_READ}
     * @param applicationHostPort the fixed host port the application listener is published on
     * @param environment         further environment entries, in {@code NAME=value} form, placed after
     *                            the harness's own; possibly empty
     */
    static void startGateway(String gateway, String network, Path descriptor, int applicationHostPort,
            List<String> environment) {
        List<String> arguments = gatewayRunArguments(gateway, network, descriptor, applicationHostPort, environment);
        docker("start the one-off gateway " + gateway, arguments.toArray(String[]::new));
    }

    /**
     * Assembles — without running anything — the complete {@code docker run} argument list
     * {@link #startGateway(String, String, Path, int)} executes, after the refusals that start owes:
     * the descriptor must be readable by the gateway user, and the publications must leave no dead
     * host port.
     *
     * @param gateway             the unique container name
     * @param network             the docker network the container joins
     * @param descriptor          the standalone {@code gateway.yaml}
     * @param applicationHostPort the fixed host port of the application listener
     * @return the docker arguments, beginning with {@code run}
     */
    static List<String> gatewayRunArguments(String gateway, String network, Path descriptor,
            int applicationHostPort) {
        return gatewayRunArguments(gateway, network, descriptor, applicationHostPort, List.of());
    }

    /**
     * Assembles — without running anything — the complete {@code docker run} argument list
     * {@link #startGateway(String, String, Path, int, List)} executes, after the refusals that start
     * owes. Each further environment entry follows the harness's own entries as one more {@code -e}.
     *
     * @param gateway             the unique container name
     * @param network             the docker network the container joins
     * @param descriptor          the standalone {@code gateway.yaml}
     * @param applicationHostPort the fixed host port of the application listener
     * @param environment         further environment entries, in {@code NAME=value} form
     * @return the docker arguments, beginning with {@code run}
     */
    static List<String> gatewayRunArguments(String gateway, String network, Path descriptor,
            int applicationHostPort, List<String> environment) {
        assertReadableByTheGatewayUser(descriptor);
        List<String> arguments = new ArrayList<>(List.of("run", "-d",
                "--name", gateway,
                NETWORK_OPTION, network,
                PUBLISH_OPTION, applicationPortPublication(applicationHostPort),
                PUBLISH_OPTION, managementPortPublication(applicationHostPort),
                "-e", "QUARKUS_PROFILE=it",
                // Binds the benchmark-idp trust profile the issuer names to the stack's trust store.
                "-e", "QUARKUS_CONFIG_LOCATIONS=/app/certificates/benchmark-idp-trust.properties",
                "-e", "QUARKUS_HTTP_SSL_CERTIFICATE_FILES=/app/certificates/localhost.crt",
                "-e", "QUARKUS_HTTP_SSL_CERTIFICATE_KEY_FILES=/app/certificates/localhost.key",
                "-e", "QUARKUS_MANAGEMENT_SSL_CERTIFICATE_FILES=/app/certificates/localhost.crt",
                "-e", "QUARKUS_MANAGEMENT_SSL_CERTIFICATE_KEY_FILES=/app/certificates/localhost.key",
                "-e", "SHERIFF_CONFIG_DIR=/app/sheriff-config"));
        for (String entry : environment) {
            arguments.add("-e");
            arguments.add(entry);
        }
        arguments.addAll(List.of(
                "-v", CERTIFICATES.toAbsolutePath() + ":/app/certificates:ro",
                "-v", descriptor.toAbsolutePath() + ":/app/sheriff-config/gateway.yaml:ro",
                "-v", ASSETS_SECURE_ENDPOINT.toAbsolutePath() + ":/app/sheriff-config/endpoints/assets-secure.yaml:ro",
                "-v", ASSETS.toAbsolutePath() + ":/app/assets:ro",
                IMAGE));
        assertLeavesNoDeadHostPort(gateway, arguments, 0);
        return arguments;
    }

    /**
     * What distinguishes one one-off BFF gateway from a compose variant instance.
     *
     * @param name                the unique container name
     * @param network             the docker network the container joins — the compose network, so the
     *                            topology aliases of the shared configuration and Keycloak resolve
     * @param networkAlias        the name other containers of that network reach the gateway under
     * @param applicationHostPort the fixed host port the application listener is published on, on every
     *                            interface; the port of the gateway origin its descriptor names. It
     *                            also fixes the management host port
     * @param descriptor          the overlay {@code gateway.yaml}; must carry
     *                            {@link PosixFilePermission#OTHERS_READ}
     * @param certificate         the file name, in the certificates directory, of the server
     *                            certificate the application listener presents
     * @param certificateKey      the file name of that certificate's private key
     * @param environment         further environment entries, in {@code NAME=value} form
     */
    record BffGateway(String name, String network, String networkAlias, int applicationHostPort, Path descriptor,
    String certificate, String certificateKey, List<String> environment) {
    }

    /**
     * Starts a one-off BFF gateway. It mounts the shared
     * {@code sheriff-config} directory with one overlay descriptor, the certificates, the assets and
     * the demo directory. Nothing else is mounted — in particular no signing-key directory, so the
     * container holds no signing-key file a descriptor could name.
     * <p>
     * No trust argument follows the image: the OIDC back-channel trusts Keycloak, which serves the
     * stack's self-signed certificate, through the {@code benchmark-idp} profile the descriptor names as
     * {@code egress_tls.oidc_tls_profile} and {@code QUARKUS_CONFIG_LOCATIONS} binds to the stack's
     * trust store.
     * <p>
     * The management listener keeps the stack certificate; only the application listener presents the
     * pair the caller names, which is the one another container verifies when it dials the gateway
     * under {@link BffGateway#networkAlias()}.
     *
     * @param gateway what to start
     */
    static void startBffGateway(BffGateway gateway) {
        startBffGateway(gateway, List.of(), List.of());
    }

    /**
     * Starts a one-off BFF gateway exactly as {@link #startBffGateway(BffGateway)} does, and
     * additionally mounts the stack's signing-key directory at {@code /app/signing-keys}, as every
     * compose gateway instance has it, and the given read-only mounts — such as a sealing key file of
     * the test's own (see {@link #writeSealingKeyFile(Path, String)}), which a derived cookie-mode
     * descriptor names in place of the committed one.
     * <p>
     * This is the shape of a gateway whose descriptor is derived from a compose instance's descriptor
     * and keeps that instance's client: it names the client-authentication key file and the DPoP proof
     * key file the compose instance names, so both must be present. Keycloak verifies the client
     * assertion of such a gateway against the key set the primary {@code api-sheriff} instance
     * publishes, which is the public half of the very same client-authentication key file.
     * <p>
     * The directory is one extra read-only mount of {@link #startBffGateway(BffGateway, List, List)},
     * so this gateway publishes its ports, and is held to the publication rule, like every other.
     *
     * @param gateway     what to start
     * @param extraMounts the additional read-only bind mounts beside the signing-key directory, possibly
     *                    empty
     */
    static void startBffGatewayWithSigningKeys(BffGateway gateway, List<ReadOnlyMount> extraMounts) {
        List<ReadOnlyMount> mounts = new ArrayList<>();
        mounts.add(new ReadOnlyMount(SIGNING_KEYS, SIGNING_KEYS_MOUNT));
        mounts.addAll(extraMounts);
        startBffGateway(gateway, mounts, List.of());
    }

    /**
     * One additional read-only bind mount of a one-off BFF gateway: a host directory or file the base
     * start does not mount, such as the signing-key directory.
     *
     * @param hostPath      the host path mounted
     * @param containerPath the absolute path it appears under inside the container; must lie outside
     *                      every path the harness itself mounts — see
     *                      {@link #assertOutsideTheHarnessMounts(String)}
     */
    record ReadOnlyMount(Path hostPath, String containerPath) {
    }

    /**
     * Writes a cookie sealing key file of a test's own and returns the read-only mount that places it
     * at {@value #SEALING_KEY_IN_CONTAINER}, the path the test's derived descriptor names as
     * {@code oidc.session.key_file}.
     * <p>
     * The file holds what the key file format takes — one line of base64 followed by a newline — and
     * is readable by others, because the gateway image reads it as a different uid than the build that
     * wrote it. A test needs a file of its own whenever its sealed session cookie has to survive a
     * restart, or must not be readable by any compose instance: the committed sealing keys belong to
     * those instances.
     *
     * @param hostFile   where to write the file; a build output below {@code target/}, never committed
     * @param sealingKey the AES-256 sealing key, base64 of 32 bytes
     * @return the read-only mount of the written file at {@value #SEALING_KEY_IN_CONTAINER}
     * @throws IOException when the file cannot be written or its mode cannot be set
     */
    static ReadOnlyMount writeSealingKeyFile(Path hostFile, String sealingKey) throws IOException {
        Files.createDirectories(hostFile.toAbsolutePath().getParent());
        Files.writeString(hostFile, sealingKey + "\n", StandardCharsets.US_ASCII);
        Files.setPosixFilePermissions(hostFile, PosixFilePermissions.fromString(KEY_FILE_MODE));
        return new ReadOnlyMount(hostFile, SEALING_KEY_IN_CONTAINER);
    }

    /**
     * Starts a one-off BFF gateway like {@link #startBffGateway(BffGateway)}, with what a dedicated rig
     * adds to it.
     * <p>
     * <strong>The configuration.</strong> {@link BffGateway#descriptor()} names either a single overlay
     * descriptor, mounted over the shared {@code sheriff-config} directory exactly as the base start
     * does, or a complete configuration <em>directory</em> assembled by
     * {@link #assembleConfigurationDirectory(Path, Path, List)}. Such a directory is mounted whole at
     * {@code /app/sheriff-config}, read-only, <em>in place of</em> the shared directory and its overlay —
     * so the container has no mount point inside the configuration directory and the committed
     * directory is not a mount source at all.
     * <p>
     * <strong>The extra mounts.</strong> Each is bind-mounted read-only. Before any docker call, a mount
     * whose container path is, or lies below, a path the harness itself mounts is refused: the
     * configuration directory is mounted read-only, so the container runtime could not create a mount
     * point for a name that does not exist in it, and under a writable parent it would leave an empty
     * file behind in the committed directory, which every compose instance would then load. A rig that
     * needs a further endpoint file assembles a configuration directory instead.
     * <p>
     * <strong>The process arguments.</strong> They follow the image name verbatim, as the caller
     * supplies them; this harness neither adds to nor interprets them.
     *
     * @param gateway          what to start
     * @param extraMounts      the additional read-only bind mounts, possibly empty
     * @param processArguments the arguments handed to the gateway process, possibly empty
     */
    static void startBffGateway(BffGateway gateway, List<ReadOnlyMount> extraMounts, List<String> processArguments) {
        List<String> arguments = bffGatewayRunArguments(gateway, extraMounts, processArguments);
        docker("start the one-off BFF gateway " + gateway.name(), arguments.toArray(String[]::new));
    }

    /**
     * Assembles — without running anything — the complete {@code docker run} argument list
     * {@link #startBffGateway(BffGateway, List, List)} executes, after every refusal that start owes:
     * the configuration must be readable by the gateway user, and no extra mount may reach into a
     * path the harness mounts. It is a function of its own so those refusals can be exercised without
     * a docker daemon.
     *
     * @param gateway          what to start
     * @param extraMounts      the additional read-only bind mounts
     * @param processArguments the arguments appended after the image name
     * @return the docker arguments, beginning with {@code run}
     */
    static List<String> bffGatewayRunArguments(BffGateway gateway, List<ReadOnlyMount> extraMounts,
            List<String> processArguments) {
        extraMounts.forEach(mount -> assertOutsideTheHarnessMounts(mount.containerPath()));
        boolean assembledDirectory = Files.isDirectory(gateway.descriptor());
        if (assembledDirectory) {
            assertTreeReadableByTheGatewayUser(gateway.descriptor());
        } else {
            assertReadableByTheGatewayUser(gateway.descriptor());
        }
        List<String> arguments = new ArrayList<>(List.of("run", "-d",
                "--name", gateway.name(),
                NETWORK_OPTION, gateway.network(),
                "--network-alias", gateway.networkAlias(),
                PUBLISH_OPTION, applicationPortPublication(gateway.applicationHostPort()),
                PUBLISH_OPTION, managementPortPublication(gateway.applicationHostPort()),
                "-e", "QUARKUS_PROFILE=it",
                "-e", "QUARKUS_CONFIG_LOCATIONS=/app/certificates/benchmark-idp-trust.properties",
                "-e", "QUARKUS_HTTP_SSL_CERTIFICATE_FILES=/app/certificates/" + gateway.certificate(),
                "-e", "QUARKUS_HTTP_SSL_CERTIFICATE_KEY_FILES=/app/certificates/" + gateway.certificateKey(),
                "-e", "QUARKUS_MANAGEMENT_SSL_CERTIFICATE_FILES=/app/certificates/localhost.crt",
                "-e", "QUARKUS_MANAGEMENT_SSL_CERTIFICATE_KEY_FILES=/app/certificates/localhost.key",
                "-e", "SHERIFF_CONFIG_DIR=" + CONFIGURATION_MOUNT));
        for (String entry : gateway.environment()) {
            arguments.add("-e");
            arguments.add(entry);
        }
        arguments.addAll(List.of("-v", CERTIFICATES.toAbsolutePath() + ":" + CERTIFICATES_MOUNT + ":ro"));
        if (assembledDirectory) {
            arguments.addAll(List.of(
                    "-v", gateway.descriptor().toAbsolutePath().normalize() + ":" + CONFIGURATION_MOUNT + ":ro"));
        } else {
            arguments.addAll(List.of(
                    "-v", SHERIFF_CONFIG.toAbsolutePath() + ":" + CONFIGURATION_MOUNT + ":ro",
                    "-v", gateway.descriptor().toAbsolutePath() + ":" + CONFIGURATION_MOUNT + "/gateway.yaml:ro"));
        }
        arguments.addAll(List.of(
                "-v", ASSETS.toAbsolutePath() + ":" + ASSETS_MOUNT + ":ro",
                "-v", DEMO_SPA.toAbsolutePath().normalize() + ":" + DEMO_MOUNT + ":ro"));
        for (ReadOnlyMount mount : extraMounts) {
            arguments.add("-v");
            arguments.add(mount.hostPath().toAbsolutePath().normalize() + ":" + mount.containerPath() + ":ro");
        }
        assertLeavesNoDeadHostPort(gateway.name(), arguments, 0);
        arguments.add(IMAGE);
        arguments.addAll(processArguments);
        return arguments;
    }

    /**
     * The {@code docker run -p} value that publishes a one-off gateway's application listener on a
     * fixed host port: {@code <port>:8443}, without a host address, so the port is published on every
     * interface of the host — the form the compose stack publishes its own gateway ports in.
     * <p>
     * <strong>Why not loopback only.</strong> The management port is already published on loopback, and
     * a second loopback publication on the same container is one of the two shapes
     * {@link #assertLeavesNoDeadHostPort(String, List, int)} refuses. A publication on every interface
     * does not count towards them.
     * <p>
     * <strong>Why fixed.</strong> The descriptor of a BFF names its own origin and is read at boot, so
     * its port has to be known before the container exists. A bearer-only gateway has no such
     * constraint and takes a fixed port all the same: on the affected host, a port docker assigned on
     * every interface was seen to land on a dead number.
     * <p>
     * <strong>What it costs.</strong> While a test runs, its gateway is reachable from the network the
     * host is on, as the compose gateways are.
     *
     * @param applicationHostPort the fixed host port
     * @return the publication, in {@code docker run -p} form
     */
    static String applicationPortPublication(int applicationHostPort) {
        return applicationHostPort + ":8443";
    }

    /**
     * The fixed loopback host port a one-off gateway's management interface is published on: its
     * application host port plus {@value #MANAGEMENT_PORT_OFFSET}. Because the application ports of
     * the gateways that can run at the same time are distinct, so are their management ports, and the
     * host-port table of {@code doc/development/integration-test-topology.adoc} lists each pair.
     *
     * @param applicationHostPort the fixed application host port of the gateway
     * @return the management host port paired with it
     */
    static int managementHostPort(int applicationHostPort) {
        return applicationHostPort + MANAGEMENT_PORT_OFFSET;
    }

    /**
     * The {@code docker run -p} value that publishes a one-off gateway's management interface:
     * {@code 127.0.0.1:<port>:9000}, on loopback, at the fixed port {@link #managementHostPort(int)}
     * pairs with the application port.
     * <p>
     * <strong>Why loopback.</strong> The application port is already published on every interface, so
     * this is the container's one loopback publication — the most
     * {@link #assertLeavesNoDeadHostPort(String, List, int)} admits — and the management interface,
     * which reports readiness and metrics, stays off the host's network.
     * <p>
     * <strong>Why fixed rather than assigned by docker.</strong> A full integration run on Rancher
     * Desktop under WSL 2 saw the gateway of {@code BffReservedPathPrecedenceIT} start, its log report
     * the management interface listening, and every connection to the loopback port docker had
     * assigned refused for the whole 90-second readiness budget, while every fixed application port of
     * the run answered. Docker hands its ports out of the host's ephemeral range in sequence, and
     * earlier test containers had already left numbers of that range in an unknown state; a fixed
     * number above the Compose stack's own management ports is one no earlier container of the run
     * has published.
     *
     * @param applicationHostPort the fixed application host port of the gateway
     * @return the publication, in {@code docker run -p} form
     */
    static String managementPortPublication(int applicationHostPort) {
        return "127.0.0.1:" + managementHostPort(applicationHostPort) + ":9000";
    }

    /**
     * Refuses the two container shapes that leave a host port number dead on Rancher Desktop under
     * WSL 2 once the container is removed, before any docker call is made:
     * <ol>
     *   <li>two or more publications on a loopback address;</li>
     *   <li>one publication on a loopback address while the container is attached to two or more
     *       networks.</li>
     * </ol>
     * A port number in that state accepts a connection and resets it about five seconds later for as
     * long as any later container publishes it, on loopback or on every interface. A container with at
     * most one loopback publication on a single network leaves nothing behind, and a publication on
     * every interface never counts. The shapes were established by measurement with plain nginx
     * containers; {@code doc/development/integration-test-topology.adoc} records the measurement and
     * the port numbers it cost.
     * <p>
     * It reads the options as given — {@value #PUBLISH_OPTION} and {@value #LONG_PUBLISH_OPTION} with
     * their value as the next argument or joined to the option, and one network per
     * {@value #NETWORK_OPTION} — and contacts no daemon, so it can be exercised from a Surefire test.
     *
     * @param container       the container name, for the failure message
     * @param options         the {@code docker run} or {@code docker create} options of the container
     * @param furtherNetworks the number of networks the container is attached to after it was created,
     *                        beyond those the options name
     */
    static void assertLeavesNoDeadHostPort(String container, List<String> options, int furtherNetworks) {
        List<String> loopback = loopbackPublications(options);
        long named = options.stream().filter(NETWORK_OPTION::equals).count();
        // A container created without a network option is attached to the default bridge.
        long networks = Math.max(1, named) + furtherNetworks;
        assertTrue(loopback.size() <= 1, () -> "the container " + container + " publishes " + loopback.size()
                + " ports on a loopback address (" + loopback + "). " + DEAD_PORT_RULE);
        assertTrue(loopback.isEmpty() || networks == 1, () -> "the container " + container + " publishes "
                + loopback + " on a loopback address and is attached to " + networks + " networks. "
                + DEAD_PORT_RULE);
    }

    /**
     * The loopback publications among a container's options: the value of every
     * {@value #PUBLISH_OPTION} or {@value #LONG_PUBLISH_OPTION} option that names a loopback host
     * address. The value is read in every spelling docker accepts: as the next argument, or joined to
     * the option ({@code -p127.0.0.1::9000}, {@code -p=127.0.0.1::9000},
     * {@code --publish=127.0.0.1::9000}).
     *
     * @param options the {@code docker run} or {@code docker create} options
     * @return the loopback publications, in the order given
     */
    static List<String> loopbackPublications(List<String> options) {
        List<String> publications = new ArrayList<>();
        for (int index = 0; index < options.size(); index++) {
            publicationValue(options, index)
                    .filter(value -> LOOPBACK_HOSTS.stream().anyMatch(value::startsWith))
                    .ifPresent(publications::add);
        }
        return publications;
    }

    /** The value of the publish option at {@code index}, or empty when that argument is not one. */
    private static Optional<String> publicationValue(List<String> options, int index) {
        String option = options.get(index);
        if (PUBLISH_OPTION.equals(option) || LONG_PUBLISH_OPTION.equals(option)) {
            return index + 1 < options.size() ? Optional.of(options.get(index + 1)) : Optional.empty();
        }
        if (option.startsWith(LONG_PUBLISH_OPTION + "=")) {
            return Optional.of(option.substring(LONG_PUBLISH_OPTION.length() + 1));
        }
        if (option.startsWith(PUBLISH_OPTION) && !option.startsWith("--")) {
            String joined = option.substring(PUBLISH_OPTION.length());
            return Optional.of(joined.startsWith("=") ? joined.substring(1) : joined);
        }
        return Optional.empty();
    }

    /**
     * Refuses a container path that is, or lies below, a path the harness itself mounts into a one-off
     * BFF gateway ({@code /app/sheriff-config}, {@code /app/certificates}, {@code /app/assets},
     * {@code /app/demo}), naming the path. The comparison is by path element after normalisation, so
     * {@code /app/assets-extra} is outside {@code /app/assets} while {@code /app/x/../assets/a} is not.
     *
     * @param containerPath the container path of an extra mount; must be absolute
     */
    static void assertOutsideTheHarnessMounts(String containerPath) {
        Path requested = Path.of(containerPath).normalize();
        assertTrue(requested.isAbsolute(),
                () -> "the extra mount container path '" + containerPath + "' is not absolute");
        for (String harnessMount : HARNESS_MOUNTS) {
            assertFalse(requested.startsWith(harnessMount),
                    () -> "the extra mount container path '" + containerPath + "' is, or lies below, " + harnessMount
                            + ", which the harness itself mounts read-only: the container runtime cannot create a "
                            + "mount point inside a read-only mount, and under a writable one it would leave an empty "
                            + "file in the committed directory. Assemble a configuration directory instead.");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Assembled configuration directory
    // ---------------------------------------------------------------------------------------------

    /**
     * Assembles a complete gateway configuration directory below the module's {@code target/}
     * directory, for a rig that needs an endpoint file the shared configuration does not hold.
     * <p>
     * A previous assembly at {@code destination} is cleared first. The shared {@code sheriff-config}
     * tree is then copied, {@code descriptor} is written as the copy's {@code gateway.yaml}, and each
     * extra file is copied into its {@code endpoints/} under its own file name. Finally every directory
     * of the copy is made readable and traversable, and every file readable, by others — and that is
     * asserted, since the gateway image reads the directory as a different uid than this build.
     * <p>
     * The committed {@code sheriff-config} directory is read only; nothing is written to it.
     *
     * @param destination        where to assemble; must lie strictly below the module's {@code target/}
     * @param descriptor         the gateway document of the assembled configuration
     * @param extraEndpointFiles further endpoint files, copied into {@code endpoints/}
     * @return {@code destination}, absolute and normalised
     */
    static Path assembleConfigurationDirectory(Path destination, Path descriptor, List<Path> extraEndpointFiles) {
        Path buildDirectory = BUILD_DIRECTORY.toAbsolutePath().normalize();
        Path assembled = destination.toAbsolutePath().normalize();
        assertTrue(assembled.startsWith(buildDirectory) && !assembled.equals(buildDirectory),
                () -> "the configuration directory " + assembled + " must be assembled below " + buildDirectory
                        + ": anything else risks writing into a committed fixture directory");
        try {
            deleteRecursively(assembled);
            copyTree(SHERIFF_CONFIG, assembled);
            Files.copy(descriptor, assembled.resolve(DESCRIPTOR_FILE), StandardCopyOption.REPLACE_EXISTING);
            Path endpoints = Files.createDirectories(assembled.resolve(ENDPOINTS_DIRECTORY));
            for (Path extra : extraEndpointFiles) {
                Files.copy(extra, endpoints.resolve(extra.getFileName().toString()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            makeReadableByOthers(assembled);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot assemble the configuration directory " + assembled, e);
        }
        assertTreeReadableByTheGatewayUser(assembled);
        return assembled;
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (Files.notExists(root)) {
            return;
        }
        try (Stream<Path> entries = Files.walk(root)) {
            for (Path entry : entries.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(entry);
            }
        }
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (Stream<Path> entries = Files.walk(source)) {
            for (Path entry : entries.toList()) {
                Path copy = target.resolve(source.relativize(entry).toString());
                if (Files.isDirectory(entry)) {
                    Files.createDirectories(copy);
                } else {
                    Files.copy(entry, copy, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void makeReadableByOthers(Path root) throws IOException {
        try (Stream<Path> entries = Files.walk(root)) {
            for (Path entry : entries.toList()) {
                Set<PosixFilePermission> permissions = EnumSet.noneOf(PosixFilePermission.class);
                permissions.addAll(Files.getPosixFilePermissions(entry));
                permissions.add(PosixFilePermission.OTHERS_READ);
                if (Files.isDirectory(entry)) {
                    permissions.add(PosixFilePermission.OTHERS_EXECUTE);
                }
                Files.setPosixFilePermissions(entry, permissions);
            }
        }
    }

    /**
     * Fails fast when any entry of a configuration directory about to be mounted is not readable by
     * others — a directory must also be traversable — naming the entry.
     *
     * @param root the configuration directory the one-off gateway will mount
     */
    private static void assertTreeReadableByTheGatewayUser(Path root) {
        List<Path> entries;
        try (Stream<Path> walk = Files.walk(root)) {
            entries = walk.toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list the configuration directory " + root.toAbsolutePath(), e);
        }
        for (Path entry : entries) {
            assertReadableByTheGatewayUser(entry);
            if (Files.isDirectory(entry)) {
                assertTrue(posixPermissions(entry).contains(PosixFilePermission.OTHERS_EXECUTE),
                        () -> "the configuration directory entry " + entry.toAbsolutePath()
                                + " is not traversable by others, so the " + IMAGE
                                + " image, which runs as a different uid than this build, could not list it");
            }
        }
    }

    private static Set<PosixFilePermission> posixPermissions(Path entry) {
        try {
            return Files.getPosixFilePermissions(entry);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the file mode of " + entry.toAbsolutePath(), e);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Derived descriptors
    // ---------------------------------------------------------------------------------------------

    /**
     * The keys of a descriptor that name the gateway's own origin, in dotted form: what
     * {@link #writeDerivedDescriptor(String, Path, String, int)} retargets at a one-off gateway's port.
     */
    static final List<String> ORIGIN_KEYS =
            List.of("oidc.redirect_uri", "oidc.logout.post_logout_redirect_uri", "oidc.session.csrf.trusted_origins");

    /** The key, in dotted form, by which a cookie-mode descriptor names its sealing key file. */
    static final String SEALING_KEY_FILE_KEY = "oidc.session.key_file";

    /** A container name that is also a single directory name below {@code target/}. */
    private static final Pattern GATEWAY_NAME = Pattern.compile("[a-z0-9][a-z0-9-]*");

    /** Readable by the gateway image's own user, which is not the uid the build runs as. */
    private static final String DESCRIPTOR_MODE = "rw-r--r--";

    /**
     * Writes the descriptor of a one-off gateway derived from a committed compose descriptor to
     * {@code target/<gateway>/gateway.yaml}.
     * <p>
     * The derived descriptor is the source with the gateway-origin triple —
     * {@code oidc.redirect_uri}, {@code oidc.logout.post_logout_redirect_uri} and every entry of
     * {@code oidc.session.csrf.trusted_origins} — retargeted from {@code sourceOrigin} at
     * {@code https://localhost:<applicationHostPort>}, the origin the one-off gateway is published on.
     * The three move together: the origin of {@code redirect_uri} is what same-origin return-URL
     * validation and the default CSRF trusted origin derive from, so a half-moved triple rejects the
     * browser flow instead of failing at boot. In cookie mode ({@code oidc.session.mode: cookie}) the
     * derived descriptor also names {@value #SEALING_KEY_IN_CONTAINER} as {@code oidc.session.key_file}
     * in place of the committed sealing key, which belongs to the compose instance; the gateway is then
     * started with the mount {@link #writeSealingKeyFile(Path, String)} returns, exactly as
     * {@code BffSessionIdleTimeoutIT} does for its cookie-mode gateway.
     * <p>
     * Refused before anything is written: an origin key that does not name {@code sourceOrigin}, a
     * cookie-mode source that declares no sealing key file and a server-mode source that declares one.
     * The derived document is rendered, parsed back from that rendering and compared with its source
     * key by key before it is written. It must differ in exactly the retargeted keys, so a derivation
     * that changed more, or left one of them as it was, fails here rather than as a gateway that
     * behaves unlike the compose instance it stands in for. A refused derivation writes nothing, and a
     * descriptor an earlier derivation wrote for the same gateway is removed first, so a refusal never
     * leaves a stale document behind for a caller to mount.
     *
     * @param gateway             the one-off gateway's container name, and the directory below
     *                            {@code target/} the descriptor is written to
     * @param source              the committed compose descriptor
     * @param sourceOrigin        the gateway origin the source names, such as
     *                            {@code https://localhost:10452}
     * @param applicationHostPort the fixed host port the one-off gateway publishes its application
     *                            listener on
     * @return the derived descriptor, readable by others
     */
    static Path writeDerivedDescriptor(String gateway, Path source, String sourceOrigin, int applicationHostPort) {
        return writeDerivedDescriptor(gateway, source, sourceOrigin, applicationHostPort, Map.of());
    }

    /**
     * {@link #writeDerivedDescriptor(String, Path, String, int)}, with further keys declared below
     * {@code oidc.session}, such as the idle timeout {@code BffSessionIdleTimeoutIT} asserts.
     * <p>
     * An addition only ever adds a key: one the source already declares is refused before anything
     * is written, so an addition cannot quietly override the compose instance's own value. Each
     * addition is one more key the post-write comparison expects to differ, in dotted form.
     *
     * @param gateway             the one-off gateway's container name, and the directory below
     *                            {@code target/} the descriptor is written to
     * @param source              the committed compose descriptor
     * @param sourceOrigin        the gateway origin the source names
     * @param applicationHostPort the fixed host port the one-off gateway publishes its application
     *                            listener on
     * @param sessionAdditions    the keys to declare below {@code oidc.session}, with their values
     * @return the derived descriptor, readable by others
     */
    static Path writeDerivedDescriptor(String gateway, Path source, String sourceOrigin, int applicationHostPort,
            Map<String, Object> sessionAdditions) {
        return writeDerivedDescriptor(gateway, source, sourceOrigin, applicationHostPort, sessionAdditions, List.of());
    }

    /**
     * {@link #writeDerivedDescriptor(String, Path, String, int, Map)}, with top-level blocks of the
     * source left out of the derived document — for a one-off gateway that runs the source's
     * configuration but must not carry a block whose mere presence changes the instance, such as a
     * {@code tls} block whose {@code passthrough_sni} starts the SNI front listener.
     * <p>
     * A removal only ever removes a block the source declares: a name the source does not declare is
     * refused before anything is written, so a removal cannot silently stop removing anything once the
     * source drops the block. {@code oidc} cannot be removed, because the derivation retargets keys
     * inside it. Each removed block is one more key the comparison expects to differ, in dotted form,
     * and nothing below it may survive.
     *
     * @param gateway             the one-off gateway's container name, and the directory below
     *                            {@code target/} the descriptor is written to
     * @param source              the committed descriptor derived from
     * @param sourceOrigin        the gateway origin the source names
     * @param applicationHostPort the fixed host port the one-off gateway publishes its application
     *                            listener on
     * @param sessionAdditions    the keys to declare below {@code oidc.session}, with their values
     * @param removedBlocks       the top-level keys of the source left out of the derived document
     * @return the derived descriptor, readable by others
     */
    static Path writeDerivedDescriptor(String gateway, Path source, String sourceOrigin, int applicationHostPort,
            Map<String, Object> sessionAdditions, List<String> removedBlocks) {
        assertTrue(GATEWAY_NAME.matcher(gateway).matches(),
                () -> "the gateway name '" + gateway + "' must be one lower-case directory name");
        Path derived = BUILD_DIRECTORY.resolve(gateway).resolve(DESCRIPTOR_FILE);
        try {
            Files.deleteIfExists(derived);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot remove the earlier derived descriptor " + derived.toAbsolutePath(),
                    e);
        }
        String origin = "https://localhost:" + applicationHostPort;
        Map<String, Object> document = loadDescriptor(source);
        for (String block : removedBlocks) {
            assertNotEquals("oidc", block, () -> "oidc of " + source
                    + " cannot be removed: the derivation retargets the gateway origin inside it");
            assertTrue(document.containsKey(block), () -> block + " of " + source
                    + " is not declared, so removing it would remove nothing; drop the removal or restore the block");
            document.remove(block);
        }
        Map<String, Object> oidc = descriptorMapping(document.get("oidc"), "oidc");
        Map<String, Object> logout = descriptorMapping(oidc.get("logout"), "oidc.logout");
        Map<String, Object> session = descriptorMapping(oidc.get("session"), "oidc.session");
        Map<String, Object> csrf = descriptorMapping(session.get("csrf"), "oidc.session.csrf");
        boolean cookieMode = "cookie".equals(session.get("mode"));
        assertEquals(cookieMode, session.containsKey("key_file"), () -> SEALING_KEY_FILE_KEY + " of " + source
                + " must be declared exactly in cookie mode; oidc.session.mode is " + session.get("mode"));

        oidc.put("redirect_uri", retargeted(source, ORIGIN_KEYS.get(0), oidc.get("redirect_uri"), sourceOrigin,
                origin));
        logout.put("post_logout_redirect_uri", retargeted(source, ORIGIN_KEYS.get(1),
                logout.get("post_logout_redirect_uri"), sourceOrigin, origin));
        List<?> trustedOrigins = assertInstanceOf(List.class, csrf.get("trusted_origins"),
                () -> ORIGIN_KEYS.get(2) + " of " + source + " must be a list");
        csrf.put("trusted_origins", trustedOrigins.stream()
                .map(entry -> retargeted(source, ORIGIN_KEYS.get(2), entry, sourceOrigin, origin)).toList());
        assertFalse(sessionAdditions.containsKey("key_file"), () -> SEALING_KEY_FILE_KEY
                + " is derived from the session mode, never declared as an addition");
        sessionAdditions.forEach((key, value) -> {
            assertFalse(session.containsKey(key), () -> "oidc.session." + key + " of " + source
                    + " is already declared; an addition never overrides the source's own value");
            session.put(key, value);
        });
        if (cookieMode) {
            session.put("key_file", SEALING_KEY_IN_CONTAINER);
        }
        session.put("csrf", csrf);
        oidc.put("logout", logout);
        oidc.put("session", session);
        document.put("oidc", oidc);

        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        String rendered = new Yaml(options).dump(document);

        Set<String> expected = new TreeSet<>(ORIGIN_KEYS);
        sessionAdditions.keySet().forEach(key -> expected.add("oidc.session." + key));
        if (cookieMode) {
            expected.add(SEALING_KEY_FILE_KEY);
        }
        expected.addAll(removedBlocks);
        Set<String> changed = new TreeSet<>();
        collectDifferingKeys("", loadDescriptor(source), descriptorMapping(new Yaml().load(rendered),
                "the derived descriptor of " + gateway), changed);
        assertEquals(expected, changed, () -> "the descriptor " + derived + " derived from " + source
                + " must differ from it in exactly the retargeted keys");

        try {
            Files.createDirectories(derived.getParent());
            Files.writeString(derived, rendered, StandardCharsets.UTF_8);
            Files.setPosixFilePermissions(derived, PosixFilePermissions.fromString(DESCRIPTOR_MODE));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write the derived descriptor " + derived.toAbsolutePath(), e);
        }
        return derived;
    }

    /** One origin key's value, retargeted from {@code sourceOrigin} at {@code origin}. */
    private static String retargeted(Path source, String key, Object value, String sourceOrigin, String origin) {
        String configured = String.valueOf(value);
        assertTrue(configured.equals(sourceOrigin) || configured.startsWith(sourceOrigin + "/"),
                () -> key + " of " + source + " must name the origin " + sourceOrigin + ", was " + configured);
        return origin + configured.substring(sourceOrigin.length());
    }

    /**
     * Adds, in dotted form below {@code prefix}, every key whose value differs between two parsed YAML
     * mappings — present in one only (a key present with a null value counts as present), or present in
     * both with unequal values. Nested mappings are
     * compared member by member; a list is a value and compared whole.
     */
    private static void collectDifferingKeys(String prefix, Map<String, Object> left, Map<String, Object> right,
            Set<String> differing) {
        Set<String> keys = new TreeSet<>(left.keySet());
        keys.addAll(right.keySet());
        for (String key : keys) {
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            Object leftValue = left.get(key);
            Object rightValue = right.get(key);
            if (leftValue instanceof Map<?, ?> && rightValue instanceof Map<?, ?>) {
                collectDifferingKeys(path, descriptorMapping(leftValue, path), descriptorMapping(rightValue, path),
                        differing);
            } else if (left.containsKey(key) != right.containsKey(key) || !Objects.equals(leftValue, rightValue)) {
                differing.add(path);
            }
        }
    }

    static Map<String, Object> loadDescriptor(Path descriptor) {
        try (Reader reader = Files.newBufferedReader(descriptor, StandardCharsets.UTF_8)) {
            return descriptorMapping(new Yaml().load(reader), descriptor.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the descriptor " + descriptor.toAbsolutePath(), e);
        }
    }

    /**
     * Reads a parsed YAML node as a mapping with string keys. The result is a copy, so a caller that
     * changes a nested mapping writes it back into its parent.
     */
    static Map<String, Object> descriptorMapping(Object node, String what) {
        Map<?, ?> raw = assertInstanceOf(Map.class, node, () -> what + " must be a mapping");
        Map<String, Object> typed = new LinkedHashMap<>();
        raw.forEach((key, value) -> typed.put(String.valueOf(key), value));
        return typed;
    }

    // ---------------------------------------------------------------------------------------------
    // Dedicated networks and auxiliary containers
    // ---------------------------------------------------------------------------------------------

    /**
     * Creates a dedicated docker network for one rig. Network names are global to the docker daemon,
     * so the caller gives it a unique name and removes it with {@link #removeNetwork(String)}.
     *
     * @param network the unique network name
     */
    static void createNetwork(String network) {
        docker("create the docker network " + network, "network", "create", network);
    }

    /**
     * Removes a dedicated docker network on teardown. Every container must have left it first; a
     * failure is returned rather than raised, so it cannot mask the outcome of the test it served.
     *
     * @param network the network name
     * @return the docker output, or a marker naming the failure
     */
    static String removeNetwork(String network) {
        return dockerQuietly("network", "rm", network);
    }

    /**
     * Connects an already running container to a further network, where the other containers of that
     * network reach it under {@code alias}.
     * <p>
     * It is for a container of the compose stack that a rig borrows, such as the echo upstream. A
     * container a test starts itself goes onto a second network through
     * {@link #startAuxiliaryContainerOnNetworks(String, String, List, List, List)} only, which is where
     * the publication rule can still see it.
     *
     * @param network   the network to join
     * @param container the running container
     * @param alias     the name it is reachable under on that network
     */
    static void connectToNetwork(String network, String container, String alias) {
        docker("connect " + container + " to the docker network " + network, "network", "connect",
                "--alias", alias, network, container);
    }

    /**
     * Disconnects a container from a network on teardown; a failure is returned rather than raised.
     *
     * @param network   the network to leave
     * @param container the container
     * @return the docker output, or a marker naming the failure
     */
    static String disconnectFromNetwork(String network, String container) {
        return dockerQuietly("network", "disconnect", network, container);
    }

    /**
     * Starts a named auxiliary container — a stub or a proxy a rig places beside its gateway — detached,
     * from an arbitrary image.
     *
     * @param name       the unique container name
     * @param image      the image reference
     * @param runOptions the {@code docker run} options placed before the image (network, alias, published
     *                   ports, mounts, environment), verbatim
     * @param command    the arguments placed after the image, verbatim; possibly empty
     */
    static void startAuxiliaryContainer(String name, String image, List<String> runOptions, List<String> command) {
        List<String> arguments = auxiliaryContainerArguments(List.of("run", "-d"), name, image, runOptions, command, 0);
        docker("start the auxiliary container " + name + " from " + image, arguments.toArray(String[]::new));
    }

    /**
     * Starts a named auxiliary container that has to be on more than one network before its process
     * starts — a proxy that resolves an upstream of another network at start-up. The container is
     * created on the network its options name, attached to each further network, and only then
     * started.
     * <p>
     * Such a container may publish no port on loopback; the start is refused before any docker call
     * otherwise.
     *
     * @param name            the unique container name
     * @param image           the image reference
     * @param runOptions      the {@code docker create} options placed before the image, verbatim
     * @param command         the arguments placed after the image, verbatim; possibly empty
     * @param furtherNetworks the networks the container is attached to before it starts
     */
    static void startAuxiliaryContainerOnNetworks(String name, String image, List<String> runOptions,
            List<String> command, List<String> furtherNetworks) {
        List<String> arguments = auxiliaryContainerArguments(List.of("create"), name, image, runOptions, command,
                furtherNetworks.size());
        docker("create the auxiliary container " + name + " from " + image, arguments.toArray(String[]::new));
        for (String network : furtherNetworks) {
            docker("attach " + name + " to the docker network " + network, "network", "connect", network, name);
        }
        docker("start the auxiliary container " + name, "start", name);
    }

    /**
     * Assembles — without running anything — the docker arguments that create an auxiliary container,
     * after the refusal both start paths owe: the options must leave no dead host port.
     *
     * @param verb            the docker verb and its own flags: {@code run -d} or {@code create}
     * @param name            the unique container name
     * @param image           the image reference
     * @param runOptions      the options placed before the image
     * @param command         the arguments placed after the image
     * @param furtherNetworks the number of networks the container is attached to afterwards
     * @return the docker arguments, beginning with the verb
     */
    static List<String> auxiliaryContainerArguments(List<String> verb, String name, String image,
            List<String> runOptions, List<String> command, int furtherNetworks) {
        assertLeavesNoDeadHostPort(name, runOptions, furtherNetworks);
        List<String> arguments = new ArrayList<>(verb);
        arguments.addAll(List.of("--name", name));
        arguments.addAll(runOptions);
        arguments.add(image);
        arguments.addAll(command);
        return arguments;
    }

    /**
     * Force-removes a container on teardown, running or not; a failure is returned rather than raised.
     *
     * @param container the container name
     * @return the docker output, or a marker naming the failure
     */
    static String removeContainer(String container) {
        return dockerQuietly("rm", "-f", container);
    }

    /**
     * Restarts a one-off gateway and reads its management port again from docker rather than assuming
     * it. The port is fixed ({@link #managementPortPublication(int)}), so the value read back is the one
     * published before the restart; reading it confirms the restarted container still publishes it.
     *
     * @param gateway the container name
     * @return the loopback host port the management interface is published on after the restart
     */
    static String restartGateway(String gateway) {
        docker("restart the one-off gateway " + gateway, "restart", gateway);
        return publishedPort(gateway, 9000);
    }

    /**
     * Waits for a one-off container to stop and returns the exit status of its process — for a gateway
     * that refuses its own start, whose readiness can therefore never be polled to an answer.
     * {@code docker wait} blocks until the container stops, and the wait is bounded like every docker
     * call of this harness. A container that is still running when that bound passes fails the test,
     * with the gateway log.
     *
     * @param container the container name
     * @return the exit status of the container's process
     */
    static int awaitExit(String container) {
        DockerRun run = runDocker("wait", container);
        assertEquals(0, run.exitCode(), () -> "the container " + container + " did not stop within "
                + DOCKER_TIMEOUT_SECONDS + "s: " + run.output() + " " + gatewayLog(container));
        String status = run.output().lines().map(String::strip).filter(line -> !line.isEmpty())
                .reduce((first, second) -> second).orElse("");
        assertTrue(status.matches("-?\\d+"), () -> "docker wait reported no exit status for " + container
                + ": '" + run.output() + "'");
        return Integer.parseInt(status);
    }

    /**
     * Fails fast when a descriptor about to be bind-mounted is not readable by others, naming the file
     * and the cause instead of letting the gateway exit at boot.
     *
     * @param descriptor the descriptor the one-off gateway will mount
     */
    private static void assertReadableByTheGatewayUser(Path descriptor) {
        Set<PosixFilePermission> permissions;
        try {
            permissions = Files.getPosixFilePermissions(descriptor);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the file mode of the one-off gateway descriptor "
                    + descriptor.toAbsolutePath(), e);
        }
        assertTrue(permissions.contains(PosixFilePermission.OTHERS_READ),
                () -> "the one-off gateway descriptor " + descriptor.toAbsolutePath() + " has mode "
                        + PosixFilePermissions.toString(permissions) + ", which is not readable by others: the "
                        + IMAGE + " image runs as a different uid than this build, so the gateway could not read "
                        + "its own configuration and would exit at boot. Make the descriptor world-readable "
                        + "after writing it.");
    }

    /**
     * The compose network the real Keycloak is attached to, read from the running project rather than
     * restated — the project name follows {@code COMPOSE_PROJECT_NAME} or the module directory, and the
     * network name follows the project.
     *
     * @return the name of the single network the compose Keycloak container is attached to
     */
    static String composeNetwork() {
        Map<String, String> containers = ContainerHealthInspector.composeContainers();
        String keycloak = containers.get(KEYCLOAK_SERVICE);
        assertNotNull(keycloak, () -> "the compose project runs no '" + KEYCLOAK_SERVICE + "' service: " + containers);
        List<String> networks = docker("read the Keycloak container's networks", "inspect", "--format",
                "{{range $name, $settings := .NetworkSettings.Networks}}{{println $name}}{{end}}", keycloak)
                .lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        assertEquals(1, networks.size(), () -> "expected the compose Keycloak on exactly one network, found " + networks);
        return networks.getFirst();
    }

    /**
     * The loopback host port docker published for a container port.
     *
     * @param container     the container name
     * @param containerPort the port inside the container
     * @return the published host port
     */
    static String publishedPort(String container, int containerPort) {
        String mapping = docker("read the published port " + containerPort, "port", container, containerPort + "/tcp")
                .lines().findFirst().orElse("");
        int colon = mapping.lastIndexOf(':');
        assertTrue(colon > 0 && colon < mapping.length() - 1,
                () -> "unexpected docker port mapping for " + containerPort + ": '" + mapping + "'");
        return mapping.substring(colon + 1).strip();
    }

    // ---------------------------------------------------------------------------------------------
    // Readiness
    // ---------------------------------------------------------------------------------------------

    /**
     * Polls the readiness endpoint until an answer satisfies {@code accepted}.
     *
     * @param gateway          the container name, for the diagnostic log on timeout
     * @param managementOrigin the published management origin
     * @param accepted         the predicate the awaited answer satisfies
     * @param timeoutSeconds   how long to poll
     * @param what             what is awaited, for the failure message
     * @return the first accepted answer
     */
    @SuppressWarnings("java:S2925") // NOSONAR java:S2925 - bounded poll of an external container's state
    static Response awaitReadiness(String gateway, String managementOrigin, Predicate<Response> accepted,
            long timeoutSeconds, String what) {
        long deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        String lastObservation = "no answer yet";
        while (System.nanoTime() < deadline) {
            try {
                Response response = readiness(managementOrigin);
                if (accepted.test(response)) {
                    return response;
                }
                lastObservation = response.statusCode() + " " + response.asString();
            } catch (IOException notAnsweringYet) {
                lastObservation = notAnsweringYet.toString();
            }
            sleepPollInterval();
        }
        return fail("timed out after " + timeoutSeconds + "s waiting for " + what + ". Last observation: "
                + lastObservation + " " + gatewayLog(gateway));
    }

    /**
     * One readiness request against the management interface.
     *
     * @param managementOrigin the published management origin
     * @return the readiness answer, whatever its status
     * @throws IOException while the interface is not answering yet. RestAssured runs on Groovy and
     *                     rethrows the HTTP client's connection-level failure — a refused connection,
     *                     a reset, an unanswered request, an aborted TLS handshake, all
     *                     {@link IOException}s — without declaring it; declaring it here is what lets
     *                     the poll catch exactly that family rather than every runtime failure
     */
    @SuppressWarnings("java:S1130") // NOSONAR java:S1130 - RestAssured rethrows IOException undeclared (Groovy)
    private static Response readiness(String managementOrigin) throws IOException {
        // Bounded per request, so the poll's own deadline is reached even when the port accepts the
        // connection and then stays silent: an abandoned read is an IOException like every other
        // "not answering yet".
        return given()
                .config(BffKeycloakLoginFlow.clientDeadlines(READINESS_REQUEST_TIMEOUT_SECONDS,
                        READINESS_REQUEST_TIMEOUT_SECONDS))
                .relaxedHTTPSValidation()
                .baseUri(managementOrigin)
                .basePath("")
                .when()
                .get(BaseIntegrationTest.managementRootPath() + "/health/ready");
    }

    /**
     * Asserts, with one request, that the application listener of a one-off gateway answers at the
     * origin its application port is published on. Any HTTP answer satisfies it; a connection that is
     * refused, reset or never answered fails it, with the port mapping and the gateway log.
     * <p>
     * The readiness poll reaches the management port, which is published on loopback. The application
     * port is published on every interface and is reached over a different mapping, so readiness
     * {@code UP} says nothing about it. This is the check for that second mapping.
     * It is made once and is not a wait: it turns an unreachable application port into a failure of the
     * rig's start that names the port, instead of a socket error in whichever test request comes first.
     * <p>
     * The failure it names is the dead host port: the container is up, its management port answers,
     * and every connection to the published application port is reset. See
     * {@link #assertLeavesNoDeadHostPort(String, List, int)} for what leaves a port in that state.
     *
     * @param gateway           the container name, for the port mapping and the diagnostic log
     * @param applicationOrigin the origin the application port is published on
     */
    static void assertApplicationPortAnswers(String gateway, String applicationOrigin) {
        try {
            applicationProbe(applicationOrigin);
        } catch (IOException unanswered) {
            fail("the gateway " + gateway + " reports readiness on its management port, but its application "
                    + "listener does not answer at " + applicationOrigin + ": " + unanswered + ". Published ports: "
                    + dockerQuietly("port", gateway) + ". The container is up and the published port resets: "
                    + "that is a dead host port. On Rancher Desktop under WSL 2 a host port number stays dead "
                    + "after the removal of a container that had two loopback publications, or one loopback "
                    + "publication while attached to two networks, whichever container publishes it afterwards. "
                    + "Move this gateway to a fixed port no such container has published and record the dead "
                    + "one in doc/development/integration-test-topology.adoc. " + gatewayLog(gateway), unanswered);
        }
    }

    /**
     * One request against the application listener.
     *
     * @param applicationOrigin the published application origin
     * @return the answer, whatever its status
     * @throws IOException when the listener does not answer; RestAssured rethrows the HTTP client's
     *                     connection-level failure without declaring it, as the readiness request does
     */
    @SuppressWarnings("java:S1130") // NOSONAR java:S1130 - RestAssured rethrows IOException undeclared (Groovy)
    private static Response applicationProbe(String applicationOrigin) throws IOException {
        return given()
                .relaxedHTTPSValidation()
                .baseUri(applicationOrigin)
                .basePath("")
                .redirects().follow(false)
                .when()
                .get("/");
    }

    /**
     * Reads one datum of the gateway's own readiness check out of the SmallRye health payload.
     *
     * @param response the readiness answer
     * @param key      the datum name
     * @return the datum's value; never {@code null} — a missing datum fails the assertion instead
     */
    static Object readinessData(Response response, String key) {
        Object value = response.path("checks.find { it.name == '" + READINESS_CHECK + "' }.data." + key);
        assertNotNull(value, () -> "the " + READINESS_CHECK + " check carries no '" + key + "' datum: "
                + response.asString());
        return value;
    }

    /**
     * Asserts the readiness payload of a single-issuer gateway is a non-disclosing {@code DOWN}: 503,
     * {@code jwks} {@code loading} or {@code unavailable}, one issuer configured and none loaded, and
     * none of {@code undisclosed} anywhere in the payload. The management interface may legitimately be
     * plain HTTP, so the payload owes the caller a state, never the issuer's name, its URL or the host
     * the key set is fetched from.
     *
     * @param gateway     the container name, for the diagnostic log
     * @param down        the readiness answer
     * @param undisclosed the literals the payload must not contain
     */
    static void assertReportsDown(String gateway, Response down, List<String> undisclosed) {
        String body = down.asString();
        Object jwks = readinessData(down, "jwks");
        assertAll("readiness is DOWN while the issuer has no key set",
                () -> assertEquals(503, down.statusCode(), () -> "readiness must answer 503 while DOWN: " + body),
                () -> assertEquals("DOWN", down.path("status"), () -> body),
                () -> assertTrue(Set.of("loading", "unavailable").contains(jwks),
                        () -> "jwks must be 'loading' or 'unavailable', was " + jwks + ": " + body),
                () -> assertEquals(1, ((Number) readinessData(down, "issuers")).intValue(), () -> body),
                () -> assertEquals(0, ((Number) readinessData(down, "issuers_loaded")).intValue(), () -> body));
        for (String secret : undisclosed) {
            assertFalse(body.contains(secret), () -> "the DOWN payload must not disclose '" + secret + "': " + body
                    + " " + gatewayLog(gateway));
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Logs
    // ---------------------------------------------------------------------------------------------

    /**
     * Polls the gateway's merged container output until it carries {@code record}.
     *
     * @param gateway        the container name
     * @param record         the log record identifier awaited
     * @param timeoutSeconds how long the record may take to appear
     * @param why            what the record proves, for the failure message
     */
    @SuppressWarnings("java:S2925") // NOSONAR java:S2925 - bounded wait for a container log line
    static void awaitLogRecord(String gateway, String record, long timeoutSeconds, String why) {
        long deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        while (System.nanoTime() < deadline) {
            if (docker("read the gateway log", "logs", gateway).contains(record)) {
                return;
            }
            sleepPollInterval();
        }
        fail(why + " (waited " + timeoutSeconds + "s). " + gatewayLog(gateway));
    }

    /**
     * The number of lines of a one-off gateway's own container output that carry every one of
     * {@code fragments}: a record identifier and, where the identifier alone is not specific enough,
     * the reason the record renders.
     * <p>
     * A count, not a presence check: a line an earlier request left behind would satisfy a presence
     * check for a later one, so a suite compares the count before and after the request under test.
     * The count reads the container's output, never an instance log file of the compose stack, so a
     * record another suite causes on another gateway is not counted.
     *
     * @param gateway   the container name
     * @param fragments the texts a counted line carries, all of them; at least one
     * @return the number of such lines
     */
    static long gatewayLogLineCount(String gateway, String... fragments) {
        assertTrue(fragments.length > 0, "a counted line must be described by at least one fragment");
        return docker("read the log of the one-off gateway " + gateway, "logs", gateway).lines()
                .filter(line -> Stream.of(fragments).allMatch(line::contains))
                .count();
    }

    /**
     * Waits, for at most {@code timeout}, for {@link #gatewayLogLineCount(String, String...)} to rise
     * above {@code countBefore}, and asserts nothing. A record is written before the response that
     * caused it is sent, but the container runtime can surface it a moment later, so the count is read
     * again briefly rather than once.
     *
     * @param gateway     the container name
     * @param countBefore the count read before the request under test was sent
     * @param timeout     how long the count may take to rise
     * @param fragments   the texts a counted line carries, all of them
     * @return the count once it had risen, or the last count read when it had not
     */
    static long awaitGatewayLogLineCountAbove(String gateway, long countBefore, Duration timeout,
            String... fragments) {
        long deadline = System.nanoTime() + timeout.toNanos();
        long observed = gatewayLogLineCount(gateway, fragments);
        while (observed <= countBefore && System.nanoTime() < deadline) {
            sleepPollInterval();
            observed = gatewayLogLineCount(gateway, fragments);
        }
        return observed;
    }

    /**
     * The gateway's merged container output, prefixed for use in a failure message.
     *
     * @param gateway the container name
     * @return the log, or a marker when docker itself could not produce it
     */
    static String gatewayLog(String gateway) {
        return "Gateway log:\n" + dockerQuietly("logs", gateway);
    }

    // ---------------------------------------------------------------------------------------------
    // Requests
    // ---------------------------------------------------------------------------------------------

    /**
     * Fetches the bearer-gated asset and reports the status.
     *
     * @param applicationOrigin the published application origin
     * @param bearer            the access token to present, or {@code null} to send no {@code Authorization}
     * @return the HTTP status answered
     */
    static int securedAssetStatus(String applicationOrigin, String bearer) {
        var request = given().relaxedHTTPSValidation().baseUri(applicationOrigin).basePath("");
        if (bearer != null) {
            request = request.header("Authorization", "Bearer " + bearer);
        }
        return request.when().get(SECURE_ASSET).statusCode();
    }

    /**
     * Mints an access token from the compose Keycloak's {@code integration} realm, with the password
     * grant of the realm's token-mint client — the one client that allows direct access grants.
     * Keycloak runs with the static hostname {@code https://localhost:1443}, so the token's {@code iss}
     * is the published identity ({@code https://localhost:1443/realms/integration}) the one-off
     * descriptors declare as their issuer, whichever origin the token was minted through; those
     * descriptors reach the same Keycloak over {@code keycloak:8443} only for the key set and, where
     * they carry an {@code oidc} block, through {@code oidc.back_channel_origin}.
     *
     * @return the access token
     */
    static String mintIntegrationRealmToken() {
        String token = given().relaxedHTTPSValidation()
                .contentType("application/x-www-form-urlencoded")
                .formParam("grant_type", "password")
                .formParam("client_id", BearerValidationIT.TOKEN_MINT_CLIENT_ID)
                .formParam("client_secret", BearerValidationIT.TOKEN_MINT_CLIENT_SECRET)
                .formParam("username", "integration-user")
                .formParam("password", "integration-password")
                .formParam("scope", "openid")
                .when().post(KEYCLOAK_ORIGIN + "/realms/integration/protocol/openid-connect/token")
                .then().statusCode(200)
                .extract().path("access_token");
        assertNotNull(token, "the integration realm must mint an access token");
        return token;
    }

    // ---------------------------------------------------------------------------------------------
    // Docker process plumbing
    // ---------------------------------------------------------------------------------------------

    @SuppressWarnings("java:S2925") // NOSONAR java:S2925 - the poll cadence of a bounded external wait
    private static void sleepPollInterval() {
        try {
            Thread.sleep(POLL_INTERVAL_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while polling a one-off gateway", interrupted);
        }
    }

    /**
     * Runs one docker command and returns its merged output, failing the test on a non-zero exit.
     *
     * @param description what the command does, for the failure message
     * @param arguments   the docker arguments
     * @return the merged, stripped output
     */
    static String docker(String description, String... arguments) {
        DockerRun run = runDocker(arguments);
        assertEquals(0, run.exitCode(), () -> "could not " + description + " — is " + IMAGE
                + " built and the compose stack up? Output: " + run.output());
        return run.output();
    }

    /**
     * Runs one docker command for teardown or diagnostics, where a failure must not mask the outcome
     * of the test it served.
     *
     * @param arguments the docker arguments
     * @return the merged output, or a marker naming the failure
     */
    static String dockerQuietly(String... arguments) {
        try {
            return runDocker(arguments).output();
        } catch (UncheckedIOException | IllegalStateException failure) {
            // Exactly the two failures runDocker raises: the process could not be started or read,
            // or the wait was interrupted.
            return "<docker " + String.join(" ", arguments) + " failed: " + failure + ">";
        }
    }

    /**
     * The outcome of one docker invocation.
     *
     * @param exitCode the process exit status
     * @param output   its merged stdout and stderr, stripped
     */
    private record DockerRun(int exitCode, String output) {
    }

    /**
     * Runs one docker command, waiting for it before reading its output — which is redirected to a
     * file so a large output (a container log) can never fill a pipe and deadlock the wait.
     *
     * @param arguments the docker arguments
     * @return the exit status and merged output
     */
    private static DockerRun runDocker(String... arguments) {
        List<String> command = new ArrayList<>();
        command.add("docker");
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        Path captured = null;
        try {
            captured = Files.createTempFile("api-sheriff-one-off-gateway-", ".out");
            builder.redirectOutput(captured.toFile());
            Process process = builder.start();
            if (!process.waitFor(Duration.ofSeconds(DOCKER_TIMEOUT_SECONDS))) {
                process.destroyForcibly();
                return new DockerRun(-1, "timed out after " + DOCKER_TIMEOUT_SECONDS + "s: " + command);
            }
            return new DockerRun(process.exitValue(), Files.readString(captured).strip());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot run " + command, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while running " + command, e);
        } finally {
            if (captured != null && !captured.toFile().delete()) {
                captured.toFile().deleteOnExit();
            }
        }
    }
}
