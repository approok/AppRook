package com.approok.provider.core.sql;

import java.sql.SQLException;

/** A transaction failure retaining its phase, database outcome and original JDBC cause. */
public class SQLTransactionException extends SQLException {
    private static final long serialVersionUID = 1L;
    /** Outcome. */
    private final TransactionOutcome outcome;
    /** Phase. */
    private final String phase;

    /**
     * Creates a failure; cleanup errors may be attached with addSuppressed.
     *
     * @param phase phase for this operation
     * @param outcome outcome for this operation
     * @param cause underlying failure
     */
    public SQLTransactionException(String phase, TransactionOutcome outcome, Throwable cause) {
        super("Transaction " + phase + " failed (" + outcome + ")",
                cause instanceof SQLException sql ? sql.getSQLState() : null,
                cause instanceof SQLException sql ? sql.getErrorCode() : 0, cause);
        this.phase = phase;
        this.outcome = outcome;
    }

    /**
     * Returns the database outcome, which may be COMMITTED even after cleanup failure.
     *
     * @return the outcome
     */
    public TransactionOutcome getOutcome() { return outcome; }

    /**
     * Returns the operation that failed, such as execute, commit, rollback or cleanup.
     *
     * @return the phase
     */
    public String getPhase() { return phase; }
}
