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

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import de.cuioss.sheriff.gateway.config.ConfigLogMessages;
import de.cuioss.sheriff.gateway.config.NeutralPolicyConfigSource;
import de.cuioss.sheriff.gateway.config.boot.ConfigBootPipeline;
import de.cuioss.sheriff.gateway.config.load.ConfigError;
import de.cuioss.sheriff.gateway.config.load.EnvSecretResolver;
import de.cuioss.sheriff.gateway.config.model.AccessLogConfig;
import de.cuioss.sheriff.gateway.config.model.EdgeHardeningConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.Metadata;
import de.cuioss.sheriff.gateway.config.model.ResolvedTopology;
import de.cuioss.sheriff.gateway.config.validation.rule.RuleSupport;
import de.cuioss.sheriff.gateway.edge.admission.EdgeHardeningOptions;
import de.cuioss.sheriff.gateway.portal.PortalCatalog;
import de.cuioss.sheriff.gateway.routing.RouteTable;
import de.cuioss.tools.logging.CuiLogger;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.runtime.configuration.MemorySize;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * The framework-bound producer that assembles the file-based configuration once,
 * at boot, and exposes the immutable result as CDI beans.
 * <p>
 * It runs the framework-agnostic boot pipeline through the shared
 * {@link ConfigBootPipeline} seam — load, endpoint-enablement filter, topology resolution,
 * semantic validation, route-table assembly — the same seam the offline configuration
 * check runs, so the boot and that check cannot reach different verdicts. The producer
 * supplies the two collaborators only it owns: the {@link EnvSecretResolver} and the
 * Vert.x {@code quarkus.http.limits.max-body-size} ceiling (ADR-0023), against which the
 * seam checks the largest declared {@code max_body_bytes}, because the framework rejects an
 * over-ceiling request in a root handler in front of the gateway router and the declared
 * cap would never be reached. On an assembled document it additionally compares the access log the
 * running gateway resolved with the one the bound {@code access_log} block projects (ADR-0088). Every
 * refusal of the pipeline — a loader, topology, validation, body-limit or route-table violation — and
 * an access-log parity refusal arrive as violation entries and
 * abort through one path: the producer logs every problem through structured ERROR
 * {@link ConfigLogMessages} records and throws, so Quarkus exits non-zero and never
 * serves on partial configuration. On success it emits the {@code CONFIG_LOADED}
 * INFO record carrying the audit {@code config_version} — a free-form configured string, so it is
 * rendered through {@link RuleSupport#renderForMessage} first and cannot forge a boot log line
 * (CWE-117) — and publishes the bound
 * {@link GatewayConfig}, the assembled {@link RouteTable}, the {@link ResolvedTopology},
 * the resolved {@link EdgeHardeningOptions} admission budget and the application portal's
 * {@link PortalCatalog} — derived from the same enabled endpoint list as the route table — as beans.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@ApplicationScoped
public class ConfigProducer {

    private static final CuiLogger LOGGER = new CuiLogger(ConfigProducer.class);

    /** The JSON pointer of {@code access_log.enabled} in {@code gateway.yaml}. */
    // java:S1075 — a fixed JSON-pointer into the config document (schema key), not a customizable URI/filesystem path.
    @SuppressWarnings("java:S1075")
    static final String ACCESS_LOG_ENABLED_POINTER = "/access_log/enabled";

    /** The JSON pointer of the {@code access_log} block in {@code gateway.yaml}. */
    // java:S1075 — a fixed JSON-pointer into the config document (schema key), not a customizable URI/filesystem path.
    @SuppressWarnings("java:S1075")
    static final String ACCESS_LOG_POINTER = "/access_log";

    @ConfigProperty(name = "sheriff.config.dir", defaultValue = "config")
    String configDir;

    /**
     * The Vert.x request-body ceiling the framework enforces in a root handler in front of the
     * gateway router. Injected here rather than in {@code ConfigValidator}, which runs on the
     * pre-boot path and carries no framework dependency (ADR-0062), so Quarkus-key knowledge stays
     * at this seam.
     */
    @ConfigProperty(name = "quarkus.http.limits.max-body-size")
    MemorySize frameworkBodyLimit;

    /**
     * The access-log switch the running gateway resolved, after every configuration source was
     * arbitrated. Compared with the bound {@code access_log} block at boot (see
     * {@link #accessLogParityViolations}); held here for the same reason as {@link #frameworkBodyLimit}.
     */
    @ConfigProperty(name = NeutralPolicyConfigSource.ACCESS_LOG_ENABLED, defaultValue = "false")
    boolean resolvedAccessLogEnabled;

    /** The access-log line format the running gateway resolved; compared alongside the switch. */
    @ConfigProperty(name = NeutralPolicyConfigSource.ACCESS_LOG_PATTERN, defaultValue = "common")
    String resolvedAccessLogPattern;

    /**
     * Whether the running gateway records each request's start time — the input of the line's duration
     * token; compared alongside the switch while the log is on. Quarkus' own default is {@code false}.
     */
    @ConfigProperty(name = NeutralPolicyConfigSource.RECORD_REQUEST_START_TIME, defaultValue = "false")
    boolean resolvedRecordRequestStartTime;

    /**
     * The placeholder substitution engine the boot pipeline resolves {@code ${VAR}} references
     * through — the process environment by default. Package-private so a test can supply a fixed
     * lookup and prove the boot and the offline check resolve through the same engine.
     */
    EnvSecretResolver secretResolver = new EnvSecretResolver();

    private GatewayConfig gateway;
    private RouteTable routeTable;
    private ResolvedTopology resolvedTopology;
    private PortalCatalog portalCatalog;
    private boolean built;

    /**
     * Forces eager assembly at boot so an invalid configuration fails startup
     * before any request is served.
     *
     * @param event the Quarkus startup event
     */
    void onStartup(@Observes StartupEvent event) {
        buildOnce();
    }

    /**
     * Produces the bound global gateway document.
     * <p>
     * {@link Singleton} (a pseudo-scope, no client proxy) because
     * {@link GatewayConfig} is a {@code record}: ArC cannot subclass a final type to
     * build the proxy a normal scope such as {@code @ApplicationScoped} would require.
     * The bean is immutable and assembled once at boot, so a single instance is exact.
     *
     * @return the immutable, validated {@link GatewayConfig}
     */
    @Produces
    @Singleton
    public GatewayConfig gatewayConfig() {
        buildOnce();
        return gateway;
    }

    /**
     * Produces the assembled route table.
     * <p>
     * {@link Singleton} (a pseudo-scope, no client proxy) because {@link RouteTable}
     * is a {@code record}: ArC cannot subclass a final type to build the proxy a
     * normal scope such as {@code @ApplicationScoped} would require. The bean is
     * immutable and assembled once at boot, so a single instance is exact.
     *
     * @return the immutable, exact-first then longest-prefix-ordered {@link RouteTable}
     */
    @Produces
    @Singleton
    public RouteTable routeTable() {
        buildOnce();
        return routeTable;
    }

    /**
     * Produces the immutable, fully-resolved topology assembled at boot: every topology alias
     * declared as an enabled endpoint's {@code base_url} (an endpoint without proxy routes may
     * declare none), referenced by a {@code source: upstream} asset route, or named as a
     * {@code tls.passthrough_sni} target, decomposed into its
     * upstream endpoint. Published (rather than recomputed) so {@code tls.TlsEdgeProducer} can build
     * the accept-time SNI relay map from the same resolved data the validator already accepted.
     * <p>
     * {@link Singleton} (a pseudo-scope, no client proxy) because {@link ResolvedTopology} is a
     * {@code record}: ArC cannot subclass a final type to build the proxy a normal scope such as
     * {@code @ApplicationScoped} would require. The bean is immutable and assembled once at boot, so
     * a single instance is exact.
     *
     * @return the immutable {@link ResolvedTopology}
     */
    @Produces
    @Singleton
    public ResolvedTopology resolvedTopology() {
        buildOnce();
        return resolvedTopology;
    }

    /**
     * Produces the application portal's catalog: the ordered overview entries of every enabled
     * endpoint declaring an {@code endpoint.catalog} block.
     * <p>
     * Built from exactly the enabled endpoint list the {@link RouteTable} is built from — after
     * placeholder resolution — so an endpoint switched off through its {@code enabled} placeholder
     * ({@code ENDPOINT_<ID>_ENABLED}) is absent from the portal as it is from the route table.
     * {@link Singleton} (a pseudo-scope, no client proxy) because {@link PortalCatalog} is a
     * {@code record}; the bean is immutable and assembled once at boot.
     *
     * @return the immutable {@link PortalCatalog}, empty when no enabled endpoint declares a catalog
     */
    @Produces
    @Singleton
    public PortalCatalog portalCatalog() {
        buildOnce();
        return portalCatalog;
    }

    /**
     * Produces the edge's transport bounds and admission budget, resolving the two operator-facing
     * caps from the {@code edge_hardening} block and falling back to
     * {@link EdgeHardeningConfig#defaults()} when the block is absent.
     * <p>
     * Produced here rather than declared as a bean on the class itself so the whole admission budget
     * comes from the single boot-time assembly this producer guards — one configuration entry point,
     * not two. {@code ApplicationScoped} is exact: {@link EdgeHardeningOptions} is a non-final class,
     * so ArC can build the client proxy a normal scope requires, and the bean also carries
     * {@code HttpServerOptionsCustomizer} in its bean types so the transport-customizer SPI still
     * discovers it.
     *
     * @return the immutable {@link EdgeHardeningOptions} for this deployment
     */
    @Produces
    @ApplicationScoped
    public EdgeHardeningOptions edgeHardeningOptions() {
        buildOnce();
        EdgeHardeningConfig declared = gateway.edgeHardening();
        return new EdgeHardeningOptions(declared == null ? EdgeHardeningConfig.defaults() : declared);
    }

    // java:S4449 — false positive on the config_version stamp: configVersion(...) ends its Optional chain
    // in orElse("unversioned"), so renderForLog never receives null.
    @SuppressWarnings("java:S4449")
    private synchronized void buildOnce() {
        if (built) {
            return;
        }
        ConfigBootPipeline.Outcome outcome = new ConfigBootPipeline(secretResolver)
                .run(Path.of(configDir), frameworkBodyLimit.asLongValue());
        ConfigBootPipeline.Assembly assembly = outcome.assembly();
        if (assembly == null) {
            throw abort(outcome.violations());
        }
        List<ConfigError> accessLogViolations = accessLogParityViolations(assembly.gateway(),
                resolvedAccessLogEnabled, resolvedAccessLogPattern, resolvedRecordRequestStartTime);
        if (!accessLogViolations.isEmpty()) {
            throw abort(accessLogViolations);
        }
        this.gateway = assembly.gateway();
        this.resolvedTopology = assembly.topology();
        this.routeTable = assembly.routeTable();
        this.portalCatalog = PortalCatalog.from(assembly.enabledEndpoints());
        this.built = true;
        // Escaped but never cut: config_version is the audit stamp, and two long values may differ only
        // at their end.
        LOGGER.info(ConfigLogMessages.INFO.CONFIG_LOADED,
                RuleSupport.renderForLog(configVersion(assembly.gateway())));
    }

    /**
     * Judges whether the access log the running gateway resolved is the one the bound {@code access_log}
     * block projects (ADR-0088), so the gateway never serves with a switch or a line format that
     * {@code gateway.yaml} did not set.
     * <p>
     * {@code NeutralPolicyConfigSource} projects the block before CDI exists, from a bounded re-parse of
     * {@code gateway.yaml} in the directory named by the {@code sheriff.config.dir} system property or the
     * {@code SHERIFF_CONFIG_DIR} environment variable. Two things can make the running value differ from
     * the bound one: that directory differs from the one the authoritative loader read (the directory set
     * in another configuration source the projection cannot see yet), or a higher-ordinal source — a
     * {@code -Dquarkus.http.access-log.*} system property — outranked the projection. Either way the key
     * would silently not be the switch, or the line would not be the fixed one, so the boot is refused.
     * <p>
     * The judgement lives here rather than on the {@code ValidationRule} seam because it needs the
     * resolved Quarkus configuration, which exists only in the running gateway: the rule package judges
     * the bound documents alone and also runs offline (ADR-0062), where the bound block's only judgement
     * is the schema's boolean typing.
     * <p>
     * The switch is compared always. While the log is on — and only then, because a line that is never
     * written cannot carry or lose anything — every key of
     * {@link NeutralPolicyConfigSource#accessLogProjection} must resolve to its projected value: today
     * the fixed pattern, and {@code quarkus.http.record-request-start-time} as {@code true}, without
     * which the line's duration token renders {@code -}. A refusal names the keys and never echoes the
     * resolved pattern.
     *
     * @param gateway                  the bound gateway document
     * @param resolvedEnabled          the {@code quarkus.http.access-log.enabled} value the running gateway
     *                                 resolved
     * @param resolvedPattern          the {@code quarkus.http.access-log.pattern} value the running gateway
     *                                 resolved
     * @param resolvedRecordStartTime  the {@code quarkus.http.record-request-start-time} value the running
     *                                 gateway resolved
     * @return the refusals, empty when the running access log is exactly the projected one
     */
    static List<ConfigError> accessLogParityViolations(GatewayConfig gateway, boolean resolvedEnabled,
            String resolvedPattern, boolean resolvedRecordStartTime) {
        boolean declared = AccessLogConfig.switchedOn(gateway.accessLog());
        if (declared != resolvedEnabled) {
            return List.of(new ConfigError(RuleSupport.GATEWAY_FILE, ACCESS_LOG_ENABLED_POINTER,
                    ("access_log.enabled is %s, but the running gateway resolved %s=%s, so the key did not reach "
                            + "the access log. The projection reads gateway.yaml from the directory named by the "
                            + "sheriff.config.dir system property or the SHERIFF_CONFIG_DIR environment variable "
                            + "(default 'config') and is outranked only by a system property: name the directory "
                            + "there and remove any -D%s (ADR-0088)").formatted(declared,
                            NeutralPolicyConfigSource.ACCESS_LOG_ENABLED, resolvedEnabled,
                            NeutralPolicyConfigSource.ACCESS_LOG_ENABLED)));
        }
        if (!resolvedEnabled) {
            return List.of();
        }
        Map<String, String> resolved = Map.of(
                NeutralPolicyConfigSource.ACCESS_LOG_ENABLED, Boolean.TRUE.toString(),
                NeutralPolicyConfigSource.ACCESS_LOG_PATTERN, resolvedPattern,
                NeutralPolicyConfigSource.RECORD_REQUEST_START_TIME, Boolean.toString(resolvedRecordStartTime));
        // The expectations are the projection itself, so a key added there is compared here as well; one
        // this method resolves no value for differs by definition and refuses the boot.
        return NeutralPolicyConfigSource.accessLogProjection(true).entrySet().stream()
                .filter(projected -> !projected.getValue().equals(resolved.get(projected.getKey())))
                .map(Map.Entry::getKey)
                .sorted()
                .findFirst()
                .map(key -> List.of(accessLogKeyRefusal(key)))
                .orElseGet(List::of);
    }

    /** The refusal for a projected access-log key the running gateway resolved differently. */
    private static ConfigError accessLogKeyRefusal(String key) {
        String message = switch (key) {
            case NeutralPolicyConfigSource.ACCESS_LOG_PATTERN ->
                ("the access log is on, but the running gateway resolved a %s other than the gateway's fixed "
                        + "pattern, so the line could carry a query string, a header or a cookie value. The "
                        + "pattern is not configurable: remove the -D%s override (ADR-0088)").formatted(key, key);
            case NeutralPolicyConfigSource.RECORD_REQUEST_START_TIME ->
                ("the access log is on, but the running gateway resolved %s=false, so the duration field of "
                        + "every line would render '-'. The key is projected true while the log is on and "
                        + "is not configurable: remove the -D%s override (ADR-0088)").formatted(key, key);
            default ->
                ("the access log is on, but the running gateway did not resolve %s as projected: remove the "
                        + "-D%s override (ADR-0088)").formatted(key, key);
        };
        return new ConfigError(RuleSupport.GATEWAY_FILE, ACCESS_LOG_POINTER, message);
    }

    /**
     * Logs every violation as one {@code CONFIG_VALIDATION_FAILED} record followed by the
     * {@code CONFIG_STARTUP_ABORTED} summary, and returns the exception that refuses the boot.
     * <p>
     * The file, the pointer and the message are each rendered through
     * {@link RuleSupport#renderForLog} before they reach the record. Every stage of the pipeline
     * contributes violations, not only the validation rules that escape what they echo: a schema
     * pointer carries a configured map key verbatim, and a topology refusal names the alias it could
     * not resolve. Escaping at this one sink keeps a control character, a line or paragraph
     * separator, a format character such as a bidi override, or an unpaired surrogate in any of them
     * from forging or disguising a boot log line (CWE-117). Printable text, non-ASCII included, is
     * logged as written — the gateway's own messages and a schema message in a non-English JVM locale
     * read as the offline report prints them — and a value a rule already escaped passes through
     * unchanged.
     *
     * @param violations the non-empty violations of the boot pipeline
     * @return the exception the caller throws to refuse the boot
     */
    private static IllegalStateException abort(List<ConfigError> violations) {
        for (ConfigError violation : violations) {
            LOGGER.error(ConfigLogMessages.ERROR.CONFIG_VALIDATION_FAILED, RuleSupport.renderForLog(violation.file()),
                    RuleSupport.renderForLog(violation.pointer()), RuleSupport.renderForLog(violation.message()));
        }
        String summary = "%d configuration violation(s)".formatted(violations.size());
        LOGGER.error(ConfigLogMessages.ERROR.CONFIG_STARTUP_ABORTED, summary);
        return new IllegalStateException("Refusing to start — " + summary);
    }

    private static String configVersion(GatewayConfig gateway) {
        // An Optional chain, so that nullness analysis can see the fallback leaves no null.
        return Optional.ofNullable(gateway.metadata()).map(Metadata::configVersion).orElse("unversioned");
    }
}
