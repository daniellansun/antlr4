/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Targeted tests for {@link FrontCodedAsciiTable}'s zero-allocation 3-way LCP
 * block scan and constructor strict-order / maximal-LCP validation.
 */
public class TestFrontCodedAsciiTableLcp {

	private static void writeVarint(ByteArrayOutputStream out, int v) {
		while ((v & ~0x7F) != 0) {
			out.write((v & 0x7F) | 0x80);
			v >>>= 7;
		}
		out.write(v);
	}

	private static byte[] buildTable(int blockRatio, String[] keys, int[] vals, int[] customLcps) {
		ByteArrayOutputStream payload = new ByteArrayOutputStream();
		int maxLen = 0;
		for (String k : keys) {
			if (k.length() > maxLen) {
				maxLen = k.length();
			}
		}
		for (int i = 0; i < keys.length; i++) {
			byte[] kb = keys[i].getBytes(StandardCharsets.US_ASCII);
			if (i % blockRatio == 0) {
				writeVarint(payload, kb.length);
				payload.write(kb, 0, kb.length);
				writeVarint(payload, vals[i]);
			}
			else {
				int lcp;
				if (customLcps != null) {
					lcp = customLcps[i];
				}
				else {
					byte[] prev = keys[i - 1].getBytes(StandardCharsets.US_ASCII);
					int lim = Math.min(prev.length, kb.length);
					lcp = 0;
					while (lcp < lim && prev[lcp] == kb[lcp]) {
						lcp++;
					}
				}
				int suffixLen = kb.length - lcp;
				writeVarint(payload, lcp);
				writeVarint(payload, suffixLen);
				payload.write(kb, lcp, suffixLen);
				writeVarint(payload, vals[i]);
			}
		}
		byte[] body = payload.toByteArray();
		ByteArrayOutputStream full = new ByteArrayOutputStream();
		writeVarint(full, keys.length);
		writeVarint(full, blockRatio);
		writeVarint(full, maxLen);
		writeVarint(full, body.length);
		full.write(body, 0, body.length);
		return full.toByteArray();
	}

	@Test
	public void testThreeWayLcpScanHitsAndAllMissCases() {
		String[] keys = {
			"alpha", "alpha_a", "alpha_ab", "alpha_b", "alpha_c", "beta", "beta_1", "gamma"
		};
		int[] vals = { 10, 20, 30, 40, 50, 60, 70, 80 };
		FrontCodedAsciiTable table = new FrontCodedAsciiTable(buildTable(5, keys, vals, null), 0);

		// Every key hits with exact value
		for (int i = 0; i < keys.length; i++) {
			assertEquals("Key " + keys[i], vals[i], table.lookup(keys[i]));
		}

		// Miss cases exercising all 3 LCP branches:
		// 1) lcp > matched (skips entries sharing deeper prefix with prev)
		assertEquals(-1, table.lookup("alpha_z"));
		// 2) lcp < matched (early exit when cur drops below already-matched prefix)
		assertEquals(-1, table.lookup("alpha_a_missing"));
		// 3) lcp == matched with remKey < suffixLen (key is proper prefix of cur)
		assertEquals(-1, table.lookup("alpha_"));
		// 4) lcp == matched with key char < cur char
		assertEquals(-1, table.lookup("alpha_aa"));
		// 5) lcp == matched with remKey > suffixLen (cur is proper prefix of key, advancing matched)
		assertEquals(-1, table.lookup("alpha_a0"));
		// 6) Before first anchor, after last entry, and non-ASCII lookup key
		assertEquals(-1, table.lookup("a"));
		assertEquals(-1, table.lookup("zzz"));
		assertEquals(-1, table.lookup("alpha_\u0100"));
		// Empty table
		FrontCodedAsciiTable empty = new FrontCodedAsciiTable(buildTable(4, new String[0], new int[0], null), 0);
		assertEquals(-1, empty.lookup("anything"));
	}

	@Test
	public void testConstructorRejectsUnsortedAnchorZeroSuffixAndNonMaximalLcp() {
		// Unsorted anchor across block boundary ("beta" followed by anchor "alpha")
		byte[] badAnchor = buildTable(2, new String[] { "beta", "beta_1", "alpha" }, new int[] { 1, 2, 3 }, null);
		try {
			new FrontCodedAsciiTable(badAnchor, 0);
			fail("Expected IllegalStateException for unsorted anchor");
		}
		catch (IllegalStateException expected) {
		}

		// Duplicate key -> suffixLen == 0
		byte[] dupDelta = buildTable(4, new String[] { "alpha", "alpha" }, new int[] { 1, 2 }, null);
		try {
			new FrontCodedAsciiTable(dupDelta, 0);
			fail("Expected IllegalStateException for zero suffix length");
		}
		catch (IllegalStateException expected) {
		}

		// Non-maximal LCP (alpha_a -> alpha_b claimed lcp=5 instead of 6 so first suffix byte '_' == '_')
		byte[] nonMaxLcp = buildTable(4, new String[] { "alpha_a", "alpha_b" }, new int[] { 1, 2 }, new int[] { 0, 5 });
		try {
			new FrontCodedAsciiTable(nonMaxLcp, 0);
			fail("Expected IllegalStateException for non-maximal LCP");
		}
		catch (IllegalStateException expected) {
		}

		// Unsorted delta inside a block (alpha_b followed by alpha_a -> cur[lcp] < prev[lcp])
		byte[] unsortedDelta = buildTable(4, new String[] { "alpha_b", "alpha_a" }, new int[] { 1, 2 }, new int[] { 0, 6 });
		try {
			new FrontCodedAsciiTable(unsortedDelta, 0);
			fail("Expected IllegalStateException for unsorted delta entry");
		}
		catch (IllegalStateException expected) {
		}
	}
}
