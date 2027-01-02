/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.v4.tool.ast.GrammarRootAST;
import org.sonatype.plexus.build.incremental.BuildContext;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Objects;

/**
 * Buffers generated recognizer output in memory and skips calling
 * {@link BuildContext#newFileOutputStream(File)} when the destination already
 * exists as a regular file with byte-identical content.
 *
 * <p>Uses a one-pass chunked ASCII comparison and write fast path for
 * ASCII-compatible charsets ({@code UTF-8}, {@code US-ASCII},
 * {@code ISO-8859-1}), falling back cleanly to an array-backed streaming
 * {@link CharsetEncoder} (configured with {@link CodingErrorAction#REPLACE}
 * for exact {@link String#getBytes(Charset)} parity) on non-ASCII characters
 * or other charsets. Neither unchanged-file comparison nor writes materialize
 * a duplicate full-file {@code String} or {@code byte[]}. Preserves unmodified
 * file {@code mtime} so downstream incremental compilers (such as {@code javac}
 * and Eclipse m2e) avoid unnecessary recompilation while maintaining full
 * {@link BuildContext} compliance and post-write digest cache invalidation on
 * actual writes.</p>
 */
final class ContentPreservingOutputWriter extends Writer {

	private static final int COMPARE_CHUNK_BYTES = 8192;
	private static final int ASCII_MATCH = 1;
	private static final int ASCII_MISMATCH = 0;
	private static final int ASCII_FALLBACK_ENCODER = -1;
	private static final LinkOption[] NOFOLLOW = new LinkOption[] { LinkOption.NOFOLLOW_LINKS };
	private static final OpenOption[] NO_OPEN_OPTIONS = new OpenOption[0];

	private final File outputFile;
	private final Charset charset;
	private final BuildContext buildContext;
	private final GrammarDependencies dependencies;
	private final Map<String, GrammarRootAST> parsedAstCache;
	private final int initialCapacity;

	private String singleWrite;
	private StringBuilder buffer;
	private boolean closed;
	private boolean failed;

	ContentPreservingOutputWriter(File outputFile,
								  Charset charset,
								  BuildContext buildContext,
								  GrammarDependencies dependencies,
								  Map<String, GrammarRootAST> parsedAstCache,
								  int initialCapacity) {
		this.outputFile = outputFile;
		this.charset = charset;
		this.buildContext = buildContext;
		this.dependencies = dependencies;
		this.parsedAstCache = parsedAstCache;
		this.initialCapacity = initialCapacity;
	}

	/**
	 * Eagerly validates {@code encoding} and returns a {@link Writer} backed by
	 * {@link ContentPreservingOutputWriter}. Returning {@link Writer} keeps
	 * {@code Antlr4Mojo$CustomTool} bytecode verification from loading this
	 * class when {@code preserveUnchangedOutputs} is {@code false}.
	 */
	static Writer open(File outputFile,
					   String encoding,
					   BuildContext buildContext,
					   GrammarDependencies dependencies,
					   Map<String, GrammarRootAST> parsedAstCache,
					   int initialCapacity) throws UnsupportedEncodingException {
		Charset resolved = resolveCharset(encoding);
		return new ContentPreservingOutputWriter(
			outputFile, resolved, buildContext, dependencies, parsedAstCache, initialCapacity);
	}

	/**
	 * Resolves {@code encoding} eagerly to a {@link Charset}, translating
	 * unchecked {@link IllegalArgumentException} into checked
	 * {@link UnsupportedEncodingException}.
	 */
	static Charset resolveCharset(String encoding) throws UnsupportedEncodingException {
		if (encoding == null || encoding.isEmpty()) {
			return Charset.defaultCharset();
		}
		try {
			return Charset.forName(encoding);
		}
		catch (IllegalArgumentException ex) {
			UnsupportedEncodingException uee = new UnsupportedEncodingException(encoding);
			uee.initCause(ex);
			throw uee;
		}
	}

	@Override
	public void write(int c) throws IOException {
		ensureOpen();
		ensureBuffer(1).append((char) c);
	}

