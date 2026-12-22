package dk.itu.datasys.storage;

/**
 * The smallest and largest value of one column within one partition, parsed into the column's Java
 * type. It is the catalog summary in the form the planner prunes with, and it is all the planner
 * ever learns about a partition: enough to rule one out, never enough to answer a query.
 */
public record ColumnRange(Object min, Object max) { }
