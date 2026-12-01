package dev.agentsmaster.persistence.workflow.authority;

import java.sql.Connection;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * A handle to the connection already bound to the current Spring transaction. It cannot be constructed
 * from client input; {@link #capture(DataSource)} fails closed when no real transaction/resource is
 * active instead of silently obtaining a fresh connection.
 */
public final class CurrentTransactionConnection {
    private final Connection connection;
    private final Object transactionIdentity;

    private CurrentTransactionConnection(Connection connection, Object transactionIdentity) {
        this.connection = connection;
        this.transactionIdentity = transactionIdentity;
    }

    public static CurrentTransactionConnection capture(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource");
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("NO_ACTIVE_TRANSACTION");
        }
        Object identity = TransactionSynchronizationManager.getResource(dataSource);
        if (identity == null) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("NO_TRANSACTION_CONNECTION");
        }
        Connection connection;
        try {
            connection = DataSourceUtils.getConnection(dataSource);
        } catch (RuntimeException unavailable) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("CANNOT_JOIN_TRANSACTION_CONNECTION");
        }
        if (!DataSourceUtils.isConnectionTransactional(connection, dataSource)) {
            throw new HostAuthorityFailure.TransactionIntegrityFailure("NOT_TRANSACTION_CONNECTION");
        }
        return new CurrentTransactionConnection(connection, identity);
    }

    public Connection connection() {
        return connection;
    }

    public boolean active() {
        return connection != null && TransactionSynchronizationManager.isActualTransactionActive();
    }

    public boolean boundTo(DataSource dataSource) {
        if (!active()) return false;
        Object identity = TransactionSynchronizationManager.getResource(dataSource);
        return identity != null && identity == transactionIdentity
            && DataSourceUtils.isConnectionTransactional(connection, dataSource);
    }

    Object transactionIdentity() {
        return transactionIdentity;
    }

    @Override
    public String toString() {
        return "CurrentTransactionConnection[transaction=<opaque>]";
    }
}
