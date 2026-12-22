package dk.itu.datasys.frontend;

/** {@code COPY trips FROM 'trips.csv'}, with the quotes of the literal already stripped. */
public record CopyStatement(String tableName, String csvFilePath) implements Statement { }
