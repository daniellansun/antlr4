/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

/** This class represents the primary interface for creating {@link CharStream}s
 *  from a variety of sources as of 4.7.  The motivation was to support
 *  Unicode code points > U+FFFF.  {@link ANTLRInputStream} and
 *  {@link ANTLRFileStream} are now deprecated in favor of the streams created
 *  by this interface.
 *
 *  DEPRECATED: {@code new ANTLRFileStream("myinputfile")}
 *  NEW:        {@code CharStreams.fromFileName("myinputfile")}
 *
 *  WARNING: If you use both the deprecated and the new streams, you will see
 *  a nontrivial performance degradation. This speed hit is because the
 *  {@link Lexer}'s internal code goes from a monomorphic to megamorphic
 *  dynamic dispatch to get characters from the input stream. Java's
 *  on-the-fly compiler (JIT) is unable to perform the same optimizations
 *  so stick with either the old or the new streams, if performance is
 *  a primary concern. See the extreme debugging and spelunking
 *  needed to identify this issue in our timing rig:
 *
 *      https://github.com/antlr/antlr4/pull/1781
 *
 *  The ANTLR character streams still buffer all the input when you create
 *  the stream, as they have done for ~20 years. If you need unbuffered
 *  access, please note that it becomes challenging to create
 *  parse trees. The parse tree has to point to tokens which will either
 *  point into a stale location in an unbuffered stream or you have to copy
 *  the characters out of the buffer into the token. That defeats the purpose
 *  of unbuffered input. Per the ANTLR book, unbuffered streams are primarily
 *  useful for processing infinite streams *during the parse.*
 *
 *  The new streams also use 8-bit buffers when possible so this new
 *  interface supports character streams that use half as much memory
 *  as the old {@link ANTLRFileStream}, which assumed 16-bit characters.
 *
 *  A big shout out to Ben Hamilton (github bhamiltoncx) for his superhuman
 *  efforts across all targets to get true Unicode 3.1 support for U+10FFFF.
 *
 *  @since 4.7
 */
public enum CharStreams {
	;

	private static final int DEFAULT_BUFFER_SIZE = 4096;
	private static final int ASCII_READ_CHUNK_SIZE = 8192;
	private static final int MAX_UNTRUSTED_INITIAL_ALLOC = 1 << 20;
	private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;
	private static final byte[] EMPTY_BYTES = new byte[0];

	/**
	 * Creates a {@link CharStream} given a {@link Path} to a UTF-8 encoded file.
	 *
	 * @param path the path to read
	 * @return a {@link CharStream} containing the decoded file contents
	 * @throws IOException if an I/O error occurs reading {@code path}
	 * @since 4.13.2.24
	 */
	public static CharStream fromPath(Path path) throws IOException {
		return fromPath(path, StandardCharsets.UTF_8);
	}

	/**
	 * Creates a {@link CharStream} given a {@link Path} and the {@link Charset}
	 * of the bytes contained in the file (works across default and non-default
	 * NIO {@link java.nio.file.FileSystem}s such as {@code ZipFileSystem}).
	 *
	 * @param path the path to read
	 * @param charset the charset used to decode the file bytes
	 * @return a {@link CharStream} containing the decoded file contents
	 * @throws IOException if an I/O error occurs reading {@code path}
	 * @since 4.13.2.24
	 */
	public static CharStream fromPath(Path path, Charset charset) throws IOException {
		long size = Files.size(path);
		return fromStreamInternal(Files.newInputStream(path), charset, path.toString(), size, true);
	}

	/**
	 * Creates a {@link CharStream} given a path to a UTF-8
	 * encoded file on disk.
	 *
	 * Reads the entire contents of the file into the result before returning.
	 *
	 * @param file UTF-8 file to read
	 * @return a stream of the decoded file
	 * @throws IOException if an I/O error occurs reading {@code file}
	 */
	public static CharStream fromFile(File file) throws IOException {
		return fromFile(file, StandardCharsets.UTF_8);
	}

	/**
	 * Creates a {@link CharStream} given a path to a file on disk and the
	 * charset of the bytes contained in the file.
	 *
	 * Reads the entire contents of the file into the result before returning.
	 *
	 * @param file file to read
	 * @param charset charset used to decode the file bytes
	 * @return a stream of the decoded file
	 * @throws IOException if an I/O error occurs reading {@code file}
	 * @throws NullPointerException when {@code charset} is {@code null}
	 */
	public static CharStream fromFile(File file, Charset charset) throws IOException {
		long size = file.length();
		return fromStreamInternal(new FileInputStream(file), charset, file.toString(), size, true);
	}

