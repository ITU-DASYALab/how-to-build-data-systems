package dk.itu.datasys.storage;

/**
 * Thrown by a commit whose base version is no longer the newest one: another statement committed
 * while this one was working. First committer wins, so the loser aborts and leaves no visible change,
 * because nothing it wrote is reachable until a commit that never happened.
 *
 * <p>The rows it appended stay in the data file as orphans, invisible and wasted, which is the same
 * kind of unreachable byte a crash between the append and the commit leaves behind. Rerunning the
 * statement on a fresh snapshot succeeds, and that is what makes this a clean failure rather than a
 * corrupt one.
 */
public final class ConflictException extends RuntimeException {

    ConflictException(String tableName, int base, int current) {
        super("conflict on table " + tableName + ": started from version " + base
                + " but version " + current + " is already committed");
    }
}
