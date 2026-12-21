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
package de.cuioss.sheriff.gateway.testsupport;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;


import de.cuioss.sheriff.token.validation.TokenValidator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * The one place a test hands the {@link TokenValidator}s it builds, so that each of them is closed
 * once the test that built it is over.
 * <p>
 * A {@link TokenValidator} holds its issuers' key-set loaders, and an HTTP loader runs a background
 * refresh executor until the validator is closed. A test that builds one and walks away leaves that
 * executor running for the rest of the fork, where it keeps dialling and keeps the loader's threads
 * alive under every later test class. Registering the validator here closes it instead:
 * {@snippet :
 * @RegisterExtension
 * final ClosingTokenValidators validators = new ClosingTokenValidators();
 *
 * @Test
 * void validates() {
 *     TokenValidator validator = validators.register(TokenValidator.builder()
 *             .issuerConfig(holder.getIssuerConfig())
 *             .build());
 *     // ... use the validator; it is closed after this test
 * }
 * }
 * <h2>When a registered validator is closed</h2>
 * The extension closes a validator at the end of the scope it was registered in, so it works the
 * same from a static field, from an instance field and under either test-instance lifecycle:
 * <ul>
 *   <li>registered while a test runs (in the test, a {@code @BeforeEach} method or anything they
 *       call): closed after that test;</li>
 *   <li>registered while a test class is set up (a {@code @BeforeAll} method, or a field initializer
 *       of a {@code PER_CLASS} test instance): closed after that class, a {@code @Nested} class
 *       included;</li>
 *   <li>registered before the extension has seen any class or test start (a static initializer
 *       next to a static registration, or a field initializer next to an instance registration under
 *       the default per-method lifecycle): closed after the outermost class when the extension is
 *       class-level, and after the test when it is instance-level and therefore lives for that one
 *       test only.</li>
 * </ul>
 * Validators of one scope are closed in the reverse order of their registration. Every one of them is
 * closed even when an earlier close throws; the first failure is rethrown after the last close with
 * the others attached as suppressed exceptions, so a validator that cannot be closed fails the test
 * rather than being lost.
 * <p>
 * No Mockito and no reflection: the extension only calls {@link TokenValidator#close()}.
 * <p>
 * Thread-safe: registration and the lifecycle callbacks are serialised by one lock, so a validator
 * may be registered from a thread the test started.
 *
 * @author API Sheriff Team
 * @since 1.0
 */
public final class ClosingTokenValidators
        implements BeforeAllCallback, BeforeEachCallback, AfterEachCallback, AfterAllCallback {

    private final ReentrantLock lock = new ReentrantLock();

    /**
     * The validators registered before any class or test scope opened. Closed with the outermost
     * class scope, or after the test when the extension never saw a class scope open.
     */
    private final List<TokenValidator> unscoped = new ArrayList<>();

    /** The open class and test scopes, innermost first; a validator joins the innermost one. */
    private final Deque<List<TokenValidator>> scopes = new ArrayDeque<>();

    private boolean classScopeSeen;

    /**
     * Registers a validator for closing at the end of the current scope.
     *
     * @param validator the validator the test built
     * @param <T>       the validator type
     * @return {@code validator}, so the registration can wrap the build expression
     */
    public <T extends TokenValidator> T register(T validator) {
        lock.lock();
        try {
            List<TokenValidator> scope = scopes.peekFirst();
            (scope == null ? unscoped : scope).add(validator);
            return validator;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Opens a class scope.
     *
     * @param context the class context
     */
    @Override
    public void beforeAll(ExtensionContext context) {
        lock.lock();
        try {
            classScopeSeen = true;
            scopes.push(new ArrayList<>());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Opens a test scope.
     *
     * @param context the test context
     */
    @Override
    public void beforeEach(ExtensionContext context) {
        lock.lock();
        try {
            scopes.push(new ArrayList<>());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Closes the validators registered during the test, and those registered before it when the
     * extension is instance-level and therefore ends with this test.
     *
     * @param context the test context
     */
    @Override
    public void afterEach(ExtensionContext context) {
        List<TokenValidator> closing = new ArrayList<>();
        lock.lock();
        try {
            closing.addAll(popScope());
            if (!classScopeSeen) {
                closing.addAll(drainUnscoped());
            }
        } finally {
            lock.unlock();
        }
        closeAll(closing);
    }

    /**
     * Closes the validators registered while the class was set up, and those registered before any
     * scope opened once the outermost class is done.
     *
     * @param context the class context
     */
    @Override
    public void afterAll(ExtensionContext context) {
        List<TokenValidator> closing = new ArrayList<>();
        lock.lock();
        try {
            closing.addAll(popScope());
            if (scopes.isEmpty()) {
                closing.addAll(drainUnscoped());
            }
        } finally {
            lock.unlock();
        }
        closeAll(closing);
    }

    private List<TokenValidator> popScope() {
        List<TokenValidator> scope = scopes.pollFirst();
        return scope == null ? List.of() : scope;
    }

    private List<TokenValidator> drainUnscoped() {
        List<TokenValidator> drained = new ArrayList<>(unscoped);
        unscoped.clear();
        return drained;
    }

    /**
     * Closes every validator in the reverse order of registration, outside the lock.
     *
     * @param validators the validators of the scope that ended, in registration order
     */
    private static void closeAll(List<TokenValidator> validators) {
        @Nullable RuntimeException failure = null;
        for (TokenValidator validator : validators.reversed()) {
            // A validator's close may fail with any runtime exception, and every other validator of the
            // scope must still be closed — so the catch is deliberately broad; the first failure is
            // rethrown below with the rest attached as suppressed.
            // cui-rewrite:disable InvalidExceptionUsageRecipe
            try {
                validator.close();
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
