# Lexers and Unicode Text

Since ANTLR 4.7, generated lexers support the full Unicode code-point range (`U+0000` through `U+10FFFF`), including supplementary characters beyond the Basic Multilingual Plane (`> U+FFFF`).

In this fork's bundled Java runtime (`me.sunlan`, **Java 8+**; see [targets.md](targets.md) for separate external targets), `ANTLRInputStream` and `ANTLRFileStream` are **`@Deprecated`** (supporting only BMP 16-bit code units up to `U+FFFF`). Always create input streams through the **`CharStreams`** factory methods, which produce `CodePointCharStream` instances implementing `UnicodeCharStream` (`supportsUnicodeCodePoints() == true`).

---

## Creating Unicode Character Streams (`CharStreams`)

`org.antlr.v4.runtime.CharStreams` provides the following factory methods (defaulting to **UTF-8** and `CodingErrorAction.REPLACE` for byte-based sources; `CharStreams.fromPath` is available `@since 4.13.2.24`):

* `CharStreams.fromString(String s[, String sourceName])` *(returns `CodePointCharStream`)*
* `CharStreams.fromPath(Path path[, Charset charset])` *(`@since 4.13.2.24`; returns `CharStream`)*
* `CharStreams.fromByteBuffer(ByteBuffer buffer[, Charset charset[, String sourceName]])` *(`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`; returns `CodePointCharStream`; consumes remaining bytes from heap, sliced, read-only, or direct off-heap buffers directly without an `InputStream` wrapper)*
* `CharStreams.fromFileName(String fileName[, Charset charset])` *(returns `CharStream`)*
* `CharStreams.fromFile(File file[, Charset charset])` *(returns `CharStream`)*
* `CharStreams.fromStream(InputStream is[, Charset charset[, long inputSize | String sourceName, long inputSize]])` *(returns `CharStream`; closes `is`; 3-arg `inputSize` overload `@since 4.13.2.24`)*
* `CharStreams.fromChannel(ReadableByteChannel channel, ...)` *(1-/2-arg return `CharStream`, 4-/6-arg return `CodePointCharStream`; closes `channel`)*
* `CharStreams.fromReader(Reader r[, String sourceName])` *(returns `CodePointCharStream`; closes `r`)*

For reactive or chunked UTF-8 pipelines (such as Netty/NIO network frames), `4.13.2.25-SNAPSHOT` also provides **`CodePointBuffer.Builder.appendUtf8(ByteBuffer)`** and **`finishUtf8()`** (`@since 4.13.2.25`, backed by `CodePointUtf8ChunkDecoder`), carrying split multi-byte UTF-8 sequences seamlessly across arbitrary chunk boundaries (including 1-byte chunks), keeping pure-ASCII/Latin-1 inputs in compact `BYTE` storage, and using zero-`wrap` 64-bit SWAR `ByteBuffer` scanning (`ByteBuffer.getLong(int)` on JDK 9+ for heap/direct buffers and on JDK 8 for direct buffers), 64-byte `probeLeadingType` lookahead, and lazy `CodePointBuffer.Builder.directScratch` reuse (`1.47×–1.77×` faster across OpenJDK 8/17/25 [3-JDK geomean `1.64×`, up to `2.52×` on direct ASCII] with `−55.6%` heap-mixed UTF-8 allocation vs. pre-SWAR `4.13.2.25-SNAPSHOT`).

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

