package dk.itu.datasys.frontend;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.Comparison;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Renders a statement back to SQL text. The printer works from the AST alone and never keeps the
 * input around, so its output is evidence of what the parse captured. Keywords come out uppercase
 * and comments are gone; parsing the result gives back an equal statement.
 */
public final class SqlPrinter {

    /** Renders a statement back to SQL text that parses to an equal statement. */
    public String print(Statement statement) {
        return switch (statement) {
            case CreateTableStatement s ->
                    "CREATE TABLE " + s.tableName() + " (" + columnList(s.columns()) + ");";
            case CopyStatement s ->
                    "COPY " + s.tableName() + " FROM " + quote(s.csvFilePath()) + ";";
            case SelectStatement s ->
                    "SELECT * FROM " + String.join(", ", s.tableNames()) + whereClause(s) + ";";
            case DeleteStatement s ->
                    "DELETE FROM " + s.tableName() + whereClause(s.where()) + ";";
        };
    }

    /**
     * The WHERE clause of a SELECT: its filters and then its joins, in that fixed order. The order is
     * a choice of the printer, because the parse has lost the order the two kinds were typed in, and
     * any fixed one keeps the round trip: reparsing sorts the predicates back into the same two lists.
     */
    private static String whereClause(SelectStatement select) {
        List<String> predicates = new ArrayList<>();
        select.filters().forEach(filter -> predicates.add(print(filter)));
        select.joins().forEach(join -> predicates.add(print(join)));
        return predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
    }

    /** The WHERE clause of a DELETE, or nothing at all when it has none. */
    private static String whereClause(Optional<Predicate> where) {
        return where.map(predicate -> " WHERE " + print(predicate)).orElse("");
    }

    /** One filter, for example {@code distance > 100}. */
    static String print(Predicate predicate) {
        return predicate.columnName() + " " + symbol(predicate.comparison()) + " "
                + constant(predicate.constant());
    }

    /** One join predicate, for example {@code o_custkey = c_custkey}. */
    static String print(JoinPredicate join) {
        return join.leftColumn() + " = " + join.rightColumn();
    }

    /** The column definitions of a CREATE TABLE, for example {@code city STRING, distance LONG}. */
    static String columnList(List<ColumnSpec> columns) {
        List<String> definitions = new ArrayList<>();
        for (ColumnSpec column : columns) {
            definitions.add(column.name() + " " + column.type());
        }
        return String.join(", ", definitions);
    }

    /** A constant as the grammar reads it back: strings quoted, numbers as Java writes them. */
    static String constant(Object value) {
        return value instanceof String text ? quote(text) : String.valueOf(value);
    }

    /** The operator symbol of a comparison, the inverse of what the AST builder reads. */
    static String symbol(Comparison comparison) {
        return switch (comparison) {
            case EQUALS -> "=";
            case LESS_THAN -> "<";
            case GREATER_THAN -> ">";
        };
    }

    private static String quote(String text) {
        return "'" + text + "'";
    }
}
