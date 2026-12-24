package dk.cintix.application.server.web;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.http.server.endpoint.MimeTypes;
import java.util.Locale;

public class MimeTypesTest {

    public void runAll() {
        contentType_resolvesKnownTypeCaseInsensitive();
        contentType_returnsDefaultForUnknownOrNull();
        contentType_usesRootLocaleNotDefault();
    }

    public void contentType_usesRootLocaleNotDefault() {
        // Arrange — Turkish default locale maps 'I' to a dotless 'ı'
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));

            // Act
            String contentType = MimeTypes.ContentType("GIF");

            // Assert — lookup must use Locale.ROOT, not the JVM default
            TestSupport.assertEquals("image/gif", contentType,
                    "Extension lookup must be immune to the default locale");
        } finally {
            Locale.setDefault(previous);
        }
    }

    public void contentType_resolvesKnownTypeCaseInsensitive() {
        // Arrange
        String ext = "JSON";

        // Act
        String contentType = MimeTypes.ContentType(ext);

        // Assert
        TestSupport.assertEquals("application/json", contentType, "Known extension lookup failed");
    }

    public void contentType_returnsDefaultForUnknownOrNull() {
        // Arrange
        String unknown = "unknownext";

        // Act
        String unknownType = MimeTypes.ContentType(unknown);
        String nullType = MimeTypes.ContentType(null);

        // Assert
        TestSupport.assertEquals("application/octet-stream", unknownType, "Unknown extension fallback failed");
        TestSupport.assertEquals("application/octet-stream", nullType, "Null extension fallback failed");
    }
}
