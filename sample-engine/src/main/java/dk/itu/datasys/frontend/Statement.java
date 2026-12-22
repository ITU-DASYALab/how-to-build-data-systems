package dk.itu.datasys.frontend;

/**
 * One statement of the SQL subset, parsed and typed. Sealed so that every consumer, from the pretty
 * printer to the executor, has to handle all four shapes: adding DELETE to this list is what made the
 * compiler list the places that had to learn about it.
 */
public sealed interface Statement
        permits CreateTableStatement, CopyStatement, SelectStatement, DeleteStatement { }
