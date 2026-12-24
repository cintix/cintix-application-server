package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.modules.http.server.services.domain.models.RestClient;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Parses the raw bytes of one HTTP request into a {@link RestHttpRequest}.
 * Pure parsing: no socket or selector access.
 */
final class HttpRequestParser {

    RestHttpRequest parse(String headerData, RestClient restClient,
            Predicate<String> isDocumentationPath,
            BiConsumer<RestClient, RestHttpRequest> requestListener) {
        final Map<String, String> headers = new LinkedHashMap<>();
        final Map<String, String> queryStrings = new LinkedHashMap<>();
        final Map<String, List<String>> queryStringValues = new LinkedHashMap<>();
        final Map<String, String> postFields = new LinkedHashMap<>();
        final Map<String, List<String>> postValues = new LinkedHashMap<>();

        int headerEnd = headerData.indexOf("\r\n\r\n");
        int separatorLength = 4;
        if (headerEnd == -1) {
            headerEnd = headerData.indexOf("\n\n");
            separatorLength = 2;
        }
        String headerBlock;
        String rawPost = "";
        if (headerEnd == -1) {
            headerBlock = headerData;
        } else {
            headerBlock = headerData.substring(0, headerEnd);
            rawPost = headerData.substring(headerEnd + separatorLength);
        }

        String[] requestLines = headerBlock.split("\n");
        if (requestLines.length == 0 || requestLines[0].trim().isEmpty()) {
            throw new IllegalArgumentException("Malformed request line");
        }
        String[] methodAndPath = requestLines[0].trim().split("\\s+");
        if (methodAndPath.length < 3 || methodAndPath[0].isEmpty()
                || !methodAndPath[methodAndPath.length - 1].startsWith("HTTP/")) {
            throw new IllegalArgumentException("Malformed request line");
        }
        int linesProcessed = 0;

        String method = methodAndPath[0].toUpperCase(Locale.ROOT);
        String protocol = methodAndPath[methodAndPath.length - 1];
        StringBuilder contextPathBuilder = new StringBuilder();
        for (int index = 1; index < methodAndPath.length - 1; index++) {
            if (contextPathBuilder.length() > 0) {
                contextPathBuilder.append(' ');
            }
            contextPathBuilder.append(methodAndPath[index]);
        }
        String contextPath = contextPathBuilder.toString().trim();
        final InputStream inputStream = new ByteArrayInputStream(
                rawPost.getBytes(StandardCharsets.UTF_8));

        if (!isDocumentationPath.test(contextPath)) {
            contextPath = HttpUtil.parseQueryStrings(contextPath, queryStrings, queryStringValues);
            contextPath = contextPath.trim();
        }

        if (contextPath.endsWith("/")) {
            contextPath = contextPath.substring(0, contextPath.length() - 1);
        }

        linesProcessed = HttpUtil.parseHeaderKeys(requestLines, headers, linesProcessed);
        HttpUtil.parsePostFields(rawPost, headers.get("CONTENT-TYPE"), postFields, postValues);
        RestHttpRequest httpRequest = new RestHttpRequest(headers, queryStrings, postFields,
                queryStringValues, postValues, inputStream, method, contextPath, rawPost);
        httpRequest.setProtocol(protocol);
        if (restClient != null) {
            httpRequest.setRemoteAddress(restClient.getRemoteAddress());
        }
        if (requestListener != null) {
            requestListener.accept(restClient, httpRequest);
        }
        String subdomain = headers.get("HOST");
        if (subdomain != null && subdomain.contains(".")) {
            subdomain = subdomain.substring(0, subdomain.indexOf("."));
            httpRequest.addHeader("SUBDOMAIN", subdomain);
        }

        return httpRequest;
    }
}
