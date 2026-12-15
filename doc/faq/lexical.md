# Lexical Analysis

## How can I parse non-ASCII text and use characters in token rules?

ANTLR 4 supports the full Unicode code-point range (`U+0000..U+10FFFF`), `\uXXXX` / `\u{XXXXXX}` escapes, and `\p{...}` / `\P{...}` Unicode properties (generated from ICU4J `58.3` / Unicode 9.0 in this fork). See [Lexers and Unicode Text](../unicode.md), [Lexer Rules](../lexer-rules.md#lexer-rule-elements), and [this Stack Overflow discussion](https://stackoverflow.com/questions/28126507/antlr4-using-non-ascii-characters-in-token-rules/28129510#28129510).

Always construct input streams using `CharStreams` (`fromString`, `fromFileName`, `fromFile`, `fromStream`, `fromReader`, `fromChannel`) rather than `@Deprecated` `ANTLRInputStream` / `ANTLRFileStream` (which are limited to 16-bit BMP characters). In this fork, `CharStreams.fromString` wraps BMP strings in zero-copy `CodePointStringCharStream` (using a JDK 9+ Compact Strings fast path where HotSpot C2 inlines `String.codePointCount(0, len)` to an O(1) `LATIN1` coder check) and upgrades to 32-bit storage only when supplementary code points are present; see [optimized-fork.md](../optimized-fork.md#zero-copy-codepointstringcharstream-codepointcharstream-and-codepointlexerrunner).

---

## How do I replace escape characters in string tokens?

In most applications it is cleaner, faster, and target-independent to keep the raw literal token text in the lexer and unescape it later in a listener, visitor, or AST builder.

If you do need to unescape inside the lexer, accumulate into a lexer member `StringBuilder` using `@lexer::members` (in a combined grammar, bare `@members` is copied into both the parser and the implicit lexer; in a standalone `lexer grammar`, bare `@members` is equivalent) and `appendCodePoint` (to avoid truncating supplementary code points `> U+FFFF`):

```antlr
lexer grammar FooLexer;

@lexer::members { // or bare @members in a standalone lexer grammar
    private final StringBuilder buf = new StringBuilder();
}

STR : '"'
      ( '\\'
        ( 'r'  { buf.append('\r'); }
        | 'n'  { buf.append('\n'); }
        | 't'  { buf.append('\t'); }
        | '\\' { buf.append('\\'); }
        | '"'  { buf.append('"'); }
        )
      | ~('\\' | '"') { buf.appendCodePoint(_input.LA(-1)); }
      )*
      '"'
      { setText(buf.toString()); buf.setLength(0); }
    ;
```

> **Note on interpreters:** Custom `{ ... }` lexer actions do **not** run in `LexerInterpreter` (though built-in lexer commands such as `-> skip`, `-> channel(...)`, `-> mode(...)`, and `-> type(...)` do run). By contrast, `XPath` uses its own internal `XPathLexer` and `ParseTreePatternMatcher` uses the compiled `Lexer` you pass to it. See [interpreters.md](../interpreters.md) and [antlr/antlr4#483](https://github.com/antlr/antlr4/issues/483#issuecomment-37326067).

---

## Why are my keywords treated as identifiers?

Keywords such as `def` or `int` also match a generic `ID` rule. ANTLR resolves equal-length lexical ambiguities in favor of the rule defined **first** in the grammar, so place keyword rules (and string literals) **before** `ID`:

```antlr
grammar T;

decl : DEF 'int' ID ';' ;

DEF : 'def' ;    // must precede ID
ID  : [a-z]+ ;
WS  : [ \t\r\n]+ -> skip ;
```

---

## Why are there no whitespace tokens in the token stream?

If your whitespace rule uses `-> skip`:

```antlr
WS : [ \t\r\n\u000C]+ -> skip ;
```

the lexer discards matched whitespace completely, so neither `CommonTokenStream` nor `TokenStreamRewriter` ever sees those tokens. Change `-> skip` to `-> channel(HIDDEN)` to retain whitespace on the hidden channel (invisible to parser rules, yet preserved for formatters and rewriters):

```antlr
WS : [ \t\r\n\u000C]+ -> channel(HIDDEN) ;
```

> **Fork performance note:** With `-> channel(HIDDEN)`, this fork's dual-mode chunked `TokenList` stores uninspected hidden tokens in compact 16 B/token metadata pairs (plus a lazily allocated `byte[256]` delta index per 256-slot chunk) and materializes `CommonToken` objects lazily on demand—substantially lowering allocation on both JDK 8 and JDK 25 (though dense hidden-token runs can show a minor throughput trade-off across HotSpot versions such as JDK 8 vs. JDK 25). Callers that parse a `channel(HIDDEN)` grammar without ever inspecting hidden tokens can call `tokens.setDiscardOffChannelTokens(true)` on `CommonTokenStream` to discard off-channel tokens at the lexer frontier with zero retention overhead; see [optimized-fork.md](../optimized-fork.md#dual-mode-chunked-tokenlist-unified-tokenstreamcursor-and-opt-in-off-channel-discarding).

---

## How does this fork handle bare carriage-return (`\r`) line endings?

Since `4.13.2.19`, `LexerATNSimulator.consume`, `CodePointLexerRunner`, and `Lexer.recover(RecognitionException)` treat standalone bare `\r` characters (not immediately followed by `\n`, including `\r` at EOF and `\r\r`) as line breaks—incrementing `line` and resetting `charPositionInLine` to `0`—while standard `\r\n` pairs remain a single line break incremented on `\n`. See [optimized-fork.md](../optimized-fork.md#bare-carriage-return-r-line-endings).