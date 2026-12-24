package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.infrastructure.annotations.OnBinary;
import dk.cintix.application.server.infrastructure.annotations.OnClose;
import dk.cintix.application.server.infrastructure.annotations.OnError;
import dk.cintix.application.server.infrastructure.annotations.OnMessage;
import dk.cintix.application.server.infrastructure.annotations.OnOpen;
import dk.cintix.application.server.infrastructure.annotations.WebSocket;
import dk.cintix.application.server.modules.http.server.endpoint.InternalClientSession;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.endpoint.WebSocketFrame;
import dk.cintix.application.server.modules.http.server.endpoint.WebSocketSessionImpl;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.WebSocketBroadcaster;
import dk.cintix.application.server.modules.http.server.services.domain.models.WebSocketSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Handles WebSocket upgrade, frame dispatch, and lifecycle.
 *
 * @author cix
 */
public class WebSocketService {

    private static final Logger logger = Logger.getLogger(WebSocketService.class.getName());
    private static final int INITIAL_BUFFER_BYTES = 8192;
    private static final int MAX_BUFFER_BYTES = WebSocketFrame.MAX_PAYLOAD_BYTES * 2 + 1024;
    private static final long KEEPALIVE_TICK_MS = 1_000;
    private static final long PING_INTERVAL_MS = 30_000;
    static final long PONG_TIMEOUT_MS = 10_000;
    private final Map<String, HandlerEntry> handlers = new ConcurrentHashMap<>();
    private final WebSocketBroadcaster broadcaster = new WebSocketBroadcaster();
    private final Map<String, ConnectionInfo> connections = new LinkedHashMap<>();
    private final ConcurrentLinkedQueue<ConnectionInfo> pendingPings = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<ConnectionInfo> pendingCloses = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<WebSocketSessionImpl> pendingWrites = new ConcurrentLinkedQueue<>();
    private final Thread keepaliveThread;
    private volatile boolean keepaliveRunning = true;
    private volatile DisconnectHandler disconnectHandler;

    public interface DisconnectHandler {
        void disconnect(SelectionKey key);
    }

    public void setDisconnectHandler(DisconnectHandler handler) {
        this.disconnectHandler = handler;
    }

    public WebSocketService() {
        keepaliveThread = new Thread(new Runnable() {
            @Override
            public void run() {
                keepaliveLoop();
            }
        }, "ws-keepalive");
        keepaliveThread.setDaemon(true);
        keepaliveThread.start();
    }

    public WebSocketBroadcaster getBroadcaster() {
        return broadcaster;
    }

    public boolean hasHandler(String path) {
        return handlers.containsKey(path);
    }

    public void register(String path, Object handler) {
        HandlerEntry entry = new HandlerEntry();
        entry.handler = handler;
        entry.path = path;

        List<Method> methods = collectHandlerMethods(handler.getClass());
        for (Method method : methods) {
            if (method.isAnnotationPresent(OnOpen.class)) {
                entry.onOpen = method;
            } else if (method.isAnnotationPresent(OnMessage.class)) {
                entry.onMessage = method;
            } else if (method.isAnnotationPresent(OnBinary.class)) {
                entry.onBinary = method;
            } else if (method.isAnnotationPresent(OnClose.class)) {
                entry.onClose = method;
            } else if (method.isAnnotationPresent(OnError.class)) {
                entry.onError = method;
            }
        }

        handlers.put(path, entry);
    }

