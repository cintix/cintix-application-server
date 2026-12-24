package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

/**
 * Decides and performs gzip compression of response bodies.
 */
final class ResponseCompressor {

    private static final Logger logger = Logger.getLogger(ResponseCompressor.class.getName());

    private ResponseCompressor() {
    }

    static boolean acceptsGzip(RestHttpRequest request) {
        String acceptEncoding = request.getHeader("Accept-Encoding");
        return acceptEncoding != null
                && acceptEncoding.toLowerCase(Locale.ROOT).contains("gzip");
    }

    /**
     * Compresses the response body with gzip if eligible.
     * Adds Content-Encoding: gzip and updates Content-Length.
     */
    static void compress(Response response) {
        if (!shouldCompress(response)) {
            return;
        }
        try {
            byte[] original = response.getContent();
            if (original.length < 1024) {
                return;  // Don't compress small responses
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            GZIPOutputStream gzip = new GZIPOutputStream(bos);
            gzip.write(original);
            gzip.finish();
            gzip.close();
            byte[] compressed = bos.toByteArray();
            response.Content(compressed);
            response.header("Content-Encoding", "gzip");
        } catch (Exception e) {
            logger.log(Level.FINE, "Gzip compression failed, sending uncompressed", e);
        }
    }

    private static boolean shouldCompress(Response response) {
        // Don't compress chunked responses (would need streaming gzip)
        if (response.isChunked()) {
            return false;
        }
        String ct = response.getContentType();
        if (ct == null) {
            return false;
        }
        ct = ct.toLowerCase(Locale.ROOT);
        // Compress text, JSON, XML, JavaScript, CSS, HTML, SVG, and font formats
        return ct.contains("text/")
            || ct.contains("/json")
            || ct.contains("+xml")
            || ct.contains("/xml")
            || ct.contains("javascript")
            || ct.contains("/css")
            || ct.contains("/html")
            || ct.contains("/svg")
            || ct.contains("application/x-www-form-urlencoded");
    }
}
