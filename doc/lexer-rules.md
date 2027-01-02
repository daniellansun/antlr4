# Lexer Rules

A lexer grammar consists of lexer rules, optionally organized into multiple lexical **modes**. Lexer rules define tokens and follow syntax similar to parser rules, except that lexer rules cannot have arguments, return values, or local variables. Lexer rule names must begin with an **uppercase** letter:

```antlr
/** Optional document comment */
TokenName : alternative1 | ... | alternativeN ;

// Per-rule case-insensitivity override (@since 4.13.2.25):
SELECT options { caseInsensitive=true; } : 'select' ;
```

Use `fragment` for reusable helper rules that do not produce tokens on their own:

```antlr
INT : DIGIT+ ;
fragment DIGIT : [0-9] ;
```

---

## Lexical Modes

Modes partition a lexer into context-specific sublexers (for example, inside vs. outside XML tags). The lexer begins in `DEFAULT_MODE` and matches only rules belonging to the active mode. Modes are permitted only in `lexer grammar` files (not combined grammars):

```antlr
// rules in DEFAULT_MODE
...
mode MODE1;
// rules in MODE1
...
mode MODEN;
// rules in MODEN
...
```

---

## Lexer Rule Elements

Lexer rules support two character-level constructs unavailable in parser rules: the `..` range operator and `[...]` character sets. (In parser rules, `[...]` denotes rule arguments/returns/locals, not character sets.)

<table>
<tr>
<th>Syntax</th><th>Description</th>
</tr>

<tr>
<td><code>'literal'</code></td><td>
Match the exact character or sequence of characters (for example, <code>'while'</code> or <code>'='</code>).</td>
</tr>

<tr>
<td><code>[char set]</code></td><td>
<p>Match any single character in the set. <code>x-y</code> denotes the inclusive range from <code>x</code> to <code>y</code>. Supported escapes inside sets are <code>\n</code>, <code>\r</code>, <code>\b</code>, <code>\t</code>, <code>\f</code>, <code>\\</code>, <code>\]</code>, <code>\-</code>, <code>\uXXXX</code> (exactly 4 hex digits), and <code>\u{XXXXXX}</code> (1–6 hex digits, <code>U+0000..U+10FFFF</code>). Escape <code>]</code> and <code>\</code> with <code>\</code>; escape <code>-</code> unless it is the first or last character in the set.</p>

<p>You can also include characters matching Unicode properties with <code>\p{PropertyName}</code> or <code>\p{EnumProperty=Value}</code> (or invert with <code>\P{...}</code>). Property names are <strong>case-insensitive</strong>, and <code>_</code> and <code>-</code> are interchangeable. In <code>me.sunlan:4.13.2.24</code>, Unicode property tables are generated from ICU4J <code>77.1</code> (Unicode 16.0, <code>&lt;scope&gt;provided&lt;/scope&gt;</code>; vs. Unicode 15.0 in <code>org.antlr:4.13.2</code> and Unicode 9.0 in <code>com.tunnelvisionlabs:4.9.0</code>; see <a href="unicode.md">unicode.md</a>):</p>
<ul>
<li>Standard general categories, boolean properties, scripts, and blocks (e.g., <code>\p{Lu}</code>, <code>\p{Symbol}</code>, <code>\p{Blk=Latin_1_Sup}</code>, <code>\p{InLatin_1_Supplement}</code>).</li>
<li>Extra properties: <code>\p{Extended_Pictographic}</code> (alias <code>\p{EP}</code>), <code>\p{EmojiRK}</code>, <code>\p{EmojiNRK}</code>, <code>\p{EmojiPresentation=EmojiDefault}</code>, <code>\p{EmojiPresentation=TextDefault}</code>, and <code>\p{EmojiPresentation=Text}</code>.</li>
</ul>
<p>Note: Unicode properties cannot serve as range endpoints (<code>error(182)</code>), empty or inverted ranges are rejected (<code>error(174)</code>), and overlapping characters/ranges emit <code>warning(180)</code>.</p>

