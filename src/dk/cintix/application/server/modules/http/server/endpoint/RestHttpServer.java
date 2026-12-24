package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.infrastructure.Application;
import dk.cintix.application.server.infrastructure.annotations.OnBinary;
import dk.cintix.application.server.infrastructure.annotations.OnClose;
import dk.cintix.application.server.infrastructure.annotations.OnError;
import dk.cintix.application.server.infrastructure.annotations.OnMessage;
import dk.cintix.application.server.infrastructure.annotations.OnOpen;
import dk.cintix.application.server.infrastructure.annotations.WebSocket;
import dk.cintix.application.server.modules.http.server.HttpModule;
import dk.cintix.application.server.modules.http.server.services.JsonServiceDescriptionEngine;
import dk.cintix.application.server.modules.http.server.services.WebSocketService;
import dk.cintix.application.server.modules.http.server.services.jsd.models.API;
import dk.cintix.application.server.modules.http.server.services.jsd.models.Service;
import dk.cintix.application.server.modules.http.server.endpoint.events.HttpConnectionEvents;
import dk.cintix.application.server.modules.http.server.endpoint.events.HttpNotificationEvents;
import dk.cintix.application.server.modules.http.server.endpoint.events.HttpRequestEvents;
import dk.cintix.application.server.modules.http.server.services.RestActionService;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestClient;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import dk.cintix.html.engine.HTMLEngine;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.channels.CancelledKeyException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author cix
 */
public abstract class RestHttpServer implements HttpModule {

    private static final Logger logger = Logger.getLogger(RestHttpServer.class.getName());
    private final EndpointRouter endpointRouter = new EndpointRouter();
    private final HttpRequestParser requestParser = new HttpRequestParser();
    private final StaticContentHandler staticContentHandler = new StaticContentHandler();
    private final HealthCheckService healthService = new HealthCheckService();
    private final Map<String, RestClient> clientSessions = new ConcurrentHashMap<>();
    private final Map<String, Service> documentationEndpoint = new ConcurrentHashMap<>();
    private final List<HttpModule.RequestFilter> requestFilters = new CopyOnWriteArrayList<>();
    private final WebSocketService webSocketService = new WebSocketService();

    private HttpConnectionEvents connectionEvents;
    private HttpRequestEvents requestEvents;
    private HttpNotificationEvents notificationEvents;
    private InetSocketAddress address;
    private Selector selector = null;
    private ServerSocketChannel serverSocketChannel;
    private ServerSocket serverSocket;
    private volatile boolean running = true;
    private volatile boolean shuttingDown;
    private volatile int drainTimeoutMs = 10_000;
    private volatile String healthPath = "/health";
    private volatile int defaultRequestTimeoutMs = 30_000;
    private volatile int idleReadTimeoutMs = 60_000;
    private volatile long idleSweepIntervalMs = 30_000;
    private final ByteBuffer dataBuffer = ByteBuffer.allocate(2048);

    /**
     * Largest request this server will buffer before answering 413. Applied to
     * the accumulated request, not to a single read, so a body larger than the
     * 2 KB read buffer is fine up to this limit. Default: 5 MB; change it with
     * {@link #setMaxRequestBytes(int)}.
     */
    private static final int DEFAULT_MAX_REQUEST_BYTES = 1024 * 1024 * 5; // 5MB
    private volatile int maxRequestBytes = DEFAULT_MAX_REQUEST_BYTES;

    /** Interim response for {@code Expect: 100-continue} (RFC 7231 §5.1.1). */
    private static final byte[] CONTINUE_INTERIM =
            "HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    private volatile String documentRoot = "web";
    private ExecutorService workerPool;
    private final ConcurrentLinkedQueue<CompletedTask> completionQueue = new ConcurrentLinkedQueue<>();
    private int workerThreads = Math.max(4, Runtime.getRuntime().availableProcessors() * 2);
    private int maxQueueSize = 1000;

    public int getPort() {
        if (serverSocket != null && serverSocket.isBound()) {
            return serverSocket.getLocalPort();
        }
        return -1;
    }

    public void setWorkerThreads(int threads) {
        this.workerThreads = Math.max(1, threads);
    }

    public void setMaxQueueSize(int size) {
        this.maxQueueSize = Math.max(1, size);
    }

    /**
     * Sets the maximum time (ms) to wait for in-flight requests to complete
     * during graceful shutdown. Default: 10 seconds.
     */
    public void setDrainTimeoutMs(int ms) {
        this.drainTimeoutMs = Math.max(100, ms);
    }

    /**
     * Registers a health check probe. Health checks run inline on the event loop
     * when {@code GET /health} is requested — they bypass the worker pool.
     */
    public void addHealthCheck(HealthCheck check) {
        healthService.add(check);
    }

