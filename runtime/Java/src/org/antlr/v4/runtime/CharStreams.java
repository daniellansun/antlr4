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
	 */
	public static CharStream fromFile(File file) throws IOException {
		return fromFile(file, StandardCharsets.UTF_8);
	}

	/**
	 * Creates a {@link CharStream} given a path to a file on disk and the
	 * charset of the bytes contained in the file.
	 *
	 * Reads the entire contents of the file into the result before returning.
	 */
	public static CharStream fromFile(File file, Charset charset) throws IOException {
		long size = file.length();
		return fromStreamInternal(Files.newInputStream(file.toPath()), charset, file.toString(), size, true);
	}

	/**
	 * Creates a {@link CharStream} given a string containing a
	 * path to a UTF-8 file on disk.
	 *
	 * Reads the entire contents of the file into the result before returning.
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
			int maxChunk = Math.min(buf.length - pos, ASCII_READ_CHUNK_SIZE);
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
	 */
	public static CodePointCharStream fromReader(Reader r) throws IOException {
		return fromReader(r, IntStream.UNKNOWN_SOURCE_NAME);
	}

	/**
	 * Creates a {@link CharStream} given a {@link Reader} and its
	 * source name. Closes the reader before returning.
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
	 */
	public static CodePointCharStream fromString(String s, String sourceName) {
		return CodePointCharStream.fromString(s, sourceName);
	}

	/**
	 * Creates a {@link CharStream} given an opened {@link ReadableByteChannel}
	 * containing UTF-8 bytes.
	 *
	 * Reads the entire contents of the {@code channel} into
	 * the result before returning, then closes the {@code channel}.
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

	public static CodePointBuffer bufferFromChannel(
		ReadableByteChannel channel,
		Charset charset,
		int bufferSize,
		CodingErrorAction decodingErrorAction,
		long inputSize)
		throws IOException
	{
		try {
			ByteBuffer utf8BytesIn = ByteBuffer.allocate(bufferSize);
			char[] outChars = new char[bufferSize];
			CharBuffer utf16CodeUnitsOut = CharBuffer.wrap(outChars);
			int initialSize = resolveInitialSize(inputSize, bufferSize);
			CodePointBuffer.Builder codePointBufferBuilder = CodePointBuffer.builder(initialSize);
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
		finally {
			channel.close();
		}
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
