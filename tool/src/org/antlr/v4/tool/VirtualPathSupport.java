/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.misc.Utils;
import org.antlr.v4.runtime.misc.Nullable;

import java.io.BufferedWriter;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UnsupportedEncodingException;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure, zero-regex, allocation-conscious POSIX virtual path normalization,
 * validation, writer-wrapping, and charset resolution helpers shared across
 * {@link ToolFileSystem} implementations.
 */
final class VirtualPathSupport {

	static final int SMALL_TEXT_BUFFER_SIZE = 8192;
	static final int DEFAULT_TEXT_BUFFER_SIZE = 16384;
	static final int SMALL_BINARY_BUFFER_SIZE = 4096;
	static final int DEFAULT_BINARY_BUFFER_SIZE = 8192;

	/** Immutable result of normalizing a raw path against a virtual working directory. */
	static final class NormalizedPath {
		final String canonicalPath;
		final boolean trailingSeparator;

		NormalizedPath(String canonicalPath, boolean trailingSeparator) {
			this.canonicalPath = canonicalPath;
			this.trailingSeparator = trailingSeparator;
		}
	}

	private VirtualPathSupport() {
	}

	/** Returns the recommended text-writer buffer size for {@code path}. */
	static int textBufferSize(String path) {
		return isSmallMetadataFile(path) ? SMALL_TEXT_BUFFER_SIZE : DEFAULT_TEXT_BUFFER_SIZE;
	}

	/** Returns the recommended initial binary staging buffer size for {@code path}. */
	static int binaryBufferSize(String path) {
		return isSmallMetadataFile(path) ? SMALL_BINARY_BUFFER_SIZE : DEFAULT_BINARY_BUFFER_SIZE;
	}

	private static boolean isSmallMetadataFile(String path) {
		return path.endsWith(".tokens") || path.endsWith(".interp");
	}

	/**
	 * Wraps {@code out} in an {@link OutputStreamWriter} and {@link BufferedWriter},
	 * closing {@code out} cleanly if encoder/writer construction throws an unchecked
	 * exception (for example, a decode-only {@link Charset}).
	 */
	static Writer wrapBufferedWriter(String path, OutputStream out, @Nullable Charset charset) {
		try {
			OutputStreamWriter osw = (charset != null)
				? new OutputStreamWriter(out, charset)
				: new OutputStreamWriter(out);
			return new BufferedWriter(osw, textBufferSize(path));
		}
		catch (RuntimeException ex) {
			try {
				out.close();
			}
			catch (Exception closeEx) {
				ex.addSuppressed(closeEx);
			}
			throw ex;
		}
	}

	/**
	 * Resolves {@code encoding} eagerly to a {@link Charset}, translating
	 * unchecked {@link IllegalArgumentException} into checked
	 * {@link UnsupportedEncodingException}.
	 */
	static Charset resolveCharset(String encoding) throws UnsupportedEncodingException {
		try {
			return Charset.forName(encoding);
		}
		catch (IllegalArgumentException ex) {
			UnsupportedEncodingException uee = new UnsupportedEncodingException(encoding);
			uee.initCause(ex);
			throw uee;
		}
	}

	/**
	 * Returns {@code true} when {@code path} is absolute in a POSIX virtual
	 * namespace (leading {@code '/'} or {@code '\\'} mapped to {@code '/'}, or
	 * Windows drive root {@code [A-Za-z]:[/\\]}). Returns {@code false} for
	 * empty strings, drive-relative {@code C:foo}, and leading {@code '~'}.
	 */
	static boolean isAbsolute(String path) {
		Objects.requireNonNull(path, "path");
		if (path.isEmpty()) {
			return false;
		}
		char c0 = path.charAt(0);
		if (isSeparator(c0)) {
			return true;
		}
		return hasDrivePrefix(path) && path.length() >= 3 && isSeparator(path.charAt(2));
	}

	/**
	 * Returns the leaf file or directory name of {@code path}, delegating to
	 * {@link Utils#extractFileName(String)}.
	 */
	static String fileName(String path) {
		Objects.requireNonNull(path, "path");
		return Utils.extractFileName(path);
	}

	/**
	 * Returns the normalized parent directory path for {@code path}, or
	 * {@code null} when {@code path} is a bare filename, empty string, or root.
	 */
	@Nullable
	static String parent(String path) {
		Objects.requireNonNull(path, "path");
		int end = path.length();
		while (end > 1 && isSeparator(path.charAt(end - 1))) {
			end--;
		}
		if (end == 0 || (end == 1 && isSeparator(path.charAt(0)))) {
			return null;
		}
		int lastSep = lastSeparatorBefore(path, end);
		if (lastSep < 0) {
			return null;
		}
		while (lastSep > 0 && isSeparator(path.charAt(lastSep - 1))) {
			lastSep--;
		}
		if (lastSep == 0) {
			return "/";
		}
		return normalizeSlashes(path.substring(0, lastSep));
	}

