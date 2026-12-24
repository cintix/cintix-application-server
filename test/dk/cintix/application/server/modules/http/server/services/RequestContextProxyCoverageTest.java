package dk.cintix.application.server.modules.http.server.services;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.http.server.endpoint.RestHttpRequest;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class RequestContextProxyCoverageTest {

    public void runAll() throws Exception {
        proxy_overridesEveryRestHttpRequestMethod();
    }

    public void proxy_overridesEveryRestHttpRequestMethod() throws Exception {
        // Arrange — the proxy is only reachable through the package-private facade
        Class<?> proxyType = RequestContext.proxy().getClass();
        Set<String> overridden = new HashSet<>();
        for (Method method : proxyType.getDeclaredMethods()) {
            overridden.add(signature(method));
        }

        // Act / Assert — an unoverridden accessor would silently serve the
        // proxy's own empty state to every client
        for (Method method : RestHttpRequest.class.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            if (!Modifier.isPublic(method.getModifiers())
                    && !Modifier.isProtected(method.getModifiers())) {
                continue;
            }
            String signature = signature(method);
            TestSupport.assertTrue(overridden.contains(signature),
                    "Proxy must override RestHttpRequest method: " + signature);
        }
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }
}