<pre>
WS         : [ \n\u000D] -> skip ;           // same as [ \n\r]
UNICODE_WS : [\p{White_Space}] -> skip ;     // all Unicode whitespace
ID         : [a-zA-Z] [a-zA-Z0-9]* ;
UNICODE_ID : [\p{Alpha}\p{General_Category=Other_Letter}]
             [\p{Alnum}\p{General_Category=Other_Letter}]* ;
EMOJI      : [\u{1F4A9}\u{1F926}] ;          // supplementary code points > U+FFFF
DASHBRACK  : [\-\]]+ ;                       // '-' or ']'
DASH       : [---] ;                         // literal '-'
</pre>
</td>
</tr>

<tr>
<td><code>'x'..'y'</code></td><td>
Match any single character inclusively between <code>'x'</code> and <code>'y'</code> (for example, <code>'a'..'z'</code>, equivalent to <code>[a-z]</code>).</td>
</tr>

<tr>
<td><code>T</code></td><td>
Invoke lexer rule <code>T</code> (either a token rule or a <code>fragment</code> rule). General recursion is allowed, but left recursion is not.
<pre>
ID : LETTER (LETTER | '0'..'9')* ;
fragment LETTER : [a-zA-Z\u0080-\u00FF_] ;
</pre>
</td>
</tr>

<tr>
<td><code>.</code></td><td>
Single-character wildcard matching any single Unicode code point (<code>0x0000..0x10FFFF</code>):
<pre>
ESC : '\\' . ; // match any escaped character
</pre>
</td>
</tr>

<tr>
<td><code>{action}</code></td><td>
Embedded target-language lexer action. Multiple actions may appear anywhere within a lexer rule and are executed in positional order once the outermost token rule matches. To run one action across multiple alternatives, group them in parentheses:
<pre>
END : ('endif' | 'end') { System.out.println("found an end"); } ;
</pre>
<p>Referencing parser-style <code>$x</code> attributes inside a lexer action is an error (<code>error(128)</code>). Actions or commands inside <code>fragment</code> rules are not executed when invoked from another token rule and emit <code>warning(158)</code>.</p>
</td>
</tr>

<tr>
<td><code>{p}?</code></td><td>
Evaluate semantic predicate <code>p</code>. If <code>p</code> returns <code>false</code> at runtime, the surrounding lexer rule becomes nonviable. Predicates are most efficient at the end of a rule. Because lexer actions are queued in <code>LexerActionExecutor</code> and executed only after a token is accepted, predicates cannot observe side effects of lexer actions in the same token. See <a href="predicates.md#predicates-in-lexer-rules">Predicates in Lexer Rules</a>.
</td>
</tr>

<tr>
<td><code>~x</code></td><td>
Match any single character not in set <code>x</code> (a literal, range, character set, or subrule set such as <code>~('x'|'y'|'z')</code> or <code>~[xyz]</code>):
<pre>
COMMENT : '#' ~[\r\n]* '\r'? '\n' -> skip ;
</pre>
</td>
</tr>
</table>

Like parser rules, lexer rules support parenthesized subrules, greedy quantifiers (`?`, `*`, `+`), and nongreedy quantifiers (`??`, `*?`, `+?`).

---

## Line-Ending Handling (Bare `\r` Support)