    private static List<Method> collectHandlerMethods(Class<?> type) {
        Map<String, Method> collected = new LinkedHashMap<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                String signature = method.getName() + java.util.Arrays.toString(method.getParameterTypes());
                if (collected.containsKey(signature)) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                } catch (RuntimeException ignored) {
                    continue;
                }
                collected.put(signature, method);
            }
        }
        return new ArrayList<>(collected.values());
    }

    public boolean isWebSocketUpgrade(RestHttpRequest request) {
        return "websocket".equalsIgnoreCase(request.getHeader("UPGRADE"))
                && "upgrade".equalsIgnoreCase(request.getHeader("CONNECTION"))
                && request.getHeader("SEC-WEBSOCKET-KEY") != null;
    }

    public void handleUpgrade(RestHttpRequest request, SocketChannel channel, SelectionKey key,
            InternalClientSession clientSession) throws IOException {
        String path = request.getContextPath();
        if (path.isEmpty()) {
            path = "/";
        }

        HandlerEntry entry = handlers.get(path);
        if (entry == null) {
            // Hand the 404 to the selector write path instead of a single
            // fire-and-forget write that a full send buffer can truncate.
            Response notFound = new Response().NotFound().ContentType("text/plain").data("");
            InternalClientSession errorSession = new InternalClientSession(
                    clientSession.getSessionId(), notFound);
            errorSession.setRequestConnection("close");
            key.interestOps(SelectionKey.OP_WRITE);
            key.attach(errorSession);
            return;
        }

        String clientKey = request.getHeader("SEC-WEBSOCKET-KEY");
        String acceptKey = WebSocketFrame.computeAcceptKey(clientKey);

        String upgradeResponse = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptKey + "\r\n\r\n";

        WebSocketSession session = new WebSocketSession(clientSession.getSessionId(),
                channel.socket().getRemoteSocketAddress().toString());
        WebSocketSessionImpl impl = new WebSocketSessionImpl(channel, key, session,
                new WebSocketSessionImpl.WriteSignal() {
                    @Override
                    public void onWriteQueued(WebSocketSessionImpl queued) {
                        pendingWrites.add(queued);
                        wakeSelector(key);
                    }
                });

        clientSession.setWebSocketMode(true);
        clientSession.setWebSocketSession(session);
        clientSession.setWebSocketImpl(impl);
        clientSession.setWebSocketPath(path);
        clientSession.setWebSocketBuffer(ByteBuffer.allocate(8192));

        for (Map.Entry<String, String> qs : request.getQueryStrings().entrySet()) {
            session.addAttribute("qs." + qs.getKey(), qs.getValue());
        }

        broadcaster.register(path, session);

        synchronized (connections) {
            connections.put(session.getId(), new ConnectionInfo(session, path, key, channel, clientSession));
        }

        // Queue the handshake ahead of any frames onOpen sends, flushed through
        // the OP_WRITE path so a partial write resumes instead of truncating.
        impl.enqueueRaw(upgradeResponse.getBytes(StandardCharsets.UTF_8));
        invokeMethod(entry.onOpen, entry.handler, session);
        processPendingWrites();
    }

    public void handleFrame(byte[] rawBytes, InternalClientSession clientSession,
            SelectionKey key, SocketChannel channel) {
        WebSocketSession session = clientSession.getWebSocketSession();
        if (session == null || !session.isOpen()) {
            return;
        }

        String path = clientSession.getWebSocketPath();
        HandlerEntry entry = handlers.get(path);
        if (entry == null) {
            return;
        }

        ByteBuffer buffer = clientSession.getWebSocketBuffer();
        if (buffer == null) {
            buffer = ByteBuffer.allocate(INITIAL_BUFFER_BYTES);
            clientSession.setWebSocketBuffer(buffer);
        }

        int required = buffer.position() + rawBytes.length;
        if (required > MAX_BUFFER_BYTES) {
            closeWithProtocolError(clientSession, entry, session, path, key, channel,
                    new WebSocketFrame.ProtocolException("WebSocket buffer limit exceeded"));
            return;
        }
        if (required > buffer.capacity()) {
            int newCapacity = buffer.capacity();
            while (newCapacity < required) {
                newCapacity = Math.min(newCapacity * 2, MAX_BUFFER_BYTES);
            }
            ByteBuffer grown = ByteBuffer.allocate(newCapacity);
            buffer.flip();
            grown.put(buffer);
            buffer = grown;
            clientSession.setWebSocketBuffer(buffer);
        }

        buffer.put(rawBytes);
        List<WebSocketFrame.Frame> frames;
        try {
            frames = WebSocketFrame.parseFrames(buffer, true);
        } catch (WebSocketFrame.ProtocolException e) {
            closeWithProtocolError(clientSession, entry, session, path, key, channel, e);
            return;
        }

        for (WebSocketFrame.Frame frame : frames) {
            try {
                switch (frame.opcode) {
                    case WebSocketFrame.OP_TEXT:
                    case WebSocketFrame.OP_BINARY:
                        if (clientSession.getFragmentOpcode() != null) {
                            closeWithProtocolError(clientSession, entry, session, path, key, channel,
                                    new WebSocketFrame.ProtocolException("Data frame during fragmented message"));
                            return;
                        }
                        if (frame.fin) {
                            dispatchDataFrame(frame.opcode, frame.payload, entry, session);
                        } else {
                            ByteArrayOutputStream fragment = new ByteArrayOutputStream();
                            if (frame.payload.length > WebSocketFrame.MAX_PAYLOAD_BYTES) {
                                closeWithProtocolError(clientSession, entry, session, path, key, channel,
                                        new WebSocketFrame.ProtocolException("Fragmented message too large"));
                                return;
                            }
                            fragment.write(frame.payload, 0, frame.payload.length);
                            clientSession.setFragmentOpcode(frame.opcode);
                            clientSession.setFragmentBuffer(fragment);
                        }
                        break;
                    case WebSocketFrame.OP_CONTINUATION: {
                        Integer fragmentOpcode = clientSession.getFragmentOpcode();
                        ByteArrayOutputStream fragment = clientSession.getFragmentBuffer();
                        if (fragmentOpcode == null || fragment == null) {
                            closeWithProtocolError(clientSession, entry, session, path, key, channel,
                                    new WebSocketFrame.ProtocolException("Unexpected continuation frame"));
                            return;
                        }
                        if ((long) fragment.size() + frame.payload.length > WebSocketFrame.MAX_PAYLOAD_BYTES) {
                            closeWithProtocolError(clientSession, entry, session, path, key, channel,
                                    new WebSocketFrame.ProtocolException("Fragmented message too large"));
                            return;
                        }
                        fragment.write(frame.payload, 0, frame.payload.length);
                        if (frame.fin) {
                            clientSession.setFragmentOpcode(null);
                            clientSession.setFragmentBuffer(null);
                            dispatchDataFrame(fragmentOpcode, fragment.toByteArray(), entry, session);
                        }
                        break;
                    }
                    case WebSocketFrame.OP_PING: {
                        WebSocketSessionImpl impl = clientSession.getWebSocketImpl();
                        if (impl != null) {
                            impl.enqueuePong(frame.payload);
                        }
                        break;
                    }
                    case WebSocketFrame.OP_PONG:
                        synchronized (connections) {
                            ConnectionInfo info = connections.get(session.getId());
                            if (info != null) {
                                info.lastPongTime = System.currentTimeMillis();
                            }
                        }
                        break;
                    case WebSocketFrame.OP_CLOSE:
                        if (frame.payload.length == 1) {
                            closeWithProtocolError(clientSession, entry, session, path, key, channel,
                                    new WebSocketFrame.ProtocolException("Invalid close frame payload"));
                            return;
                        }
                        int statusCode = 1000;
                        String reason = "";
                        if (frame.payload.length >= 2) {
                            statusCode = ((frame.payload[0] & 0xFF) << 8) | (frame.payload[1] & 0xFF);
                            if (frame.payload.length > 2) {
                                reason = new String(frame.payload, 2, frame.payload.length - 2, StandardCharsets.UTF_8);
                            }
                        }
                        WebSocketSessionImpl impl = clientSession.getWebSocketImpl();
                        session.setOpen(false);
                        invokeMethod(entry.onClose, entry.handler, session, statusCode, reason);
                        cleanupSession(clientSession);
                        if (impl != null && !impl.isCloseFrameSent() && channel.isOpen()) {
                            impl.enqueueClose(statusCode, "");
                        } else {
                            requestDisconnect(clientSession, key, channel);
                        }
                        return;
                    default:
                        break;
                }
            } catch (Exception e) {
                invokeMethod(entry.onError, entry.handler, session, e);
            }
        }
    }

    private void dispatchDataFrame(int opcode, byte[] payload, HandlerEntry entry, WebSocketSession session) {
        if (opcode == WebSocketFrame.OP_TEXT) {
            invokeMethod(entry.onMessage, entry.handler, session, new String(payload, StandardCharsets.UTF_8));
        } else {
            invokeMethod(entry.onBinary, entry.handler, session, payload);
        }
    }

    private void closeWithProtocolError(InternalClientSession clientSession, HandlerEntry entry,
            WebSocketSession session, String path, SelectionKey key, SocketChannel channel,
            WebSocketFrame.ProtocolException error) {
        invokeMethod(entry.onError, entry.handler, session, error);
        session.setOpen(false);
        cleanupSession(clientSession);
        WebSocketSessionImpl impl = clientSession.getWebSocketImpl();
        if (impl != null && !impl.isCloseFrameSent() && channel.isOpen()) {
            impl.enqueueClose(1002, "");
        } else {
            requestDisconnect(clientSession, key, channel);
        }
    }

    public void handleWrite(InternalClientSession clientSession, SocketChannel channel) throws IOException {
        WebSocketSessionImpl impl = clientSession.getWebSocketImpl();
        if (impl == null) {
            return;
        }
        impl.writePending();
        if (impl.isCloseFrameSent() && impl.isFlushed()) {
            requestDisconnect(clientSession, impl.getKey(), channel);
        }
    }

    public void handleDisconnect(InternalClientSession clientSession) {
        cleanupSession(clientSession);
    }

    private void cleanupSession(InternalClientSession clientSession) {
        WebSocketSession session = clientSession.getWebSocketSession();
        String path = clientSession.getWebSocketPath();
        if (session != null && path != null) {
            session.setOpen(false);
            broadcaster.unregister(path, session);
            synchronized (connections) {
                connections.remove(session.getId());
            }
        }
    }

    private void requestDisconnect(InternalClientSession clientSession, SelectionKey key, SocketChannel channel) {
        if (clientSession.isWebSocketDisconnectRequested()) {
            return;
        }
        clientSession.setWebSocketDisconnectRequested(true);
        cleanupSession(clientSession);
        DisconnectHandler handler = disconnectHandler;
        if (handler != null) {
            handler.disconnect(key);
            return;
        }
        try {
            if (key != null && key.isValid()) {
                key.cancel();
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (channel != null && channel.isOpen()) {
                channel.close();
            }
        } catch (IOException ignored) {
            logger.log(Level.FINE, "IOException closing WebSocket channel", ignored);
        }
    }

    private void invokeMethod(Method method, Object handler, WebSocketSession session, Object... extraArgs) {
        if (method == null) {
            return;
        }
        try {
            int paramCount = method.getParameterCount();
            Object[] args = new Object[paramCount];
            if (paramCount > 0) {
                args[0] = session;
            }
            if (extraArgs != null) {
                int copyCount = Math.min(extraArgs.length, paramCount - 1);
                System.arraycopy(extraArgs, 0, args, 1, copyCount);
            }
            method.invoke(handler, args);
        } catch (IllegalAccessException | InvocationTargetException e) {
            logger.log(Level.WARNING, "Failed to invoke WebSocket handler method: " + method.getName(), e);
        }
    }

    private void keepaliveLoop() {
        while (keepaliveRunning) {
            try {
                Thread.sleep(KEEPALIVE_TICK_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }

            long now = System.currentTimeMillis();
            List<ConnectionInfo> staleConnections = new ArrayList<>();
            List<ConnectionInfo> pings = new ArrayList<>();

            synchronized (connections) {
                // First pass: detect unanswered pings before sending new ones
                for (ConnectionInfo info : connections.values()) {
                    if (!info.session.isOpen()) {
                        staleConnections.add(info);
                        continue;
                    }
                    if (isPingUnanswered(now, info.lastPingTime, info.lastPongTime)) {
                        staleConnections.add(info);
                    } else if (now - info.lastPingTime >= PING_INTERVAL_MS) {
                        info.lastPingTime = now;
                        pings.add(info);
                    }
                }

                // Second pass: clean up stale connections
                for (ConnectionInfo info : staleConnections) {
                    connections.remove(info.session.getId());
                    info.session.setOpen(false);
                }
            }

            // Channel and key work must happen on the selector thread
            for (ConnectionInfo info : pings) {
                pendingPings.add(info);
                wakeSelector(info.key);
            }
            for (ConnectionInfo info : staleConnections) {
                broadcaster.unregister(info.path, info.session);
                pendingCloses.add(info);
                wakeSelector(info.key);
            }
        }
    }

    static boolean isPingUnanswered(long now, long lastPingTime, long lastPongTime) {
        return lastPingTime > lastPongTime && now - lastPingTime >= PONG_TIMEOUT_MS;
    }

    private static void wakeSelector(SelectionKey key) {
        try {
            key.selector().wakeup();
        } catch (RuntimeException ignored) {
            // Key already cancelled or selector closed
        }
    }

    /**
     * Applies keepalive decisions queued by the background thread. Must be
     * called on the NIO selector thread.
     */
    public void processPendingKeepalive() {
        ConnectionInfo info;
        while ((info = pendingPings.poll()) != null) {
            if (info.session.isOpen()) {
                info.session.ping();
            }
        }
        while ((info = pendingCloses.poll()) != null) {
            requestDisconnect(info.clientSession, info.key, info.channel);
        }
    }

    /**
     * Applies write-interest registration for sessions that queued frames from
     * other threads. Must be called on the NIO selector thread: frames may be
     * enqueued by broadcasts on arbitrary threads, but {@code interestOps} is
     * only ever mutated here and in the selector's write handler.
     */
    public void processPendingWrites() {
        WebSocketSessionImpl impl;
        while ((impl = pendingWrites.poll()) != null) {
            impl.enableWriteInterest();
        }
    }

    private static class ConnectionInfo {
        final WebSocketSession session;
        final String path;
        final SelectionKey key;
        final SocketChannel channel;
        final InternalClientSession clientSession;
        long lastPingTime;
        long lastPongTime;

        ConnectionInfo(WebSocketSession session, String path, SelectionKey key, SocketChannel channel,
                InternalClientSession clientSession) {
            this.session = session;
            this.path = path;
            this.key = key;
            this.channel = channel;
            this.clientSession = clientSession;
            this.lastPingTime = System.currentTimeMillis();
            this.lastPongTime = System.currentTimeMillis();
        }
    }

    private static class HandlerEntry {
        String path;
        Object handler;
        Method onOpen;
        Method onMessage;
        Method onBinary;
        Method onClose;
        Method onError;
    }
}
