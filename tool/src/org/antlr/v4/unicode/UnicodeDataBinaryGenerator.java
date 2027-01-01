/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import com.ibm.icu.lang.UCharacter;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Build-time generator (invoked during Maven {@code process-classes} with
 * {@code <scope>provided</scope>} ICU4J on the compile classpath) producing the
 * deterministic binary resource {@code unicodedata.bin}.
 *
 * <p>Emits two sections under a versioned section-table header:</p>
 * <ul>
 * <li>Section 1 ({@code SECTION_PROPERTIES}): deduplicated,
 * length-prefixed, delta-varint {@link IntervalSet} blobs plus a front-coded
 * ASCII lookup table ({@code ratio = 16}) unifying canonical properties and
 * aliases with exact canonical-over-alias precedence.</li>
 * <li>Section 2 ({@code SECTION_CASE_FOLD_RUNS}): maximal
 * constant-delta ICU 77.1 {@code toLowerCase} and {@code toUpperCase} runs
 * across {@code 0..0x10FFFF} for deterministic cross-JDK
 * {@code caseInsensitive} lexers.</li>
 * </ul>
 *
 * @since 4.13.2.25
 */
public final class UnicodeDataBinaryGenerator {
	private static final int FRONT_CODE_BLOCK_RATIO = 16;

	private UnicodeDataBinaryGenerator() {
	}

	/**
	 * Generates {@code unicodedata.bin} at the output file path given in {@code args[0]}.
	 *
	 * @param args single-element array containing the target output path for {@code unicodedata.bin}
	 * @throws IOException if creating parent directories or writing the output file fails
	 */
	public static void main(String[] args) throws IOException {
		if (args.length != 1) {
			throw new IllegalArgumentException("Usage: UnicodeDataBinaryGenerator <output-unicodedata.bin>");
		}
		Path output = Paths.get(args[0]);
		byte[] bytes = buildBinaryPayload();
		if (Files.isRegularFile(output)
				&& Files.size(output) == bytes.length
				&& Arrays.equals(Files.readAllBytes(output), bytes)) {
			return;
		}
		Path parent = output.getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Files.write(output, bytes);
	}

	/**
	 * Builds binary payload.
	 *
	 * @return the resulting {@code byte[]}
	 */
	static byte[] buildBinaryPayload() {
		byte[] propsSection = buildPropertiesSection();
		byte[] caseFoldSection = buildCaseFoldSection();

		int headerLen = 8 + 2 * 12;
		int propsOffset = headerLen;
		int caseFoldOffset = propsOffset + propsSection.length;

		ByteArrayOutputStream out = new ByteArrayOutputStream(caseFoldOffset + caseFoldSection.length);
		writeIntBE(out, UnicodeData.MAGIC);
		writeShortBE(out, UnicodeData.FORMAT_VERSION);
		writeShortBE(out, 2);

		writeIntBE(out, UnicodeData.SECTION_PROPERTIES);
		writeIntBE(out, propsOffset);
		writeIntBE(out, propsSection.length);

		writeIntBE(out, UnicodeData.SECTION_CASE_FOLD_RUNS);
		writeIntBE(out, caseFoldOffset);
		writeIntBE(out, caseFoldSection.length);

		out.write(propsSection, 0, propsSection.length);
		out.write(caseFoldSection, 0, caseFoldSection.length);
		return out.toByteArray();
	}

	@SuppressWarnings("unchecked")
	private static byte[] buildPropertiesSection() {
		Map<String, Object> props = UnicodeDataTemplateController.getProperties();
		Map<String, IntervalSet> rawRanges = (Map<String, IntervalSet>) props.get("propertyCodePointRanges");
		Map<String, String> rawAliases = (Map<String, String>) props.get("propertyAliases");

		// Deduplicate IntervalSets while preserving deterministic first-seen order.
		Map<List<Interval>, Integer> setIds = new LinkedHashMap<List<Interval>, Integer>();
		List<List<Interval>> uniqueSets = new ArrayList<List<Interval>>();
		Map<String, Integer> canonicalKeyToSetId = new LinkedHashMap<String, Integer>();

		for (Map.Entry<String, IntervalSet> entry : rawRanges.entrySet()) {
			String canonicalKey = entry.getKey().toLowerCase(Locale.ROOT).replace('-', '_');
			List<Interval> intervals = new ArrayList<Interval>(entry.getValue().getIntervals());
			Integer id = setIds.get(intervals);
			if (id == null) {
				id = Integer.valueOf(uniqueSets.size());
				setIds.put(intervals, id);
				uniqueSets.add(intervals);
			}
			canonicalKeyToSetId.put(canonicalKey, id);
		}

		// Unified sorted ASCII key map: insert aliases first, then overwrite with
		// canonical properties so canonical entries win on overlapping keys.
		TreeMap<String, Integer> unified = new TreeMap<String, Integer>();
		for (Map.Entry<String, String> entry : rawAliases.entrySet()) {
			String aliasKey = entry.getKey().toLowerCase(Locale.ROOT).replace('-', '_');
			String targetKey = entry.getValue().toLowerCase(Locale.ROOT).replace('-', '_');
			Integer targetId = canonicalKeyToSetId.get(targetKey);
			if (targetId != null) {
				unified.put(aliasKey, targetId);
			}
		}
		unified.putAll(canonicalKeyToSetId);

		ByteArrayOutputStream out = new ByteArrayOutputStream(140 * 1024);
		writeVarint(out, uniqueSets.size());
		ByteArrayOutputStream blob = new ByteArrayOutputStream(1024);
		for (List<Interval> intervals : uniqueSets) {
			blob.reset();
			writeVarint(blob, intervals.size());
			int prevEnd = 0;
			for (int i = 0; i < intervals.size(); i++) {
				Interval iv = intervals.get(i);
				int deltaStart = i == 0 ? iv.a : (iv.a - prevEnd);
				int span = iv.b - iv.a;
				writeVarint(blob, deltaStart);
				writeVarint(blob, span);
				prevEnd = iv.b;
			}
			byte[] blobBytes = blob.toByteArray();
			writeVarint(out, blobBytes.length);
			out.write(blobBytes, 0, blobBytes.length);
		}

		writeFrontCodedTable(out, unified);
		return out.toByteArray();
	}