	/**
	 * Creates a {@link CharStream} given a string containing a
	 * path to a UTF-8 file on disk.
	 *
	 * Reads the entire contents of the file into the result before returning.
	 *
	 * @param fileName path of a UTF-8 file
	 * @return a stream of the decoded file
	 * @throws IOException if an I/O error occurs reading {@code fileName}
	 */
	public static CharStream fromFileName(String fileName) throws IOException {
		return fromFileName(fileName, StandardCharsets.UTF_8);
	}

	/**
	 * Creates a {@link CharStream} given a string containing a
	 * path to a file on disk and the charset of the bytes
	 * contained in the file.
	 *
	 * Reads the entire contents of the file into the result before returning.
	 *
	 * @param fileName path of the file
	 * @param charset charset used to decode the file bytes
	 * @return a stream of the decoded file
	 * @throws IOException if an I/O error occurs reading {@code fileName}
	 * @throws NullPointerException when {@code charset} is {@code null}
	 */
	public static CharStream fromFileName(String fileName, Charset charset) throws IOException {
		return fromFile(new File(fileName), charset);
	}


	/**
	 * Creates a {@link CharStream} given an opened {@link InputStream}
	 * containing UTF-8 bytes.
	 *
	 * Reads the entire contents of the {@code InputStream} into
	 * the result before returning, then closes the {@code InputStream}.
	 *
	 * @param is UTF-8 stream to read and close
	 * @return a stream of the decoded bytes
	 * @throws IOException if an I/O error occurs reading {@code is}
	 */
	public static CharStream fromStream(InputStream is) throws IOException {
		return fromStream(is, StandardCharsets.UTF_8);
	}

	/**
	 * Creates a {@link CharStream} given an opened {@link InputStream} and the
	 * charset of the bytes contained in the stream.
	 *
	 * Reads the entire contents of the {@code InputStream} into
	 * the result before returning, then closes the {@code InputStream}.
	 *
	 * @param is stream to read and close
	 * @param charset charset used to decode the bytes
	 * @return a stream of the decoded bytes
	 * @throws IOException if an I/O error occurs reading {@code is}
	 * @throws NullPointerException when {@code charset} is {@code null}
	 */
	public static CharStream fromStream(InputStream is, Charset charset) throws IOException {
		return fromStream(is, charset, IntStream.UNKNOWN_SOURCE_NAME, -1);
	}

	/**
	 * Creates a {@link CharStream} given an opened {@link InputStream},
	 * {@link Charset}, and expected input size hint (in bytes, or {@code -1} if
	 * unknown), using {@link IntStream#UNKNOWN_SOURCE_NAME} as source name.
	 *
	 * @param is the input stream to read and close
	 * @param charset the charset used to decode the bytes
	 * @param inputSize expected byte count hint, or {@code -1} if unknown
	 * @return a {@link CharStream} containing the decoded contents
	 * @throws IOException if an I/O error occurs reading {@code is}
	 * @since 4.13.2.24
	 */
	public static CharStream fromStream(InputStream is, Charset charset, long inputSize) throws IOException {
		return fromStream(is, charset, IntStream.UNKNOWN_SOURCE_NAME, inputSize);
	}

	/**
	 * Reads {@code is} to completion, closes it, and names the result {@code sourceName}.
	 * {@code inputSize} is a byte-count hint, or {@code -1} when the length is unknown.
	 *
	 * @param is stream to read and close
	 * @param charset charset used to decode the bytes
	 * @param sourceName name stored on the resulting stream
	 * @param inputSize expected byte count, or {@code -1} when unknown
	 * @return a stream of the decoded bytes
	 * @throws IOException if an I/O error occurs reading {@code is}, or {@code inputSize} exceeds the largest Java array
	 * @throws NullPointerException when {@code charset} is {@code null}
	 * @throws IllegalArgumentException when {@code inputSize} is less than {@code -1}
	 */
	public static CharStream fromStream(InputStream is, Charset charset, String sourceName, long inputSize) throws IOException {
		return fromStreamInternal(is, charset, sourceName, inputSize, false);
	}

