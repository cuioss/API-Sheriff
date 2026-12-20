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

import com.fasterxml.jackson.databind.ObjectMapper;
import de.cuioss.sheriff.gateway.bff.runtime.GatewayJson;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/**
 * Produces the Jackson 2 {@link ObjectMapper} the gateway's own {@link GatewayJson} renders through.
 * <p>
 * Quarkus 4's {@code quarkus-jackson} extension supplies only a Jackson 3
 * {@code tools.jackson.databind.json.JsonMapper}; the gateway's JSON rendering and YAML
 * configuration loader stay on the Jackson 2 API that the rest of the application and the bundled
 * token-sheriff libraries use. This producer keeps the injected mapper available as a CDI bean
 * without depending on the removed Jackson 2 Quarkus extension.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
@ApplicationScoped
public class JacksonObjectMapperProducer {

    /**
     * @return a plain Jackson 2 mapper for the gateway's JSON rendering; each consumer copies or
     *         configures its own writer so the shared bean stays unchanged
     */
    @Produces
    @Singleton
    public ObjectMapper objectMapper() {
        return new ObjectMapper();
    }
}
