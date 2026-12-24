package dk.cintix.application.server.rest;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Cache;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.RestActionService;
import dk.cintix.application.server.modules.http.server.services.RequestInjection;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;

public class RestActionCacheKeyTest {

    public void runAll() throws Exception {
        cacheKeysIncludeResolvedMethodArguments();
        cachedEndpointWithRequestParameter_doesNotShareResponseAcrossClients();
        cachedEndpointWithInjectedRequest_doesNotShareResponseAcrossClients();
        cachedEndpointWithInheritedInjectedRequest_doesNotShareResponseAcrossClients();
        cachedEndpointWithPojoBody_keyedByRawBody();
        cachedResponse_isCopiedPerHit();
    }

    public void cacheKeysIncludeResolvedMethodArguments() throws Exception {
        // Arrange
        CachedEchoEndpoint endpointObject = new CachedEchoEndpoint();
        Method method = CachedEchoEndpoint.class.getDeclaredMethod("echo", String.class);
        RestEndpoint endpoint = new RestEndpoint("/echo/{value}", method, endpointObject);

        RestHttpRequest request = new RestHttpRequest(new LinkedHashMap<String, String>(), new LinkedHashMap<String, String>(), new LinkedHashMap<String, String>(), null, "GET", "/echo/a", "");

        // Act
        Response first = new RestActionService(endpoint, Arrays.asList("A")).process(request);
        Response second = new RestActionService(endpoint, Arrays.asList("B")).process(request);

        // Assert
        String firstBody = bodyFromResponse(first);
        String secondBody = bodyFromResponse(second);
        TestSupport.assertEquals("A", firstBody, "First response body mismatch");
        TestSupport.assertEquals("B", secondBody, "Cache key should include argument values");
    }

