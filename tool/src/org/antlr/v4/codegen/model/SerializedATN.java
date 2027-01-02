/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.tool.ATNSerializationCache;

import java.util.ArrayList;
import java.util.List;

/**
 * Codegen AST node holding the serialized ATN as target character escapes.
 * This class does not write source text; templates render {@link #serialized}
 * or the segment arrays.
 */
public class SerializedATN extends OutputModelObject {
	private static final String[] EMPTY_STRING_ARRAY = new String[0];
	/** JVM classfile CONSTANT_Utf8 byte limit. */
	private static final int MAX_MODIFIED_UTF8_BYTES = 65535;
	/** Target source character width per concatenated string literal line in compact ATN output. */
	private static final int COMPACT_LINE_CHARS = 4096;
	private static final char[] LOWER_HEX = "0123456789abcdef".toCharArray();
	private static final char[][] JAVA_ASCII_ESCAPES = buildJavaAsciiEscapes();

	private static char[][] buildJavaAsciiEscapes() {
		char[][] table = new char[128][];
		for (int v = 0; v < 128; v++) {
			if (v >= 0x20 && v < 127 && (!Character.isDigit(v) || v == '8' || v == '9')) {
				table[v] = new char[] { (char) v };
			}
			else {
				table[v] = ("\\" + Integer.toOctalString(v)).toCharArray();
			}
		}
		table['\n'] = new char[] { '\\', 'n' };
		table['\r'] = new char[] { '\\', 'r' };
		table['\t'] = new char[] { '\\', 't' };
		table['\b'] = new char[] { '\\', 'b' };
		table['\f'] = new char[] { '\\', 'f' };
		table['\\'] = new char[] { '\\', '\\' };
		table['\''] = new char[] { '\\', '\'' };
		table['"'] = new char[] { '\\', '"' };
		return table;
	}

	// TODO: make this into a kind of decl or multiple?
	/**
	 * Encoded ATN integers, one target character escape per serialized value.
	 */
	public List<String> serialized;
	private final List<String[]> compactSegments;

	/**
	 * Serializes {@code atn} and encodes each value with the target's character escape.
	 * When the target supports exact UTF-8 segments, also builds those segments.
	 *
	 * @param factory output-model factory building this node
	 * @param atn ATN to serialize
	 * @param ruleNames rule names passed to the serializer
	 */
	public SerializedATN(OutputModelFactory factory, ATN atn, List<String> ruleNames) {
		super(factory);
		int[] raw = ATNSerializationCache.getSerializedArray(factory != null ? factory.getGrammar() : null, atn, ruleNames);
		org.antlr.v4.codegen.Target target = factory.getTarget();
		if (target.supportsExactUtf8ATNSegments()) {
			compactSegments = buildExactUtf8Segments(raw, target);
			serialized = new LazyEncodedATNList(raw, target);
		}
		else {
			List<String> encoded = new ArrayList<String>(raw.length);
			for (int c : raw) {
				encoded.add(target.encodeIntAsCharEscape(c == -1 ? Character.MAX_VALUE : c));
			}
			serialized = encoded;
			compactSegments = null;
		}
	}

	private static final class LazyEncodedATNList extends java.util.AbstractList<String> implements java.util.RandomAccess {
		private final int[] raw;
		private final org.antlr.v4.codegen.Target target;

		LazyEncodedATNList(int[] raw, org.antlr.v4.codegen.Target target) {
			this.raw = raw;
			this.target = target;
		}

		@Override
		public String get(int index) {
			int c = raw[index];
			return target.encodeIntAsCharEscape(c == -1 ? Character.MAX_VALUE : c);
		}

		@Override
		public int size() {
			return raw.length;
		}
	}

