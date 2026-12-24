package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.infrastructure.CacheType;
import dk.cintix.application.server.infrastructure.ReflectionUtil;
import dk.cintix.application.server.infrastructure.Status;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Cache;
import dk.cintix.application.server.infrastructure.annotations.Static;
import dk.cintix.application.server.modules.http.server.endpoint.HttpUtil;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import dk.cintix.application.server.modules.http.server.services.domain.ModelGenerator;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author cix
 */
public class RestActionService {

    private static final Logger logger = Logger.getLogger(RestActionService.class.getName());
    private static final String STATIC_CACHE_SLOT = "static";
    private static final Map<RestEndpoint, ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache>> _CACHE_MAPS =
            Collections.synchronizedMap(new WeakHashMap<RestEndpoint, ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache>>());
    private final List<String> arguments;
    private final RestEndpoint endpoint;

    public RestActionService(RestEndpoint endpoint, List<String> arguments) {
        this.arguments = arguments;
        this.endpoint = endpoint;
    }

    public void addArgument(String arg) {
        arguments.add(arg);
    }

    public List<String> getArguments() {
        return arguments;
    }

    public RestEndpoint getEndpoint() {
        return endpoint;
    }

    public Response process(RestHttpRequest request) {
        try {

            boolean hasInjectedRequest = endpoint.hasInjectedRequest();

            Method original = endpoint.getMethod();
            Method method = endpoint.getResolvedMethod();
            Parameter[] parameterTypes = method.getParameters();
            Object[] methodArguments = new Object[parameterTypes.length];

            boolean readsRequest = hasInjectedRequest || hasRequestParameter(parameterTypes);
            boolean staticCache = method.isAnnotationPresent(Static.class);
            Cache[] cacheRules = method.getAnnotationsByType(Cache.class);
            CacheType cacheType = staticCache ? CacheType.STATIC
                    : (cacheRules.length > 0 ? CacheType.DYNAMIC : CacheType.NONE);
            boolean useCache = (cacheType != CacheType.NONE) && !readsRequest;
            ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache> endpointCaches =
                    useCache ? cachesFor(endpoint) : null;

            String accept = method.getAnnotation(Action.class).consume();

            if (!HttpUtil.contentTypeMatch(accept, request.getContentType())) {
                return new Response().NotFound();
            }
            ModelGenerator generator = resolveGenerator(accept, request.getContentType());
            if (parameterTypes.length == 1 && arguments.isEmpty()
                    && !isRequestParameter(parameterTypes[0])
                    && (request.getMethod().toUpperCase().equals("POST") || request.getMethod().toUpperCase().equals("PUT"))) {
                Parameter parameter = parameterTypes[0];
                methodArguments[0] = valueFromType(parameter, request.getRawPost(), generator);
            } else {
                int argumentIndex = 0;
                for (int index = 0; index < parameterTypes.length; index++) {
                    Parameter parameter = parameterTypes[index];
                    if (isRequestParameter(parameter)) {
                        methodArguments[index] = request;
                        continue;
                    }
                    String value = (argumentIndex < arguments.size()) ? arguments.get(argumentIndex) : request.getRawPost();
                    argumentIndex++;
                    methodArguments[index] = valueFromType(parameter, value, generator);
                }
            }
            String requestId = useCache ? cacheKey(arguments, request.getRawPost()) : null;
            if (useCache) {
                Response cached = lookupCached(endpointCaches, requestId);
                if (cached != null) {
                    return cached;
                }
            }

            Response response;
            boolean requestAccessed;
            RequestContext.Scope previousRequest = RequestContext.bind(request);
            try {
                response = (Response) original.invoke(endpoint.getObject(), methodArguments);
                requestAccessed = RequestContext.currentRequestWasAccessed();
            } finally {
                RequestContext.restore(previousRequest);
            }

            if (useCache && !requestAccessed) {
                storeCached(endpointCaches, staticCache, cacheRules, response, requestId);
            }

            return response;
        } catch (Exception exception) {
            Throwable cause = exception;
            if (exception instanceof java.lang.reflect.InvocationTargetException
                    && exception.getCause() != null) {
                cause = exception.getCause();
            }
            logger.log(Level.SEVERE, "Endpoint processing failed for " + endpoint.getPath(), cause);
            return new Response().InternalServerError().ContentType("text/plain").data("Internal server error");
        }
    }

