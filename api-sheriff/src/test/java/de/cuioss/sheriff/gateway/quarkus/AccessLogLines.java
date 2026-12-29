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

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * Test support for the access-log tests: captures every line Quarkus writes to the access-log
 * category, and sends one HTTPS request to the test boot's terminated listener.
 * <p>
 * The capture is a {@link Handler} on the access-log logger itself, so it sees the line exactly as the
 * log record carries it, whatever the console format.
 * <p>
 * <strong>What the timing guarantees, and what it does not.</strong> Quarkus writes the line in the
 * response's body-end handler. Vert.x runs that handler on the thread that ends the response, right
 * <em>after</em> it has handed the response's last bytes to the connection
 * ({@code Http1ServerResponse.end} writes through {@code Http1ServerConnection.write} first and calls
 * the body-end handler second).
 * The client runs on another thread and can therefore hold the complete response before the line is
 * captured. Holding the response is not evidence that the line was written. A test expecting a line
 * waits for it, bounded, before asserting on it. A test expecting no line can observe only that none
 * arrived within a bounded window, which is evidence of absence within that window and not proof that
 * none is ever written.
 */
final class AccessLogLines extends Handler {

    /** The category Quarkus writes the access log under unless a deployment names another. */
    static final String CATEGORY = "io.quarkus.http.access-log";

    /** The certificate the test boot's HTTPS listener presents, relative to the module directory. */
    private static final Path LISTENER_CERTIFICATE =
            Path.of("../integration-tests/src/main/docker/certificates/localhost.crt");

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /** Held strongly: a logger is only weakly referenced by its manager, and with it the handler. */
    private final Logger logger = Logger.getLogger(CATEGORY);

    private final List<String> lines = new CopyOnWriteArrayList<>();

    private AccessLogLines() {
    }

    /**
     * @return a capture attached to the access-log category; {@link #close()} detaches it
     */
    static AccessLogLines attach() {
        AccessLogLines capture = new AccessLogLines();
        capture.logger.addHandler(capture);
        return capture;
    }

    @Override
    public void publish(LogRecord logRecord) {
        if (logRecord != null && logRecord.getMessage() != null) {
            lines.add(logRecord.getMessage());
        }
    }

    @Override
    public void flush() {
        // nothing is buffered
    }

    @Override
    public void close() {
        logger.removeHandler(this);
    }

    /**
     * @param fragment a fragment unique to one request, such as a generated path segment
     * @return every captured line containing the fragment, in the order written
     */
    List<String> containing(String fragment) {
        return lines.stream().filter(line -> line.contains(fragment)).toList();
    }

    /**
     * @param fragment a fragment unique to one request
     * @return whether at least one captured line contains the fragment — the condition a test waits on
     *         before asserting on the line
     */
    boolean hasLineContaining(String fragment) {
        return !containing(fragment).isEmpty();
    }

    /**
     * Sends one HTTP/1.1 {@code GET} over TLS to the test boot's terminated listener and waits for the
     * complete response.
     *
     * @param httpsPort    the listener's HTTPS port
     * @param pathAndQuery the request target, starting with {@code /}
     * @param headers      the request headers to send
     * @return the complete response
     */
    static HttpResponse<String> get(int httpsPort, String pathAndQuery, Map<String, String> headers)
            throws IOException, GeneralSecurityException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("https://localhost:" + httpsPort + pathAndQuery))
                .timeout(REQUEST_TIMEOUT)
                .GET();
        headers.forEach(request::header);
        try (HttpClient client = HttpClient.newBuilder()
                     .sslContext(trustingTheListener())
                     .version(HttpClient.Version.HTTP_1_1)
                     .connectTimeout(REQUEST_TIMEOUT)
                     .build()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    /**
     * @return a TLS context trusting exactly the certificate the test boot's HTTPS listener presents
     */
    private static SSLContext trustingTheListener() throws IOException, GeneralSecurityException {
        Certificate certificate;
        try (InputStream pem = Files.newInputStream(LISTENER_CERTIFICATE)) {
            certificate = CertificateFactory.getInstance("X.509").generateCertificate(pem);
        }
        KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null, null);
        trustStore.setCertificateEntry("listener", certificate);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trustStore);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }
}
