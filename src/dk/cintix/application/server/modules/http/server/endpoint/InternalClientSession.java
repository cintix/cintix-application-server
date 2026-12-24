package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.WebSocketSession;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 *
 * @author cix
 */
public class InternalClientSession {

    private String sessionId;
    private Response response;
    private ByteBuffer writeBuffer;
    private RequestAccumulator readAccumulator;

    private long lastReadTime;
    private String requestConnection;
    private String requestProtocol;
    private long requestStartTime;

    private boolean webSocketMode;
    private WebSocketSession webSocketSession;
    private WebSocketSessionImpl webSocketImpl;
    private String webSocketPath;
    private ByteBuffer webSocketBuffer;
    private Integer fragmentOpcode;
    private ByteArrayOutputStream fragmentBuffer;
    private boolean webSocketDisconnectRequested;

    public InternalClientSession() {
    }

    public InternalClientSession(String sessionId) {
        this.sessionId = sessionId;
    }

    public InternalClientSession(String sessionId, Response response) {
        this.sessionId = sessionId;
        this.response = response;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public Response getResponse() {
        return response;
    }

    public void setResponse(Response response) {
        this.response = response;
    }

    /**
     * The in-flight request buffer for this connection, created on first use.
     *
     * <p>It lives on the session so that a request split across several reads
     * keeps accumulating rather than being parsed truncated. {@code handleWrite}
     * replaces the session object before the connection is re-registered for
     * reading, so the buffer naturally belongs to exactly one request.</p>
     */
    RequestAccumulator getReadAccumulator() {
        if (readAccumulator == null) {
            readAccumulator = new RequestAccumulator();
        }
        return readAccumulator;
    }

    /**
     * Drops the buffered request bytes. Called once the request has been parsed
     * so the memory is released before the response is written.
     */
    void clearReadAccumulator() {
        readAccumulator = null;
    }

    public ByteBuffer getWriteBuffer() {
        return writeBuffer;
    }

    public void setWriteBuffer(ByteBuffer writeBuffer) {
        this.writeBuffer = writeBuffer;
    }

    public long getLastReadTime() {
        return lastReadTime;
    }

    public void setLastReadTime(long lastReadTime) {
        this.lastReadTime = lastReadTime;
    }

    public String getRequestConnection() {
        return requestConnection;
    }

    public void setRequestConnection(String requestConnection) {
        this.requestConnection = requestConnection;
    }

    public String getRequestProtocol() {
        return requestProtocol;
    }

    public void setRequestProtocol(String requestProtocol) {
        this.requestProtocol = requestProtocol;
    }

    public long getRequestStartTime() {
        return requestStartTime;
    }

    public void setRequestStartTime(long requestStartTime) {
        this.requestStartTime = requestStartTime;
    }

    public boolean isWebSocketMode() {
        return webSocketMode;
    }

    public void setWebSocketMode(boolean webSocketMode) {
        this.webSocketMode = webSocketMode;
    }

    public WebSocketSession getWebSocketSession() {
        return webSocketSession;
    }

    public void setWebSocketSession(WebSocketSession webSocketSession) {
        this.webSocketSession = webSocketSession;
    }

    public WebSocketSessionImpl getWebSocketImpl() {
        return webSocketImpl;
    }

    public void setWebSocketImpl(WebSocketSessionImpl webSocketImpl) {
        this.webSocketImpl = webSocketImpl;
    }

    public String getWebSocketPath() {
        return webSocketPath;
    }

    public void setWebSocketPath(String webSocketPath) {
        this.webSocketPath = webSocketPath;
    }

    public ByteBuffer getWebSocketBuffer() {
        return webSocketBuffer;
    }

    public void setWebSocketBuffer(ByteBuffer webSocketBuffer) {
        this.webSocketBuffer = webSocketBuffer;
    }

    public Integer getFragmentOpcode() {
        return fragmentOpcode;
    }

    public void setFragmentOpcode(Integer fragmentOpcode) {
        this.fragmentOpcode = fragmentOpcode;
    }

    public ByteArrayOutputStream getFragmentBuffer() {
        return fragmentBuffer;
    }

    public void setFragmentBuffer(ByteArrayOutputStream fragmentBuffer) {
        this.fragmentBuffer = fragmentBuffer;
    }

    public boolean isWebSocketDisconnectRequested() {
        return webSocketDisconnectRequested;
    }

    public void setWebSocketDisconnectRequested(boolean webSocketDisconnectRequested) {
        this.webSocketDisconnectRequested = webSocketDisconnectRequested;
    }

    @Override
    public String toString() {
        return "InternalClientSession{" + "sessionId=" + sessionId + ", response=" + response + '}';
    }

}