> **Fork enhancement (since `4.13.2.19`):** `LexerATNSimulator.consume`, `CodePointLexerRunner`, `FlatLexerTable`, `Lexer.recover`, and (`4.13.2.25-SNAPSHOT`) `FlatLexerByteScanner`, `FlatLexerLineBreakWalker`, and lazy `LineIndex` treat a standalone bare carriage return (`\r` not immediately followed by `\n`, including `\r` at EOF and consecutive `\r\r`) as a line break—incrementing `line` and resetting `charPositionInLine` to `0`. Standard `\r\n` pairs remain a single line break whose increment occurs on `\n`. See [optimized-fork.md](optimized-fork.md#bare-carriage-return-r-line-endings).

---

## Recursive Lexer Rules

Unlike regular-expression lexers, ANTLR 4 lexer rules can be directly recursive, making nested constructs such as nested `{ ... }` action blocks straightforward:

```antlr
lexer grammar Recur;

ACTION : '{' ( ACTION | ~[{}] )* '}' ;
WS     : [ \r\t\n]+ -> skip ;
```

---

## Redundant String Literals

Avoid defining the exact same string literal as the sole match of multiple lexer rules (even across modes). Duplicate literal rules in the same mode emit `warning(184)` (`TOKEN_UNREACHABLE`), and across modes the literal becomes unavailable to parser grammars via `tokenVocab`:

```antlr
lexer grammar L;
AND : '&' ;
mode STR;
MASK : '&' ;
```

```antlr
parser grammar P;
options { tokenVocab=L; }
a : '&'   // error(126): cannot create implicit token for string literal in non-combined grammar: '&'
    AND   // valid
    MASK  // valid
  ;
```

---

## Lexer Rule Actions

When `Lexer.nextToken()` accepts a token, `emit()` builds the `Token` from `_type`, `_text`, `_channel`, `_tokenStartCharIndex`, `_tokenStartLine`, and `_tokenStartCharPositionInLine`. Embedded actions may update these via setters such as `setType(...)`:

```antlr
ENUM : 'enum' { if (!enumIsKeyword) setType(Identifier); } ;
```

* Multiple `{ ... }` actions may appear in any position/alternative of a lexer rule and run at their matched offsets via `LexerActionExecutor`.
* `$x` / `$x.y` attribute syntax is disallowed in lexer actions (`error(128)`).
* Actions/commands inside `fragment` rules are ignored when invoked from outer token rules (`warning(158)`).

---

## Lexer Commands

Target-independent lexer commands appear at the end of a lexer rule's **single outermost alternative** using `->` (placing `->` on a rule with multiple outermost `|` alternatives triggers `error(133)`—group alternatives in parentheses first, e.g., `('a' | 'b') -> skip`):

```antlr
TokenName : alternative -> command1, command2(arg) ;
```

Supported commands: `skip`, `more`, `popMode`, `mode(x)`, `pushMode(x)`, `type(x)`, and `channel(x)`.

* Repeating `skip`, `more`, `type`, `channel`, or `mode` in the same clause emits `warning(178)` (`DUPLICATED_COMMAND`); only `pushMode` and `popMode` may repeat cleanly.
* Combining mutually incompatible commands (such as `skip` with `more`, `type`, or `channel`) emits `warning(179)` (`INCOMPATIBLE_COMMANDS`).

### `skip`

Discards the matched text and immediately matches the next token:

```antlr
ID      : [a-zA-Z]+ ;
INT     : [0-9]+ ;
NEWLINE : '\r'? '\n' ;
WS      : [ \t]+ -> skip ;
```

*(Fork note: `CodePointLexerRunner` fuses single `-> skip` rules in place without returning through `Lexer.nextToken()`.)*

### `mode()`, `pushMode()`, `popMode`, and `more`

Mode commands control the active lexical mode and mode stack: `mode(x)` switches the active `_mode` directly without modifying `_modeStack`; `pushMode(x)` pushes the current mode onto `_modeStack` and switches to `x`; and `popMode` pops `_modeStack` back into `_mode` (throwing `java.util.EmptyStackException` if the stack is empty). `more` retains the matched text and appends the next matched rule's text, adopting the final non-`more` rule's token type:

```antlr
// Default mode: outside XML tags
COMMENT      : '<!--' .*? '-->' ;
CDATA        : '<![CDATA[' .*? ']]>' ;
OPEN         : '<' -> pushMode(INSIDE) ;
XMLDeclOpen  : '<?xml' S -> pushMode(INSIDE) ;
SPECIAL_OPEN : '<?' Name -> more, pushMode(PROC_INSTR) ;

mode INSIDE;
CLOSE        : '>' -> popMode ;
SPECIAL_CLOSE: '?>' -> popMode ;
SLASH_CLOSE  : '/>' -> popMode ;
```

```antlr
lexer grammar Strings;
LQUOTE : '"' -> more, mode(STR) ;
WS     : [ \r\t\n]+ -> skip ;

mode STR;
STRING : '"' -> mode(DEFAULT_MODE) ;
TEXT   : . -> more ;
```

### `type()`

Overrides the emitted token type (if repeated, emits `warning(178)` and the rightmost `type()` wins):

```antlr
lexer grammar SetType;
tokens { STRING }
DOUBLE : '"' .*? '"'   -> type(STRING) ;
SINGLE : '\'' .*? '\'' -> type(STRING) ;
WS     : [ \r\t\n]+    -> skip ;
```

### `channel()`

Routes tokens to an off-default channel (such as `HIDDEN` or a custom channel declared via `channels { ... }` in a `lexer grammar`):

```antlr
channels { WSCHANNEL, MYHIDDEN }

BLOCK_COMMENT : '/*' .*? '*/' -> channel(HIDDEN) ;
LINE_COMMENT  : '//' ~[\r\n]* -> channel(HIDDEN) ;
WS            : [ \t\r\n\f]+  -> channel(HIDDEN) ;
```

> **Performance tip in this fork:** Even with `-> channel(HIDDEN)`, `me.sunlan:4.13.2.24`'s quiescence-gated `FlatLexerTable` (with direct `CHUNK_EMIT_HIDDEN`) and dual-mode 256-slot `TokenList` pack uninspected hidden tokens into compact 8 B/token 1-`long` SoA pages (widening transparently to 16 B/token, with zero delta array on pure-packed identity chunks) instead of allocating 48 B `CommonToken` objects eagerly—delivering **`1.96×` faster** serial lexing (`90.00 MiB/s`) and **`1.43×` faster** full parsing than `org.antlr:4.13.2` (**`2.32×`** and **`2.36×`** vs. `com.tunnelvisionlabs:4.9.0`) while cutting heap allocation by **85.6%** and **46.0%** on the full 17,689-file JDK 8 `src.zip` corpus (OpenJDK 8). If a caller never inspects hidden tokens, enabling `tokens.setDiscardOffChannelTokens(true)` on `CommonTokenStream` discards off-channel tokens directly at the lexer frontier, pushing serial lexing to **`2.57×`** (`118.42 MiB/s`, **−91.9%** alloc) and full JDK 8 parsing to **`1.71×`** (`32.30 MiB/s`, **−51.3%** alloc) vs. `org.antlr:4.13.2` (**`3.05×`** and **`2.83×`** vs. `com.tunnelvisionlabs:4.9.0`). On `4.13.2.25-SNAPSHOT`, flat lexing further adds split-`int[]` `LexerKeywordTable` (shrinking `classify` Tier-4 code below JDK 8's `InlineSmallCode` threshold), `FlatLexerByteScanner` / `FlatLexerByteTableSupport` / `FlatLexerByteLineFreeScanner` (`1.63×–1.81×` faster 8-bit CRLF lexing vs. `4.13.2.24`, plus `1.93×–2.21×` faster UTF-8 JSON byte-stream lexing vs. earlier `4.13.2.25-SNAPSHOT` via dedicated eager/line-free `scanSelfLoopEagerBytes` / `scanSelfLoopLineFreeBytes` + `DESC_CTRL_RANGE`), `FlatLexerExclusionScanner` (1–4 stop-char / `DESC_CTRL_RANGE` exclusion scanning) + `O(n)` ASCII CRLF `FlatLexerLineBreakWalker`, line-free BMP `FlatLexerLineFreeScanner` (+ lazy `LineIndex`), `FlatLexerNonAsciiWalker`, opt-in AOT Format v2 `-static-lexer-dfa` (`StaticLexerDfaV2Encoder` / `StaticLexerDfaV2Decoder` with optional non-ASCII minterms), and opt-in `IncrementalLexerSession` (`-green-cst`)—reaching **`2.17×`** serial lexing (`163.82 MiB/s`, `−89.2%` alloc vs. `org.antlr:4.13.2`; `2.89×` vs. `tvl:4.9.0`) and, with opt-in off-channel discarding, **`2.69×`** lexing (`203.50 MiB/s`, `−92.4%` alloc) and **`1.99×`** full JDK 8 parsing (`52.62 MiB/s`, `−51.6%` alloc) vs. `org.antlr:4.13.2` in the freshly measured `4.13.2.25` comparison. See [antlr4-three-way-comparison.md](antlr4-three-way-comparison.md) and [optimized-fork.md](optimized-fork.md#lexer-simulation-character-streams-and-token-streams).
