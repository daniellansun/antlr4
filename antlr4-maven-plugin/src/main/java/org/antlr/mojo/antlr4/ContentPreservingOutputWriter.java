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
import java.nio.charset.Charset;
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
 * <p>Preserves unmodified file {@code mtime} so downstream incremental
 * compilers (such as {@code javac} and Eclipse m2e) avoid unnecessary
 * recompilation while maintaining full {@link BuildContext} compliance and
 * post-write digest cache invalidation on actual writes.</p>
 */
final class ContentPreservingOutputWriter extends Writer {

	private static final int COMPARE_CHUNK_BYTES = 8192;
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
	public void flush() throws IOException {
		ensureOpen();
	}

	@Override
	public void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
		String content = takeContent();
		if (content == null) {
			return;
		}
		byte[] newBytes = content.getBytes(charset);
		if (isIdenticalRegularFile(outputFile.toPath(), newBytes)) {
			return;
		}
		writeAndInvalidate(newBytes);
	}

	private String takeContent() {
		try {
			if (failed) {
				return null;
			}
			if (buffer != null) {
				return buffer.toString();
			}
			return singleWrite != null ? singleWrite : "";
		}
		finally {
			singleWrite = null;
			buffer = null;
		}
	}

	private void writeAndInvalidate(byte[] newBytes) throws IOException {
		File parent = outputFile.getParentFile();
		if (parent != null && !parent.exists()) {
			Files.createDirectories(parent.toPath());
		}
		boolean opened = false;
		try (OutputStream out = buildContext.newFileOutputStream(outputFile)) {
			opened = true;
			out.write(newBytes);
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

	private static boolean isIdenticalRegularFile(Path path, byte[] expected) {
		try {
			BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW);
			if (!attrs.isRegularFile() || attrs.size() != expected.length) {
				return false;
			}
			if (expected.length == 0) {
				return true;
			}
			byte[] chunk = new byte[Math.min(COMPARE_CHUNK_BYTES, expected.length)];
			int offset = 0;
			try (InputStream in = Files.newInputStream(path, NO_OPEN_OPTIONS)) {
				int read;
				while ((read = in.read(chunk)) != -1) {
					if (offset + read > expected.length) {
						return false;
					}
					for (int i = 0; i < read; i++) {
						if (chunk[i] != expected[offset + i]) {
							return false;
						}
					}
					offset += read;
				}
			}
			return offset == expected.length;
		}
		catch (IOException ex) {
			return false;
		}
	}
}
