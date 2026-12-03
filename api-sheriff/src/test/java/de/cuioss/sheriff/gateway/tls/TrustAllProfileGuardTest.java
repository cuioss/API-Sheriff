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
package de.cuioss.sheriff.gateway.tls;

import static org.junit.jupiter.api.Assertions.*;

import de.cuioss.sheriff.gateway.events.EventType;
import de.cuioss.sheriff.gateway.events.GatewayException;
import de.cuioss.test.generator.Generators;
import de.cuioss.test.generator.junit.EnableGeneratorController;
import io.quarkus.tls.BaseTlsConfiguration;
import io.quarkus.tls.TlsConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins the shared {@link TrustAllProfileGuard} directly, independently of the two resolvers that call
 * it. The resolver tests prove each leg reaches the guard; this test proves the guard itself — that it
 * lets a verifying profile through, that its refusal is assembled from exactly the caller's three
 * clauses in its one fixed shape, and that it rejects a missing configuration instead of reading it as
 * "not trust-all". Mockito is forbidden project-wide, so the profile is a literal
 * {@link BaseTlsConfiguration} that reports only the {@code trust-all} signal the guard reads.
 */
@EnableGeneratorController
@DisplayName("TrustAllProfileGuard — refuses a named trust profile that disables certificate verification")
class TrustAllProfileGuardTest {

    /**
     * Generated rather than literal: the exact-message assertion below checks that every clause is
     * interpolated from the caller's arguments, and fixed values would pass just as happily against a
     * guard that hard-coded one leg's wording.
     */
    private String subject;
    private String tlsProfile;
    private String consequence;

    @BeforeEach
    void generateClauses() {
        subject = Generators.letterStrings(8, 24).next();
        tlsProfile = Generators.letterStrings(6, 14).next();
        consequence = Generators.letterStrings(8, 24).next();
    }

    @Test
    @DisplayName("a profile that keeps certificate verification on passes the guard")
    void verifyingProfilePasses() {
        TlsConfiguration configuration = new TrustAllSignal(false);

        assertDoesNotThrow(() -> TrustAllProfileGuard.refuseTrustAll(configuration, subject, tlsProfile,
                consequence), "a profile that does not set trust-all must be left to the anchor checks");
    }

    @Test
    @DisplayName("a trust-all profile is refused config-invalid in the one shared wording")
    void trustAllProfileIsRefusedInTheSharedWording() {
        TlsConfiguration configuration = new TrustAllSignal(true);

        GatewayException thrown = assertThrows(GatewayException.class,
                () -> TrustAllProfileGuard.refuseTrustAll(configuration, subject, tlsProfile, consequence));

        assertAll("the shared trust-all refusal",
                () -> assertEquals(EventType.CONFIG_INVALID, thrown.getEventType(),
                        "a trust-all profile is a configuration defect, refused at boot"),
                () -> assertEquals(subject + " but that profile sets quarkus.tls." + tlsProfile + ".trust-all — "
                        + consequence + "; bind the profile to real anchors via quarkus.tls." + tlsProfile
                        + ".trust-store.*", thrown.getMessage(),
                        "the refusal must be the caller's subject, the profile's trust-all key, the caller's "
                                + "consequence and the trust-store remedy, in that order"));
    }

    /**
     * CWE-117: the subject and the profile name carry configured free-form text, and the refusal is
     * written to the boot log. A line feed planted in each reaches the message as its six-character
     * escape, and no raw line feed survives.
     */
    @Test
    @DisplayName("a subject and a profile name carrying a line feed are escaped in the refusal")
    void escapesALineFeedInTheSubjectAndTheProfileName() {
        TlsConfiguration configuration = new TrustAllSignal(true);
        String forgedSubject = subject + "\nApiSheriff-200 forged";
        String forgedProfile = tlsProfile + "\nApiSheriff-201 forged";

        GatewayException thrown = assertThrows(GatewayException.class,
                () -> TrustAllProfileGuard.refuseTrustAll(configuration, forgedSubject, forgedProfile, consequence));

        String message = thrown.getMessage();
        assertAll("the escaped refusal",
                () -> assertTrue(message.startsWith(subject + "\\u000AApiSheriff-200 forged but that profile sets "
                        + "quarkus.tls." + tlsProfile + "\\u000AApiSheriff-201 forged.trust-all — "), message),
                () -> assertTrue(message.endsWith("quarkus.tls." + tlsProfile + "\\u000AApiSheriff-201 forged"
                        + ".trust-store.*"), message),
                () -> assertEquals(-1, message.indexOf('\n'), "no raw line feed in the refusal"));
    }

    /**
     * The profile name is embedded in the two {@code quarkus.tls.<name>.*} keys the refusal points at,
     * which are the keys the runtime reads, so it is never capped: a name past the 60-character echo cap
     * would otherwise name keys that bind nothing.
     */
    @Test
    @DisplayName("a profile name longer than the echo cap stays whole in both runtime keys")
    void longProfileNameStaysWholeInBothKeys() {
        TlsConfiguration configuration = new TrustAllSignal(true);
        String longProfile = tlsProfile + "-" + "a".repeat(60);

        GatewayException thrown = assertThrows(GatewayException.class,
                () -> TrustAllProfileGuard.refuseTrustAll(configuration, subject, longProfile, consequence));

        assertEquals(subject + " but that profile sets quarkus.tls." + longProfile + ".trust-all — "
                        + consequence + "; bind the profile to real anchors via quarkus.tls." + longProfile
                        + ".trust-store.*", thrown.getMessage(),
                "both keys must carry the whole profile name the runtime looks up");
    }

    @Test
    @DisplayName("a missing configuration is rejected rather than read as not trust-all")
    void missingConfigurationIsRejected() {
        NullPointerException thrown = assertThrows(NullPointerException.class,
                () -> TrustAllProfileGuard.refuseTrustAll(null, subject, tlsProfile, consequence));

        assertEquals("configuration", thrown.getMessage(),
                "the null check must name the argument it rejected");
    }

    /** A profile that reports only its {@code trust-all} signal — the one property the guard reads. */
    private static final class TrustAllSignal extends BaseTlsConfiguration {

        private final boolean trustAll;

        private TrustAllSignal(boolean trustAll) {
            this.trustAll = trustAll;
        }

        @Override
        public boolean isTrustAll() {
            return trustAll;
        }
    }
}
