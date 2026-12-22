package dk.itu.datasys.frontend;

import dk.itu.datasys.storage.Comparison;

/**
 * One WHERE clause. The constant is already a String, a Long, or a Double, exactly the types the
 * engine's select demands; whether it matches the column's type is the binder's question.
 */
public record Predicate(String columnName, Comparison comparison, Object constant) { }
