package dk.cintix.application.server.modules.http.server.endpoint;

/**
 * Pluggable MCP wiring discovered via {@link java.util.ServiceLoader} so the
 * HTTP core does not compile-depend on the MCP module.
 */
public interface McpInstaller {

    void install(RestHttpServer server, Object... toolHandlers);
}
