package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.GET;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;
import dk.cintix.application.server.modules.http.server.endpoint.events.HttpConnectionEvents;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestClient;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * A client that resets the connection while the response is being written must
 * not leave the key spinning on OP_WRITE: the failed write has to close the
 * connection instead of surfacing as an unhandled event-loop exception.
 */
public class RestHttpServerWriteFailureTest {

    public void runAll() {
        clientResetDuringWrite_closesConnectionWithoutEventLoopError();
        connectionListenerThrows_connectionStillServed();
    }

    private static final String BIG_BODY;

    static {
        StringBuilder sb = new StringBuilder(512 * 1024);
        for (int i = 0; i < 512 * 1024; i++) {
            sb.append('x');
        }
        BIG_BODY = sb.toString();
    }

    public static class BigEndpoint {

        @GET
        @Action(path = "/big")
        public Response big() {
            try {
                // Give the client time to reset before the response is written.
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new Response().OK().ContentType("text/plain").data(BIG_BODY);
        }

        @GET
        @Action(path = "/ok")
        public Response ok() {
            return new Response().OK().ContentType("text/plain").data("ok");
        }
    }

    public void clientResetDuringWrite_closesConnectionWithoutEventLoopError() {
        // Arrange
        final List<LogRecord> events = new CopyOnWriteArrayList<>();
        Logger serverLogger = Logger.getLogger(RestHttpServer.class.getName());
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                events.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        capture.setLevel(Level.ALL);
        serverLogger.addHandler(capture);

        RestHttpServer server = new RestHttpServer() {};
        Thread serverThread = null;
        try {
            server.addEndpoint("", new BigEndpoint());
            server.bind(new InetSocketAddress(0));
            serverThread = startServer(server);
            int port = server.getPort();

            // Act — send a request, then reset the connection without reading.
            Socket socket = new Socket("127.0.0.1", port);
            socket.setSoLinger(true, 0);
            OutputStream out = socket.getOutputStream();
            out.write("GET /big HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".getBytes());
            out.flush();
            socket.close();

            // Give the worker time to finish and the event loop time to see
            // (repeatedly, if it spun) the failed write.
            Thread.sleep(600);
            int severeAfterSettle = countSevere(events);
            Thread.sleep(300);

            // Assert — no unhandled exception and no further SEVERE growth.
            TestSupport.assertEquals(0, severeAfterSettle,
                    "Broken pipe must not reach the event-loop catch (SEVERE loop)");
            TestSupport.assertEquals(severeAfterSettle, countSevere(events),
                    "SEVERE log output must stop growing after the reset connection is closed");

            // The server must still be alive and serving other clients.
            Socket second = new Socket("127.0.0.1", port);
            OutputStream secondOut = second.getOutputStream();
            secondOut.write("GET /ok HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".getBytes());
            secondOut.flush();
            String response = readResponse(second.getInputStream());
            TestSupport.assertTrue(response.contains("200 OK"),
                    "Server should still answer new requests, got: " + response);
            second.close();
        } catch (Exception e) {
            throw new RuntimeException("clientResetDuringWrite_closesConnectionWithoutEventLoopError failed", e);
        } finally {
            serverLogger.removeHandler(capture);
            try {
                server.setRunning(false);
            } catch (Exception ignored) {
            }
            if (serverThread != null) {
                try {
                    serverThread.join(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    public void connectionListenerThrows_connectionStillServed() {
        // Arrange
        RestHttpServer server = new RestHttpServer() {};
        Thread serverThread = null;
        try {
            server.addEndpoint("", new BigEndpoint());
            server.setConnectionEvents(new HttpConnectionEvents() {
                @Override
                public void connected(RestClient client) {
                    throw new RuntimeException("listener bug");
                }

                @Override
                public void disconnected(RestClient client) {
                    throw new RuntimeException("listener bug");
                }
            });
            server.bind(new InetSocketAddress(0));
            serverThread = startServer(server);
            int port = server.getPort();

            // Act
            Socket socket = new Socket("127.0.0.1", port);
            OutputStream out = socket.getOutputStream();
            out.write("GET /ok HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".getBytes());
            out.flush();
            String response = readResponse(socket.getInputStream());

            // Assert
            TestSupport.assertTrue(response.contains("200 OK"),
                    "A throwing connection listener must not drop the connection, got: " + response);
            TestSupport.assertTrue(response.contains("ok"),
                    "Response body should still be served");
            socket.close();
        } catch (Exception e) {
            throw new RuntimeException("connectionListenerThrows_connectionStillServed failed", e);
        } finally {
            try {
                server.setRunning(false);
            } catch (Exception ignored) {
            }
            if (serverThread != null) {
                try {
                    serverThread.join(2000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static int countSevere(List<LogRecord> events) {
        int count = 0;
        for (LogRecord record : events) {
            if (record.getLevel().intValue() >= Level.SEVERE.intValue()) {
                count++;
            }
        }
        return count;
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

    private static String readResponse(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[4096];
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
}