	private static CodePointCharStream fromStreamInternal(
		InputStream is,
		Charset charset,
		String sourceName,
		long inputSize,
		boolean trustedSize) throws IOException
	{
		try {
			Objects.requireNonNull(charset, "charset");
			long effectiveSize = inputSize;
			boolean trusted = trustedSize;
			if (effectiveSize == -1 && is instanceof FileInputStream) {
				try {
					FileChannel fc = ((FileInputStream) is).getChannel();
					long rem = fc.size() - fc.position();
					if (rem >= 0L) {
						effectiveSize = rem;
						trusted = true;
					}
				}
				catch (IOException ignored) {
					// Non-seekable stream (pipe/socket/tty): keep unknown size.
				}
			}
			int initialSize = resolveInitialSize(effectiveSize, DEFAULT_BUFFER_SIZE);
			if (!trusted && initialSize > MAX_UNTRUSTED_INITIAL_ALLOC) {
				initialSize = MAX_UNTRUSTED_INITIAL_ALLOC;
			}
			CodePointBuffer codePointBuffer;
			if (charset.equals(StandardCharsets.ISO_8859_1)) {
				codePointBuffer = readIso88591Stream(is, initialSize);
			}
			else if (charset.equals(StandardCharsets.UTF_8) || charset.equals(StandardCharsets.US_ASCII)) {
				codePointBuffer = readAsciiFastStream(is, charset, initialSize);
			}
			else {
				codePointBuffer = decodeRemainingStream(
					is, charset, new byte[DEFAULT_BUFFER_SIZE], 0, CodePointBuffer.builder(initialSize));
			}
			return CodePointCharStream.fromBuffer(codePointBuffer, sourceName);
		}
		finally {
			is.close();
		}
	}

	private static CodePointBuffer readIso88591Stream(InputStream is, int initialSize) throws IOException {
		byte[] buf = initialSize == 0 ? EMPTY_BYTES : new byte[initialSize];
		int pos = 0;
		while (true) {
			if (pos == buf.length) {
				int nextByte = is.read();
				if (nextByte == -1) {
					break;
				}
				buf = growByteBuffer(buf, pos + 1);
				buf[pos++] = (byte) nextByte;
				continue;
			}
			int n = is.read(buf, pos, buf.length - pos);
			if (n == -1) {
				break;
			}
			pos += n;
		}
		return CodePointBuffer.withBytes(ByteBuffer.wrap(buf, 0, pos));
	}

	private static CodePointBuffer readAsciiFastStream(InputStream is, Charset charset, int initialSize) throws IOException {
		byte[] buf = initialSize == 0 ? EMPTY_BYTES : new byte[initialSize];
		int pos = 0;
		int chunkLimit = ASCII_READ_CHUNK_SIZE;
		while (true) {
			if (pos == buf.length) {
				int nextByte = is.read();
				if (nextByte == -1) {
					return CodePointBuffer.withBytes(ByteBuffer.wrap(buf, 0, pos));
				}
				if ((nextByte & 0x80) != 0) {
					byte[] inBytes = new byte[DEFAULT_BUFFER_SIZE];
					inBytes[0] = (byte) nextByte;
					return decodeRemainingStream(
						is, charset, inBytes, 1, CodePointBuffer.Builder.fromAsciiPrefix(buf, pos));
				}
				buf = growByteBuffer(buf, pos + 1);
				buf[pos++] = (byte) nextByte;
				continue;
			}
			int maxChunk = Math.min(buf.length - pos, chunkLimit);
			int n = is.read(buf, pos, maxChunk);
			if (n == -1) {
				return CodePointBuffer.withBytes(ByteBuffer.wrap(buf, 0, pos));
			}
			if (n == 0) {
				continue;
			}
			int nonAsciiIdx = findFirstNonAscii(buf, pos, pos + n);
			if (nonAsciiIdx >= 0) {
				int tailLen = (pos + n) - nonAsciiIdx;
				byte[] inBytes = new byte[Math.max(DEFAULT_BUFFER_SIZE, tailLen)];
				System.arraycopy(buf, nonAsciiIdx, inBytes, 0, tailLen);
				return decodeRemainingStream(
					is, charset, inBytes, tailLen, CodePointBuffer.Builder.fromAsciiPrefix(buf, nonAsciiIdx));
			}
			pos += n;
			if (n >= chunkLimit && chunkLimit < 131072) {
				chunkLimit <<= 1;
			}
		}
	}

	private static int findFirstNonAscii(byte[] buf, int from, int to) {
		int i = from;
		int limit8 = to - 7;
		while (i < limit8) {
			int or = (buf[i] | buf[i + 1] | buf[i + 2] | buf[i + 3])
				| (buf[i + 4] | buf[i + 5] | buf[i + 6] | buf[i + 7]);
			if (or < 0) {
				break;
			}
			i += 8;
		}
		while (i < to) {
			if (buf[i] < 0) {
				return i;
			}
			i++;
		}
		return -1;
	}

