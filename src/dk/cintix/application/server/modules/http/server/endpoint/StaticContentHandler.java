package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.infrastructure.Application;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.html.engine.HTMLEngine;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;

/**
 * Serves files under the configured document root, rendering HTML through the
 * template engine.
 */
final class StaticContentHandler {

    Response serve(String requestedPath, RestHttpRequest request, String documentRoot) throws Exception {
        String contextPath = requestedPath;
        if (contextPath.equals("")) {
            contextPath = "/index.htm";
        }
        File documentFile = StaticFileResolver.resolve(documentRoot, contextPath);
        if (documentFile == null && contextPath.equals("/index.htm")) {
            contextPath = "/index.html";
            documentFile = StaticFileResolver.resolve(documentRoot, contextPath);
        }

        if (documentFile != null && Application.get("DOCUMENT_ROOT") != null) {
            if (contextPath.toLowerCase().endsWith(".htm") || contextPath.toLowerCase().endsWith(".html")) {
                Map<String, String> properties = Response.templateProperties(request, null);

                Map<String, Object> resources = new TreeMap<>();
                resources.put(RestHttpRequest.class.getName(), request);

                String contentData = HTMLEngine.process(documentFile, properties, resources);
                return new Response().OK().ContentType("text/html").data(contentData);
            }

            String fileExt = contextPath.substring(contextPath.lastIndexOf(".") + 1);
            String contextType = MimeTypes.ContentType(fileExt);

            byte[] fileContent = Files.readAllBytes(documentFile.toPath());
            return new Response().OK().ContentType(contextType).Content(fileContent);
        }

        return new Response().NotFound();
    }
}
