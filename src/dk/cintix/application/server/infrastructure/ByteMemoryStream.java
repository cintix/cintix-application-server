package dk.cintix.application.server.infrastructure;

import java.io.ByteArrayOutputStream;

/**
 *
 * @author cix
 */
public class ByteMemoryStream {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    public void writeBytes(byte[] content) {
        if (content == null || content.length == 0) {
            return;
        }
        out.write(content, 0, content.length);
    }

    public byte[] toByteArray() {
        return out.toByteArray();
    }

}
