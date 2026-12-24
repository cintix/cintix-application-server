package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.infrastructure.ReflectionUtil;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.DELETE;
import dk.cintix.application.server.infrastructure.annotations.POST;
import dk.cintix.application.server.infrastructure.annotations.PUT;
import dk.cintix.application.server.modules.http.server.services.RequestInjection;
import dk.cintix.application.server.modules.http.server.services.RestActionService;
import dk.cintix.application.server.modules.http.server.services.domain.models.RestEndpoint;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Owns the endpoint registry, its immutable routing snapshot, and path
 * matching. Registration is synchronized; matching reads a single volatile
 * snapshot so worker threads never observe a partially rebuilt table.
 */
final class EndpointRouter {

    private final Map<String, Map<String, RestEndpoint>> pathMapping = new LinkedHashMap<>();
    private final Map<String, Pattern> compiledPatterns = new ConcurrentHashMap<>();
    private volatile RoutingSnapshot routingSnapshot;

    EndpointRouter() {
        pathMapping.put("get", new LinkedHashMap<String, RestEndpoint>());
        pathMapping.put("put", new LinkedHashMap<String, RestEndpoint>());
        pathMapping.put("post", new LinkedHashMap<String, RestEndpoint>());
        pathMapping.put("delete", new LinkedHashMap<String, RestEndpoint>());
    }

    synchronized List<Method> register(String path, Object endpoint) {
        String base = path;
        boolean hasInjectedRequest = RequestInjection.installProxy(endpoint);
        List<Method> registered = new ArrayList<>();

        for (Method method : ReflectionUtil.getEndpointMethods(endpoint.getClass())) {
            Method readFrom = ReflectionUtil.getBestDescribedMethod(method, endpoint);
            String httpMethod = "get";

            if (readFrom.isAnnotationPresent(POST.class)) {
                httpMethod = "post";
            }
            if (readFrom.isAnnotationPresent(PUT.class)) {
                httpMethod = "put";
            }
            if (readFrom.isAnnotationPresent(DELETE.class)) {
                httpMethod = "delete";
            }

            Map<String, RestEndpoint> httpMethodMap = pathMapping.get(httpMethod);

            if (readFrom.isAnnotationPresent(Action.class)) {
                Action action = readFrom.getAnnotation(Action.class);
                String actionPath = action.path();

                if (!actionPath.startsWith("/")) {
                    actionPath = "/" + action.path();
                }

                if (action.path().equals("/")) {
                    actionPath = "";
                }

                try {
                    method.setAccessible(true);
                } catch (Exception ignored) {
                    // Public methods remain invokable without forcing access.
                }

                String urlPattern = HttpUtil.complieRegexFromPath(base + actionPath);
                httpMethodMap.put(urlPattern, new RestEndpoint(base + actionPath, method, endpoint, hasInjectedRequest));
                httpMethodMap.put(base + actionPath, new RestEndpoint(base + actionPath, method, endpoint, hasInjectedRequest));
                pathMapping.put(httpMethod, httpMethodMap);
                registered.add(readFrom);
            }
        }
        refreshFrozenPathMapping();
        return registered;
    }

    synchronized void freeze() {
        refreshFrozenPathMapping();
    }

    RoutingSnapshot currentSnapshot() {
        return routingSnapshot;
    }

    Map<String, Map<String, RestEndpoint>> getRegisteredEndpoints() {
        RoutingSnapshot snapshot = routingSnapshot;
        Map<String, Map<String, RestEndpoint>> source = snapshot != null ? snapshot.mapping : pathMapping;
        Map<String, Map<String, RestEndpoint>> unmodifiable = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, RestEndpoint>> entry : source.entrySet()) {
            unmodifiable.put(entry.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(entry.getValue())));
        }
        return Collections.unmodifiableMap(unmodifiable);
    }

    RestActionService route(RoutingSnapshot snapshot, String methodKey,
            Map<String, RestEndpoint> requestMap, RestHttpRequest request) {
        return requestMap != null
                ? locateRequestEndpoint(snapshot, methodKey, requestMap, request.getContextPath())
                : null;
    }

    private RestActionService locateRequestEndpoint(RoutingSnapshot snapshot, String methodKey,
            Map<String, RestEndpoint> requestMap, String contextPath) {
        RestActionService restAction = locateEndpoint(methodKey, requestMap, snapshot.regexKeys, contextPath.trim());
        // When contextPath is empty (request to "/"), also try matching against "/"
        // because registerEndpoint stores the root endpoint with key "/" (base + "").
        if (restAction == null && contextPath.equals("")) {
            restAction = locateEndpoint(methodKey, requestMap, snapshot.regexKeys, "/");
        }
        return restAction;
    }

    private RestActionService locateEndpoint(String methodKey, Map<String, RestEndpoint> mapping,
            Map<String, List<String>> regexKeys, String contextPath) {
        if (mapping.containsKey(contextPath)) {
            return new RestActionService(mapping.get(contextPath), new LinkedList<>());
        }

        List<String> regexMapping = regexKeys.get(methodKey);
        if (regexMapping == null) {
            return null;
        }

        for (String pattern : regexMapping) {
            Pattern regex = patternFor(pattern);
            Matcher matcher = regex.matcher(contextPath);
            boolean found = false;
            List<String> arguments = new LinkedList<>();

            while (matcher.find()) {
                found = true;
                for (int index = 2; index < matcher.groupCount() + 1; index++) {
                    arguments.add(matcher.group(index));
                }
            }
            if (found) {
                return new RestActionService(mapping.get(pattern), arguments);
            }
        }
        return null;
    }

    private Pattern patternFor(String regex) {
        Pattern compiled = compiledPatterns.get(regex);
        if (compiled != null) {
            return compiled;
        }
        Pattern created = Pattern.compile(regex);
        Pattern existing = compiledPatterns.putIfAbsent(regex, created);
        return existing != null ? existing : created;
    }

    private Map<String, Map<String, RestEndpoint>> freezePathMapping() {
        Map<String, Map<String, RestEndpoint>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, RestEndpoint>> entry : pathMapping.entrySet()) {
            frozen.put(entry.getKey(), Collections.unmodifiableMap(new LinkedHashMap<>(entry.getValue())));
        }
        return Collections.unmodifiableMap(frozen);
    }

    private void refreshFrozenPathMapping() {
        Map<String, Map<String, RestEndpoint>> frozen = freezePathMapping();
        Map<String, List<String>> regexKeys = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, RestEndpoint>> entry : frozen.entrySet()) {
            List<String> keys = new ArrayList<>();
            for (String key : entry.getValue().keySet()) {
                if (key.startsWith("^")) {
                    keys.add(key);
                }
            }
            Collections.sort(keys, Comparator.comparing(String::length));
            Collections.reverse(keys);
            regexKeys.put(entry.getKey(), Collections.unmodifiableList(keys));
        }
        routingSnapshot = new RoutingSnapshot(frozen, Collections.unmodifiableMap(regexKeys));
    }

    /** Immutable routing table published by a single volatile write. */
    static final class RoutingSnapshot {
        final Map<String, Map<String, RestEndpoint>> mapping;
        final Map<String, List<String>> regexKeys;

        RoutingSnapshot(Map<String, Map<String, RestEndpoint>> mapping,
                Map<String, List<String>> regexKeys) {
            this.mapping = mapping;
            this.regexKeys = regexKeys;
        }
    }
}
