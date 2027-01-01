# Parsing Binary Files

Parsing binary files with ANTLR 4 works the same way as parsing text files, except each input "character" is an unsigned byte (`0x00..0xFF`, mapped to Unicode code points `U+0000..U+00FF`). Lexers operate over `int` code points (`0x0000..0x10FFFF`), so raw byte sequences work naturally once fed through an 8-bit stream.

For example, to match a 2-byte marker `0xCA 0xFE` separating 4-byte IPv4 addresses:

```antlr
grammar IP;

file   : ip+ (MARKER ip)* ;
ip     : BYTE BYTE BYTE BYTE ;

MARKER : '\u00CA' '\u00FE' ;
BYTE   : '\u0000'..'\u00FF' ;
```

All byte literals in a binary grammar must stay within `\u0000..\u00FF` (a 16-bit literal like `'\uCAFE'` will never match a single-byte stream). Printable ASCII bytes such as `'$'` or `'.'` can still be written as ordinary single-quoted literals when they occur in the binary format.

---

## Reading Binary Streams in Java

First, write a sample binary file `/tmp/ips`:

```java
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public class WriteBinaryFile {
    public static final byte[] bytes = {
        (byte) 172, 0, 0, 1, (byte) 0xCA, (byte) 0xFE,
        (byte) 10, 10, 10, 1, (byte) 0xCA, (byte) 0xFE,
        (byte) 10, 10, 10, 99
    };

    public static void main(String[] args) throws IOException {
        Files.write(new File("/tmp/ips").toPath(), bytes);
    }
}
```

### Option 1: From a File (`StandardCharsets.ISO_8859_1`)

`ISO-8859-1` maps every byte `0x00..0xFF` 1:1 to code points `U+0000..U+00FF`, which `CharStreams` stores compactly in an 8-bit `byte[]`-backed `CodePoint8BitCharStream` (on `4.13.2.25-SNAPSHOT`, `CharStreams.fromFile` / `fromFileName` stream via `FileInputStream` straight into `readIso88591Stream` with zero charset-decoder allocation):

```java
CharStream bytesAsChar = CharStreams.fromFileName("/tmp/ips", StandardCharsets.ISO_8859_1);
IPLexer lexer = new IPLexer(bytesAsChar);
CommonTokenStream tokens = new CommonTokenStream(lexer);
IPParser parser = new IPParser(tokens);
ParseTree tree = parser.file();
ParseTreeWalker.DEFAULT.walk(new MyIPListener(), tree);
```

### Option 2: Zero-Decode In-Memory `byte[]` (`CodePointBuffer.withBytes`)

If you already hold a `byte[]` in memory, wrap it directly in a `CodePoint8BitCharStream` without charset decoding (requires a heap-backed, writable, zero-offset `ByteBuffer` at `position() == 0`, such as `ByteBuffer.wrap(byte[])`):

```java
CharStream bytesAsChar = CodePointCharStream.fromBuffer(
    CodePointBuffer.withBytes(ByteBuffer.wrap(WriteBinaryFile.bytes)));
```

### Option 3: Heap, Sliced, Read-Only, or Direct Off-Heap `ByteBuffer` (`CharStreams.fromByteBuffer`, `@since 4.13.2.25`)

On `4.13.2.25-SNAPSHOT`, `CharStreams.fromByteBuffer(ByteBuffer, StandardCharsets.ISO_8859_1[, sourceName])` ingests remaining bytes from any heap, sliced, read-only, or direct off-heap `ByteBuffer` directly into a `CodePoint8BitCharStream` without creating an `InputStream` or `CharsetDecoder`:

```java
CharStream bytesAsChar = CharStreams.fromByteBuffer(directOrSlicedBuf, StandardCharsets.ISO_8859_1);
```

All three options execute on this fork's fast `CodePointLexerRunner.execBuffered` loop and—on `4.13.2.25-SNAPSHOT` once the lexer DFA stabilizes—promote automatically to the byte-level `FlatLexerByteScanner` / `FlatLexerByteLineFreeScanner` (with fused `CodePointByteFrontierScanner` frontier batching, eager/line-free `scanSelfLoopEagerBytes` / `scanSelfLoopLineFreeBytes`, vectorized-scalar `DESC_CTRL_RANGE` exclusion scanning, `O(n)` ASCII CRLF multiline scanning in `FlatLexerLineBreakWalker`, and lazy non-ASCII fast paths).

### Extracting Unsigned Octets in a Listener

