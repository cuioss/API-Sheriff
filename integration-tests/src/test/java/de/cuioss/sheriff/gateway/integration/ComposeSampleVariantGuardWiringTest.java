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

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Binds the guard that refuses an unknown {@code compose-sample.variant} to the values the
 * {@code deployment} module can actually run.
 * <p>
 * The {@code compose-sample-variant} profile is activated by the value {@code auth-fronted} alone, so
 * any other value of the property used to activate nothing: the build ran the base variant and reported
 * success for a variant that never ran. The {@code compose-sample} profile now refuses such a value in
 * the {@code validate} phase, through a {@code requireProperty} rule whose regular expression lists the
 * accepted values. That list is written by hand beside the two things it must agree with — the default
 * of the property and the activation value of the variant profile — and {@code deployment} is a
 * {@code packaging=pom} module that tests nothing, so the agreement is asserted here.
 */
@DisplayName("compose-sample.variant: the guard accepts exactly the default and the variant profile's value")
class ComposeSampleVariantGuardWiringTest {

    private static final Path DEPLOYMENT_POM = Path.of(System.getProperty("user.dir"))
            .resolve("../deployment/pom.xml").normalize();

    private static final String VARIANT_PROPERTY = "compose-sample.variant";

    private static final Pattern DEFAULT_VALUE = Pattern
            .compile("<compose-sample\\.variant>([^<]+)</compose-sample\\.variant>");
    private static final Pattern ACTIVATION_VALUE = Pattern.compile(
            "<property>\\s*<name>compose-sample\\.variant</name>\\s*<value>([^<]+)</value>\\s*</property>");
    private static final Pattern GUARD = Pattern.compile(
            "<requireProperty>\\s*<property>compose-sample\\.variant</property>\\s*<regex>([^<]+)</regex>");
    private static final Pattern GUARD_NOT_SKIPPED = Pattern.compile(
            "<id>refuse-unknown-compose-sample-variant</id>\\s*<phase>validate</phase>"
                    + "(?:(?!</execution>).)*?<skip>false</skip>",
            Pattern.DOTALL);

    /** A further profile activated by another value of the property, as a later variant would add it. */
    private static final String SECOND_VARIANT_PROFILE = """
            <profile>
                <id>compose-sample-variant-two</id>
                <activation>
                    <property>
                        <name>compose-sample.variant</name>
                        <value>synthetic-variant</value>
                    </property>
                </activation>
            </profile>
            """;

    /** A variant value no profile of the POM is activated by; the divergence cases plant it. */
    private static final String SYNTHETIC_VARIANT = "synthetic-variant";

    @Test
    @DisplayName("the guard's accepted values are the property default and the variant profile's activation value")
    void guardAcceptsExactlyTheRunnableVariants() throws Exception {
        String pom = Files.readString(DEPLOYMENT_POM);

        List<String> failures = guardFailures(pom);

        assertEquals(List.of(), failures, () -> "deployment/pom.xml: " + failures);
    }

    @Test
    @DisplayName("a guard that drifts from the default, from the variant value, or is skipped, is reported")
    void divergedGuardIsReported() throws Exception {
        String pom = Files.readString(DEPLOYMENT_POM);
        String shippedGuard = shippedGuardOf(pom);
        String fallback = defaultOf(pom);
        String withoutTheDefault = shippedGuard.replace(fallback + "|", "").replace("|" + fallback, "");

        assertAll(
                () -> assertFalse(pom.contains(SYNTHETIC_VARIANT), "control: the planted variant is not a real one"),
                () -> assertNotEquals(shippedGuard, withoutTheDefault, "control: the guard names the default"),
                () -> assertEquals(1, guardFailures(pom.replace(shippedGuard,
                                shippedGuard.replace("</regex>", "|" + SYNTHETIC_VARIANT + "</regex>"))).size(),
                        "a value the guard accepts and no profile runs"),
                () -> assertEquals(1, guardFailures(pom.replace(shippedGuard, withoutTheDefault)).size(),
                        "a guard that refuses the default would fail every plain run"),
                () -> assertEquals(1, guardFailures(pom.replace("<skip>false</skip>", "<skip>true</skip>")).size(),
                        "a skipped guard refuses nothing"),
                () -> assertEquals(1, guardFailures(pom.replace("</profiles>", SECOND_VARIANT_PROFILE + "</profiles>"))
                        .size(), "a second value-activated variant the guard does not accept"),
                () -> assertNotEquals(pom, pom.replace("</profiles>", ""), "control: the POM has a profiles section"),
                () -> assertFalse(guardFailures(pom.replace("<requireProperty>", "<requireOther>")).isEmpty(),
                        "a missing guard is reported"),
                () -> assertNotEquals(pom, pom.replace(shippedGuard, ""),
                        "control: the replacements above matched the file"),
                () -> assertNotEquals(pom, pom.replace("<skip>false</skip>", ""),
                        "control: the skip replacement matched the file"));
    }

    /** The {@code <regex>} element of the guard exactly as {@code pom} writes it. */
    private static String shippedGuardOf(String pom) {
        Matcher guard = GUARD.matcher(pom);
        assertTrue(guard.find(), "the POM declares the requireProperty rule for " + VARIANT_PROPERTY);
        return "<regex>" + guard.group(1) + "</regex>";
    }

    /** The default {@code pom} gives the property. */
    private static String defaultOf(String pom) {
        Matcher fallback = DEFAULT_VALUE.matcher(pom);
        assertTrue(fallback.find(), "the POM declares a default for " + VARIANT_PROPERTY);
        return fallback.group(1);
    }

    /** What is wrong with the guard of {@code pom}; empty when it is bound as the class Javadoc says. */
    private static List<String> guardFailures(String pom) {
        Matcher guard = GUARD.matcher(pom);
        Matcher fallback = DEFAULT_VALUE.matcher(pom);
        Matcher activation = ACTIVATION_VALUE.matcher(pom);
        Set<String> activating = new TreeSet<>();
        while (activation.find()) {
            activating.add(activation.group(1));
        }
        if (!guard.find() || !fallback.find() || activating.isEmpty()) {
            return List.of("the requireProperty rule for " + VARIANT_PROPERTY + ", the default of the property or "
                    + "the value-activated profile is missing");
        }
        Set<String> accepted = new TreeSet<>(List.of(guard.group(1).split("\\|")));
        Set<String> runnable = new TreeSet<>(activating);
        runnable.add(fallback.group(1));
        if (!accepted.equals(runnable)) {
            return List.of("the guard accepts " + accepted + " but the default and the variant profile make "
                    + runnable + " runnable");
        }
        if (!GUARD_NOT_SKIPPED.matcher(pom).find()) {
            return List.of("the guard's execution must run in validate with <skip>false</skip>: the module "
                    + "sets enforcer.skip, which the execution would otherwise follow");
        }
        return List.of();
    }
}
