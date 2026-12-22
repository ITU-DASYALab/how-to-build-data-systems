package dk.itu.datasys.execution;

import dk.itu.datasys.frontend.Predicate;
import dk.itu.datasys.storage.ColumnRange;
import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.Comparison;
import dk.itu.datasys.storage.StorageEngine;
import dk.itu.datasys.storage.Values;
import java.util.List;

/**
 * A WHERE clause resolved against a schema: where the column sits in a row, what type it has, and
 * what to compare it against. One predicate answers both of the engine's questions, whether a
 * partition can hold a match, which is the planner's, and whether a row is one, which is the
 * filter's. Resolving the column once, at plan time, is what keeps the filter down to a comparison.
 */
public record ColumnPredicate(int columnIndex, ColumnType type, Comparison comparison, Object constant) {

    /** Resolves the WHERE clause of a SELECT or a DELETE against a schema. */
    public static ColumnPredicate of(List<ColumnSpec> schema, Predicate where) {
        return of(schema, where.columnName(), where.comparison(), where.constant());
    }

    /**
     * Resolves a predicate against a schema. Throws IllegalArgumentException for an unknown column or
     * a constant of the wrong Java type, the same rules the engine's own API applies.
     */
    public static ColumnPredicate of(List<ColumnSpec> schema, String columnName, Comparison comparison,
            Object constant) {
        int columnIndex = StorageEngine.requireColumn(schema, columnName);
        ColumnSpec column = schema.get(columnIndex);
        StorageEngine.requireConstantType(column, constant);
        return new ColumnPredicate(columnIndex, column.type(), comparison, constant);
    }

    /** Whether the row satisfies the predicate. */
    public boolean matches(Object[] row) {
        return Values.matches(type, row[columnIndex], comparison, constant);
    }

    /** Whether a partition whose column covers this range can hold a matching row. */
    public boolean canMatch(ColumnRange range) {
        return Values.canMatch(type, range.min(), range.max(), comparison, constant);
    }
}
