package dk.cintix.application.server.jdbc;

import dk.cintix.application.server.TestSupport;
import dk.cintix.application.server.modules.database.services.TransactionableConnection;
import java.sql.SQLException;
import java.sql.Savepoint;

public class TransactionableConnectionTest {

    public void runAll() throws Exception {
        beginCommit_usesJdbcApiAndClosesUnderlying();
        rollback_doesNotCloseUnderlyingConnection();
        closeInTransaction_rollsBackAndClosesUnderlying();
        savepoints_useJdbcSavepointsAndRejectUnknownName();
        restoreAutoCommitFailure_isSurfacedAndKeepsTransactionState();
    }

    public void restoreAutoCommitFailure_isSurfacedAndKeepsTransactionState() throws Exception {
        // Arrange — commit succeeds but restoring auto-commit fails
        MockJdbc.reset();
        MockJdbc.MockConnectionState state = new MockJdbc.MockConnectionState();
        TransactionableConnection tx = new TransactionableConnection(MockJdbc.newConnection(state));
        tx.beginTransaction();
        state.failSetAutoCommit = true;

        // Act
        SQLException failure = null;
        try {
            tx.commit();
        } catch (SQLException expected) {
            failure = expected;
        }
        TransactionableConnection.TransactionType typeAfterFailure = tx.getTransactionType();

        // Assert — the failure must not be swallowed and must not look like clean auto-commit
        TestSupport.assertEquals(1, state.commitCount, "Commit must still have reached the driver");
        TestSupport.assertTrue(failure != null, "Failed auto-commit restoration must surface as SQLException");
        TestSupport.assertEquals(TransactionableConnection.TransactionType.TRANSACTION, typeAfterFailure,
                "Transaction type must not report AUTOCOMMIT when restoration failed");
        TestSupport.assertFalse(state.autoCommit, "Auto-commit was never restored on the driver");

        // A subsequent close still closes the physical connection
        boolean closeFailed = false;
        try {
            tx.close();
        } catch (SQLException expected) {
            closeFailed = true;
        }
        TestSupport.assertTrue(closeFailed, "close must surface the unrecoverable restore failure");
        TestSupport.assertTrue(state.closed, "Underlying connection must be closed regardless");
    }

    public void beginCommit_usesJdbcApiAndClosesUnderlying() throws Exception {
        // Arrange
        MockJdbc.reset();
        MockJdbc.MockConnectionState state = new MockJdbc.MockConnectionState();
        TransactionableConnection tx = new TransactionableConnection(MockJdbc.newConnection(state));

        // Act
        tx.beginTransaction();
        boolean autoCommitDuringTransaction = state.autoCommit;
        TransactionableConnection.TransactionType typeDuringTransaction = tx.getTransactionType();
        tx.commit();
        boolean autoCommitAfterCommit = state.autoCommit;
        TransactionableConnection.TransactionType typeAfterCommit = tx.getTransactionType();
        tx.close();

        // Assert
        TestSupport.assertFalse(autoCommitDuringTransaction, "beginTransaction must disable auto-commit");
        TestSupport.assertEquals(TransactionableConnection.TransactionType.TRANSACTION, typeDuringTransaction,
                "Active transaction type should be TRANSACTION");
        TestSupport.assertEquals(1, state.commitCount, "commit must call Connection.commit()");
        TestSupport.assertTrue(autoCommitAfterCommit, "Auto-commit must be restored after commit");
        TestSupport.assertEquals(TransactionableConnection.TransactionType.AUTOCOMMIT, typeAfterCommit,
                "Transaction type should return to AUTOCOMMIT after commit");
        TestSupport.assertTrue(MockJdbc.executedSql.isEmpty(), "No raw transaction SQL should be issued");
        TestSupport.assertTrue(state.closed, "Connection should be closed after close()");
    }

    public void rollback_doesNotCloseUnderlyingConnection() throws Exception {
        // Arrange
        MockJdbc.reset();
        MockJdbc.MockConnectionState state = new MockJdbc.MockConnectionState();
        TransactionableConnection tx = new TransactionableConnection(MockJdbc.newConnection(state));

        // Act
        tx.beginTransaction();
        tx.rollback();

        // Assert — rollback resets state so the connection can be reused
        TestSupport.assertEquals(1, state.rollbackCount, "rollback must call Connection.rollback()");
        TestSupport.assertTrue(state.autoCommit, "Auto-commit must be restored after rollback");
        TestSupport.assertEquals(TransactionableConnection.TransactionType.AUTOCOMMIT, tx.getTransactionType(),
                "Transaction type should return to AUTOCOMMIT after rollback");
        TestSupport.assertFalse(state.closed, "Rollback must not close the physical connection");
        TestSupport.assertTrue(MockJdbc.executedSql.isEmpty(), "No raw transaction SQL should be issued");

        tx.close();
        TestSupport.assertTrue(state.closed, "close() must close the physical connection");
    }

    public void closeInTransaction_rollsBackAndClosesUnderlying() throws Exception {
        // Arrange — a transaction left open when the caller closes
        MockJdbc.reset();
        MockJdbc.MockConnectionState state = new MockJdbc.MockConnectionState();
        TransactionableConnection tx = new TransactionableConnection(MockJdbc.newConnection(state));

        // Act
        tx.beginTransaction();
        tx.close();

        // Assert — the open transaction is rolled back and the physical connection closed
        TestSupport.assertEquals(1, state.rollbackCount, "Closing an open transaction must roll back");
        TestSupport.assertTrue(state.autoCommit, "Auto-commit must be restored before closing");
        TestSupport.assertTrue(state.closed, "Underlying connection must be closed");
    }

    public void savepoints_useJdbcSavepointsAndRejectUnknownName() throws Exception {
        // Arrange
        MockJdbc.reset();
        MockJdbc.MockConnectionState state = new MockJdbc.MockConnectionState();
        TransactionableConnection tx = new TransactionableConnection(MockJdbc.newConnection(state));

        // Act
        tx.beginTransaction();
        tx.generateSavepoint();
        Savepoint generated = state.savepoints.get(0);
        tx.rollbackToLastSavepoint();
        tx.generateCustomSavepoint("custom");
        Savepoint custom = state.savepoints.get(1);
        tx.rollbackToCustomSavepoint("custom");

        // Assert
        TestSupport.assertEquals("SAVE_POINT_1", generated.getSavepointName(),
                "Generated savepoint name should be numbered from 1");
        TestSupport.assertEquals("SAVE_POINT_custom", custom.getSavepointName(),
                "Custom savepoint name should carry the prefix");
        TestSupport.assertEquals(2, state.rollbacksTo.size(), "Both rollbacks should target JDBC savepoints");
        TestSupport.assertTrue(state.rollbacksTo.get(0) == generated,
                "Last savepoint rollback must use the generated Savepoint object");
        TestSupport.assertTrue(state.rollbacksTo.get(1) == custom,
                "Custom savepoint rollback must use the custom Savepoint object");
        TestSupport.assertTrue(MockJdbc.executedSql.isEmpty(), "No raw savepoint SQL should be issued");

        boolean threw = false;
        try {
            tx.rollbackToCustomSavepoint("missing");
        } catch (SQLException expected) {
            threw = true;
        }
        TestSupport.assertTrue(threw, "Rolling back to an unknown savepoint must throw SQLException");
        tx.close();
    }
}
