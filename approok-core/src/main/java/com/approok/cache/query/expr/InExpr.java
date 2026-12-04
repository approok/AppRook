package com.approok.cache.query.expr;



import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.cache.query.model.PathRef;

import java.util.List;

/**
 * Tests whether any resolved value equals any candidate. An empty candidate list or an
 * unresolved path matches no entries. Build this predicate with {@link Q.PathOperand#in(Object...)}.
 */
public final class InExpr implements Expr {

    @JsonProperty("left")
    private PathRef left;

    @JsonProperty("candidates")
    private List<Literal> candidates;
    @Override
	public void Expr() {

	}
    /** Creates an unconfigured node for JSON deserialization. */
    public InExpr() {}

    /**
     * Stores the path and the candidate list by reference.
     * @param left path to resolve for each entry
     * @param candidates accepted literal values
     */
    public InExpr(PathRef left, List<Literal> candidates) {
        this.left = left;
        this.candidates = candidates;
    }

    /** {@return the path being tested} */
    public PathRef getLeft() { return left; }
    /** {@return the supplied candidate list} */
    public List<Literal> getCandidates() { return candidates; }

    @Override
    public String toString() { return toSqlishString(); }
}
