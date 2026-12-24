package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * Thread-scoped access to the request being handled. Package-private on
 * purpose: endpoints must read the request through a {@code RestHttpRequest}
 * method parameter or an {@code @Inject RestHttpRequest} field, so request
 * access is detectable and caches never serve another client's response.
 */
final class RequestContext {

    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static final RestHttpRequest PROXY = new Proxy();

    private RequestContext() {
    }

    static RestHttpRequest proxy() {
        return PROXY;
    }

    static Scope bind(RestHttpRequest request) {
        Scope previous = CURRENT.get();
        CURRENT.set(new Scope(request));
        return previous;
    }

    static void restore(Scope previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    static boolean currentRequestWasAccessed() {
        Scope scope = CURRENT.get();
        return scope != null && scope.accessed;
    }

    private static RestHttpRequest current() {
        Scope scope = CURRENT.get();
        if (scope == null || scope.request == null) {
            throw new IllegalStateException(
                    "RestHttpRequest is only available on the thread invoking the request handler");
        }
        scope.accessed = true;
        return scope.request;
    }

    static final class Scope {

        final RestHttpRequest request;
        boolean accessed;

        Scope(RestHttpRequest request) {
            this.request = request;
        }
    }

    private static final class Proxy extends RestHttpRequest {

        Proxy() {
            super(java.util.Collections.<String, String>emptyMap(),
                    java.util.Collections.<String, String>emptyMap(),
                    java.util.Collections.<String, String>emptyMap(),
                    null, null, null, "", "", "");
        }

        @Override
        public String getHeader(String key) {
            return current().getHeader(key);
        }

        @Override
        public String getQueryKey(String key) {
            return current().getQueryKey(key);
        }

        @Override
        public List<String> getQueryStringValues(String key) {
            return current().getQueryStringValues(key);
        }

        @Override
        public String getPost(String key) {
            return current().getPost(key);
        }

        @Override
        public List<String> getPostValues(String key) {
            return current().getPostValues(key);
        }

        @Override
        public void addCustom(String key, Object obj) {
            current().addCustom(key, obj);
        }

        @Override
        public void clearCustom(String key) {
            current().clearCustom(key);
        }

        @Override
        public Object getCustom(String key) {
            return current().getCustom(key);
        }

        @Override
        public Map<String, Object> getCustomObjects() {
            return current().getCustomObjects();
        }

        @Override
        public Map<String, String> getHeaders() {
            return current().getHeaders();
        }

        @Override
        public Map<String, String> getQueryStrings() {
            return current().getQueryStrings();
        }

        @Override
        public Map<String, String> getPostParams() {
            return current().getPostParams();
        }

        @Override
        public InputStream getInputStream() {
            return current().getInputStream();
        }

        @Override
        public String getContextPath() {
            return current().getContextPath();
        }

        @Override
        public String getMethod() {
            return current().getMethod();
        }

        @Override
        public String getRemoteAddress() {
            return current().getRemoteAddress();
        }

        @Override
        public void setRemoteAddress(String remoteAddress) {
            current().setRemoteAddress(remoteAddress);
        }

        @Override
        public String getProtocol() {
            return current().getProtocol();
        }

        @Override
        public void setProtocol(String protocol) {
            current().setProtocol(protocol);
        }

        @Override
        public void addHeader(String key, String value) {
            current().addHeader(key, value);
        }

        @Override
        public String getContentType() {
            return current().getContentType();
        }

        @Override
        public String getRawPost() {
            return current().getRawPost();
        }

        @Override
        public String toString() {
            return current().toString();
        }
    }
}
