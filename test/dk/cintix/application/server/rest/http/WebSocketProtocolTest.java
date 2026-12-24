package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.OnError;
import dk.cintix.application.server.infrastructure.annotations.OnMessage;
import dk.cintix.application.server.infrastructure.annotations.OnOpen;
import dk.cintix.application.server.modules.http.server.endpoint.InternalClientSession;
import dk.cintix.application.server.modules.http.server.endpoint.WebSocketFrame;
import dk.cintix.application.server.modules.http.server.endpoint.WebSocketSessionImpl;
import dk.cintix.application.server.modules.http.server.services.WebSocketService;
import dk.cintix.application.server.modules.http.server.services.domain.models.WebSocketSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.SelectorProvider;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Guards RFC 6455 enforcement: masking, control-frame constraints, reserved
 * bits, payload limits, fragmentation assembly, buffer growth, handler
 * inheritance and protocol-error close behaviour.
 */
public class WebSocketProtocolTest {

    public void runAll() throws Exception {
        parseFrames_unmasksAndRejectsUnmaskedWhenRequired();
        parseFrames_rejectsProtocolViolations();
        service_assemblesFragmentedTextFromInheritedHandler();
        service_growsBufferBeyondInitialCapacity();
        service_sendsClose1002OnProtocolError();
        service_closeFrameRemovesConnectionEntry();
        service_pingPongGoesThroughWriteQueue();
        service_routesTeardownThroughDisconnectHandler();
    }

    public void parseFrames_unmasksAndRejectsUnmaskedWhenRequired() {
        // Arrange
        byte[] text = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] frameBytes = clientFrame(true, WebSocketFrame.OP_TEXT, text);
        ByteBuffer masked = ByteBuffer.allocate(frameBytes.length);
        masked.put(frameBytes);

        // Act
        List<WebSocketFrame.Frame> frames = WebSocketFrame.parseFrames(masked, true);

        // Assert
        TestSupport.assertEquals(1, frames.size(), "should parse one frame");
        TestSupport.assertTrue(frames.get(0).masked, "frame should be marked masked");
        TestSupport.assertArrayEquals(text, frames.get(0).payload, "payload should be unmasked");

