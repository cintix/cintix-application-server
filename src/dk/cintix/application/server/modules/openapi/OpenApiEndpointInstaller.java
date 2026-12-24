package dk.cintix.application.server.modules.openapi;

import dk.cintix.application.server.modules.http.server.endpoint.OpenApiInstaller;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;

/**
 * Registers the OpenAPI endpoints on the server through
 * {@link OpenApiInstaller}.
 */
public class OpenApiEndpointInstaller implements OpenApiInstaller {

    @Override
    public void install(RestHttpServer server, String specTitle, String specVersion,
            String securityScheme, Class<?>... schemaClasses) {
        OpenApiService service = new OpenApiService(specTitle, specVersion, securityScheme,
                server.getRegisteredEndpoints(), schemaClasses);
        server.addEndpoint("/api", new OpenApiEndpoint(service));
    }
}
