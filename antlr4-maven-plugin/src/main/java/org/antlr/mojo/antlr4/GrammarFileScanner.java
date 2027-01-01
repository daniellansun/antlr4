/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure Java 8 NIO source file scanner implementing Ant-style glob inclusion
 * and exclusion matching without external {@code plexus-compiler-api}
 * dependencies.
 *
 * <p>All pattern and relative-path matching operates on {@code '/'}-normalized
 * path segments so globs such as <code>**&#47;*.g4</code>, {@code imports/**},
 * {@code *.g4}, and {@code *.tokens} behave identically across POSIX and
 * Windows filesystems, with {@code excludes} always taking precedence over
 * {@code includes} and results returned in deterministic lexicographic order.</p>
 */
final class GrammarFileScanner {
	private static final String[] EMPTY_SEGMENTS = new String[0];
	private static final List<String[]> DEFAULT_INCLUDES = Collections.singletonList(new String[] { "**" });
	private static final Set<FileVisitOption> FOLLOW_LINKS = EnumSet.of(FileVisitOption.FOLLOW_LINKS);

	private GrammarFileScanner() { }

	/**
	 * Scans {@code baseDir} for regular files matching at least one pattern in
	 * {@code includes} (defaulting to {@code **} when {@code null} or empty)
	 * and matching no pattern in {@code excludes}.
	 *
	 * @param baseDir root directory to scan (missing or non-directory yields an empty set)
	 * @param includes Ant-style inclusion globs, or {@code null}/empty to include all files
	 * @param excludes Ant-style exclusion globs taking precedence over {@code includes}
	 * @return deterministically ordered set of matching {@link File}s rooted under {@code baseDir}
	 * @throws IOException if walking {@code baseDir} fails unexpectedly
	 */
	static Set<File> scan(final File baseDir, Set<String> includes, Set<String> excludes) throws IOException {
		if (baseDir == null || !baseDir.isDirectory()) {
			return Collections.emptySet();
		}
		final List<String[]> compiledIncludes = compilePatterns(includes, true);
		if (compiledIncludes.isEmpty()) {
			return Collections.emptySet();
		}
		final List<String[]> compiledExcludes = compilePatterns(excludes, false);
		final Path rootPath = baseDir.toPath();
		final Map<String, File> matched = new TreeMap<String, File>();

		Files.walkFileTree(rootPath, FOLLOW_LINKS, Integer.MAX_VALUE, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				if (attrs != null && attrs.isRegularFile()) {
					Path relative = rootPath.relativize(file);
					String[] segments = pathSegments(relative);
					if (segments.length > 0 && matchesAny(compiledIncludes, segments)
							&& !matchesAny(compiledExcludes, segments)) {
						matched.put(String.join("/", segments), new File(baseDir, relative.toString()));
					}
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(Path file, IOException exc) {
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
				return FileVisitResult.CONTINUE;
			}
		});

		return matched.isEmpty() ? Collections.<File>emptySet() : new LinkedHashSet<File>(matched.values());
	}

	/**
	 * Tests whether {@code relativePath} matches Ant-style glob {@code pattern},
	 * normalizing both {@code '/'} and {@code '\'} separators before segment
	 * matching.
	 *
	 * @param pattern Ant-style glob pattern
	 * @param relativePath relative file path using {@code '/'} or {@code '\'} separators
	 * @return {@code true} if {@code relativePath} matches {@code pattern}
	 */
	static boolean matches(String pattern, String relativePath) {
		String[] patSegs = toSegments(pattern, true);
		String[] pathSegs = toSegments(relativePath, false);
		return patSegs.length > 0 && pathSegs.length > 0 && matchSegments(patSegs, pathSegs);
	}

	private static List<String[]> compilePatterns(Set<String> patterns, boolean defaultAll) {
		if (patterns == null || patterns.isEmpty()) {
			return defaultAll ? DEFAULT_INCLUDES : Collections.<String[]>emptyList();
		}
		List<String[]> compiled = new ArrayList<String[]>(patterns.size());
		for (String pattern : patterns) {
			String[] segs = toSegments(pattern, true);
			if (segs.length > 0) {
				compiled.add(segs);
			}
		}
		return compiled;
	}

	private static boolean matchesAny(List<String[]> patterns, String[] pathSegments) {
		for (String[] pattern : patterns) {
			if (matchSegments(pattern, pathSegments)) {
				return true;
			}
		}
		return false;
	}

	private static String[] pathSegments(Path relativePath) {
		String[] segments = new String[relativePath.getNameCount()];
		for (int i = 0; i < segments.length; i++) {
			segments[i] = relativePath.getName(i).toString();
		}
		return segments;
	}

	private static String[] toSegments(String raw, boolean isPattern) {
		if (raw == null || raw.isEmpty()) {
			return EMPTY_SEGMENTS;
		}
		String normalized = raw.replace('\\', '/');
		boolean trailingSlash = isPattern && normalized.endsWith("/");
		List<String> segs = new ArrayList<String>();
		for (int start = 0, len = normalized.length(); start < len; ) {
			int slash = normalized.indexOf('/', start);
			int end = (slash < 0) ? len : slash;
			if (end > start) {
				String seg = normalized.substring(start, end);
				boolean dupWildcard = isPattern && "**".equals(seg)
					&& !segs.isEmpty() && "**".equals(segs.get(segs.size() - 1));
				if (!".".equals(seg) && !dupWildcard) {
					segs.add(seg);
				}
			}
			start = (slash < 0) ? len : slash + 1;
		}
		if (trailingSlash && (segs.isEmpty() || !"**".equals(segs.get(segs.size() - 1)))) {
			segs.add("**");
		}
		return segs.isEmpty() ? EMPTY_SEGMENTS : segs.toArray(new String[segs.size()]);
	}

	private static boolean matchSegments(String[] patSegs, String[] pathSegs) {
		int p = 0, t = 0, starIdx = -1, matchIdx = 0;
		while (t < pathSegs.length) {
			if (p < patSegs.length && "**".equals(patSegs[p])) { starIdx = p++; matchIdx = t; }
			else if (p < patSegs.length && matchSegment(patSegs[p], pathSegs[t])) { p++; t++; }
			else if (starIdx != -1) { p = starIdx + 1; t = ++matchIdx; }
			else { return false; }
		}
		while (p < patSegs.length && "**".equals(patSegs[p])) { p++; }
		return p == patSegs.length;
	}

	private static boolean matchSegment(String pattern, String text) {
		int p = 0, t = 0, starIdx = -1, matchIdx = 0, pLen = pattern.length(), tLen = text.length();
		while (t < tLen) {
			if (p < pLen && (pattern.charAt(p) == '?' || pattern.charAt(p) == text.charAt(t))) { p++; t++; }
			else if (p < pLen && pattern.charAt(p) == '*') { starIdx = p++; matchIdx = t; }
			else if (starIdx != -1) { p = starIdx + 1; t = ++matchIdx; }
			else { return false; }
		}
		while (p < pLen && pattern.charAt(p) == '*') { p++; }
		return p == pLen;
	}
}
