package dk.itu.datasys.frontend;

/**
 * One join predicate, a column compared with a column. Both names are unqualified, so which table
 * each of them belongs to is a question about the FROM list rather than about the predicate, and the
 * binder answers it. Only equality joins exist: it is what a hash join executes.
 */
public record JoinPredicate(String leftColumn, String rightColumn) { }
