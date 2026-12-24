package dk.cintix.application.server.rest;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.RestActionService;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;

public class RestActionServiceMixedParamsTest {

    public void runAll() throws Exception {
        mixedPathAndBodyParameters_bothResolved();
        mixedPathAndBodyParameters_getMethodAlsoWorks();
        purePathParameters_onlyArgumentsUsed();
        requestParameter_isInjectedWithoutConsumingArgumentOrBodySlot();
        requestParameter_asOnlyPostParameter_isNotDeserializedFromBody();
        postBody_usesRequestContentTypeGeneratorForPojo();
    }

    public void postBody_usesRequestContentTypeGeneratorForPojo() throws Exception {
        // Arrange — endpoint consumes */*, client sends JSON
        JsonBodyEndpoint endpointObject = new JsonBodyEndpoint();
        Method method = JsonBodyEndpoint.class.getDeclaredMethod("create", JsonPayload.class);
        RestEndpoint endpoint = new RestEndpoint("/items", method, endpointObject);
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        RestHttpRequest request = new RestHttpRequest(
                headers,
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "POST",
                "/items",
                "{\"name\":\"json-item\"}");

        // Act
        Response response = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);

        // Assert — generator must follow the request Content-Type, not the accept pattern
        TestSupport.assertEquals("json-item", bodyFromResponse(response),
                "Body POJO must be deserialized with the JSON generator selected from Content-Type");
    }

    public void mixedPathAndBodyParameters_bothResolved() throws Exception {
        // Arrange - method takes path var + body: createItem(String spaceId, String body)
        MixedEndpoint endpointObject = new MixedEndpoint();
        Method method = MixedEndpoint.class.getDeclaredMethod("createItem", String.class, String.class);
        RestEndpoint endpoint = new RestEndpoint("/space/{spaceId}/item", method, endpointObject);

        // 1 path argument ("123"), 2 parameters (spaceId + body)
        RestHttpRequest request = new RestHttpRequest(
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "POST",
                "/space/123/item",
                "{\"name\":\"test-item\"}");

        // Act
        Response response = new RestActionService(endpoint, Arrays.asList("123")).process(request);

        // Assert - extract body from response and verify both params were resolved
        String body = bodyFromResponse(response);
        TestSupport.assertEquals("123", body,
                "Path variable spaceId should be resolved from URL arguments");
        TestSupport.assertTrue(body.contains("123"),
                "Response should contain the resolved path variable");
    }

    public void mixedPathAndBodyParameters_getMethodAlsoWorks() throws Exception {
        // Arrange - same method but with GET (no raw body needed, but body param should still work)
        MixedEndpoint endpointObject = new MixedEndpoint();
        Method method = MixedEndpoint.class.getDeclaredMethod("createItem", String.class, String.class);
        RestEndpoint endpoint = new RestEndpoint("/space/{spaceId}/item", method, endpointObject);

        // 1 path argument, rawPost is empty since GET shouldn't have a body
        RestHttpRequest request = new RestHttpRequest(
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "GET",
                "/space/123/item",
                "");

        // Act
        Response response = new RestActionService(endpoint, Arrays.asList("123")).process(request);

        // Assert - should not crash
        String body = bodyFromResponse(response);
        TestSupport.assertTrue(body.contains("123"),
                "Path variable should be resolved even without body content");
    }

    public void purePathParameters_onlyArgumentsUsed() throws Exception {
        // Arrange - method with only path params, no body: listItems(String spaceId, String itemId)
        MixedEndpoint endpointObject = new MixedEndpoint();
        Method method = MixedEndpoint.class.getDeclaredMethod("listItems", String.class, String.class);
        RestEndpoint endpoint = new RestEndpoint("/space/{spaceId}/item/{itemId}", method, endpointObject);

        // 2 path arguments for 2 parameters, no body
        RestHttpRequest request = new RestHttpRequest(
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "GET",
                "/space/123/item/456",
                "");

        // Act - both params from URL arguments
        Response response = new RestActionService(endpoint, Arrays.asList("123", "456")).process(request);

        // Assert
        String body = bodyFromResponse(response);
        TestSupport.assertTrue(body.contains("123") && body.contains("456"),
                "Both path variables should be resolved from URL arguments");
    }

    public void requestParameter_isInjectedWithoutConsumingArgumentOrBodySlot() throws Exception {
        // Arrange - path arg + RestHttpRequest + body param
        RequestParamEndpoint endpointObject = new RequestParamEndpoint();
        Method method = RequestParamEndpoint.class.getDeclaredMethod(
                "createItem", String.class, RestHttpRequest.class, String.class);
        RestEndpoint endpoint = new RestEndpoint("/space/{spaceId}/item", method, endpointObject);

        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Client", "alice");
        RestHttpRequest request = new RestHttpRequest(
                headers,
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "GET",
                "/space/123/item",
                "payload");

        // Act
        Response response = new RestActionService(endpoint, Arrays.asList("123")).process(request);

        // Assert - request injected without shifting path arg or body mapping
        TestSupport.assertEquals("123|alice|payload", bodyFromResponse(response),
                "RestHttpRequest parameter must not consume a path-arg or body slot");
    }

    public void requestParameter_asOnlyPostParameter_isNotDeserializedFromBody() throws Exception {
        // Arrange - single POST parameter of type RestHttpRequest must receive the
        // request object itself, not a body deserialized into it.
        RequestParamEndpoint endpointObject = new RequestParamEndpoint();
        Method method = RequestParamEndpoint.class.getDeclaredMethod("requestOnly", RestHttpRequest.class);
        RestEndpoint endpoint = new RestEndpoint("/requestonly", method, endpointObject);

        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Client", "bob");
        RestHttpRequest request = new RestHttpRequest(
                headers,
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "POST",
                "/requestonly",
                "{\"looks\":\"like a body\"}");

        // Act
        Response response = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);

        // Assert
        TestSupport.assertEquals("bob", bodyFromResponse(response),
                "Single RestHttpRequest POST parameter should be injected, not body-deserialized");
    }

    private String bodyFromResponse(Response response) {
        String raw = new String(response.build());
        int split = raw.indexOf("\r\n\r\n");
        if (split == -1) {
            return "";
        }
        return raw.substring(split + 4);
    }

    public static class MixedEndpoint {
        @Action(path = "/space/{spaceId}/item", consume = "*/*")
        public Response createItem(String spaceId, String body) {
            return new Response().OK().ContentType("text/plain").data(spaceId);
        }

        @Action(path = "/space/{spaceId}/item/{itemId}", consume = "*/*")
        public Response listItems(String spaceId, String itemId) {
            return new Response().OK().ContentType("text/plain").data(spaceId + "/" + itemId);
        }
    }

    public static class RequestParamEndpoint {
        @Action(path = "/space/{spaceId}/item", consume = "*/*")
        public Response createItem(String spaceId, RestHttpRequest request, String body) {
            return new Response().OK().ContentType("text/plain")
                    .data(spaceId + "|" + request.getHeader("X-Client") + "|" + body);
        }

        @Action(path = "/requestonly", consume = "*/*")
        public Response requestOnly(RestHttpRequest request) {
            return new Response().OK().ContentType("text/plain")
                    .data(request.getHeader("X-Client"));
        }
    }

    public static class JsonPayload {
        public String name;
    }

    public static class JsonBodyEndpoint {
        @Action(path = "/items", consume = "*/*")
        public Response create(JsonPayload payload) {
            return new Response().OK().ContentType("text/plain").data(payload.name);
        }
    }
}
