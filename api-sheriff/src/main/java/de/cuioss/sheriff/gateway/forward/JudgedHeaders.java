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
package de.cuioss.sheriff.gateway.forward;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;


import de.cuioss.http.security.validation.HeaderNameFold;
import de.cuioss.sheriff.gateway.routing.Route;

/**
 * The request headers of which the gateway itself judges exactly one value, the first line, and the one
 * rule they cross to an upstream under: <strong>the upstream is handed no value the gateway did not
 * judge</strong>.
 * <p>
 * A client may send any header on several lines. Where the gateway decides on a header, it reads the
 * first line. If every line crossed, the client could have the gateway decide on one value and hand the
 * upstream another. So a judged header crosses as its first line alone, and another {@code -}/{@code _}
 * spelling of its name — a header the gateway did not read, which an upstream that folds the two
 * characters reads as the judged one — does not cross at all.
 * <p>
 * Judged are:
 * <ul>
 *   <li>{@code Authorization}, the credential the gateway validates, and {@code Sec-Fetch-Site},
 *       {@code Sec-Fetch-Mode} and {@code Sec-Fetch-Dest}, the fetch metadata its CSRF defence reads;</li>
 *   <li>every header some route of the table names in {@code match.headers}, because route selection
 *       reads it. The set is that of the whole table, not of the selected route: a request the first line
 *       kept away from a route must not reach another route's upstream with the value that route asks
 *       for.</li>
 * </ul>
 * Built once at boot. Immutable and safe to share across threads.
 *
 * <pre>{@code
 * JudgedHeaders judged = JudgedHeaders.of(routes);          // a route matches on X-Variant
 * judged.crossing("X-Variant", List.of("beta", "admin"));   // ["beta"]
 * judged.crossing("X-List", List.of("a", "b"));             // ["a", "b"]
 * judged.isOtherSpelling("X_Variant");                      // true
 * }</pre>
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class JudgedHeaders {

    /** The headers the gateway judges whatever the route table says, all lower case. */
    private static final Set<String> ALWAYS = Set.of("authorization", "sec-fetch-site", "sec-fetch-mode",
            "sec-fetch-dest");

    private static final Set<String> ALWAYS_FOLDED = folded(ALWAYS);

    private final Set<String> names;
    private final Set<String> foldedNames;

    private JudgedHeaders(Set<String> names) {
        this.names = names;
        this.foldedNames = folded(names);
    }

    private static Set<String> folded(Set<String> names) {
        return names.stream().map(HeaderNameFold::fold).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * @param routes every route of the table
     * @return the judged headers of a gateway serving that table
     */
    public static JudgedHeaders of(List<Route> routes) {
        Objects.requireNonNull(routes, "routes");
        return new JudgedHeaders(Stream.concat(ALWAYS.stream(),
                routes.stream().flatMap(route -> route.matcher().matchHeaderNames().stream()))
                .collect(Collectors.toUnmodifiableSet()));
    }

    /**
     * The lines of a client header that may cross to an upstream.
     *
     * @param name  the header's name, in any letter case
     * @param lines every line of that header the client sent, in arrival order
     * @return the first line alone for a judged header, every line for any other
     */
    public List<String> crossing(String name, List<String> lines) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(lines, "lines");
        return lines.size() > 1 && names.contains(name.toLowerCase(Locale.ROOT)) ? List.of(lines.getFirst()) : lines;
    }

    /**
     * Whether {@code name} differs from a judged name only in {@code _} standing for {@code -} or the
     * other way round, and is not a judged name itself. Another spelling of a name the gateway judges
     * whatever the route table says stays one even where a route matches on it. Two spellings in
     * {@code match.headers} never reach this class: the boot refuses them.
     *
     * @param name a client header's name, in any letter case
     * @return {@code true} when the header must not cross
     */
    public boolean isOtherSpelling(String name) {
        Objects.requireNonNull(name, "name");
        String folded = HeaderNameFold.fold(name);
        Set<String> exact = ALWAYS_FOLDED.contains(folded) ? ALWAYS : names;
        return foldedNames.contains(folded) && !exact.contains(name.toLowerCase(Locale.ROOT));
    }
}
