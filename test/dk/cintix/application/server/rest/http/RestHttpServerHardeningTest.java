package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.GET;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;

/**
 * Guards server-side protocol handling that used to either crash the event
 * loop (malformed request line), answer the wrong status (unknown method)
 * or miss methods declared in a superclass.
 */
public class RestHttpServerHardeningTest {

    public void runAll() {
        malformedRequestLine_returns400AndCloses();
        versionlessRequestLine_returns400AndCloses();
        unknownHttpMethod_returns405();
        inheritedActionEndpoint_isRouted();
        endpointAddedAfterStart_isServed();
        idleConnection_isSweptAfterIdleTimeout();
    }

    public static class BaseEndpoint {
        @GET
        @Action(path = "/inherited")
        public Response inherited() {
            return new Response().OK().ContentType("text/plain").data("base");
        }
    }

    public static class ChildEndpoint extends BaseEndpoint {
        @GET
        @Action(path = "/child")
        public Response child() {
            return new Response().OK().ContentType("text/plain").data("child");
        }
    }

    public static class HelloEndpoint {
        @GET
        @Action(path = "/hello")
        public Response hello() {
            return new Response().OK().ContentType("text/plain").data("ok");
        }
    }

    public static class LateEndpoint {
        @GET
        @Action(path = "/late")
        public Response late() {
            return new Response().OK().ContentType("text/plain").data("late");
        }
    }

