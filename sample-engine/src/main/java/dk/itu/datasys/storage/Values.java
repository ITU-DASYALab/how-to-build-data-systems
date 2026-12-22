package dk.itu.datasys.storage;

import java.util.HashSet;
import java.util.List;

/**
 * Type-driven operations on single column values: parsing, formatting, ordering, and the two
 * predicate questions the engine asks. Everything that depends on a column's type lives here, so
 * that adding a type means editing one class. The two predicate questions are public because the
 * execution package asks them: the planner asks {@link #canMatch}, the filter asks {@link #matches}.
 */
public final class Values {

    private Values() { }

    /** Parses the textual form of a value, as it appears in a CSV field or a catalog summary. */
    static Object parse(ColumnType type, String text) {
        return switch (type) {
            case STRING -> text;
            case LONG -> Long.valueOf(text.trim());
            case DOUBLE -> Double.valueOf(text.trim());
        };
    }

    /** The textual form written to the catalog, the inverse of {@link #parse}. */
    static String format(Object value) {
        return String.valueOf(value);
    }

    /** The Java class a constant must have to be compared against a column of this type. */
    static Class<?> javaType(ColumnType type) {
        return switch (type) {
            case STRING -> String.class;
            case LONG -> Long.class;
            case DOUBLE -> Double.class;
        };
    }

    /** Orders two values: numerically for LONG and DOUBLE, lexicographically for STRING. */
    static int compare(ColumnType type, Object left, Object right) {
        return switch (type) {
            case STRING -> ((String) left).compareTo((String) right);
            case LONG -> Long.compare((Long) left, (Long) right);
            case DOUBLE -> Double.compare((Double) left, (Double) right);
        };
    }

    /** Whether a single value satisfies the predicate. */
    public static boolean matches(ColumnType type, Object value, Comparison comparison, Object constant) {
        int order = compare(type, value, constant);
        return switch (comparison) {
            case EQUALS -> order == 0;
            case LESS_THAN -> order < 0;
            case GREATER_THAN -> order > 0;
        };
    }

    /**
     * Whether a partition whose values range from min to max can hold a match. A false answer is
     * what lets select skip the partition without reading its rows.
     */
    public static boolean canMatch(ColumnType type, Object min, Object max, Comparison comparison, Object constant) {
        return switch (comparison) {
            case EQUALS -> compare(type, min, constant) <= 0 && compare(type, max, constant) >= 0;
            case LESS_THAN -> compare(type, min, constant) < 0;
            case GREATER_THAN -> compare(type, max, constant) > 0;
        };
    }

    /**
     * The min, the max, and the number of distinct values of one column within one partition. The
     * distinct count is exact, in a set that lives no longer than the partition it summarizes: a
     * partition is at most a few thousand rows and they are already in memory. A set whose cost is
     * the cardinality it measures is the wrong tool at a billion rows, where a HyperLogLog sketch
     * counts in a fixed few kilobytes and, unlike this count, merges exactly across partitions.
     */
    static Catalog.Summary summarize(ColumnType type, List<Object> values) {
        Object min = values.getFirst();
        Object max = values.getFirst();
        for (Object value : values) {
            if (compare(type, value, min) < 0) {
                min = value;
            }
            if (compare(type, value, max) > 0) {
                max = value;
            }
        }
        return new Catalog.Summary(format(min), format(max), new HashSet<>(values).size());
    }
}
