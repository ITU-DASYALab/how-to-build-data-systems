package dk.itu.datasys.storage;

/** One column of a table schema: its name and its type. */
public record ColumnSpec(String name, ColumnType type) { }
