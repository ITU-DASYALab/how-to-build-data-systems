package dk.itu.datasys.frontend;

import dk.itu.datasys.storage.ColumnSpec;
import java.util.List;

/** {@code CREATE TABLE trips (city STRING, ...)}, carrying the schema the engine's createTable takes. */
public record CreateTableStatement(String tableName, List<ColumnSpec> columns) implements Statement { }