    /**
     * Sets the path for the health endpoint (default: {@code /health}).
     */
    public void setHealthPath(String path) {
        this.healthPath = path;
    }

    /**
     * Sets the default request processing timeout (ms) for all endpoints.
     * Individual endpoints can override this with {@code @Timeout(ms = ...)}.
     * Use 0 to disable the timeout. Default: 30 seconds.
     */
    public void setDefaultRequestTimeoutMs(int ms) {
        this.defaultRequestTimeoutMs = Math.max(0, ms);
    }

    public int getDefaultRequestTimeoutMs() { return defaultRequestTimeoutMs; }

    /**
     * Sets the maximum time (ms) a connection may be idle while sending
     * a request before being closed. Default: 60 seconds.
     */
    public void setIdleReadTimeoutMs(int ms) {
        this.idleReadTimeoutMs = Math.max(1000, ms);
    }

    public int getIdleReadTimeoutMs() { return idleReadTimeoutMs; }

    /**
     * Sets the largest request body this server will buffer before answering
     * {@code 413 Payload Too Large}. The limit applies to the whole assembled
     * request, not to one socket read. Default: 5 MB.
     */
    public void setMaxRequestBytes(int bytes) {
        this.maxRequestBytes = Math.max(1024, bytes);
    }

    public int getMaxRequestBytes() { return maxRequestBytes; }

    /**
     * Returns a snapshot of all registered REST endpoints.
     * Returns the frozen mapping if the server has started, otherwise the live mapping.
     */
    public Map<String, Map<String, RestEndpoint>> getRegisteredEndpoints() {
        return endpointRouter.getRegisteredEndpoints();
    }

    static {
        Application.set("DOCUMENT_ROOT", null);
    }

    @Override
    public String getDocumentRoot() {
        return documentRoot;
    }

    @Override
    public void setTagsNamespace(String name) {
        HTMLEngine.setNamespace(name);
    }

    @Override
    public void addTagClass(String name, Class<?> cls) {
        try {
            HTMLEngine.addClass(name, cls);
        } catch (IOException iOException) {
            logger.log(Level.WARNING, "Failed to add tag class: " + name, iOException);
        }
    }

