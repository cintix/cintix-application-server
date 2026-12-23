package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.infrastructure.CacheType;
import dk.cintix.application.server.infrastructure.ReflectionUtil;
import dk.cintix.application.server.infrastructure.Status;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.Cache;
import dk.cintix.application.server.infrastructure.annotations.CacheByStatus;
import dk.cintix.application.server.infrastructure.annotations.Inject;
import dk.cintix.application.server.infrastructure.annotations.Static;
import dk.cintix.application.server.modules.http.server.endpoint.HttpUtil;
import dk.cintix.application.server.modules.http.server.endpoint.RequestContext;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.domain.models.CachedResponse;
import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import dk.cintix.application.server.modules.http.server.services.domain.ModelGenerator;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author cix
 */
public class RestActionService {

    private static final Logger logger = Logger.getLogger(RestActionService.class.getName());
    private static final Map<String, dk.cintix.application.server.infrastructure.Cache> _CACHE_MAPS = new ConcurrentHashMap<>();
    private final List<String> arguments;
    private final RestEndpoint endpoint;
    private ModelGenerator generator;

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

            RestHttpRequest requestProxy = RequestContext.proxy();
            boolean hasInjectedRequest = false;
            for (Field field : endpoint.getObject().getClass().getDeclaredFields()) {
                if (field.isAnnotationPresent(Inject.class)) {
                    if (field.getType().equals(RestHttpRequest.class)) {
                        hasInjectedRequest = true;
                        field.setAccessible(true);
                        if (field.get(endpoint.getObject()) != requestProxy) {
                            field.set(endpoint.getObject(), requestProxy);
                        }
                    }
                }
            }

            Method original = endpoint.getMethod();
            Method method = ReflectionUtil.getBestDescribedMethod(endpoint.getMethod(), endpoint.getObject());
            Parameter[] parameterTypes = method.getParameters();
            Object[] methodArguments = new Object[parameterTypes.length];

            boolean readsRequest = hasInjectedRequest || hasRequestParameter(parameterTypes);
            String cacheBaseId = baseId(method.toString());

            CacheType cacheType = getCacheStategy(method);
            boolean useCache = (cacheType != CacheType.NONE) && !readsRequest;
            dk.cintix.application.server.infrastructure.Cache cache = useCache ? _CACHE_MAPS.get(cacheBaseId) : null;

            String accept = method.getAnnotation(Action.class).consume();

            if (!HttpUtil.contentTypeMatch(accept, request.getContentType())) {
                return new Response().NotFound();
            } else {
                Map<String, ModelGenerator> contextGenerators = Response.getContextGenerators();
                if (contextGenerators.containsKey(accept)) {
                    generator = contextGenerators.get(accept);
                } else {
                    generator = contextGenerators.get("default");
                }
            }
            if (parameterTypes.length == 1 && arguments.isEmpty()
                    && !isRequestParameter(parameterTypes[0])
                    && (request.getMethod().toUpperCase().equals("POST") || request.getMethod().toUpperCase().equals("PUT"))) {
                Parameter parameter = parameterTypes[0];
                methodArguments[0] = valueFromType(parameter, request.getRawPost());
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
                    methodArguments[index] = valueFromType(parameter, value);
                }
            }
            String requestId = useCache ? baseId(Arrays.toString(methodArguments)) : null;
            if (useCache && cache != null) {
                if (cache.contains(requestId)) {
                    CachedResponse response = new CachedResponse(cache.get(requestId).toString().getBytes());
                    if (response != null) {
                        return response;
                    }
                }
            }

            Response response;
            RestHttpRequest previousRequest = RequestContext.bind(request);
            try {
                response = (Response) original.invoke(endpoint.getObject(), methodArguments);
            } finally {
                RequestContext.restore(previousRequest);
            }

            if (useCache) {
                if (cache == null) {
                    CacheByStatus cacheByStatus = method.getAnnotation(CacheByStatus.class);
                    String cachedResponseString = new String(response.build());

                    if (cacheByStatus == null) {
                        cache = new dk.cintix.application.server.infrastructure.Cache<String, String>(1);
                    } else {
                        int currentStatusCode = response.getStatus();
                        for (Cache cacheOptions : cacheByStatus.value()) {
                            if (isStatusDefinedInCache(cacheOptions.status(), currentStatusCode)) {
                                cache = new dk.cintix.application.server.infrastructure.Cache<String, String>(cacheOptions.timeToLive(), cacheOptions.size());
                                cache.put(requestId, cachedResponseString, cacheType);
                            }
                        }
                    }
                    cache.put(requestId, cachedResponseString, cacheType);
                }
                _CACHE_MAPS.put(cacheBaseId, cache);
            }

            return response;
        } catch (Exception exception) {
            logger.log(Level.SEVERE, "Endpoint processing failed for " + endpoint.getPath(), exception);
            return new Response().InternalServerError().data(exception.toString());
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

    private boolean isStatusDefinedInCache(Status[] status, int value) {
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

    private String baseId(String name) {
        return new String(Base64.getEncoder().encode(name.getBytes()));
    }

    private Object valueFromType(Parameter parameter, String value) throws Exception {
        Object valueFromType = ReflectionUtil.valueFromType(parameter, value);
        if (valueFromType != null) {
            return valueFromType;
        } else {
            return generator.toModel(value, parameter.getType());
        }
    }

    private CacheType getCacheStategy(Method method) {
        if (method.isAnnotationPresent(Static.class)) {
            return CacheType.STATIC;
        }
        if (method.isAnnotationPresent(Cache.class)) {
            return CacheType.DYNAMIC;
        }
        return CacheType.NONE;
    }

    @Override
    public String toString() {
        return "RestAction{" + "arguments=" + arguments + ", endpoint=" + endpoint + '}';
    }

}
