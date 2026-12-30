/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Static helpers for text, files, and small collections.
 */
public class Utils {
	private static final int MAX_ARRAY_SIZE = Integer.MAX_VALUE - 8;

	/**
	 * Joins {@code iter} with {@code separator} between elements.
	 *
	 * @param iter values to join
	 * @param separator text placed between values
	 * @return the joined text
	 */
	public static String join(Iterable<?> iter, String separator) {
		return join(iter.iterator(), separator);
	}

	/**
	 * Joins {@code array} with {@code separator} between elements.
	 *
	 * @param array values to join
	 * @param separator text placed between values
	 * @param <T> element type
	 * @return the joined text
	 */
	public static <T> String join(T[] array, String separator) {
		int len = array.length;
		if (len == 0) {
			return "";
		}
		if (array instanceof String[]) {
			return joinStrings((String[]) array, separator);
		}
		StringBuilder buf = new StringBuilder();
		buf.append(array[0]);
		for (int i = 1; i < len; i++) {
			buf.append(separator);
			buf.append(array[i]);
		}
		return buf.toString();
	}

	private static String joinStrings(String[] sa, String separator) {
		int len = sa.length;
		if (len == 1) {
			return sa[0] != null ? sa[0] : "null";
		}
		int sepLen = separator != null ? separator.length() : 4;
		long totalLen = (long) (len - 1) * sepLen;
		for (int i = 0; i < len && totalLen <= MAX_ARRAY_SIZE; i++) {
			String s = sa[i];
			totalLen += s != null ? s.length() : 4;
		}
		StringBuilder buf = new StringBuilder(totalLen <= MAX_ARRAY_SIZE ? (int) totalLen : 16);
		buf.append(sa[0]);
		for (int i = 1; i < len; i++) {
			buf.append(separator);
			buf.append(sa[i]);
		}
		return buf.toString();
	}

    // Seriously: why isn't this built in to java? ugh!
    /**
     * Joins the remaining values of {@code iter} with {@code separator} between them.
     *
     * @param iter iterator positioned at the first value to include
     * @param separator text placed between values
     * @param <T> element type
     * @return the joined text, or an empty string when {@code iter} is exhausted
     */
    public static <T> String join(Iterator<T> iter, String separator) {
        StringBuilder buf = new StringBuilder();
        while ( iter.hasNext() ) {
            buf.append(iter.next());
            if ( iter.hasNext() ) {
                buf.append(separator);
            }
        }
        return buf.toString();
    }

	/**
	 * Returns {@code true} when {@code x} and {@code y} are the same reference
	 * or {@code x.equals(y)}. A {@code null} argument equals only another {@code null}.
	 *
	 * @param x first object
	 * @param y second object
	 * @return {@code true} when the objects are equal
	 */
	public static boolean equals(Object x, Object y) {
		if (x == y) {
			return true;
		}

		if (x == null || y == null) {
			return false;
		}

		return x.equals(y);
	}

	/**
	 * Counts non-null elements of {@code data}.
	 *
	 * @param data array to scan, or {@code null}
	 * @return the number of non-null elements, or {@code 0} when {@code data} is {@code null}
	 */
	public static int numNonnull(Object[] data) {
		int n = 0;
		if ( data == null ) return n;
		for (Object o : data) {
			if ( o!=null ) n++;
		}
		return n;
	}

	/**
	 * Removes every occurrence of {@code value} from {@code data}.
	 * Does nothing when {@code data} is {@code null}.
	 *
	 * @param data collection to update
	 * @param value value to remove
	 * @param <T> element type
	 */
	public  static <T> void removeAllElements(Collection<T> data, T value) {
		if ( data==null ) return;
		while ( data.contains(value) ) data.remove(value);
	}

