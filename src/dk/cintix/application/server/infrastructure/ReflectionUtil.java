package dk.cintix.application.server.infrastructure;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author migo
 */
public class ReflectionUtil {

    private static final Logger logger = Logger.getLogger(ReflectionUtil.class.getName());
    private static final ThreadLocal<SimpleDateFormat> dateFormat = ThreadLocal.withInitial(() -> new SimpleDateFormat("yyyy-MM-dd"));

    /**
     * Collects the declared methods of an endpoint class and its superclasses,
     * most-derived first, collapsing overridden signatures. Synthetic and
     * bridge methods are skipped. Routing and service description both use
     * this walk so they always see the same set of methods.
     */
    public static List<Method> getEndpointMethods(Class<?> endpointType) {
        Map<String, Method> bySignature = new LinkedHashMap<>();
        for (Class<?> type = endpointType; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) {
                    continue;
                }
                String signature = method.getName() + Arrays.toString(method.getParameterTypes());
                if (!bySignature.containsKey(signature)) {
                    bySignature.put(signature, method);
                }
            }
        }
        return new ArrayList<>(bySignature.values());
    }

    public static Method getBestDescribedMethod(Method method, Object clz) {
        if (method == null) {
            return null;
        }
        Method concrete = clz != null ? findInHierarchy(clz.getClass(), method, false) : null;
        if (concrete == null) {
            concrete = method;
        }
        if (concrete.getDeclaredAnnotations().length > 0) {
            return concrete;
        }
        if (clz != null) {
            for (Class<?> type = clz.getClass().getSuperclass(); type != null && type != Object.class; type = type.getSuperclass()) {
                Method candidate = findDeclared(type, method, false);
                if (candidate != null && candidate.getDeclaredAnnotations().length > 0) {
                    return candidate;
                }
            }
            for (Class<?> type : allInterfaces(clz.getClass())) {
                Method candidate = findDeclared(type, method, false);
                if (candidate != null && candidate.getDeclaredAnnotations().length > 0) {
                    return candidate;
                }
            }
        }
        return concrete;
    }

    private static Method findInHierarchy(Class<?> type, Method method, boolean publicOnly) {
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            Method declared = findDeclared(current, method, publicOnly);
            if (declared != null) {
                return declared;
            }
        }
        return null;
    }

    private static Method findDeclared(Class<?> type, Method method, boolean publicOnly) {
        try {
            Method candidate = publicOnly
                    ? type.getMethod(method.getName(), method.getParameterTypes())
                    : type.getDeclaredMethod(method.getName(), method.getParameterTypes());
            if (candidate.isSynthetic() || candidate.isBridge()) {
                return null;
            }
            return candidate;
        } catch (NoSuchMethodException | SecurityException ignored) {
            return null;
        }
    }

    private static List<Class<?>> allInterfaces(Class<?> type) {
        Set<Class<?>> interfaces = new LinkedHashSet<>();
        List<Class<?>> pending = new ArrayList<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Class<?> iface : current.getInterfaces()) {
                pending.add(iface);
            }
        }
        while (!pending.isEmpty()) {
            Class<?> iface = pending.remove(pending.size() - 1);
            if (!interfaces.add(iface)) {
                continue;
            }
            for (Class<?> parent : iface.getInterfaces()) {
                pending.add(parent);
            }
        }
        return new ArrayList<>(interfaces);
    }

    public static Object valueFromType(Parameter parameter, String value) throws Exception {
        Object obj = value;
        switch (parameter.getType().getTypeName()) {
            case "java.lang.String":
                return value;
            case "java.util.Date":
                return dateFormat.get().parse(value);
            case "int":
            case "java.lang.Integer":
                return Integer.parseInt(value);
            case "boolean":
            case "java.lang.Boolean":
                return Boolean.parseBoolean(value);
            case "byte":
            case "java.lang.Byte":
                return Byte.parseByte(value);
            case "char":
                return value.isEmpty() ? '\0' : value.charAt(0);
            case "long":
            case "java.lang.Long":
                return Long.parseLong(value);
            case "short":
            case "java.lang.Short":
                return Short.parseShort(value);
            case "float":
            case "java.lang.Float":
                return Float.parseFloat(value);
            case "double":
            case "java.lang.Double":
                return Double.parseDouble(value);
            default:
                return null;
        }
    }
}
