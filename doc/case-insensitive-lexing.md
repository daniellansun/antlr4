# Case-Insensitive Lexing

In languages with case-insensitive keywords (such as SQL, where `BeGiN`, `begin`, and `BEGIN` denote the same keyword), this optimized fork supports three clean strategies:

1. **Native `options { caseInsensitive = true; }` (recommended on `4.13.2.25-SNAPSHOT`+):** Set `caseInsensitive = true` at the grammar level, per lexer rule, or via `-DcaseInsensitive=true`.
   * **Advantages:** Concise grammar rules (`K_UPDATE : 'UPDATE' ;`), full Unicode 16.0 simple case folding (`CaseInsensitiveRangeFolder`), per-rule override (`options { caseInsensitive = false; }` for case-sensitive tokens), and **100% full speed** on `FlatLexerTable` / `FlatLexerByteScanner` / `CodePointLexerRunner` / direct packed `TokenList` emission.
   * **Version note:** Introduced `@since 4.13.2.25` (branch `opt`). Published tag `me.sunlan:4.13.2.24` (and `com.tunnelvisionlabs:4.9.0`) do not support `caseInsensitive` and emit `warning(83)`.
2. **Case-insensitive lexer fragments (recommended when targeting `me.sunlan:4.13.2.24` or earlier):** Spell keywords using case-insensitive character-set fragments (`fragment A : [aA];`).
   * **Advantages:** Self-contained in the grammar across all versions; keeps selective case sensitivity for string literals/identifiers; **stays 100% on this fork's fastest lexing path** (`CodePointStringCharStream` + `CodePointLexerRunner` + `FlatLexerTable` + `AsciiSelfLoopSnapshot` + direct packed `TokenList` emission).
   * **Disadvantage:** Keyword rules are slightly more verbose (`K_UPDATE : U P D A T E ;`).
3. **Custom case-normalizing `CharStream` wrapper:** Define lexer rules in all uppercase (or all lowercase) and wrap the input stream in a `UnicodeCharStream` whose `LA(int)` returns case-folded characters while `getText(Interval)` preserves the original input text.
   * **Advantages:** Concise grammar rules (`K_UPDATE : 'UPDATE' ;`) with no fragment boilerplate on `4.13.2.24` and earlier releases.
   * **Disadvantages:** Couples grammar and runtime stream; folds *every* character seen by the lexer (requiring care if some tokens are case-sensitive); **in this fork, wrapping a `CodePointCharStream` in a custom stream (which cannot extend `CodePointCharStream` outside `org.antlr.v4.runtime` because its constructors are package-private) bypasses `FlatLexerTable` and `CodePointLexerRunner`'s zero-copy fast paths and disables direct packed `TokenList` emission (`Lexer.isDirectPackedTokenEligible()`), falling back to generic `LexerATNSimulator.match` and eager `CommonToken` allocation.**

---

## Approach 1: Native `options { caseInsensitive = true; }` (`@since 4.13.2.25`)

On `4.13.2.25-SNAPSHOT` and later, declare `caseInsensitive = true` at the grammar level (for `lexer grammar` or combined `grammar` files—forwarded automatically to the implicit lexer, and rejected with `warning(83)` on pure `parser grammar` files), or override it on individual lexer rules:

```antlr
lexer grammar SearchLexer;

options { caseInsensitive = true; }

SELECT     : 'select' ;
FROM       : 'from' ;
CASE_ID    options { caseInsensitive = false; } : [a-z][a-z0-9_]* ;
WS         : [ \t\r\n]+ -> skip ;
```

You can also toggle it from the command line with `-DcaseInsensitive=true`. At ATN construction time, `CaseInsensitiveRangeFolder` expands literals, character sets, and ranges using Unicode 16.0 case mappings (with a zero-classload short-circuit over `0xD800..0xF8FF`), so runtime lexing runs at full native `FlatLexerTable` / `CodePointLexerRunner` speed with zero extra per-character work.

* **Diagnostics:** Mixed-case character ranges such as `'A'..'z'` (which include non-letter punctuation like `` '['..'`' ``) emit **`warning(185)`** (`RANGE_PROBABLY_CONTAINS_NOT_IMPLIED_CHARACTERS`), and setting a rule-level `caseInsensitive` value equal to the grammar-level default emits **`warning(187)`** (`REDUNDANT_CASE_INSENSITIVE_LEXER_RULE_OPTION`).

---

<a id="approach-1-case-insensitive-grammar-fragments-recommended"></a>

## Approach 2: Case-Insensitive Grammar Fragments (Portable to `4.13.2.24` and Earlier)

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

<a id="approach-2-custom-casechangingcharstream-wrapper"></a>

## Approach 3: Custom `CaseChangingCharStream` Wrapper

Write uppercase (or lowercase) keyword literals in the lexer grammar:

```antlr
K_UPDATE : 'UPDATE' ;
```

Then wrap your `CharStream` with [`doc/resources/CaseChangingCharStream.java`](resources/CaseChangingCharStream.java) (included in this repository; `CharStreams.fromFileName`, `CharStreams.fromFile`, and `CharStreams.fromString` work across all `4.13.2.x` releases, and `CharStreams.fromPath` is available `@since 4.13.2.24`):

```java
CharStream input = CharStreams.fromFileName("test.sql");
CaseChangingCharStream upper = new CaseChangingCharStream(input, true);
SomeSQLLexer lexer = new SomeSQLLexer(upper);
```

Because `CaseChangingCharStream.getText(Interval)` delegates to the underlying `CharStream`, token text retains the original mixed casing while `LA(int)` feeds uppercased (or lowercased) code points to the lexer.

* **`UnicodeCharStream` contract:** Any custom `CharStream` wrapper in this fork should implement `org.antlr.v4.runtime.UnicodeCharStream` (delegating `supportsUnicodeCodePoints()` to the wrapped stream) so `Lexer.validateInputStream(...)` accepts it on grammars containing supplementary Unicode transitions (`> U+FFFF`, `\p{Letter}`, `\p{Emoji}`, `\P{...}`). `doc/resources/CaseChangingCharStream.java` already implements `UnicodeCharStream`.
* **Packaging & Unicode mapping notes:** When copying `CaseChangingCharStream.java` into your project, move it from `package org.antlr.v4.runtime;` into your own application package to avoid split packages on JDK 9+ module paths. Note also that `Character.toUpperCase(int)` / `Character.toLowerCase(int)` perform 1:1 simple Unicode case mapping (not 1-to-many expansions such as `'ß' → "SS"` or locale-specific Turkish dotted/dotless `'i'` rules).
* *(Both upstream ANTLR 4.10+ and `me.sunlan:4.13.2.25-SNAPSHOT`+ supersede `CaseChangingCharStream` wrappers with native `options { caseInsensitive = true; }`; this fork retains [`doc/resources/CaseChangingCharStream.java`](resources/CaseChangingCharStream.java) for Java 8+ callers targeting `4.13.2.24` or preferring a runtime stream wrapper.)*
