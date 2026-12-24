package dk.cintix.application.server.modules.http.server.services.domain.models;

import dk.cintix.application.server.infrastructure.ReflectionUtil;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.infrastructure.annotations.Timeout;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author cix
 */
public class RestEndpoint {

    private static final Logger logger = Logger.getLogger(RestEndpoint.class.getName());
    private final String path;
    private final Method method;
    private final Method resolvedMethod;
    private final Object object;
    private final boolean hasInjectedRequest;
    private final Integer timeoutMs;

    public RestEndpoint(String path, Method method, Object object) {
        this(path, method, object, false);
    }

    public RestEndpoint(String path, Method method, Object object, boolean hasInjectedRequest) {
        this.path = path;
        this.method = method;
        this.resolvedMethod = ReflectionUtil.getBestDescribedMethod(method, object);
        this.object = object;
        this.hasInjectedRequest = hasInjectedRequest;
        this.timeoutMs = resolveTimeoutMs(resolvedMethod, object);
    }

    private static Integer resolveTimeoutMs(Method method, Object object) {
        Timeout timeout = method.getAnnotation(Timeout.class);
        if (timeout == null) {
            for (Class<?> type = object.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                timeout = type.getAnnotation(Timeout.class);
                if (timeout != null) {
                    break;
                }
            }
        }
        return timeout != null ? timeout.ms() : null;
    }

    public String getPath() {
        return path;
    }

    public Method getMethod() {
        return method;
    }

    /** The annotated method found in the endpoint's class hierarchy. */
    public Method getResolvedMethod() {
        return resolvedMethod;
    }

    public Object getObject() {
        return object;
    }

    public boolean hasInjectedRequest() {
        return hasInjectedRequest;
    }

    /** The resolved {@code @Timeout} value, or null when the default applies. */
    public Integer getTimeoutMs() {
        return timeoutMs;
    }

    public void addInjection(Object obj) {
        try {
            for (Class<?> type = object.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                Field[] fields = type.getDeclaredFields();
                for (Field field : fields) {
                    if (field.isAnnotationPresent(Inject.class)
                            && !dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest.class
                                    .equals(field.getType())
                            && field.getType().isAssignableFrom(obj.getClass())) {
                        field.setAccessible(true);
                        field.set(object, obj);
                    }
                }
            }
        } catch (Exception exception) {
            logger.log(Level.WARNING, "Failed to inject dependency into endpoint: " + path, exception);
        }
    }

    @Override
    public String toString() {
        return "RestEndpoint {" + "path=" + path + ", method=" + method + ", object=" + object + '}';
    }

}
