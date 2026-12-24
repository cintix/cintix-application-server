package dk.cintix.application.server.modules.http.server.endpoint;

/**
 * Pluggable OpenAPI wiring discovered via {@link java.util.ServiceLoader} so
 * the HTTP core does not compile-depend on the OpenAPI module.
 */
public interface OpenApiInstaller {

    void install(RestHttpServer server, String specTitle, String specVersion,
            String securityScheme, Class<?>... schemaClasses);
}
