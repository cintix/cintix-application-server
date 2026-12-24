package dk.cintix.application.server.modules.mcp;

import dk.cintix.application.server.modules.http.server.endpoint.McpInstaller;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;

/**
 * Registers the MCP endpoint on the server through {@link McpInstaller}.
 */
public class McpEndpointInstaller implements McpInstaller {

    @Override
    public void install(RestHttpServer server, Object... toolHandlers) {
        McpRegistry registry = new McpRegistry();
        for (Object handler : toolHandlers) {
            registry.register(handler);
        }
        registry.scanRegisteredEndpoints(server.getRegisteredEndpoints());
        server.addEndpoint("/api", new McpEndpoint(new McpDispatcher(registry)));
    }
}
