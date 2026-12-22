package dk.itu.datasys.execution;

import java.util.Locale;

/** How a statement's joins are ordered, which the {@code -j} flag of the front door chooses. */
public enum JoinMode {

    /** From the statistics: smallest estimated intermediate result first. The default. */
    OPTIMIZED,

    /**
     * From the FROM list, left to right, with the intermediate result always building. This is week
     * 10's plan, and it is how a benchmark forces a join order: write the FROM list in that order.
     */
    SYNTAX;

    /** The name the flag and the log use, which is the lower-case one. */
    @Override
    public String toString() {
        return name().toLowerCase(Locale.ROOT);
    }
}
