package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/**
 * Guards the response header block.
 *
 * <p>The charset used to be appended by four independent {@code if}s that each
 * matched a substring of the content type and appended unconditionally, so a
 * caller-supplied {@code charset} could end up in the header twice.</p>
 */
public class ResponseHeaderTest {

    public void runAll() {
        build_contentTypeGetsOneCharset();
        build_callerSuppliedCharsetIsNotDuplicated();
        build_callerSuppliedCharsetIsPreserved();
        build_nonTextContentTypeGetsNoCharset();
        build_payloadTooLargeHasReasonPhrase();
        build_headerInjectionIsStripped();
        build_methodNotAllowedHasReasonPhrase();
        build_lowercaseContentTypeHeaderIsNotDuplicated();
        data_usesUtf8AndLengthCountsBytes();
        model_contentTypeLookupIsCaseInsensitive();
        copy_returnsIndependentHeaderMapAndBody();
        getContextGenerators_isUnmodifiable();
        build_headersAreUtf8Encoded();
    }

    public void getContextGenerators_isUnmodifiable() {
        // Arrange — the generator registry must only change via registration
        boolean threw = false;

        // Act
        try {
            Response.getContextGenerators().put("application/x-test", null);
        } catch (UnsupportedOperationException e) {
            threw = true;
        }

        // Assert
        TestSupport.assertTrue(threw, "getContextGenerators must return an unmodifiable view");
    }

    public void build_headersAreUtf8Encoded() {
        // Arrange — a non-ASCII header value
        Response response = new Response().OK().header("X-Name", "æøå").data("x");

        // Act
        byte[] raw = response.build();
        String decoded = new String(raw, StandardCharsets.UTF_8);
        String headers = decoded.substring(0, decoded.indexOf("\r\n\r\n"));

        // Assert — the header block is encoded as UTF-8, not platform default
        TestSupport.assertTrue(headers.contains("X-Name: æøå"),
                "Header value must be encoded as UTF-8: " + headers);
    }

    public void build_headerInjectionIsStripped() {
        // Arrange — attacker-controlled text trying to smuggle headers
        Response response = new Response().OK()
                .header("X-Test", "value\r\nSet-Cookie: evil=1")
                .Location("/next\r\nX-Injected: yes")
                .ContentType("text/plain\r\nX-Evil: 1")
                .data("ok");

        // Act
        String raw = new String(response.build(), java.nio.charset.StandardCharsets.UTF_8);
        String headers = raw.substring(0, raw.indexOf("\r\n\r\n"));

        // Assert — no smuggled header line survives as its own line
        for (String line : headers.split("\r\n")) {
            TestSupport.assertFalse(line.startsWith("Set-Cookie"), "Header value injected a new header: " + line);
            TestSupport.assertFalse(line.startsWith("X-Injected"), "Location injected a new header: " + line);
            TestSupport.assertFalse(line.startsWith("X-Evil"), "ContentType injected a new header: " + line);
        }
        TestSupport.assertTrue(headers.contains("X-Test: valueSet-Cookie: evil=1"),
                "CR/LF should be stripped, keeping the value on one line: " + headers);
    }

    public void build_methodNotAllowedHasReasonPhrase() {
        // Arrange
        Response response = new Response().MethodNotAllowed();

        // Act
        String statusLine = new String(response.build()).split("\r\n")[0];

        // Assert
        TestSupport.assertEquals("HTTP/1.1 405 Method Not Allowed", statusLine,
                "405 status line wrong");
    }

    public void data_usesUtf8AndLengthCountsBytes() {
        // Arrange — multi-byte characters whose byte length differs from char count
        String text = "æøå-日本語";
        Response response = new Response().OK().ContentType("text/plain").data(text);

        // Act
        byte[] raw = response.build();
        String rawText = new String(raw, java.nio.charset.StandardCharsets.ISO_8859_1);
        int split = rawText.indexOf("\r\n\r\n");
        String headers = rawText.substring(0, split);
        byte[] body = new byte[raw.length - split - 4];
        System.arraycopy(raw, split + 4, body, 0, body.length);
        String decoded = new String(body, java.nio.charset.StandardCharsets.UTF_8);

        // Assert — body is UTF-8 and Content-Length is byte length
        TestSupport.assertEquals(text, decoded, "Response body must be UTF-8 encoded");
        TestSupport.assertTrue(headers.contains("Content-Length: " + body.length),
                "Content-Length must equal UTF-8 byte length. Headers: " + headers);
    }

    private static String headersOf(Response response) {
        byte[] raw = response.build();
        String text = new String(raw);
        int headerEnd = text.indexOf("\r\n\r\n");
        return headerEnd == -1 ? text : text.substring(0, headerEnd);
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = haystack.indexOf(needle);
        while (index != -1) {
            count++;
            index = haystack.indexOf(needle, index + needle.length());
        }
        return count;
    }

