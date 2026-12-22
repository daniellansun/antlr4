# Case-Insensitive Lexing

In languages with case-insensitive keywords (such as SQL, where `BeGiN`, `begin`, and `BEGIN` denote the same keyword), ANTLR 4 supports two clean strategies:

1. **Case-insensitive lexer rules (recommended for this optimized fork):** Spell keywords using case-insensitive character-set fragments (`fragment A : [aA];`).
   * **Advantages:** Self-contained in the grammar; keeps selective case sensitivity for string literals/identifiers; **stays 100% on this fork's fastest lexing path** (`CodePointStringCharStream` + `CodePointLexerRunner` + `AsciiSelfLoopSnapshot` + direct packed `TokenList` emission).
   * **Disadvantage:** Keyword rules are slightly more verbose (`K_UPDATE : U P D A T E ;`).
2. **Custom case-normalizing `CharStream` wrapper:** Define lexer rules in all uppercase (or all lowercase) and wrap the input stream in a `UnicodeCharStream` whose `LA(int)` returns case-folded characters while `getText(Interval)` preserves the original input text.
   * **Advantages:** Concise grammar rules (`K_UPDATE : 'UPDATE' ;`) with no fragment boilerplate.
   * **Disadvantages:** Couples grammar and runtime stream; folds *every* character seen by the lexer (requiring care if some tokens are case-sensitive); **in this fork, wrapping a `CodePointCharStream` in a custom stream (which cannot extend `CodePointCharStream` outside `org.antlr.v4.runtime` because its constructors are package-private) bypasses `CodePointLexerRunner`'s zero-copy fast path and disables direct packed `TokenList` emission (`Lexer.isDirectPackedTokenEligible()`), falling back to generic `LexerATNSimulator.match` and eager `CommonToken` allocation.**

> **Note on `options { caseInsensitive = true; }`:** `org.antlr:4.13.2` (since upstream ANTLR 4.10) supports a `caseInsensitive` grammar and lexer-rule option. That option is **not** implemented in this fork (`4.13.2.23` and `4.13.2.24-SNAPSHOT`) or in `com.tunnelvisionlabs:4.9.0` (using it emits warning `83`). Use one of the two strategies below instead, or see [Three-Way Distribution Comparison](antlr4-three-way-comparison.md) for a full feature matrix.

---

## Approach 1: Case-Insensitive Grammar Fragments (Recommended)

Define reusable ASCII letter fragments and compose case-insensitive keywords from them:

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

Then wrap your `CharStream` with [`doc/resources/CaseChangingCharStream.java`](resources/CaseChangingCharStream.java) (included in this repository; `CharStreams.fromFileName`, `CharStreams.fromFile`, and `CharStreams.fromString` work across all `4.13.2.x` releases, while `CharStreams.fromPath` is added `@since 4.13.2.24` and absent on tag `4.13.2.23`):

```java
CharStream input = CharStreams.fromFileName("test.sql");
CaseChangingCharStream upper = new CaseChangingCharStream(input, true);
SomeSQLLexer lexer = new SomeSQLLexer(upper);
```

Because `CaseChangingCharStream.getText(Interval)` delegates to the underlying `CharStream`, token text retains the original mixed casing while `LA(int)` feeds uppercased (or lowercased) code points to the lexer.

* **`UnicodeCharStream` contract:** Any custom `CharStream` wrapper in this fork should implement `org.antlr.v4.runtime.UnicodeCharStream` (delegating `supportsUnicodeCodePoints()` to the wrapped stream) so `Lexer.validateInputStream(...)` accepts it on grammars containing supplementary Unicode transitions (`> U+FFFF`, `\p{Letter}`, `\p{Emoji}`, `\P{...}`). `doc/resources/CaseChangingCharStream.java` already implements `UnicodeCharStream`.
* **Packaging & Unicode mapping notes:** When copying `CaseChangingCharStream.java` into your project, move it from `package org.antlr.v4.runtime;` into your own application package to avoid split packages on JDK 9+ module paths. Note also that `Character.toUpperCase(int)` / `Character.toLowerCase(int)` perform 1:1 simple Unicode case mapping (not 1-to-many expansions such as `'ß' → "SS"` or locale-specific Turkish dotted/dotless `'i'` rules).
* *(Upstream ANTLR 4.10+ superseded `CaseChangingCharStream` wrappers with `options { caseInsensitive = true; }`; this fork retains [`doc/resources/CaseChangingCharStream.java`](resources/CaseChangingCharStream.java) for Java 8+ callers who prefer Approach 2.)*
