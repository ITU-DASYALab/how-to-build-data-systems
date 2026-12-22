package dk.itu.datasys.frontend;

import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.StorageEngine;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * The schemas of a FROM list, seen as the row a join of all its tables produces: the concatenation of
 * the table schemas in FROM-list order. Both the binder and the planner ask it the same question,
 * which table owns an unqualified column name and where the column sits, so the answer is written
 * once, here. A name in no table is unknown and a name in two is ambiguous; neither is guessed at.
 */
public record JoinedSchema(List<String> tableNames, List<List<ColumnSpec>> schemas) {

    /**
     * Where one column sits. The index in the table is what an operator over that table alone uses,
     * the index in the joined row what an operator above the joins uses, and a hash join needs one of
     * each: its probe side reads a single table, its build side the tables joined so far.
     */
    public record Column(int table, int indexInTable, int indexInRow, ColumnSpec spec) { }

    /** Rejects a FROM list that names a table twice, which aliases would be needed to tell apart. */
    public JoinedSchema {
        if (new HashSet<>(tableNames).size() != tableNames.size()) {
            throw new IllegalArgumentException("a table may be listed once: " + String.join(", ", tableNames));
        }
    }

    /** The schemas of the named tables, read from the catalog in FROM-list order. */
    public static JoinedSchema of(StorageEngine engine, List<String> tableNames) {
        List<List<ColumnSpec>> schemas = new ArrayList<>();
        for (String tableName : tableNames) {
            schemas.add(engine.schema(tableName));
        }
        return new JoinedSchema(tableNames, schemas);
    }

    /**
     * Where the column of this name sits. Throws IllegalArgumentException if no table has it or if
     * more than one does, the second being what DuckDB reports as an ambiguous reference.
     */
    public Column resolve(String columnName) {
        Column found = null;
        int columnsBefore = 0;
        for (int table = 0; table < schemas.size(); table++) {
            List<ColumnSpec> schema = schemas.get(table);
            for (int index = 0; index < schema.size(); index++) {
                if (schema.get(index).name().equals(columnName)) {
                    if (found != null) {
                        throw new IllegalArgumentException("ambiguous column: " + columnName);
                    }
                    found = new Column(table, index, columnsBefore + index, schema.get(index));
                }
            }
            columnsBefore += schema.size();
        }
        if (found == null) {
            throw new IllegalArgumentException("unknown column: " + columnName);
        }
        return found;
    }
}
