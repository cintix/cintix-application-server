package dk.cintix.application.server.rest;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Cache;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.RestActionService;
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
        RestEndpoint endpoint = new RestEndpoint("/whoami-injected", method, endpointObject);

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
}
