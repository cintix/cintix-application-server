package dk.cintix.application.server.modules.http.server.endpoint;

import dk.cintix.application.server.modules.http.server.services.domain.models.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runs registered health probes and formats the JSON status response.
 */
final class HealthCheckService {

    private final List<HealthCheck> checks = new CopyOnWriteArrayList<>();
    private final long startTime;

    HealthCheckService() {
        this.startTime = System.currentTimeMillis();
    }

    void add(HealthCheck check) {
        checks.add(check);
    }

    /** Runs all probes inline — must stay fast because it runs on the event loop. */
    Response execute() {
        boolean allUp = true;
        Map<String, String> results = new LinkedHashMap<>();
        for (HealthCheck check : checks) {
            String result = check.check();
            boolean up = "UP".equals(result);
            if (!up) {
                allUp = false;
            }
            results.put(check.name(), up ? "UP" : (result == null ? "DOWN" : result));
        }

        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("status", allUp ? "UP" : "DOWN");
        payload.putAll(results);
        payload.put("uptime", formatUptime(System.currentTimeMillis() - startTime));

        Response response = new Response()
                .ContentType("application/json")
                .model(payload);
        if (allUp) {
            response.OK();
        } else {
            response.ServiceUnavailable();
        }
        return response;
    }

    private static String formatUptime(long ms) {
        long days = ms / 86_400_000;
        ms %= 86_400_000;
        long hours = ms / 3_600_000;
        ms %= 3_600_000;
        long minutes = ms / 60_000;
        if (days > 0) return days + "d " + hours + "h " + minutes + "m";
        if (hours > 0) return hours + "h " + minutes + "m";
        return minutes + "m";
    }
}