	/**
	 * Replaces tab, newline, and carriage return in {@code s}.
	 * Spaces become U+00B7 when {@code escapeSpaces} is set.
	 *
	 * @param s text to escape
	 * @param escapeSpaces whether to replace spaces
	 * @return the escaped text
	 */
	public static String escapeWhitespace(String s, boolean escapeSpaces) {
		StringBuilder buf = new StringBuilder();
		for (char c : s.toCharArray()) {
			if ( c==' ' && escapeSpaces ) buf.append('\u00B7');
			else if ( c=='\t' ) buf.append("\\t");
			else if ( c=='\n' ) buf.append("\\n");
			else if ( c=='\r' ) buf.append("\\r");
			else buf.append(c);
		}
		return buf.toString();
	}

	/**
	 * Writes {@code content} to {@code file}, replacing any existing bytes.
	 *
	 * @param file file to write
	 * @param content bytes to write
	 * @throws IOException when the file cannot be written
	 */
	public static void writeFile(@NotNull File file, @NotNull byte[] content) throws IOException {
		try (FileOutputStream fos = new FileOutputStream(file)) {
			fos.write(content);
		}
	}

	/**
	 * Writes {@code content} to {@code fileName} with the platform default charset.
	 *
	 * @param fileName path to write
	 * @param content text to write
	 * @throws IOException when the file cannot be written
	 */
	public static void writeFile(@NotNull String fileName, @NotNull String content) throws IOException {
		writeFile(fileName, content, null);
	}

	/**
	 * Writes {@code content} to {@code fileName}. A {@code null} {@code encoding}
	 * uses the platform default charset.
	 *
	 * @param fileName path to write
	 * @param content text to write
	 * @param encoding charset name, or {@code null}
	 * @throws IOException when the file cannot be written
	 */
	public static void writeFile(@NotNull String fileName, @NotNull String content, @Nullable String encoding) throws IOException {
		File f = new File(fileName);
		FileOutputStream fos = new FileOutputStream(f);
		OutputStreamWriter osw;
		if (encoding != null) {
			osw = new OutputStreamWriter(fos, encoding);
		}
		else {
			osw = new OutputStreamWriter(fos);
		}

		try {
			osw.write(content);
		}
		finally {
			osw.close();
		}
	}

	/**
	 * Reads {@code fileName} with the platform default charset.
	 *
	 * @param fileName path to read
	 * @return the file contents
	 * @throws IOException when the file cannot be read or is too large
	 */
	@NotNull
	public static char[] readFile(@NotNull String fileName) throws IOException {
		return readFile(fileName, null);
	}

	/**
	 * Reads {@code fileName}. A {@code null} {@code encoding} uses the platform
	 * default charset.
	 *
	 * @param fileName path to read
	 * @param encoding charset name, or {@code null}
	 * @return the file contents
	 * @throws IOException when the file cannot be read or is too large
	 */
	@NotNull
	public static char[] readFile(@NotNull String fileName, @Nullable String encoding) throws IOException {
		File f = new File(fileName);
		int initialCap = checkedInitialCapacity(f.length());
		try (FileInputStream fis = new FileInputStream(f);
			 InputStreamReader isr = encoding != null
				 ? new InputStreamReader(fis, encoding)
				 : new InputStreamReader(fis)) {
			return readAllChars(isr, initialCap);
		}
	}

	static int checkedInitialCapacity(long fileLen) throws IOException {
		if (fileLen > MAX_ARRAY_SIZE) {
			throw new IOException("File too large: " + fileLen);
		}
		return (int) Math.max(fileLen, 0L);
	}

	@NotNull
	static char[] readAllChars(@NotNull Reader reader, int initialCap) throws IOException {
		char[] data = new char[initialCap];
		int total = 0;
		while (true) {
			if (total == data.length) {
				int ch = reader.read();
				if (ch == -1) {
					break;
				}
				int nextCap = growCharBuffer(data.length, total);
				data = Arrays.copyOf(data, nextCap);
				data[total++] = (char) ch;
				continue;
			}
			int n = reader.read(data, total, data.length - total);
			if (n == -1) {
				break;
			}
			total += n;
		}
		return total == data.length ? data : Arrays.copyOf(data, total);
	}