    public void malformedRequestLine_returns400AndCloses() {
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            // Arrange
            server = new RestHttpServer() {};
            server.addEndpoint("", new HelloEndpoint());
            server.bind(new InetSocketAddress(0));
            serverThread = startServer(server);
            int port = server.getPort();

            // Act — a request line with only one token has no path
            String response = sendRequest(port, "GET\r\nHost: 127.0.0.1\r\n\r\n");

            // Assert — 400 and the connection is not left open for reuse
            TestSupport.assertTrue(response.contains("400 Bad Request"),
                    "Malformed request line must return 400, got: " + response);
            TestSupport.assertTrue(response.contains("Connection: close"),
                    "Malformed request must close the connection, got: " + response);
        } catch (Exception e) {
            throw new RuntimeException("malformedRequestLine_returns400AndCloses failed", e);
        } finally {
            stop(server, serverThread);
        }
    }

    public void versionlessRequestLine_returns400AndCloses() {
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            // Arrange
            server = new RestHttpServer() {};
            server.addEndpoint("", new HelloEndpoint());
            server.bind(new InetSocketAddress(0));
            serverThread = startServer(server);
            int port = server.getPort();

            // Act — a two-token line has no HTTP version and must not be routed
            String response = sendRequest(port, "GET /hello\r\nHost: 127.0.0.1\r\n\r\n");

            // Assert
            TestSupport.assertTrue(response.contains("400 Bad Request"),
                    "Versionless request line must return 400, got: " + response);
            TestSupport.assertTrue(response.contains("Connection: close"),
                    "Versionless request must close the connection, got: " + response);
        } catch (Exception e) {
            throw new RuntimeException("versionlessRequestLine_returns400AndCloses failed", e);
        } finally {
            stop(server, serverThread);
        }
    }

    public void unknownHttpMethod_returns405() {
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            // Arrange
            server = new RestHttpServer() {};
            server.addEndpoint("", new HelloEndpoint());
            server.bind(new InetSocketAddress(0));
            serverThread = startServer(server);
            int port = server.getPort();

            // Act
            String response = sendRequest(port,
                    "BREW /hello HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");

            // Assert
            TestSupport.assertTrue(response.startsWith("HTTP/1.1 405 Method Not Allowed"),
                    "Unknown HTTP method must return 405, got: " + response);
        } catch (Exception e) {
            throw new RuntimeException("unknownHttpMethod_returns405 failed", e);
        } finally {
            stop(server, serverThread);
        }
    }

    public void inheritedActionEndpoint_isRouted() {
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            // Arrange — the @Action method is declared on the superclass
            server = new RestHttpServer() {};
            server.addEndpoint("", new ChildEndpoint());
            server.bind(new InetSocketAddress(0));
            serverThread = startServer(server);
            int port = server.getPort();

            // Act
            String inherited = sendRequest(port,
                    "GET /inherited HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");
            String child = sendRequest(port,
                    "GET /child HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");

            // Assert
            TestSupport.assertTrue(inherited.contains("200 OK") && inherited.contains("base"),
                    "Inherited @Action must be registered, got: " + inherited);
            TestSupport.assertTrue(child.contains("200 OK") && child.contains("child"),
                    "Subclass @Action must be registered, got: " + child);
        } catch (Exception e) {
            throw new RuntimeException("inheritedActionEndpoint_isRouted failed", e);
        } finally {
            stop(server, serverThread);
        }
    }

    public void endpointAddedAfterStart_isServed() {
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            // Arrange — server is already running when the endpoint is added
            server = new RestHttpServer() {};
            server.addEndpoint("", new HelloEndpoint());
            server.bind(new InetSocketAddress(0));
            serverThread = startServer(server);
            int port = server.getPort();

            String before = sendRequest(port,
                    "GET /late HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");

            // Act
            server.addEndpoint("", new LateEndpoint());
            String after = sendRequest(port,
                    "GET /late HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");

            // Assert
            TestSupport.assertTrue(before.contains("404"), "Endpoint must not exist before registration");
            TestSupport.assertTrue(after.contains("200 OK") && after.contains("late"),
                    "Endpoint added after startServer() must be routed, got: " + after);
        } catch (Exception e) {
            throw new RuntimeException("endpointAddedAfterStart_isServed failed", e);
        } finally {
            stop(server, serverThread);
        }
    }

    public void idleConnection_isSweptAfterIdleTimeout() {
        RestHttpServer server = null;
        Thread serverThread = null;
        Socket socket = null;
        try {
            // Arrange — a short idle timeout and a fast sweep interval
            server = new RestHttpServer() {};
            server.bind(new InetSocketAddress(0));
            Field sweepField = RestHttpServer.class.getDeclaredField("idleSweepIntervalMs");
            sweepField.setAccessible(true);
            sweepField.setLong(server, 100L);
            server.setIdleReadTimeoutMs(1000);
            serverThread = startServer(server);
            int port = server.getPort();

            // Act — connect a raw socket that never sends anything
            socket = new Socket("127.0.0.1", port);
            socket.setSoTimeout(5000);
            InputStream in = socket.getInputStream();
            boolean closed = false;
            try {
                int read = in.read();
                closed = read == -1;
            } catch (SocketException e) {
                closed = true;
            } catch (SocketTimeoutException e) {
                closed = false;
            }

            // Assert — the server must close connections with read interest but no data
            TestSupport.assertTrue(closed, "Idle connection must be closed by the idle sweep");
        } catch (Exception e) {
            throw new RuntimeException("idleConnection_isSweptAfterIdleTimeout failed", e);
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
            }
            stop(server, serverThread);
        }
    }

    private static Thread startServer(final RestHttpServer server) throws Exception {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    server.startServer();
                } catch (Exception e) {
                    // Server stopped
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
        Thread.sleep(100);
        return thread;
    }

    private static void stop(RestHttpServer server, Thread thread) {
        if (server != null) {
            server.setRunning(false);
        }
        if (thread != null) {
            try {
                thread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static String sendRequest(int port, String httpRequest) throws Exception {
        Socket socket = new Socket("127.0.0.1", port);
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            out.write(httpRequest.getBytes(StandardCharsets.UTF_8));
            out.flush();

            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[8192];
            long start = System.currentTimeMillis();
            while ((System.currentTimeMillis() - start) < 3000) {
                int available = in.available();
                if (available > 0) {
                    int read = in.read(buf, 0, Math.min(available, buf.length));
                    if (read == -1) {
                        break;
                    }
                    sb.append(new String(buf, 0, read, StandardCharsets.UTF_8));
                    String sofar = sb.toString();
                    int headerEnd = sofar.indexOf("\r\n\r\n");
                    if (headerEnd != -1) {
                        int contentLength = -1;
                        for (String line : sofar.substring(0, headerEnd).split("\r\n")) {
                            if (line.toLowerCase().startsWith("content-length:")) {
                                contentLength = Integer.parseInt(line.substring(15).trim());
                            }
                        }
                        if (contentLength >= 0 && sb.toString().substring(headerEnd + 4).length() >= contentLength) {
                            break;
                        }
                    }
                } else {
                    Thread.sleep(10);
                }
            }
            return sb.toString();
        } finally {
            socket.close();
        }
    }
}