	/**
	 * Resolves {@code child} against {@code base} in a POSIX virtual namespace,
	 * rejecting NUL characters, Windows drive qualifiers (including drive-relative
	 * {@code C:foo} before concatenation), and leading UNC paths.
	 */
	static String resolve(@Nullable String base, String child) {
		Objects.requireNonNull(child, "child");
		rejectInvalidPosixInput(child);
		if (child.isEmpty()) {
			if (base == null || base.isEmpty()) {
				return ".";
			}
			rejectInvalidPosixInput(base);
			return normalizeSlashes(base);
		}
		if (isSeparator(child.charAt(0))) {
			return normalizeSlashes(child);
		}
		if (base == null || base.isEmpty() || ".".equals(base)) {
			return normalizeSlashes(child);
		}
		rejectInvalidPosixInput(base);
		String normalizedBase = normalizeSlashes(base);
		String normalizedChild = normalizeSlashes(child);
		if ("/".equals(normalizedBase)) {
			return "/" + normalizedChild;
		}
		int baseEnd = normalizedBase.length();
		while (baseEnd > 1 && normalizedBase.charAt(baseEnd - 1) == '/') {
			baseEnd--;
		}
		return normalizedBase.substring(0, baseEnd) + "/" + normalizedChild;
	}

	/**
	 * Normalizes {@code rawPath} against an already-canonical {@code workingDir}
	 * (such as {@code "/"} or {@code "/work"}), collapsing {@code '.'} and
	 * {@code '..'} segments and failing closed on root escape.
	 */
	static NormalizedPath normalize(String workingDir, String rawPath) {
		Objects.requireNonNull(workingDir, "workingDir");
		Objects.requireNonNull(rawPath, "path");
		if (isAlreadyCanonical(rawPath)) {
			return new NormalizedPath(rawPath, false);
		}
		rejectInvalidPosixInput(rawPath);

		int len = rawPath.length();
		boolean trailingSeparator = len > 0 && isSeparator(rawPath.charAt(len - 1));
		boolean absolute = len > 0 && isSeparator(rawPath.charAt(0));

		List<String> segments = new ArrayList<String>(8);
		if (!absolute) {
			appendCanonicalSegments(workingDir, segments);
		}
		appendRawSegments(rawPath, segments);

		String canonical = joinCanonical(segments);
		return new NormalizedPath(canonical, trailingSeparator && !"/".equals(canonical));
	}

	/**
	 * Validates and canonicalizes a working directory (must be absolute POSIX path).
	 */
	static String normalizeWorkingDirectory(String workingDir) {
		Objects.requireNonNull(workingDir, "workingDirectory");
		rejectInvalidPosixInput(workingDir);
		if (workingDir.isEmpty() || !isSeparator(workingDir.charAt(0))) {
			throw new InvalidPathException(workingDir, "Working directory must be absolute");
		}
		return normalize("/", workingDir).canonicalPath;
	}

	/**
	 * Normalizes {@code rawPath} against {@code workingDir} and returns the
	 * canonical absolute POSIX path.
	 */
	static String toAbsolutePath(String workingDir, String rawPath) {
		return normalize(workingDir, rawPath).canonicalPath;
	}

	/** Returns {@code true} if {@code path} begins with an ASCII Windows drive prefix {@code [A-Za-z]:}. */
	static boolean hasDrivePrefix(String path) {
		if (path.length() < 2 || path.charAt(1) != ':') {
			return false;
		}
		char c = path.charAt(0);
		return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
	}

	/**
	 * Rejects NUL bytes, Windows drive prefixes ({@code C:...}), and leading
	 * UNC double-slash prefixes ({@code //srv/...} or {@code \\\\srv\\...})
	 * in POSIX virtual filesystems.
	 */
	static void rejectInvalidPosixInput(String rawPath) {
		int nulIdx = rawPath.indexOf('\u0000');
		if (nulIdx >= 0) {
			throw new InvalidPathException(rawPath, "NUL character is not permitted in path", nulIdx);
		}
		if (hasDrivePrefix(rawPath)) {
			throw new InvalidPathException(rawPath, "Windows drive qualifiers are not supported in virtual POSIX filesystem", 0);
		}
		if (rawPath.length() >= 2 && isSeparator(rawPath.charAt(0)) && isSeparator(rawPath.charAt(1))) {
			throw new InvalidPathException(rawPath, "UNC path prefix is not supported in virtual POSIX filesystem", 0);
		}
	}

