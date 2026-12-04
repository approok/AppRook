package com.approok.provider.core.sql;

import java.util.List;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.types.ExecutionStatus;

/** An executed update and its optional generated keys; execution alone does not imply commit. */
public final class SQLUpdateResult extends SQLOperationResult {
    private static final long serialVersionUID = 1L;
    /** Generated keys. */
    private final List<JsonObject> generatedKeys;

    /** Stores the driver's update count and detached generated-key rows. */
    SQLUpdateResult(long count, long duration, List<JsonObject> keys) {
        setAffectedRowCount(count);
        setDuration(duration);
        setExecutionStatus(ExecutionStatus.SUCCESS);
        setMessage("Statement executed");
        generatedKeys = List.copyOf(keys);
    }

    /**
     * Returns generated keys requested by executeInsert, or an empty list.
     *
     * @return the generated keys
     */
    public List<JsonObject> getGeneratedKeys() { return generatedKeys; }
}
