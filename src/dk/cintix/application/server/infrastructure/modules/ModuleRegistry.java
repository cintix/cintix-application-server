package dk.cintix.application.server.infrastructure.modules;

import dk.cintix.application.server.infrastructure.Application;
import dk.cintix.application.server.modules.http.server.HttpModule;
import java.util.ServiceLoader;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Composition root that wires modules together.
 * All cross-module wiring and initialization happens here.
 *
 * @author cix
 */
public final class ModuleRegistry {
    private static final Logger logger = Logger.getLogger(ModuleRegistry.class.getName());

    private ModuleRegistry() {}

    public static void initialize() {
        Application.set("APP_INITIALIZED", "true");
    }

    public static PluginContext initialize(HttpModule httpModule, Plugin... plugins) {
        initialize();
        PluginContext context = new PluginContext(httpModule);
        if (plugins != null) {
            for (Plugin plugin : plugins) {
                if (plugin != null) {
                    registerSafely(plugin, context);
                }
            }
        }
        return context;
    }

    public static PluginContext loadPlugins(HttpModule httpModule) {
        PluginContext context = initialize(httpModule);
        ServiceLoader<Plugin> loader = ServiceLoader.load(Plugin.class);
        for (Plugin plugin : loader) {
            registerSafely(plugin, context);
        }
        return context;
    }

    private static void registerSafely(Plugin plugin, PluginContext context) {
        try {
            plugin.register(context);
        } catch (RuntimeException exception) {
            logger.log(Level.SEVERE, "Plugin registration failed: " + plugin.getClass().getName(), exception);
        }
    }
}