	private static CodePointBuffer decodeRemainingStream(
		InputStream is,
		Charset charset,
		byte[] inBytes,
		int initialLen,
		CodePointBuffer.Builder builder) throws IOException
	{
		CharsetDecoder decoder = charset
			.newDecoder()
			.onMalformedInput(CodingErrorAction.REPLACE)
			.onUnmappableCharacter(CodingErrorAction.REPLACE);
		ByteBuffer inBuf = ByteBuffer.wrap(inBytes);
		inBuf.position(initialLen);
		char[] outChars = new char[DEFAULT_BUFFER_SIZE];
		CharBuffer outBuf = CharBuffer.wrap(outChars);

		boolean endOfInput = false;
		while (!endOfInput) {
			if (inBuf.position() == 0 || inBuf.hasRemaining()) {
				int n = is.read(inBytes, inBuf.position(), inBuf.remaining());
				if (n == -1) {
					endOfInput = true;
				}
				else if (n > 0) {
					inBuf.position(inBuf.position() + n);
				}
			}
			inBuf.flip();
			CoderResult result;
			do {
				result = decoder.decode(inBuf, outBuf, endOfInput);
				outBuf.flip();
				builder.appendChunk(outChars, 0, outBuf.remaining());
				outBuf.clear();
			} while (result.isOverflow());
			inBuf.compact();
			if (!endOfInput && !inBuf.hasRemaining()) {
				// Defensive growth if an incomplete multi-byte sequence somehow filled inBytes.
				int oldPos = inBuf.position();
				inBytes = growByteBuffer(inBytes, oldPos + DEFAULT_BUFFER_SIZE);
				inBuf = ByteBuffer.wrap(inBytes);
				inBuf.position(oldPos);
			}
		}

		CoderResult flushResult;
		do {
			flushResult = decoder.flush(outBuf);
			outBuf.flip();
			builder.appendChunk(outChars, 0, outBuf.remaining());
			outBuf.clear();
		} while (flushResult.isOverflow());

		return builder.build();
	}

	private static byte[] growByteBuffer(byte[] buf, int minCapacity) {
		int nextCap = CodePointBuffer.Builder.computeNewCapacity(buf.length, buf.length, minCapacity - buf.length);
		return Arrays.copyOf(buf, nextCap);
	}

	/**
	 * Creates a {@link CharStream} given an opened {@link ReadableByteChannel}
	 * containing UTF-8 bytes.
	 *
	 * Reads the entire contents of the {@code channel} into
	 * the result before returning, then closes the {@code channel}.
	 *
	 * @param channel UTF-8 channel to read and close
	 * @return a stream of the decoded bytes
	 * @throws IOException if an I/O error occurs reading {@code channel}
	 */
	public static CharStream fromChannel(ReadableByteChannel channel) throws IOException {
		return fromChannel(channel, StandardCharsets.UTF_8);
	}

	/**
	 * Creates a {@link CharStream} given an opened {@link ReadableByteChannel} and the
	 * charset of the bytes contained in the channel.
	 *
	 * Reads the entire contents of the {@code channel} into
	 * the result before returning, then closes the {@code channel}.
	 *
	 * @param channel channel to read and close
	 * @param charset charset used to decode the bytes
	 * @return a stream of the decoded bytes
	 * @throws IOException if an I/O error occurs reading {@code channel}
	 * @throws NullPointerException when {@code charset} is {@code null}
	 */
	public static CharStream fromChannel(ReadableByteChannel channel, Charset charset) throws IOException {
		return fromChannel(
			channel,
			charset,
			DEFAULT_BUFFER_SIZE,
			CodingErrorAction.REPLACE,
			IntStream.UNKNOWN_SOURCE_NAME,
			-1);
	}

	/**
	 * Creates a {@link CharStream} given a {@link Reader}. Closes
	 * the reader before returning.
	 *
	 * @param r reader to read and close
	 * @return a stream of the characters read
	 * @throws IOException if an I/O error occurs reading {@code r}
	 */
	public static CodePointCharStream fromReader(Reader r) throws IOException {
		return fromReader(r, IntStream.UNKNOWN_SOURCE_NAME);
	}

