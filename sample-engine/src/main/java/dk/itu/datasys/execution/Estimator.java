package dk.itu.datasys.execution;

import dk.itu.datasys.frontend.Predicate;
import dk.itu.datasys.storage.Comparison;
import dk.itu.datasys.storage.TableStats;
import java.util.List;

/**
 * How many rows the planner expects each step of a plan to produce. Every formula here is a function
 * of catalog numbers alone: no data file is opened, nothing is sampled, and the same call with the
 * same statistics always gives the same number, which is what lets the whole estimator be tested on
 * statistics written by hand.
 *
 * <p>The formulas and the assumptions under them are recorded in {@code docs/optimizer-design.md}.
 * The short version is that values are assumed to be uniformly distributed within a column and
 * columns are assumed to be independent of each other, and that both assumptions are wrong on real
 * data in ways this engine cannot see.
 */
public final class Estimator {

    /**
     * The selectivity of a comparison the statistics cannot answer, from Selinger et al., SIGMOD
     * 1979, which used 1/3 where System R's optimizer had no better number available.
     */
    static final double INEQUALITY_SELECTIVITY = 1.0 / 3;

    private Estimator() { }

    /**
     * What a table looks like to the joins above it once its filters have run: fewer rows, and the
     * NDVs it started with. Leaving the NDVs alone is an assumption and a wrong one, most visibly
     * for an equality filter, which leaves exactly one distinct value in the column it names.
     */
    public static TableStats filtered(TableStats table, List<Predicate> filters) {
        long rows = table.rows();
        for (Predicate filter : filters) {
            rows = filter(rows, table.ndv(filter.columnName()), filter.comparison());
        }
        return new TableStats(rows, table.ndvByColumn());
    }

    /**
     * The rows one filter leaves behind: one value's worth, {@code |R| / ndv}, for an equality, and
     * a third of them for {@code <} or {@code >}.
     */
    static long filter(long rows, long ndv, Comparison comparison) {
        return rounded(comparison == Comparison.EQUALS
                ? (double) rows / Math.max(ndv, 1)
                : rows * INEQUALITY_SELECTIVITY);
    }

    /**
     * The rows an equi-join produces, {@code |R| · |S| / max(ndv(R.a), ndv(S.b))}. The larger of the
     * two NDVs divides because the join key with the smaller domain is the one assumed to be
     * contained in the other, so every one of its values finds a partner.
     */
    public static long join(long leftRows, long rightRows, long leftNdv, long rightNdv) {
        return rounded((double) leftRows * rightRows / Math.max(Math.max(leftNdv, rightNdv), 1));
    }

    /**
     * An estimate as a whole number of rows. It never falls below one unless its input was empty:
     * a zero would make a plan look free, and these formulas cannot tell "no rows" from "very few".
     */
    private static long rounded(double rows) {
        return rows <= 0 ? 0 : Math.max(1, Math.round(rows));
    }
}
