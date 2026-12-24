package dk.cintix.application.server.infrastructure;

import dk.cintix.application.server.TestSupport;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class LogTest {

    public void runAll() throws Exception {
        warn_usesStandardLevelTag();
        log_writesUtf8RegardlessOfPlatformCharset();
    }

    public void log_writesUtf8RegardlessOfPlatformCharset() throws Exception {
        // Arrange
        File temp = File.createTempFile("cintix-log-utf8-test", ".log");
        Log log = new Log(temp.getAbsolutePath());
        String message = "æøå-日本語";

        // Act
        log.log(message);
        String content = new String(Files.readAllBytes(temp.toPath()), StandardCharsets.UTF_8);
        temp.delete();

        // Assert
        TestSupport.assertTrue(content.contains(message),
                "Log must write UTF-8 bytes, got: " + content);
    }

    public void warn_usesStandardLevelTag() throws Exception {
        // Arrange
        File temp = File.createTempFile("cintix-log-test", ".log");
        Log log = new Log(temp.getAbsolutePath());

        // Act
        log.warn("warning-message");
        String content = new String(Files.readAllBytes(temp.toPath()), StandardCharsets.UTF_8);
        temp.delete();

        // Assert
        TestSupport.assertTrue(content.contains("[WARN]"),
                "warn must use the WARN level tag: " + content);
        TestSupport.assertFalse(content.contains("WARRING"),
                "misspelled level tag must not be used: " + content);
    }
}