    public void build_contentTypeGetsOneCharset() {
        // Arrange
        Response response = new Response().OK().ContentType("application/json").data("{}");

        // Act
        String headers = headersOf(response);

        // Assert — exactly one charset on every text-ish content type
        TestSupport.assertEquals(1, countOccurrences(headers.toLowerCase(), "charset=utf-8"),
                "application/json should carry exactly one charset. Headers: " + headers);

        Response html = new Response().OK().ContentType("text/html").data("<p>x</p>");
        Response plain = new Response().OK().ContentType("text/plain").data("x");
        Response css = new Response().OK().ContentType("text/css").data("body{}");
        TestSupport.assertEquals(1, countOccurrences(headersOf(html).toLowerCase(), "charset=utf-8"),
                "text/html should carry exactly one charset");
        TestSupport.assertEquals(1, countOccurrences(headersOf(plain).toLowerCase(), "charset=utf-8"),
                "text/plain should carry exactly one charset");
        TestSupport.assertEquals(1, countOccurrences(headersOf(css).toLowerCase(), "charset=utf-8"),
                "text/css should carry exactly one charset");
    }

    public void build_callerSuppliedCharsetIsNotDuplicated() {
        // Arrange — a caller who set the charset themselves
        Response response = new Response().OK()
                .ContentType("application/json; charset=utf-8")
                .data("{}");

        // Act
        String headers = headersOf(response);

        // Assert — the old code appended a second charset here
        TestSupport.assertEquals(1, countOccurrences(headers.toLowerCase(), "charset"),
                "Caller-supplied charset must not be duplicated. Headers: " + headers);
    }

    public void build_callerSuppliedCharsetIsPreserved() {
        // Arrange — the caller asked for something other than UTF-8
        Response response = new Response().OK()
                .ContentType("text/html; charset=iso-8859-1")
                .data("<p>x</p>");

        // Act
        String headers = headersOf(response);

        // Assert — their choice wins; we must not override or double it
        TestSupport.assertTrue(headers.toLowerCase().contains("charset=iso-8859-1"),
                "Caller charset was dropped. Headers: " + headers);
        TestSupport.assertFalse(headers.toLowerCase().contains("charset=utf-8"),
                "Server must not add utf-8 over a caller-supplied charset. Headers: " + headers);
    }

    public void build_nonTextContentTypeGetsNoCharset() {
        // Arrange
        Response response = new Response().OK().ContentType("image/png").Content(new byte[]{1, 2, 3});

        // Act
        String headers = headersOf(response);

        // Assert — binary types must not claim a charset
        TestSupport.assertFalse(headers.toLowerCase().contains("charset"),
                "image/png should not carry a charset. Headers: " + headers);
    }

    public void build_payloadTooLargeHasReasonPhrase() {
        // Arrange
        Response response = new Response().PayloadTooLarge().data("too big");

        // Act
        String statusLine = new String(response.build()).split("\r\n")[0];

        // Assert — a bare "413 Status" is not a valid reason phrase
        TestSupport.assertEquals("HTTP/1.1 413 Payload Too Large", statusLine,
                "413 status line wrong");
    }

    public void model_contentTypeLookupIsCaseInsensitive() {
        // Arrange — a mixed-case content type must still select the JSON generator
        Response response = new Response().OK().ContentType("Application/JSON")
                .model(Collections.singletonMap("a", "b"));

        // Act
        String body = new String(response.getContent(), StandardCharsets.UTF_8);

        // Assert
        TestSupport.assertTrue(body.contains("\"a\":\"b\""),
                "Mixed-case application/json must use the JSON generator, got: " + body);
        TestSupport.assertEquals("Application/JSON", response.getContentType(),
                "Recognised content type must not be replaced by the fallback");
    }

    public void copy_returnsIndependentHeaderMapAndBody() {
        // Arrange
        Response original = new Response().OK().ContentType("text/plain")
                .header("X-Trace", "one").data("payload");

        // Act
        Response copy = original.copy();
        copy.header("X-Trace", "two").header("X-Only-Copy", "yes");

        // Assert — mutating the copy leaves the original untouched
        String originalHeaders = headersOf(original);
        String copyHeaders = headersOf(copy);
        TestSupport.assertTrue(originalHeaders.contains("X-Trace: one"),
                "Original header must be preserved: " + originalHeaders);
        TestSupport.assertFalse(originalHeaders.contains("X-Only-Copy"),
                "Copy-only header must not leak into original: " + originalHeaders);
        TestSupport.assertTrue(copyHeaders.contains("X-Trace: two"),
                "Copy header must be independent: " + copyHeaders);
        TestSupport.assertEquals(200, copy.getStatus(), "Status must be copied");
        TestSupport.assertEquals("payload", new String(copy.getContent(), StandardCharsets.UTF_8),
                "Body must be copied");
    }

    public void build_lowercaseContentTypeHeaderIsNotDuplicated() {
        // Arrange — a legal case variant of an existing header name
        Response response = new Response().OK()
                .header("content-type", "application/xml")
                .header("connection", "keep-alive")
                .data("<x/>");

        // Act
        String headers = headersOf(response);

        // Assert — exactly one Content-Type and one Connection header are emitted
        TestSupport.assertEquals(1, countOccurrences(headers.toLowerCase(), "content-type"),
                "Content-Type must not be emitted twice. Headers: " + headers);
        TestSupport.assertTrue(headers.contains("content-type: application/xml"),
                "Caller-supplied Content-Type header must be preserved. Headers: " + headers);
        TestSupport.assertFalse(headers.contains("application/json"),
                "Default Content-Type must not override caller-supplied header. Headers: " + headers);
        TestSupport.assertEquals(1, countOccurrences(headers.toLowerCase(), "connection"),
                "Connection must not be emitted twice. Headers: " + headers);
    }
}