> **Unicode version comparison across distributions:** `me.sunlan` generates Unicode **16.0** property tables at ANTLR build time from `icu4j:77.1` (`<scope>provided</scope>`, live-verified for Unicode 16 scripts such as `Garay`, `Gurung_Khema`, `Sunuwar`, and `Todhri`, alongside UTS #35 `Extended_Pictographic` [alias `EP`], `EmojiRK`, `EmojiNRK`, `EmojiPresentation={EmojiDefault,TextDefault,Text}`, general category short/long aliases, and `In<Block>` block shortcuts) without pulling ICU4J onto consumers' tool classpaths. On `4.13.2.25-SNAPSHOT`, `UnicodeDataBinaryGenerator` emits a compact binary `unicodedata.bin` resource decoded lazily via `UnicodeBinaryReader` + `FrontCodedAsciiTable` (`2.51×–5.78×` faster cold lookup and `87.7%` smaller compressed `org/antlr/v4/unicode/*` payload—`664,200 B → 81,657 B` / `79.7 KiB`, `−87.7%`—vs. `4.13.2.24`'s generated `UnicodeData.java`, keeping the full `antlr4` tool JAR at `1,686,911 B` / `1,647.4 KiB` / `1.61 MiB` [`+13.1%` vs. `4.13.2.24`, `705` classes] even after adding virtual filesystem, direct `.g4` frontend, AOT static DFA, incremental CST, AST projection, and `.messages`/ambiguity tooling). By contrast, `org.antlr:4.13.2` generates **Unicode 15.0** property tables from `icu4j:72.1` (and declares it at `<scope>compile</scope>`, adding `13.72 MiB` to its tool classpath), while `com.tunnelvisionlabs:4.9.0` generates **Unicode 9.0** tables from `icu4j:58.2` (`<scope>provided</scope>`). Individual property assignments can differ across Unicode versions (for example, Unicode 11+ emptied `Grapheme_Cluster_Break=E_Base` / `E_Base_GAZ` / `E_Modifier`—populated in `tvl:4.9.0` / Unicode 9.0, empty in both `org.antlr:4.13.2` and `me.sunlan:4.13.2.24`; on `4.13.2.25-SNAPSHOT`, `perf-testsuite`'s `graphemes.g4` benchmark uses the Unicode 11+ `Emoji_Modifier_Base`, `Emoji_Modifier`, and `Extended_Pictographic` properties under `-Werror`). See [antlr4-three-way-comparison.md](antlr4-three-way-comparison.md) and [lexer-rules.md](lexer-rules.md#lexer-rule-elements).

---

## Storage Architecture & Fork Fast Paths (`CodePointCharStream`)

`CodePointCharStream` picks the tightest backing representation for each input:

* **Zero-copy BMP `String` fast path (`CodePointStringCharStream`, fork optimization):** Whereas both `org.antlr:4.13.2` and `com.tunnelvisionlabs:4.9.0` copy input `String`s into newly allocated backing arrays inside `CharStreams.fromString`, `me.sunlan` inspects the `String`—using `fromStringCompact` on JDK 9+ Compact Strings JVMs (where HotSpot C2 inlines `String.codePointCount(0, len)` and folds `isLatin1()` into an O(1) `LATIN1` coder check; non-Latin-1 UTF-16 BMP strings such as CJK or Cyrillic still execute an O(N) `StringUTF16.codePointCount` scan), or (`4.13.2.25-SNAPSHOT`) SIMD Latin-1 `CodePointStringSupport.fromStringJdk8Latin1Fast` / reverse 8-character 2-accumulator `CodePointStringSupport.fromStringJdk8Scan` on JDK 8. When no supplementary code points are present, it wraps the `String` directly with **zero `byte[]`/`char[]` copy** and runs straight-line through `CodePointLexerRunner.execString` and quiescence-gated `FlatLexerTable`. Together with `AsciiSelfLoopSnapshot` and compact 8 B/token 256-slot `TokenList`, `me.sunlan:4.13.2.24` delivers **`1.96×` faster** serial lexing (`90.00 MiB/s`) than `org.antlr:4.13.2` and **`2.32×` faster** than `com.tunnelvisionlabs:4.9.0` with **85.6% lower heap allocation** and `0.0 ms` median per-pass G1GC across the full 17,689-file JDK 8 `src.zip` corpus on OpenJDK 8 (`2.57×` / `118.42 MiB/s` / `−91.9%` alloc with opt-in `setDiscardOffChannelTokens(true)`; freshly measured on `4.13.2.25-SNAPSHOT`, serial lexing reaches **`2.17×`** / `163.82 MiB/s` / `−89.2%` alloc vs. `org.antlr:4.13.2` and **`2.89×`** vs. `tvl:4.9.0`, or **`2.69×`** / `203.50 MiB/s` / `−92.4%` alloc with off-channel discarding—see [antlr4-three-way-comparison.md](antlr4-three-way-comparison.md)).
* **Adaptive array backing (`CodePoint{8,16,32}BitCharStream`), byte/char-chunk flat scanning, and Unicode minterms:** Byte/file/channel/buffer inputs use `CodePointBuffer` (`BYTE` for pure Latin-1 `0x00..0xFF`—half the memory of legacy `ANTLRFileStream`, with `CharStreams.fromFile`/`fromFileName` streaming via `FileInputStream` and `fromPath` via `Files.newInputStream` with adaptive `8 KiB → 128 KiB` ASCII chunk ramping, `CharStreams.fromByteBuffer` + `CodePointBuffer.Builder.appendUtf8` decoding heap/sliced/direct `ByteBuffer` chunks via zero-`wrap` 64-bit SWAR `CodePointUtf8ChunkDecoder` + 64-byte `probeLeadingType` lookahead + lazy `CodePointBuffer.Builder.directScratch` [`1.29×–1.76×` faster and `−61.5%` to `−62.0%` heap allocation vs. `fromStream` across JDK 8/17/25, plus an additional `1.47×–1.77×` speedup and up to `−55.6%` mixed UTF-8 heap allocation vs. pre-SWAR `4.13.2.25-SNAPSHOT`], plus a zero-decode NIO channel ASCII/Latin-1 fast-drain `drainChannelLatin` in `CharStreams.fromChannel` on `4.13.2.25-SNAPSHOT`—upgrading cleanly to `CHAR` for BMP or `INT` only when supplementary code points `> U+FFFF` occur), executed via `CodePointLexerRunner.execBuffered` and (`4.13.2.25-SNAPSHOT`) **`FlatLexerByteScanner` / `FlatLexerByteLineFreeScanner`** (+ `CodePointByteFrontierScanner` frontier batching and JDK 21+-gated `char[2048]`-chunked `FlatLexerCharChunkScanner` / `FlatLexerCharChunkMultilineWalker` for BMP `String` inputs; `1.63×–1.81×` faster 8-bit CRLF lexing with `−43.7%` allocation vs. `4.13.2.24`, plus `1.93×–2.21×` faster UTF-8 JSON byte-stream lexing via dedicated eager/line-free `scanSelfLoopEagerBytes` / `scanSelfLoopLineFreeBytes` + `DESC_CTRL_RANGE` vs. earlier `4.13.2.25-SNAPSHOT`). For non-ASCII code points (`>= 128`), `4.13.2.25-SNAPSHOT` lazily builds **`LexerModeMinterms`**, **`LexerMintermEdgeCache`**, and lock-free **`FlatLexerNonAsciiWalker`** (`NonAsciiSidecar`, `0` overhead on pure-ASCII inputs, also precomputable in opt-in AOT Format v2 `-static-lexer-dfa` for `<= 128` minterms) so large Unicode character classes share flat-table and DFA transitions across equivalence classes.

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

## Streaming & Bounded-Memory Streams (`UnbufferedCharStream`, `UnbufferedTokenStream`, and `SlidingWindowTokenStream`)

Standard ANTLR streams buffer the entire input in memory. For huge or infinite streams where parse-tree retention is unnecessary, choose between two streaming options:

* **Opt-in `SlidingWindowTokenStream` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`, recommended for bounded-memory streaming with channel filtering):** Maintains a 256-slot page ring with O(1) watermark eviction of tokens behind the oldest active `mark()` / cursor position, supports channel filtering (`new SlidingWindowTokenStream(lexer[, channel[, discardOffChannelTokens]])`, where `discardOffChannelTokens` defaults to `true`), and accepts an optional hard lookahead cap via `setMaxBufferedTokens(int)` / `getMaxBufferedTokens()` (failing fast with `ParseCancellationException` if an active `mark()` or unbounded lookahead would exceed the configured cap). Pairing it with `CodePointCharStream` preserves full Unicode code-point support and bounds token-stream memory (while the full character buffer remains in `CodePointCharStream`; true `O(W)` total heap on 100 MiB+ or infinite inputs requires `UnbufferedCharStream` + `parser.setBuildParseTree(false)` + `new CommonTokenFactory(true)`). Note that `SlidingWindowTokenStream` cannot be used with `Parser.parseTwoStage(...)` because evicted tokens cannot be rewound.
* **`UnbufferedCharStream` and `UnbufferedTokenStream`:** Use together with `new CommonTokenFactory(true)` and `parser.setBuildParseTree(false)` (note that `UnbufferedTokenStream` is **not** generic; on `4.13.2.25-SNAPSHOT` it nulls consumed trailing slots via `clearSlots` to prevent GC pinning and shrinks oversized buffers above `SHRINK_THRESHOLD = 4096`):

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
> * **`UnbufferedCharStream` is BMP-only and rejected on SMP grammars:** It stores `char[]` code units and returns `supportsUnicodeCodePoints() == false`. Passing it to any generated lexer whose grammar contains supplementary Unicode transitions (`> U+FFFF`, `\p{Letter}`, `\p{Emoji}`, `\P{...}`) immediately throws `UnsupportedOperationException` in `Lexer.validateInputStream(...)`. Also, the 1- and 2-argument `InputStream` constructors wrap input in an `InputStreamReader` using the platform default charset—pass `new UnbufferedCharStream(is, bufferSize, StandardCharsets.UTF_8)` (`@since 4.13.2.25`, `4.13.2.25-SNAPSHOT`) or an explicit `new InputStreamReader(is, StandardCharsets.UTF_8)` for deterministic UTF-8 decoding.
> * **`UnbufferedTokenStream` does NOT filter hidden/off-channel tokens:** Unlike `CommonTokenStream` and `SlidingWindowTokenStream`, `UnbufferedTokenStream` delivers every emitted token regardless of channel. Grammars using `-> channel(HIDDEN)` for whitespace or comments will trigger syntax errors unless those rules use `-> skip`.
> * **Eager token text copy required:** Passing `true` to `new CommonTokenFactory(true)` copies matched text into each `CommonToken` eagerly because `UnbufferedCharStream.getText(Interval)` cannot serve arbitrary historical ranges once the sliding buffer advances.
