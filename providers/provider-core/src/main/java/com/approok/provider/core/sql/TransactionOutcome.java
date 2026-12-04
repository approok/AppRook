package com.approok.provider.core.sql;

/** Database outcome, independent of whether connection cleanup succeeded. */
public enum TransactionOutcome {
    /** No database work was started. */
    NOT_STARTED,
    /** The database acknowledged commit. */
    COMMITTED,
    /** The database acknowledged rollback. */
    ROLLED_BACK,
    /** The provider cannot establish the final database outcome; do not blindly replay. */
    UNKNOWN
}
