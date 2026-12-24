package dk.cintix.application.server.modules.openapi;

import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.GET;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

public class OpenApiEndpoint {

    private static final Logger logger = Logger.getLogger(OpenApiEndpoint.class.getName());
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

    private final OpenApiService openApiService;

    private static final String SWAGGER_HTML =
        "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
        + "<title>API Documentation</title>"
        + "<link rel=\"stylesheet\" href=\"https://unpkg.com/swagger-ui-dist@5/swagger-ui.css\">"
        + "<style>html{box-sizing:border-box;overflow:-moz-scrollbars-vertical;overflow-y:scroll}*,:after,:before{box-sizing:inherit}body{margin:0;background:#fafafa}"
        + ".swagger-ui .topbar{background-color:#2e4976}.swagger-ui .topbar .download-url-wrapper .select-label{display:flex;align-items:center;width:100%;max-width:600px}"
        + ".swagger-ui .info .title{font-size:28px}.swagger-ui .btn.authorize{background-color:#4c6ef5;border-color:#4c6ef5}"
        + ".swagger-ui .btn.authorize svg{fill:#fff}</style></head><body>"
        + "<div id=\"swagger-ui\"></div>"
        + "<script src=\"https://unpkg.com/swagger-ui-dist@5/swagger-ui-bundle.js\"></script>"
        + "<script src=\"https://unpkg.com/swagger-ui-dist@5/swagger-ui-standalone-preset.js\"></script>"
        + "<script>SwaggerUIBundle({url:'/api/openapi.json',dom_id:'#swagger-ui',deepLinking:true,presets:[SwaggerUIBundle.presets.apis,SwaggerUIStandalonePreset],layout:\"StandaloneLayout\"})</script>"
        + "</body></html>";

    public OpenApiEndpoint(OpenApiService service) {
        this.openApiService = service;
    }

    @GET
    @Action(path = "/openapi.json")
    public Response openApiSpec() {
        try {
            return new Response().OK().ContentType("application/json")
                    .data(PRETTY_GSON.toJson(openApiService.generate()));
        } catch (Exception e) {
            logger.log(Level.SEVERE, "OpenAPI spec generation failed", e);
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("error", "Internal server error");
            return new Response().InternalServerError().ContentType("application/json")
                    .data(PRETTY_GSON.toJson(error));
        }
    }

    @GET
    @Action(path = "/docs")
    public Response docs() {
        return new Response().OK().ContentType("text/html").data(SWAGGER_HTML);
    }
}
