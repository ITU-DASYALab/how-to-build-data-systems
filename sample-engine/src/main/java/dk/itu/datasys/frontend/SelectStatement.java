package dk.itu.datasys.frontend;

import java.util.List;

/**
 * {@code SELECT * FROM orders, customers [WHERE ...]}. The WHERE clause is a conjunction, and its
 * predicates are already sorted into the two kinds the engine treats differently: a filter is pushed
 * below the joins and prunes partitions, a join connects two tables. Both lists are empty when the
 * statement has no WHERE clause.
 */
public record SelectStatement(List<String> tableNames, List<Predicate> filters,
        List<JoinPredicate> joins) implements Statement { }