	static int growCharBuffer(int currentLen, int total) {
		if (total >= MAX_ARRAY_SIZE) {
			throw new OutOfMemoryError("File content exceeds maximum char array size");
		}
		int extra = currentLen == 0 ? 256 : Math.max(1, currentLen >>> 1);
		long nextLen = (long) currentLen + extra;
		return (int) Math.min(nextLen, (long) MAX_ARRAY_SIZE);
	}

	/**
	 * Removes elements of {@code list} for which {@code predicate} returns {@code true},
	 * keeping the relative order of the rest.
	 *
	 * @param list list to update
	 * @param predicate test that selects elements to remove
	 * @param <T> element type
	 */
	public static <T> void removeAll(@NotNull List<T> list, @NotNull Predicate<? super T> predicate) {
		int j = 0;
		for (int i = 0; i < list.size(); i++) {
			T item = list.get(i);
			if (!predicate.eval(item)) {
				if (j != i) {
					list.set(j, item);
				}

				j++;
			}
		}

		if (j < list.size()) {
			list.subList(j, list.size()).clear();
		}
	}

	/**
	 * Removes elements of {@code iterable} for which {@code predicate} returns {@code true}.
	 * A {@link List} is updated in place; any other iterable is updated through its iterator.
	 *
	 * @param iterable collection to update
	 * @param predicate test that selects elements to remove
	 * @param <T> element type
	 */
	public static <T> void removeAll(@NotNull Iterable<T> iterable, @NotNull Predicate<? super T> predicate) {
		if (iterable instanceof List<?>) {
			removeAll((List<T>)iterable, predicate);
			return;
		}

		for (Iterator<T> iterator = iterable.iterator(); iterator.hasNext(); ) {
			T item = iterator.next();
			if (predicate.eval(item)) {
				iterator.remove();
			}
		}
	}

	/**
	 * Convert array of strings to string&rarr;index map. Useful for
	 * converting rulenames to name&rarr;ruleindex map.
	 *
	 * @param keys names stored as map keys; the value is the array index
	 * @return a map from each name to its index
	 */
	public static Map<String, Integer> toMap(String[] keys) {
		Map<String, Integer> m = new HashMap<>();
		for (int i=0; i<keys.length; i++) {
			m.put(keys[i], i);
		}
		return m;
	}

	/**
	 * Convert the list to a UTF-16 encoded char array. If all values are less
	 * than the 0xFFFF 16-bit code point limit then this is just a char array
	 * of 16-bit char as usual. For values in the supplementary range, encode
	 * them as two UTF-16 code units.
	 *
	 * @param data code points to encode
	 * @return the UTF-16 array, or {@code null} when {@code data} is {@code null}
	 */
	public static char[] toCharArray(IntegerList data) {
		if ( data==null ) return null;
		return data.toCharArray();
	}

	/**
	 * Copies each set bit of {@code bits} into an {@link IntervalSet}.
	 *
	 * @param bits bits to copy
	 * @return the set of bit indexes that were set
	 * @since 4.5
	 */
	@NotNull
	public static IntervalSet toSet(@NotNull BitSet bits) {
		IntervalSet s = new IntervalSet();
		int i = bits.nextSetBit(0);
		while ( i >= 0 ) {
			s.add(i);
			i = bits.nextSetBit(i+1);
		}
		return s;
	}

