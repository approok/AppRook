package com.approok.cache.query.expr;

/**
 * Selects the connective, comparison or text operation stored on a predicate node.
 * Use {@link Q} to pair each code with an appropriate node. Membership, existence and
 * nullness have their own node types.
 */
public enum Operator {
    // Logical
    /** Requires all child conditions to match. */
    LOGICAL_AND,
    /** Requires one child condition to match when children are present. */
    LOGICAL_OR,

    // Comparison
    /** A resolved value compares equal to the literal. */
    CMP_EQ,
    /** A resolved value compares unequal to the literal. */
    CMP_NE,
    /** A resolved value compares greater than the literal. */
    CMP_GT,
    /** A resolved value compares greater than or equal to the literal. */
    CMP_GTE,
    /** A resolved value compares less than the literal. */
    CMP_LT,
    /** A resolved value compares less than or equal to the literal. */
    CMP_LTE,

    // Text matching
    /** A text value contains the pattern as a substring. */
    LIKE_CONTAINS,
    /** A text value starts with the pattern. */
    LIKE_STARTS_WITH,
    /** A text value ends with the pattern. */
    LIKE_ENDS_WITH,
    /** The entire text value matches the Java regular expression. */
    LIKE_REGEX
    // Note: EXISTS / IS_NULL / IN are represented by dedicated Expr types,
    // not operator codes.
}
