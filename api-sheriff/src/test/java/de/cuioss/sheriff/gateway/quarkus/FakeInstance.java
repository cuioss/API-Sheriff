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

import java.lang.annotation.Annotation;
import java.util.Iterator;


import de.cuioss.sheriff.gateway.events.GatewayException;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.util.TypeLiteral;
import org.jspecify.annotations.Nullable;

/**
 * Minimal {@link Instance} test double: {@link #get()} either returns the supplied value or throws
 * the supplied failure, exercising the {@link GatewayReadinessCheck} UP / DOWN branches without a CDI
 * container. Only {@code get()} is consumed by the probe; the remaining contract methods are
 * unsupported.
 *
 * @param <T> the resolved bean type
 */
final class FakeInstance<T> implements Instance<T> {

    private final @Nullable T value;
    private final @Nullable RuntimeException failure;

    private FakeInstance(@Nullable T value, @Nullable RuntimeException failure) {
        this.value = value;
        this.failure = failure;
    }

    /** @return an instance whose resolution succeeds with {@code value} */
    static <T> FakeInstance<T> resolving(@Nullable T value) {
        return new FakeInstance<>(value, null);
    }

    /** @return an instance whose resolution throws {@code failure} */
    static <T> FakeInstance<T> failing(RuntimeException failure) {
        return new FakeInstance<>(null, failure);
    }

    /**
     * @return an instance the probe must never resolve. Its failure is neither a
     *         {@link GatewayException} nor a {@code CreationException}, so on the validator and key-set
     *         leg the probe does not catch it and a resolution fails the calling test outright. The
     *         discovery leg catches every read failure and reports {@code oidc_discovery: failed}, so a
     *         test handing this instance to that leg asserts the datum's absence instead
     */
    static <T> FakeInstance<T> mustNotResolve() {
        return new FakeInstance<>(null, new IllegalStateException("this instance must not be resolved"));
    }

    @Override
    public T get() {
        if (failure != null) {
            throw failure;
        }
        return value;
    }

    @Override
    public Iterator<T> iterator() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Instance<T> select(Annotation... qualifiers) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <U extends T> Instance<U> select(Class<U> subtype, Annotation... qualifiers) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <U extends T> Instance<U> select(TypeLiteral<U> subtype, Annotation... qualifiers) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean isUnsatisfied() {
        return false;
    }

    @Override
    public boolean isAmbiguous() {
        return false;
    }

    @Override
    public void destroy(T instance) {
        // no-op
    }

    @Override
    public Handle<T> getHandle() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Iterable<? extends Handle<T>> handles() {
        throw new UnsupportedOperationException();
    }
}
