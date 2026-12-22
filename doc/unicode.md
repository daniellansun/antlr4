# Lexers and Unicode Text

Since ANTLR 4.7, generated lexers support the full Unicode code-point range (`U+0000` through `U+10FFFF`), including supplementary characters beyond the Basic Multilingual Plane (`> U+FFFF`).

In this fork's bundled Java runtime (`me.sunlan`, **Java 8+**; see [targets.md](targets.md) for separate external targets), `ANTLRInputStream` and `ANTLRFileStream` are **`@Deprecated`** (supporting only BMP 16-bit code units up to `U+FFFF`). Always create input streams through the **`CharStreams`** factory methods, which produce `CodePointCharStream` instances implementing `UnicodeCharStream` (`supportsUnicodeCodePoints() == true`).

---

## Creating Unicode Character Streams (`CharStreams`)

`org.antlr.v4.runtime.CharStreams` provides the following factory methods (defaulting to **UTF-8** and `CodingErrorAction.REPLACE` for byte-based sources; `CharStreams.fromPath` is absent on tag `4.13.2.23` and added `@since 4.13.2.24`):

* `CharStreams.fromString(String s[, String sourceName])` *(returns `CodePointCharStream`)*
* `CharStreams.fromPath(Path path[, Charset charset])` *(`@since 4.13.2.24`; returns `CharStream`)*
* `CharStreams.fromFileName(String fileName[, Charset charset])` *(returns `CharStream`)*
* `CharStreams.fromFile(File file[, Charset charset])` *(returns `CharStream`)*
* `CharStreams.fromStream(InputStream is[, Charset charset[, long inputSize | String sourceName, long inputSize]])` *(returns `CharStream`; closes `is`; 3-arg `inputSize` overload `@since 4.13.2.24`)*
* `CharStreams.fromChannel(ReadableByteChannel channel, ...)` *(1-/2-arg return `CharStream`, 4-/6-arg return `CodePointCharStream`; closes `channel`)*
* `CharStreams.fromReader(Reader r[, String sourceName])` *(returns `CodePointCharStream`; closes `r`)*

Example:

```java
import java.io.IOException;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Token;

public class UnicodeExample {
    public static void main(String[] args) throws IOException {
        CharStream charStream = CharStreams.fromFileName(args[0]);
        Lexer lexer = new UnicodeLexer(charStream);
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        tokens.fill();
        for (Token token : tokens.getTokens()) {
            System.out.println("Got token: " + token);
        }
    }
}
```

Specify a custom encoding when reading non-UTF-8 files:

```java
CharStream input = CharStreams.fromFileName("inputfile", Charset.forName("windows-1252"));
```

---

## Unicode Code Points and Properties in Lexer Grammars

* **Fixed-width BMP escape (`\uXXXX`):** Requires **exactly 4 hexadecimal digits** (`U+0000..U+FFFF`):
  ```antlr
  CYRILLIC : '\u0400'..'\u04FF' ; // or [\u0400-\u04FF]
  ```
