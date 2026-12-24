package dk.cintix.application.server.modules.http.server.endpoint;

import java.io.File;
import java.io.IOException;

/**
 * Resolves a requested static-file path to a canonical {@link File} confined to
 * the document root.
 *
 * <p>Callers must read the returned canonical file rather than re-joining the
 * raw request path: otherwise a symlink swapped in between the jail check and
 * the read can redirect the read outside the root.</p>
 */
public final class StaticFileResolver {

    private StaticFileResolver() {
    }

    /**
     * @return the canonical file when it exists, is a regular file, and stays
     *         inside {@code root}; otherwise {@code null}
     */
    public static File resolve(String root, String name) {
        if (root == null || name == null) {
            return null;
        }
        try {
            File jailedRoot = new File(root).getCanonicalFile();
            File candidate = new File(jailedRoot, name).getCanonicalFile();
            String rootPath = jailedRoot.getPath();
            String candidatePath = candidate.getPath();
            if (!candidatePath.equals(rootPath)
                    && !candidatePath.startsWith(rootPath + File.separator)) {
                return null;
            }
            if (!candidate.exists() || !candidate.isFile()) {
                return null;
            }
            return candidate;
        } catch (IOException e) {
            return null;
        }
    }
}
