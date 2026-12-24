package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import java.lang.reflect.Field;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Installs the thread-scoped request proxy on {@code @Inject RestHttpRequest}
 * fields, including fields declared in superclasses. This is the public
 * facade for request injection; {@code RequestContext} stays package-private.
 * MCP tool handlers are registered through this class and only resolve the
 * proxy while invoked synchronously inside the HTTP request scope bound by
 * {@code RestActionService}.
 */
public final class RequestInjection {

    private static final Logger logger = Logger.getLogger(RequestInjection.class.getName());

    private RequestInjection() {
    }

    /**
     * @return true when the target declares (or inherits) at least one
     * {@code @Inject RestHttpRequest} field, so callers can bypass caching.
     */
    public static boolean installProxy(Object target) {
        boolean found = false;
        RestHttpRequest proxy = RequestContext.proxy();
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.isAnnotationPresent(Inject.class)
                        && RestHttpRequest.class.equals(field.getType())) {
                    found = true;
                    try {
                        field.setAccessible(true);
                        if (field.get(target) != proxy) {
                            field.set(target, proxy);
                        }
                    } catch (Exception exception) {
                        logger.log(Level.WARNING, "Failed to inject RestHttpRequest into "
                                + target.getClass().getName(), exception);
                    }
                }
            }
        }
        return found;
    }
}
