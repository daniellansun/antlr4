/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.misc;

import org.antlr.v4.runtime.misc.Func1;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Predicate;
import org.antlr.v4.tool.ast.GrammarAST;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** General collection, file, string, and reflection utility helpers for the ANTLR tool. */
public class Utils {
	/**
	 * Integer pool MAX value of this utils.
	 */
	public static final int INTEGER_POOL_MAX_VALUE = 1000;

	/**
	 * Ints of this utils.
	 */
	static Integer[] ints = new Integer[INTEGER_POOL_MAX_VALUE+1];

    /**
     * Strips file extension.
     *
     * @param name the name
     * @return the resulting {@code String}
     */
    public static String stripFileExtension(String name) {
        if ( name==null ) return null;
        int lastDot = name.lastIndexOf('.');
        if ( lastDot<0 ) return name;
        return name.substring(0, lastDot);
    }

	/**
	 * Extracts the final file or directory name component from {@code path}
	 * independently of the host operating system.
	 *
	 * <p>Handles both {@code '/'} and {@code '\\'} separators and Windows drive
	 * prefixes (such as {@code "C:Expr.g4"} and {@code "C:\\dir\\Expr.g4"}).
	 * Returns {@code ""} for empty strings and root-only paths ({@code "/"},
	 * {@code "\\"}, {@code "//"}, {@code "C:"}, {@code "C:/"}, {@code "C:\\"}).</p>
	 *
	 * @param path path string to extract the leaf name from, or {@code null}
	 * @return the leaf file/directory name, {@code ""} for root-only/empty
	 *         paths, or {@code null} when {@code path} is {@code null}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static String extractFileName(@Nullable String path) {
		if (path == null) {
			return null;
		}
		int end = path.length();
		while (end > 0 && isPathSeparator(path.charAt(end - 1))) {
			end--;
		}
		if (end == 0) {
			return "";
		}
		int start = 0;
		if (hasAsciiDrivePrefix(path, end)) {
			if (end == 2) {
				return "";
			}
			start = 2;
		}
		int lastSep = lastPathSeparator(path, start, end);
		if (lastSep >= start) {
			return path.substring(lastSep + 1, end);
		}
		if (start == 0 && end == path.length()) {
			return path;
		}
		return path.substring(start, end);
	}

	private static boolean isPathSeparator(char c) {
		return c == '/' || c == '\\';
	}

	private static boolean hasAsciiDrivePrefix(String path, int end) {
		if (end < 2 || path.charAt(1) != ':') {
			return false;
		}
		char c = path.charAt(0);
		return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
	}

	private static int lastPathSeparator(String path, int start, int end) {
		for (int i = end - 1; i >= start; i--) {
			if (isPathSeparator(path.charAt(i))) {
				return i;
			}
		}
		return -1;
	}

	/**
	 * Joins the values, separated by {@code separator}.
	 *
	 * @param a the {@code Object} value
	 * @param separator the separator
	 * @return the resulting {@code String}
	 */
	public static String join(Object[] a, String separator) {
		StringBuilder buf = new StringBuilder();
		for (int i=0; i<a.length; i++) {
			Object o = a[i];
			buf.append(o.toString());
			if ( (i+1)<a.length ) {
				buf.append(separator);
			}
		}
		return buf.toString();
	}

	/**
	 * Orders lines in string.
	 *
	 * @param s the text
	 * @return the resulting {@code String}
	 */
	public static String sortLinesInString(String s) {
		String lines[] = s.split("\n");
		Arrays.sort(lines);
		String[] linesL = lines;
		StringBuilder buf = new StringBuilder();
		for (String l : linesL) {
			buf.append(l);
			buf.append('\n');
		}
		return buf.toString();
	}

	/**
	 * Returns the string form of each node in {@code nodes}.
	 *
	 * @param nodes nodes to highlight or collect
	 * @return the string form of each node in {@code nodes}
	 */
	public static <T extends GrammarAST> List<String> nodesToStrings(List<T> nodes) {
		if ( nodes == null ) return null;
		List<String> a = new ArrayList<String>();
		for (T t : nodes) a.add(t.getText());
		return a;
	}

//	public static <T> List<T> list(T... values) {
//		List<T> x = new ArrayList<T>(values.length);
//		for (T v : values) {
//			if ( v!=null ) x.add(v);
//		}
//		return x;
//	}

	/**
	 * Returns {@code s} with an upper-case first character.
	 *
	 * @param s the text
	 * @return {@code s} with an upper-case first character
	 */
	public static String capitalize(String s) {
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}

	/**
	 * Returns {@code s} with a lower-case first character.
	 *
	 * @param s the text
	 * @return {@code s} with a lower-case first character
	 */
	public static String decapitalize(String s) {
		return Character.toLowerCase(s.charAt(0)) + s.substring(1);
	}

