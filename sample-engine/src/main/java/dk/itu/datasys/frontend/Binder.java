package dk.itu.datasys.frontend;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.StorageEngine;
import java.util.List;
import java.util.Optional;

/**
 * Checks a parsed statement against the catalog. The parser has already established that the text is
 * SQL; the binder establishes that it means something: the tables and columns exist, and constants
 * have the Java type of the column they are compared against. The rules are the engine's own, so
 * that a statement the binder accepts is one the engine will not reject on type grounds.
 */
public final class Binder {

    private final StorageEngine engine;

    public Binder(StorageEngine engine) {
        this.engine = engine;
    }

    /** Validates s against the catalog; throws IllegalArgumentException on the first violation. */
    public void bind(Statement s) {
        switch (s) {
            // Whether the table already exists is left to execution, where the check is atomic.
            case CreateTableStatement create -> StorageEngine.requireValidSchema(create.tableName(), create.columns());
            // Whether the file exists is execution's concern.
            case CopyStatement copy -> engine.schema(copy.tableName());
            case SelectStatement select -> bindSelect(select);
            // A DELETE names one table and one optional filter, the shape a SELECT had before joins.
            case DeleteStatement delete -> bindWhere(delete.tableName(), delete.where());
        }
    }

    /**
     * A SELECT binds against the schemas of every table of its FROM list at once: each column name
     * names a column of exactly one of them, each filter constant has that column's type, and each
     * join compares two columns of one type sitting in two different tables.
     *
     * <p>The type rule of a join is the engine's own. The hash join compares keys with equals, where a
     * LONG 3 and a DOUBLE 3.0 are never equal, so a type-mismatched join would quietly return no rows
     * rather than fail. DuckDB coerces instead, which this engine is allowed to reject: the promise is
     * only that what this engine accepts also runs in DuckDB.
     */
    private void bindSelect(SelectStatement select) {
        JoinedSchema joined = JoinedSchema.of(engine, select.tableNames());
        for (Predicate filter : select.filters()) {
            StorageEngine.requireConstantType(joined.resolve(filter.columnName()).spec(), filter.constant());
        }
        for (JoinPredicate join : select.joins()) {
            JoinedSchema.Column left = joined.resolve(join.leftColumn());
            JoinedSchema.Column right = joined.resolve(join.rightColumn());
            if (left.table() == right.table()) {
                throw new IllegalArgumentException(
                        "join needs two tables: " + SqlPrinter.print(join));
            }
            if (left.spec().type() != right.spec().type()) {
                throw new IllegalArgumentException(
                        "join needs two columns of one type: " + SqlPrinter.print(join));
            }
        }
    }

    /** The table exists, and its WHERE clause, if there is one, names a column of the right type. */
    private void bindWhere(String tableName, Optional<Predicate> where) {
        List<ColumnSpec> schema = engine.schema(tableName);
        if (where.isEmpty()) {
            return;
        }
        Predicate predicate = where.get();
        ColumnSpec column = schema.get(StorageEngine.requireColumn(schema, predicate.columnName()));
        StorageEngine.requireConstantType(column, predicate.constant());
    }
}