	private static List<String[]> buildExactUtf8Segments(int[] raw, org.antlr.v4.codegen.Target target) {
		if (target.getClass() == JavaTarget.class) {
			return buildExactUtf8SegmentsJava(raw);
		}
		List<String[]> segments = new ArrayList<String[]>();
		List<String> lines = new ArrayList<String>();
		StringBuilder line = new StringBuilder(COMPACT_LINE_CHARS + 16);
		int utf8Bytes = 0;

		for (int i = 0; i < raw.length; i++) {
			int v = raw[i] == -1 ? Character.MAX_VALUE : raw[i];
			int charBytes = v == 0 ? 2 : (v <= 0x7F ? 1 : (v <= 0x7FF ? 2 : 3));
			if (utf8Bytes + charBytes > MAX_MODIFIED_UTF8_BYTES) {
				if (line.length() > 0) {
					lines.add(line.toString());
					line.setLength(0);
				}
				segments.add(lines.toArray(EMPTY_STRING_ARRAY));
				lines.clear();
				utf8Bytes = 0;
			}
			int beforeLen = line.length();
			target.appendIntAsCharEscape(line, v);
			if (beforeLen > 0 && line.length() > COMPACT_LINE_CHARS) {
				String esc = line.substring(beforeLen);
				line.setLength(beforeLen);
				lines.add(line.toString());
				line.setLength(0);
				line.append(esc);
			}
			utf8Bytes += charBytes;
		}
		if (line.length() > 0 || lines.isEmpty()) {
			lines.add(line.toString());
		}
		segments.add(lines.toArray(EMPTY_STRING_ARRAY));
		return segments;
	}

	private static List<String[]> buildExactUtf8SegmentsJava(int[] raw) {
		List<String[]> segments = new ArrayList<String[]>();
		List<String> lines = new ArrayList<String>();
		char[] buf = new char[COMPACT_LINE_CHARS + 8];
		int pos = 0;
		int utf8Bytes = 0;
		final char[][] asciiEsc = JAVA_ASCII_ESCAPES;
		final char[] hex = LOWER_HEX;

		for (int i = 0; i < raw.length; i++) {
			int v = raw[i] == -1 ? Character.MAX_VALUE : raw[i];
			if (v < Character.MIN_VALUE || v > Character.MAX_VALUE) {
				throw new IllegalArgumentException("Cannot encode the specified value: " + v);
			}
			int charBytes = v == 0 ? 2 : (v <= 0x7F ? 1 : (v <= 0x7FF ? 2 : 3));
			if (utf8Bytes + charBytes > MAX_MODIFIED_UTF8_BYTES) {
				if (pos > 0) {
					lines.add(new String(buf, 0, pos));
					pos = 0;
				}
				segments.add(lines.toArray(EMPTY_STRING_ARRAY));
				lines.clear();
				utf8Bytes = 0;
			}
			if (v <= 127) {
				char[] esc = asciiEsc[v];
				int escLen = esc.length;
				if (pos > 0 && pos + escLen > COMPACT_LINE_CHARS) {
					lines.add(new String(buf, 0, pos));
					pos = 0;
				}
				if (escLen == 1) {
					buf[pos++] = esc[0];
				}
				else {
					System.arraycopy(esc, 0, buf, pos, escLen);
					pos += escLen;
				}
			}
			else {
				if (pos > 0 && pos + 6 > COMPACT_LINE_CHARS) {
					lines.add(new String(buf, 0, pos));
					pos = 0;
				}
				buf[pos++] = '\\';
				buf[pos++] = 'u';
				buf[pos++] = hex[(v >>> 12) & 0xF];
				buf[pos++] = hex[(v >>> 8) & 0xF];
				buf[pos++] = hex[(v >>> 4) & 0xF];
				buf[pos++] = hex[v & 0xF];
			}
			utf8Bytes += charBytes;
		}
		if (pos > 0 || lines.isEmpty()) {
			lines.add(new String(buf, 0, pos));
		}
		segments.add(lines.toArray(EMPTY_STRING_ARRAY));
		return segments;
	}

	/**
	 * Returns exact Modified-UTF-8 segmented ATN string literal lines when
	 * {@link org.antlr.v4.codegen.Target#supportsExactUtf8ATNSegments()} is
	 * enabled, or {@code null} otherwise.
	 *
	 * @return segmented literal lines, or {@code null} when exact segments are disabled
	 */
	public List<String[]> getCompactSegments() {
		return compactSegments;
	}

	/**
	 * Splits {@link #serialized} into segments no longer than the target's
	 * serialized-ATN segment limit.
	 *
	 * @return encoded escapes grouped into segments
	 */
	public String[][] getSegments() {
		List<String[]> segments = new ArrayList<String[]>();
		int segmentLimit = factory.getTarget().getSerializedATNSegmentLimit();
		for (int i = 0; i < serialized.size(); i += segmentLimit) {
			List<String> currentSegment = serialized.subList(i, Math.min(i + segmentLimit, serialized.size()));
			segments.add(currentSegment.toArray(EMPTY_STRING_ARRAY));
		}

		return segments.toArray(new String[segments.size()][]);
	}
}
