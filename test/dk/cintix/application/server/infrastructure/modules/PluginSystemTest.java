package dk.cintix.application.server.infrastructure.modules;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.modules.graphql.GraphQLModule;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.ratelimit.RateLimitModule;
import dk.cintix.application.server.modules.ratelimit.services.RateLimitModuleService;
import dk.cintix.application.server.modules.scheduler.SchedulerModule;
import dk.cintix.application.server.modules.scheduler.services.SchedulerModuleService;
import dk.cintix.application.server.rest.http.RestHttpServerDispatch;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class PluginSystemTest {

    public void runAll() throws Exception {
        serviceLoaderDiscoversPlugins();
        rateLimitPluginCanShortCircuitRequests();
        rateLimitIgnoresSpoofedForwardedForByDefault();
        rateLimitExplicitKeyHeaderIsHonored();
        failingPluginRegistrationIsIsolated();
        schedulerPluginRegistersAndRunsTasks();
        schedulerPluginRunsInheritedScheduledMethod();
    }

    public void serviceLoaderDiscoversPlugins() {
        RestHttpServer server = new RestHttpServer() {};
        PluginContext context = ModuleRegistry.loadPlugins(server);
        SchedulerModule scheduler = context.getModule(SchedulerModule.class);

        TestSupport.assertTrue(context.getModule(GraphQLModule.class) != null, "ServiceLoader should discover GraphQL plugin");
        TestSupport.assertTrue(context.getModule(RateLimitModule.class) != null, "ServiceLoader should discover rate limit plugin");
        TestSupport.assertTrue(scheduler != null, "ServiceLoader should discover scheduler plugin");
        scheduler.shutdown();
    }

    public void rateLimitPluginCanShortCircuitRequests() throws Exception {
        RestHttpServer server = new RestHttpServer() {};
        ModuleRegistry.initialize(server, new RateLimitModuleService());
        server.addEndpoint("/plugin-test", new LimitedEndpoint());

        RestHttpRequest firstRequest = request("/plugin-test/limited", "127.0.0.1");
        RestHttpRequest secondRequest = request("/plugin-test/limited", "127.0.0.1");

        Response firstResponse = RestHttpServerDispatch.handle(server, firstRequest);
        Response secondResponse = RestHttpServerDispatch.handle(server, secondRequest);

        TestSupport.assertEquals("ok", RestHttpServerDispatch.bodyFromResponse(firstResponse), "First request should pass through");
        TestSupport.assertTrue(new String(secondResponse.build()).startsWith("HTTP/1.1 429"), "Second request should be rate limited");
    }

    public void rateLimitIgnoresSpoofedForwardedForByDefault() throws Exception {
        // Arrange — same socket address, different spoofed X-Forwarded-For values
        RestHttpServer server = new RestHttpServer() {};
        ModuleRegistry.initialize(server, new RateLimitModuleService());
        server.addEndpoint("/plugin-test", new LimitedEndpoint());

        // Act
        Response first = RestHttpServerDispatch.handle(server, request("/plugin-test/limited", "10.0.0.1", "1.1.1.1"));
        Response second = RestHttpServerDispatch.handle(server, request("/plugin-test/limited", "10.0.0.1", "2.2.2.2"));

        // Assert — the spoofed header must not create a fresh bucket per request
        TestSupport.assertEquals("ok", RestHttpServerDispatch.bodyFromResponse(first), "First request should pass through");
        TestSupport.assertTrue(new String(second.build()).startsWith("HTTP/1.1 429"),
                "Spoofed X-Forwarded-For must not bypass the rate limit");

        // Act — a genuinely different socket address gets its own bucket
        Response otherAddress = RestHttpServerDispatch.handle(server, request("/plugin-test/limited", "10.0.0.2", "1.1.1.1"));

        // Assert
        TestSupport.assertEquals("ok", RestHttpServerDispatch.bodyFromResponse(otherAddress),
                "Different remote address should not share the window");
    }

    public void rateLimitExplicitKeyHeaderIsHonored() throws Exception {
        // Arrange — endpoint opts in to keying by an explicit header
        RestHttpServer server = new RestHttpServer() {};
        ModuleRegistry.initialize(server, new RateLimitModuleService());
        server.addEndpoint("/plugin-keyed", new KeyedEndpoint());

        // Act — two distinct keys pass; the first key is then limited
        Response keyA1 = RestHttpServerDispatch.handle(server, keyedRequest("key-a"));
        Response keyB1 = RestHttpServerDispatch.handle(server, keyedRequest("key-b"));
        Response keyA2 = RestHttpServerDispatch.handle(server, keyedRequest("key-a"));

        // Assert
        TestSupport.assertEquals("ok", RestHttpServerDispatch.bodyFromResponse(keyA1), "First key-a request should pass");
        TestSupport.assertEquals("ok", RestHttpServerDispatch.bodyFromResponse(keyB1), "First key-b request should pass");
        TestSupport.assertTrue(new String(keyA2.build()).startsWith("HTTP/1.1 429"),
                "Second key-a request should be limited");
    }

    public void failingPluginRegistrationIsIsolated() {
        // Arrange — a plugin that throws during register, followed by a healthy one
        RestHttpServer server = new RestHttpServer() {};
        Plugin throwing = new Plugin() {
            @Override
            public String getName() {
                return "throws";
            }

            @Override
            public void register(PluginContext context) {
                throw new IllegalStateException("plugin boom");
            }
        };
        Plugin healthy = new Plugin() {
            @Override
            public String getName() {
                return "healthy";
            }

            @Override
            public void register(PluginContext context) {
                context.registerModule(MarkerModule.class, new MarkerModule() {});
            }
        };

        // Act
        PluginContext context = ModuleRegistry.initialize(server, throwing, healthy);

        // Assert — the healthy plugin still registered
        TestSupport.assertTrue(context.getModule(MarkerModule.class) != null,
                "A failing plugin must not block healthy plugin registration");
    }

    public interface MarkerModule {
    }

    public void schedulerPluginRunsInheritedScheduledMethod() throws Exception {
        // Arrange — @Scheduled method declared in a superclass
        RestHttpServer server = new RestHttpServer() {};
        SchedulerModuleService schedulerPlugin = new SchedulerModuleService();
        PluginContext context = ModuleRegistry.initialize(server, schedulerPlugin);
        SchedulerModule scheduler = context.getModule(SchedulerModule.class);
        final CountDownLatch latch = new CountDownLatch(1);
        ChildScheduledJob job = new ChildScheduledJob(latch);

        try {
            // Act
            scheduler.registerJob(job);

            // Assert
            TestSupport.assertTrue(latch.await(2500, TimeUnit.MILLISECONDS),
                    "Inherited @Scheduled method should be registered and run");
        } finally {
            scheduler.shutdown();
        }
    }

    public static class BaseScheduledJob {
        private final CountDownLatch latch;

        BaseScheduledJob(CountDownLatch latch) {
            this.latch = latch;
        }

        @SchedulerModule.Scheduled(fixedRateSeconds = 1)
        public void tick() {
            latch.countDown();
        }
    }

    public static class ChildScheduledJob extends BaseScheduledJob {
        ChildScheduledJob(CountDownLatch latch) {
            super(latch);
        }
    }

    public static class KeyedEndpoint {
        @Action(path = "/keyed", consume = "*/*")
        @RateLimitModule.RateLimit(requests = 1, perSeconds = 60, keyHeader = "X-Api-Key")
        public Response keyed() {
            return new Response().OK().ContentType("text/plain").data("ok");
        }
    }

    public void schedulerPluginRegistersAndRunsTasks() throws Exception {
        RestHttpServer server = new RestHttpServer() {};
        SchedulerModuleService schedulerPlugin = new SchedulerModuleService();
        PluginContext context = ModuleRegistry.initialize(server, schedulerPlugin);
        SchedulerModule scheduler = context.getModule(SchedulerModule.class);
        final CountDownLatch latch = new CountDownLatch(1);

        try {
            scheduler.schedule("test-task", new Runnable() {
                @Override
                public void run() {
                    latch.countDown();
                }
            }, 0, 100, TimeUnit.MILLISECONDS);

            TestSupport.assertTrue(latch.await(1, TimeUnit.SECONDS), "Scheduled task should run");
        } finally {
            scheduler.shutdown();
        }
    }

    private RestHttpRequest request(String path, String forwardedFor) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Forwarded-For", forwardedFor);
        return new RestHttpRequest(headers, new LinkedHashMap<String, String>(), new LinkedHashMap<String, String>(), null, "GET", path, "");
    }

    private RestHttpRequest request(String path, String remoteAddress, String forwardedFor) {
        RestHttpRequest request = request(path, forwardedFor);
        request.setRemoteAddress(remoteAddress);
        return request;
    }

    private RestHttpRequest keyedRequest(String apiKey) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Api-Key", apiKey);
        RestHttpRequest request = new RestHttpRequest(headers, new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(), null, "GET", "/plugin-keyed/keyed", "");
        request.setRemoteAddress("10.0.0.1");
        return request;
    }

    public static class LimitedEndpoint {
        @Action(path = "/limited", consume = "*/*")
        @RateLimitModule.RateLimit(requests = 1, perSeconds = 60)
        public Response limited() {
            return new Response().OK().ContentType("text/plain").data("ok");
        }
    }
}
