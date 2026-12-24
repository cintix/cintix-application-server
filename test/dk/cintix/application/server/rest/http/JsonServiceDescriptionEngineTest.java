package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.POST;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.JsonServiceDescriptionEngine;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.jsd.models.ArgumentDefinition;
import dk.cintix.application.server.modules.http.server.services.jsd.models.Service;
import dk.cintix.application.server.modules.http.server.services.jsd.models.ServiceAction;
import java.util.List;

public class JsonServiceDescriptionEngineTest {

    public void runAll() throws Exception {
        serviceDescription_excludesInjectedRequestParameter();
        serviceDescription_includesInheritedNonPublicActions();
    }

    public void serviceDescription_includesInheritedNonPublicActions() {
        // Arrange — the endpoint extends a base whose @Action is not public;
        // routing discovers it via the class hierarchy, so JSD must too
        InheritedEndpoint endpoint = new InheritedEndpoint();

        // Act
        Service service = JsonServiceDescriptionEngine.generateServiceDefination("/api", null, endpoint);

        // Assert
        List<ServiceAction> actions = service.getMethods();
        boolean foundInherited = false;
        boolean foundChild = false;
        for (ServiceAction action : actions) {
            if ("/inherited".equals(action.getUri())) {
                foundInherited = true;
            }
            if ("/child".equals(action.getUri())) {
                foundChild = true;
            }
        }
        TestSupport.assertTrue(foundInherited,
                "Inherited non-public @Action must be documented, got: " + actions.size() + " method(s)");
        TestSupport.assertTrue(foundChild, "Subclass @Action must be documented");
    }

    public void serviceDescription_excludesInjectedRequestParameter() throws Exception {
        // Arrange
        RequestEndpoint endpoint = new RequestEndpoint();

        // Act
        Service service = JsonServiceDescriptionEngine.generateServiceDefination("/api", null, endpoint);
        ServiceAction action = service.getMethods().get(0);
        List<ArgumentDefinition> arguments = action.getArguments();

        // Assert
        TestSupport.assertEquals(2, arguments.size(),
                "Path and body arguments should be documented, request excluded: " + arguments);
        TestSupport.assertEquals("id", arguments.get(0).getName(), "id argument missing");
        TestSupport.assertEquals("body", arguments.get(1).getName(), "body argument missing");
        for (ArgumentDefinition argument : arguments) {
            TestSupport.assertFalse("request".equals(argument.getName()),
                    "RestHttpRequest must not be documented as an argument: " + argument);
        }
    }

    public static class RequestEndpoint {
        @POST
        @Action(path = "/update/{id}")
        public Response update(String id, RestHttpRequest request, String body) {
            return new Response().OK();
        }
    }

    public static class BaseEndpoint {
        @Action(path = "/inherited")
        protected Response inherited() {
            return new Response().OK();
        }
    }

    public static class InheritedEndpoint extends BaseEndpoint {
        @Action(path = "/child")
        public Response child() {
            return new Response().OK();
        }
    }
}
