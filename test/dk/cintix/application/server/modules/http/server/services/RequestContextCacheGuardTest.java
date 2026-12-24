package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Cache;
import dk.cintix.application.server.infrastructure.annotations.Static;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;

public class RequestContextCacheGuardTest {

    private static RestHttpRequest helperProxy;

    public void runAll() throws Exception {
        requestContext_isNotPubliclyAccessible();
        indirectRequestAccess_bypassesDynamicCache();
        indirectRequestAccess_bypassesStaticCache();
    }

    public void requestContext_isNotPubliclyAccessible() throws Exception {
        // Arrange
        Class<?> context = Class.forName(
                "dk.cintix.application.server.modules.http.server.services.RequestContext");

        // Assert — helpers outside the server cannot read the current request
        TestSupport.assertFalse(Modifier.isPublic(context.getModifiers()),
                "RequestContext must be package-private");
        for (Method method : context.getDeclaredMethods()) {
            TestSupport.assertFalse(Modifier.isPublic(method.getModifiers()),
                    "RequestContext must not expose public method: " + method.getName());
        }
    }

    public void indirectRequestAccess_bypassesDynamicCache() throws Exception {
        // Arrange — an endpoint with no @Inject field and no request parameter,
        // reading the request indirectly through a helper (the proxy is stashed
        // outside the endpoint class on purpose).
        HelperAccessEndpoint endpointObject = new HelperAccessEndpoint();
        Method method = HelperAccessEndpoint.class.getDeclaredMethod("dynamicMe");
        RestEndpoint endpoint = new RestEndpoint("/helper-dynamic", method, endpointObject);
        helperProxy = RequestContext.proxy();
        try {
            // Act
            Response alice = new RestActionService(endpoint, Collections.<String>emptyList())
                    .process(requestWithClient("alice"));
            Response bob = new RestActionService(endpoint, Collections.<String>emptyList())
                    .process(requestWithClient("bob"));

            // Assert
            TestSupport.assertEquals("alice", bodyFromResponse(alice), "Alice should get her own response");
            TestSupport.assertEquals("bob", bodyFromResponse(bob),
                    "Indirect request access must bypass @Cache regardless of static detection");
        } finally {
            helperProxy = null;
        }
    }

    public void indirectRequestAccess_bypassesStaticCache() throws Exception {
        // Arrange
        HelperAccessEndpoint endpointObject = new HelperAccessEndpoint();
        Method method = HelperAccessEndpoint.class.getDeclaredMethod("staticMe");
        RestEndpoint endpoint = new RestEndpoint("/helper-static", method, endpointObject);
        helperProxy = RequestContext.proxy();
        try {
            // Act
            Response alice = new RestActionService(endpoint, Collections.<String>emptyList())
                    .process(requestWithClient("alice"));
            Response bob = new RestActionService(endpoint, Collections.<String>emptyList())
                    .process(requestWithClient("bob"));

            // Assert
            TestSupport.assertEquals("alice", bodyFromResponse(alice), "Alice should get her own response");
            TestSupport.assertEquals("bob", bodyFromResponse(bob),
                    "Indirect request access must bypass @Static regardless of static detection");
        } finally {
            helperProxy = null;
        }
    }

    private static RestHttpRequest requestWithClient(String client) {
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Client", client);
        return new RestHttpRequest(
                headers,
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "GET", "/helper", "");
    }

    private String bodyFromResponse(Response response) {
        String raw = new String(response.build());
        int split = raw.indexOf("\r\n\r\n");
        if (split == -1) {
            return "";
        }
        return raw.substring(split + 4);
    }

    public static class HelperAccessEndpoint {

        @Action(path = "/helper-dynamic", consume = "*/*")
        @Cache(timeToLive = 5000, size = 100)
        public Response dynamicMe() {
            return new Response().OK().ContentType("text/plain")
                    .data(helperProxy.getHeader("X-Client"));
        }

        @Action(path = "/helper-static", consume = "*/*")
        @Static
        public Response staticMe() {
            return new Response().OK().ContentType("text/plain")
                    .data(helperProxy.getHeader("X-Client"));
        }
    }
}
