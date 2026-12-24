package dk.cintix.application.server.modules.database.services;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 * @author migo
 */
public class TransactionableConnection implements AutoCloseable {

    private static final Logger logger = Logger.getLogger(TransactionableConnection.class.getName());
    private boolean inErrorState;
    private int savepointer = 0;
    private final Map<String, Savepoint> savepoints = new LinkedHashMap<>();

    public boolean isClosed() throws SQLException {
        return connection.isClosed();
    }

    public enum TransactionType {
        TRANSACTION, AUTOCOMMIT
    };

    private final java.sql.Connection connection;

    public TransactionableConnection(java.sql.Connection connection) {
        this.connection = connection;
    }

    private TransactionType transactionType = TransactionType.AUTOCOMMIT;

    public TransactionType getTransactionType() {
        return transactionType;
    }

    public void setTransactionType(TransactionType transactionType) {
        this.transactionType = transactionType;
    }

    public Connection getConnection() {
        return connection;
    }

    @Override
    public void close() throws SQLException {
        try {
            if (inErrorState) {
                rollback();
                inErrorState = false;
            } else if (transactionType == TransactionType.TRANSACTION) {
                rollback();
            }
        } finally {
            if (!connection.isClosed()) {
                connection.close();
            }
        }
    }

    public void rollback() throws SQLException {
        if (transactionType != TransactionType.TRANSACTION) {
            return;
        }
        try {
            connection.rollback();
        } catch (SQLException sQLException) {
            inErrorState = true;
            throw sQLException;
        }
        savepoints.clear();
        savepointer = 0;
        if (!restoreAutoCommit()) {
            throw new SQLException("Failed to restore auto-commit after rollback");
        }
        transactionType = TransactionType.AUTOCOMMIT;
    }

    public void beginTransaction() throws SQLException {
        if (transactionType == TransactionType.TRANSACTION) {
            return;
        }
        try {
            connection.setAutoCommit(false);
            transactionType = TransactionType.TRANSACTION;
            savepoints.clear();
            savepointer = 0;
        } catch (SQLException sQLException) {
            inErrorState = true;
            throw sQLException;
        }
    }

    public void commit() throws SQLException {
        if (transactionType != TransactionType.TRANSACTION) {
            return;
        }
        try {
            connection.commit();
        } catch (SQLException sQLException) {
            inErrorState = true;
            throw sQLException;
        }
        inErrorState = false;
        savepoints.clear();
        savepointer = 0;
        if (!restoreAutoCommit()) {
            throw new SQLException("Failed to restore auto-commit after commit");
        }
        transactionType = TransactionType.AUTOCOMMIT;
    }

    private boolean restoreAutoCommit() {
        try {
            connection.setAutoCommit(true);
            return true;
        } catch (SQLException sQLException) {
            inErrorState = true;
            logger.log(Level.WARNING, "Failed to restore auto-commit", sQLException);
            return false;
        }
    }

    public void generateSavepoint() throws SQLException {
        createSavepoint("SAVE_POINT_" + (++savepointer));
    }

    public void rollbackToLastSavepoint() throws SQLException {
        rollbackToSavepoint("SAVE_POINT_" + savepointer);
    }

    public void generateCustomSavepoint(String name) throws SQLException {
        createSavepoint("SAVE_POINT_" + name);
    }

    public void rollbackToCustomSavepoint(String name) throws SQLException {
        rollbackToSavepoint("SAVE_POINT_" + name);
    }

    private void createSavepoint(String name) throws SQLException {
        try {
            savepoints.put(name, connection.setSavepoint(name));
        } catch (SQLException sQLException) {
            inErrorState = true;
            throw sQLException;
        }
    }

    private void rollbackToSavepoint(String name) throws SQLException {
        Savepoint savepoint = savepoints.get(name);
        if (savepoint == null) {
            throw new SQLException("Unknown savepoint: " + name);
        }
        try {
            connection.rollback(savepoint);
        } catch (SQLException sQLException) {
            inErrorState = true;
            throw sQLException;
        }
    }

}
