package dk.cintix.application.server.modules.http.server.services.domain.models;

import dk.cintix.application.server.infrastructure.Application;
import dk.cintix.application.server.infrastructure.ByteMemoryStream;
import dk.cintix.application.server.infrastructure.Status;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.endpoint.StaticFileResolver;
import dk.cintix.application.server.modules.http.server.services.domain.ModelGenerator;
import dk.cintix.application.server.modules.http.server.services.domain.generators.JSONGenerator;
import dk.cintix.application.server.modules.http.server.services.domain.generators.TextGenerator;
import dk.cintix.html.engine.HTMLEngine;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author cix
 */
public class Response {

    private static final Map<String, ModelGenerator> contextGenerators = new ConcurrentHashMap<>();
    private static final ThreadLocal<SimpleDateFormat> DATE_FORMAT = ThreadLocal.withInitial(
            () -> new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.ENGLISH));
    private final Map<String, String> variables = new TreeMap<>();

    private int status = 200;
    private Map<String, String> header = new LinkedHashMap<>();
    private byte[] content = new byte[0];
    private String contentType = "application/json";
    private boolean useChunkedEncoding;

    static {
        contextGenerators.put("application/json", new JSONGenerator());
        contextGenerators.put("text/plain", new TextGenerator());
        contextGenerators.put("default", new TextGenerator());
    }

    public Response() {
    }

    public int getStatus() {
        return status;
    }

    public byte[] getContent() {
        return content;
    }

    public String getContentType() {
        return contentType;
    }

    public boolean isChunked() {
        return useChunkedEncoding;
    }

    /**
     * Returns the registered generators as a read-only view. Registration goes
     * through {@link #registerModelGenerator(String, ModelGenerator)}.
     */
    public static Map<String, ModelGenerator> getContextGenerators() {
        return Collections.unmodifiableMap(contextGenerators);
    }

    /**
     * Returns the generator registered for exactly this content type
     * (parameters such as {@code charset} are ignored), or {@code null} when
     * none was registered.
     */
    public static ModelGenerator findModelGenerator(String contentType) {
        return contextGenerators.get(normalizeContentType(contentType));
    }

    /**
     * Looks up the generator for a content type (parameters such as
     * {@code charset} are ignored), falling back to the default generator.
     */
    public static ModelGenerator getModelGenerator(String contentType) {
        ModelGenerator generator = findModelGenerator(contentType);
        if (generator == null) {
            generator = contextGenerators.get("default");
        }
        return generator;
    }

    private static String normalizeContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        int parameters = normalized.indexOf(';');
        if (parameters != -1) {
            normalized = normalized.substring(0, parameters).trim();
        }
        return normalized;
    }

    public ModelGenerator getGenerator() {
        ModelGenerator generator = contextGenerators.get(normalizeContentType(contentType));
        if (generator == null) {
            generator = contextGenerators.get("default");
            contentType = "text/plain";
        }
        return generator;
    }

    public static void registerModelGenerator(String contentType, ModelGenerator mg) {
        contextGenerators.put(normalizeContentType(contentType), mg);
    }

    public Response variable(String name, String value) {
        variables.put("@" + name, value);
        return this;
    }

    public Response OK() {
        status = Status.OK.getValue();
        return this;
    }

    public Response Created() {
        status = Status.Created.getValue();
        return this;
    }

    public Response Accepted() {
        status = Status.Accepted.getValue();
        return this;
    }

    public Response BadRequest() {
        status = Status.BadRequest.getValue();
        return this;
    }

    public Response Unauthorized() {
        status = Status.Unauthorized.getValue();
        return this;
    }

    public Response Forbidden() {
        status = Status.Forbidden.getValue();
        return this;
    }

    public Response NotFound() {
        status = Status.NotFound.getValue();
        return this;
    }

    public Response MethodNotAllowed() {
        status = Status.MethodNotAllowed.getValue();
        return this;
    }

    public Response RequestTimeout() {
        status = Status.RequestTimeout.getValue();
        return this;
    }

    public Response PayloadTooLarge() {
        status = Status.PayloadTooLarge.getValue();
        return this;
    }

    public Response TooManyRequests() {
        status = Status.TooManyRequests.getValue();
        return this;
    }

    public Response BadGateway() {
        status = Status.BadGateway.getValue();
        return this;
    }

    public Response ServiceUnavailable() {
        status = Status.ServiceUnavailable.getValue();
        return this;
    }

    public Response InternalServerError() {
        status = Status.InternalServerError.getValue();
        return this;
    }

    public Response status(int code) {
        status = code;
        return this;
    }

    public Response MovedTemporary() {
        status = Status.MovedTemporary.getValue();
        return this;
    }

    public Response MovedPermanently() {
        status = Status.MovedPermanently.getValue();
        return this;
    }

    public Response NoContent() {
        status = Status.NoContent.getValue();
        return this;
    }

    public Response header(String key, String value) {
        header.put(stripCrLf(key), stripCrLf(value));
        return this;
    }

    public Response Location(String uri) {
        return header("Location", uri);
    }

    public Response ContentType(String content) {
        contentType = stripCrLf(content);
        return this;
    }

    private static String stripCrLf(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r", "").replace("\n", "");
    }

    /**
     * Enables chunked transfer encoding for this response.
     * When enabled, Content-Length is omitted and the body is sent
     * as a series of sized chunks terminated by a zero-length chunk.
     */
    public Response chunked() {
        useChunkedEncoding = true;
        return this;
    }

    public Response model(Object object) {
        ModelGenerator generator = getGenerator();
        content = generator.fromModel(object).getBytes(StandardCharsets.UTF_8);
        return this;
    }

    public Response document(RestHttpRequest request, String name) {
        contentType = "text/html";
        String path = Application.get("DOCUMENT_ROOT");
        if (path == null || name == null) {
            return this;
        }
        File file = StaticFileResolver.resolve(path, name);
        if (file == null) {
            return this;
        }
        try {
            Map<String, String> properties = templateProperties(request, variables);
            Map<String, Object> resources = new TreeMap<>();
            resources.put(RestHttpRequest.class.getName(), request);
            content = HTMLEngine.process(file, properties, resources).getBytes(StandardCharsets.UTF_8);
        } catch (Exception ex) {
            Logger.getLogger(Response.class.getName()).log(Level.SEVERE, null, ex);
        }
        return this;
    }

    /**
     * Builds the template property map shared by document rendering and static
     * HTML serving: form fields, then query strings, then (when supplied)
     * response variables, with {@code @name} variables also exposed as
     * {@code name}.
     */
    public static Map<String, String> templateProperties(RestHttpRequest request,
            Map<String, String> variables) {
        Map<String, String> properties = new TreeMap<>();
        properties.putAll(request.getPostParams());
        properties.putAll(request.getQueryStrings());
        if (variables != null) {
            properties.putAll(variables);
            for (Map.Entry<String, String> entry : variables.entrySet()) {
                if (entry.getKey().startsWith("@")) {
                    properties.put(entry.getKey().substring(1), entry.getValue());
                }
            }
        }
        return properties;
    }

    public Response Content(byte[] content) {
        this.content = content;
        return this;
    }

    public Response data(String data) {
        content = data.getBytes(StandardCharsets.UTF_8);
        return this;
    }

    /**
     * Returns an independent copy of this response's status, headers, content
     * type and body, so a cached snapshot can be rebuilt per request without
     * leaking headers (Connection) or body compression across clients.
     */
    public Response copy() {
        Response copy = new Response();
        copy.status = status;
        copy.header = new LinkedHashMap<>(header);
        copy.content = content;
        copy.contentType = contentType;
        copy.useChunkedEncoding = useChunkedEncoding;
        copy.variables.putAll(variables);
        return copy;
    }

    public byte[] build() {
        ByteMemoryStream outputStream = new ByteMemoryStream();
        String response = "HTTP/1.1 " + status + " " + messageFromStatus(status) + "\r\n";
        response += "Date: " + DATE_FORMAT.get().format(new Date()) + "\r\n";

        if (!hasHeader("Server")) {
            response += "Server: Cintix-Application-Server(CAS)/3.7.1\r\n";
        }

        for (String key : header.keySet()) {
            response += stripCrLf(key) + ": " + stripCrLf(header.get(key)) + "\r\n";
        }
        if (!hasHeader("Content-Type") && content.length > 0) {
            response += "Content-Type: " + contentType;
            // Append the charset at most once, and never when the caller already
            // supplied one — otherwise "application/json; charset=utf-8" passed
            // through ContentType(...) would gain a second charset.
            String lowered = contentType.toLowerCase(Locale.ROOT);
            if (!lowered.contains("charset")
                    && (lowered.contains("text/")
                        || lowered.contains("/json")
                        || lowered.contains("plain")
                        || lowered.contains("html"))) {
                response += "; charset=utf-8";
            }
            response += "\r\n";
        }

        if (!hasHeader("Connection")) {
            response += "Connection: close\r\n";
        }

        if (useChunkedEncoding) {
            response += "Transfer-Encoding: chunked\r\n";
            response += "\r\n";
            outputStream.writeBytes(response.getBytes(StandardCharsets.UTF_8));
            // Write body in chunked format
            if (content.length > 0) {
                String chunkSize = Integer.toHexString(content.length) + "\r\n";
                outputStream.writeBytes(chunkSize.getBytes(StandardCharsets.US_ASCII));
                outputStream.writeBytes(content);
                outputStream.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
            }
            // Terminating chunk
            outputStream.writeBytes("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        } else {
            response += "Content-Length: " + content.length + "\r\n";
            response += "\r\n";

            outputStream.writeBytes(response.getBytes(StandardCharsets.UTF_8));
            if (content.length > 0) {
                outputStream.writeBytes(content);
            }
        }
        return outputStream.toByteArray();
    }

    /**
     * Returns the value of a response header, matched case-insensitively, or
     * {@code null} when no such header is set.
     */
    public String getHeader(String name) {
        for (Map.Entry<String, String> entry : header.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean hasHeader(String name) {
        return getHeader(name) != null;
    }

    private String messageFromStatus(int code) {
        return Status.reasonFor(code);
    }

}