    private static boolean isRequestParameter(Parameter parameter) {
        return RestHttpRequest.class.equals(parameter.getType());
    }

    private static boolean hasRequestParameter(Parameter[] parameters) {
        for (Parameter parameter : parameters) {
            if (isRequestParameter(parameter)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isStatusDefinedInCache(Status[] status, int value) {
        for (int i = 0; i < status.length; i++) {
            if (status[i].getValue() == -1) {
                return true;
            }
            if (status[i].getValue() == value) {
                return true;
            }
        }
        return false;
    }

    private static ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache> cachesFor(RestEndpoint endpoint) {
        synchronized (_CACHE_MAPS) {
            ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache> caches = _CACHE_MAPS.get(endpoint);
            if (caches == null) {
                caches = new ConcurrentHashMap<>();
                _CACHE_MAPS.put(endpoint, caches);
            }
            return caches;
        }
    }

    private static String cacheKey(List<String> arguments, String rawPost) {
        StringBuilder key = new StringBuilder();
        for (String argument : arguments) {
            if (argument == null) {
                key.append("-1:");
            } else {
                key.append(argument.length()).append(':').append(argument);
            }
            key.append(';');
        }
        key.append("body:");
        if (rawPost == null) {
            key.append("-1;");
        } else {
            key.append(rawPost.length()).append(':').append(rawPost).append(';');
        }
        return key.toString();
    }

    private static Response lookupCached(
            ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache> caches, String requestId) {
        for (dk.cintix.application.server.infrastructure.Cache cache : caches.values()) {
            Object value = cache.get(requestId);
            if (value instanceof Response) {
                return ((Response) value).copy();
            }
        }
        return null;
    }

    private static void storeCached(
            ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache> caches,
            boolean staticCache, Cache[] cacheRules, Response response, String requestId) {
        Response snapshot = response.copy();
        if (staticCache) {
            dk.cintix.application.server.infrastructure.Cache cache = cacheForSlot(caches, STATIC_CACHE_SLOT, -1L, 10000);
            cache.put(requestId, snapshot, CacheType.STATIC);
            return;
        }
        for (int index = 0; index < cacheRules.length; index++) {
            Cache rule = cacheRules[index];
            if (!isStatusDefinedInCache(rule.status(), response.getStatus())) {
                continue;
            }
            long seconds = rule.timeToLive();
            long ttlMs = seconds < 0 ? -1L
                    : (seconds > Long.MAX_VALUE / 1000L ? Long.MAX_VALUE : seconds * 1000L);
            dk.cintix.application.server.infrastructure.Cache cache =
                    cacheForSlot(caches, "dynamic-" + index, ttlMs, rule.size());
            cache.put(requestId, snapshot, CacheType.DYNAMIC);
            return;
        }
    }

    private static dk.cintix.application.server.infrastructure.Cache cacheForSlot(
            ConcurrentHashMap<String, dk.cintix.application.server.infrastructure.Cache> caches,
            String slot, long ttlMs, int maxItems) {
        dk.cintix.application.server.infrastructure.Cache cache = caches.get(slot);
        if (cache != null) {
            return cache;
        }
        dk.cintix.application.server.infrastructure.Cache created =
                new dk.cintix.application.server.infrastructure.Cache<String, byte[]>(ttlMs, maxItems);
        dk.cintix.application.server.infrastructure.Cache existing = caches.putIfAbsent(slot, created);
        return existing != null ? existing : created;
    }

    /**
     * Chooses the body deserializer from the request's own Content-Type, then
     * the endpoint's declared consume type, and finally the default generator.
     */
    private static ModelGenerator resolveGenerator(String accept, String requestContentType) {
        ModelGenerator generator = Response.findModelGenerator(requestContentType);
        if (generator == null) {
            generator = Response.findModelGenerator(accept);
        }
        if (generator == null) {
            generator = Response.getModelGenerator(null);
        }
        return generator;
    }

    private Object valueFromType(Parameter parameter, String value, ModelGenerator generator) throws Exception {
        Object valueFromType = ReflectionUtil.valueFromType(parameter, value);
        if (valueFromType != null) {
            return valueFromType;
        } else {
            return generator.toModel(value, parameter.getType());
        }
    }

    @Override
    public String toString() {
        return "RestAction{" + "arguments=" + arguments + ", endpoint=" + endpoint + '}';
    }

}
