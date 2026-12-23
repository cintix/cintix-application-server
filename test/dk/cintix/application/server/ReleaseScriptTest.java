package dk.cintix.application.server;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Guards the release pipeline.
 *
 * <p>Until 3.5 the script built the jar <em>before</em> writing the new version
 * into {@code Response.java}, so every shipped artifact announced the previous
 * release in its {@code Server:} header — the 3.4.0 jar said {@code CAS)/3.3}.
 * Nothing in the test suite could see that, because the source tree was
 * consistent by the time the script finished.</p>
 */
public class ReleaseScriptTest {

    public void runAll() {
        releaseScript_writesVersionBeforeBuilding();
        releaseScript_doesNotSwallowPushFailures();
        releaseScript_githubTitleUsesShortTitle();
        releaseScript_recentReleasesCompact();
        releaseScript_rejectsTooLongTitle();
        builtJar_serverHeaderMatchesSource();
    }

    private static File projectRoot() {
        File dir = new File(".").getAbsoluteFile();
        while (dir != null) {
            if (new File(dir, "release.sh").isFile() && new File(dir, ".releases").isFile()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        return null;
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    public void releaseScript_writesVersionBeforeBuilding() {
        // Arrange
        File root = projectRoot();
        TestSupport.assertTrue(root != null, "Could not locate release.sh from the working directory");

        try {
            String script = read(new File(root, "release.sh"));

            // Act — compare the step order inside main(), and confirm the
            // version step still rewrites the header that ships
            int versionStep = script.indexOf("\n    update_response_version\n");
            int buildStep = script.indexOf("\n    build_jar\n");
            TestSupport.assertTrue(script.contains("Cintix-Application-Server(CAS)"),
                    "release.sh no longer rewrites the Server: header version");

            // Assert
            TestSupport.assertTrue(versionStep != -1, "update_response_version is no longer called from main()");
            TestSupport.assertTrue(buildStep != -1, "build_jar is no longer called from main()");
            TestSupport.assertTrue(versionStep < buildStep,
                    "update_response_version must run before build_jar, otherwise the jar "
                    + "embeds the previous release's version in its Server: header");
        } catch (Exception e) {
            throw new RuntimeException("releaseScript_writesVersionBeforeBuilding failed", e);
        }
    }

    public void releaseScript_doesNotSwallowPushFailures() {
        // Arrange
        File root = projectRoot();
        TestSupport.assertTrue(root != null, "Could not locate release.sh from the working directory");

        try {
            String script = read(new File(root, "release.sh"));

            // Act — isolate the line that publishes the release commit
            int pushIndex = script.indexOf("git push origin main");
            TestSupport.assertTrue(pushIndex != -1, "release.sh no longer pushes main");

            int lineEnd = script.indexOf('\n', pushIndex);
            String pushLine = script.substring(pushIndex, lineEnd == -1 ? script.length() : lineEnd);

            // Assert — a swallowed error let the tag and the GitHub release be
            // published while the commit never reached the remote.
            TestSupport.assertFalse(pushLine.contains("2>/dev/null"),
                    "release.sh hides git push errors: " + pushLine);
            TestSupport.assertFalse(pushLine.contains("|| true"),
                    "release.sh ignores a failed git push: " + pushLine);
        } catch (Exception e) {
            throw new RuntimeException("releaseScript_doesNotSwallowPushFailures failed", e);
        }
    }

    public void releaseScript_githubTitleUsesShortTitle() {
        // Arrange
        File root = projectRoot();
        TestSupport.assertTrue(root != null, "Could not locate release.sh from the working directory");

        try {
            String script = read(new File(root, "release.sh"));

            // Act
            String titleLine = "--title \"v$NEW_VERSION — $RELEASE_TITLE\"";

            // Assert — the long description belongs in the body, never the title
            TestSupport.assertTrue(script.contains(titleLine),
                    "GitHub release title must be the short title: " + titleLine);
            TestSupport.assertFalse(script.contains("--title \"v$NEW_VERSION — $RELEASE_DESC\""),
                    "GitHub release title must not use the full description");
            TestSupport.assertTrue(script.contains("validate_title"),
                    "release.sh must enforce the short title limit");
        } catch (Exception e) {
            throw new RuntimeException("releaseScript_githubTitleUsesShortTitle failed", e);
        }
    }

    public void releaseScript_recentReleasesCompact() {
        // Arrange
        File root = projectRoot();
        TestSupport.assertTrue(root != null, "Could not locate release.sh from the working directory");

        try {
            File fixture = File.createTempFile("releases-fixture", ".txt");
            fixture.deleteOnExit();
            String content = "# comment\n"
                    + "9.9.9 | 2026-12-23 | minor | Current | should not show\n"
                    + "3.6.1 | 2026-12-19 | bugfix | Legacy four-field description\n"
                    + "3.6.0 | 2026-11-02 | minor | Chunked bodies | details\n"
                    + "3.5.0 | 2026-09-27 | minor | Request parsing | details\n"
                    + "3.4.0 | 2026-09-26 | minor | Old one | details\n";
            Files.write(fixture.toPath(), content.getBytes(StandardCharsets.UTF_8));

            // Act — source the script and call only the rendering helper
            Result result = runBash(
                    "source \"$1\"; RELEASES_FILE=\"$2\"; NEW_VERSION=\"9.9.9\"; recent_releases",
                    new File(root, "release.sh").getAbsolutePath(),
                    fixture.getAbsolutePath());

            // Assert
            TestSupport.assertEquals(0, result.exitCode, "recent_releases failed: " + result.output);
            TestSupport.assertFalse(result.output.contains("\\n"),
                    "Recent releases must not contain literal newline escapes: " + result.output);
            String[] lines = result.output.trim().split("\n");
            TestSupport.assertEquals(3, lines.length,
                    "Recent releases should list exactly 3 previous releases: " + result.output);
            TestSupport.assertEquals("- **v3.6.1** (bugfix): Legacy four-field description", lines[0],
                    "Legacy 4-field entry should still render its description");
            TestSupport.assertEquals("- **v3.6.0** (minor): Chunked bodies", lines[1],
                    "New entry should render its short title only");
            TestSupport.assertEquals("- **v3.5.0** (minor): Request parsing", lines[2],
                    "Third previous release should be listed");
            TestSupport.assertFalse(result.output.contains("9.9.9"),
                    "Current release must not be listed under Recent releases");
            TestSupport.assertFalse(result.output.contains("3.4.0"),
                    "Only the 3 previous releases should be listed");
        } catch (Exception e) {
            throw new RuntimeException("releaseScript_recentReleasesCompact failed", e);
        }
    }

    public void releaseScript_rejectsTooLongTitle() {
        // Arrange
        File root = projectRoot();
        TestSupport.assertTrue(root != null, "Could not locate release.sh from the working directory");

        try {
            StringBuilder title = new StringBuilder();
            for (int i = 0; i < 61; i++) {
                title.append('x');
            }

            // Act
            Result result = runBash(
                    "source \"$1\"; RELEASE_TITLE=\"$2\"; validate_title",
                    new File(root, "release.sh").getAbsolutePath(),
                    title.toString());

            // Assert
            TestSupport.assertTrue(result.exitCode != 0,
                    "A title over 60 characters must be rejected: " + result.output);
            TestSupport.assertTrue(result.output.contains("max 60"),
                    "Rejection should explain the 60-character limit: " + result.output);
        } catch (Exception e) {
            throw new RuntimeException("releaseScript_rejectsTooLongTitle failed", e);
        }
    }

    private static final class Result {
        final int exitCode;
        final String output;

        Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private static Result runBash(String command, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("bash");
        cmd.add("-c");
        cmd.add(command);
        cmd.add("release-test");
        for (String arg : args) {
            cmd.add(arg);
        }

        Process process = new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = process.getInputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
        }
        int exitCode = process.waitFor();
        return new Result(exitCode, new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    public void builtJar_serverHeaderMatchesSource() {
        // Arrange — only meaningful once `ant jar-with-dependencies` has run
        File root = projectRoot();
        TestSupport.assertTrue(root != null, "Could not locate the project root");

        File jar = new File(root, "dist/cintix-application-server-all.jar");
        File responseSource = new File(root,
                "src/dk/cintix/application/server/modules/http/server/services/domain/models/Response.java");
        if (!jar.isFile() || responseSource.lastModified() > jar.lastModified()) {
            // Either nothing has been built or the artifact predates the source
            // it came from — an out-of-date jar is not evidence of a bug, so
            // the ordering test above is the guard that always applies.
            return;
        }

        try {
            String sourceVersion = readSourceVersion(root);
            byte[] classBytes = readZipEntry(jar,
                    "dk/cintix/application/server/modules/http/server/services/domain/models/Response.class");
            TestSupport.assertTrue(classBytes != null, "Response.class missing from the built jar");

            // Act — the version string is a constant in the class pool
            String pool = new String(classBytes, StandardCharsets.ISO_8859_1);
            String marker = "Cintix-Application-Server(CAS)/";

            // Assert
            TestSupport.assertTrue(pool.contains(marker + sourceVersion),
                    "Built jar does not carry version " + sourceVersion
                    + " — it was built from stale sources. Rebuild and release again.");
        } catch (Exception e) {
            throw new RuntimeException("builtJar_serverHeaderMatchesSource failed", e);
        }
    }

    private static String readSourceVersion(File root) throws Exception {
        File response = new File(root,
                "src/dk/cintix/application/server/modules/http/server/services/domain/models/Response.java");
        String text = read(response);
        String marker = "Cintix-Application-Server(CAS)/";
        int start = text.indexOf(marker);
        TestSupport.assertTrue(start != -1, "Server: header version not found in Response.java");
        start += marker.length();
        int end = start;
        while (end < text.length() && (Character.isDigit(text.charAt(end)) || text.charAt(end) == '.')) {
            end++;
        }
        return text.substring(start, end);
    }

    private static byte[] readZipEntry(File zipFile, String entryName) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new FileInputStream(zipFile))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.getName().equals(entryName)) {
                    continue;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = zip.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                }
                return out.toByteArray();
            }
        }
        return null;
    }
}
