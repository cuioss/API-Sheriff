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
package de.cuioss.sheriff.gateway.bff.logout;

import java.time.Instant;
import java.util.Objects;


import de.cuioss.sheriff.gateway.bff.BffLogMessages;
import de.cuioss.sheriff.gateway.bff.session.SessionBinding;
import de.cuioss.sheriff.token.commons.error.ErrorTextSanitizer;
import de.cuioss.sheriff.token.commons.error.TokenSheriffException;
import de.cuioss.sheriff.token.commons.events.SecurityEventCounter;
import de.cuioss.sheriff.token.commons.transport.LoaderStatus;
import de.cuioss.sheriff.token.validation.TokenValidator;
import de.cuioss.sheriff.token.validation.exception.TokenValidationException;
import de.cuioss.tools.logging.CuiLogger;

/**
 * The gateway-side back-channel logout receiver (D2c): signature-verify the logout token via the
 * engine's issuer/JWKS infrastructure, run the {@link LogoutTokenValidator claim residual}, then
 * destroy the affected sessions through the mode-neutral {@link SessionBinding} seam.
 * <p>
 * Signature verification is reached through the {@link LogoutTokenVerifier} seam — the session
 * runtime binds it to the engine's signature-only entry point {@code TokenValidator#verifySignature}
 * (reuse of {@code token-sheriff-validation}, ADR-11, ADR-0050), which refuses an unknown or
 * disabled issuer and one whose key set is not reported usable; a test binds it to a hand-built
 * token or a failing stub. Keeping the JWKS wiring behind
 * the seam decouples the receiver from the confidential-client configuration and makes both the
 * signature-failure and the claim-rejection paths unit-testable without a live IdP.
 * <p>
 * <strong>A key-source outage is not a signature failure.</strong> When the seam reports that a
 * refusal is the configured issuer's key source being unusable
 * ({@link LogoutTokenVerifier#keySourceUnavailable}), the rejection is recorded as
 * {@link LogoutRejection#KEY_SOURCE_UNAVAILABLE}; every other refusal is
 * {@link LogoutRejection#SIGNATURE_REJECTED}. Either way the refusal's detail stays at {@code DEBUG},
 * sanitized and without the throwable attached, and nothing is destroyed.
 * <p>
 * <strong>The hold while a key set loads is bounded by the engine, and kept.</strong> The engine holds a
 * token naming the configured issuer while that issuer's <em>first</em> key-set load is still in flight:
 * each call waits for that load at most five seconds (token-sheriff's {@code IssuerConfigCache}, a fixed
 * bound the gateway does not configure), on the request's own thread, and then verifies the token
 * against the loaded key set or refuses it as {@link LogoutRejection#KEY_SOURCE_UNAVAILABLE}. The window
 * closes when that first attempt completes, whether it loaded a key set or failed: from then on no call
 * waits, and a refusal of an unusable key source is immediate. A token naming another issuer is never
 * held. The receiver deliberately does not refuse up front while the first load runs: a logout delivered
 * in the seconds after boot would then be refused although its key set was about to load, and an
 * identity provider need not deliver it again, which would leave the session it names alive. A bounded
 * wait on one thread is the cheaper of the two.
 * <p>
 * <strong>Each token is acted on once.</strong> A token that passed every claim check is handed to the
 * {@link LogoutTokenReplayGuard}, which remembers its {@code jti} for as long as the token stays
 * inside its freshness window. A second delivery of the same token in that time is rejected and
 * destroys nothing — so a logout token cannot be used again to end a session the subject opened
 * after the logout. A token the guard cannot remember, because its memory is at its bound, is
 * rejected as well.
 * <p>
 * Destruction is fail-closed and precise: a token carrying a {@code sid} destroys exactly that IdP
 * session ({@link SessionBinding#destroyBySid}); a token carrying only a {@code sub} destroys every
 * session for the subject ({@link SessionBinding#destroyBySub}). A signature or claim failure
 * destroys nothing. A binding that reports {@link SessionBinding.IdpDestruction#UNSUPPORTED} holds
 * no server-side index and cannot honour either form, so the receiver rejects the token rather than
 * reporting a destruction that never happened. The receiver is framework-agnostic; the
 * {@link de.cuioss.sheriff.gateway.bff.reserved.BackchannelLogoutEndpoint} owns the HTTP concern.
 * <p>
 * <strong>The path is observable at the default log level.</strong> An acceptance raises
 * {@code ApiSheriff-13} carrying the destroyed-session count — and a {@code destroyed=0} acceptance is
 * a first-class, distinguishable outcome, because it is precisely the signal that delivery and
 * validation both succeeded while the {@code sid} the session is indexed under — the one recorded at
 * login, or the one a later widening took from its grant's ID token — did not match the one the
 * logout token carried. A rejection is recorded as {@code ApiSheriff-112} with a bounded
 * {@link LogoutRejection} reason under the emission rule {@link LogoutRejectionLog} documents. Neither
 * record carries token material, {@code sub}, or {@code sid} (BFF-10).
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class BackchannelLogoutReceiver {

    private static final CuiLogger LOGGER = new CuiLogger(BackchannelLogoutReceiver.class);

    private final LogoutTokenVerifier verifier;
    private final LogoutTokenValidator validator;
    private final SessionBinding sessionBinding;
    private final LogoutTokenReplayGuard replayGuard;
    private final LogoutRejectionLog rejectionLog = new LogoutRejectionLog(LOGGER);

    /**
     * Assembles the receiver with the signature-verification seam, the claim residual, the binding
     * and the memory of accepted tokens.
     *
     * @param verifier       the engine signature-verification seam (bound to the JWKS token validation)
     * @param validator      the pure logout-token claim pipeline
     * @param sessionBinding the mode-neutral session binding the IdP-driven destruction runs through
     * @param replayGuard    the memory of accepted {@code jti} values; a token it does not admit is
     *                       refused
     */
    public BackchannelLogoutReceiver(LogoutTokenVerifier verifier, LogoutTokenValidator validator,
            SessionBinding sessionBinding, LogoutTokenReplayGuard replayGuard) {
        this.verifier = Objects.requireNonNull(verifier, "verifier");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.sessionBinding = Objects.requireNonNull(sessionBinding, "sessionBinding");
        this.replayGuard = Objects.requireNonNull(replayGuard, "replayGuard");
    }

    /**
     * Receives one back-channel logout token: signature-verify, claim-validate, and destroy.
     *
     * @param rawLogoutToken the raw {@code logout_token} JWT from the back-channel request
     * @param now            the reference instant for the {@code iat} freshness check
     * @return an accepted result carrying the destroyed-session count, or a rejected result — the
     *         latter also when the active binding cannot honour IdP-driven destruction
     */
    public BackchannelResult receive(String rawLogoutToken, Instant now) {
        Objects.requireNonNull(rawLogoutToken, "rawLogoutToken");
        Objects.requireNonNull(now, "now");

        if (sessionBinding.idpDestruction() == SessionBinding.IdpDestruction.UNSUPPORTED) {
            rejectionLog.recordRejection(LogoutRejection.NO_IDP_DESTRUCTION_CAPABILITY);
            return BackchannelResult.rejected();
        }

        VerifiedLogoutToken token;
        try {
            token = verifier.verify(rawLogoutToken);
        } catch (TokenSheriffException signatureFailure) {
            // The exception's own detail stays at DEBUG: it is engine-authored text about an
            // attacker-supplied input, so it is exactly what must not reach a default-level record.
            // It is sanitized here and the exception itself is not attached: the engine's
            // unknown-issuer refusal quotes the token's iss verbatim, so an un-sanitized message would
            // let an unauthenticated caller forge log lines (CWE-117). The escaping form keeps the
            // hostile value readable while neutralising line breaks, U+2028/U+2029 and bidi controls.
            LOGGER.debug("Back-channel logout token signature/validation failed: %s",
                    ErrorTextSanitizer.sanitize(Objects.toString(signatureFailure.getMessage(), "")));
            // A refusal caused by the configured issuer's key source being unusable is not a verdict on
            // the token, so it is recorded apart from a failed verification.
            rejectionLog.recordRejection(verifier.keySourceUnavailable(signatureFailure)
                    ? LogoutRejection.KEY_SOURCE_UNAVAILABLE
                    : LogoutRejection.SIGNATURE_REJECTED);
            return BackchannelResult.rejected();
        }

        return switch (validator.validate(token, now)) {
            case LogoutTokenValidator.Verdict.Rejected(var reason) -> {
                rejectionLog.recordRejection(reason);
                yield BackchannelResult.rejected();
            }
            case LogoutTokenValidator.Verdict.Accepted accepted -> admitOnce(accepted, now);
        };
    }

    /**
     * Acts on a token that passed every claim check, unless it was acted on before. The token is
     * remembered <em>before</em> any session is destroyed, so two deliveries of one token racing each
     * other cannot both be acted on. A token that cannot be remembered is refused, never acted on.
     */
    private BackchannelResult admitOnce(LogoutTokenValidator.Verdict.Accepted accepted, Instant now) {
        return switch (replayGuard.admit(accepted.jti(), accepted.acceptableUntil(), now)) {
            case ADMITTED -> destroy(accepted.subject());
            case REPLAYED -> {
                rejectionLog.recordRejection(LogoutRejection.REPLAYED);
                yield BackchannelResult.rejected();
            }
            case FULL -> {
                rejectionLog.recordRejection(LogoutRejection.REPLAY_MEMORY_FULL);
                yield BackchannelResult.rejected();
            }
        };
    }

    /**
     * Destroys the sessions the validated subject names and records the acceptance.
     * <p>
     * {@code sid} wins over {@code sub} when both are present: it is the precise single-session
     * destruction the IdP asked for, and widening it to every session of the subject would log out
     * sessions the IdP did not name.
     */
    private BackchannelResult destroy(LogoutTokenValidator.LogoutSubject subject) {
        String sid = subject.sid();
        String sub = subject.sub();
        int destroyed;
        if (sid != null) {
            destroyed = sessionBinding.destroyBySid(sid);
        } else if (sub != null) {
            destroyed = sessionBinding.destroyBySub(sub);
        } else {
            destroyed = 0;
        }
        LOGGER.info(BffLogMessages.INFO.BACKCHANNEL_LOGOUT, destroyed);
        return BackchannelResult.accepted(destroyed);
    }

    /**
     * The engine signature-verification seam. The session runtime binds it to the engine's JWKS
     * token validation through {@link #engine}; a test binds it to a hand-built
     * {@link VerifiedLogoutToken} or a stub that throws. Keeping the confidential-client/JWKS wiring
     * behind the seam decouples the receiver from it and makes the signature-failure path
     * unit-testable without a live IdP.
     * <p>
     * After a refusal the receiver asks {@link #keySourceUnavailable} whether the refusal is the
     * configured issuer's key source being unusable rather than a verdict on the token. A binding that
     * cannot tell keeps the default, {@code false}, and every refusal is recorded as
     * {@link LogoutRejection#SIGNATURE_REJECTED}.
     *
     * @author API Sheriff Team
     * @since 1.0
     */
    @FunctionalInterface
    public interface LogoutTokenVerifier {

        /**
         * Signature-verifies (and structurally validates) a raw logout token via the JWKS infrastructure.
         *
         * @param rawLogoutToken the raw logout-token JWT
         * @return the signature-verified claims together with the token's {@code typ} header
         * @throws de.cuioss.sheriff.token.commons.error.TokenSheriffException when the signature or
         *         structural validation fails
         */
        VerifiedLogoutToken verify(String rawLogoutToken);

        /**
         * Whether a refusal {@link #verify} raised is the configured issuer's key source being
         * unusable — its key set is not reported usable — rather than a verdict on the token itself.
         *
         * @param refusal the refusal {@link #verify} raised
         * @return {@code true} when the refusal is a key-source outage; {@code false} by default
         */
        default boolean keySourceUnavailable(TokenSheriffException refusal) {
            return false;
        }

        /**
         * Binds the seam to the engine: {@link #verify} is the engine's signature-only entry point
         * {@code TokenValidator#verifySignature}, and {@link #keySourceUnavailable} reads the engine's
         * issuer status.
         * <p>
         * <strong>The discriminator.</strong> The engine refuses a configured issuer whose key loader
         * does not report {@link LoaderStatus#OK} with the same {@code NO_ISSUER_CONFIG} event it raises
         * for an unknown issuer, so the event alone cannot tell an outage from a foreign issuer. A
         * refusal is therefore a key-source outage exactly when it is a
         * {@link TokenValidationException} carrying {@code NO_ISSUER_CONFIG} <em>and</em>
         * {@link TokenValidator#getIssuerStatuses()} reports the configured logout issuer with a loader
         * status other than {@code OK}. Every other refusal — an unknown issuer while the key source is
         * healthy, a bad signature, a malformed or over-long token, an unknown key id — is not.
         *
         * @param validator the engine validator the issuer configuration is registered with
         * @param issuer    the configured logout issuer whose key source is consulted
         * @return the engine-bound seam
         */
        static LogoutTokenVerifier engine(TokenValidator validator, String issuer) {
            Objects.requireNonNull(validator, "validator");
            Objects.requireNonNull(issuer, "issuer");
            return new LogoutTokenVerifier() {

                @Override
                public VerifiedLogoutToken verify(String rawLogoutToken) {
                    return VerifiedLogoutToken.of(validator.verifySignature(rawLogoutToken));
                }

                @Override
                public boolean keySourceUnavailable(TokenSheriffException refusal) {
                    return refusal instanceof TokenValidationException validationFailure
                            && validationFailure.getEventType() == SecurityEventCounter.EventType.NO_ISSUER_CONFIG
                            && validator.getIssuerStatuses().stream()
                            .anyMatch(status -> issuer.equals(status.issuerIdentifier())
                                    && status.loaderStatus() != LoaderStatus.OK);
                }
            };
        }
    }

    /**
     * The framework-agnostic outcome of a back-channel logout: whether the token was accepted and, if
     * so, how many server-side sessions were destroyed. A rejected result destroys nothing.
     *
     * @param accepted  whether the logout token passed signature and claim validation and was
     *                  admitted by the replay guard
     * @param destroyed the number of sessions destroyed, always {@code 0} for a rejected result
     * @author API Sheriff Team
     * @since 1.0
     */
    public record BackchannelResult(boolean accepted, int destroyed) {

        /**
         * An accepted result carrying the destroyed-session count.
         *
         * @param destroyed the number of sessions destroyed
         * @return the accepted result
         */
        public static BackchannelResult accepted(int destroyed) {
            return new BackchannelResult(true, destroyed);
        }

        /**
         * A rejected result destroying nothing.
         *
         * @return the rejected result
         */
        public static BackchannelResult rejected() {
            return new BackchannelResult(false, 0);
        }
    }
}