	/** apply methodName to list and return list of results. method has
	 *  no args.  This pulls data out of a list essentially.
	 *
	 * @param list the list
	 * @param selector the selector
	 * @return {@code selector} applied to each element of {@code list}
	 */
	public static <From,To> List<To> select(List<From> list, Func1<From, To> selector) {
		if ( list==null ) return null;
		List<To> b = new ArrayList<To>();
		for (From f : list) {
			b.add(selector.eval(f));
		}
		return b;
	}

	/** Find exact object type or subclass of cl in list
	 *
	 * @param ops the ops
	 * @param cl the {@code Class} value
	 * @return the first element of {@code elems} that is an instance of {@code cl}, or {@code null}
	 */
	public static <T> T find(List<?> ops, Class<T> cl) {
		for (Object o : ops) {
			if ( cl.isInstance(o) ) return cl.cast(o);
//			if ( o.getClass() == cl ) return o;
		}
		return null;
	}

	/**
	 * Returns the index of the first element accepted by {@code pred}, or -1.
	 *
	 * @param elems the elems
	 * @param match the match
	 * @return the index of the first element accepted by {@code pred}, or -1
	 */
	public static <T> int indexOf(List<? extends T> elems, Predicate<? super T> match) {
		for (int i=0; i<elems.size(); i++) {
			if ( match.eval(elems.get(i)) ) return i;
		}
		return -1;
	}

	/**
	 * Returns the index of the last element accepted by {@code pred}, or -1.
	 *
	 * @param elems the elems
	 * @param match the match
	 * @return the index of the last element accepted by {@code pred}, or -1
	 */
	public static <T> int lastIndexOf(List<? extends T> elems, Predicate<? super T> match) {
		for (int i=elems.size()-1; i>=0; i--) {
			if ( match.eval(elems.get(i)) ) return i;
		}
		return -1;
	}

	/**
	 * Sets the size.
	 *
	 * @param list the list
	 * @param size the size
	 */
	public static void setSize(List<?> list, int size) {
		if (size < list.size()) {
			list.subList(size, list.size()).clear();
		}
		else {
			while (size > list.size()) {
				list.add(null);
			}
		}
	}

	/**
	 * Returns the list mapped to {@code key}, creating and inserting an empty
	 * {@link ArrayList} if no mapping exists (without triggering
	 * {@code invokedynamic} lambda bootstrap on cold JDK 8 runs).
	 *
	 * @param map the backing map
	 * @param key the lookup key
	 * @param <K> the key type
	 * @param <V> the element type
	 * @return the existing or newly inserted list
	 * @since 4.13.2.24
	 */
	public static <K, V> List<V> getOrCreateList(Map<K, List<V>> map, K key) {
		List<V> list = map.get(key);
		if (list == null) {
			list = new ArrayList<V>();
			map.put(key, list);
		}
		return list;
	}

	/**
	 * Returns the set mapped to {@code key}, creating and inserting an empty
	 * {@link HashSet} if no mapping exists (without triggering
	 * {@code invokedynamic} lambda bootstrap on cold JDK 8 runs).
	 *
	 * @param map the backing map
	 * @param key the lookup key
	 * @param <K> the key type
	 * @param <V> the element type
	 * @return the existing or newly inserted set
	 * @since 4.13.2.24
	 */
	public static <K, V> Set<V> getOrCreateSet(Map<K, Set<V>> map, K key) {
		Set<V> set = map.get(key);
		if (set == null) {
			set = new HashSet<V>();
			map.put(key, set);
		}
		return set;
	}

	/**
	 * Writes {@code bytes} to {@code output} only if {@code output} does not
	 * already exist as a regular file with byte-identical contents, creating
	 * any missing parent directories before writing.
	 *
	 * <p>Skipping byte-identical rewrites preserves the target file's existing
	 * modification timestamp so downstream incremental build checks avoid
	 * unnecessary rebuilds.</p>
	 *
	 * @param output target file path to write
	 * @param bytes byte payload to persist
	 * @return {@code true} if the file was written, or {@code false} if an
	 *         existing regular file already contained identical bytes
	 * @throws IOException if inspecting the existing file, creating parent
	 *         directories, or writing {@code output} fails
	 * @throws NullPointerException if {@code output} or {@code bytes} is {@code null}
	 * @since 4.13.2.25
	 */
	public static boolean writeIfChanged(Path output, byte[] bytes) throws IOException {
		Objects.requireNonNull(output, "output");
		Objects.requireNonNull(bytes, "bytes");
		if (Files.isRegularFile(output)
				&& Files.size(output) == bytes.length
				&& Arrays.equals(Files.readAllBytes(output), bytes)) {
			return false;
		}
		Path parent = output.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Files.write(output, bytes);
		return true;
	}

}
