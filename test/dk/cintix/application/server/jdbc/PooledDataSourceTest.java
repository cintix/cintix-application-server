package dk.cintix.application.server.jdbc;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.database.services.PooledDataSource;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

public class PooledDataSourceTest {

    private static final Logger POOL_LOGGER = Logger.getLogger(PooledDataSource.class.getName());

    public void runAll() throws Exception {
        getConnectionAndReleaseConnection_updatePoolState();
        invalidConnection_detectedOnBorrow();
        tryWithResources_returnsConnectionToPool();
        tryWithResources_reusesOnePhysicalConnection();
        closeIsIdempotent_releasesOnlyOnce();
        closedHandle_rejectsFurtherUse();
        releaseConnection_acceptsHandleAndPhysical();
        poolExhaustion_reportsBorrowingThreadAndStack();
        poolExhaustion_withoutLeakDetection_stillNamesBorrowingThread();
        leakDetection_warnsWithBorrowingStack();
        idleEviction_actuallyEvictsIdleConnections();
        lifetimeEviction_actuallyEvictsExpiredConnections();
        releasedExpiredConnection_isClosedNotIdled();
        invalidIdleConnection_isRemovedFromCreatedAtTracking();
        legacyCredentialGettersAreRemoved();
        getConnectionWithAlternateCredentials_rejected();
    }

    public void getConnectionWithAlternateCredentials_rejected() throws Exception {
        // Arrange
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:creds", "u", "p", 1);

        // Act
        SQLException wrongUser = null;
        try {
            dataSource.getConnection("other", "p");
        } catch (SQLException expected) {
            wrongUser = expected;
        }
        SQLException wrongPassword = null;
        try {
            dataSource.getConnection("u", "wrong");
        } catch (SQLException expected) {
            wrongPassword = expected;
        }
        Connection matching = dataSource.getConnection("u", "p");

        // Assert
        TestSupport.assertTrue(wrongUser != null, "Alternate username must be rejected");
        TestSupport.assertTrue(wrongPassword != null, "Alternate password must be rejected");
        TestSupport.assertTrue(matching != null, "Matching credentials must be accepted");
        TestSupport.assertEquals(1, dataSource.getActiveCount(), "Only the accepted borrow is active");
        dataSource.releaseConnection(matching);
        dataSource.shutdown();
    }

    public void tryWithResources_returnsConnectionToPool() throws Exception {
        // Arrange
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:twr", "u", "p", 1);
        dataSource.setMaxPoolSize(3);
        dataSource.setConnectionTimeoutMs(500);

        // Act — the idiomatic JDBC form, more times than the pool has connections
        for (int i = 0; i < 5; i++) {
            try (Connection connection = dataSource.getConnection()) {
                // Assert — the handle is open inside its own block
                TestSupport.assertFalse(connection.isClosed(),
                        "Handle should be open inside the try block (iteration " + i + ")");
            }
        }

        // Assert — every lookup handed its connection back
        TestSupport.assertEquals(0, dataSource.getActiveCount(),
                "try-with-resources must return the connection to the pool, not just close the socket");
        dataSource.shutdown();
    }

    public void tryWithResources_reusesOnePhysicalConnection() throws Exception {
        // Arrange — a pool of one, so any leak shows up immediately
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:reuse", "u", "p", 1);
        dataSource.setMaxPoolSize(3);
        dataSource.setConnectionTimeoutMs(500);

        // Act — three sequential blocks
        for (int i = 0; i < 3; i++) {
            try (Connection connection = dataSource.getConnection()) {
                TestSupport.assertTrue(connection != null, "Expected a connection");
            }
        }

        // Assert — one physical connection served all three, and it is idle now
        TestSupport.assertEquals(1, MockJdbc.createdStates.size(),
                "Pool should reuse its one connection, but created " + MockJdbc.createdStates.size());
        TestSupport.assertEquals(0, dataSource.getActiveCount(), "No connection may stay active");
        TestSupport.assertEquals(1, dataSource.getIdleCount(), "The connection should be idle again");

        // The lookup that used to fail with "Connection pool exhausted"
        try (Connection connection = dataSource.getConnection()) {
            TestSupport.assertTrue(connection != null, "Pool must still hand out connections");
        }
        dataSource.shutdown();
    }

