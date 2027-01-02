# Lexical Analysis

## How can I parse non-ASCII text and use characters in token rules?

ANTLR 4 supports the full Unicode code-point range (`U+0000..U+10FFFF`), `\uXXXX` / `\u{XXXXXX}` escapes, and `\p{...}` / `\P{...}` Unicode properties (`me.sunlan:4.13.2.24` generates them from **Unicode 16.0** via build-time ICU4J `77.1` `<scope>provided</scope>`; `org.antlr:4.13.2` uses **Unicode 15.0** via compile-scope ICU4J `72.1`; `com.tunnelvisionlabs:4.9.0` uses **Unicode 9.0** via ICU4J `58.2`). See [Lexers and Unicode Text](../unicode.md), [Three-Way Distribution Comparison](../antlr4-three-way-comparison.md), [Lexer Rules](../lexer-rules.md#lexer-rule-elements), and [this Stack Overflow discussion](https://stackoverflow.com/questions/28126507/antlr4-using-non-ascii-characters-in-token-rules/28129510#28129510).

Always construct input streams using `CharStreams` (`fromString`, `fromPath` [`@since 4.13.2.24`], `fromByteBuffer` [`@since 4.13.2.25`], `fromFileName`, `fromFile`, `fromStream`, `fromReader`, `fromChannel`) or chunked `CodePointBuffer.Builder.appendUtf8(ByteBuffer)` / `finishUtf8()` (`@since 4.13.2.25`) rather than `@Deprecated` `ANTLRInputStream` / `ANTLRFileStream` (which are limited to 16-bit BMP characters). In this fork, `CharStreams.fromString` wraps BMP strings in zero-copy `CodePointStringCharStream` (calling `String.codePointCount(0, len)` on JDK 9+ Compact Strings JVMs—O(1) for Latin-1 strings, O(N) for non-Latin-1 UTF-16 BMP strings such as CJK or Cyrillic—or SIMD Latin-1 `CodePointStringSupport.fromStringJdk8Latin1Fast` [`4.13.2.25-SNAPSHOT`] / reverse 8-char 2-accumulator `CodePointStringSupport.fromStringJdk8Scan` on JDK 8) and upgrades to 32-bit storage only when supplementary code points are present. On `4.13.2.25-SNAPSHOT`, `CharStreams.fromFile`/`fromFileName` stream via `FileInputStream` (and `fromPath` via `Files.newInputStream`) with adaptive `8 KiB → 128 KiB` ASCII chunk ramping, `fromByteBuffer` / `appendUtf8` decode heap, sliced, read-only, or direct `ByteBuffer` chunks directly via zero-`wrap` 64-bit SWAR `CodePointUtf8ChunkDecoder` + 64-byte `probeLeadingType` lookahead + lazy `CodePointBuffer.Builder.directScratch` (`1.47×–1.77×` faster across OpenJDK 8/17/25 and up to `−55.6%` mixed UTF-8 heap allocation vs. pre-SWAR `4.13.2.25-SNAPSHOT`), `fromChannel` adds zero-decode Latin-1 fast-drain `drainChannelLatin`, and flat lexing adds split-`int[]` `LexerKeywordTable` (fitting `classify` under JDK 8's `InlineSmallCode` threshold), JDK 21+-gated `char[2048]`-chunked `FlatLexerCharChunkScanner` / `FlatLexerCharChunkMultilineWalker`, `CodePointByteFrontierScanner`, unrolled-scalar `DESC_CTRL_RANGE` exclusion scanning, `O(n)` ASCII CRLF multiline scanning, and lazy non-ASCII minterm scanning via `FlatLexerNonAsciiWalker`; see [optimized-fork.md](../optimized-fork.md#zero-copy-codepointstringcharstream-codepointcharstream-and-codepointlexerrunner).

---

## How do I replace escape characters in string tokens?

In most applications it is cleaner, faster, and target-independent to keep the raw literal token text in the lexer and unescape it later in a listener, visitor, or AST builder.

If you do need to unescape inside the lexer, perform the unescaping in a **single end-of-rule action** using `setText(unescape(getText()))` (in a combined grammar, use `@lexer::members`; in a standalone `lexer grammar`, bare `@members` is equivalent):

```antlr
lexer grammar FooLexer;

@lexer::members { // or bare @members in a standalone lexer grammar
    private static String unescape(String raw) {
        StringBuilder buf = new StringBuilder(raw.length());
        for (int i = 1, end = raw.length() - 1; i < end; i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < end) {
                char next = raw.charAt(++i);
                switch (next) {
                    case 'r':  buf.append('\r'); break;
                    case 'n':  buf.append('\n'); break;
                    case 't':  buf.append('\t'); break;
                    case '\\': buf.append('\\'); break;
                    case '"':  buf.append('"');  break;
                    default:   buf.append(next); break;
                }
            } else {
                buf.append(c);
            }
        }
        return buf.toString();
    }
}

STR : '"' ( '\\' [rnt\\"] | ~[\\"] )* '"'
      { setText(unescape(getText())); }
    ;
```

> **Performance warning — never place custom `{ ... }` actions inside a lexer `(...)*` / `(...)+` loop:** Placing `{ buf.append(...); }` inside a repeated lexer subrule creates a position-indexed `LexerIndexedCustomAction` at every matched character offset. That prevents static lexer DFA cycle closure—causing **O(L²) lexer DFA state explosion** on long string literals, forcing `LexerActionExecutor.MODE_SLOW`, and disabling `AsciiSelfLoopSnapshot` fast scanning. Always keep custom `{ ... }` lexer actions at the end of the rule.
>
> **Note on interpreters:** Custom `{ ... }` lexer actions do **not** run in `LexerInterpreter` (though built-in lexer commands such as `-> skip`, `-> channel(...)`, `-> mode(...)`, and `-> type(...)` do run). By contrast, `XPath` uses its own internal `XPathLexer` and `ParseTreePatternMatcher` uses the compiled `Lexer` you pass to it. See [interpreters.md](../interpreters.md) and [antlr/antlr4#483](https://github.com/antlr/antlr4/issues/483#issuecomment-37326067).

---

<a id="how-do-i-do-case-insensitive-lexing-and-why-did-options--caseinsensitivetrue--emit-warning-83"></a>

## How do I do case-insensitive lexing (`options { caseInsensitive=true; }` in `4.13.2.25-SNAPSHOT` vs. `4.13.2.24`)?

* **On `4.13.2.25-SNAPSHOT` and later (recommended):** Native Unicode 16.0 **`options { caseInsensitive = true; }`** is supported at both the grammar level (`lexer grammar` and combined `grammar`, plus `-DcaseInsensitive=true`) and individual lexer-rule level (with `warning(185)` for mixed-case ranges and `warning(187)` for redundant rule overrides; rejected with `warning(83)` on pure `parser grammar`), keeping lexing 100% on `FlatLexerTable`, `FlatLexerByteScanner`, `CodePointLexerRunner`, and direct packed `TokenList` emission.
* **On published tag `me.sunlan:4.13.2.24` (and `com.tunnelvisionlabs:4.9.0`):** `caseInsensitive` is not yet implemented and emits `warning(83): unsupported option 'caseInsensitive'`. Use one of the two portable strategies in [Case-Insensitive Lexing](../case-insensitive-lexing.md):
  1. **Recommended (full speed):** Define reusable ASCII character-set fragments (`fragment A : [aA] ; ...`) and spell keywords with them (`K_UPDATE : U P D A T E ;`).
  2. **Custom `UnicodeCharStream` wrapper:** Wrap your input stream with [`doc/resources/CaseChangingCharStream.java`](../resources/CaseChangingCharStream.java) (note that custom stream wrappers bypass `FlatLexerTable`, `CodePointLexerRunner`, and direct packed `TokenList` emission).

---

## Why are my keywords treated as identifiers?

Keywords such as `def` or `int` also match a generic `ID` rule. ANTLR resolves equal-length lexical ambiguities in favor of the rule defined **first** in the grammar, so place explicit keyword rules **before** `ID` (implicit string literals written directly inside parser rules, such as `'int'` below, are automatically synthesized *ahead* of explicit lexer rules and therefore also take precedence over `ID`):

```antlr
grammar T;

decl : DEF 'int' ID ';' ;

DEF : 'def' ;    // must precede ID
ID  : [a-z]+ ;
WS  : [ \t\r\n]+ -> skip ;
```

> **Contextual soft keywords (`@since 4.13.2.25`):** Conversely, if a word such as `var`, `record`, or `yield` should act as a keyword only in specific parser contexts while remaining a normal `ID` everywhere else, on `4.13.2.25-SNAPSHOT` you can write **`ID<text='var'>`** directly in parser rules instead of reserving it in the lexer or hand-writing semantic predicates. `SoftKeywordLowerer` lowers committed sites to zero-predicate `Parser._matchKw` and competing sites to zero-allocation allow-listed `Parser._kw(k, "var")` guards (see [options.md](../options.md#contextual-soft-keyword-text-since-413225)).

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

> **Fork performance note:** With `-> channel(HIDDEN)`, `me.sunlan:4.13.2.24`'s quiescence-gated `FlatLexerTable` (with direct `CHUNK_EMIT_HIDDEN`) and dual-mode 256-slot `TokenList` store uninspected hidden tokens in compact 8 B/token 1-`long` SoA pages (widening transparently to 16 B/token, with zero delta array on pure-packed identity chunks) and materialize 48 B `CommonToken` objects lazily on demand—delivering **`1.96×` faster** serial lexing (`90.00 MiB/s`) and **`1.43×` faster** full parsing than `org.antlr:4.13.2` (**`2.32×`** and **`2.36×`** vs. `com.tunnelvisionlabs:4.9.0`) with **85.6%** and **46.0%** lower heap allocation on the full 17,689-file JDK 8 `src.zip` corpus (OpenJDK 8). Callers that parse a `channel(HIDDEN)` grammar without ever inspecting hidden tokens can additionally call `tokens.setDiscardOffChannelTokens(true)` on `CommonTokenStream` (before lexing/pre-fetching starts) to discard off-channel tokens at the lexer frontier—reaching **`2.57×`** lexing (`118.42 MiB/s`, **−91.9%** alloc) and **`1.71×`** full parsing (`32.30 MiB/s`, **−51.3%** alloc) vs. `org.antlr:4.13.2` (**`3.05×`** and **`2.83×`** vs. `com.tunnelvisionlabs:4.9.0`); freshly measured on `4.13.2.25-SNAPSHOT`, full-corpus lexing reaches **`2.17×`** (`163.82 MiB/s`, `−89.2%` alloc; `2.89×` vs. `tvl:4.9.0`) and full parsing reaches **`1.18×`** (`−46.3%` alloc; `1.98×` vs. `tvl:4.9.0`), or **`2.69×`** (`203.50 MiB/s`, `−92.4%` alloc) and **`1.99×`** (`52.62 MiB/s`, `−51.6%` alloc) with opt-in off-channel discarding—see [antlr4-three-way-comparison.md](../antlr4-three-way-comparison.md) and [optimized-fork.md](../optimized-fork.md#dual-mode-chunked-tokenlist-unified-tokenstreamcursor-and-opt-in-off-channel-discarding).

---

## How does this fork handle bare carriage-return (`\r`) line endings?

Since `4.13.2.19`, `LexerATNSimulator.consume`, `CodePointLexerRunner`, `FlatLexerTable`, `Lexer.recover(RecognitionException)`, and (`4.13.2.25-SNAPSHOT`) `FlatLexerLineBreakWalker`, `FlatLexerByteScanner`, and lazy `LineIndex` treat standalone bare `\r` characters (not immediately followed by `\n`, including `\r` at EOF and `\r\r`) as line breaks—incrementing `line` and resetting `charPositionInLine` to `0`—while standard `\r\n` pairs remain a single line break incremented on `\n`. See [optimized-fork.md](../optimized-fork.md#bare-carriage-return-r-line-endings).
