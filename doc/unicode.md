# Lexers and Unicode Text

Since ANTLR 4.7, generated lexers support the full Unicode code-point range (`U+0000` through `U+10FFFF`), including supplementary characters beyond the Basic Multilingual Plane (`> U+FFFF`).

In this fork's bundled Java runtime (`me.sunlan`, **Java 8+**; see [targets.md](targets.md) for separate external targets), `ANTLRInputStream` and `ANTLRFileStream` are **`@Deprecated`** (supporting only BMP 16-bit code units up to `U+FFFF`). Always create input streams through the **`CharStreams`** factory methods, which produce `CodePointCharStream` instances implementing `UnicodeCharStream` (`supportsUnicodeCodePoints() == true`).

---

## Creating Unicode Character Streams (`CharStreams`)

`org.antlr.v4.runtime.CharStreams` provides the following factory methods (defaulting to **UTF-8** for byte-based sources; note that `CharStreams.fromPath` does **not** exist in this fork):

* `CharStreams.fromString(String s[, String sourceName])`
* `CharStreams.fromFileName(String fileName[, Charset charset])`
* `CharStreams.fromFile(File file[, Charset charset])`
* `CharStreams.fromStream(InputStream is[, Charset charset[, String sourceName, long estimatedSize]])`
* `CharStreams.fromChannel(ReadableByteChannel channel, ...)`
* `CharStreams.fromReader(Reader r[, String sourceName])`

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

> **Unicode version in this fork:** `tool/pom.xml` code-generates `UnicodeData.java` (via `UnicodeDataTemplateController` and `unicodedata.st`, with chunked alias initializers `ALIAS_INITIALIZER_CHUNK = 400`) from **ICU4J `58.3` (Unicode 9.0)**, plus UTS #35 `Extended_Pictographic` (alias `EP`), `EmojiRK`, `EmojiNRK`, `EmojiPresentation={EmojiDefault,TextDefault,Text}`, general category short/long aliases, and `In<Block>` block shortcuts. See [lexer-rules.md](lexer-rules.md#lexer-rule-elements) for full details.

---

## Storage Architecture & Fork Fast Paths (`CodePointCharStream`)

`CodePointCharStream` picks the tightest backing representation for each input:

* **Zero-copy BMP `String` fast path (`CodePointStringCharStream`, fork optimization):** `CharStreams.fromString` inspects the `String`—using `fromStringCompact` on JDK 9+ Compact Strings JVMs (where HotSpot C2 inlines `String.codePointCount(0, len)` and folds `isLatin1()` into an O(1) `LATIN1` coder check, achieving a **459.87× median / 454.08× mean** speedup on OpenJDK 25's synthetic LATIN1/ASCII `charStreams_fromString_ascii` JMH benchmark; non-Latin1 UTF-16 BMP strings such as CJK or Cyrillic still execute an O(N) `StringUTF16.codePointCount` scan) or an 8-character strided scan (`fromStringJdk8Scan`) on JDK 8. If no supplementary code points are present, it wraps the `String` directly with **zero `byte[]`/`char[]` copy** and runs straight-line through `CodePointLexerRunner.execString`.
* **Adaptive array backing (`CodePoint{8,16,32}BitCharStream`):** Byte/file/channel inputs use `CodePointBuffer` (`BYTE` for pure Latin-1 `0x00..0xFF`—half the memory of legacy `ANTLRFileStream`—upgrading cleanly to `CHAR` for BMP or `INT` only when supplementary code points `> U+FFFF` occur), executed via `CodePointLexerRunner.execBuffered`.

> **Performance warning:** Do **not** mix deprecated `ANTLRInputStream`/`ANTLRFileStream` streams with `CharStreams` in the same JVM process if lexing throughput matters. Mixing stream implementations turns monomorphic `CodePointCharStream` call sites into bimorphic or megamorphic dispatches and bypasses `CodePointLexerRunner`.

---

## Migrating Legacy Code Point / UTF-16 Index Calculations

Legacy grammars that matched UTF-16 surrogate code units manually must stay on `ANTLRInputStream` until updated to let `CharStreams` decode code points directly.

Because `CodePointCharStream` indexes by **Unicode code points** rather than UTF-16 `char` code units, applications passing `Token.getStartIndex()` / `Token.getStopIndex()` into Java `String` APIs on inputs containing supplementary characters (`> U+FFFF`) should map code-point indices to UTF-16 offsets:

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

> **Caveats for `UnbufferedCharStream`:**
> * `UnbufferedCharStream` stores `char[]` code units and returns `supportsUnicodeCodePoints() == false` (BMP UTF-16 only, no `> U+FFFF` decoding). Passing an `InputStream` constructs an `InputStreamReader` with the platform default charset; pass an explicit `new InputStreamReader(is, StandardCharsets.UTF_8)` for deterministic UTF-8 decoding.
> * Passing `true` to `new CommonTokenFactory(true)` copies matched text into each `CommonToken` eagerly because `UnbufferedCharStream.getText(Interval)` cannot serve arbitrary historical ranges once the sliding buffer advances.