	/**
	 * Creates a {@link CharStream} given a {@link Reader} and its
	 * source name. Closes the reader before returning.
	 *
	 * @param r reader to read and close
	 * @param sourceName name stored on the resulting stream
	 * @return a stream of the characters read
	 * @throws IOException if an I/O error occurs reading {@code r}
	 */
	public static CodePointCharStream fromReader(Reader r, String sourceName) throws IOException {
		try {
			CodePointBuffer.Builder codePointBufferBuilder = CodePointBuffer.builder(DEFAULT_BUFFER_SIZE);
			char[] buf = new char[DEFAULT_BUFFER_SIZE];
			int n;
			while ((n = r.read(buf, 0, buf.length)) != -1) {
				if (n > 0) {
					codePointBufferBuilder.appendChunk(buf, 0, n);
				}
			}
			return CodePointCharStream.fromBuffer(codePointBufferBuilder.build(), sourceName);
		}
		finally {
			r.close();
		}
	}

	/**
	 * Creates a {@link CharStream} given a {@link String}.
	 *
	 * @param s source text
	 * @return a stream of {@code s} named {@link IntStream#UNKNOWN_SOURCE_NAME}
	 */
	public static CodePointCharStream fromString(String s) {
		return CodePointCharStream.fromString(s, IntStream.UNKNOWN_SOURCE_NAME);
	}

	/**
	 * Creates a {@link CharStream} given a {@link String} and the {@code sourceName}
	 * from which it came.
	 *
	 * <p>UTF-16 code units are converted directly into compact byte / char / int
	 * storage via {@code CodePointCharStream} without allocating intermediate
	 * {@link CodePointBuffer} or {@link CharBuffer} wrappers.</p>
	 *
	 * @param s source text
	 * @param sourceName name stored on the resulting stream
	 * @return a stream of {@code s}
	 */
	public static CodePointCharStream fromString(String s, String sourceName) {
		return CodePointCharStream.fromString(s, sourceName);
	}

	/**
	 * Creates a {@link CodePointCharStream} from the remaining UTF-8 bytes of
	 * {@code buffer}, advancing {@code buffer.position()} to
	 * {@code buffer.limit()}.
	 *
	 * <p>Supports heap, sliced, read-only, and direct off-heap
	 * {@link ByteBuffer} instances. Input bytes are always copied into owned
	 * stream storage so subsequent reuse or mutation of {@code buffer} by a
	 * caller or reactive I/O pool can never corrupt the returned stream.</p>
	 *
	 * @param buffer non-null UTF-8 byte buffer to consume
	 * @return a stream named {@link IntStream#UNKNOWN_SOURCE_NAME}
	 * @throws NullPointerException if {@code buffer} is {@code null}
	 * @since 4.13.2.25
	 */
	public static CodePointCharStream fromByteBuffer(ByteBuffer buffer) {
		return fromByteBuffer(buffer, StandardCharsets.UTF_8, IntStream.UNKNOWN_SOURCE_NAME);
	}

	/**
	 * Creates a {@link CodePointCharStream} from the remaining bytes of
	 * {@code buffer} decoded with {@code charset}, advancing
	 * {@code buffer.position()} to {@code buffer.limit()}.
	 *
	 * @param buffer non-null byte buffer to consume
	 * @param charset non-null charset used to decode the bytes
	 * @return a stream named {@link IntStream#UNKNOWN_SOURCE_NAME}
	 * @throws NullPointerException if {@code buffer} or {@code charset} is {@code null}
	 * @since 4.13.2.25
	 */
	public static CodePointCharStream fromByteBuffer(ByteBuffer buffer, Charset charset) {
		return fromByteBuffer(buffer, charset, IntStream.UNKNOWN_SOURCE_NAME);
	}

