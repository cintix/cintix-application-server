package dk.cintix.application.server.infrastructure;

import dk.cintix.application.server.TestSupport;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Guards request/response charset handling in the HTTP client.
 */
public class HTTPRestClientTest {

    public void runAll() throws Exception {
        post_sendsUtf8BodyAndDecodesUtf8Response();
        errorResponseBody_isDecodedUtf8();
        connectionFailure_returnsNull();
    }

    public void connectionFailure_returnsNull() throws Exception {
        // Arrange — pick an unused port by opening and closing a server socket
        ServerSocket probe = new ServerSocket(0);
        int unusedPort = probe.getLocalPort();
        probe.close();
        HTTPRestClient client = new HTTPRestClient(
                "http://127.0.0.1:" + unusedPort, HTTPRestClient.HTTPContentType.APPLICATION_JSON);

        // Act
        String response = client.get("/unreachable");

        // Assert — failure must be reported as null without leaking the connection
        TestSupport.assertNull(response, "Unreachable host must return null");
    }

    public void post_sendsUtf8BodyAndDecodesUtf8Response() throws Exception {
        // Arrange
        final String requestBody = "æøå-request";
        final String responseBody = "æøå-response";
        final AtomicReference<byte[]> capturedBody = new AtomicReference<>();
        ServerSocket server = new ServerSocket(0);
        Thread serverThread = startOneShot(server, new Responder() {
            @Override
            public byte[] respond(byte[] body) {
                capturedBody.set(body);
                return httpResponse("200 OK", responseBody.getBytes(StandardCharsets.UTF_8));
            }
        });
        try {
            HTTPRestClient client = new HTTPRestClient(
                    "http://127.0.0.1:" + server.getLocalPort(), HTTPRestClient.HTTPContentType.APPLICATION_JSON);

            // Act
            String response = client.post("/echo", requestBody);

            // Assert
            TestSupport.assertEquals(responseBody, response, "Response body must be decoded as UTF-8");
            TestSupport.assertEquals(200, client.getReponseCode(), "Expected 200 response");
            TestSupport.assertArrayEquals(requestBody.getBytes(StandardCharsets.UTF_8),
                    capturedBody.get(), "Request body must be encoded as UTF-8");
        } finally {
            server.close();
            serverThread.join(2000);
        }
    }

    public void errorResponseBody_isDecodedUtf8() throws Exception {
        // Arrange — a non-2xx response carries its body on the error stream
        final String errorBody = "fejl-æøå";
        ServerSocket server = new ServerSocket(0);
        Thread serverThread = startOneShot(server, new Responder() {
            @Override
            public byte[] respond(byte[] body) {
                return httpResponse("400 Bad Request", errorBody.getBytes(StandardCharsets.UTF_8));
            }
        });
        try {
            HTTPRestClient client = new HTTPRestClient(
                    "http://127.0.0.1:" + server.getLocalPort(), HTTPRestClient.HTTPContentType.APPLICATION_JSON);

            // Act
            String response = client.get("/missing");

            // Assert
            TestSupport.assertEquals(400, client.getReponseCode(), "Expected 400 response");
            TestSupport.assertEquals(errorBody, response, "Error body must be decoded as UTF-8");
        } finally {
            server.close();
            serverThread.join(2000);
        }
    }

    private interface Responder {
        byte[] respond(byte[] requestBody);
    }

    private static byte[] httpResponse(String status, byte[] body) {
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        byte[] headerBytes = headers.getBytes(StandardCharsets.ISO_8859_1);
        byte[] result = new byte[headerBytes.length + body.length];
        System.arraycopy(headerBytes, 0, result, 0, headerBytes.length);
        System.arraycopy(body, 0, result, headerBytes.length, body.length);
        return result;
    }

    private static Thread startOneShot(final ServerSocket server, final Responder responder) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    InputStream in = socket.getInputStream();
                    ByteArrayOutputStream raw = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int headerEnd = -1;
                    while (headerEnd == -1) {
                        int read = in.read(buffer);
                        if (read == -1) {
                            break;
                        }
                        raw.write(buffer, 0, read);
                        headerEnd = indexOfHeaderEnd(raw.toByteArray());
                    }
                    byte[] all = raw.toByteArray();
                    String headers = new String(all, 0, headerEnd < 0 ? all.length : headerEnd,
                            StandardCharsets.ISO_8859_1);
                    int contentLength = 0;
                    for (String line : headers.split("\r\n")) {
                        if (line.toLowerCase().startsWith("content-length:")) {
                            contentLength = Integer.parseInt(line.substring(15).trim());
                        }
                    }
                    byte[] body = new byte[contentLength];
                    int bodyStart = headerEnd < 0 ? all.length : headerEnd + 4;
                    int already = all.length - bodyStart;
                    if (already > 0) {
                        System.arraycopy(all, bodyStart, body, 0, Math.min(already, contentLength));
                    }
                    int remaining = contentLength - Math.min(already, contentLength);
                    while (remaining > 0) {
                        int read = in.read(buffer, 0, Math.min(remaining, buffer.length));
                        if (read == -1) {
                            break;
                        }
                        System.arraycopy(buffer, 0, body, contentLength - remaining, read);
                        remaining -= read;
                    }
                    OutputStream out = socket.getOutputStream();
                    out.write(responder.respond(body));
                    out.flush();
                } catch (Exception ignored) {
                }
            }
        }, "http-rest-client-test-server");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static int indexOfHeaderEnd(byte[] data) {
        for (int i = 0; i + 3 < data.length; i++) {
            if (data[i] == '\r' && data[i + 1] == '\n' && data[i + 2] == '\r' && data[i + 3] == '\n') {
                return i;
            }
        }
        return -1;
    }
}
