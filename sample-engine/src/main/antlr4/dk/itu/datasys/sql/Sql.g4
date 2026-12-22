grammar Sql;

options { caseInsensitive = true; }

script      : (statement ';')+ EOF ;
statement   : createTable | copy | select | delete ;

createTable : CREATE TABLE IDENTIFIER '(' columnDef (',' columnDef)* ')' ;
columnDef   : IDENTIFIER columnType ;
columnType  : STRING | LONG | DOUBLE ;

copy        : COPY IDENTIFIER FROM STRING_LITERAL ;

// A SELECT reads a list of tables. Column names stay unqualified, so a name must occur in exactly
// one of them; the binder is where that is checked.
select      : SELECT '*' FROM IDENTIFIER (',' IDENTIFIER)* (WHERE condition)? ;

// WHERE is optional, as it is in DuckDB: a DELETE without one empties the table. A delete still
// touches one table and compares one column with one constant.
delete      : DELETE FROM IDENTIFIER (WHERE filter)? ;

// A conjunction of predicates, with AND only: no OR and no parentheses.
condition   : predicate (AND predicate)* ;

// The two shapes of a predicate: a column against a constant, and a column against a column. The
// second is what makes a join, and the literal tells the parser which of the two it is reading.
predicate   : filter | join ;
filter      : IDENTIFIER comparison=('=' | '<' | '>') literal ;
join        : left=IDENTIFIER '=' right=IDENTIFIER ;
literal     : STRING_LITERAL | LONG_LITERAL | DOUBLE_LITERAL ;

// Lexer. Keyword rules MUST precede IDENTIFIER, or IDENTIFIER swallows them.
CREATE : 'CREATE' ;   TABLE : 'TABLE' ;   COPY : 'COPY' ;   FROM : 'FROM' ;
SELECT : 'SELECT' ;   WHERE : 'WHERE' ;   DELETE : 'DELETE' ;   AND : 'AND' ;
STRING : 'STRING' ;   LONG : 'LONG' ;   DOUBLE : 'DOUBLE' ;

IDENTIFIER      : [A-Z_] [A-Z_0-9]* ;        // caseInsensitive covers a-z
LONG_LITERAL    : '-'? [0-9]+ ;
DOUBLE_LITERAL  : '-'? [0-9]+ '.' [0-9]+ ;
STRING_LITERAL  : '\'' ~['\r\n]* '\'' ;
LINE_COMMENT    : '--' ~[\r\n]* -> skip ;
WS              : [ \t\r\n]+ -> skip ;