	/**
	 * Expands tab characters ({@code '\t'}) in {@code s} to spaces aligned on
	 * {@code tabSize}-column stops.
	 *
	 * @param s input string, or {@code null}
	 * @param tabSize positive tab stop width
	 * @return string with tabs expanded, or {@code null} if {@code s} is {@code null}
	 * @throws IllegalArgumentException if {@code tabSize <= 0}
	 * @since 4.13.2.25
	 */
	@Nullable
	public static String expandTabs(@Nullable String s, int tabSize) {
		if (tabSize <= 0) {
			throw new IllegalArgumentException("tabSize must be positive: " + tabSize);
		}
		if (s == null || s.indexOf('\t') < 0) {
			return s;
		}
		StringBuilder buf = new StringBuilder(s.length());
		int col = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '\n':
					col = 0;
					buf.append(c);
					break;
				case '\t':
					int n = tabSize - (col % tabSize);
					col += n;
					for (int sp = 0; sp < n; sp++) {
						buf.append(' ');
					}
					break;
				default:
					col++;
					buf.append(c);
					break;
			}
		}
		return buf.toString();
	}

	/**
	 * Returns a string containing {@code n} ASCII space characters.
	 *
	 * @param n number of spaces (non-positive returns {@code ""})
	 * @return {@code n} spaces
	 * @since 4.13.2.25
	 */
	@NotNull
	public static String spaces(int n) {
		return sequence(n, " ");
	}

	/**
	 * Returns a string containing {@code n} newline characters ({@code '\n'}).
	 *
	 * @param n number of newlines (non-positive returns {@code ""})
	 * @return {@code n} newlines
	 * @since 4.13.2.25
	 */
	@NotNull
	public static String newlines(int n) {
		return sequence(n, "\n");
	}

	/**
	 * Returns {@code s} repeated {@code n} times.
	 *
	 * @param n repetition count (non-positive returns {@code ""})
	 * @param s string to repeat
	 * @return repeated string
	 * @throws OutOfMemoryError if {@code (long) n * s.length()} exceeds VM array limits
	 * @since 4.13.2.25
	 */
	@NotNull
	public static String sequence(int n, @NotNull String s) {
		if (n <= 0 || s.isEmpty()) {
			return "";
		}
		long cap = (long) n * s.length();
		if (cap > Integer.MAX_VALUE - 8) {
			throw new OutOfMemoryError("Requested sequence length exceeds VM limit");
		}
		StringBuilder buf = new StringBuilder((int) cap);
		for (int sp = 0; sp < n; sp++) {
			buf.append(s);
		}
		return buf.toString();
	}

	/**
	 * Counts occurrences of character {@code x} in {@code s}.
	 *
	 * @param s string to scan, or {@code null}
	 * @param x target character
	 * @return number of occurrences of {@code x} in {@code s} ({@code 0} if {@code s} is {@code null})
	 * @since 4.13.2.25
	 */
	public static int count(@Nullable String s, char x) {
		if (s == null) {
			return 0;
		}
		int n = 0;
		for (int i = 0; i < s.length(); i++) {
			if (s.charAt(i) == x) {
				n++;
			}
		}
		return n;
	}

	/**
	 * Unpacks a NUL-delimited ({@code '\0'}) recognizer metadata string into a
	 * {@code String[]} where empty segments represent {@code null} entries.
	 * Used by generated Java recognizers to compact {@code ruleNames},
	 * {@code _LITERAL_NAMES}, and {@code _SYMBOLIC_NAMES} bytecode.
	 *
	 * @param packed NUL-delimited name table, or empty string for an empty array
	 * @return unpacked array preserving exact {@code null} slots
	 * @since 4.13.2.20
	 */
	@NotNull
	public static String[] unpackNames(@NotNull String packed) {
		final int len = packed.length();
		if (len == 0) {
			return new String[0];
		}
		int count = 1;
		for (int i = 0; i < len; i++) {
			if (packed.charAt(i) == '\0') {
				count++;
			}
		}
		String[] result = new String[count];
		int start = 0;
		int idx = 0;
		for (int i = 0; i < len; i++) {
			if (packed.charAt(i) == '\0') {
				result[idx++] = i > start ? packed.substring(start, i) : null;
				start = i + 1;
			}
		}
		result[idx] = len > start ? packed.substring(start, len) : null;
		return result;
	}
}
