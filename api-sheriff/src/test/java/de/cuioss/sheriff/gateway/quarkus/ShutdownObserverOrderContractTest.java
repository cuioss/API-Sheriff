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

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import de.cuioss.sheriff.gateway.edge.GatewayEdgeRoute;
import de.cuioss.sheriff.gateway.tls.TlsEdgeProducer;

import io.quarkus.runtime.ShutdownEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.event.Observes;
import jakarta.interceptor.Interceptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins the order of the gateway's two {@link ShutdownEvent} observers.
 * <p>
 * {@link GatewayEdgeRoute} drains the requests in flight, and {@link TlsEdgeProducer} stops the SNI
 * front listener and closes its relay client. With {@code tls.passthrough_sni} set, every terminated
 * request reaches the gateway through that listener, so closing it before the drain has finished cuts
 * the requests the drain waits for. CDI notifies observers in ascending order of {@link Priority} and
 * leaves the order of two observers with the same priority undefined; an observer parameter without
 * the annotation has the default priority, {@code Interceptor.Priority.APPLICATION + 500}
 * (Jakarta CDI 4.1, section 10.5.2, "Observer ordering").
 * <p>
 * The order is therefore read from the annotations: the drain below the default, the close above it,
 * so that no observer at the default priority can come between them the wrong way either.
 */
@DisplayName("Shutdown: the drain is notified before the front listener and its relay client are closed")
class ShutdownObserverOrderContractTest {

    /** The priority CDI gives an observer that declares none. */
    private static final int DEFAULT_OBSERVER_PRIORITY = Interceptor.Priority.APPLICATION + 500;

    @Test
    @DisplayName("the drain has a lower priority value than the default, the close a higher one")
    void drainIsNotifiedBeforeTheListenerIsClosed() {
        Method drain = shutdownObserverOf(GatewayEdgeRoute.class);
        Method close = shutdownObserverOf(TlsEdgeProducer.class);

        int drainPriority = observerPriority(drain);
        int closePriority = observerPriority(close);

        assertAll("the two shutdown observers",
                () -> assertTrue(drainPriority < DEFAULT_OBSERVER_PRIORITY,
                        () -> "GatewayEdgeRoute's shutdown observer has priority " + drainPriority
                                + "; it must be below the default " + DEFAULT_OBSERVER_PRIORITY
                                + ", so the drain runs before any observer that declares none"),
                () -> assertTrue(closePriority > DEFAULT_OBSERVER_PRIORITY,
                        () -> "TlsEdgeProducer's shutdown observer has priority " + closePriority
                                + "; it must be above the default " + DEFAULT_OBSERVER_PRIORITY
                                + ", so the front listener outlives every observer that declares none"),
                () -> assertEquals(GatewayEdgeRoute.SHUTDOWN_DRAIN_PRIORITY, drainPriority),
                () -> assertEquals(TlsEdgeProducer.SHUTDOWN_CLOSE_PRIORITY, closePriority));
    }

    @Test
    @DisplayName("a parameter without @Priority reads as the default, one with it as its value")
    void priorityReadingControl() throws Exception {
        Method undeclared = ShutdownObserverOrderContractTest.class
                .getDeclaredMethod("undeclaredSpecimen", ShutdownEvent.class);
        Method declared = ShutdownObserverOrderContractTest.class
                .getDeclaredMethod("declaredSpecimen", ShutdownEvent.class);

        assertAll(
                () -> assertEquals(DEFAULT_OBSERVER_PRIORITY, observerPriority(undeclared),
                        "an observer that declares no priority is not ordered against another such one"),
                () -> assertEquals(7, observerPriority(declared)),
                () -> assertThrows(AssertionError.class, () -> shutdownObserverOf(String.class),
                        "a class without a shutdown observer is reported, not read as ordered"),
                () -> assertThrows(AssertionError.class,
                        () -> shutdownObserverOf(ShutdownObserverOrderContractTest.class),
                        "a method that takes the event without @Observes is no observer"));
    }

    /** The one method of {@code type} whose first parameter observes {@link ShutdownEvent}. */
    private static Method shutdownObserverOf(Class<?> type) {
        List<Method> observers = Arrays.stream(type.getDeclaredMethods())
                .filter(method -> method.getParameterCount() > 0
                        && method.getParameterTypes()[0] == ShutdownEvent.class
                        && hasAnnotation(method, Observes.class))
                .toList();
        assertEquals(1, observers.size(),
                () -> type.getName() + " must declare exactly one observer of ShutdownEvent, found " + observers);
        return observers.getFirst();
    }

    private static int observerPriority(Method observer) {
        return Arrays.stream(observer.getParameterAnnotations()[0])
                .filter(Priority.class::isInstance)
                .map(Priority.class::cast)
                .mapToInt(Priority::value)
                .findFirst()
                .orElse(DEFAULT_OBSERVER_PRIORITY);
    }

    private static boolean hasAnnotation(Method method, Class<? extends Annotation> annotation) {
        return Arrays.stream(method.getParameterAnnotations()[0]).anyMatch(annotation::isInstance);
    }

    /**
     * A parameter as both production observers declared it before they were ordered. It carries no
     * {@code @Observes}, so the container of a Quarkus test never notifies it.
     */
    @SuppressWarnings("unused")
    private static void undeclaredSpecimen(ShutdownEvent event) {
        assertNotNull(event);
    }

    /** A parameter with a declared priority; no observer either. */
    @SuppressWarnings("unused")
    private static void declaredSpecimen(@Priority(7) ShutdownEvent event) {
        assertNotNull(event);
    }
}
