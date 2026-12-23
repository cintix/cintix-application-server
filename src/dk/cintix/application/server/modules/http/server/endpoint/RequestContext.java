package dk.cintix.application.server.modules.http.server.endpoint;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * Thread-scoped access to the request being handled. The injected
 * {@code @Inject RestHttpRequest} field holds {@link #proxy()} so concurrent
 * requests sharing an endpoint instance never see each other's request.
 */
public final class RequestContext {

    private static final ThreadLocal<RestHttpRequest> CURRENT = new ThreadLocal<>();
    private static final RestHttpRequest PROXY = new Proxy();

    private RequestContext() {
    }

    public static RestHttpRequest proxy() {
        return PROXY;
    }

    public static RestHttpRequest currentRequest() {
        return CURRENT.get();
    }

    public static RestHttpRequest bind(RestHttpRequest request) {
        RestHttpRequest previous = CURRENT.get();
        CURRENT.set(request);
        return previous;
    }

    public static void restore(RestHttpRequest previous) {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    private static RestHttpRequest current() {
        RestHttpRequest request = CURRENT.get();
        if (request == null) {
            throw new IllegalStateException(
                    "RestHttpRequest is only available on the thread invoking the request handler");
        }
        return request;
    }

    private static final class Proxy extends RestHttpRequest {

        Proxy() {
            super(null, null, null, null, null, null, null);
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