	@Override
	public void write(char[] cbuf, int off, int len) throws IOException {
		ensureOpen();
		requireArg(cbuf, "cbuf");
		if (off < 0 || len < 0 || off > cbuf.length - len) {
			failed = true;
			throw new IndexOutOfBoundsException();
		}
		if (len == 0) {
			return;
		}
		ensureBuffer(len).append(cbuf, off, len);
	}

	@Override
	public void write(String str) throws IOException {
		ensureOpen();
		requireArg(str, "str");
		if (str.isEmpty()) {
			return;
		}
		if (singleWrite == null && buffer == null) {
			singleWrite = str;
		}
		else {
			ensureBuffer(str.length()).append(str);
		}
	}

	@Override
	public void write(String str, int off, int len) throws IOException {
		ensureOpen();
		requireArg(str, "str");
		if (off < 0 || len < 0 || off > str.length() - len) {
			failed = true;
			throw new IndexOutOfBoundsException();
		}
		if (len == 0) {
			return;
		}
		if (off == 0 && len == str.length() && singleWrite == null && buffer == null) {
			singleWrite = str;
		}
		else {
			ensureBuffer(len).append(str, off, off + len);
		}
	}

	@Override
	public Writer append(CharSequence csq) throws IOException {
		CharSequence s = csq != null ? csq : "null";
		return append(s, 0, s.length());
	}

	@Override
	public Writer append(CharSequence csq, int start, int end) throws IOException {
		ensureOpen();
		CharSequence s = csq != null ? csq : "null";
		if (start < 0 || end < start || end > s.length()) {
			failed = true;
			throw new IndexOutOfBoundsException();
		}
		int len = end - start;
		if (len == 0) {
			return this;
		}
		if (s instanceof String && start == 0 && end == s.length() && singleWrite == null && buffer == null) {
			singleWrite = (String) s;
		}
		else {
			ensureBuffer(len).append(s, start, end);
		}
		return this;
	}

	@Override
	public void flush() throws IOException {
		ensureOpen();
	}