    public void closeIsIdempotent_releasesOnlyOnce() throws Exception {
        // Arrange
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:idem", "u", "p", 1);

        // Act — a caller that closes twice must not put two copies in the pool
        Connection connection = dataSource.getConnection();
        connection.close();
        connection.close();

        // Assert
        TestSupport.assertEquals(1, dataSource.getIdleCount(),
                "Double close must not duplicate the connection in the idle pool");
        TestSupport.assertEquals(0, dataSource.getActiveCount(), "Nothing should remain active");
        dataSource.shutdown();
    }

    public void closedHandle_rejectsFurtherUse() throws Exception {
        // Arrange — a connection that has gone back to the pool may already
        // belong to another thread, so the stale handle must not work
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:stale", "u", "p", 1);

        Connection connection = dataSource.getConnection();
        connection.close();

        // Act
        boolean rejected;
        try {
            connection.createStatement();
            rejected = false;
        } catch (java.sql.SQLException e) {
            rejected = true;
        }

        // Assert
        TestSupport.assertTrue(rejected, "A closed handle must refuse further use");
        TestSupport.assertTrue(connection.isClosed(), "isClosed must report the handle as closed");
        dataSource.shutdown();
    }

    public void releaseConnection_acceptsHandleAndPhysical() throws Exception {
        // Arrange — releaseConnection is public, so both forms must keep working
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:both", "u", "p", 1);

        // Act — the handle, as returned by getConnection()
        Connection handle = dataSource.getConnection();
        boolean releasedHandle = dataSource.releaseConnection(handle);

        // Assert
        TestSupport.assertTrue(releasedHandle, "releaseConnection must accept the handle");
        TestSupport.assertEquals(0, dataSource.getActiveCount(), "Handle release left it active");

        // Act — and a second release of the same handle is a harmless no-op
        boolean releasedAgain = dataSource.releaseConnection(handle);

        // Assert
        TestSupport.assertFalse(releasedAgain, "Re-releasing must report failure, not double-add");
        TestSupport.assertEquals(1, dataSource.getIdleCount(), "Idle pool must not gain a duplicate");
        dataSource.shutdown();
    }

    public void poolExhaustion_reportsBorrowingThreadAndStack() throws Exception {
        // Arrange — a pool of one whose only connection is never returned,
        // with leak detection enabled so the borrow stack is captured
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:leak-report", "u", "p", 1);
        dataSource.setMaxPoolSize(1);
        dataSource.setConnectionTimeoutMs(150);
        dataSource.setLeakDetectionThresholdMs(60_000);
        Connection held = dataSource.getConnection();

        // Act — the next borrower times out
        String message = null;
        try {
            dataSource.getConnection();
        } catch (SQLException e) {
            message = e.getMessage();
        }

        // Assert — the failure names who is holding the connection and where
        TestSupport.assertTrue(message != null, "Expected the second borrow to time out");
        TestSupport.assertTrue(message.contains("Connection pool exhausted"),
                "Expected the exhaustion message, got: " + message);
        TestSupport.assertTrue(message.contains("Connections currently borrowed"),
                "Exhaustion must report the outstanding borrows, got: " + message);
        TestSupport.assertTrue(message.contains(Thread.currentThread().getName()),
                "Report must name the borrowing thread, got: " + message);
        TestSupport.assertTrue(message.contains("PooledDataSourceTest"),
                "Report must name the borrowing line, got: " + message);
        dataSource.shutdown();
    }

    public void poolExhaustion_withoutLeakDetection_stillNamesBorrowingThread() throws Exception {
        // Arrange — default threshold: no stack walk on the hot borrow path
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:no-stack", "u", "p", 1);
        dataSource.setMaxPoolSize(1);
        dataSource.setConnectionTimeoutMs(150);
        Connection held = dataSource.getConnection();

        // Act — the next borrower times out
        String message = null;
        try {
            dataSource.getConnection();
        } catch (SQLException e) {
            message = e.getMessage();
        }

        // Assert — thread and age are still reported, stack is explicitly absent
        TestSupport.assertTrue(message != null, "Expected the second borrow to time out");
        TestSupport.assertTrue(message.contains(Thread.currentThread().getName()),
                "Report must name the borrowing thread, got: " + message);
        TestSupport.assertTrue(message.contains("stack not captured"),
                "Report should explain the stack was not captured, got: " + message);
        dataSource.shutdown();
    }

