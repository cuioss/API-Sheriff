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
package de.cuioss.sheriff.gateway.config;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.cuioss.sheriff.gateway.config.load.EnvSecretResolver;
import de.cuioss.tools.logging.CuiLogger;
import org.eclipse.microprofile.config.spi.ConfigSource;
import org.eclipse.microprofile.config.spi.ConfigSourceProvider;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Projects the neutral policy blocks of {@code gateway.yaml} — {@code management} and
 * {@code access_log} — onto the {@code quarkus.*} keys that no other seam can reach.
 * <p>
 * Both blocks share one property: the Quarkus machinery they govern is built from configuration
 * alone, before or outside the CDI container, so a bean cannot reach it. The management interface is
 * built without enumerating any {@code HttpServerOptionsCustomizer}, and the access-log handler is
 * built by the HTTP recorder from {@code quarkus.http.access-log.*} as the router is assembled. The only
 * remaining lever on either is the configuration the recorder reads. Hence this source.
 * <p>
 * The sibling top-level {@code tls} block is deliberately <em>not</em> read here. It governs the
 * terminated listener, which has a live CDI seam
 * ({@link de.cuioss.sheriff.gateway.tls.TlsServerCustomizer}) able to observe and overwrite the SSL
 * options Quarkus actually built — a strictly better instrument than projecting configuration blind.
 * Parsing it here as well would be a second reader of a block this source has no key to emit for.
 * <p>
 * <strong>Why the ordinal must beat the environment.</strong> The ordinal is deliberately above the
 * environment-variable source's 300, because a policy this source projects has to win over the same
 * knob supplied as a deployment environment variable — otherwise a policy named in
 * {@code gateway.yaml} would silently not take effect. That is safe only because of the
 * policy-keys-only constraint below: no deployment-bound knob is ever projected, so nothing the
 * deployment owns — ports, trust material, key material — can be outranked by surprise.
 * <p>
 * <strong>Hard constraint — never project {@code quarkus.tls.key-store.*} (or any other key
 * material into the DEFAULT TLS registry bucket).</strong> {@code HttpServerOptionsUtils}'
 * management-interface lookup falls back to {@code registry.getDefault()} when
 * {@code quarkus.management.tls-configuration-name} is absent, and it takes that fallback only when
 * the default bucket actually carries key material (upstream quarkus issue 43380). This project's
 * default bucket is empty — the server certificate arrives through
 * {@code quarkus.http.ssl.certificate.*} — so management TLS today is exactly what
 * {@code quarkus.management.ssl.certificate.*} says it is. Populating the default bucket from here
 * would silently switch the management interface to HTTPS through a path no configuration file
 * mentions.
 * <p>
 * <strong>Why a second, lower-ordinal source is forbidden.</strong> Outranking the environment for
 * <em>every</em> key would be an operator surprise, and the obvious fix — a second source at a lower
 * ordinal for the keys the environment should still win — is explicitly rejected by ADR-0025. The
 * constraint that makes the split unnecessary is that this source projects <em>policy keys only</em>:
 * it never projects a port, never projects trust material, and never projects key material, so no
 * deployment-bound knob can be outranked in the first place. A single ordinal is therefore both
 * sufficient and safer.
 * <p>
 * <strong>Why it cannot read {@link de.cuioss.sheriff.gateway.config.model.GatewayConfig}.</strong> A
 * {@code ConfigSource} is instantiated while the configuration system itself is being built, long
 * before CDI exists — so the bound model, its loader, and its validator are all unavailable. This
 * class therefore re-reads {@code gateway.yaml} directly with SnakeYAML and parses only the policy
 * blocks it projects from. That is a deliberate, bounded duplication of a small slice of parsing, not
 * a second configuration pipeline: the authoritative parse, schema validation and semantic validation
 * still happen once, later, in {@code ConfigLoader} and {@code ConfigValidator}. A malformed or absent
 * document is silently ignored here, because failing the boot is that pipeline's job and doing it twice
 * would produce a worse, earlier, context-free error. For the access log the two parses are held
 * together after the fact: {@code ConfigProducer} refuses the boot when the switch, the pattern or the
 * request-start-time key the running gateway resolved differ from what the bound {@code access_log}
 * block projects — the case this source read a different directory than the loader, or a
 * higher-ordinal source outranked it.
 * <p>
 * <strong>What is projected — {@code management}.</strong> Exactly one key, and only when
 * {@code gateway.yaml} declares {@code management.tls.enabled: false}:
 * {@code quarkus.management.tls-configuration-name} is set to the key-less
 * {@value #PLAIN_MANAGEMENT_BUCKET} bucket the shipped {@code application.properties} declares
 * unconditionally. Selecting a bucket that carries no key material <em>is</em> the disable — the named
 * lookup resolves, the absent key material is null-guarded rather than throwing, and
 * {@code VertxHttpRecorder.initializeManagementInterface} substitutes the plain options because
 * {@code getKeyCertOptions()} is {@code null}. An absent or {@code true} value projects nothing, and
 * the no-projection is deliberate: HTTPS is the management interface's intended posture and needs no
 * key to express it (it is served only when key material is supplied; otherwise the port falls back to
 * plain HTTP), and projecting nothing is what keeps the deployment-level
 * {@code QUARKUS_MANAGEMENT_TLS_CONFIGURATION_NAME} a working route onto the same Quarkus key. The
 * neutral door and the deployment door are therefore two routes onto ONE lever rather than two
 * competing mechanisms — which is only true for as long as the secure case stays silent (ADR-0025).
 * <p>
 * <strong>What is projected — {@code access_log}.</strong> Whenever the document is readable, the
 * switch and the line format are both projected, every time: {@value #ACCESS_LOG_ENABLED} is
 * {@code true} only when {@code access_log.enabled} is what the loader binds as {@code true} — the
 * literal, or a {@code ${VAR}} / {@code ${VAR:-default}} placeholder resolving to it through the same
 * {@link EnvSecretResolver} — and {@code false} otherwise, and {@value #ACCESS_LOG_PATTERN} is always
 * the fixed {@link #ACCESS_LOG_LINE_PATTERN}. The {@code management} switch is read as a literal only:
 * a placeholder there projects no opt-out whatever it resolves to, so the management interface keeps
 * the posture its deployment keys select — HTTPS when key material is supplied.
 * The asymmetry with {@code management} is the point (ADR-0088): here the secure posture is "off, and
 * when on, this exact line", and silence would hand both keys to the environment — a
 * {@code QUARKUS_HTTP_ACCESS_LOG_PATTERN} could then widen the line to the request line or a header.
 * Projecting both keys at this ordinal makes {@code access_log.enabled} the one switch and the pattern
 * gateway-owned. When the log is on, {@value #RECORD_REQUEST_START_TIME} is projected {@code true} as
 * well, because the pattern's duration token reads the start time Quarkus records only under that
 * key. Each of these is a policy key, so the constraint above holds.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class NeutralPolicyConfigSource implements ConfigSource {

    /**
     * The ordinal of this source. Above the environment-variable source's 300 so a policy named in
     * {@code gateway.yaml} is not silently overridden by the same knob supplied as a deployment
     * environment variable; see the class Javadoc for why a single ordinal above environment is both
     * required and safe.
     */
    public static final int ORDINAL = 350;

    /**
     * The named TLS bucket the management opt-out selects. It carries no key material, and its
     * emptiness IS the mechanism — never add key material to it, and never declare a DEFAULT
     * {@code quarkus.tls.key-store.*} bucket (see the class Javadoc).
     */
    public static final String PLAIN_MANAGEMENT_BUCKET = "plain-management";

    /**
     * The Quarkus key the management opt-out projects. Runtime configuration, so the deployment can
     * reach the same lever through {@code QUARKUS_MANAGEMENT_TLS_CONFIGURATION_NAME}.
     */
    public static final String MANAGEMENT_TLS_CONFIGURATION_NAME = "quarkus.management.tls-configuration-name";

    /** The Quarkus switch of the main listener's access log, projected from {@code access_log.enabled}. */
    public static final String ACCESS_LOG_ENABLED = "quarkus.http.access-log.enabled";

    /** The Quarkus key carrying the access-log line format, always projected as {@link #ACCESS_LOG_LINE_PATTERN}. */
    public static final String ACCESS_LOG_PATTERN = "quarkus.http.access-log.pattern";

    /**
     * The Quarkus key that makes the HTTP layer record each request's start time — the input of the
     * pattern's duration token {@code %D}, which renders {@code -} without it. Projected {@code true}
     * only while the access log is on.
     */
    public static final String RECORD_REQUEST_START_TIME = "quarkus.http.record-request-start-time";

    /**
     * The routing-context data key under which the edge records the authentication branch it resolved
     * for a request ({@code none}, {@code bearer} or {@code session}), read back by the
     * {@code %{d,...}} token of {@link #ACCESS_LOG_LINE_PATTERN}. A request that ended before a route
     * was selected carries no branch, and the token renders {@code -}.
     */
    public static final String AUTH_BRANCH_DATA_KEY = "sheriff.auth-branch";

    /**
     * The one access-log line format, fixed and gateway-owned (ADR-0088): method ({@code %m}), path
     * without the query string ({@code %R}), protocol ({@code %H}), status ({@code %s}), body bytes
     * ({@code %b}), duration in milliseconds ({@code %D}) and the authentication branch.
     * <p>
     * The tokens are chosen against what Quarkus 3.40.1 actually reads: {@code %R} reads the request
     * path, while {@code %U} reads the request URI and {@code %r} the request line, both of which carry
     * the query string — so neither appears. No header ({@code %{i,...}}), response header
     * ({@code %{o,...}}), cookie ({@code %{c,...}}), query ({@code %q}, {@code %{q,...}}), all-headers
     * or remote-address token appears either, so an {@code Authorization}, {@code Cookie},
     * {@code Set-Cookie} or {@code Referer} value, a query-string secret and the client address can
     * never reach the line. The shipped {@code application.properties} declares the same value, and a
     * test requires the two to be equal.
     */
    public static final String ACCESS_LOG_LINE_PATTERN = "%m %R %H %s %b %D %{d," + AUTH_BRANCH_DATA_KEY + "}";

    private static final String NAME = "NeutralPolicyConfigSource[gateway.yaml]";
    private static final String MANAGEMENT_BLOCK = "management";
    private static final String ACCESS_LOG_BLOCK = "access_log";
    private static final String TLS_BLOCK = "tls";
    private static final String ENABLED_KEY = "enabled";
    private static final String CONFIG_DIR_PROPERTY = "sheriff.config.dir";
    private static final String CONFIG_DIR_ENV = "SHERIFF_CONFIG_DIR";
    private static final String DEFAULT_CONFIG_DIR = "config";
    private static final String GATEWAY_FILE = "gateway.yaml";
    /** The only blocks this source ever reads — the neutral policy blocks it projects from. */
    private static final List<String> POLICY_BLOCKS = List.of(MANAGEMENT_BLOCK, ACCESS_LOG_BLOCK);
    private static final int MAX_YAML_NESTING_DEPTH = 100;
    private static final int MAX_YAML_ALIASES = 50;
    private static final int MAX_YAML_STRING_LENGTH = 1024 * 1024;

    private static final CuiLogger LOGGER = new CuiLogger(NeutralPolicyConfigSource.class);

    private final Map<String, String> projected;

    /**
     * Reads {@code gateway.yaml} from the resolved configuration directory and computes the projected
     * key set once. The projection is immutable for the lifetime of the source, matching the
     * gateway's read-once-at-startup configuration model.
     */
    public NeutralPolicyConfigSource() {
        this(resolveConfigDir());
    }

    /**
     * Creates a source reading {@code gateway.yaml} from an explicit directory.
     *
     * @param configDir the directory holding {@code gateway.yaml}
     */
    public NeutralPolicyConfigSource(Path configDir) {
        this(configDir, new EnvSecretResolver());
    }

    /**
     * Creates a source reading {@code gateway.yaml} from an explicit directory and resolving a
     * placeholder in {@code access_log.enabled} through the given engine — package-private so a test
     * can supply a fixed environment lookup.
     *
     * @param configDir           the directory holding {@code gateway.yaml}
     * @param placeholderResolver the substitution engine the authoritative loader resolves the same
     *                            placeholder through
     */
    NeutralPolicyConfigSource(Path configDir, EnvSecretResolver placeholderResolver) {
        this.projected = project(readPolicyBlocks(configDir), placeholderResolver);
    }

    @Override
    public int getOrdinal() {
        return ORDINAL;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public Set<String> getPropertyNames() {
        return projected.keySet();
    }

    @Override
    public @Nullable String getValue(String propertyName) {
        return projected.get(propertyName);
    }

    @Override
    public Map<String, String> getProperties() {
        return projected;
    }

    /**
     * The access-log keys this source projects for a given switch — the one derivation the source
     * applies. The boot-time parity check in {@code ConfigProducer} does not call this method: it
     * compares each of the three resolved keys with an expectation of its own — the switch with the bound
     * switch, and while the log is on the pattern with {@link #ACCESS_LOG_LINE_PATTERN} and
     * {@value #RECORD_REQUEST_START_TIME} with {@code true}. That covers every key this map holds today;
     * a key added here does not reach the check until the check compares it too.
     *
     * @param enabled whether the bound {@code access_log} block switches the log on
     * @return the projected access-log keys and their values
     */
    public static Map<String, String> accessLogProjection(boolean enabled) {
        if (enabled) {
            return Map.of(ACCESS_LOG_ENABLED, Boolean.TRUE.toString(), ACCESS_LOG_PATTERN, ACCESS_LOG_LINE_PATTERN,
                    RECORD_REQUEST_START_TIME, Boolean.TRUE.toString());
        }
        return Map.of(ACCESS_LOG_ENABLED, Boolean.FALSE.toString(), ACCESS_LOG_PATTERN, ACCESS_LOG_LINE_PATTERN);
    }

    /**
     * Computes the keys this source projects from the parsed policy blocks.
     * <p>
     * An unreadable document projects nothing. A readable one always projects the access-log switch
     * and pattern, and additionally the management opt-out when — and only when —
     * {@code management.tls.enabled: false} is declared.
     */
    private static Map<String, String> project(@Nullable Map<String, Object> policyBlocks,
            EnvSecretResolver placeholderResolver) {
        if (policyBlocks == null) {
            return Map.of();
        }
        Map<String, String> keys = new HashMap<>(
                accessLogProjection(accessLogEnabled(policyBlocks, placeholderResolver)));
        if (managementTlsDisabled(policyBlocks)) {
            LOGGER.debug("gateway.yaml declares %s.%s.%s=false — selecting the key-less '%s' TLS bucket",
                    MANAGEMENT_BLOCK, TLS_BLOCK, ENABLED_KEY, PLAIN_MANAGEMENT_BUCKET);
            keys.put(MANAGEMENT_TLS_CONFIGURATION_NAME, PLAIN_MANAGEMENT_BUCKET);
        }
        return Map.copyOf(keys);
    }

    /**
     * Answers whether the document explicitly declares the management interface off TLS.
     * <p>
     * Every step is shape-guarded because this parse runs <em>before</em> the schema validates the
     * document: a block that is not a map, or an {@code enabled} that is not a boolean, is a document
     * {@code ConfigLoader} will reject moments later with a located error. Reading it as "not
     * explicitly disabled" keeps TLS on in the meantime, which is the fail-safe direction.
     */
    private static boolean managementTlsDisabled(Map<String, Object> policyBlocks) {
        return policyBlocks.get(MANAGEMENT_BLOCK) instanceof Map<?, ?> management
                && management.get(TLS_BLOCK) instanceof Map<?, ?> tls
                && Boolean.FALSE.equals(tls.get(ENABLED_KEY));
    }

    /**
     * Answers whether the document switches the access log on, deriving the switch from the value the
     * authoritative loader binds.
     * <p>
     * Two forms switch it on, the two {@code ConfigLoader} binds as {@code true}: the literal boolean
     * {@code true}, and a string carrying a {@code ${VAR}} or {@code ${VAR:-default}} placeholder that
     * resolves — through the same {@link EnvSecretResolver} engine and the same case-insensitive
     * {@code true} the loader's boolean typing applies — to {@code true}. Without this second form a
     * deployment that drives the switch from an environment variable would bind the log on while this
     * source projected it off, and the boot parity check would refuse a valid configuration.
     * <p>
     * Shape-guarded for the same reason as {@link #managementTlsDisabled}: every other shape — an absent
     * block, a block that is not a map, a quoted {@code "true"} without a placeholder, a placeholder that
     * names an unset variable without a default or is malformed — reads as off, which is the fail-safe
     * direction, and {@code ConfigLoader} rejects those shapes moments later with a located error. The
     * placeholder is resolved silently: a defaulted variable is reported once, by the loader.
     */
    private static boolean accessLogEnabled(Map<String, Object> policyBlocks, EnvSecretResolver placeholderResolver) {
        if (!(policyBlocks.get(ACCESS_LOG_BLOCK) instanceof Map<?, ?> accessLog)) {
            return false;
        }
        Object enabled = accessLog.get(ENABLED_KEY);
        if (enabled instanceof Boolean literal) {
            return literal;
        }
        return enabled instanceof String placeholder && placeholderResolver.hasReference(placeholder)
                && resolvesToTrue(placeholder, placeholderResolver);
    }

    /**
     * Resolves a placeholder-carrying {@code access_log.enabled} the way the loader does and answers
     * whether the result is the boolean {@code true}. A placeholder the engine refuses reads as off.
     */
    private static boolean resolvesToTrue(String placeholder, EnvSecretResolver placeholderResolver) {
        try {
            return Boolean.TRUE.toString().equalsIgnoreCase(placeholderResolver.resolve(placeholder, name -> {
                // reported by ConfigLoader, which resolves the same placeholder moments later
            }));
        } catch (EnvSecretResolver.MissingVariableException | EnvSecretResolver.MalformedPlaceholderException e) {
            LOGGER.debug(e, "Cannot resolve %s.%s — projecting the access log off", ACCESS_LOG_BLOCK, ENABLED_KEY);
            return false;
        }
    }

    /**
     * Parses {@code gateway.yaml} and returns only the policy blocks this source reads.
     * Returns {@code null} when the document is absent or cannot be parsed — the authoritative
     * loader reports those failures with full context, so this early pass stays silent.
     */
    private static @Nullable Map<String, Object> readPolicyBlocks(Path configDir) {
        Path gateway = configDir.resolve(GATEWAY_FILE);
        if (!Files.isRegularFile(gateway)) {
            LOGGER.debug("No %s under %s — projecting no key", GATEWAY_FILE, configDir);
            return null;
        }
        try (Reader reader = Files.newBufferedReader(gateway)) {
            Object document = new Yaml(hardenedLoaderOptions()).load(reader);
            if (!(document instanceof Map<?, ?> root)) {
                return null;
            }
            return policyBlocksOf(root);
            // Deliberately broad and deliberately silent at DEBUG: any parse or I/O failure here is
            // re-encountered by ConfigLoader moments later, which reports it as a collected,
            // located ConfigError and fails the boot. Rethrowing would replace that precise
            // diagnostic with a context-free failure from inside config-system construction.
            // cui-rewrite:disable InvalidExceptionUsageRecipe
        } catch (Exception e) {
            LOGGER.debug(e, "Cannot pre-read %s — projecting no key", gateway);
            return null;
        }
    }

    private static Map<String, Object> policyBlocksOf(Map<?, ?> root) {
        Map<String, Object> blocks = HashMap.newHashMap(POLICY_BLOCKS.size());
        for (String block : POLICY_BLOCKS) {
            if (root.get(block) instanceof Map<?, ?> value) {
                blocks.put(block, value);
            }
        }
        return blocks;
    }

    /**
     * Resolves the configuration directory the same way the boot pipeline does, but without the
     * configuration system — which is still under construction when this source is created. The
     * system property and the environment variable are read directly; the default matches
     * {@code application.properties}' {@code sheriff.config.dir=config}.
     */
    private static Path resolveConfigDir() {
        String configured = System.getProperty(CONFIG_DIR_PROPERTY);
        if (configured == null || configured.isBlank()) {
            configured = System.getenv(CONFIG_DIR_ENV);
        }
        if (configured == null || configured.isBlank()) {
            configured = DEFAULT_CONFIG_DIR;
        }
        return Path.of(configured);
    }

    /**
     * The same YAML expansion / nesting bomb caps the authoritative loader applies, so this earlier
     * pass cannot be turned into a denial-of-service vector by a document the loader would reject.
     */
    private static LoaderOptions hardenedLoaderOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(MAX_YAML_ALIASES);
        options.setNestingDepthLimit(MAX_YAML_NESTING_DEPTH);
        options.setCodePointLimit(MAX_YAML_STRING_LENGTH);
        return options;
    }

    /**
     * Discovers {@link NeutralPolicyConfigSource} for both the JVM and the native image.
     * <p>
     * Registration goes through a provider rather than listing the source directly under
     * {@code META-INF/services/org.eclipse.microprofile.config.spi.ConfigSource} so the source is
     * constructed when the configuration system asks for it — at which point the
     * {@code sheriff.config.dir} system property or environment variable it resolves is already
     * observable.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    public static final class Provider implements ConfigSourceProvider {

        /**
         * Creates the provider. Invoked reflectively by the {@link java.util.ServiceLoader}.
         */
        public Provider() {
            // ServiceLoader requires an accessible no-argument constructor.
        }

        @Override
        public Iterable<ConfigSource> getConfigSources(ClassLoader forClassLoader) {
            return List.of(new NeutralPolicyConfigSource());
        }
    }
}
