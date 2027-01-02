# Grammar Lexicon

ANTLR's grammar syntax follows familiar C/Java conventions with specialized notation for grammatical rules.

---

## Comments

ANTLR supports single-line (`//`), multiline (`/* ... */`), and Javadoc-style (`/** ... */`) comments:

```antlr
/** Grammar-level Javadoc comment */
grammar T;
/* Multi-line
   comment */

/** Rule-level Javadoc comment */
decl : ID ; // single-line comment
```

Javadoc comments are intended at the start of a grammar or rule (ignored by the parser itself).

---

## Identifiers

Token names and lexer rule names must begin with an **uppercase** letter (`Character.isUpperCase`), whereas parser rule names begin with any non-uppercase `NameStartChar` (`!Character.isUpperCase`, including lowercase Latin letters and caseless Unicode letters such as CJK). Subsequent characters may be letters, digits, or underscores:

```antlr
ID, LPAREN, RIGHT_CURLY                // token names / lexer rules
expr, simpleDeclarator, d2, header_file // parser rule names
```

Like Java, ANTLR accepts Unicode characters in rule and token names:

<img src="images/nonascii.png" width="100" alt="Non-ASCII identifier example">

Internally, `ANTLRLexer.g` (written in ANTLR 3 syntax) recognizes grammar identifiers via `Grammar.isTokenName(...)` (which checks `Character.isUpperCase(id.charAt(0))`) and splits `NameStartChar` around the UTF-8 BOM `\uFEFF` (skipped separately by `UnicodeBOM`):

```antlr
ID : a=NameStartChar NameChar*
     {
         if (Grammar.isTokenName($a.text)) $type = TOKEN_REF;
         else $type = RULE_REF;
     }
   ;

fragment NameChar
    : NameStartChar
    | '0'..'9'
    | '_'
    | '\u00B7'
    | '\u0300'..'\u036F'
    | '\u203F'..'\u2040'
    ;

fragment NameStartChar
    : 'A'..'Z' | 'a'..'z'
    | '\u00C0'..'\u00D6'
    | '\u00D8'..'\u00F6'
    | '\u00F8'..'\u02FF'
    | '\u0370'..'\u037D'
    | '\u037F'..'\u1FFF'
    | '\u200C'..'\u200D'
    | '\u2070'..'\u218F'
    | '\u2C00'..'\u2FEF'
    | '\u3001'..'\uD7FF'
    | '\uF900'..'\uFDCF'
    | '\uFDF0'..'\uFEFE'
    | '\uFF00'..'\uFFFD'
    ;
```

