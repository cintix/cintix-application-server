package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.GET;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Proves that {@code @Inject RestHttpRequest} does not resolve to another
 * client's request when two requests to the same endpoint overlap.
 */
public class RestHttpServerRequestInjectionConcurrencyTest {

    public void runAll() {
        overlappingRequests_injectedRequest_doesNotResolveToOtherClient();
        loadedRequests_everyClientResolvesItsOwnRequest();
        injectedRequest_isUnavailableAfterInvocationAndAfterFailure();
        injectedProxy_overridesEveryPublicRequestMethod();
    }

    // --- Test Endpoints ---

    public static class BarrierEndpoint {
        @Inject
        RestHttpRequest injectedRequest;

        private final CyclicBarrier barrier;

        public BarrierEndpoint(CyclicBarrier barrier) {
            this.barrier = barrier;
        }

        @GET
        @Action(path = "/barn")
        public Response whoAmI() throws Exception {
            // Both requests have had their @Inject field assigned before they
            // reach this point; after the barrier both read the shared field.
            barrier.await(5, TimeUnit.SECONDS);
            return new Response().OK().ContentType("text/plain")
                    .data(injectedRequest.getHeader("X-Client"));
        }
    }

    public static class SlowEndpoint {
        @Inject
        RestHttpRequest injectedRequest;

        @GET
        @Action(path = "/account")
        public Response account() throws Exception {
            Thread.sleep(5);
            return new Response().OK().ContentType("text/plain")
                    .data(injectedRequest.getHeader("X-Client"));
        }
    }

    public static class CaptureEndpoint {
        @Inject
        RestHttpRequest injectedRequest;

        static volatile RestHttpRequest captured;

        @GET
        @Action(path = "/capture")
        public Response capture() {
            captured = injectedRequest;
            return new Response().OK().ContentType("text/plain")
                    .data(injectedRequest.getHeader("X-Client"));
        }

        @GET
        @Action(path = "/fail")
        public Response fail() {
            throw new RuntimeException("Intentional failure");
        }
    }

    // --- Server / Client Helpers ---

    private static RestHttpServer createServer(Object endpoint, int workerThreads) throws Exception {
        RestHttpServer server = new RestHttpServer() {};
        server.setWorkerThreads(workerThreads);
        server.addEndpoint("", endpoint);
        server.bind(new InetSocketAddress(0));
        return server;
    }

