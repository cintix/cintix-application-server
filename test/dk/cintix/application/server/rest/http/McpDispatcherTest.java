package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.GET;
import dk.cintix.application.server.infrastructure.annotations.McpParam;
import dk.cintix.application.server.infrastructure.annotations.McpTool;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.mcp.McpDispatcher;
import dk.cintix.application.server.modules.mcp.McpRegistry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class McpDispatcherTest {

    public void runAll() {
        registersToolsFromHandler();
        getToolListReturnsCorrectSchema();
        jsonSchemaTypeMapsCorrectly();
        invokeToolCallsMethodWithArgs();
        dispatcherReturnsInitializeCapabilities();
        dispatcherReturnsToolsList();
        unknownToolReturnsError();
        unknownMethodReturnsError();
        parseErrorReturnsError();
        autoDiscoveryFromEndpoints();
        missingToolNameReturnsError();
        invokeToolWithNoParams();
        numericArgumentsBindToAllPrimitiveTypes();
        fractionalIntegerArgumentsAreRejected();
        missingPrimitiveArgumentIsReported();
        mcpParamCustomNameBinds();
        unknownToolErrorCarriesMessage();
        toolFailureCarriesCauseMessage();
        notificationReturnsNull();
        malformedNotificationReturnsNull();
        requestParameterIsExcludedFromToolSchema();
        requestParameterReceivesProvidedRequest();
        nonStringMethodReturnsInvalidRequest();
        wrongParamTypesReturnToolErrors();
        inheritedToolIsDiscovered();
    }

    // --- Happy paths ---

    public void registersToolsFromHandler() {
        // Arrange
        McpRegistry registry = new McpRegistry();

        // Act
        registry.register(new TestToolHandler());

        // Assert
        McpRegistry.ToolEntry tool = registry.getTool("greet");
        TestSupport.assertTrue(tool != null, "should register greet tool");
        TestSupport.assertEquals("greet", tool.name, "tool name");
        TestSupport.assertEquals("Say hello", tool.description, "tool description");
    }

    public void getToolListReturnsCorrectSchema() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new TestToolHandler());

        // Act
        List<Map<String, Object>> tools = registry.getToolList();

        // Assert
        TestSupport.assertEquals(2, tools.size(), "should have 2 tools (greet + ping)");
        // Find greet tool in the list
        Map<String, Object> greetTool = null;
        for (Map<String, Object> t : tools) {
            if ("greet".equals(t.get("name"))) {
                greetTool = t;
                break;
            }
        }
        TestSupport.assertTrue(greetTool != null, "should have greet tool");

        @SuppressWarnings("unchecked")
        Map<String, Object> inputSchema = (Map<String, Object>) greetTool.get("inputSchema");
        TestSupport.assertEquals("object", inputSchema.get("type"), "inputSchema type");

        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) inputSchema.get("properties");
        TestSupport.assertTrue(properties.containsKey("name"), "should have name property");
    }

    public void jsonSchemaTypeMapsCorrectly() {
        // Assert
        TestSupport.assertEquals("string", McpRegistry.jsonSchemaType(String.class), "String -> string");
        TestSupport.assertEquals("integer", McpRegistry.jsonSchemaType(int.class), "int -> integer");
        TestSupport.assertEquals("integer", McpRegistry.jsonSchemaType(Integer.class), "Integer -> integer");
        TestSupport.assertEquals("integer", McpRegistry.jsonSchemaType(Long.class), "Long -> integer");
        TestSupport.assertEquals("number", McpRegistry.jsonSchemaType(double.class), "double -> number");
        TestSupport.assertEquals("number", McpRegistry.jsonSchemaType(Double.class), "Double -> number");
        TestSupport.assertEquals("boolean", McpRegistry.jsonSchemaType(boolean.class), "boolean -> boolean");
        TestSupport.assertEquals("boolean", McpRegistry.jsonSchemaType(Boolean.class), "Boolean -> boolean");
        TestSupport.assertEquals("object", McpRegistry.jsonSchemaType(Map.class), "Map -> object");
        TestSupport.assertEquals("array", McpRegistry.jsonSchemaType(List.class), "List -> array");
    }

    public void invokeToolCallsMethodWithArgs() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        TestToolHandler handler = new TestToolHandler();
        registry.register(handler);
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"greet\",\"arguments\":{\"name\":\"World\"}}}"
        );

        // Assert
        TestSupport.assertTrue(response.containsKey("result"), "should have result");
        TestSupport.assertEquals("2.0", response.get("jsonrpc"), "should be jsonrpc 2.0");
    }

    public void dispatcherReturnsInitializeCapabilities() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}"
        );

        // Assert
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        TestSupport.assertEquals("2024-11-05", result.get("protocolVersion"), "wrong protocol version");

        @SuppressWarnings("unchecked")
        Map<String, Object> capabilities = (Map<String, Object>) result.get("capabilities");
        TestSupport.assertTrue(capabilities.containsKey("tools"), "should have tools capability");
        TestSupport.assertTrue(capabilities.containsKey("resources"), "should have resources capability");
    }

    public void dispatcherReturnsToolsList() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new TestToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"
        );

        // Assert
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tools = (List<Map<String, Object>>) result.get("tools");
        TestSupport.assertTrue(tools.size() > 0, "should have at least one tool");
    }

    public void autoDiscoveryFromEndpoints() {
        // Arrange
        RestHttpServer server = new RestHttpServer() {};
        server.addEndpoint("/api", new EndpointWithTool());
        McpRegistry registry = new McpRegistry();
        registry.scanRegisteredEndpoints(server.getRegisteredEndpoints());

        // Act
        McpRegistry.ToolEntry tool = registry.getTool("get_status");

        // Assert
        TestSupport.assertTrue(tool != null, "should auto-discover tool from endpoint");
        TestSupport.assertEquals("get_status", tool.name, "tool name from auto-discovery");
    }

    public void invokeToolWithNoParams() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new TestToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"ping\",\"arguments\":{}}}"
        );

        // Assert
        TestSupport.assertTrue(response.containsKey("result"), "should have result for no-param tool");
        TestSupport.assertFalse(response.containsKey("error"), "should not have error");
    }

    // --- Unhappy paths ---

    public void unknownToolReturnsError() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"nonexistent\"}}"
        );

        // Assert
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        TestSupport.assertTrue(result.containsKey("isError"), "should have isError flag");
    }

    public void unknownMethodReturnsError() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"bogus\"}"
        );

        // Assert
        TestSupport.assertTrue(response.containsKey("error"), "should have error for unknown method");
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) response.get("error");
        TestSupport.assertEquals(-32601, error.get("code"), "error code should be -32601");
    }

    public void parseErrorReturnsError() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle("not json");

        // Assert
        TestSupport.assertTrue(response.containsKey("error"), "should have error for bad JSON");
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) response.get("error");
        TestSupport.assertEquals(-32700, error.get("code"), "error code should be -32700");
    }

    public void missingToolNameReturnsError() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{}}"
        );

        // Assert
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        TestSupport.assertTrue(result.containsKey("isError"), "should have isError when tool name missing");
    }

    // --- Error reporting, argument coercion, notifications ---

    public void numericArgumentsBindToAllPrimitiveTypes() {
        // Arrange — Gson decodes every JSON number as Double
        McpRegistry registry = new McpRegistry();
        registry.register(new NumericToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"measure\","
            + "\"arguments\":{\"count\":3,\"total\":42,\"ratio\":1.5,\"enabled\":true}}}"
        );

        // Assert — every value reached the method with its declared type
        TestSupport.assertFalse(response.containsKey("error"),
                "Numeric binding failed: " + response);
        TestSupport.assertTrue(firstContentText(response).contains("3/42/1.5/true"),
                "Arguments were not coerced to the declared types: " + response);
    }

    public void fractionalIntegerArgumentsAreRejected() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new NumericToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act — 3.5 must not silently become 3
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"measure\","
            + "\"arguments\":{\"count\":3.5,\"total\":42,\"ratio\":1.5,\"enabled\":true}}}"
        );

        // Assert
        TestSupport.assertTrue(firstContentText(response).contains("Expected an integral number"),
                "Fractional integer argument must be rejected: " + response);
    }

    public void missingPrimitiveArgumentIsReported() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new NumericToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act — count is required and primitive
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"measure\","
            + "\"arguments\":{\"total\":42,\"ratio\":1.5,\"enabled\":true}}}"
        );

        // Assert
        TestSupport.assertTrue(firstContentText(response).contains("Missing required argument: count"),
                "Missing primitive argument must produce a clear error: " + response);
    }

    public void mcpParamCustomNameBinds() {
        // Arrange — the schema advertises "user_name", not the Java name
        McpRegistry registry = new McpRegistry();
        registry.register(new NumericToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"named\","
            + "\"arguments\":{\"user_name\":\"Alice\"}}}"
        );

        // Assert
        TestSupport.assertTrue(firstContentText(response).contains("Hello Alice"),
                "@McpParam name was not used for binding: " + response);
    }

    public void unknownToolErrorCarriesMessage() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"nonexistent\"}}"
        );

        // Assert — the failure reason must reach the client
        TestSupport.assertTrue(firstContentText(response).contains("Unknown tool: nonexistent"),
                "Unknown-tool message was swallowed: " + response);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        TestSupport.assertTrue(Boolean.TRUE.equals(result.get("isError")), "isError must be true");
    }

    public void toolFailureCarriesCauseMessage() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new NumericToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"fail\",\"arguments\":{}}}"
        );

        // Assert — the tool's own message, not a generic "Tool error"
        TestSupport.assertTrue(firstContentText(response).contains("boom-detail"),
                "Tool failure message was swallowed: " + response);
    }

    public void notificationReturnsNull() {
        // Arrange — a valid request without an id is a notification
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"method\":\"tools/list\"}"
        );

        // Assert — no response body may be produced for a notification
        TestSupport.assertNull(response, "A notification must not produce a response");
    }

    public void malformedNotificationReturnsNull() {
        // Arrange — a notification (no id) that is not even a valid request
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"method\":123}"
        );
        Map<String, Object> missingMethod = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"params\":{}}"
        );

        // Assert — JSON-RPC forbids any response body for notifications
        TestSupport.assertNull(response, "A notification must not produce a response");
        TestSupport.assertNull(missingMethod,
                "Even a malformed notification without an id must not produce a response body");
    }

    public void requestParameterIsExcludedFromToolSchema() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new RequestAwareToolHandler());

        // Act
        List<Map<String, Object>> tools = registry.getToolList();

        // Assert
        Map<String, Object> tool = tools.get(0);
        @SuppressWarnings("unchecked")
        Map<String, Object> inputSchema = (Map<String, Object>) tool.get("inputSchema");
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) inputSchema.get("properties");
        TestSupport.assertTrue(properties.containsKey("prefix"), "regular param should be in schema");
        TestSupport.assertFalse(properties.containsKey("request"),
                "RestHttpRequest must not be advertised as a tool argument: " + properties);
    }

    public void requestParameterReceivesProvidedRequest() {
        // Arrange — the transport passes the current request into the dispatcher
        McpRegistry registry = new McpRegistry();
        registry.register(new RequestAwareToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Client", "alice");
        RestHttpRequest request = new RestHttpRequest(headers,
                new LinkedHashMap<String, String>(), new LinkedHashMap<String, String>(),
                null, "POST", "/api/mcp", "");

        // Act
        Map<String, Object> response = dispatcher.handle(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"whoami\",\"arguments\":{\"prefix\":\"hi-\"}}}",
                request);

        // Assert
        TestSupport.assertTrue(firstContentText(response).contains("hi-alice"),
                "tool should receive the request provided by the transport: " + response);
    }

    public void nonStringMethodReturnsInvalidRequest() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":123}"
        );

        // Assert — malformed method must not throw ClassCastException
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) response.get("error");
        TestSupport.assertTrue(error != null, "Expected an error object");
        TestSupport.assertEquals(-32600, error.get("code"), "Non-string method should be -32600 Invalid Request");
    }

    public void wrongParamTypesReturnToolErrors() {
        // Arrange
        McpRegistry registry = new McpRegistry();
        registry.register(new TestToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act — params is not an object
        Map<String, Object> badParams = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":\"nope\"}"
        );
        // Act — tool name is not a string
        Map<String, Object> badName = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":42}}"
        );
        // Act — arguments is not an object
        Map<String, Object> badArgs = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"greet\",\"arguments\":\"nope\"}}"
        );

        // Assert
        TestSupport.assertTrue(firstContentText(badParams).contains("Invalid params"),
                "Expected Invalid params message: " + badParams);
        TestSupport.assertTrue(firstContentText(badName).contains("Invalid tool name"),
                "Expected Invalid tool name message: " + badName);
        TestSupport.assertTrue(firstContentText(badArgs).contains("Invalid arguments"),
                "Expected Invalid arguments message: " + badArgs);
    }

    public void inheritedToolIsDiscovered() {
        // Arrange — the @McpTool method is declared on the superclass
        McpRegistry registry = new McpRegistry();
        registry.register(new ChildToolHandler());
        McpDispatcher dispatcher = new McpDispatcher(registry);

        // Act
        Map<String, Object> response = dispatcher.handle(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"inherited\"}}"
        );

        // Assert
        TestSupport.assertTrue(firstContentText(response).contains("base-tool"),
                "Inherited @McpTool should be callable: " + response);
    }

    @SuppressWarnings("unchecked")
    private static String firstContentText(Map<String, Object> response) {
        Map<String, Object> result = (Map<String, Object>) response.get("result");
        TestSupport.assertTrue(result != null, "Expected a result object: " + response);
        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        TestSupport.assertTrue(content != null && !content.isEmpty(),
                "Expected error content to carry the message: " + response);
        return (String) content.get(0).get("text");
    }

    // --- Test classes ---

    public static class TestToolHandler {

        @McpTool(name = "greet", description = "Say hello")
        public String greet(
                @McpParam(name = "name", description = "Name to greet") String name) {
            return "Hello, " + name + "!";
        }

        @McpTool(name = "ping", description = "Check connectivity")
        public String ping() {
            return "pong";
        }
    }

    public static class EndpointWithTool {

        @GET
        @Action(path = "/api/status")
        @McpTool(name = "get_status", description = "Get system status")
        public Response status() {
            return new Response().OK().data("ok");
        }
    }

    public static class RequestAwareToolHandler {

        @McpTool(name = "whoami", description = "Echo request header")
        public String whoami(RestHttpRequest request, @McpParam(name = "prefix") String prefix) {
            return prefix + request.getHeader("X-Client");
        }
    }

    public static class BaseToolHandler {

        @McpTool(name = "inherited", description = "Declared in base class")
        public String inherited() {
            return "base-tool";
        }
    }

    public static class ChildToolHandler extends BaseToolHandler {
    }

    public static class NumericToolHandler {

        @McpTool(name = "measure", description = "Echo every primitive type")
        public String measure(int count, long total, double ratio, boolean enabled) {
            return count + "/" + total + "/" + ratio + "/" + enabled;
        }

        @McpTool(name = "named", description = "Bind by the advertised name")
        public String named(@McpParam(name = "user_name", description = "User") String value) {
            return "Hello " + value;
        }

        @McpTool(name = "fail", description = "Always fails")
        public String fail() {
            throw new IllegalStateException("boom-detail");
        }
    }
}
