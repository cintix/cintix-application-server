package dk.cintix.application.server.modules.mcp;

import com.google.gson.Gson;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.infrastructure.annotations.POST;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

public class McpEndpoint {

    private static final Logger logger = Logger.getLogger(McpEndpoint.class.getName());

    @Inject
    private RestHttpRequest request;

    private final McpDispatcher dispatcher;
    private final Gson gson = new Gson();

    public McpEndpoint(McpDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @POST
    @Action(path = "/mcp")
    public Response handle(String body) {
        try {
            Map<String, Object> result = dispatcher.handle(body, request);
            if (result == null) {
                // JSON-RPC notification: accepted, but no response body.
                return new Response().Accepted();
            }
            return new Response().OK().ContentType("application/json").data(gson.toJson(result));
        } catch (Exception e) {
            logger.log(Level.SEVERE, "MCP dispatch failed", e);
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("jsonrpc", "2.0");
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("code", -32603);
            detail.put("message", "Internal error");
            error.put("error", detail);
            return new Response().InternalServerError().ContentType("application/json")
                    .data(gson.toJson(error));
        }
    }
}
