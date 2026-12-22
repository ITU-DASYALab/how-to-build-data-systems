package dk.itu.datasys.frontend;

import dk.itu.datasys.sql.SqlBaseVisitor;
import dk.itu.datasys.sql.SqlParser.ColumnDefContext;
import dk.itu.datasys.sql.SqlParser.CopyContext;
import dk.itu.datasys.sql.SqlParser.CreateTableContext;
import dk.itu.datasys.sql.SqlParser.DeleteContext;
import dk.itu.datasys.sql.SqlParser.FilterContext;
import dk.itu.datasys.sql.SqlParser.JoinContext;
import dk.itu.datasys.sql.SqlParser.LiteralContext;
import dk.itu.datasys.sql.SqlParser.PredicateContext;
import dk.itu.datasys.sql.SqlParser.SelectContext;
import dk.itu.datasys.sql.SqlParser.StatementContext;
import dk.itu.datasys.storage.ColumnSpec;
import dk.itu.datasys.storage.ColumnType;
import dk.itu.datasys.storage.Comparison;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Turns one statement's parse tree into an AST node. Literals become String, Long, and Double here,
 * so that nothing downstream ever sees token text again.
 */
final class SqlAstBuilder extends SqlBaseVisitor<Object> {

    /** The AST of one statement of a parsed script. */
    Statement build(StatementContext statement) {
        return (Statement) visit(statement);
    }

    @Override
    public Object visitCreateTable(CreateTableContext context) {
        List<ColumnSpec> columns = new ArrayList<>();
        for (ColumnDefContext columnDef : context.columnDef()) {
            columns.add(new ColumnSpec(columnDef.IDENTIFIER().getText(),
                    columnType(columnDef.columnType().getText())));
        }
        return new CreateTableStatement(context.IDENTIFIER().getText(), List.copyOf(columns));
    }

    @Override
    public Object visitCopy(CopyContext context) {
        return new CopyStatement(context.IDENTIFIER().getText(), unquote(context.STRING_LITERAL().getText()));
    }

    /** Sorts the predicates of the WHERE clause into the filters and the joins as they are read. */
    @Override
    public Object visitSelect(SelectContext context) {
        List<String> tableNames = new ArrayList<>();
        context.IDENTIFIER().forEach(table -> tableNames.add(table.getText()));
        List<Predicate> filters = new ArrayList<>();
        List<JoinPredicate> joins = new ArrayList<>();
        if (context.condition() != null) {
            for (PredicateContext predicate : context.condition().predicate()) {
                if (predicate.filter() != null) {
                    filters.add((Predicate) visit(predicate.filter()));
                } else {
                    joins.add((JoinPredicate) visit(predicate.join()));
                }
            }
        }
        return new SelectStatement(List.copyOf(tableNames), List.copyOf(filters), List.copyOf(joins));
    }

    @Override
    public Object visitDelete(DeleteContext context) {
        return new DeleteStatement(context.IDENTIFIER().getText(), where(context.filter()));
    }

    @Override
    public Object visitFilter(FilterContext context) {
        return new Predicate(context.IDENTIFIER().getText(),
                comparison(context.comparison.getText()),
                visit(context.literal()));
    }

    @Override
    public Object visitJoin(JoinContext context) {
        return new JoinPredicate(context.left.getText(), context.right.getText());
    }

    @Override
    public Object visitLiteral(LiteralContext context) {
        if (context.STRING_LITERAL() != null) {
            return unquote(context.STRING_LITERAL().getText());
        }
        if (context.LONG_LITERAL() != null) {
            return Long.valueOf(context.LONG_LITERAL().getText());
        }
        return Double.valueOf(context.DOUBLE_LITERAL().getText());
    }

    /** The optional WHERE clause of a DELETE, absent when the rule matched no filter. */
    private Optional<Predicate> where(FilterContext context) {
        return Optional.ofNullable(context).map(filter -> (Predicate) visit(filter));
    }

    /** The column type named by a type keyword, which the grammar accepts in any casing. */
    static ColumnType columnType(String keyword) {
        return ColumnType.valueOf(keyword.toUpperCase(Locale.ROOT));
    }

    /** The comparison meant by one of the three operator symbols. */
    static Comparison comparison(String symbol) {
        return switch (symbol) {
            case "=" -> Comparison.EQUALS;
            case "<" -> Comparison.LESS_THAN;
            case ">" -> Comparison.GREATER_THAN;
            default -> throw new IllegalArgumentException("unknown comparison: " + symbol);
        };
    }

    /** Strips the single quotes that the grammar keeps in a string literal's token text. */
    static String unquote(String literal) {
        return literal.substring(1, literal.length() - 1);
    }
}