	@Override
	public void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
		CharSequence content = takeContent();
		if (content == null) {
			return;
		}
		if (isIdenticalRegularFile(outputFile.toPath(), content, charset)) {
			return;
		}
		writeAndInvalidate(content);
	}

	private CharSequence takeContent() {
		try {
			if (failed) {
				return null;
			}
			if (buffer != null) {
				return buffer;
			}
			return singleWrite != null ? singleWrite : "";
		}
		finally {
			singleWrite = null;
			buffer = null;
		}
	}

	private void writeAndInvalidate(CharSequence content) throws IOException {
		File parent = outputFile.getParentFile();
		if (parent != null && !parent.exists()) {
			Files.createDirectories(parent.toPath());
		}
		boolean opened = false;
		try (OutputStream out = buildContext.newFileOutputStream(outputFile)) {
			opened = true;
			streamEncoded(content, charset, out);
		}
		finally {
			if (opened) {
				if (dependencies != null) {
					dependencies.invalidateDigestCache(outputFile);
				}
				if (parsedAstCache != null) {
					parsedAstCache.remove(MojoUtils.normalizedPathString(outputFile));
				}
			}
		}
	}

	private static boolean isAsciiCompatible(Charset charset) {
		return StandardCharsets.UTF_8.equals(charset)
			|| StandardCharsets.US_ASCII.equals(charset)
			|| StandardCharsets.ISO_8859_1.equals(charset);
	}

	private static void copyChars(CharSequence content, int srcBegin, int srcEnd, char[] dst, int dstBegin) {
		if (content instanceof String) {
			((String) content).getChars(srcBegin, srcEnd, dst, dstBegin);
		}
		else if (content instanceof StringBuilder) {
			((StringBuilder) content).getChars(srcBegin, srcEnd, dst, dstBegin);
		}
		else {
			for (int i = srcBegin; i < srcEnd; i++) {
				dst[dstBegin + (i - srcBegin)] = content.charAt(i);
			}
		}
	}

	private static CharsetEncoder newReplacingEncoder(Charset charset) {
		return charset.newEncoder()
			.onMalformedInput(CodingErrorAction.REPLACE)
			.onUnmappableCharacter(CodingErrorAction.REPLACE);
	}

	private static void streamEncoded(CharSequence content, Charset charset, OutputStream out) throws IOException {
		int len = content.length();
		if (len == 0) {
			return;
		}
		int chunkCap = Math.min(COMPARE_CHUNK_BYTES, Math.max(64, len));
		char[] charBuf = new char[chunkCap];
		byte[] encoded = new byte[COMPARE_CHUNK_BYTES];
		if (isAsciiCompatible(charset)) {
			int pos = 0;
			while (pos < len) {
				int chunk = Math.min(chunkCap, len - pos);
				copyChars(content, pos, pos + chunk, charBuf, 0);
				int asciiEnd = 0;
				while (asciiEnd < chunk) {
					char c = charBuf[asciiEnd];
					if ((c & ~0x7F) != 0) {
						break;
					}
					encoded[asciiEnd] = (byte) c;
					asciiEnd++;
				}
				if (asciiEnd > 0) {
					out.write(encoded, 0, asciiEnd);
				}
				if (asciiEnd < chunk) {
					streamEncodedViaEncoder(content, pos + asciiEnd, charset, out, charBuf, encoded);
					return;
				}
				pos += chunk;
			}
			return;
		}
		streamEncodedViaEncoder(content, 0, charset, out, charBuf, encoded);
	}

	private static void streamEncodedViaEncoder(CharSequence content, int startPos, Charset charset,
												OutputStream out, char[] charBuf, byte[] encoded) throws IOException {
		int len = content.length();
		CharsetEncoder encoder = newReplacingEncoder(charset);
		CharBuffer inBuf = CharBuffer.wrap(charBuf);
		inBuf.limit(0);
		ByteBuffer outBuf = ByteBuffer.wrap(encoded);
		int srcPos = startPos;
		while (true) {
			inBuf.compact();
			int toCopy = Math.min(inBuf.remaining(), len - srcPos);
			if (toCopy > 0) {
				copyChars(content, srcPos, srcPos + toCopy, charBuf, inBuf.position());
				inBuf.position(inBuf.position() + toCopy);
				srcPos += toCopy;
			}
			inBuf.flip();
			boolean endOfInput = (srcPos == len);
			while (true) {
				CoderResult cr = encoder.encode(inBuf, outBuf, endOfInput);
				if (outBuf.position() > 0) {
					out.write(encoded, 0, outBuf.position());
					outBuf.clear();
				}
				if (cr.isUnderflow()) {
					break;
				}
			}
			if (endOfInput) {
				break;
			}
		}
		while (true) {
			CoderResult cr = encoder.flush(outBuf);
			if (outBuf.position() > 0) {
				out.write(encoded, 0, outBuf.position());
				outBuf.clear();
			}
			if (cr.isUnderflow()) {
				break;
			}
		}
	}

	private void requireArg(Object value, String name) {
		if (value == null) {
			failed = true;
			Objects.requireNonNull(value, name);
		}
	}

	private void ensureOpen() throws IOException {
		if (closed) {
			throw new IOException("Stream closed");
		}
	}

	private StringBuilder ensureBuffer(int extraChars) {
		if (buffer == null) {
			int cap = initialCapacity;
			int needed = (singleWrite != null ? singleWrite.length() : 0) + extraChars;
			if (needed > cap) {
				cap = needed;
			}
			buffer = new StringBuilder(cap);
			if (singleWrite != null) {
				buffer.append(singleWrite);
				singleWrite = null;
			}
		}
		return buffer;
	}

	private static boolean isIdenticalRegularFile(Path path, CharSequence content, Charset charset) {
		try {
			BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW);
			if (!attrs.isRegularFile()) {
				return false;
			}
			long fileSize = attrs.size();
			int contentLen = content.length();
			if (contentLen == 0) {
				return fileSize == 0L;
			}
			if (fileSize == contentLen && isAsciiCompatible(charset)) {
				int status = compareAsciiChunked(path, content, contentLen);
				if (status != ASCII_FALLBACK_ENCODER) {
					return status == ASCII_MATCH;
				}
			}
			return isIdenticalViaEncoder(path, fileSize, content, charset);
		}
		catch (IOException ex) {
			return false;
		}
	}

	private static int compareAsciiChunked(Path path, CharSequence content, int contentLen) throws IOException {
		int bufCap = Math.min(COMPARE_CHUNK_BYTES, Math.max(64, contentLen));
		char[] charBuf = new char[bufCap];
		byte[] fileChunk = new byte[bufCap];
		int pos = 0;
		try (InputStream fis = Files.newInputStream(path, NO_OPEN_OPTIONS)) {
			while (pos < contentLen) {
				int chunk = Math.min(bufCap, contentLen - pos);
				copyChars(content, pos, pos + chunk, charBuf, 0);
				int off = 0;
				while (off < chunk) {
					int read = fis.read(fileChunk, 0, chunk - off);
					if (read == -1) {
						return ASCII_MISMATCH;
					}
					for (int i = 0; i < read; i++) {
						char c = charBuf[off + i];
						if (c != fileChunk[i]) {
							return (c & ~0x7F) != 0 ? ASCII_FALLBACK_ENCODER : ASCII_MISMATCH;
						}
					}
					off += read;
				}
				pos += chunk;
			}
			return fis.read() == -1 ? ASCII_MATCH : ASCII_MISMATCH;
		}
	}

	private static boolean isIdenticalViaEncoder(Path path, long fileSize, CharSequence content, Charset charset)
			throws IOException {
		int contentLen = content.length();
		int charBufCap = Math.min(COMPARE_CHUNK_BYTES, Math.max(64, contentLen));
		char[] charBuf = new char[charBufCap];
		CharBuffer inBuf = CharBuffer.wrap(charBuf);
		inBuf.limit(0);
		int bufCap = (int) Math.min(COMPARE_CHUNK_BYTES, Math.max(64L, fileSize));
		byte[] encoded = new byte[bufCap];
		byte[] fileChunk = new byte[bufCap];
		ByteBuffer outBuf = ByteBuffer.wrap(encoded);
		CharsetEncoder encoder = newReplacingEncoder(charset);
		int srcPos = 0;
		long matchedBytes = 0L;
		try (InputStream fis = Files.newInputStream(path, NO_OPEN_OPTIONS)) {
			while (true) {
				inBuf.compact();
				int toCopy = Math.min(inBuf.remaining(), contentLen - srcPos);
				if (toCopy > 0) {
					copyChars(content, srcPos, srcPos + toCopy, charBuf, inBuf.position());
					inBuf.position(inBuf.position() + toCopy);
					srcPos += toCopy;
				}
				inBuf.flip();
				boolean endOfInput = (srcPos == contentLen);
				while (true) {
					CoderResult cr = encoder.encode(inBuf, outBuf, endOfInput);
					int n = outBuf.position();
					if (n > 0) {
						matchedBytes += n;
						if (matchedBytes > fileSize || !matchesNextBytes(fis, encoded, n, fileChunk)) {
							return false;
						}
						outBuf.clear();
					}
					if (cr.isUnderflow()) {
						break;
					}
				}
				if (endOfInput) {
					break;
				}
			}
			while (true) {
				CoderResult cr = encoder.flush(outBuf);
				int n = outBuf.position();
				if (n > 0) {
					matchedBytes += n;
					if (matchedBytes > fileSize || !matchesNextBytes(fis, encoded, n, fileChunk)) {
						return false;
					}
					outBuf.clear();
				}
				if (cr.isUnderflow()) {
					break;
				}
			}
			return matchedBytes == fileSize && fis.read() == -1;
		}
	}

	private static boolean matchesNextBytes(InputStream fis, byte[] expected, int len, byte[] fileChunk)
			throws IOException {
		int off = 0;
		while (off < len) {
			int read = fis.read(fileChunk, 0, len - off);
			if (read == -1) {
				return false;
			}
			for (int i = 0; i < read; i++) {
				if (fileChunk[i] != expected[off + i]) {
					return false;
				}
			}
			off += read;
		}
		return true;
	}
}
