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

import java.net.URL;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;


import de.cuioss.sheriff.gateway.testsupport.Awaits;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Proves on a live gateway that no always-on meter carries anything of a request: neither its path nor
 * its query string becomes a label value on the metrics the management port publishes.
 * <p>
 * The edge is one path-less catch-all route, so Quarkus' built-in HTTP server binder has no route
 * template to put in the {@code uri} label of {@code http.server.requests} and labels a request with
 * its raw path and query instead — a secret carried in the query string would be published, and every
 * distinct URI would add a series. The shipped {@code application.properties} therefore switches that
 * binder off ({@code quarkus.micrometer.binder.http-server.enabled=false}); the gateway's own
 * {@code sheriff_requests_total} and {@code sheriff_request_duration_seconds} count the same requests
 * under bounded labels.
 * <p>
 * The test sends a routed and an unrouted request, each with a generated path segment and a generated
 * query secret, waits until the gateway's own counter shows the request, and then reads every meter of
 * the registry the Prometheus endpoint renders. The wait is the control: it shows that the registry
 * under test is the one the request was metered on. Deleting the key turns the test red.
 */
@QuarkusTest
@EnableGeneratorController
@DisplayName("Always-on metrics carry neither the path nor the query string of a request")
@Tag("quarkus-fork")
class ManagementMetricsRequestLabelTest {

    private static final String HTTP_SERVER_REQUESTS = "http.server.requests";

    @TestHTTPResource(tls = true)
    URL httpsUrl;

    @Inject
    MeterRegistry registry;

    @Test
    @DisplayName("A routed request leaves its path and its query secret out of every meter")
    void routedRequestLeavesNoPathOrQueryInAnyMeter() throws Exception {
        String segment = Generators.letterStrings(16, 24).next();
        String querySecret = Generators.letterStrings(24, 32).next();
        double countedBefore = requestsCounted("proxy-all");

        HttpResponse<String> response = AccessLogLines.get(httpsUrl.getPort(),
                "/proxy/" + segment + "?access_token=" + querySecret, Map.of());
        Awaits.until(() -> requestsCounted("proxy-all") > countedBefore,
                "the routed request to be counted on sheriff_requests_total", Awaits.CONNECT_CEILING_SECONDS);

        assertAll("the meters after a routed request answered " + response.statusCode(),
                () -> assertEquals(List.of(), tagsContaining(segment), "no label value carries the request path"),
                () -> assertEquals(List.of(), tagsContaining(querySecret), "no label value carries the query string"),
                () -> assertEquals(List.of(), tagsContaining("access_token"), "nor the name of a query parameter"),
                () -> assertTrue(registry.find(HTTP_SERVER_REQUESTS).meters().isEmpty(),
                        "the built-in HTTP server meter, whose uri label is the raw request URI, is off"));
    }

    @Test
    @DisplayName("An unrouted request is counted under <no-route> and leaves no path or query either")
    void unroutedRequestLeavesNoPathOrQueryInAnyMeter() throws Exception {
        String segment = Generators.letterStrings(16, 24).next();
        String querySecret = Generators.letterStrings(24, 32).next();
        double countedBefore = requestsCounted(SheriffMetrics.NO_ROUTE);

        HttpResponse<String> response = AccessLogLines.get(httpsUrl.getPort(),
                "/" + segment + "?code=" + querySecret, Map.of());
        Awaits.until(() -> requestsCounted(SheriffMetrics.NO_ROUTE) > countedBefore,
                "the unrouted request to be counted on sheriff_requests_total", Awaits.CONNECT_CEILING_SECONDS);

        assertAll("the meters after an unrouted request",
                () -> assertEquals(404, response.statusCode(), "the precondition: the request is unrouted"),
                () -> assertEquals(List.of(), tagsContaining(segment), "no label value carries the request path"),
                () -> assertEquals(List.of(), tagsContaining(querySecret), "no label value carries the query string"),
                () -> assertTrue(registry.find(HTTP_SERVER_REQUESTS).meters().isEmpty(),
                        "the built-in HTTP server meter is off for an unrouted request too; with it on, "
                                + "Quarkus folds a 404 into uri=NOT_FOUND, so the path assertions above "
                                + "alone would pass"));
    }

    /** The requests {@code sheriff_requests_total} holds for one route, over every method and family. */
    private double requestsCounted(String route) {
        return registry.find(SheriffMetrics.REQUESTS_TOTAL).tag("route", route).counters().stream()
                .mapToDouble(Counter::count).sum();
    }

    /** Every {@code meter{label=value}} of the registry whose label value contains {@code needle}. */
    private List<String> tagsContaining(String needle) {
        return registry.getMeters().stream()
                .map(Meter::getId)
                .flatMap(id -> id.getTags().stream()
                        .filter(tag -> tag.getValue().contains(needle))
                        .map(tag -> id.getName() + "{" + tag.getKey() + "=" + tag.getValue() + "}"))
                .toList();
    }
}
