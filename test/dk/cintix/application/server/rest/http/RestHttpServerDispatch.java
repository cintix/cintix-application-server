package dk.cintix.application.server.rest.http;

import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpServer;
import dk.cintix.application.server.modules.http.server.services.RestActionService;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Shared test helper that drives the server's routing and dispatch pipeline
 * in-process, bypassing the NIO event loop so tests can assert on the
 * {@link Response} directly.
 */
public final class RestHttpServerDispatch {

    private RestHttpServerDispatch() {
    }

    @SuppressWarnings("unchecked")
    public static Response handle(RestHttpServer server, RestHttpRequest request) throws Exception {
        Field routerField = RestHttpServer.class.getDeclaredField("endpointRouter");
        routerField.setAccessible(true);
        Object router = routerField.get(server);
        Method currentSnapshot = router.getClass().getDeclaredMethod("currentSnapshot");
        currentSnapshot.setAccessible(true);
        Object snapshot = currentSnapshot.invoke(router);
        Class<?> snapshotClass = snapshot.getClass();

        Field mappingField = snapshotClass.getDeclaredField("mapping");
        mappingField.setAccessible(true);
        Map<String, Map<String, RestEndpoint>> mapping =
                (Map<String, Map<String, RestEndpoint>>) mappingField.get(snapshot);
        String methodKey = request.getMethod().toLowerCase(java.util.Locale.ROOT);
        Map<String, RestEndpoint> requestMap = mapping.get(methodKey);

        Method route = router.getClass().getDeclaredMethod(
                "route", snapshotClass, String.class, Map.class, RestHttpRequest.class);
        route.setAccessible(true);
        Object restAction = route.invoke(router, snapshot, methodKey, requestMap, request);

        Method handleRequestMapping = RestHttpServer.class.getDeclaredMethod(
                "handleRequestMapping", RestHttpRequest.class, Map.class, RestActionService.class);
        handleRequestMapping.setAccessible(true);
        return (Response) handleRequestMapping.invoke(server, request, requestMap, restAction);
    }

    public static String bodyFromResponse(Response response) {
        String raw = new String(response.build());
        int split = raw.indexOf("\r\n\r\n");
        if (split == -1) {
            return "";
        }
        return raw.substring(split + 4);
    }
}
