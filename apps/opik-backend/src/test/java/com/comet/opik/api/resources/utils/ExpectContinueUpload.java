package com.comet.opik.api.resources.utils;

import lombok.experimental.UtilityClass;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Sends a request that the server rejects on its headers alone, such as a Content-Length over
 * {@code maxRequestSizeBytes}, with {@code Expect: 100-continue}.
 * <p>
 * The server answers such a request without reading the body and then closes the connection. The Grizzly connector of
 * the shared test client sends the body right after the headers, and Jersey's {@code EXPECT_100_CONTINUE} property
 * does not change that (of the connectors in this project, only the HttpUrlConnector reads it). When the close lands
 * while the client is still uploading, the write fails and the client loses the response the server already sent.
 * <p>
 * The JDK client sends the headers with {@code Expect: 100-continue} and a Content-Length, and when a final status
 * comes back instead of 100 it returns that response without sending the body. It waits up to 5 seconds for that
 * answer and then sends the body anyway, so the close has no upload to cut when the server answers in time. The 5
 * seconds are fixed in the JDK: when the server takes longer to answer, the body is uploaded and the failure above can
 * come back. A body the server must read before it rejects (a limit checked while parsing) is uploaded after the 100
 * like any other.
 */
@UtilityClass
public class ExpectContinueUpload {

    // How long to wait for the response headers, like the shared test client's read timeout.
    private static final Duration TIMEOUT = Duration.ofSeconds(35);

    /**
     * @param headers the request headers, Content-Type included; the client sets Content-Length and Expect
     */
    public static HttpResponse<byte[]> post(URI uri, Map<String, String> headers, byte[] body) {
        try (var httpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var request = HttpRequest.newBuilder(uri)
                    .timeout(TIMEOUT)
                    .expectContinue(true)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            headers.forEach(request::header);
            return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