    public void leakDetection_warnsWithBorrowingStack() throws Exception {
        // Arrange — a short threshold and the fastest eviction sweep allowed
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:leak-warn", "u", "p", 1);
        dataSource.setEvictionIntervalMs(1000);
        dataSource.setLeakDetectionThresholdMs(1);

        final List<LogRecord> records = Collections.synchronizedList(new ArrayList<LogRecord>());
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        handler.setLevel(Level.WARNING);
        POOL_LOGGER.addHandler(handler);

        Connection held = dataSource.getConnection();
        try {
            // Act — wait for the eviction thread to run its leak check
            String warning = null;
            long deadline = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < deadline && warning == null) {
                Thread.sleep(50);
                warning = findLeakWarning(records);
            }

            // Assert — one warning naming the thread and the responsible line
            TestSupport.assertTrue(warning != null,
                    "Expected a leak warning within one eviction sweep, got none");
            TestSupport.assertTrue(warning.contains(Thread.currentThread().getName()),
                    "Warning must name the borrowing thread, got: " + warning);
            TestSupport.assertTrue(warning.contains("PooledDataSourceTest"),
                    "Warning must name the borrowing line, got: " + warning);
        } finally {
            POOL_LOGGER.removeHandler(handler);
            held.close();
            dataSource.shutdown();
        }
    }

    private static String findLeakWarning(List<LogRecord> records) {
        SimpleFormatter formatter = new SimpleFormatter();
        synchronized (records) {
            for (LogRecord record : records) {
                String text = formatter.formatMessage(record);
                if (text.contains("Possible connection leak")) {
                    return text;
                }
            }
        }
        return null;
    }

    public void idleEviction_actuallyEvictsIdleConnections() throws Exception {
        // Arrange — a connection that becomes eligible for idle eviction immediately
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:idle-evict", "u", "p", 1);
        dataSource.setMaxIdleTimeMs(1);
        dataSource.setEvictionIntervalMs(1000);
        try {
            // Act — wait for the eviction sweep to close it
            long deadline = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < deadline
                    && !MockJdbc.createdStates.get(0).closed) {
                Thread.sleep(50);
            }

            // Assert
            TestSupport.assertTrue(MockJdbc.createdStates.get(0).closed,
                    "Idle connection past maxIdleTimeMs must be closed by the evictor");
            TestSupport.assertEquals(0, dataSource.getIdleCount(),
                    "Evicted connection must leave the idle pool");
        } finally {
            dataSource.shutdown();
        }
    }

    public void lifetimeEviction_actuallyEvictsExpiredConnections() throws Exception {
        // Arrange — max lifetime expires while idle time is still long
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:life-evict", "u", "p", 1);
        dataSource.setMaxLifetimeMs(1);
        dataSource.setMaxIdleTimeMs(600000);
        dataSource.setEvictionIntervalMs(1000);
        try {
            // Act
            long deadline = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < deadline
                    && !MockJdbc.createdStates.get(0).closed) {
                Thread.sleep(50);
            }

            // Assert
            TestSupport.assertTrue(MockJdbc.createdStates.get(0).closed,
                    "Connection past maxLifetimeMs must be closed by the evictor");
            TestSupport.assertEquals(0, dataSource.getIdleCount(),
                    "Expired connection must leave the idle pool");
        } finally {
            dataSource.shutdown();
        }
    }

    public void releasedExpiredConnection_isClosedNotIdled() throws Exception {
        // Arrange — a borrowed connection whose max lifetime expires while in use
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:release-life", "u", "p", 1);
        Connection handle = dataSource.getConnection();
        dataSource.setMaxLifetimeMs(1);
        Thread.sleep(5);

        // Act
        boolean released = dataSource.releaseConnection(handle);

        // Assert — expired connections are closed instead of returned to the idle pool
        TestSupport.assertTrue(released, "releaseConnection should report success");
        TestSupport.assertTrue(MockJdbc.createdStates.get(0).closed,
                "Expired connection must be closed on release");
        TestSupport.assertEquals(0, dataSource.getIdleCount(),
                "Expired connection must not re-enter the idle pool");
        dataSource.shutdown();
    }

    public void invalidIdleConnection_isRemovedFromCreatedAtTracking() throws Exception {
        // Arrange — two idle connections that fail validation on borrow
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:invalid-track", "u", "p", 2);
        Connection conn1 = dataSource.getConnection();
        Connection conn2 = dataSource.getConnection();
        MockJdbc.createdStates.get(0).valid = false;
        MockJdbc.createdStates.get(1).valid = false;
        dataSource.releaseConnection(conn1);
        dataSource.releaseConnection(conn2);

        // Act — borrowing discards both and creates one fresh connection
        Connection fresh = dataSource.getConnection();

        // Assert — only the active fresh connection remains in createdAt
        TestSupport.assertEquals(1, createdAtMap(dataSource).size(),
                "Discarded idle connections must be removed from createdAt tracking");
        dataSource.releaseConnection(fresh);
        dataSource.shutdown();
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> createdAtMap(PooledDataSource dataSource) throws Exception {
        Field field = PooledDataSource.class.getDeclaredField("createdAt");
        field.setAccessible(true);
        return (Map<Object, Object>) field.get(dataSource);
    }

    public void legacyCredentialGettersAreRemoved() {
        // Arrange / Act / Assert — credentials must not be exposed through public getters
        boolean hasUser = true;
        boolean hasPassword = true;
        try {
            PooledDataSource.class.getMethod("getUser");
        } catch (NoSuchMethodException expected) {
            hasUser = false;
        }
        try {
            PooledDataSource.class.getMethod("getPassword");
        } catch (NoSuchMethodException expected) {
            hasPassword = false;
        }
        TestSupport.assertFalse(hasUser, "getUser() must not exist on PooledDataSource");
        TestSupport.assertFalse(hasPassword, "getPassword() must not exist on PooledDataSource");
    }

    public void getConnectionAndReleaseConnection_updatePoolState() throws Exception {
        // Arrange
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:test-a", "u", "p", 2);

        // Act
        Connection connection = dataSource.getConnection();
        boolean released = dataSource.releaseConnection(connection);

        // Assert
        TestSupport.assertTrue(connection != null, "Expected pooled connection");
        TestSupport.assertTrue(released, "Expected releaseConnection to succeed");
        TestSupport.assertEquals(2, dataSource.getIdleCount(), "All connections should be idle after release");
        TestSupport.assertEquals(0, dataSource.getActiveCount(), "No connections should be active after release");
    }

    public void invalidConnection_detectedOnBorrow() throws Exception {
        // Arrange
        MockJdbc.registerDriver();
        MockJdbc.reset();
        PooledDataSource dataSource = new PooledDataSource("jdbc:mock:test-b", "u", "p", 2);
        // Borrow both connections and make them invalid, then return them to idle pool
        Connection conn1 = dataSource.getConnection();
        Connection conn2 = dataSource.getConnection();
        MockJdbc.createdStates.get(0).valid = false;
        MockJdbc.createdStates.get(1).valid = false;
        dataSource.releaseConnection(conn1);
        dataSource.releaseConnection(conn2);

        // Act — borrow again: pool should detect invalid connections on borrow,
        // close them, and create a fresh replacement
        Connection fresh = dataSource.getConnection();

        // Assert
        TestSupport.assertTrue(fresh != null, "Expected new valid connection");
        // Should have created at least one replacement connection
        TestSupport.assertTrue(MockJdbc.createdStates.size() >= 3,
            "Expected at least one replacement connection (created=" + MockJdbc.createdStates.size() + ")");
        // The invalid idle connections should have been closed on borrow attempt
        TestSupport.assertTrue(MockJdbc.createdStates.get(0).closed, "Expected first invalid connection to be closed");
        TestSupport.assertTrue(MockJdbc.createdStates.get(1).closed, "Expected second invalid connection to be closed");
        dataSource.releaseConnection(fresh);
        dataSource.shutdown();
    }
}
