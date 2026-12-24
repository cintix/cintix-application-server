package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.infrastructure.annotations.McpTool;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;
import dk.cintix.application.server.modules.mcp.McpRegistry;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Socket;

public class McpRequestInjectionTest {

    public void runAll() {
        handlerInjectedRequestField_isInitializedOnRegistration();
        injectedFieldToolResolvesHttpRequest();
        requestParameterToolResolvesHttpRequest();
    }

    public void handlerInjectedRequestField_isInitializedOnRegistration() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        InjectionToolHandler handler = new InjectionToolHandler();

        // Act
        registry.register(handler);

        // Assert
        try {
            Field field = InjectionToolHandler.class.getDeclaredField("injectedRequest");
            field.setAccessible(true);
            TestSupport.assertTrue(field.get(handler) != null,
                    "MCP tool handler @Inject RestHttpRequest field must be initialized at registration");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void injectedFieldToolResolvesHttpRequest() {
        String body = callToolOverHttp("alice", "header_field");
        TestSupport.assertFalse(body.contains("isError"),
                "Injected field tool failed: " + body);
        TestSupport.assertTrue(body.contains("alice"),
                "Injected field tool did not see the current request: " + body);
    }

    public void requestParameterToolResolvesHttpRequest() {
        String body = callToolOverHttp("bob", "header_param");
        TestSupport.assertFalse(body.contains("isError"),
                "Request parameter tool failed: " + body);
        TestSupport.assertTrue(body.contains("bob"),
                "Request parameter tool did not see the current request: " + body);
    }

    private String callToolOverHttp(String clientHeader, String toolName) {
        RestHttpServer server = null;
        Thread serverThread = null;
        try {
            final RestHttpServer started = new RestHttpServer() {};
            server = started;
            started.enableMcp(new InjectionToolHandler());
            started.bind(new InetSocketAddress(0));
            serverThread = new Thread(() -> {
                try {
                    started.startServer();
                } catch (Exception e) {
                    // Server stopped
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();
            Thread.sleep(100);
            return postMcp(started.getPort(), clientHeader, toolName);
        } catch (Exception e) {
            throw new RuntimeException("MCP HTTP request failed", e);
        } finally {
            if (server != null) {
                server.setRunning(false);
            }
            if (serverThread != null) {
                try { serverThread.join(2000); } catch (InterruptedException e) {}
            }
        }
    }

    private static String postMcp(int port, String clientHeader, String toolName) throws Exception {
        String json = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"" + toolName + "\",\"arguments\":{}}}";
        Socket socket = new Socket("127.0.0.1", port);
        try {
            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();
            out.write(("POST /api/mcp HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\n"
                    + "X-Client: " + clientHeader + "\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: " + json.length() + "\r\n"
                    + "Connection: close\r\n"
                    + "\r\n"
                    + json).getBytes());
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

    public static class InjectionToolHandler {
        @Inject
        RestHttpRequest injectedRequest;

        @McpTool(name = "header_field", description = "Read header via injected field")
        public String headerField() {
            return injectedRequest.getHeader("X-Client");
        }

        @McpTool(name = "header_param", description = "Read header via method parameter")
        public String headerParam(RestHttpRequest request) {
            return request.getHeader("X-Client");
        }
    }
}