	/** Splits a canonical absolute POSIX path (e.g., {@code "/a/b"}) into its segments. */
	static List<String> splitCanonicalSegments(String canonicalPath) {
		List<String> segments = new ArrayList<String>(8);
		appendCanonicalSegments(canonicalPath, segments);
		return segments;
	}

	/** Returns the ordered chain of canonical ancestors from {@code "/"} down to {@code canonicalPath}. */
	static List<String> ancestorChain(String canonicalPath) {
		List<String> segments = splitCanonicalSegments(canonicalPath);
		List<String> chain = new ArrayList<String>(segments.size() + 1);
		chain.add("/");
		String cur = "/";
		for (int i = 0; i < segments.size(); i++) {
			cur = "/".equals(cur) ? "/" + segments.get(i) : cur + "/" + segments.get(i);
			chain.add(cur);
		}
		return chain;
	}

	/**
	 * Allocation-free fast check returning {@code true} iff {@code rawPath} is
	 * already a valid canonical POSIX path (no backslashes, no NUL, no duplicate
	 * or trailing slashes, no {@code "."} or {@code ".."} segments).
	 */
	static boolean isAlreadyCanonical(String rawPath) {
		int len = rawPath.length();
		if (len == 0 || rawPath.charAt(0) != '/') {
			return false;
		}
		if (len == 1) {
			return true;
		}
		if (rawPath.charAt(len - 1) == '/') {
			return false;
		}
		int segStart = 1;
		for (int i = 1; i < len; i++) {
			char c = rawPath.charAt(i);
			if (c == '\u0000' || c == '\\') {
				return false;
			}
			if (c == '/') {
				if (i == segStart || isDotSegment(rawPath, segStart, i)) {
					return false;
				}
				segStart = i + 1;
			}
		}
		return !isDotSegment(rawPath, segStart, len);
	}

	private static boolean isDotSegment(String s, int start, int end) {
		int segLen = end - start;
		if (segLen == 1) {
			return s.charAt(start) == '.';
		}
		return segLen == 2 && s.charAt(start) == '.' && s.charAt(start + 1) == '.';
	}

	private static void appendRawSegments(String rawPath, List<String> segments) {
		int len = rawPath.length();
		int i = 0;
		while (i < len) {
			while (i < len && isSeparator(rawPath.charAt(i))) {
				i++;
			}
			int start = i;
			while (i < len && !isSeparator(rawPath.charAt(i))) {
				i++;
			}
			if (i > start) {
				applySegment(rawPath, rawPath.substring(start, i), segments);
			}
		}
	}

	private static void applySegment(String rawPath, String seg, List<String> segments) {
		if (".".equals(seg)) {
			return;
		}
		if ("..".equals(seg)) {
			if (segments.isEmpty()) {
				throw new InvalidPathException(rawPath, "Path escapes filesystem root");
			}
			segments.remove(segments.size() - 1);
			return;
		}
		segments.add(seg);
	}

	private static int lastSeparatorBefore(String path, int end) {
		for (int i = end - 1; i >= 0; i--) {
			if (isSeparator(path.charAt(i))) {
				return i;
			}
		}
		return -1;
	}

	private static void appendCanonicalSegments(String canonicalPath, List<String> out) {
		int len = canonicalPath.length();
		int i = 0;
		while (i < len) {
			while (i < len && canonicalPath.charAt(i) == '/') {
				i++;
			}
			int start = i;
			while (i < len && canonicalPath.charAt(i) != '/') {
				i++;
			}
			if (i > start) {
				out.add(canonicalPath.substring(start, i));
			}
		}
	}

	private static String joinCanonical(List<String> segments) {
		if (segments.isEmpty()) {
			return "/";
		}
		int totalLen = 0;
		for (int i = 0; i < segments.size(); i++) {
			totalLen += 1 + segments.get(i).length();
		}
		StringBuilder sb = new StringBuilder(totalLen);
		for (int i = 0; i < segments.size(); i++) {
			sb.append('/').append(segments.get(i));
		}
		return sb.toString();
	}

	private static String normalizeSlashes(String path) {
		return path.indexOf('\\') >= 0 ? path.replace('\\', '/') : path;
	}

	private static boolean isSeparator(char c) {
		return c == '/' || c == '\\';
	}
}