Pass `-encoding UTF-8` to `org.antlr.v4.Tool` whenever your `.g4` file uses non-ASCII characters (see [tool-options.md](tool-options.md#-encoding-encodingname)).

---

## Literals

ANTLR does not distinguish between character literals and string literals. All literal tokens (one or more characters) are enclosed in **single quotes**, such as `';'`, `'if'`, `'>='`, and `'\''` (a single-character literal containing a single quote). Literals never contain regular expressions.

Supported escape sequences inside literals:

* Standard escapes: `\n`, `\r`, `\t`, `\b`, `\f`, `\\`, and `\'`
* Fixed-width Unicode escapes: `\uXXXX` (exactly 4 hexadecimal digits, `U+0000..U+FFFF`), e.g., `'\u00E8'` (`'è'`)
* Extended Unicode escapes: `\u{XXXXXX}` (1–6 hexadecimal digits, validated within `U+0000..U+10FFFF`), e.g., `'\u{1F4A9}'` (`'💩'`)

Unicode characters may also be written directly inside single quotes:

```antlr
grammar Foreign;
a : '外' ;
```

### Runtime Character Streams in This Fork

Generated Java recognizers operate over the full Unicode code-point range (`0x0000..0x10FFFF`). Construct input streams using the `CharStreams` factory methods (`fromString`, `fromPath` [`@since 4.13.2.24`, absent on `4.13.2.23`], `fromByteBuffer` [`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`], `fromFileName`, `fromFile`, `fromStream`, `fromChannel`, `fromReader`—defaulting to UTF-8 for byte sources; `ANTLRInputStream`/`ANTLRFileStream` are `@Deprecated`).

In this fork, `CharStreams.fromString(...)` wraps BMP `String` inputs in zero-copy `CodePointStringCharStream` (calling `String.codePointCount(0, len)` on JDK 9+ Compact Strings JVMs—which HotSpot C2 folds into an O(1) Latin-1 coder check for Latin-1 strings while scanning non-Latin-1 UTF-16 BMP strings such as CJK or Cyrillic in O(N)—or SIMD Latin-1 `CodePointStringSupport.fromStringJdk8Latin1Fast` [`@since 4.13.2.25`] / reverse 8-char 2-accumulator `CodePointStringSupport.fromStringJdk8Scan` on JDK 8), falling back to 32-bit `CodePoint32BitCharStream` only when supplementary code points are present. On `4.13.2.25-SNAPSHOT`, `CharStreams.fromFile` / `fromFileName` stream via `FileInputStream` (and `fromPath` via `Files.newInputStream`) with adaptive `8 KiB → 128 KiB` ASCII chunk ramping (`ASCII_READ_CHUNK_SIZE = 8192`, ramping to `131,072 B`). See [unicode.md](unicode.md) and [optimized-fork.md](optimized-fork.md#zero-copy-codepointstringcharstream-codepointcharstream-and-codepointlexerrunner).

---

## Actions

Actions are target-language code blocks enclosed in `{ ... }`. Balanced nested `{ ... }` braces and braces inside string literals, character literals, or comments (`"}"`, `'}'`, `/*}*/`) are handled automatically. Note that `ActionSplitter` only unescapes `\$` (leaving `\{` and `\}` verbatim in generated target code), so avoid unbalanced braces outside literals or comments.

Embedded code may appear in:

* Grammar-level named actions (`@header`, `@members`)
* Parser-rule-level named actions (`@init`, `@after`, plus fork annotations `@version`, `@leftfactor`, and [`@since 4.13.2.25`] `@inline` on parameterized template rules `rule<P1, P2>`; not permitted on lexer rules)
* Embedded parser and lexer actions and semantic predicates (`{...}`, `{...}?`)
* Parser rule parameter, return, and local attribute sections (`[...]`)
* Parser rule `catch[...]` and `finally { ... }` blocks
* Parser semantic predicate `<fail={...}>` element options (alongside fork `<text='...'>` contextual soft keywords on `TOKEN_REF` and compile-time template arguments `r<A, B>` `@since 4.13.2.25`)

In parser actions, ANTLR translates `$`-prefixed grammar attribute references (see [Actions and Attributes](actions.md)). In lexer actions, referencing `$x` attributes is a compile error (`error(128)` `ATTRIBUTE_IN_LEXER_ACTION`).

---

## Keywords and Reserved Names

Reserved keywords in ANTLR 4 grammar syntax (`4.13.2.25-SNAPSHOT`; `protected`, `public`, and `private` were also reserved lexer keywords on `<= 4.13.2.24`):

```text
import, fragment, lexer, parser, grammar, returns, locals, throws,
catch, finally, mode
```

Contextual section keywords (recognized as keywords when followed by `{`):

```text
options, tokens, channels
```

Built-in reserved constant names that cannot be redefined as token, channel, or mode names (`error(159)` and `error(171)`–`error(173)`):

```text
EOF, HIDDEN, DEFAULT_TOKEN_CHANNEL, DEFAULT_MODE, SKIP, MORE,
MAX_CHAR_VALUE, MIN_CHAR_VALUE
```

*(On `4.13.2.25-SNAPSHOT`, `protected`, `public`, `private`, and `tree` are no longer reserved as ANTLR lexer keywords in `ANTLRLexer.g`—retained only as imaginary tokens for parser/token ABI parity—so `options { accessLevel=public; }` parses unquoted and non-Java targets can use `tree` as a rule or label identifier; `ErrorType.V3_TREE_GRAMMAR` (`200`) is `@Deprecated` and retained for enum ABI parity.)*

For the **Java target**, `JavaTarget` additionally rejects `rule`, `parserRule`, and all Java language keywords (including `protected`, `public`, `private`, `true`, `false`, and `null`) as grammar, imported-grammar, rule, token, label, alternative-label, channel, or mode names (`error(134)` `USE_OF_BAD_WORD`).
