/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.unicode;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

/**
 * Deep branch coverage tests for {@link FrontCodedAsciiTable} validation
 * edge cases (length/bounds/prefix-comparison checks).
 */
public class TestCovIter2ToolCoreUnicodeBranches {

	private static void writeVarint(ByteArrayOutputStream out, int value) {
		int v = value;
		while ((v & ~0x7F) != 0) {
			out.write((v & 0x7F) | 0x80);
			v >>>= 7;
		}
		out.write(v);
	}

	@Test
	public void testFrontCodedAsciiTablePrefixAnchorComparisonAndBoundsBranches() {
		// 1. Valid payload-only table with blockRatio=1 where block 1 anchor is a strict extension
		//    of block 0 anchor ("ab" -> "abc"), exercising compareBytes returning aLen - bLen (L269!)
		ByteArrayOutputStream pay = new ByteArrayOutputStream();
		writeVarint(pay, 2); pay.write("ab".getBytes(StandardCharsets.US_ASCII), 0, 2); writeVarint(pay, 10);
		writeVarint(pay, 3); pay.write("abc".getBytes(StandardCharsets.US_ASCII), 0, 3); writeVarint(pay, 20);
		ByteArrayOutputStream tbl = new ByteArrayOutputStream();
		writeVarint(tbl, 2); writeVarint(tbl, 1); writeVarint(tbl, 3); writeVarint(tbl, pay.size());
		tbl.write(pay.toByteArray(), 0, pay.size());
		FrontCodedAsciiTable ok = new FrontCodedAsciiTable(tbl.toByteArray(), 0);
		assertEquals(10, ok.lookup("ab"));
		assertEquals(20, ok.lookup("abc"));

		// Duplicate identical anchors ("ab", "ab") exercises compareBytes returning 0 (L269 <= 0 -> throws!)
		ByteArrayOutputStream dupPay = new ByteArrayOutputStream();
		writeVarint(dupPay, 2); dupPay.write("ab".getBytes(StandardCharsets.US_ASCII), 0, 2); writeVarint(dupPay, 10);
		writeVarint(dupPay, 2); dupPay.write("ab".getBytes(StandardCharsets.US_ASCII), 0, 2); writeVarint(dupPay, 20);
		ByteArrayOutputStream dupTbl = new ByteArrayOutputStream();
		writeVarint(dupTbl, 2); writeVarint(dupTbl, 1); writeVarint(dupTbl, 2); writeVarint(dupTbl, dupPay.size());
		dupTbl.write(dupPay.toByteArray(), 0, dupPay.size());
		try {
			new FrontCodedAsciiTable(dupTbl.toByteArray(), 0);
			fail("Expected IllegalStateException on duplicate anchor");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("duplicate"));
		}

		// 2. anchorLen > endOffset - pos (L78 second clause)
		ByteArrayOutputStream truncAnch = new ByteArrayOutputStream();
		writeVarint(truncAnch, 1); writeVarint(truncAnch, 2); writeVarint(truncAnch, 10); writeVarint(truncAnch, 2);
		writeVarint(truncAnch, 5); truncAnch.write('a');
		try {
			new FrontCodedAsciiTable(truncAnch.toByteArray(), 0);
			fail("Expected IllegalStateException on truncated anchor");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("anchor length"));
		}

		// 3. Delta entry edge errors (L94): suffixLen == 0, suffixLen > maxKeyLen - lcp, suffixLen > endOffset - pos
		//    a) suffixLen == 0
		ByteArrayOutputStream pZeroSuf = new ByteArrayOutputStream();
		writeVarint(pZeroSuf, 1); pZeroSuf.write('a'); writeVarint(pZeroSuf, 0);
		writeVarint(pZeroSuf, 1); writeVarint(pZeroSuf, 0); writeVarint(pZeroSuf, 1);
		ByteArrayOutputStream tZeroSuf = new ByteArrayOutputStream();
		writeVarint(tZeroSuf, 2); writeVarint(tZeroSuf, 2); writeVarint(tZeroSuf, 4); writeVarint(tZeroSuf, pZeroSuf.size());
		tZeroSuf.write(pZeroSuf.toByteArray(), 0, pZeroSuf.size());
		try {
			new FrontCodedAsciiTable(tZeroSuf.toByteArray(), 0);
			fail("Expected IllegalStateException for suffixLen == 0");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("delta"));
		}

		//    b) suffixLen > maxKeyLen - lcp
		ByteArrayOutputStream pOverMax = new ByteArrayOutputStream();
		writeVarint(pOverMax, 1); pOverMax.write('a'); writeVarint(pOverMax, 0);
		writeVarint(pOverMax, 1); writeVarint(pOverMax, 2); pOverMax.write('b'); pOverMax.write('c'); writeVarint(pOverMax, 1);
		ByteArrayOutputStream tOverMax = new ByteArrayOutputStream();
		writeVarint(tOverMax, 2); writeVarint(tOverMax, 2); writeVarint(tOverMax, 2); writeVarint(tOverMax, pOverMax.size());
		tOverMax.write(pOverMax.toByteArray(), 0, pOverMax.size());
		try {
			new FrontCodedAsciiTable(tOverMax.toByteArray(), 0);
			fail("Expected IllegalStateException for suffixLen > maxKeyLen - lcp");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("delta"));
		}

		//    c) suffixLen > endOffset - pos
		ByteArrayOutputStream pTruncSuf = new ByteArrayOutputStream();
		writeVarint(pTruncSuf, 1); pTruncSuf.write('a'); writeVarint(pTruncSuf, 0);
		writeVarint(pTruncSuf, 1); writeVarint(pTruncSuf, 5); pTruncSuf.write('b');
		ByteArrayOutputStream tTruncSuf = new ByteArrayOutputStream();
		writeVarint(tTruncSuf, 2); writeVarint(tTruncSuf, 2); writeVarint(tTruncSuf, 10); writeVarint(tTruncSuf, pTruncSuf.size());
		tTruncSuf.write(pTruncSuf.toByteArray(), 0, pTruncSuf.size());
		try {
			new FrontCodedAsciiTable(tTruncSuf.toByteArray(), 0);
			fail("Expected IllegalStateException for truncated suffix");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("delta"));
		}

		// 4. Pre-indexed anchorLen > payloadEnd - keyPos (L142 second clause)
		ByteArrayOutputStream preTrunc = new ByteArrayOutputStream();
		writeVarint(preTrunc, 1); writeVarint(preTrunc, 2); writeVarint(preTrunc, 10); writeVarint(preTrunc, 2);
		writeVarint(preTrunc, 5); preTrunc.write('a');
		writeVarint(preTrunc, 0); // block 0 offset
		try {
			new FrontCodedAsciiTable(preTrunc.toByteArray(), 0);
			fail("Expected IllegalStateException for truncated pre-indexed anchor");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("anchor length"));
		}
	}
}