    public void cachedEndpointWithRequestParameter_doesNotShareResponseAcrossClients() throws Exception {
        // Arrange
        CachedRequestParamEndpoint endpointObject = new CachedRequestParamEndpoint();
        Method method = CachedRequestParamEndpoint.class.getDeclaredMethod("whoami", RestHttpRequest.class);
        RestEndpoint endpoint = new RestEndpoint("/whoami", method, endpointObject);

        // Act
        Response alice = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestWithClient("alice"));
        Response bob = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestWithClient("bob"));

        // Assert
        TestSupport.assertEquals("alice", bodyFromResponse(alice), "Alice should get her own response");
        TestSupport.assertEquals("bob", bodyFromResponse(bob),
                "Cached endpoint reading the request must not serve another client's cached response");
    }

    public void cachedEndpointWithInjectedRequest_doesNotShareResponseAcrossClients() throws Exception {
        // Arrange
        CachedInjectedEndpoint endpointObject = new CachedInjectedEndpoint();
        Method method = CachedInjectedEndpoint.class.getDeclaredMethod("whoami");
        RestEndpoint endpoint = new RestEndpoint("/whoami-injected", method, endpointObject,
                RequestInjection.installProxy(endpointObject));

        // Act
        Response alice = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestWithClient("alice"));
        Response bob = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestWithClient("bob"));

        // Assert
        TestSupport.assertEquals("alice", bodyFromResponse(alice), "Alice should get her own response");
        TestSupport.assertEquals("bob", bodyFromResponse(bob),
                "Cached endpoint with @Inject RestHttpRequest must not serve another client's cached response");
    }

    public void cachedEndpointWithInheritedInjectedRequest_doesNotShareResponseAcrossClients() throws Exception {
        // Arrange — the @Inject field is declared in a parent class
        InheritedInjectedEndpoint endpointObject = new InheritedInjectedEndpoint();
        Method method = InheritedInjectedEndpoint.class.getDeclaredMethod("whoami");
        RestEndpoint endpoint = new RestEndpoint("/whoami-inherited", method, endpointObject,
                RequestInjection.installProxy(endpointObject));

        // Act
        Response alice = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestWithClient("alice"));
        Response bob = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestWithClient("bob"));

        // Assert
        TestSupport.assertEquals("alice", bodyFromResponse(alice), "Alice should get her own response");
        TestSupport.assertEquals("bob", bodyFromResponse(bob),
                "Cached endpoint with an @Inject field in a parent class must inject the request");
    }

    public void cachedEndpointWithPojoBody_keyedByRawBody() throws Exception {
        // Arrange — the body is deserialized into a POJO before invocation
        CachedPojoEndpoint endpointObject = new CachedPojoEndpoint();
        Method method = CachedPojoEndpoint.class.getDeclaredMethod("save", PojoBody.class);
        RestEndpoint endpoint = new RestEndpoint("/pojo", method, endpointObject);
        RestHttpRequest firstRequest = postJson("/pojo", "{\"name\":\"a\"}");
        RestHttpRequest secondRequest = postJson("/pojo", "{\"name\":\"a\"}");
        RestHttpRequest otherRequest = postJson("/pojo", "{\"name\":\"b\"}");

        // Act
        Response first = new RestActionService(endpoint, Collections.<String>emptyList()).process(firstRequest);
        Response second = new RestActionService(endpoint, Collections.<String>emptyList()).process(secondRequest);
        Response other = new RestActionService(endpoint, Collections.<String>emptyList()).process(otherRequest);

        // Assert — identical raw body hits the cache, a different body misses
        TestSupport.assertEquals("a:1", bodyFromResponse(first), "First POJO request mismatch");
        TestSupport.assertEquals("a:1", bodyFromResponse(second), "Identical raw body should hit the cache");
        TestSupport.assertEquals("b:2", bodyFromResponse(other),
                "Different raw body must use a separate cache key");
    }

    public void cachedResponse_isCopiedPerHit() throws Exception {
        // Arrange
        CachedHeaderEndpoint endpointObject = new CachedHeaderEndpoint();
        Method method = CachedHeaderEndpoint.class.getDeclaredMethod("value");
        RestEndpoint endpoint = new RestEndpoint("/header-cache", method, endpointObject);

        // Act
        Response first = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestFor("/header-cache"));
        first.header("X-Mutated", "yes");
        Response second = new RestActionService(endpoint, Collections.<String>emptyList())
                .process(requestFor("/header-cache"));

        // Assert — mutation of the first response must not affect the cached entry
        String secondRaw = new String(second.build());
        TestSupport.assertEquals("1", bodyFromResponse(second), "Cached endpoint should still hit");
        TestSupport.assertFalse(secondRaw.contains("X-Mutated"),
                "A cached response must be copied so client-side mutation cannot leak: " + secondRaw);
    }

    private static RestHttpRequest postJson(String path, String body) {
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        return new RestHttpRequest(
                headers,
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "POST", path, body);
    }

    private static RestHttpRequest requestFor(String path) {
        return new RestHttpRequest(
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "GET", path, "");
    }

    private static RestHttpRequest requestWithClient(String client) {
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Client", client);
        return new RestHttpRequest(
                headers,
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "GET", "/whoami", "");
    }

    private String bodyFromResponse(Response response) {
        String raw = new String(response.build());
        int split = raw.indexOf("\r\n\r\n");
        if (split == -1) {
            return "";
        }
        return raw.substring(split + 4);
    }

    public static class CachedEchoEndpoint {
        @Action(path = "/echo/{value}", consume = "*/*")
        @Cache(timeToLive = 5000, size = 100)
        public Response echo(String value) {
            return new Response().OK().ContentType("text/plain").data(value);
        }
    }

    public static class CachedRequestParamEndpoint {
        @Action(path = "/whoami", consume = "*/*")
        @Cache(timeToLive = 5000, size = 100)
        public Response whoami(RestHttpRequest request) {
            return new Response().OK().ContentType("text/plain").data(request.getHeader("X-Client"));
        }
    }

    public static class CachedInjectedEndpoint {
        @Inject
        RestHttpRequest injectedRequest;

        @Action(path = "/whoami-injected", consume = "*/*")
        @Cache(timeToLive = 5000, size = 100)
        public Response whoami() {
            return new Response().OK().ContentType("text/plain")
                    .data(injectedRequest.getHeader("X-Client"));
        }
    }

    public static class BaseInjectedEndpoint {
        @Inject
        private RestHttpRequest injectedRequest;

        protected RestHttpRequest request() {
            return injectedRequest;
        }
    }

    public static class InheritedInjectedEndpoint extends BaseInjectedEndpoint {
        @Action(path = "/whoami-inherited", consume = "*/*")
        @Cache(timeToLive = 5000, size = 100)
        public Response whoami() {
            return new Response().OK().ContentType("text/plain")
                    .data(request().getHeader("X-Client"));
        }
    }

    public static class PojoBody {
        public String name;
    }

    public static class CachedPojoEndpoint {
        private int calls;

        @Action(path = "/pojo", consume = "application/json")
        @Cache(timeToLive = 100, size = 100)
        public Response save(PojoBody body) {
            calls++;
            return new Response().OK().ContentType("text/plain").data(body.name + ":" + calls);
        }
    }

    public static class CachedHeaderEndpoint {
        private int calls;

        @Action(path = "/header-cache", consume = "*/*")
        @Cache(timeToLive = 100, size = 100)
        public Response value() {
            calls++;
            return new Response().OK().ContentType("text/plain")
                    .header("X-Tag", "v").data(String.valueOf(calls));
        }
    }
}
