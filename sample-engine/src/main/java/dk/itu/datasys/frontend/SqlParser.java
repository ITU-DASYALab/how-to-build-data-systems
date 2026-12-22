package dk.itu.datasys.frontend;

import dk.itu.datasys.sql.SqlLexer;
import dk.itu.datasys.sql.SqlParser.StatementContext;
import java.util.ArrayList;
import java.util.List;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns SQL text into ASTs. ANTLR generates the lexer and parser from Sql.g4 into the sql package,
 * which is why the generated parser is named in full below: it shares its simple name with this
 * class. Syntax is all that is checked here; whether the tables exist is the binder's question.
 */
public final class SqlParser {

    private static final Logger LOGGER = LoggerFactory.getLogger(SqlParser.class);

    /** Out of the box ANTLR prints to stderr and recovers. We want the first error to stop the parse. */
    private static final BaseErrorListener THROWING = new BaseErrorListener() {
        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line,
                int charPositionInLine, String message, RecognitionException e) {
            throw new SqlParseException(message, line, charPositionInLine);
        }
    };

    /** Parses a whole script of ';'-terminated statements. */
    public List<Statement> parse(String sqlText) {
        long startNanos = System.nanoTime();
        try {
            SqlLexer lexer = new SqlLexer(CharStreams.fromString(sqlText));
            dk.itu.datasys.sql.SqlParser parser =
                    new dk.itu.datasys.sql.SqlParser(new CommonTokenStream(lexer));
            lexer.removeErrorListeners();
            parser.removeErrorListeners();
            lexer.addErrorListener(THROWING);
            parser.addErrorListener(THROWING);

            SqlAstBuilder builder = new SqlAstBuilder();
            List<Statement> statements = new ArrayList<>();
            for (StatementContext statement : parser.script().statement()) {
                statements.add(builder.build(statement));
            }
            LOGGER.debug("statements={} durationMs={}", statements.size(), millisSince(startNanos));
            return statements;
        } catch (SqlParseException e) {
            LOGGER.error("failed line={} col={} durationMs={}", e.line(), e.column(), millisSince(startNanos));
            throw e;
        }
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
