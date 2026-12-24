package dk.cintix.application.server.jdbc;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.database.services.DataSourceManager;
import java.lang.reflect.Proxy;
import javax.sql.DataSource;

/**
 * Guards the shared DataSource registry used concurrently at startup.
 */
public class DataSourceManagerTest {

    public void runAll() throws Exception {
        addGetRemove_returnsRegisteredInstance();
        concurrentAddAndGet_isConsistent();
    }

    public void addGetRemove_returnsRegisteredInstance() {
        // Arrange
        DataSource ds = fakeDataSource();

        // Act
        DataSourceManager.addDataSource("test-ds-basic", ds);

        // Assert
        TestSupport.assertTrue(DataSourceManager.getInstance("test-ds-basic") == ds,
                "getInstance should return the registered instance");

        // Act
        DataSourceManager.removeDataSource("test-ds-basic");

        // Assert — no JNDI binding exists, so a removed name resolves to null
        TestSupport.assertNull(DataSourceManager.getInstance("test-ds-basic"),
                "Removed datasource should no longer be returned");
    }

    public void concurrentAddAndGet_isConsistent() throws Exception {
        // Arrange
        final int threads = 8;
        final DataSource[] sources = new DataSource[threads];
        for (int i = 0; i < threads; i++) {
            sources[i] = fakeDataSource();
        }
        Thread[] workers = new Thread[threads];
        final boolean[] failed = new boolean[threads];

        // Act — many threads registering and looking up their own entry
        for (int i = 0; i < threads; i++) {
            final int index = i;
            workers[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    String name = "test-ds-concurrent-" + index;
                    DataSourceManager.addDataSource(name, sources[index]);
                    for (int j = 0; j < 200; j++) {
                        DataSource found = DataSourceManager.getInstance(name);
                        if (found != sources[index]) {
                            failed[index] = true;
                        }
                    }
                }
            });
            workers[i].start();
        }
        for (Thread worker : workers) {
            worker.join(5000);
        }

        // Assert
        boolean anyFailed = false;
        for (boolean f : failed) {
            anyFailed |= f;
        }
        TestSupport.assertFalse(anyFailed, "Concurrent lookups must return the registered instance");

        for (int i = 0; i < threads; i++) {
            DataSourceManager.removeDataSource("test-ds-concurrent-" + i);
        }
    }

    private static DataSource fakeDataSource() {
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(),
                new Class[]{DataSource.class},
                (proxy, method, args) -> {
                    if ("equals".equals(method.getName()) && args != null && args.length == 1) {
                        return proxy == args[0];
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    return null;
                });
    }
}