	private static void writeFrontCodedTable(ByteArrayOutputStream out, TreeMap<String, Integer> sortedMap) {
		int maxKeyLen = 0;
		for (String k : sortedMap.keySet()) {
			if (k.length() > maxKeyLen) {
				maxKeyLen = k.length();
			}
		}
		int blockCount = (sortedMap.size() + FRONT_CODE_BLOCK_RATIO - 1) / FRONT_CODE_BLOCK_RATIO;
		int[] blockOffsets = new int[blockCount];
		ByteArrayOutputStream payload = new ByteArrayOutputStream(64 * 1024);
		byte[] prevKey = null;
		int idx = 0;
		for (Map.Entry<String, Integer> entry : sortedMap.entrySet()) {
			byte[] keyBytes = entry.getKey().getBytes(StandardCharsets.US_ASCII);
			int val = entry.getValue().intValue();
			if (idx % FRONT_CODE_BLOCK_RATIO == 0) {
				blockOffsets[idx / FRONT_CODE_BLOCK_RATIO] = payload.size();
				writeVarint(payload, keyBytes.length);
				payload.write(keyBytes, 0, keyBytes.length);
				writeVarint(payload, val);
			}
			else {
				int lcp = commonPrefixLength(prevKey, keyBytes);
				int suffixLen = keyBytes.length - lcp;
				writeVarint(payload, lcp);
				writeVarint(payload, suffixLen);
				payload.write(keyBytes, lcp, suffixLen);
				writeVarint(payload, val);
			}
			prevKey = keyBytes;
			idx++;
		}
		byte[] payloadBytes = payload.toByteArray();
		writeVarint(out, sortedMap.size());
		writeVarint(out, FRONT_CODE_BLOCK_RATIO);
		writeVarint(out, maxKeyLen);
		writeVarint(out, payloadBytes.length);
		out.write(payloadBytes, 0, payloadBytes.length);
		int prevBlockOff = 0;
		for (int b = 0; b < blockCount; b++) {
			int delta = (b == 0) ? blockOffsets[b] : (blockOffsets[b] - prevBlockOff);
			writeVarint(out, delta);
			prevBlockOff = blockOffsets[b];
		}
	}

	private static byte[] buildCaseFoldSection() {
		ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
		writeCaseRuns(out, true);
		writeCaseRuns(out, false);
		return out.toByteArray();
	}

	private static void writeCaseRuns(ByteArrayOutputStream out, boolean toLower) {
		List<int[]> runs = new ArrayList<int[]>(700);
		int runStart = -1;
		int runEnd = -1;
		int runDelta = 0;

		for (int cp = 0; cp <= Character.MAX_CODE_POINT; cp++) {
			int mapped = toLower ? UCharacter.toLowerCase(cp) : UCharacter.toUpperCase(cp);
			int delta = mapped - cp;
			if (delta == 0) {
				if (runStart >= 0) {
					runs.add(new int[] { runStart, runEnd, runDelta });
					runStart = -1;
				}
				continue;
			}
			if (runStart >= 0 && cp == runEnd + 1 && delta == runDelta) {
				runEnd = cp;
			}
			else {
				if (runStart >= 0) {
					runs.add(new int[] { runStart, runEnd, runDelta });
				}
				runStart = cp;
				runEnd = cp;
				runDelta = delta;
			}
		}
		if (runStart >= 0) {
			runs.add(new int[] { runStart, runEnd, runDelta });
		}

		writeVarint(out, runs.size());
		int prevEnd = 0;
		for (int i = 0; i < runs.size(); i++) {
			int[] run = runs.get(i);
			int deltaStart = i == 0 ? run[0] : (run[0] - prevEnd);
			int span = run[1] - run[0];
			int zigzag = (run[2] << 1) ^ (run[2] >> 31);
			writeVarint(out, deltaStart);
			writeVarint(out, span);
			writeVarint(out, zigzag);
			prevEnd = run[1];
		}
	}

	private static int commonPrefixLength(byte[] a, byte[] b) {
		int limit = Math.min(a.length, b.length);
		int i = 0;
		while (i < limit && a[i] == b[i]) {
			i++;
		}
		return i;
	}

	private static void writeVarint(ByteArrayOutputStream out, int value) {
		int v = value;
		while ((v & ~0x7F) != 0) {
			out.write((v & 0x7F) | 0x80);
			v >>>= 7;
		}
		out.write(v);
	}

	private static void writeIntBE(ByteArrayOutputStream out, int v) {
		out.write((v >>> 24) & 0xFF);
		out.write((v >>> 16) & 0xFF);
		out.write((v >>> 8) & 0xFF);
		out.write(v & 0xFF);
	}

	private static void writeShortBE(ByteArrayOutputStream out, int v) {
		out.write((v >>> 8) & 0xFF);
		out.write(v & 0xFF);
	}
}
