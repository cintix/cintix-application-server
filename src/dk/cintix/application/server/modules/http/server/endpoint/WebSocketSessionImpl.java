package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.modules.http.server.services.domain.models.WebSocketSession;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * WebSocket session implementation wrapping a SocketChannel.
 *
 * @author cix
 */
public class WebSocketSessionImpl implements WebSocketSession.SocketChannelWriter {

    private final SocketChannel channel;
    private final SelectionKey key;
    private final WebSocketSession session;
    private final Deque<byte[]> outgoingFrames = new ArrayDeque<>();
    private ByteBuffer currentFrame;
    private volatile boolean closeFrameSent;

    public WebSocketSessionImpl(SocketChannel channel, SelectionKey key, WebSocketSession session) {
        this.channel = channel;
        this.key = key;
        this.session = session;
        this.session.setWriter(this);
    }

    public WebSocketSession getSession() {
        return session;
    }

    public SelectionKey getKey() {
        return key;
    }

    public boolean hasOutgoingFrames() {
        synchronized (outgoingFrames) {
            return !outgoingFrames.isEmpty();
        }
    }

    public boolean isCloseFrameSent() {
        return closeFrameSent;
    }

    @Override
    public void enqueueText(String text) {
        enqueue(WebSocketFrame.encodeText(text));
    }

    @Override
    public void enqueueBinary(byte[] data) {
        enqueue(WebSocketFrame.encodeBinary(data));
    }

    @Override
    public void enqueuePing() {
        enqueue(WebSocketFrame.encodePing());
    }

    @Override
    public void enqueueClose(int statusCode, String reason) {
        enqueue(WebSocketFrame.encodeClose(statusCode, reason));
        closeFrameSent = true;
    }

    private void enqueue(byte[] frame) {
        synchronized (outgoingFrames) {
            outgoingFrames.addLast(frame);
            try {
                key.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
            } catch (CancelledKeyException e) {
                // Session is already closed; the frame has nowhere to go
            }
        }
        key.selector().wakeup();
    }

    public int writePending() throws IOException {
        int written = 0;
        while (true) {
            if (currentFrame == null) {
                synchronized (outgoingFrames) {
                    byte[] frame = outgoingFrames.pollFirst();
                    if (frame == null) {
                        key.interestOps(SelectionKey.OP_READ);
                        return written;
                    }
                    currentFrame = ByteBuffer.wrap(frame);
                }
            }
            int count = channel.write(currentFrame);
            if (count == 0) {
                // Non-blocking channel's send buffer is full: leave OP_WRITE
                // registered and resume from the same position on the next tick.
                key.interestOps(SelectionKey.OP_READ | SelectionKey.OP_WRITE);
                return written;
            }
            written += count;
            if (!currentFrame.hasRemaining()) {
                currentFrame = null;
            }
        }
    }
}
