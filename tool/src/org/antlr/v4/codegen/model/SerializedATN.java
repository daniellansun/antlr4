/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;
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
		serialized = new ArrayList<String>(raw.length);
		for (int c : raw) {
			String encoded = factory.getTarget().encodeIntAsCharEscape(c == -1 ? Character.MAX_VALUE : c);
			serialized.add(encoded);
		}
		if (factory.getTarget().supportsExactUtf8ATNSegments()) {
			compactSegments = buildExactUtf8Segments(raw, serialized);
		}
		else {
			compactSegments = null;
		}
	}

	private static List<String[]> buildExactUtf8Segments(int[] raw, List<String> encoded) {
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
			String esc = encoded.get(i);
			if (line.length() > 0 && line.length() + esc.length() > COMPACT_LINE_CHARS) {
				lines.add(line.toString());
				line.setLength(0);
			}
			line.append(esc);
			utf8Bytes += charBytes;
		}
		if (line.length() > 0 || lines.isEmpty()) {
			lines.add(line.toString());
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
