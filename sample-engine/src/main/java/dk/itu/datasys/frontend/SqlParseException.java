package dk.itu.datasys.frontend;

/** A syntax error, reported at the first token the grammar could not accept. */
public final class SqlParseException extends RuntimeException {

    private final int line;
    private final int column;

    public SqlParseException(String message, int line, int column) {
        super("line " + line + " col " + column + ": " + message);
        this.line = line;
        this.column = column;
    }

    /** The line of the offending token, counted from 1. */
    public int line() {
        return line;
    }

    /** The position within that line, counted from 0, which is ANTLR's convention. */
    public int column() {
        return column;
    }
}