    private static Thread startServer(final RestHttpServer server) {
        Thread serverThread = new Thread(() -> {
            try {
                server.startServer();
            } catch (Exception e) {
                // Server stopped
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();
        try { Thread.sleep(100); } catch (InterruptedException e) {}
        return serverThread;
    }

    private static String sendRequest(int port, String clientToken) throws Exception {
        Socket socket = new Socket("127.0.0.1", port);
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            out.write(("GET /account HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "X-Client: " + clientToken + "\r\n"
                    + "Connection: close\r\n"
                    + "\r\n").getBytes());
            out.flush();
            return responseBody(readResponse(in));
        } finally {
            socket.close();
        }
    }

    private static String sendBarnRequest(int port, String clientToken) throws Exception {
        Socket socket = new Socket("127.0.0.1", port);
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            out.write(("GET /barn HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "X-Client: " + clientToken + "\r\n"
                    + "Connection: close\r\n"
                    + "\r\n").getBytes());
            out.flush();
            return responseBody(readResponse(in));
        } finally {
            socket.close();
        }
    }

    private static String readResponse(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[8192];
        long start = System.currentTimeMillis();
        while ((System.currentTimeMillis() - start) < 5000) {
            int available = in.available();
            if (available > 0) {
                int read = in.read(buf, 0, Math.min(available, buf.length));
                if (read == -1) {
                    break;
                }
                sb.append(new String(buf, 0, read));
                String sofar = sb.toString();
                int headerEnd = sofar.indexOf("\r\n\r\n");
                if (headerEnd != -1) {
                    int contentLength = 0;
                    for (String line : sofar.substring(0, headerEnd).split("\r\n")) {
                        if (line.toLowerCase().startsWith("content-length:")) {
                            contentLength = Integer.parseInt(line.substring(15).trim());
                            break;
                        }
                    }
                    if (sofar.length() >= headerEnd + 4 + contentLength) {
                        break;
                    }
                }
            } else {
                Thread.sleep(10);
            }
        }
        return sb.toString();
    }

    private static String responseBody(String raw) {
        int split = raw.indexOf("\r\n\r\n");
        return split == -1 ? raw : raw.substring(split + 4);
    }

    // --- Test Cases ---

    public void overlappingRequests_injectedRequest_doesNotResolveToOtherClient() {
        // Arrange — two clients hit the same endpoint; a barrier inside the
        // handler forces both requests to overlap while they read the field.
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            server = createServer(new BarrierEndpoint(new CyclicBarrier(2)), 4);
            serverThread = startServer(server);
            int port = server.getPort();

            final String[] aliceBody = new String[1];
            final String[] bobBody = new String[1];
            final CountDownLatch go = new CountDownLatch(1);

            Thread alice = new Thread(() -> {
                try {
                    go.await(5, TimeUnit.SECONDS);
                    aliceBody[0] = sendBarnRequest(port, "alice");
                } catch (Exception e) {
                    aliceBody[0] = "ERROR: " + e.getMessage();
                }
            });
            Thread bob = new Thread(() -> {
                try {
                    go.await(5, TimeUnit.SECONDS);
                    bobBody[0] = sendBarnRequest(port, "bob");
                } catch (Exception e) {
                    bobBody[0] = "ERROR: " + e.getMessage();
                }
            });

            // Act
            alice.start();
            bob.start();
            go.countDown();
            alice.join(8000);
            bob.join(8000);

            // Assert — each client must see its own header, never the other's
            TestSupport.assertEquals("alice", aliceBody[0],
                    "Alice's request resolved to " + aliceBody[0] + " instead of her own request");
            TestSupport.assertEquals("bob", bobBody[0],
                    "Bob's request resolved to " + bobBody[0] + " instead of his own request");
        } catch (Exception e) {
            throw new RuntimeException("overlappingRequests_injectedRequest_doesNotResolveToOtherClient failed", e);
        } finally {
            if (server != null) {
                server.setRunning(false);
            }
            if (serverThread != null) {
                try { serverThread.join(2000); } catch (InterruptedException e) {}
            }
        }
    }