    @Override
    public void setDocumentRoot(String documentRoot) {
        if (documentRoot == null) {
            this.documentRoot = null;
        } else {
            String normalized = documentRoot.trim();
            while (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            this.documentRoot = normalized;
        }
        Application.set("DOCUMENT_ROOT", getDocumentRoot());
    }

    public RestHttpServer() {
        webSocketService.setDisconnectHandler(new WebSocketService.DisconnectHandler() {
            @Override
            public void disconnect(SelectionKey key) {
                try {
                    handleDisconnect(key);
                } catch (Exception e) {
                    logger.log(Level.WARNING, "Failed to disconnect WebSocket connection", e);
                }
            }
        });
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public void setRunning(boolean running) {
        this.running = running;
    }

    @Override
    public void bind(InetSocketAddress address) throws Exception {
        bind(address, 50);
    }

    @Override
    public void bind(InetSocketAddress address, int backlog) throws Exception {
        this.address = address;
        selector = Selector.open();
        serverSocketChannel = ServerSocketChannel.open();
        serverSocket = serverSocketChannel.socket();
        serverSocket.bind(address, backlog);
    }

    @Override
    public void addEndpoint(String path, Object endpoint) {
        List<Method> actionMethods = endpointRouter.register(path, endpoint);
        documentationEndpoint.put(path + "?jsd",
                JsonServiceDescriptionEngine.generateServiceDefination(path, null, endpoint, actionMethods));
    }

    @Override
    public void addEndpoint(String path, Object... endpoints) {
        for (Object endpoint : endpoints) {
            addEndpoint(path, endpoint);
        }
    }

    @Override
    public void addWebSocket(String path, Object handler) {
        registerWebSocketEndpoint(webSocketService, path, handler);
    }

    @Override
    public void addRequestFilter(HttpModule.RequestFilter filter) {
        if (filter != null) {
            requestFilters.add(filter);
        }
    }

    public WebSocketService getWebSocketService() {
        return webSocketService;
    }

    public void enableOpenApi(String specTitle, String specVersion) {
        enableOpenApi(specTitle, specVersion, "cookie");
    }

    public void enableOpenApi(String specTitle, String specVersion, String securityScheme, Class<?>... schemaClasses) {
        Iterator<OpenApiInstaller> installers = ServiceLoader.load(OpenApiInstaller.class).iterator();
        if (!installers.hasNext()) {
            throw new IllegalStateException("No OpenApiInstaller implementation on the classpath");
        }
        installers.next().install(this, specTitle, specVersion, securityScheme, schemaClasses);
    }

    public void enableMcp(Object... toolHandlers) {
        Iterator<McpInstaller> installers = ServiceLoader.load(McpInstaller.class).iterator();
        if (!installers.hasNext()) {
            throw new IllegalStateException("No McpInstaller implementation on the classpath");
        }
        installers.next().install(this, toolHandlers);
    }

    private void registerWebSocketEndpoint(WebSocketService service, String path, Object endpoint) {
        String wsPath = path;
        if (!wsPath.startsWith("/")) {
            wsPath = "/" + path;
        }
        if (wsPath.endsWith("/") && wsPath.length() > 1) {
            wsPath = wsPath.substring(0, wsPath.length() - 1);
        }
        service.register(wsPath, endpoint);
    }

    @Override
    public void connectedEvent(RestClient client) {
        if (connectionEvents != null) {
            try {
                connectionEvents.connected(client);
            } catch (Exception e) {
                logger.log(Level.WARNING, "Connection listener failed", e);
            }
        }
    }

    @Override
    public void disconnectedEvent(RestClient client) {
        if (connectionEvents != null) {
            try {
                connectionEvents.disconnected(client);
            } catch (Exception e) {
                logger.log(Level.WARNING, "Disconnection listener failed", e);
            }
        }
    }

    @Override
    public void requestEvent(RestClient client, RestHttpRequest request) {
        if (requestEvents != null) {
            try {
                requestEvents.request(client, request);
            } catch (Exception e) {
                logger.log(Level.WARNING, "Request listener failed", e);
            }
        }
    }

    @Override
    public void notifyEvent(String msg) {
        if (notificationEvents != null) {
            try {
                notificationEvents.notification(msg);
            } catch (Exception e) {
                logger.log(Level.WARNING, "Notification listener failed", e);
            }
        }
    }

    @Override
    public void setConnectionEvents(HttpConnectionEvents connectionEvents) {
        this.connectionEvents = connectionEvents;
    }

    @Override
    public void setRequestEvents(HttpRequestEvents requestEvents) {
        this.requestEvents = requestEvents;
    }

    @Override
    public void setNotificationEvents(HttpNotificationEvents notificationEvents) {
        this.notificationEvents = notificationEvents;
    }

    @Override
    public boolean startServer() throws Exception {
        serverSocketChannel.configureBlocking(false);
        int validOps = serverSocketChannel.validOps();
        serverSocketChannel.register(selector, validOps, null);
        notifyEvent("Server start on " + address.toString());
        notifyEvent("Listering...");

        workerPool = new ThreadPoolExecutor(
            workerThreads, workerThreads,
            60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(maxQueueSize),
            new ThreadPoolExecutor.AbortPolicy()
        );

        // Freeze routing table for thread-safe reads from worker threads
        endpointRouter.freeze();

        long lastIdleSweep = System.currentTimeMillis();
        while (running) {
            processCompletedTasks();
            webSocketService.processPendingKeepalive();
            webSocketService.processPendingWrites();

            // Periodic idle connection sweep (every 30s)
            long now = System.currentTimeMillis();
            if (now - lastIdleSweep > idleSweepIntervalMs) {
                sweepIdleConnections();
                lastIdleSweep = now;
            }

            int amount = selector.select(3000);
            Set<SelectionKey> selectedKeys = selector.selectedKeys();
            if (amount > 0)
            try {
                SelectionKey key = null;
                Iterator<SelectionKey> iterator = selectedKeys.iterator();
                while (iterator.hasNext()) {
                    key = iterator.next();
                    iterator.remove();

                    // Isolate each key: an exception in one connection must not
                    // abort this tick's other ready keys, and a key that keeps
                    // failing must not stay registered and spin every tick.
                    try {
                        if (!key.isValid()) {
                            continue;
                        }

                        if (key.isAcceptable()) {
                            handleAccept(serverSocketChannel, key);
                            continue;
                        }

                        if (key.isReadable()) {
                            handleRead(key);
                            continue;
                        }

                        if (key.isWritable()) {
                            handleWrite(key);
                            continue;
                        }
                    } catch (CancelledKeyException cancelled) {
                        // Key was cancelled while being handled
                    } catch (Exception exception) {
                        logger.log(Level.SEVERE, "Unhandled exception in NIO event loop", exception);
                        disconnectFailedKey(key);
                    }
                }
            } finally {
                selectedKeys.clear();
            }
            if (amount == 0) {
                noop();
            }
        }

        // --- Graceful shutdown ---
        shuttingDown = true;
        logger.log(Level.INFO, "Shutting down, draining in-flight requests (timeout={0}ms)", drainTimeoutMs);

        // Phase 1: Stop accepting new connections
        SelectionKey acceptKey = serverSocketChannel.keyFor(selector);
        if (acceptKey != null) {
            acceptKey.cancel();
        }

        // Phase 2: Wait for in-flight workers to complete
        workerPool.shutdown();
        try {
            if (!workerPool.awaitTermination(drainTimeoutMs, TimeUnit.MILLISECONDS)) {
                logger.log(Level.WARNING, "Worker pool did not drain within {0}ms, forcing shutdown", drainTimeoutMs);
                workerPool.shutdownNow();
            }
        } catch (InterruptedException e) {
            logger.log(Level.WARNING, "Worker pool shutdown interrupted, forcing shutdown", e);
            workerPool.shutdownNow();
            Thread.currentThread().interrupt();
        }

        // Phase 3: Drain completed tasks and flush pending writes
        processCompletedTasks();

        // Phase 4: Process writes and close remaining connections
        long drainDeadline = System.currentTimeMillis() + drainTimeoutMs;
        while (clientSessions.size() > 0 && System.currentTimeMillis() < drainDeadline) {
            processCompletedTasks();
            webSocketService.processPendingWrites();
            int amount = selector.select(100);
            if (amount > 0) {
                Set<SelectionKey> selectedKeys = selector.selectedKeys();
                try {
                    Iterator<SelectionKey> iterator = selectedKeys.iterator();
                    while (iterator.hasNext()) {
                        SelectionKey key = iterator.next();
                        iterator.remove();
                        if (!key.isValid()) {
                            continue;
                        }
                        if (key.isReadable()) {
                            handleRead(key);
                        } else if (key.isWritable()) {
                            handleWrite(key);
                        }
                    }
                } catch (Exception e) {
                    logger.log(Level.FINE, "Error during drain phase", e);
                } finally {
                    selectedKeys.clear();
                }
            }
        }

        // Phase 5: Force-close any remaining connections
        if (clientSessions.size() > 0) {
            logger.log(Level.WARNING, "Force-closing {0} remaining connections after drain timeout",
                clientSessions.size());
            for (SelectionKey key : selector.keys()) {
                try {
                    if (key.isValid() && key.channel() instanceof SocketChannel) {
                        SocketChannel ch = (SocketChannel) key.channel();
                        key.cancel();
                        ch.close();
                    }
                } catch (Exception e) {
                    // Best effort
                }
            }
            clientSessions.clear();
        }

        // Phase 6: Close server resources
        try {
            selector.close();
        } catch (Exception e) {
            logger.log(Level.FINE, "Error closing selector", e);
        }
        try {
            serverSocketChannel.close();
        } catch (Exception e) {
            logger.log(Level.FINE, "Error closing server socket", e);
        }

        logger.log(Level.INFO, "Server shut down complete");
        return running;
    }

    /**
     * Closes connections that have been idle during read for too long.
     */
    private void sweepIdleConnections() {
        long now = System.currentTimeMillis();
        for (SelectionKey key : selector.keys()) {
            if (!key.isValid() || !(key.channel() instanceof SocketChannel)) {
                continue;
            }
            try {
                // Connections waiting for data have read interest registered
                if ((key.interestOps() & SelectionKey.OP_READ) == 0) {
                    continue;
                }
                InternalClientSession session = (InternalClientSession) key.attachment();
                if (session == null || session.isWebSocketMode()) {
                    continue; // Skip WebSocket connections
                }
                long lastRead = session.getLastReadTime();
                if (lastRead > 0) {
                    long idleMs = now - lastRead;
                    if (idleMs > idleReadTimeoutMs) {
                        logger.log(Level.FINE, "Closing idle connection: {0} (idle={1}ms)",
                            new Object[]{session.getSessionId(), idleMs});
                        handleDisconnect(key);
                    }
                }
            } catch (Exception e) {
                // Key might be in transition — skip
            }
        }
    }

    /**
     * Closes the connection behind a key whose handler threw, so the key is
     * not left registered and re-triggered on every selector tick.
     */
    private void disconnectFailedKey(SelectionKey key) {
        try {
            if (key.channel() instanceof SocketChannel) {
                handleDisconnect(key);
            }
        } catch (Exception e) {
            logger.log(Level.FINE, "Could not disconnect failed connection cleanly", e);
            try {
                key.cancel();
                key.channel().close();
            } catch (Exception ignored) {
                // Best effort
            }
        }
    }

    private void noop() {
        try {
            TimeUnit.NANOSECONDS.sleep(50);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void handleDisconnect(SelectionKey key) throws Exception {
        InternalClientSession clientSession = readAttachment(key);

        if (clientSession.isWebSocketMode()) {
            webSocketService.handleDisconnect(clientSession);
        }

        key.cancel();
        SocketChannel client = (SocketChannel) key.channel();
        if (client.isOpen()) {
            client.close();
        }

        RestClient restClient = clientSessions.get(clientSession.getSessionId());
        clientSessions.remove(clientSession.getSessionId());
        disconnectedEvent(restClient);
    }

    private void handleAccept(ServerSocketChannel mySocket, SelectionKey key) throws Exception {
        SocketChannel client = mySocket.accept();
        if (client == null) {
            return;
        }
        RestClient restClient = new RestClient(client);

        clientSessions.put(restClient.getSessionId(), restClient);
        InternalClientSession clientSession = new InternalClientSession(restClient.getSessionId());
        clientSession.setLastReadTime(System.currentTimeMillis());

        client.configureBlocking(false);

        client.register(selector, SelectionKey.OP_READ, clientSession);
        connectedEvent(restClient);
    }

    private void handleWrite(SelectionKey key) throws Exception {
        InternalClientSession clientSession = readAttachment(key);

        // WebSocket mode: write queued frames, keep connection open
        if (clientSession.isWebSocketMode()) {
            SocketChannel client = (SocketChannel) key.channel();
            try {
                webSocketService.handleWrite(clientSession, client);
            } catch (IOException e) {
                logger.log(Level.FINER, "Client reset connection during WebSocket write: {0}", e.getMessage());
                handleDisconnect(key);
            }
            return;
        }

        SocketChannel client = (SocketChannel) key.channel();
        Response response = clientSession.getResponse();
        ByteBuffer buffer = clientSession.getWriteBuffer();

        if (buffer == null) {
            if (!shuttingDown && shouldKeepAlive(clientSession, response)
                    && response.getHeader("Connection") == null) {
                response.header("Connection", "Keep-Alive");
            }
            buffer = ByteBuffer.wrap(response.build());
            clientSession.setWriteBuffer(buffer);
        }

        if (buffer.hasRemaining()) {
            int written;
            try {
                written = client.write(buffer);
            } catch (IOException e) {
                logger.log(Level.FINER, "Client reset connection during write: {0}", e.getMessage());
                handleDisconnect(key);
                return;
            }
            if (written == 0) {
                // Socket buffer full, wait for next OP_WRITE
                return;
            }
        }

        if (buffer.hasRemaining()) {
            // Partial write, keep OP_WRITE for next selector tick
            return;
        }

        // All bytes written — decide keep-alive or close
        clientSession.setWriteBuffer(null);

        boolean keepAlive = !shuttingDown && shouldKeepAlive(clientSession, response);
        if (keepAlive && client.isOpen()) {
            InternalClientSession newSession = new InternalClientSession(clientSession.getSessionId());
            newSession.setLastReadTime(System.currentTimeMillis());
            client.register(selector, SelectionKey.OP_READ, newSession);
        } else {
            handleDisconnect(key);
        }
    }

    /**
     * HTTP/1.1 connections are persistent by default unless either side sends
     * {@code Connection: close}; HTTP/1.0 keep-alive must be requested explicitly.
     */
    private boolean shouldKeepAlive(InternalClientSession clientSession, Response response) {
        String responseConnection = response.getHeader("Connection");
        if (responseConnection != null
                && responseConnection.toLowerCase(java.util.Locale.ROOT).contains("close")) {
            return false;
        }
        String requestConnection = clientSession.getRequestConnection();
        String lowered = requestConnection == null
                ? "" : requestConnection.toLowerCase(java.util.Locale.ROOT);
        if (lowered.contains("close")) {
            return false;
        }
        String protocol = clientSession.getRequestProtocol();
        if (protocol == null || protocol.equalsIgnoreCase("HTTP/1.1")) {
            return true;
        }
        return lowered.contains("keep-alive");
    }

    /**
     * Writes the {@code 100 Continue} interim response so a client stops
     * waiting before uploading the body.
     *
     * <p>25 bytes on a freshly accepted socket fit in the send buffer, so a
     * zero-byte write means the buffer was unexpectedly full: nothing reached
     * the wire, the flag stays unset and a later read event retries. A partial
     * write would leave half an interim response on the wire and the connection
     * unusable, so it is reported as a failure and the caller disconnects.</p>
     *
     * @return {@code false} when the connection can no longer be trusted
     */
    private boolean writeInterimContinue(SocketChannel client, RequestAccumulator accumulated) {
        ByteBuffer interim = ByteBuffer.wrap(CONTINUE_INTERIM);
        try {
            int written = client.write(interim);
            if (written == 0) {
                return true;
            }
            if (interim.hasRemaining()) {
                logger.warning("Partial write of the 100 Continue interim response");
                return false;
            }
            accumulated.markContinueSent();
            return true;
        } catch (IOException e) {
            logger.log(Level.FINER, "Could not send 100 Continue: {0}", e.getMessage());
            return false;
        }
    }

    private void handleRead(SelectionKey key) throws Exception {
        InternalClientSession clientSession = readAttachment(key);
        SocketChannel client = (SocketChannel) key.channel();
        RestClient restClient = clientSessions.get(clientSession.getSessionId());

        // WebSocket mode: read raw bytes and dispatch frames
        if (clientSession.isWebSocketMode()) {
            dataBuffer.clear();
            int read;
            try {
                read = client.read(dataBuffer);
            } catch (IOException e) {
                handleDisconnect(key);
                return;
            }
            if (read > 0) {
                dataBuffer.flip();
                byte[] bytes = new byte[read];
                dataBuffer.get(bytes);
                webSocketService.handleFrame(bytes, clientSession, key, client);
            } else if (read == -1) {
                handleDisconnect(key);
                return;
            }
            return;
        }

        // A request may arrive over several reads: headers in one segment, body
        // in the next. Buffer until the whole request is present rather than
        // parsing the first segment and silently losing the rest.
        RequestAccumulator accumulated = clientSession.getReadAccumulator();
        dataBuffer.clear();

        int readResult;
        try {
            readResult = client.read(dataBuffer);
            while (readResult > 0) {
                dataBuffer.flip();
                byte[] chunk = new byte[dataBuffer.limit()];
                dataBuffer.get(chunk);
                dataBuffer.clear();
                accumulated.append(chunk);

                if (accumulated.size() > maxRequestBytes) {
                    // Refuse rather than hand an endpoint a truncated body.
                    Response tooLarge = new Response().PayloadTooLarge()
                            .data("Request exceeds " + maxRequestBytes + " bytes");
                    InternalClientSession tooLargeSession = new InternalClientSession(
                            clientSession.getSessionId(), tooLarge);
                    tooLargeSession.setRequestConnection("close");
                    key.interestOps(SelectionKey.OP_WRITE);
                    key.attach(tooLargeSession);
                    return;
                }
                if (accumulated.isComplete()) {
                    break;
                }
                readResult = client.read(dataBuffer);
            }
        } catch (IOException e) {
            logger.log(Level.FINER, "Client reset connection during read: {0}", e.getMessage());
            handleDisconnect(key);
            return;
        }

        if (readResult == -1 && !accumulated.isComplete()) {
            // Peer half-closed with a partial request: no more bytes can ever
            // arrive, so waiting would spin on the EOF.
            handleDisconnect(key);
            return;
        }

        if (accumulated.isEmpty()) {
            return;
        }

        // Invalid chunk framing can never become a valid request, so refuse it
        // immediately instead of waiting for a delimiter that will not come.
        if (accumulated.isMalformed()) {
            Response badRequest = new Response().BadRequest().data("Malformed request body framing");
            InternalClientSession errorSession = new InternalClientSession(
                    clientSession.getSessionId(), badRequest);
            // The remaining bytes on the connection are unframed; do not reuse it.
            errorSession.setRequestConnection("close");
            key.interestOps(SelectionKey.OP_WRITE);
            key.attach(errorSession);
            return;
        }

        // Refresh the idle timer for every segment — a slow upload that is
        // still making progress must not be swept away as idle.
        clientSession.setLastReadTime(System.currentTimeMillis());

        if (!accumulated.isComplete()) {
            // A client that sent "Expect: 100-continue" is holding the body
            // back until it hears from us — curl waits up to a second.
            if (accumulated.shouldSendContinue() && !writeInterimContinue(client, accumulated)) {
                handleDisconnect(key);
                return;
            }
            // Partial request; stay registered for OP_READ and wait for more.
            return;
        }

        String data = new String(accumulated.toByteArray(), StandardCharsets.UTF_8);
        clientSession.clearReadAccumulator();

        if (data.length() > 0) {
            notifyEvent(data);
            RestHttpRequest request;
            try {
                request = parseRequest(restClient, data);
            } catch (IllegalArgumentException malformed) {
                Response badRequest = new Response().BadRequest().data("Malformed request");
                InternalClientSession errorSession = new InternalClientSession(
                        clientSession.getSessionId(), badRequest);
                errorSession.setRequestConnection("close");
                key.interestOps(SelectionKey.OP_WRITE);
                key.attach(errorSession);
                return;
            }

            // Health check bypass — runs inline on event loop, no worker pool
            if (request.getMethod().equals("GET") && request.getContextPath().equals(healthPath)) {
                Response healthResponse = healthService.execute();
                healthResponse.header("Connection", "close");
                InternalClientSession healthSession = new InternalClientSession(
                    clientSession.getSessionId(), healthResponse);
                key.interestOps(SelectionKey.OP_WRITE);
                key.attach(healthSession);
                return;
            }

            // HTTP/1.1 requires Host header (RFC 7230 §5.4); HTTP/1.0 does not
            String hostHeader = request.getHeader("Host");
            if ("HTTP/1.1".equalsIgnoreCase(request.getProtocol())
                    && (hostHeader == null || hostHeader.trim().isEmpty())) {
                Response badRequest = new Response().BadRequest().data("HTTP/1.1 requires Host header");
                InternalClientSession errorSession = new InternalClientSession(
                    clientSession.getSessionId(), badRequest);
                errorSession.setRequestProtocol(request.getProtocol());
                errorSession.setRequestConnection("close");
                key.interestOps(SelectionKey.OP_WRITE);
                key.attach(errorSession);
                return;
            }

            // Store Connection header for keep-alive decision in handleWrite
            String connectionHeader = request.getHeader("Connection");
            clientSession.setRequestProtocol(request.getProtocol());
            if (connectionHeader != null) {
                clientSession.setRequestConnection(connectionHeader);
            }

            // Check for WebSocket upgrade before normal routing
            if (webSocketService.isWebSocketUpgrade(request)) {
                try {
                    webSocketService.handleUpgrade(request, client, key, clientSession);
                } catch (IOException e) {
                    logger.log(Level.FINER, "Client reset connection during WebSocket upgrade: {0}", e.getMessage());
                    handleDisconnect(key);
                }
                return;
            }

            // Create a worker session and offload endpoint processing to the thread pool
            key.interestOps(0);
            InternalClientSession workerSession = new InternalClientSession(clientSession.getSessionId());
            workerSession.setRequestStartTime(System.currentTimeMillis());
            workerSession.setRequestProtocol(request.getProtocol());
            if (connectionHeader != null) {
                workerSession.setRequestConnection(connectionHeader);
            }
            try {
                workerPool.submit(new WorkerTask(key, workerSession, request));
            } catch (RejectedExecutionException e) {
                // Back-pressure: pool queue full, return 503 immediately
                Response overloadResponse = new Response().ServiceUnavailable();
                InternalClientSession errorSession = new InternalClientSession(
                    clientSession.getSessionId(), overloadResponse);
                errorSession.setRequestProtocol(request.getProtocol());
                if (connectionHeader != null) {
                    errorSession.setRequestConnection(connectionHeader);
                }
                key.interestOps(SelectionKey.OP_WRITE);
                key.attach(errorSession);
                selector.wakeup();
            }
        }

    }

    private void processCompletedTasks() {
        CompletedTask completed;
        while ((completed = completionQueue.poll()) != null) {
            SelectionKey completedKey = completed.key;
            if (!completedKey.isValid()) {
                // Client disconnected before worker finished; discard
                continue;
            }
            InternalClientSession workerSession = completed.session;
            Response response = workerSession.getResponse();
            if (response == null) {
                // Safety: worker failed to set response
                response = new Response().InternalServerError().ContentType("text/plain")
                        .data("Internal server error");
            }
            InternalClientSession writeSession = new InternalClientSession(
                workerSession.getSessionId(), response);
            // Preserve the connection header for keep-alive decision
            String connHeader = workerSession.getRequestConnection();
            if (connHeader != null) {
                writeSession.setRequestConnection(connHeader);
            }
            writeSession.setRequestProtocol(workerSession.getRequestProtocol());
            try {
                completedKey.attach(writeSession);
                completedKey.interestOps(SelectionKey.OP_WRITE);
            } catch (Exception e) {
                // Key was cancelled/closed between isValid() check and now
                logger.log(Level.FINE, "Key cancelled between isValid and attach in processCompletedTasks", e);
            }
        }
    }

    /** Worker-to-event-loop handoff: the selector thread mutates the key. */
    private static final class CompletedTask {
        final SelectionKey key;
        final InternalClientSession session;

        CompletedTask(SelectionKey key, InternalClientSession session) {
            this.key = key;
            this.session = session;
        }
    }

    private InternalClientSession readAttachment(SelectionKey key) throws Exception {
        if (key.attachment() != null) {
            return (InternalClientSession) key.attachment();
        }
        throw new Exception("Unregistered client read (no session)");
    }

    private RestHttpRequest parseRequest(RestClient restClient, String headerData) {
        return requestParser.parse(headerData, restClient,
                documentationEndpoint::containsKey,
                this::requestEvent);
    }

    private Response handleRequestMapping(RestHttpRequest request,
            Map<String, RestEndpoint> requestMap, RestActionService restAction) throws Exception {
        String contextPath = request.getContextPath();
        if ((contextPath.trim().equals("") || contextPath.trim().equals("/")) && request.getQueryStrings().containsKey("jsd")) {
            API api = new API();
            for (Service service : documentationEndpoint.values()) {
                api.addService(service);
            }
            return new Response().OK().ContentType("application/json").model(api);

        }

        if (documentationEndpoint.containsKey(contextPath)) {
            return new Response().OK().ContentType("application/json").model(documentationEndpoint.get(contextPath));
        }

        // Endpoint matching has priority over static document serving.
        if (requestMap == null) {
            return new Response().MethodNotAllowed();
        }

        // Run request filters for ALL requests, even those without a matching endpoint.
        // This allows filters (e.g. rate limiting, auth, custom root-path handlers) to
        // intercept any request regardless of whether an @Action endpoint exists for it.
        HttpModule.EndpointInfo endpointInfo = restAction != null
            ? new HttpModule.EndpointInfo(restAction.getEndpoint().getPath(), restAction.getEndpoint().getResolvedMethod(), restAction.getEndpoint().getObject())
            : null;
        for (HttpModule.RequestFilter filter : requestFilters) {
            Response filterResponse = filter.filter(request, endpointInfo);
            if (filterResponse != null) {
                return filterResponse;
            }
        }

        if (restAction != null) {
            return restAction.process(request);
        }

        // No endpoint matched and no filter intercepted — fall through to static document serving
        return staticContentHandler.serve(contextPath, request, getDocumentRoot());
    }

    private class WorkerTask implements Runnable {
        private final SelectionKey key;
        private final InternalClientSession clientSession;
        private final RestHttpRequest request;

        WorkerTask(SelectionKey key, InternalClientSession clientSession, RestHttpRequest request) {
            this.key = key;
            this.clientSession = clientSession;
            this.request = request;
        }

        @Override
        public void run() {
            Response response;
            EndpointRouter.RoutingSnapshot snapshot = endpointRouter.currentSnapshot();
            long startTime = clientSession.getRequestStartTime();
            if (startTime <= 0) {
                startTime = System.currentTimeMillis();
            }
            long elapsed = System.currentTimeMillis() - startTime;

            try {
                String methodKey = request.getMethod().toLowerCase(java.util.Locale.ROOT);
                Map<String, RestEndpoint> requestMap = snapshot.mapping.get(methodKey);
                RestActionService restAction = endpointRouter.route(snapshot, methodKey, requestMap, request);
                int effectiveTimeout = resolveTimeout(restAction);
                if (effectiveTimeout > 0 && elapsed > effectiveTimeout) {
                    logger.log(Level.FINE, "Request timeout: {0} {1} (elapsed={2}ms, timeout={3}ms)",
                        new Object[]{request.getMethod(), request.getContextPath(), elapsed, effectiveTimeout});
                    response = new Response().RequestTimeout().ContentType("text/plain").data("Request Timeout");
                    clientSession.setResponse(response);
                    completionQueue.add(new CompletedTask(key, clientSession));
                    selector.wakeup();
                    return;
                }
                response = handleRequestMapping(request, requestMap, restAction);
                if (effectiveTimeout > 0 && System.currentTimeMillis() - startTime > effectiveTimeout) {
                    logger.log(Level.FINE, "Request timed out during processing: {0} {1} (timeout={2}ms)",
                        new Object[]{request.getMethod(), request.getContextPath(), effectiveTimeout});
                    response = new Response().RequestTimeout().ContentType("text/plain").data("Request Timeout");
                }
            } catch (Exception e) {
                logger.log(Level.SEVERE, "Worker task failed for " + request.getMethod() + " " + request.getContextPath(), e);
                try {
                    response = new Response().InternalServerError().ContentType("text/plain")
                            .data("Internal server error");
                } catch (Exception inner) {
                    logger.log(Level.WARNING, "Failed to build 500 error response", inner);
                    response = new Response().InternalServerError();
                }
            }
            if (ResponseCompressor.acceptsGzip(request)) {
                ResponseCompressor.compress(response);
            }
            clientSession.setResponse(response);
            completionQueue.add(new CompletedTask(key, clientSession));
            selector.wakeup();
        }

        /**
         * Resolves the effective request timeout for this request.
         * Checks the endpoint's {@code @Timeout} annotation first,
         * then falls back to the global {@code defaultRequestTimeoutMs}.
         * Returns 0 if no timeout should be applied.
         */
        private int resolveTimeout(RestActionService restAction) {
            if (restAction != null) {
                Integer timeoutMs = restAction.getEndpoint().getTimeoutMs();
                if (timeoutMs != null) {
                    return timeoutMs;
                }
            }
            return defaultRequestTimeoutMs;
        }
    }

}