        // Act / Assert — a client frame without a mask is a protocol error
        byte[] unmaskedBytes = new byte[]{(byte) 0x81, 0x05, 'h', 'e', 'l', 'l', 'o'};
        ByteBuffer unmasked = ByteBuffer.allocate(unmaskedBytes.length);
        unmasked.put(unmaskedBytes);
        boolean rejected = false;
        try {
            WebSocketFrame.parseFrames(unmasked, true);
        } catch (WebSocketFrame.ProtocolException e) {
            rejected = true;
        }
        TestSupport.assertTrue(rejected, "unmasked client frame must be rejected");
    }

    public void parseFrames_rejectsProtocolViolations() {
        // RSV bits set
        assertProtocolError(new byte[]{(byte) 0xC1, 0x00}, "RSV bits");
        // Unknown opcode 0x3
        assertProtocolError(new byte[]{(byte) 0x83, 0x00}, "unknown opcode");
        // Fragmented ping (FIN clear on control frame)
        assertProtocolError(new byte[]{(byte) 0x09, 0x00}, "fragmented control frame");
        // Ping with payload > 125
        assertProtocolError(new byte[]{(byte) 0x89, 0x7E, 0x00, 0x7E}, "oversized control frame");
        // Control frames must not use the 126/127 extended length encodings
        assertProtocolError(new byte[]{(byte) 0x89, 0x7E, 0x00, 0x02}, "ping with 16-bit extended length");
        assertProtocolError(new byte[]{(byte) 0x89, 0x7F, 0x00, 0x00, 0x00, 0x00,
                0x00, 0x00, 0x00, 0x02}, "ping with 64-bit extended length");
        // Negative 64-bit length
        assertProtocolError(new byte[]{(byte) 0x82, (byte) 0xFF,
                (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF},
                "negative 64-bit length");
        // Payload larger than MAX_PAYLOAD_BYTES
        long tooBig = (long) WebSocketFrame.MAX_PAYLOAD_BYTES + 1;
        ByteBuffer oversized = ByteBuffer.allocate(10);
        oversized.put((byte) 0x82);
        oversized.put((byte) 0x7F);
        oversized.putLong(tooBig);
        boolean rejected = false;
        try {
            WebSocketFrame.parseFrames(oversized);
        } catch (WebSocketFrame.ProtocolException e) {
            rejected = e.getMessage().contains("too large");
        }
        TestSupport.assertTrue(rejected, "payload above MAX_PAYLOAD_BYTES must be rejected");
    }

    private static void assertProtocolError(byte[] raw, String what) {
        boolean rejected = false;
        try {
            ByteBuffer buffer = ByteBuffer.allocate(raw.length);
            buffer.put(raw);
            WebSocketFrame.parseFrames(buffer);
        } catch (WebSocketFrame.ProtocolException e) {
            rejected = true;
        }
        TestSupport.assertTrue(rejected, what + " must be rejected");
    }

    public void service_assemblesFragmentedTextFromInheritedHandler() throws Exception {
        // Arrange — handler methods live on the superclass
        WebSocketService service = new WebSocketService();
        ChildWsHandler handler = new ChildWsHandler();
        service.register("/ws", handler);
        Fixture fixture = new Fixture(service);

        // Act — start a text message, then finish it with a continuation frame
        fixture.send(clientFrame(false, WebSocketFrame.OP_TEXT, "hel".getBytes(StandardCharsets.UTF_8)));
        fixture.send(clientFrame(true, WebSocketFrame.OP_CONTINUATION, "lo".getBytes(StandardCharsets.UTF_8)));

        // Assert
        TestSupport.assertEquals(Collections.singletonList("hello"), handler.messages,
                "Fragmented text should be assembled and delivered to inherited @OnMessage");
        TestSupport.assertTrue(handler.errors.isEmpty(), "No protocol error expected: " + handler.errors);
        fixture.close();
    }

    public void service_growsBufferBeyondInitialCapacity() throws Exception {
        // Arrange
        WebSocketService service = new WebSocketService();
        ChildWsHandler handler = new ChildWsHandler();
        service.register("/ws", handler);
        Fixture fixture = new Fixture(service);
        StringBuilder payload = new StringBuilder();
        for (int i = 0; i < 9000; i++) {
            payload.append('x');
        }

        // Act — one frame bigger than the initial 8192-byte buffer
        fixture.send(clientFrame(true, WebSocketFrame.OP_TEXT,
                payload.toString().getBytes(StandardCharsets.UTF_8)));

        // Assert
        TestSupport.assertEquals(1, handler.messages.size(), "Expected one message");
        TestSupport.assertEquals(9000, handler.messages.get(0).length(),
                "Payload larger than the initial buffer must be delivered intact");
        fixture.close();
    }

    public void service_sendsClose1002OnProtocolError() throws Exception {
        // Arrange
        WebSocketService service = new WebSocketService();
        ChildWsHandler handler = new ChildWsHandler();
        service.register("/ws", handler);
        Fixture fixture = new Fixture(service);

        // Act — unmasked client frame must trigger a protocol error close
        fixture.send(new byte[]{(byte) 0x81, 0x05, 'h', 'e', 'l', 'l', 'o'});
        fixture.flush();

        // Assert — close frame 1002 written, error handler invoked, connection closed
        byte[] written = fixture.channel.written.toByteArray();
        TestSupport.assertTrue(written.length >= 4, "Expected a close frame to be written");
        TestSupport.assertEquals(0x88, written[0] & 0xFF, "Close frame opcode expected");
        TestSupport.assertEquals(0x03, written[2] & 0xFF, "Close status high byte should be 1002");
        TestSupport.assertEquals(0xEA, written[3] & 0xFF, "Close status low byte should be 1002");
        TestSupport.assertEquals(1, handler.errors.size(), "onError should be invoked once");
        TestSupport.assertTrue(handler.errors.get(0) instanceof WebSocketFrame.ProtocolException,
                "onError should receive the ProtocolException");
        TestSupport.assertFalse(fixture.session.isOpen(), "Session should be closed");
        TestSupport.assertFalse(fixture.channel.isOpen(), "Channel should be closed");
        fixture.close();
    }

    public void service_closeFrameRemovesConnectionEntry() throws Exception {
        // Arrange — a connection registered in the service's connection map
        WebSocketService service = new WebSocketService();
        ChildWsHandler handler = new ChildWsHandler();
        service.register("/ws", handler);
        Fixture fixture = new Fixture(service);

        Field connectionsField = WebSocketService.class.getDeclaredField("connections");
        connectionsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> connections = (Map<String, Object>) connectionsField.get(service);
        Class<?> infoClass = Class.forName(
                "dk.cintix.application.server.modules.http.server.services.WebSocketService$ConnectionInfo");
        Constructor<?> constructor = infoClass.getDeclaredConstructor(
                WebSocketSession.class, String.class, SelectionKey.class, SocketChannel.class,
                InternalClientSession.class);
        constructor.setAccessible(true);
        Object info = constructor.newInstance(fixture.session, "/ws", fixture.key, fixture.channel,
                fixture.clientSession);
        synchronized (connections) {
            connections.put(fixture.session.getId(), info);
        }

        // Act — a clean close frame (status 1000)
        fixture.send(clientFrame(true, WebSocketFrame.OP_CLOSE, new byte[]{0x03, (byte) 0xE8}));
        fixture.flush();

        // Assert — the connection must not stay in the map until keepalive cleanup
        synchronized (connections) {
            TestSupport.assertTrue(connections.isEmpty(),
                    "Clean close must remove the connection entry");
        }
        TestSupport.assertFalse(fixture.session.isOpen(), "Session should be closed");
        fixture.close();
    }

    public void service_pingPongGoesThroughWriteQueue() throws Exception {
        // Arrange — a ping payload must be echoed as a pong via the outgoing queue
        WebSocketService service = new WebSocketService();
        service.register("/ws", new ChildWsHandler());
        Fixture fixture = new Fixture(service);

        // Act — ping is handled without direct channel writes, pong is flushed
        fixture.send(clientFrame(true, WebSocketFrame.OP_PING, "hi".getBytes(StandardCharsets.UTF_8)));
        TestSupport.assertEquals(0, fixture.channel.written.size(),
                "Pong must be queued, not written directly from the frame handler");
        fixture.flush();

        // Assert
        byte[] written = fixture.channel.written.toByteArray();
        TestSupport.assertTrue(written.length >= 4, "Expected a pong frame to be written");
        TestSupport.assertEquals(0x8A, written[0] & 0xFF, "Pong frame opcode expected");
        TestSupport.assertArrayEquals("hi".getBytes(StandardCharsets.UTF_8),
                Arrays.copyOfRange(written, written.length - 2, written.length), "Pong payload expected");
        fixture.close();
    }

    public void service_routesTeardownThroughDisconnectHandler() throws Exception {
        // Arrange — a server-provided handler takes over socket teardown
        WebSocketService service = new WebSocketService();
        service.register("/ws", new ChildWsHandler());
        final List<SelectionKey> disconnected = new CopyOnWriteArrayList<>();
        service.setDisconnectHandler(new WebSocketService.DisconnectHandler() {
            @Override
            public void disconnect(SelectionKey key) {
                disconnected.add(key);
            }
        });
        Fixture fixture = new Fixture(service);

        // Act — close frame is queued, flushed, then teardown is requested
        fixture.send(clientFrame(true, WebSocketFrame.OP_CLOSE, new byte[]{0x03, (byte) 0xE8}));
        fixture.flush();

        // Assert — the handler is called once and owns closing the key/channel
        TestSupport.assertEquals(1, disconnected.size(),
                "Disconnect handler must be invoked exactly once");
        TestSupport.assertTrue(fixture.channel.isOpen(),
                "Service must not close the channel directly when a handler is installed");
        fixture.close();
    }

    // --- Helpers ---

    private static byte[] clientFrame(boolean fin, int opcode, byte[] payload) {
        int len = payload.length;
        int headerLen = 2 + (len <= 125 ? 0 : (len <= 65535 ? 2 : 8)) + 4;
        ByteBuffer buffer = ByteBuffer.allocate(headerLen + len);
        byte first = (byte) (opcode & 0x0F);
        if (fin) {
            first |= (byte) 0x80;
        }
        buffer.put(first);
        if (len <= 125) {
            buffer.put((byte) (0x80 | len));
        } else if (len <= 65535) {
            buffer.put((byte) (0x80 | 126));
            buffer.putShort((short) len);
        } else {
            buffer.put((byte) (0x80 | 127));
            buffer.putLong(len);
        }
        byte[] mask = new byte[]{0x12, 0x34, 0x56, 0x78};
        buffer.put(mask);
        for (int i = 0; i < len; i++) {
            buffer.put((byte) (payload[i] ^ mask[i % 4]));
        }
        return buffer.array();
    }

    private static class Fixture {
        final WebSocketService service;
        final Selector selector;
        final SocketChannel keyChannel;
        final SelectionKey key;
        final FakeSocketChannel channel = new FakeSocketChannel();
        final InternalClientSession clientSession = new InternalClientSession("ws-1");
        final WebSocketSession session = new WebSocketSession("ws-1", "127.0.0.1:0");

        Fixture(WebSocketService service) throws IOException {
            this.service = service;
            this.selector = Selector.open();
            this.keyChannel = SocketChannel.open();
            this.keyChannel.configureBlocking(false);
            this.key = keyChannel.register(selector, SelectionKey.OP_READ);
            WebSocketSessionImpl impl = new WebSocketSessionImpl(channel, key, session);
            clientSession.setWebSocketSession(session);
            clientSession.setWebSocketPath("/ws");
            clientSession.setWebSocketBuffer(ByteBuffer.allocate(8192));
            clientSession.setWebSocketImpl(impl);
        }

        void send(byte[] rawBytes) {
            service.handleFrame(rawBytes, clientSession, key, channel);
        }

        void flush() throws IOException {
            service.handleWrite(clientSession, channel);
        }

        void close() {
            try {
                selector.close();
            } catch (IOException ignored) {
            }
            try {
                keyChannel.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static class BaseWsHandler {
        final List<String> messages = new CopyOnWriteArrayList<>();
        final List<Throwable> errors = new CopyOnWriteArrayList<>();

        @OnOpen
        public void open(WebSocketSession session) {
        }

        @OnMessage
        public void message(WebSocketSession session, String text) {
            messages.add(text);
        }

        @OnError
        public void error(WebSocketSession session, Throwable error) {
            errors.add(error);
        }
    }

    public static class ChildWsHandler extends BaseWsHandler {
    }

    private static class FakeSocketChannel extends SocketChannel {
        final ByteArrayOutputStream written = new ByteArrayOutputStream();

        FakeSocketChannel() {
            super(SelectorProvider.provider());
        }

        @Override
        public int read(ByteBuffer dst) {
            return 0;
        }

        @Override
        public int write(ByteBuffer src) {
            byte[] bytes = new byte[src.remaining()];
            src.get(bytes);
            written.write(bytes, 0, bytes.length);
            return bytes.length;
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
        public Set<java.net.SocketOption<?>> supportedOptions() {
            return Collections.emptySet();
        }

        @Override
        protected void implCloseSelectableChannel() {
        }

        @Override
        protected void implConfigureBlocking(boolean block) {
        }
    }
}
