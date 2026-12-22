package dk.itu.datasys.storage;

import java.util.Map;

/**
 * What the planner knows about one table of a statement: how many rows the partitions it reads hold,
 * and how many distinct values each column has in them. Both numbers are per statement rather than
 * per table, because pruning happens first: a query that reads two of forty partitions should not be
 * estimated with the statistics of the thirty-eight it never opens.
 *
 * <p>The catalog stores NDV per partition and the estimator needs one number per table, and unlike
 * min and max, NDV does not merge exactly. The same value may sit in any number of partitions, so
 * the largest per-partition count is a lower bound on the table's and their sum is an upper bound.
 * {@link #mergeNdv} takes the lower bound; {@code docs/optimizer-design.md} defends the choice.
 */
public record TableStats(long rows, Map<String, Long> ndvByColumn) {

    /**
     * Two partitions' NDVs as one. The maximum is the lower bound of the two the partitions allow,
     * and it is exact when one partition already sees every value of the column, which is the case
     * for a join key whose domain is smaller than a partition. It is also where a sketch would go:
     * a HyperLogLog merges without the bound.
     *
     * <p>A partition written before this release reports 0, and the maximum ignores it. That is
     * still a lower bound, because an unmeasured partition can only add distinct values, so a table
     * copied half before the release and half after needs no special case.
     */
    public static long mergeNdv(long left, long right) {
        return Math.max(left, right);
    }

    /**
     * The distinct values of a column, as far as the statistics go. A column whose partitions were
     * all written before NDV existed has none, and the row count is substituted: the largest value
     * the column could have, which is the assumption that it is unique. That is optimistic, and the
     * remedy is to run the {@code COPY} again. No NDV exceeds the rows it was counted over, which is
     * what the clamp is for once filters have made the row count smaller than the count NDV saw.
     */
    public long ndv(String columnName) {
        long merged = ndvByColumn.getOrDefault(columnName, 0L);
        return Math.min(merged == 0 ? rows : merged, rows);
    }
}
