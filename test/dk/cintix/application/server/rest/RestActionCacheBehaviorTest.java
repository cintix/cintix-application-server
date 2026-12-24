package dk.cintix.application.server.rest;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.Status;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Cache;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.RestActionService;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class RestActionCacheBehaviorTest {

    public void runAll() throws Exception {
        cache_expiresAccordingToAnnotationTtlSeconds();
        cache_storesEveryArgumentKey();
        cache_handlesRepeatableAnnotations();
        cache_respectsStatusRule();
        cache_isIsolatedPerEndpointInstance();
    }

    public void cache_expiresAccordingToAnnotationTtlSeconds() throws Exception {
        // Arrange
        ExpiringEndpoint endpointObject = new ExpiringEndpoint();
        Method method = ExpiringEndpoint.class.getDeclaredMethod("value");
        RestEndpoint endpoint = new RestEndpoint("/ttl", method, endpointObject);
        RestHttpRequest request = requestFor("/ttl");

        // Act
        Response first = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);
        Thread.sleep(20L);
        Response second = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);

        // Assert
        TestSupport.assertEquals("1", bodyFromResponse(first), "First response mismatch");
        TestSupport.assertEquals("2", bodyFromResponse(second),
                "@Cache(timeToLive = 0) must expire (timeToLive is seconds)");
    }

    public void cache_storesEveryArgumentKey() throws Exception {
        // Arrange
        EchoCounterEndpoint endpointObject = new EchoCounterEndpoint();
        Method method = EchoCounterEndpoint.class.getDeclaredMethod("echo", String.class);
        RestEndpoint endpoint = new RestEndpoint("/echo/{value}", method, endpointObject);
        RestHttpRequest request = requestFor("/echo");

        // Act / Assert
        TestSupport.assertEquals("a:1", bodyFromResponse(process(endpoint, request, "a")), "First /a mismatch");
        TestSupport.assertEquals("a:1", bodyFromResponse(process(endpoint, request, "a")), "/a should be cached");
        TestSupport.assertEquals("b:1", bodyFromResponse(process(endpoint, request, "b")), "First /b mismatch");
        TestSupport.assertEquals("b:1", bodyFromResponse(process(endpoint, request, "b")),
                "Every argument key must be cached, not only the first one");
    }

    public void cache_handlesRepeatableAnnotations() throws Exception {
        // Arrange
        RepeatableCacheEndpoint endpointObject = new RepeatableCacheEndpoint();
        Method method = RepeatableCacheEndpoint.class.getDeclaredMethod("value");
        RestEndpoint endpoint = new RestEndpoint("/repeatable", method, endpointObject);
        RestHttpRequest request = requestFor("/repeatable");

        // Act
        Response first = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);
        Response second = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);

        // Assert
        TestSupport.assertEquals("1", bodyFromResponse(first), "First response mismatch");
        TestSupport.assertEquals("1", bodyFromResponse(second),
                "Repeatable @Cache annotations must enable caching");
    }

    public void cache_respectsStatusRule() throws Exception {
        // Arrange — rule only applies to 400, but endpoint returns 200
        StatusedEndpoint endpointObject = new StatusedEndpoint();
        Method method = StatusedEndpoint.class.getDeclaredMethod("value");
        RestEndpoint endpoint = new RestEndpoint("/status", method, endpointObject);
        RestHttpRequest request = requestFor("/status");

        // Act
        Response first = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);
        Response second = new RestActionService(endpoint, Collections.<String>emptyList()).process(request);

        // Assert
        TestSupport.assertEquals("1", bodyFromResponse(first), "First response mismatch");
        TestSupport.assertEquals("2", bodyFromResponse(second),
                "@Cache(status = BadRequest) must not cache a 200 response");
    }

    public void cache_isIsolatedPerEndpointInstance() throws Exception {
        // Arrange — two endpoints using the same method signature but different instances
        PrefixEndpoint firstObject = new PrefixEndpoint("first");
        PrefixEndpoint secondObject = new PrefixEndpoint("second");
        Method method = PrefixEndpoint.class.getDeclaredMethod("value");
        RestEndpoint firstEndpoint = new RestEndpoint("/one", method, firstObject);
        RestEndpoint secondEndpoint = new RestEndpoint("/two", method, secondObject);

        // Act
        Response first = new RestActionService(firstEndpoint, Collections.<String>emptyList())
                .process(requestFor("/one"));
        Response second = new RestActionService(secondEndpoint, Collections.<String>emptyList())
                .process(requestFor("/two"));

        // Assert
        TestSupport.assertEquals("first:1", bodyFromResponse(first), "First endpoint mismatch");
        TestSupport.assertEquals("second:1", bodyFromResponse(second),
                "Endpoints must not share cached responses across endpoint instances");
    }

    private static Response process(RestEndpoint endpoint, RestHttpRequest request, String value) {
        return new RestActionService(endpoint, Arrays.asList(value)).process(request);
    }

    private static RestHttpRequest requestFor(String path) {
        return new RestHttpRequest(
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(),
                null, "GET", path, "");
    }

    private static String bodyFromResponse(Response response) {
        String raw = new String(response.build());
        int split = raw.indexOf("\r\n\r\n");
        if (split == -1) {
            return "";
        }
        return raw.substring(split + 4);
    }

    public static class ExpiringEndpoint {
        private final AtomicInteger counter = new AtomicInteger();

        @Action(path = "/ttl", consume = "*/*")
        @Cache(timeToLive = 0, size = 10)
        public Response value() {
            return new Response().OK().ContentType("text/plain").data(String.valueOf(counter.incrementAndGet()));
        }
    }

    public static class EchoCounterEndpoint {
        private final Map<String, Integer> counts = new LinkedHashMap<>();

        @Action(path = "/echo/{value}", consume = "*/*")
        @Cache(timeToLive = 100, size = 100)
        public Response echo(String value) {
            Integer count = counts.get(value);
            count = count == null ? 1 : count + 1;
            counts.put(value, count);
            return new Response().OK().ContentType("text/plain").data(value + ":" + count);
        }
    }

    public static class RepeatableCacheEndpoint {
        private final AtomicInteger counter = new AtomicInteger();

        @Action(path = "/repeatable", consume = "*/*")
        @Cache(status = {Status.OK}, timeToLive = 100, size = 10)
        @Cache(status = {Status.BadRequest}, timeToLive = 100, size = 10)
        public Response value() {
            return new Response().OK().ContentType("text/plain").data(String.valueOf(counter.incrementAndGet()));
        }
    }

    public static class StatusedEndpoint {
        private final AtomicInteger counter = new AtomicInteger();

        @Action(path = "/status", consume = "*/*")
        @Cache(status = {Status.BadRequest}, timeToLive = 100, size = 10)
        public Response value() {
            return new Response().OK().ContentType("text/plain").data(String.valueOf(counter.incrementAndGet()));
        }
    }

    public static class PrefixEndpoint {
        private final String prefix;
        private final AtomicInteger counter = new AtomicInteger();

        public PrefixEndpoint(String prefix) {
            this.prefix = prefix;
        }

        @Action(path = "/prefix", consume = "*/*")
        @Cache(timeToLive = 100, size = 10)
        public Response value() {
            return new Response().OK().ContentType("text/plain")
                    .data(prefix + ":" + counter.incrementAndGet());
        }
    }
}