	/**
	 * Creates a {@link CodePointCharStream} from the remaining bytes of
	 * {@code buffer} decoded with {@code charset} and tagged with
	 * {@code sourceName}, advancing {@code buffer.position()} to
	 * {@code buffer.limit()}.
	 *
	 * <p>Supports heap, sliced, read-only, and direct off-heap
	 * {@link ByteBuffer} instances. Malformed or unmappable byte sequences are
	 * replaced with the charset's replacement character (matching
	 * {@link #fromStream(InputStream, Charset)}). Input bytes are always copied
	 * into owned storage and never alias {@code buffer}'s backing array.</p>
	 *
	 * @param buffer non-null byte buffer to consume
	 * @param charset non-null charset used to decode the bytes
	 * @param sourceName name stored on the resulting stream
	 * @return a stream of the decoded characters
	 * @throws NullPointerException if {@code buffer} or {@code charset} is {@code null}
	 * @since 4.13.2.25
	 */
	public static CodePointCharStream fromByteBuffer(ByteBuffer buffer, Charset charset, String sourceName) {
		Objects.requireNonNull(buffer, "buffer");
		Objects.requireNonNull(charset, "charset");
		int remaining = buffer.remaining();
		if (remaining == 0) {
			return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(EMPTY_BYTES)), sourceName);
		}
		if (charset.equals(StandardCharsets.ISO_8859_1)) {
			byte[] copy = new byte[remaining];
			buffer.get(copy);
			return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(copy)), sourceName);
		}
		if (charset.equals(StandardCharsets.UTF_8)) {
			if (buffer.hasArray()) {
				byte[] arr = buffer.array();
				int off = buffer.arrayOffset() + buffer.position();
				if (findFirstNonAscii(arr, off, off + remaining) < 0) {
					byte[] copy = new byte[remaining];
					System.arraycopy(arr, off, copy, 0, remaining);
					buffer.position(buffer.limit());
					return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(copy)), sourceName);
				}
			}
			CodePointBuffer.Builder builder = CodePointBuffer.builder(Math.min(remaining, MAX_UNTRUSTED_INITIAL_ALLOC));
			builder.appendUtf8(buffer);
			return CodePointCharStream.fromBuffer(builder.build(), sourceName);
		}
		if (charset.equals(StandardCharsets.US_ASCII) && buffer.hasArray()) {
			byte[] arr = buffer.array();
			int off = buffer.arrayOffset() + buffer.position();
			if (findFirstNonAscii(arr, off, off + remaining) < 0) {
				byte[] copy = new byte[remaining];
				System.arraycopy(arr, off, copy, 0, remaining);
				buffer.position(buffer.limit());
				return CodePointCharStream.fromBuffer(CodePointBuffer.withBytes(ByteBuffer.wrap(copy)), sourceName);
			}
		}
		return CodePointCharStream.fromBuffer(decodeByteBufferWithCharset(buffer, charset, remaining), sourceName);
	}

	private static CodePointBuffer decodeByteBufferWithCharset(ByteBuffer buffer, Charset charset, int remaining) {
		CharsetDecoder decoder = charset
			.newDecoder()
			.onMalformedInput(CodingErrorAction.REPLACE)
			.onUnmappableCharacter(CodingErrorAction.REPLACE);
		CodePointBuffer.Builder builder = CodePointBuffer.builder(Math.min(remaining, MAX_UNTRUSTED_INITIAL_ALLOC));
		char[] outChars = new char[Math.min(Math.max(remaining, 16), DEFAULT_BUFFER_SIZE)];
		CharBuffer outBuf = CharBuffer.wrap(outChars);
		CoderResult result;
		do {
			result = decoder.decode(buffer, outBuf, true);
			outBuf.flip();
			builder.appendChunk(outChars, 0, outBuf.remaining());
			outBuf.clear();
		} while (result.isOverflow());
		CoderResult flushResult;
		do {
			flushResult = decoder.flush(outBuf);
			outBuf.flip();
			builder.appendChunk(outChars, 0, outBuf.remaining());
			outBuf.clear();
		} while (flushResult.isOverflow());
		return builder.build();
	}

	/**
	 * Creates a {@link CharStream} given an opened {@link ReadableByteChannel}
	 * containing UTF-8 bytes.
	 *
	 * Reads the entire contents of the {@code channel} into
	 * the result before returning, then closes the {@code channel}.
	 *
	 * @param channel UTF-8 channel to read and close
	 * @param bufferSize decode buffer length in bytes; must be at least {@code 0}
	 * @param decodingErrorAction action for malformed input and unmappable characters
	 * @param sourceName name stored on the resulting stream
	 * @return a stream of the decoded bytes
	 * @throws IOException if an I/O error occurs reading {@code channel}
	 * @throws IllegalArgumentException when {@code bufferSize} is negative or {@code decodingErrorAction} is {@code null}
	 */
	public static CodePointCharStream fromChannel(
		ReadableByteChannel channel,
		int bufferSize,
		CodingErrorAction decodingErrorAction,
		String sourceName)
		throws IOException
	{
		return fromChannel(channel, StandardCharsets.UTF_8, bufferSize, decodingErrorAction, sourceName, -1);
	}

	/**
	 * Reads {@code channel} to completion, closes it, and names the result {@code sourceName}.
	 * {@code inputSize} is a byte-count hint, or {@code -1} when the length is unknown.
	 *
	 * @param channel channel to read and close
	 * @param charset charset used to decode the bytes
	 * @param bufferSize decode buffer length in bytes; must be at least {@code 0}
	 * @param decodingErrorAction action for malformed input and unmappable characters
	 * @param sourceName name stored on the resulting stream
	 * @param inputSize expected byte count, or {@code -1} when unknown
	 * @return a stream of the decoded bytes
	 * @throws IOException if an I/O error occurs reading {@code channel}, or {@code inputSize} exceeds the largest Java array
	 * @throws NullPointerException when {@code charset} is {@code null}
	 * @throws IllegalArgumentException when {@code bufferSize} is negative, {@code decodingErrorAction} is {@code null}, or {@code inputSize} is less than {@code -1}
	 */
	public static CodePointCharStream fromChannel(
		ReadableByteChannel channel,
		Charset charset,
		int bufferSize,
		CodingErrorAction decodingErrorAction,
		String sourceName,
		long inputSize)
		throws IOException
	{
		CodePointBuffer codePointBuffer = bufferFromChannel(channel, charset, bufferSize, decodingErrorAction, inputSize);
		return CodePointCharStream.fromBuffer(codePointBuffer, sourceName);
	}

	/**
	 * Reads {@code channel} to completion, closes it, and returns the decoded code points.
	 * {@code inputSize} is a byte-count hint, or {@code -1} when the length is unknown.
	 * When {@code decodingErrorAction} is {@link CodingErrorAction#REPORT}, malformed input
	 * fails with an {@link IOException}.
	 *
	 * @param channel channel to read and close
	 * @param charset charset used to decode the bytes
	 * @param bufferSize decode buffer length in bytes; must be at least {@code 0}
	 * @param decodingErrorAction action for malformed input and unmappable characters
	 * @param inputSize expected byte count, or {@code -1} when unknown
	 * @return the decoded code points
	 * @throws IOException if an I/O error occurs reading {@code channel}, decoding reports an error, or {@code inputSize} exceeds the largest Java array
	 * @throws NullPointerException when {@code charset} is {@code null}
	 * @throws IllegalArgumentException when {@code bufferSize} is negative, {@code decodingErrorAction} is {@code null}, or {@code inputSize} is less than {@code -1}
	 */
	public static CodePointBuffer bufferFromChannel(
		ReadableByteChannel channel,
		Charset charset,
		int bufferSize,
		CodingErrorAction decodingErrorAction,
		long inputSize)
		throws IOException
	{
		try {
			if (bufferSize < 0) {
				throw new IllegalArgumentException("bufferSize must be >= 0: " + bufferSize);
			}
			int initialSize = resolveInitialSize(inputSize, bufferSize);
			Objects.requireNonNull(charset, "charset");
			if (decodingErrorAction == null) {
				throw new IllegalArgumentException("Null action");
			}
			if (charset.equals(StandardCharsets.ISO_8859_1)
				|| charset.equals(StandardCharsets.UTF_8)
				|| charset.equals(StandardCharsets.US_ASCII)) {
				return drainChannelLatin(channel, charset, bufferSize, decodingErrorAction, initialSize);
			}
			return decodeChannel(channel, charset, ByteBuffer.allocate(bufferSize), new char[bufferSize],
				decodingErrorAction, CodePointBuffer.builder(initialSize));
		}
		finally {
			channel.close();
		}
	}

	/**
	 * Zero-decode drain for {@link StandardCharsets#ISO_8859_1} (every byte is
	 * its own code point) and for the leading ASCII run of
	 * {@link StandardCharsets#UTF_8} / {@link StandardCharsets#US_ASCII}
	 * channels. Bytes are read straight into the final {@code byte[]} storage;
	 * on the first non-ASCII byte of a UTF-8 / US-ASCII channel the drained
	 * prefix is adopted without copying and the remaining bytes are decoded by
	 * {@link #decodeChannel} with the caller's {@link CodingErrorAction}, which
	 * produces exactly the code points (and exceptions) a full decode would.
	 */
	private static CodePointBuffer drainChannelLatin(
		ReadableByteChannel channel,
		Charset charset,
		int bufferSize,
		CodingErrorAction decodingErrorAction,
		int initialSize) throws IOException
	{
		boolean latin1 = charset.equals(StandardCharsets.ISO_8859_1);
		byte[] buf = initialSize == 0 ? EMPTY_BYTES : new byte[initialSize];
		ByteBuffer wrap = ByteBuffer.wrap(buf);
		ByteBuffer probe = null;
		int pos = 0;
		while (true) {
			if (pos == buf.length) {
				// Probe a single byte before growing so exact size hints never
				// trigger a speculative reallocation at EOF.
				if (probe == null) {
					probe = ByteBuffer.allocate(1);
				}
				probe.clear();
				int n = channel.read(probe);
				if (n == -1) {
					break;
				}
				if (n == 0) {
					continue;
				}
				byte b = probe.get(0);
				if (!latin1 && b < 0) {
					return decodeChannel(channel, charset, seedDecodeBuffer(bufferSize, probe.array(), 0, 1),
						new char[bufferSize], decodingErrorAction,
						CodePointBuffer.Builder.fromAsciiPrefix(buf, pos));
				}
				buf = growByteBuffer(buf, pos + 1);
				buf[pos++] = b;
				wrap = ByteBuffer.wrap(buf);
				continue;
			}
			int maxChunk = latin1 ? buf.length - pos : Math.min(buf.length - pos, ASCII_READ_CHUNK_SIZE);
			wrap.limit(pos + maxChunk);
			wrap.position(pos);
			int n = channel.read(wrap);
			if (n == -1) {
				break;
			}
			if (!latin1 && n > 0) {
				int nonAsciiIdx = findFirstNonAscii(buf, pos, pos + n);
				if (nonAsciiIdx >= 0) {
					return decodeChannel(channel, charset,
						seedDecodeBuffer(bufferSize, buf, nonAsciiIdx, (pos + n) - nonAsciiIdx),
						new char[bufferSize], decodingErrorAction,
						CodePointBuffer.Builder.fromAsciiPrefix(buf, nonAsciiIdx));
				}
			}
			pos += n;
		}
		return CodePointBuffer.withBytes(ByteBuffer.wrap(buf, 0, pos));
	}

	/**
	 * Allocates a decoder input buffer seeded with already-read tail bytes,
	 * leaving headroom for at least one full UTF-8 sequence beyond the tail so
	 * a trailing partial sequence can always be completed.
	 */
	private static ByteBuffer seedDecodeBuffer(int bufferSize, byte[] tail, int tailOff, int tailLen) {
		ByteBuffer in = ByteBuffer.allocate(Math.max(bufferSize, tailLen + 4));
		in.put(tail, tailOff, tailLen);
		return in;
	}

	/**
	 * Streaming {@link CharsetDecoder} loop shared by every
	 * {@link #bufferFromChannel} path. {@code utf8BytesIn} is in write mode and
	 * may already hold bytes read from {@code channel}.
	 */
	private static CodePointBuffer decodeChannel(
		ReadableByteChannel channel,
		Charset charset,
		ByteBuffer utf8BytesIn,
		char[] outChars,
		CodingErrorAction decodingErrorAction,
		CodePointBuffer.Builder codePointBufferBuilder) throws IOException
	{
		CharBuffer utf16CodeUnitsOut = CharBuffer.wrap(outChars);
		CharsetDecoder decoder = charset
				.newDecoder()
				.onMalformedInput(decodingErrorAction)
				.onUnmappableCharacter(decodingErrorAction);

		boolean endOfInput = false;
		while (!endOfInput) {
			int bytesRead = channel.read(utf8BytesIn);
			endOfInput = (bytesRead == -1);
			utf8BytesIn.flip();
			CoderResult result;
			do {
				result = decoder.decode(utf8BytesIn, utf16CodeUnitsOut, endOfInput);
				if (result.isError() && decodingErrorAction.equals(CodingErrorAction.REPORT)) {
					result.throwException();
				}
				utf16CodeUnitsOut.flip();
				codePointBufferBuilder.appendChunk(outChars, 0, utf16CodeUnitsOut.remaining());
				utf16CodeUnitsOut.clear();
			} while (result.isOverflow());
			utf8BytesIn.compact();
		}
		// Handle any bytes at the end of the file which need to
		// be represented as errors or substitution characters.
		CoderResult flushResult;
		do {
			flushResult = decoder.flush(utf16CodeUnitsOut);
			if (flushResult.isError() && decodingErrorAction.equals(CodingErrorAction.REPORT)) {
				flushResult.throwException();
			}
			utf16CodeUnitsOut.flip();
			codePointBufferBuilder.appendChunk(outChars, 0, utf16CodeUnitsOut.remaining());
			utf16CodeUnitsOut.clear();
		} while (flushResult.isOverflow());

		return codePointBufferBuilder.build();
	}

	private static int resolveInitialSize(long inputSize, int bufferSize) throws IOException {
		if (inputSize == -1) {
			return bufferSize;
		}
		if (inputSize < -1) {
			throw new IllegalArgumentException("inputSize must be >= -1: " + inputSize);
		}
		if (inputSize > MAX_ARRAY_SIZE) {
			// ByteBuffer et al don't support sizes beyond VM array limit
			throw new IOException(String.format("inputSize %d larger than max %d", inputSize, MAX_ARRAY_SIZE));
		}
		return (int) inputSize;
	}
}
