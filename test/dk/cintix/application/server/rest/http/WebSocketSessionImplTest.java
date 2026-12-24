package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.http.server.endpoint.WebSocketSessionImpl;
import dk.cintix.application.server.modules.http.server.services.domain.models.WebSocketSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.SelectorProvider;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * A WebSocket frame larger than the socket send buffer must not spin the event
 * loop: a zero-byte non-blocking write returns so the selector can tick again,
 * and the next call resumes the same frame where it stopped.
 */
public class WebSocketSessionImplTest {

    public void runAll() {
        writePending_zeroByteWrite_doesNotSpinAndResumesRemainingBytes();
        enqueueRaw_isWrittenAheadOfFrames();
        enqueueFromOtherThread_signalsWithoutMutatingInterestOps();
    }

    public void enqueueFromOtherThread_signalsWithoutMutatingInterestOps() {
        // Arrange — a session with a write signal that hands work to the selector thread
        Selector selector = null;
        try {
            selector = Selector.open();
            java.nio.channels.SocketChannel keyChannel = java.nio.channels.SocketChannel.open();
            keyChannel.configureBlocking(false);
            SelectionKey key = keyChannel.register(selector, SelectionKey.OP_READ);
            FakeSocketChannel channel = new FakeSocketChannel();
            WebSocketSession session = new WebSocketSession("ws-3", "127.0.0.1:0");
            final java.util.List<WebSocketSessionImpl> signaled = new java.util.concurrent.CopyOnWriteArrayList<>();
            final WebSocketSessionImpl impl = new WebSocketSessionImpl(channel, key, session,
                    new WebSocketSessionImpl.WriteSignal() {
                        @Override
                        public void onWriteQueued(WebSocketSessionImpl queued) {
                            signaled.add(queued);
                        }
                    });

            // Act — a broadcast enqueues from a non-selector thread
            Thread producer = new Thread(new Runnable() {
                @Override
                public void run() {
                    impl.enqueueText("hello");
                }
            });
            producer.start();
            producer.join();

            // Assert — the signal queues the work; interestOps is untouched
            TestSupport.assertEquals(1, signaled.size(), "Write signal must be notified once");
            TestSupport.assertTrue(signaled.get(0) == impl, "Signal must receive the queued session");
            TestSupport.assertEquals(SelectionKey.OP_READ, key.interestOps(),
                    "Enqueue must not mutate interestOps off the selector thread");

            // Act — the selector thread applies pending writes
            for (WebSocketSessionImpl queued : signaled) {
                queued.enableWriteInterest();
            }

            // Assert
            TestSupport.assertEquals(SelectionKey.OP_READ | SelectionKey.OP_WRITE, key.interestOps(),
                    "Selector thread must enable write interest");
            selector.close();
        } catch (Exception e) {
            throw new RuntimeException("enqueueFromOtherThread_signalsWithoutMutatingInterestOps failed", e);
        } finally {
            if (selector != null) {
                try {
                    selector.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    public void enqueueRaw_isWrittenAheadOfFrames() {
        // Arrange
        Selector selector = null;
        try {
            selector = Selector.open();
            java.nio.channels.SocketChannel keyChannel = java.nio.channels.SocketChannel.open();
            keyChannel.configureBlocking(false);
            SelectionKey key = keyChannel.register(selector, SelectionKey.OP_READ);
            FakeSocketChannel channel = new FakeSocketChannel();
            WebSocketSession session = new WebSocketSession("ws-2", "127.0.0.1:0");
            WebSocketSessionImpl impl = new WebSocketSessionImpl(channel, key, session);

            impl.enqueueRaw("HTTP/1.1 101 Switching Protocols\r\n\r\n"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            impl.enqueueText("hello");

            // Act
            channel.writeResults.add(Integer.MAX_VALUE);
            channel.writeResults.add(Integer.MAX_VALUE);
            impl.writePending();

            // Assert — the handshake must precede the first frame
            String written = new String(channel.captured.toByteArray(),
                    java.nio.charset.StandardCharsets.UTF_8);
            TestSupport.assertTrue(written.startsWith("HTTP/1.1 101 Switching Protocols\r\n\r\n"),
                    "Handshake bytes must be written first, got: " + written);
            TestSupport.assertTrue(written.endsWith("hello"),
                    "Frame must follow the handshake, got: " + written);
            TestSupport.assertEquals(SelectionKey.OP_READ, key.interestOps(),
                    "Key should drop OP_WRITE once the queue is empty");
            selector.close();
        } catch (Exception e) {
            throw new RuntimeException("enqueueRaw_isWrittenAheadOfFrames failed", e);
        } finally {
            if (selector != null) {
                try {
                    selector.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    public void writePending_zeroByteWrite_doesNotSpinAndResumesRemainingBytes() {
        // Arrange
        Selector selector = null;
        try {
            selector = Selector.open();
            // A real key is required for interestOps(); the channel it belongs
            // to is never used — writes go to the scripted fake.
            java.nio.channels.SocketChannel keyChannel = java.nio.channels.SocketChannel.open();
            keyChannel.configureBlocking(false);
            SelectionKey key = keyChannel.register(selector, SelectionKey.OP_READ);
            FakeSocketChannel channel = new FakeSocketChannel();
            WebSocketSession session = new WebSocketSession("ws-1", "127.0.0.1:0");
            WebSocketSessionImpl impl = new WebSocketSessionImpl(channel, key, session);

            impl.enqueueText("hello"); // 2-byte header + 5-byte payload = 7 bytes
            int frameSize = 7;

            // Act — first write returns 0 (send buffer full)
            channel.writeResults.add(0);
            int first = impl.writePending();

            // Assert — no spin, nothing written, still interested in writing
            TestSupport.assertEquals(0, first, "Zero-byte write should return without spinning");
            TestSupport.assertEquals(0, channel.bytesWritten, "Nothing should be written yet");
            TestSupport.assertEquals(SelectionKey.OP_READ | SelectionKey.OP_WRITE,
                    key.interestOps(), "Key should remain writable until the frame is flushed");

            // Act — next tick: 3 bytes, then 4 bytes
            channel.writeResults.add(3);
            channel.writeResults.add(4);
            int second = impl.writePending();

            // Assert — same frame resumed and fully flushed
            TestSupport.assertEquals(frameSize, second, "Remaining bytes of the frame should be written");
            TestSupport.assertEquals(frameSize, channel.bytesWritten, "Whole frame should be on the wire");
            TestSupport.assertEquals(SelectionKey.OP_READ, key.interestOps(),
                    "Key should drop OP_WRITE once the queue is empty");

            selector.close();
        } catch (Exception e) {
            throw new RuntimeException("writePending_zeroByteWrite_doesNotSpinAndResumesRemainingBytes failed", e);
        } finally {
            if (selector != null) {
                try {
                    selector.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * Non-blocking channel whose write() results are scripted by the test;
     * returns 0 when the script runs out to model a full send buffer.
     */
    private static class FakeSocketChannel extends SocketChannel {

        final Deque<Integer> writeResults = new ArrayDeque<>();
        final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        int bytesWritten = 0;

        FakeSocketChannel() {
            super(SelectorProvider.provider());
        }

        @Override
        public int read(ByteBuffer dst) {
            return 0;
        }

        @Override
        public int write(ByteBuffer src) {
            if (src.remaining() == 0) {
                return 0;
            }
            Integer scripted = writeResults.pollFirst();
            int n = scripted == null ? 0 : Math.min(scripted, src.remaining());
            if (n > 0) {
                int start = src.position();
                byte[] chunk = new byte[n];
                ByteBuffer duplicate = src.duplicate();
                duplicate.position(start);
                duplicate.get(chunk);
                captured.write(chunk, 0, n);
                src.position(start + n);
                bytesWritten += n;
            }
            return n;
        }

        @Override
        public long read(ByteBuffer[] dsts, int offset, int length) {
            return 0;
        }

        @Override
        public long write(ByteBuffer[] srcs, int offset, int length) {
            long total = 0;
            for (int i = offset; i < offset + length; i++) {
                total += write(srcs[i]);
            }
            return total;
        }

        @Override
        public SocketChannel bind(SocketAddress local) {
            return this;
        }

        @Override
        public SocketChannel shutdownInput() {
            return this;
        }

        @Override
        public SocketChannel shutdownOutput() {
            return this;
        }

        @Override
        public java.net.Socket socket() {
            return null;
        }

        @Override
        public boolean isConnected() {
            return true;
        }

        @Override
        public boolean isConnectionPending() {
            return false;
        }

        @Override
        public boolean connect(SocketAddress remote) {
            return true;
        }

        @Override
        public boolean finishConnect() {
            return true;
        }

        @Override
        public SocketAddress getRemoteAddress() {
            return null;
        }

        @Override
        public SocketAddress getLocalAddress() {
            return null;
        }

        @Override
        public <T> T getOption(java.net.SocketOption<T> name) {
            return null;
        }

        @Override
        public <T> SocketChannel setOption(java.net.SocketOption<T> name, T value) {
            return this;
        }

        @Override
        public java.util.Set<java.net.SocketOption<?>> supportedOptions() {
            return java.util.Collections.emptySet();
        }

        @Override
        protected void implCloseSelectableChannel() {
        }

        @Override
        protected void implConfigureBlocking(boolean block) {
        }
    }
}
