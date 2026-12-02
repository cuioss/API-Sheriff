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

import de.cuioss.sheriff.gateway.config.model.AccessLevel;
import de.cuioss.sheriff.gateway.config.model.AccessLogConfig;
import de.cuioss.sheriff.gateway.config.model.AnchorConfig;
import de.cuioss.sheriff.gateway.config.model.AnchorType;
import de.cuioss.sheriff.gateway.config.model.AssetConfig;
import de.cuioss.sheriff.gateway.config.model.AssetDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.AuthConfig;
import de.cuioss.sheriff.gateway.config.model.CatalogConfig;
import de.cuioss.sheriff.gateway.config.model.CookieAllow;
import de.cuioss.sheriff.gateway.config.model.CookiesConfig;
import de.cuioss.sheriff.gateway.config.model.EdgeHardeningConfig;
import de.cuioss.sheriff.gateway.config.model.EgressTlsConfig;
import de.cuioss.sheriff.gateway.config.model.EndpointConfig;
import de.cuioss.sheriff.gateway.config.model.EnumerationDetectionConfig;
import de.cuioss.sheriff.gateway.config.model.ForwardConfig;
import de.cuioss.sheriff.gateway.config.model.ForwardedConfig;
import de.cuioss.sheriff.gateway.config.model.GatewayConfig;
import de.cuioss.sheriff.gateway.config.model.HttpMethod;
import de.cuioss.sheriff.gateway.config.model.IssuerConfig;
import de.cuioss.sheriff.gateway.config.model.ManagementConfig;
import de.cuioss.sheriff.gateway.config.model.MatchConfig;
import de.cuioss.sheriff.gateway.config.model.Metadata;
import de.cuioss.sheriff.gateway.config.model.OidcConfig;
import de.cuioss.sheriff.gateway.config.model.PortalConfig;
import de.cuioss.sheriff.gateway.config.model.Protocol;
import de.cuioss.sheriff.gateway.config.model.RateLimitConfig;
import de.cuioss.sheriff.gateway.config.model.RedirectConfig;
import de.cuioss.sheriff.gateway.config.model.Require;
import de.cuioss.sheriff.gateway.config.model.RouteConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityFilterConfig;
import de.cuioss.sheriff.gateway.config.model.SecurityHeadersConfig;
import de.cuioss.sheriff.gateway.config.model.ThreatClassificationConfig;
import de.cuioss.sheriff.gateway.config.model.TlsConfig;
import de.cuioss.sheriff.gateway.config.model.TokenValidationConfig;
import de.cuioss.sheriff.gateway.config.model.UpstreamConfig;
import de.cuioss.sheriff.gateway.config.model.UpstreamDefaultsConfig;
import de.cuioss.sheriff.gateway.config.model.WebSocketConfig;
import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Registers the framework-agnostic configuration model records for reflection so
 * Jackson can bind the YAML configuration trees into them in a native image.
 * <p>
 * The {@link de.cuioss.sheriff.gateway.config.model} records carry no framework imports
 * (the pre-boot rule, ADR-0062); this framework-bound holder consolidates their native
 * reflection registration in one place — listing every Jackson-bound record, its
 * nested records, the bound enums and the sealed {@link CookieAllow} with every variant (its
 * delegating creator is reached through reflection) — rather than annotating each model type.
 * The class has no runtime behavior; it exists solely to carry the
 * {@link RegisterForReflection} targets.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@RegisterForReflection(targets = {
        GatewayConfig.class,
        EndpointConfig.class,
        Metadata.class,
        TlsConfig.class,
        TlsConfig.Mtls.class,
        EgressTlsConfig.class,
        ManagementConfig.class,
        ManagementConfig.ManagementTls.class,
        AccessLogConfig.class,
        SecurityHeadersConfig.class,
        SecurityHeadersConfig.Hsts.class,
        SecurityHeadersConfig.HeaderModes.class,
        SecurityHeadersConfig.HeaderMode.class,
        SecurityHeadersConfig.Cors.class,
        SecurityDefaultsConfig.class,
        SecurityFilterConfig.class,
        UpstreamDefaultsConfig.class,
        ForwardedConfig.class,
        ForwardConfig.class,
        CookiesConfig.class,
        CookieAllow.class,
        CookieAllow.None.class,
        CookieAllow.All.class,
        CookieAllow.Named.class,
        EdgeHardeningConfig.class,
        EnumerationDetectionConfig.class,
        EnumerationDetectionConfig.Action.class,
        ThreatClassificationConfig.class,
        ThreatClassificationConfig.Weights.class,
        TokenValidationConfig.class,
        IssuerConfig.class,
        IssuerConfig.Jwks.class,
        OidcConfig.class,
        OidcConfig.Logout.class,
        OidcConfig.Session.class,
        OidcConfig.Csrf.class,
        OidcConfig.Refresh.class,
        OidcConfig.StepUp.class,
        OidcConfig.UserInfo.class,
        OidcConfig.Login.class,
        OidcConfig.ClientAuthenticationSettings.class,
        OidcConfig.SenderConstraintSettings.class,
        AuthConfig.class,
        AnchorConfig.class,
        RouteConfig.class,
        MatchConfig.class,
        MatchConfig.HeaderMatcher.class,
        UpstreamConfig.class,
        UpstreamConfig.Retry.class,
        UpstreamConfig.NotModified.class,
        AssetConfig.class,
        AssetConfig.Source.class,
        AssetDefaultsConfig.class,
        RedirectConfig.class,
        RateLimitConfig.class,
        WebSocketConfig.class,
        PortalConfig.class,
        CatalogConfig.class,
        HttpMethod.class,
        Protocol.class,
        AnchorType.class,
        AccessLevel.class,
        Require.class
})
public final class ConfigModelReflection {

    private ConfigModelReflection() {
        // Reflection-registration holder; not instantiable.
    }
}