    public void loadedRequests_everyClientResolvesItsOwnRequest() {
        // Arrange — 16 concurrent clients, 25 requests each, 5 ms handler delay.
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            server = createServer(new SlowEndpoint(), 16);
            serverThread = startServer(server);
            int port = server.getPort();

            final int clients = 16;
            final int requestsPerClient = 25;
            final AtomicInteger mismatches = new AtomicInteger();
            final List<String> examples = new ArrayList<>();
            final CountDownLatch go = new CountDownLatch(1);
            final List<Thread> threads = new ArrayList<>();

            for (int c = 0; c < clients; c++) {
                final int clientId = c;
                Thread thread = new Thread(() -> {
                    try {
                        go.await(5, TimeUnit.SECONDS);
                        for (int r = 0; r < requestsPerClient; r++) {
                            String expected = "client-" + clientId + "-" + r;
                            String actual = sendRequest(port, expected);
                            if (!expected.equals(actual)) {
                                mismatches.incrementAndGet();
                                synchronized (examples) {
                                    if (examples.size() < 5) {
                                        examples.add(expected + " -> " + actual);
                                    }
                                }
                            }
                        }
                    } catch (Exception e) {
                        mismatches.incrementAndGet();
                        synchronized (examples) {
                            if (examples.size() < 5) {
                                examples.add("client-" + clientId + " ERROR: " + e.getMessage());
                            }
                        }
                    }
                });
                threads.add(thread);
            }

            // Act
            for (Thread thread : threads) {
                thread.start();
            }
            go.countDown();
            for (Thread thread : threads) {
                thread.join(20000);
            }

            // Assert
            TestSupport.assertEquals(0, mismatches.get(),
                    "Clients received another client's request: " + mismatches.get()
                            + " of " + (clients * requestsPerClient) + " mismatched, e.g. " + examples);
        } catch (Exception e) {
            throw new RuntimeException("loadedRequests_everyClientResolvesItsOwnRequest failed", e);
        } finally {
            if (server != null) {
                server.setRunning(false);
            }
            if (serverThread != null) {
                try { serverThread.join(2000); } catch (InterruptedException e) {}
            }
        }
    }

    public void injectedRequest_isUnavailableAfterInvocationAndAfterFailure() {
        // Arrange — one worker so the same thread handles the follow-up requests
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            CaptureEndpoint.captured = null;
            server = createServer(new CaptureEndpoint(), 1);
            serverThread = startServer(server);
            int port = server.getPort();

            // Act — first a successful request, then a failing one, then another
            String firstBody = sendCaptureRequest(port, "/capture", "alice");
            RestHttpRequest capturedProxy = CaptureEndpoint.captured;
            String failResponse = sendNoContentResponseRequest(port, "/fail", "bob");
            String secondBody = sendCaptureRequest(port, "/capture", "carol");

            // Assert — successful request resolved its own header
            TestSupport.assertEquals("alice", firstBody,
                    "First request should resolve its own header");

            // Assert — the captured field is a proxy, not a retained request
            Throwable offThread = null;
            try {
                capturedProxy.getHeader("X-Client");
            } catch (Throwable t) {
                offThread = t;
            }
            TestSupport.assertTrue(offThread instanceof IllegalStateException,
                    "Injected request must not be usable after the handler returns, got: " + offThread);

            // Assert — the failing request returned 500 and did not poison the next request
            TestSupport.assertTrue(failResponse.contains("500"),
                    "Expected 500 from failing handler, got: " + failResponse);
            TestSupport.assertEquals("carol", secondBody,
                    "Request after a failed handler should resolve its own header");
        } catch (Exception e) {
            throw new RuntimeException("injectedRequest_isUnavailableAfterInvocationAndAfterFailure failed", e);
        } finally {
            if (server != null) {
                server.setRunning(false);
            }
            if (serverThread != null) {
                try { serverThread.join(2000); } catch (InterruptedException e) {}
            }
        }
    }

    public void injectedProxy_overridesEveryPublicRequestMethod() {
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            // Arrange — capture the injected proxy from a real request
            CaptureEndpoint.captured = null;
            server = createServer(new CaptureEndpoint(), 1);
            serverThread = startServer(server);
            sendCaptureRequest(server.getPort(), "/capture", "alice");
            RestHttpRequest proxy = CaptureEndpoint.captured;
            TestSupport.assertTrue(proxy != null, "Expected endpoint to capture its injected request");

            Set<String> proxyMethods = new HashSet<>();
            for (Method m : proxy.getClass().getDeclaredMethods()) {
                if (!m.isSynthetic()) {
                    proxyMethods.add(signature(m));
                }
            }

            // Act / Assert — every public instance method on RestHttpRequest must be
            // delegated, or the proxy would answer from its own empty state.
            List<String> missing = new ArrayList<>();
            for (Method m : RestHttpRequest.class.getDeclaredMethods()) {
                if (Modifier.isPublic(m.getModifiers())
                        && !Modifier.isStatic(m.getModifiers())
                        && !m.isSynthetic()
                        && !proxyMethods.contains(signature(m))) {
                    missing.add(signature(m));
                }
            }
            TestSupport.assertTrue(missing.isEmpty(),
                    "Injected request proxy does not delegate: " + missing);
        } catch (Exception e) {
            throw new RuntimeException("injectedProxy_overridesEveryPublicRequestMethod failed", e);
        } finally {
            if (server != null) {
                server.setRunning(false);
            }
            if (serverThread != null) {
                try { serverThread.join(2000); } catch (InterruptedException e) {}
            }
        }
    }

    private static String signature(Method m) {
        return m.getName() + Arrays.toString(m.getParameterTypes());
    }

    private static String sendCaptureRequest(int port, String path, String clientToken) throws Exception {
        return sendRaw(port, path, clientToken, true);
    }

    private static String sendNoContentResponseRequest(int port, String path, String clientToken) throws Exception {
        return sendRaw(port, path, clientToken, false);
    }

    private static String sendRaw(int port, String path, String clientToken, boolean bodyOnly) throws Exception {
        Socket socket = new Socket("127.0.0.1", port);
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            out.write(("GET " + path + " HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "X-Client: " + clientToken + "\r\n"
                    + "Connection: close\r\n"
                    + "\r\n").getBytes());
            out.flush();
            String raw = readResponse(in);
            return bodyOnly ? responseBody(raw) : raw;
        } finally {
            socket.close();
        }
    }
}