* **Extended code-point escape (`\u{...}`):** Accepts **1–6 hexadecimal digits** across the full Unicode range (`U+0000..U+10FFFF`), e.g., characters from the [Emoticons Unicode block](https://www.unicode.org/charts/PDF/U1F600.pdf):
  ```antlr
  EMOTICONS : ('\u{1F600}' | '\u{1F602}' | '\u{1F615}') ; // or [\u{1F600}\u{1F602}\u{1F615}]
  ```
* **Unicode properties (`\p{...}` / `\P{...}`):** Allowed inside lexer `[...]` character sets (case-insensitive; `-` and `_` are equivalent; cannot be used as range endpoints, `error(182)`):
  ```antlr
  EMOJI        : [\p{Emoji}] ;
  JAPANESE     : [\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Han}] ;
  NOT_CYRILLIC : [\P{Script=Cyrillic}] ;
  ```

> **Unicode version comparison across distributions:** Both `me.sunlan:4.13.2.22` (`icu4j:58.3`, `<scope>provided</scope>`) and `com.tunnelvisionlabs:4.9.0` (`icu4j:58.2`, `<scope>provided</scope>`) code-generate `UnicodeData.java` at ANTLR build time from **Unicode 9.0**—including UTS #35 `Extended_Pictographic` (alias `EP`), `EmojiRK`, `EmojiNRK`, `EmojiPresentation={EmojiDefault,TextDefault,Text}`, general category short/long aliases, and `In<Block>` block shortcuts—without pulling ICU4J onto consumers' tool classpaths. By contrast, `org.antlr:4.13.2` generates **Unicode 15.0** property tables from `icu4j:72.1` (and declares it at `<scope>compile</scope>`, adding `13.72 MiB` to its tool classpath). See [antlr4-three-way-comparison.md](antlr4-three-way-comparison.md) and [lexer-rules.md](lexer-rules.md#lexer-rule-elements). Tag `4.13.2.23` keeps those Unicode 9.0 tables. This source line (`4.13.2.24-SNAPSHOT`) generates them from `icu4j:77.1` (**Unicode 16.0**), still at `<scope>provided</scope>`, so ICU4J stays off the consumer tool classpath. Unicode 16 includes the blocks missing from those Unicode 9.0 tables. Individual property assignments can still differ from `org.antlr`'s Unicode 15.0 tables; Unicode 16 dropped `Grapheme_Cluster_Break=E_Base`. The speedups in the next section were measured on `4.13.2.22`.

---

## Storage Architecture & Fork Fast Paths (`CodePointCharStream`)

`CodePointCharStream` picks the tightest backing representation for each input:

* **Zero-copy BMP `String` fast path (`CodePointStringCharStream`, fork optimization):** Whereas both `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0` copy input `String`s into newly allocated backing arrays inside `CharStreams.fromString`, `me.sunlan` inspects the `String`—using `fromStringCompact` on JDK 9+ Compact Strings JVMs (where HotSpot C2 inlines `String.codePointCount(0, len)` and folds `isLatin1()` into an O(1) `LATIN1` coder check; non-Latin-1 UTF-16 BMP strings such as CJK or Cyrillic still execute an O(N) `StringUTF16.codePointCount` scan) or a reverse 8-character 2-accumulator scan (`fromStringJdk8Scan`) on JDK 8. When no supplementary code points are present, it wraps the `String` directly with **zero `byte[]`/`char[]` copy** and runs straight-line through `CodePointLexerRunner.execString` (and quiescence-gated `FlatLexerTable` on `4.13.2.24-SNAPSHOT`). Together with `AsciiSelfLoopSnapshot` and dual-mode packed `TokenList`, this delivers **1.49× faster** serial lexing than `org.antlr:4.13.2` and **1.83× faster** than `com.tunnelvisionlabs:4.9.0` with **−78.0% lower heap allocation** and `0.0 ms` median per-pass G1GC across the full 17,689-file JDK 8 `src.zip` corpus on OpenJDK 8 (`4.13.2.22`; see [antlr4-three-way-comparison.md](antlr4-three-way-comparison.md)).
* **Adaptive array backing (`CodePoint{8,16,32}BitCharStream`):** Byte/file/channel inputs use `CodePointBuffer` (`BYTE` for pure Latin-1 `0x00..0xFF`—half the memory of legacy `ANTLRFileStream`—upgrading cleanly to `CHAR` for BMP or `INT` only when supplementary code points `> U+FFFF` occur), executed via `CodePointLexerRunner.execBuffered`.

> **Performance warning:** Do **not** mix deprecated `ANTLRInputStream`/`ANTLRFileStream` streams with `CharStreams` in the same JVM process if lexing throughput matters. Mixing stream implementations turns monomorphic `CodePointCharStream` call sites into bimorphic or megamorphic dispatches and bypasses `CodePointLexerRunner`.

---

## Migrating Legacy Code Point / UTF-16 Index Calculations

Legacy grammars that matched UTF-16 surrogate code units manually must stay on `ANTLRInputStream` until updated to let `CharStreams` decode code points directly.

Because `CodePointCharStream` indexes by **Unicode code points** rather than UTF-16 `char` code units, applications passing `Token.getStartIndex()` / `Token.getStopIndex()` into Java `String` APIs on inputs containing supplementary characters (`> U+FFFF`) should map code-point indices to UTF-16 offsets (remember that `Token.getStopIndex()` is **inclusive**, so pass `token.getStopIndex() + 1` when computing exclusive end offsets for `String.substring(startUtf16, endUtf16)` so trailing surrogate pairs are not split):

```java
public final class CodePointCounter {
    private final String input;
    public int inputIndex = 0;
    public int codePointIndex = 0;

    public CodePointCounter(String input) {
        this.input = input;
    }

    public int advanceToIndex(int newCodePointIndex) {
        if (newCodePointIndex < codePointIndex) {
            throw new IllegalArgumentException("Index cannot move backwards");
        }
        while (codePointIndex < newCodePointIndex) {
            int codePoint = Character.codePointAt(input, inputIndex);
            inputIndex += Character.charCount(codePoint);
            codePointIndex++;
        }
        return inputIndex;
    }
}
```

---

## Unbuffered Streams (`UnbufferedCharStream` & `UnbufferedTokenStream`)

Standard ANTLR streams buffer the entire input in memory. For huge or infinite streams where parse-tree retention is unnecessary, use `UnbufferedCharStream` and `UnbufferedTokenStream` (note that `UnbufferedTokenStream` is **not** generic) with `new CommonTokenFactory(true)` and `parser.setBuildParseTree(false)`:

```java
CharStream input = new UnbufferedCharStream(is); // note: uses platform default charset & UTF-16 char[]
CSVLexer lex = new CSVLexer(input);
lex.setTokenFactory(new CommonTokenFactory(true)); // copy token text out of sliding buffer
TokenStream tokens = new UnbufferedTokenStream(lex);
CSVParser parser = new CSVParser(tokens);
parser.setBuildParseTree(false);
parser.file();
```

Process tokens via embedded actions as they stream past:

```antlr
data : a=INT { int x = Integer.parseInt($a.text); } ;
```

> **Caveats for `UnbufferedCharStream` and `UnbufferedTokenStream`:**
> * **`UnbufferedCharStream` is BMP-only and rejected on SMP grammars:** It stores `char[]` code units and returns `supportsUnicodeCodePoints() == false`. Passing it to any generated lexer whose grammar contains supplementary Unicode transitions (`> U+FFFF`, `\p{Letter}`, `\p{Emoji}`, `\P{...}`) immediately throws `UnsupportedOperationException` in `Lexer.validateInputStream(...)`. Also, passing an `InputStream` constructs an `InputStreamReader` with the platform default charset—pass an explicit `new InputStreamReader(is, StandardCharsets.UTF_8)` for deterministic UTF-8 decoding.
> * **`UnbufferedTokenStream` does NOT filter hidden/off-channel tokens:** Unlike `CommonTokenStream`, `UnbufferedTokenStream` delivers every emitted token regardless of channel. Grammars using `-> channel(HIDDEN)` for whitespace or comments will trigger syntax errors unless those rules use `-> skip`.
> * **Eager token text copy required:** Passing `true` to `new CommonTokenFactory(true)` copies matched text into each `CommonToken` eagerly because `UnbufferedCharStream.getText(Interval)` cannot serve arbitrary historical ranges once the sliding buffer advances.
