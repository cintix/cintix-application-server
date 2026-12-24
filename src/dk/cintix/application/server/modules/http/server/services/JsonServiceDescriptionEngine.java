package dk.cintix.application.server.modules.http.server.services;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.util.logging.Level;
import java.util.logging.Logger;
import dk.cintix.application.server.infrastructure.ReflectionUtil;
import dk.cintix.application.server.infrastructure.Status;
import dk.cintix.application.server.infrastructure.annotations.Action;
import dk.cintix.application.server.infrastructure.annotations.DELETE;
import dk.cintix.application.server.infrastructure.annotations.POST;
import dk.cintix.application.server.infrastructure.annotations.PUT;
import dk.cintix.application.server.infrastructure.annotations.Static;
import dk.cintix.application.server.modules.http.server.services.jsd.models.ArgumentDefinition;
import dk.cintix.application.server.modules.http.server.services.jsd.models.Cache;
import dk.cintix.application.server.modules.http.server.services.jsd.models.ModelDefinition;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import dk.cintix.application.server.modules.http.server.services.jsd.models.Service;
import dk.cintix.application.server.modules.http.server.services.jsd.models.ServiceAction;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;

/**
 *
 * @author cix
 */
public class JsonServiceDescriptionEngine {

    private static final Logger logger = Logger.getLogger(JsonServiceDescriptionEngine.class.getName());

    /**
     *
     * @param uri
     * @param name
     * @param endpointObject
     * @return
     */
    public static Service generateServiceDefination(String uri, String name, Object endpointObject) {
        java.util.List<Method> discovered = new java.util.ArrayList<>();
        for (Method method : ReflectionUtil.getEndpointMethods(endpointObject.getClass())) {
            Method readFrom = ReflectionUtil.getBestDescribedMethod(method, endpointObject);
            if (readFrom.isAnnotationPresent(Action.class)) {
                discovered.add(readFrom);
            }
        }
        return generateServiceDefination(uri, name, endpointObject, discovered);
    }

    /**
     * Builds the service description from the methods already discovered for
     * routing, so documentation and routing can never disagree about which
     * methods (including inherited ones) are registered.
     */
    public static Service generateServiceDefination(String uri, String name, Object endpointObject,
            java.util.List<Method> actionMethods) {
        Class endpoint = endpointObject.getClass();

        Service service = new Service();
        service.setName((name != null) ? name : endpoint.getSimpleName());
        service.setUri(uri);

        for (Method method : actionMethods) {
            if (method.getAnnotation(Action.class) != null) {
                Action action = method.getAnnotation(Action.class);

                ServiceAction serviceAction = new ServiceAction();
                serviceAction.setUri(action.path());
                serviceAction.setAction(ServiceAction.ActionType.GET);
                serviceAction.setAccepts(action.consume());

                if (method.getAnnotation(PUT.class) != null) {
                    serviceAction.setAction(ServiceAction.ActionType.PUT);
                } else if (method.getAnnotation(POST.class) != null) {
                    serviceAction.setAction(ServiceAction.ActionType.POST);
                } else if (method.getAnnotation(DELETE.class) != null) {
                    serviceAction.setAction(ServiceAction.ActionType.DELETE);
                }

                for (Parameter parameter : method.getParameters()) {
                    if (RestHttpRequest.class.equals(parameter.getType())) {
                        continue;
                    }
                    ArgumentDefinition definition = getArgumentDefinition(parameter.getName(), parameter.getType());
                    serviceAction.addArgument(definition);
                }

                if (method.getAnnotation(Static.class) != null) {
                    Cache cache = new Cache();
                    cache.setDescription("Static");
                    cache.setTimeToLive(-1);
                    cache.setStatus(Status.All);
                    serviceAction.addCache(cache);
                }

                dk.cintix.application.server.infrastructure.annotations.Cache[] cacheRules =
                        method.getAnnotationsByType(dk.cintix.application.server.infrastructure.annotations.Cache.class);
                for (dk.cintix.application.server.infrastructure.annotations.Cache cache : cacheRules) {
                    for (Status stat : cache.status()) {
                        Cache c = new Cache();
                        c.setDescription("Cache for " + ((stat == Status.All) ? " all statuses" : stat.name()));
                        c.setTimeToLive(cache.timeToLive());
                        c.setStatus(stat);
                        serviceAction.addCache(c);
                    }
                }

                service.addMethod(serviceAction);
            }

        }

        return service;
    }

    /**
     *
     * @param obj
     * @return
     */
    private static ArgumentDefinition getArgumentDefinition(String name, Class obj) {
        return getArgumentDefinition(name, obj, new java.util.HashSet<Class<?>>());
    }

    private static ArgumentDefinition getArgumentDefinition(String name, Class obj, java.util.Set<Class<?>> visiting) {
        ArgumentDefinition definition = new ArgumentDefinition();
        definition.setName(name);

        switch (obj.getTypeName()) {
            case "int":
                definition.setType("integer");
                return definition;
            case "boolean":
            case "short":
            case "long":
            case "double":
            case "float":
            case "byte":
                definition.setType(obj.getTypeName());
                return definition;
        }

        if (obj.getTypeName().startsWith("java.lang.")) {
            definition.setType(obj.getSimpleName().toLowerCase());
            return definition;
        }

        try {
            definition.setType("class");
            if (!visiting.add(obj)) {
                return definition;
            }
            try {
                ModelDefinition modelDefinition = new ModelDefinition();
                for (Class<?> current = obj; current != null && current != Object.class; current = current.getSuperclass()) {
                    for (Field field : current.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                            continue;
                        }
                        ArgumentDefinition fieldDefinition =
                                getArgumentDefinition(field.getName(), field.getType(), visiting);
                        if (fieldDefinition != null) {
                            modelDefinition.addDefinition(fieldDefinition);
                        }
                    }
                }
                definition.setModel(modelDefinition);
            } finally {
                visiting.remove(obj);
            }
            return definition;
        } catch (Exception ex) {
            logger.log(Level.WARNING, "Failed to generate service definition", ex);
        }
        return null;
    }

}
