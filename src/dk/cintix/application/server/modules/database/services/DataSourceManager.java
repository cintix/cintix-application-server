package dk.cintix.application.server.modules.database.services;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.naming.Context;
import javax.naming.InitialContext;
import javax.sql.DataSource;

/**
 *
 * @author migo
 */
public class DataSourceManager {

    private static final Logger logger = Logger.getLogger(DataSourceManager.class.getName());

    private static final Map<String, DataSource> dataSources = new ConcurrentHashMap<>();
    private static final Object LOOKUP_LOCK = new Object();
    private static final String CONTEXT_LOOKUP = "java:comp/env/";

    public static DataSource getInstance(String name) {
        DataSource existing = dataSources.get(name);
        if (existing != null) {
            return existing;
        }
        synchronized (LOOKUP_LOCK) {
            existing = dataSources.get(name);
            if (existing != null) {
                return existing;
            }
            try {
                Context ctx = new InitialContext();
                DataSource lookedUp = (DataSource) ctx.lookup(CONTEXT_LOOKUP + name);
                if (lookedUp != null) {
                    dataSources.put(name, lookedUp);
                }
                return lookedUp;
            } catch (Exception ex) {
                if (logger.isLoggable(Level.SEVERE)) {
                    logger.severe(ex.toString());
                }
                return null;
            }
        }
    }

    public static void addDataSource(String name, DataSource ds) {
        dataSources.put(name, ds);
    }

    public static void removeDataSource(String name) {
        dataSources.remove(name);
    }
}
