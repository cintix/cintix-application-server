package dk.cintix.application.server.rest;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;

public class RestEndpointInjectionTest {

    public void runAll() throws Exception {
        addInjection_setsFieldDeclaredInParentClass();
        addInjection_doesNotOverwriteRequestProxy();
    }

    public void addInjection_setsFieldDeclaredInParentClass() throws Exception {
        // Arrange
        InheritedInjectionEndpoint endpointObject = new InheritedInjectionEndpoint();
        Method method = InheritedInjectionEndpoint.class.getDeclaredMethod("noop");
        RestEndpoint endpoint = new RestEndpoint("/noop", method, endpointObject);
        Dependency dependency = new Dependency();

        // Act
        endpoint.addInjection(dependency);

        // Assert
        Field baseField = BaseInjectionEndpoint.class.getDeclaredField("dependency");
        baseField.setAccessible(true);
        TestSupport.assertTrue(baseField.get(endpointObject) == dependency,
                "addInjection must set @Inject fields declared in a parent class");
    }

    public void addInjection_doesNotOverwriteRequestProxy() throws Exception {
        // Arrange — RestEndpoint installs the thread-scoped request proxy first
        RequestFieldEndpoint endpointObject = new RequestFieldEndpoint();
        Method method = RequestFieldEndpoint.class.getDeclaredMethod("noop");
        RestEndpoint endpoint = new RestEndpoint("/noop", method, endpointObject,
                dk.cintix.application.server.modules.http.server.services.RequestInjection
                        .installProxy(endpointObject));
        Field requestField = RequestFieldEndpoint.class.getDeclaredField("request");
        requestField.setAccessible(true);
        Object proxy = requestField.get(endpointObject);
        RestHttpRequest concreteRequest = new RestHttpRequest(
                new LinkedHashMap<String, String>(), new LinkedHashMap<String, String>(),
                new LinkedHashMap<String, String>(), null, "GET", "/noop", "");

        // Act
        endpoint.addInjection(concreteRequest);

        // Assert — a shared concrete request would leak across clients
        TestSupport.assertTrue(requestField.get(endpointObject) == proxy,
                "addInjection must never replace the @Inject RestHttpRequest proxy");
    }

    public static class RequestFieldEndpoint {

        @Inject
        private RestHttpRequest request;

        @Action(path = "/noop", consume = "*/*")
        public Response noop() {
            return new Response().OK();
        }
    }

    public static class Dependency {
    }

    public static class BaseInjectionEndpoint {
        @Inject
        private Dependency dependency;
    }

    public static class InheritedInjectionEndpoint extends BaseInjectionEndpoint {
        @Action(path = "/noop", consume = "*/*")
        public Response noop() {
            return new Response().OK();
        }
    }
}
