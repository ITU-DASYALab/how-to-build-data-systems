package dk.itu.datasys.frontend;

import java.util.Optional;

/** {@code DELETE FROM trips [WHERE ...]}. Without a WHERE clause it deletes every row, as in DuckDB. */
public record DeleteStatement(String tableName, Optional<Predicate> where) implements Statement { }
