# Grammar Structure

An ANTLR 4 grammar consists of a grammar header followed by optional prequel declarations and one or more rules:

```antlr
/** Optional javadoc-style comment */
grammar Name;        // ① required header
options { ... }
import ... ;
tokens { ... }
channels { ... }     // lexer grammars only
@actionName { ... }

rule1                // parser and lexer rules, possibly intermingled
...
ruleN
```

The file containing grammar `X` must be named `X.g4`. Prequel sections (`options`, `import`, `tokens`, `channels`, and named actions) may appear in any order. There can be at most one each of `options`, `import`, and `tokens` (keep `channels` in a single block as well). Everything except the header ① and at least one rule is optional. Rules follow the basic form:

```antlr
ruleName : alternative1 | ... | alternativeN ;
```

Parser rule names begin with a non-uppercase `NameStartChar` (typically a **lowercase** letter, or a caseless Unicode letter such as CJK; see [lexicon.md](lexicon.md#identifiers)); lexer rule names must begin with an **uppercase** letter.

A `grammar Name;` declaration without a prefix creates a **combined grammar** containing both parser and lexer rules. Use `parser grammar` or `lexer grammar` for split grammars:

```antlr
parser grammar Name;
...
```

```antlr
lexer grammar Name;
...
```

* Only **lexer grammars** can define lexical `mode` sections.
* Only **lexer grammars** can declare custom `channels` (using `channels` in parser or combined grammars triggers `error(163)` or `error(164)`):
  ```antlr
  channels {
      WHITESPACE_CHANNEL,
      COMMENTS_CHANNEL
  }
  ```
  Custom channels can then be referenced in lexer commands:
  ```antlr
  WS : [ \r\t\n]+ -> channel(WHITESPACE_CHANNEL) ;
  ```
  *(Fork note: callers that use `-> channel(HIDDEN)` in a grammar for formatting/IDE tools can opt into `CommonTokenStream.setDiscardOffChannelTokens(true)` when parsing inputs where hidden tokens are not needed; see [optimized-fork.md](optimized-fork.md#dual-mode-chunked-tokenlist-unified-tokenstreamcursor-and-opt-in-off-channel-discarding).)*

For full syntax details, see [Lexer Rules](lexer-rules.md), [Parser Rules](parser-rules.md), [Options](options.md), and [Actions and Attributes](actions.md).

---

## Grammar Imports

Grammar `import` splits large grammars into reusable modules using inheritance semantics similar to classes in object-oriented languages. A main grammar inherits all rules, token definitions, channel definitions, and named actions from imported grammars, and rules in the main grammar override imported rules of the same name.

Conceptually, `import` merges the imported grammars into a single effective grammar before code generation. In the diagram below, `MyELang` imports `ELang`:

<img src="images/combined.png" width="400" alt="Combined grammar import example">

`MyELang` inherits `stat`, `WS`, and `ID`, overrides `expr`, and adds `INT`:

```text
$ antlr4 MyELang.g4
$ javac MyELang*.java
$ grun MyELang stat
34;
a;
;
^D
line 3:0 extraneous input ';' expecting {INT, ID}
```

Import merging rules:

* **Modes:** Lexical modes in the main or imported lexer grammars are merged; if every rule in an imported mode is overridden outside that mode, the empty mode is discarded.
* **Tokens, channels, and actions:** `tokens`, `channels`, and named actions such as `@members` are merged (avoid embedded actions in imported grammars to keep them reusable).
* **Options in imported grammars:** If an imported grammar specifies an option whose value differs from the root grammar's effective option value (including built-in defaults and CLI `-D` overrides), ANTLR ignores the imported option and emits `warning(109)` (`OPTIONS_IN_DELEGATE`).
* **Nested imports:** Imports are resolved depth-first; if multiple imported grammars define rule `r`, the first definition encountered wins. Below, `Nested` visits `G1`, `G3`, then `G2`, selecting `r` from `G3`:

<img src="images/nested.png" width="350" alt="Nested grammar import precedence">

Supported import combinations:

* **Lexer grammars** can import lexer grammars (including lexers with modes).
* **Parser grammars** can import parser grammars.
* **Combined grammars** can import combined grammars, parser grammars, or lexer grammars without modes.

Imported lexer rules are appended after the main grammar's lexer rules so main-grammar rules take precedence. For example, if the main grammar defines `IF : 'if' ;` and an imported grammar defines `ID : [a-z]+ ;`, `IF` still wins for `'if'`.

---

## Tokens Section

The `tokens` block defines symbolic token types that have no dedicated lexer rule (for example, token types assigned dynamically by lexer actions or `-> type(...)`):

```antlr
tokens { BEGIN, END, IF, THEN, WHILE }

@lexer::header { import java.util.*; }

@lexer::members {
    Map<String, Integer> keywords = new HashMap<String, Integer>() {{
        put("begin", BEGIN);
        put("end", END);
    }};
}
```

Any token referenced in a parser rule without a prior declaration is added automatically with `warning(125)`:

```text
$ cat Tok.g4
grammar Tok;
tokens { A, B, C }
a : X ;
$ antlr4 Tok.g4
warning(125): Tok.g4:3:4: implicit definition of token 'X' in parser
$ cat Tok.tokens
A=1
B=2
C=3
X=4
```

---

## Actions at the Grammar Level

For the Java target, two grammar-level named actions are defined outside rules:

* **`@header { ... }`** — Injected at the top of generated source files before the class/interface declaration. Note: only an **unscoped** `@header` is injected into generated Listener and Visitor files; `@parser::header` and `@lexer::header` apply solely to the parser or lexer class.
* **`@members { ... }`** — Injected into the generated recognizer class body as fields and methods.

In combined grammars, unscoped `@header` and `@members` apply to **both** the parser and the implicit lexer (and unscoped `@header` also applies to generated listeners and visitors); qualify them with `@parser::name` or `@lexer::name` to target only one recognizer.

```antlr
grammar Count;

@header {
package foo;
}

@members {
int count = 0;
}

list
@after { System.out.println(count + " ints"); }
    : INT { count++; } (',' INT { count++; })*
    ;

INT : [0-9]+ ;
WS  : [ \r\t\n]+ -> skip ;
```

Place `Count.g4` in directory `foo` (or use `-package foo` with `-o`):

```text
$ cd foo
$ antlr4 Count.g4
$ ls
Count.g4                Count.interp            Count.tokens
CountBaseListener.java  CountLexer.interp       CountLexer.java
CountLexer.tokens       CountListener.java      CountParser.java
$ javac *.java
$ cd ..
$ grun foo.Count list
9, 10, 11
^D
3 ints
```

---

## Fork-Specific Grammar & Rule Constructs

In addition to standard ANTLR 4 grammar syntax, this optimized fork supports:

* **`options { caseInsensitive=true; }`** (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`) on `lexer grammar`, combined `grammar`, or individual lexer rules for Unicode 16.0 case-insensitive lexing ([options.md](options.md#grammar-options), [case-insensitive-lexing.md](case-insensitive-lexing.md)).
* **Contextual soft keywords (`TOKEN_REF<text='...'>`)** (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`) in parser rules, lowering to zero-allocation `_matchKw` or allow-listed `_kw` guards without reserving identifiers globally in the lexer ([options.md](options.md#contextual-soft-keyword-text-since-413225)).
* **Compile-time parameterized template rules (`rule<P1, P2>`, `@inline` / `options { inline=true; }`, and `options { stdMacros=true; }`)** (`4.13.2.25-SNAPSHOT`, `@since 4.13.2.25`) expanded before ATN construction by `ParameterizedRuleExpander`, with five built-in `@inline` stdlib macros (`delimited`, `separatedNonEmptyList`, `separatedList`, `optTrailingNonEmptyList`, `optTrailingList`) when `stdMacros=true` ([options.md](options.md#grammar-options), [optimized-fork.md](optimized-fork.md#native-case-insensitive-lexing-soft-keywords-parameterized-rules--two-stage-helper-413225-snapshot-since-413225)).
* **`options { baseContext=otherRule; }`** on parser rules to share one `ParserRuleContext` class across syntactic variants ([options.md](options.md#rule-options), [optimized-fork.md](optimized-fork.md#base-context)).
* **`@leftfactor{ruleName}`** on parser rules for parse-tree-preserving automated left factoring ([optimized-fork.md](optimized-fork.md#automated-left-factoring)).
* **`@version{N}`** on parser rules to emit `@RuleVersion(N)` for compile-time and runtime rule-dependency verification ([optimized-fork.md](optimized-fork.md#rule-versioning)).
* **`options { sll=true; }`** on plain parenthesized parser choice blocks and the inner multi-alternative body of `(...)*`/`(...)+` loops to force SLL-only prediction ([options.md](options.md#block-options)).