```java
class MyIPListener extends IPBaseListener {
    @Override
    public void exitIp(IPParser.IpContext ctx) {
        List<? extends TerminalNode> octets = ctx.BYTE();
        int[] ip = new int[octets.size()];
        for (int i = 0; i < octets.size(); i++) {
            Token tok = octets.get(i).getSymbol();
            ip[i] = tok.getTokenIndex() >= 0 ? (tok.getText().charAt(0) & 0xFF) : -1;
        }
        System.out.println(Arrays.toString(ip));
    }
}
```

Output:

```text
[172, 0, 0, 1]
[10, 10, 10, 1]
[10, 10, 10, 99]
```

---

## Custom Formatted Binary Stream (Non-Deprecated)

Because `ANTLRFileStream` is `@Deprecated` and `CodePointCharStream`'s constructors are package-private (with `final getText(Interval)`), customize token text formatting by wrapping a `CodePointCharStream` in a delegating `UnicodeCharStream`:

```java
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.UnicodeCharStream;
import org.antlr.v4.runtime.misc.Interval;

class HexFormattingBinaryStream implements UnicodeCharStream {
    private final CharStream delegate;

    HexFormattingBinaryStream(CharStream delegate) {
        this.delegate = delegate;
    }

    HexFormattingBinaryStream(String fileName) throws IOException {
        this(CharStreams.fromFileName(fileName, StandardCharsets.ISO_8859_1));
    }

    @Override
    public String getText(Interval interval) {
        String raw = delegate.getText(interval);
        StringBuilder buf = new StringBuilder(raw.length() * 8);
        for (int i = 0; i < raw.length(); i++) {
            int v = raw.charAt(i) & 0xFF;
            buf.append(v).append("(0x").append(Integer.toHexString(v).toUpperCase()).append(')');
        }
        return buf.toString();
    }

    @Override public void consume() { delegate.consume(); }
    @Override public int LA(int i) { return delegate.LA(i); }
    @Override public int mark() { return delegate.mark(); }
    @Override public void release(int marker) { delegate.release(marker); }
    @Override public int index() { return delegate.index(); }
    @Override public void seek(int index) { delegate.seek(index); }
    @Override public int size() { return delegate.size(); }
    @Override public String getSourceName() { return delegate.getSourceName(); }
    @Override public boolean supportsUnicodeCodePoints() {
        return delegate instanceof UnicodeCharStream
            && ((UnicodeCharStream) delegate).supportsUnicodeCodePoints();
    }
}
```

*(Note: wrapping a `CodePointCharStream` in a custom stream trades `CodePointLexerRunner`'s fast path and direct packed `TokenList` emission for custom diagnostic formatting—great for debugging and small files; for maximum throughput, use `CodePointCharStream` directly and format bytes in your listener/error listener.)*

With `HexFormattingBinaryStream`, printing `ctx.BYTE()` yields:

```text
[172(0xAC), 0(0x0), 0(0x0), 1(0x1)]
[10(0xA), 10(0xA), 10(0xA), 1(0x1)]
[10(0xA), 10(0xA), 10(0xA), 99(0x63)]
```

---

## Error Handling in Binary Streams

Error recovery works identically to text parsing. Suppose the first IPv4 address is missing a byte before the `0xCA 0xFE` marker:

```java
public static final byte[] truncatedBytes = {
    (byte) 172, 0, 1, (byte) 0xCA, (byte) 0xFE, // only 3 octets before MARKER
    (byte) 10, 10, 10, 1, (byte) 0xCA, (byte) 0xFE,
    (byte) 10, 10, 10, 99
};
```

At byte index 3, the parser expects the fourth `BYTE` of `ip`, sees `MARKER` (which is valid immediately after `ip`), reports the missing `BYTE`, inserts a synthetic `<missing BYTE>` token, and recovers cleanly for the remaining two addresses:

* With standard `ISO-8859-1` `CodePointCharStream`:
  ```text
  line 1:3 missing BYTE at 'Êþ'
  [172, 0, 1, -1]
  [10, 10, 10, 1]
  [10, 10, 10, 99]
  ```
* With `HexFormattingBinaryStream` (`System.out.println(ctx.BYTE())`):
  ```text
  line 1:3 missing BYTE at '202(0xCA)254(0xFE)'
  [172(0xAC), 0(0x0), 1(0x1), <missing BYTE>]
  [10(0xA), 10(0xA), 10(0xA), 1(0x1)]
  [10(0xA), 10(0xA), 10(0xA), 99(0x63)]
  ```

*(Tip: Because bytes `0x0A` (`\n`) and—in this fork—standalone `0x0D` (`\r`) increment the lexer's line counter and reset `charPositionInLine` to `0`, use `token.getStartIndex()` in custom binary error listeners to report exact 0-based byte offsets.)*
