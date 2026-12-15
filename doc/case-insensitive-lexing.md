# Case-Insensitive Lexing

In languages with case-insensitive keywords (such as SQL, where `BeGiN`, `begin`, and `BEGIN` denote the same keyword), ANTLR 4 supports two clean strategies:

1. **Case-insensitive lexer rules (recommended for this optimized fork):** Spell keywords using case-insensitive character-set fragments (`fragment A : [aA];`).
   * **Advantages:** Self-contained in the grammar; keeps selective case sensitivity for string literals/identifiers; **stays 100% on this fork's fastest lexing path** (`CodePointStringCharStream` + `CodePointLexerRunner` + `AsciiSelfLoopSnapshot` + direct packed `TokenList` emission).
   * **Disadvantage:** Keyword rules are slightly more verbose (`K_UPDATE : U P D A T E ;`).
2. **Custom case-normalizing `CharStream` wrapper:** Define lexer rules in all uppercase (or all lowercase) and wrap the input stream in a `CharStream` whose `LA(int)` returns case-folded characters while `getText(Interval)` preserves the original input text.
   * **Advantages:** Concise grammar rules (`K_UPDATE : 'UPDATE' ;`) with no fragment boilerplate.
   * **Disadvantages:** Couples grammar and runtime stream; folds *every* character seen by the lexer (requiring care if some tokens are case-sensitive); **in this fork, wrapping a `CodePointCharStream` in a custom `CharStream` (which cannot extend `CodePointCharStream` because its constructor is `private`) bypasses `CodePointLexerRunner`'s zero-copy fast path and falls back to generic `LexerATNSimulator.match`.**

> **Note on `options { caseInsensitive = true; }`:** Upstream ANTLR 4.10 introduced a `caseInsensitive` grammar/rule option. That option is **not** implemented in this fork (using it emits warning `83`). Use one of the two strategies below instead.

---

## Approach 1: Case-Insensitive Grammar Fragments (Recommended)

As demonstrated in the [`antlr/grammars-v4` SQLite grammar](https://github.com/antlr/grammars-v4/blob/master/sqlite/SQLite.g4), define reusable ASCII letter fragments:

```antlr
K_UPDATE : U P D A T E ;

fragment A : [aA] ;
fragment B : [bB] ;
fragment C : [cC] ;
fragment D : [dD] ;
fragment E : [eE] ;
fragment F : [fF] ;
fragment G : [gG] ;
fragment H : [hH] ;
fragment I : [iI] ;
fragment J : [jJ] ;
fragment K : [kK] ;
fragment L : [lL] ;
fragment M : [mM] ;
fragment N : [nN] ;
fragment O : [oO] ;
fragment P : [pP] ;
fragment Q : [qQ] ;
fragment R : [rR] ;
fragment S : [sS] ;
fragment T : [tT] ;
fragment U : [uU] ;
fragment V : [vV] ;
fragment W : [wW] ;
fragment X : [xX] ;
fragment Y : [yY] ;
fragment Z : [zZ] ;
```

No custom stream wrapper is required, and `CharStreams.fromString` / `CharStreams.fromFileName` execute at full speed on `CodePointLexerRunner`.

---

## Approach 2: Custom `CaseChangingCharStream` Wrapper

Write uppercase (or lowercase) keyword literals in the lexer grammar:

```antlr
K_UPDATE : 'UPDATE' ;
```

Then wrap your `CharStream` with [`doc/resources/CaseChangingCharStream.java`](resources/CaseChangingCharStream.java) (included in this repository; note that `CharStreams.fromFileName` / `CharStreams.fromFile` / `CharStreams.fromString` are the supported factories in this fork—`CharStreams.fromPath` does not exist):

```java
CharStream input = CharStreams.fromFileName("test.sql");
CaseChangingCharStream upper = new CaseChangingCharStream(input, true);
SomeSQLLexer lexer = new SomeSQLLexer(upper);
```

Because `CaseChangingCharStream.getText(Interval)` delegates to the underlying `CharStream`, token text retains the original mixed casing while `LA(int)` feeds uppercased (or lowercased) code points to the lexer.

*(For non-Java targets in upstream ANTLR 4, reference implementations live under [`antlr/antlr4/doc/resources/`](https://github.com/antlr/antlr4/tree/master/doc/resources).)*
