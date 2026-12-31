/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@code NG3}: zero-JOL {@code DESC_CTRL_RANGE} in 64-bit
 * {@code EF2} descriptors (unlocking JSON/HTTP {@code ~["\\\u0000-\u001F]}
 * strings with {@code DESC_NON_ASCII}), unsigned {@code byte[]} UTF-8 safety,
 * 1-stop control-range {@code indexOf} guard, and pure Java 8 {@code O(n)}
 * single-pass {@link FlatLexerLineBreakWalker#scanExclMultiline}.
 */
public class TestNg3ControlRangeAndMultiline {

	private static long packCtrlDesc(int count, boolean nonAscii, boolean stopsCrlf,
									 int lowStopMax, int a, int b, int c, int d)
	{
		if (count < 2) { b = a; }
		if (count < 3) { c = a; }
		if (count < 4) { d = a; }
		return count
			| (nonAscii ? FlatLexerExclusionScanner.DESC_NON_ASCII : 0L)
			| (stopsCrlf ? FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF : 0L)
			| FlatLexerExclusionScanner.DESC_CTRL_RANGE
			| (((long) a) << 8)
			| (((long) b) << 16)
			| (((long) c) << 24)
			| (((long) d) << 32)
			| (((long) lowStopMax) << FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT);
	}

	@Test
	public void jsonControlRangeTaggedWithCtrlRangeAndNonAscii() {
		// Model JSON string body: ~["\\\u0000-\u001F] (34 ASCII stops: 0x00..0x1F, '"', '\\')
		long fullLo = (~0L) & ~((1L << 32) - 1L) & ~(1L << '"');
		long hi = (~0L) & ~(1L << ('\\' - 64));

		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState start = new TokensStartState();
		start.stateNumber = 0;
		lexAtn.addState(start);
		lexAtn.defineMode("DEFAULT_MODE", start);
		lexAtn.clearDFA();
		DFA dfa = lexAtn.modeToDFA[0];

		IntervalSet excl = new IntervalSet();
		excl.add(0, 0x1F);
		excl.add('"');
		excl.add('\\');
		BasicState loop = new BasicState();
		loop.stateNumber = 1;
		loop.addTransition(new NotSetTransition(loop, excl));
		ATNConfigSet configs = new ATNConfigSet();
		configs.add(ATNConfig.create(loop, 1, PredictionContext.EMPTY_LOCAL));

		DFAState[] nonTermStates = new DFAState[2];
		nonTermStates[1] = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), configs.clone(true));
		int[] meta = new int[2];
		meta[1] = FlatLexerTable.FLAG_HAS_SELF_LOOP;
		long[] selfMasks = new long[4];
		selfMasks[2] = fullLo;
		selfMasks[3] = hi;

		boolean[] nonAscii = FlatLexerExclusionScanner.proveNonAsciiSelfLoops(dfa, nonTermStates, 1, meta, selfMasks);
		assertNotNull("JSON ~[\"\\\\\\u0000-\\u001F] must produce non-null nonAscii proofs", nonAscii);
		assertTrue("JSON ~[\"\\\\\\u0000-\\u001F] must prove BMP non-ASCII self-loop", nonAscii[1]);

		long[] taggedMasks = FlatLexerExclusionScanner.tagExclusionStates(1, meta, selfMasks, nonAscii);

		assertNotEquals("State 1 must have EXCLUSION_TAG_BIT set in selfMasks[2]",
			0L, taggedMasks[2] & FlatLexerExclusionScanner.EXCLUSION_TAG_BIT);
		long desc = taggedMasks[taggedMasks.length - 1 - 1];
		assertNotEquals("DESC_CTRL_RANGE must be set", 0L, desc & FlatLexerExclusionScanner.DESC_CTRL_RANGE);
		assertNotEquals("DESC_NON_ASCII must be set", 0L, desc & FlatLexerExclusionScanner.DESC_NON_ASCII);
		assertEquals(2, (int) (desc & 7L));
		assertEquals(0x1F, (int) ((desc >>> FlatLexerExclusionScanner.DESC_LOW_STOP_MAX_SHIFT) & 0xFFL));
		assertEquals(hi, FlatLexerExclusionScanner.reconstructHi(desc));
	}

	@Test
	public void scanStringAndScanBytesRespectCtrlRangeAndUnsignedUtf8() {
		// 1. JSON 2-stop + ctrl range [0..0x1F], nonAscii = true
		long jsonDesc = packCtrlDesc(2, true, true, 0x1F, '"', '\\', 0, 0);
		String validUtf8Json = "hello world \u4E2D\u6587 \u00E9 1234567890\"after";
		long rStr = FlatLexerExclusionScanner.scanString(validUtf8Json, validUtf8Json.length(), 0, jsonDesc, true);
		assertEquals(validUtf8Json.indexOf('"'), (int) rStr);
		assertEquals('"', (int) (rStr >>> 32));

		// Illegal control character 0x07 inside JSON string must stop immediately!
		String illegalCtrl = "abcdefghij\u0007klmnop\"";
		long rCtrl = FlatLexerExclusionScanner.scanString(illegalCtrl, illegalCtrl.length(), 0, jsonDesc, true);
		assertEquals(10, (int) rCtrl);
		assertEquals(0x07, (int) (rCtrl >>> 32));

		// 1-stop + DESC_CTRL_RANGE must NOT use String.indexOf to skip control bytes!
		long oneStopCtrl = packCtrlDesc(1, true, true, 0x1F, '"', 0, 0, 0);
		String longWithCtrl = "0123456789abcdef\u00010123456789abcdef\"";
		long r1 = FlatLexerExclusionScanner.scanString(longWithCtrl, longWithCtrl.length(), 0, oneStopCtrl, true);
		assertEquals(16, (int) r1);
		assertEquals(0x01, (int) (r1 >>> 32));

		// 2. byte[] scan with nonAscii = true (Latin-1 / UTF-8 high bytes 0x80..0xFF must NOT stop!)
		byte[] bytesNonAscii = new byte[] {
			'a', 'b', (byte) 0xC3, (byte) 0xA9, (byte) 0xFF, 'z', '"'
		};
		long rBytes = FlatLexerExclusionScanner.scanBytes(bytesNonAscii, bytesNonAscii.length, 0, jsonDesc, true);
		assertEquals(6, (int) rBytes);
		assertEquals('"', (int) (rBytes >>> 32));

		// byte[] scan with nonAscii = true must still stop on control bytes 0x00..0x1F
		byte[] bytesWithCtrl = new byte[] { 'a', (byte) 0xE4, 0x00, 'b', '"' };
		long rBytesCtrl = FlatLexerExclusionScanner.scanBytes(bytesWithCtrl, bytesWithCtrl.length, 0, jsonDesc, true);
		assertEquals(2, (int) rBytesCtrl);
		assertEquals(0x00, (int) (rBytesCtrl >>> 32));

		// byte[] scan with nonAscii = false MUST stop on high byte 0x80..0xFF
		long asciiOnlyCtrl = packCtrlDesc(2, false, true, 0x1F, '"', '\\', 0, 0);
		long rAsciiStop = FlatLexerExclusionScanner.scanBytes(bytesNonAscii, bytesNonAscii.length, 0, asciiOnlyCtrl, true);
		assertEquals(2, (int) rAsciiStop);
		assertEquals(0xC3, (int) (rAsciiStop >>> 32));
	}

	@Test
	public void scanExclMultilineCtrlGuardAndLinearTimeOnWindowsCrlf() {
		// 1. DESC_CTRL_RANGE must return -2L cleanly in scanExclMultiline
		long ctrlMultiline = packCtrlDesc(1, true, false, 0x08, '*', 0, 0, 0);
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultiline("abc\u0001*def", 8, 0, ctrlMultiline, true));

		// 2. stopCount == 2 with a == '\r', b == '*' (e.g. (~[\r*] | '\r' '\n')*):
		// Verify exact stop position and line counting on both LF and Windows CRLF
		long crStarDesc = 2L
			| FlatLexerExclusionScanner.DESC_NON_ASCII
			| (((long) '\r') << 8)
			| (((long) '*') << 16);

		String sample = "line1\nline2\nline3\r\n*";
		long res = FlatLexerLineBreakWalker.scanExclMultiline(sample, sample.length(), 0, crStarDesc, false);
		int endPos = (int) (res & 0xFFFFFL);
		int lineStart = (int) ((res >>> 20) & 0xFFFFFL);
		int lineDelta = (int) (res >>> 40);
		assertEquals(sample.indexOf('\r'), endPos);
		assertEquals(2, lineDelta);
		assertEquals(sample.lastIndexOf('\n', endPos) + 1, lineStart);

		// 3. Adversarial 50,000-char '\r'-flood / CRLF input: must complete in strict O(n)
		StringBuilder sb = new StringBuilder(50002);
		for (int i = 0; i < 25000; i++) {
			sb.append("\r\n");
		}
		sb.append('*');
		String crlfFlood = sb.toString();
		int pos = 0;
		int hits = 0;
		while (pos < crlfFlood.length() && crlfFlood.charAt(pos) != '*') {
			long r = FlatLexerLineBreakWalker.scanExclMultiline(crlfFlood, crlfFlood.length(), pos, crStarDesc, false);
			int next = (int) (r & 0xFFFFFL);
			if (next == pos && crlfFlood.charAt(pos) == '\r') {
				pos += 2; // consume \r\n
			}
			else {
				pos = next;
			}
			hits++;
		}
		assertEquals(25000, hits);
		assertEquals(crlfFlood.length() - 1, pos);
		assertEquals('*', crlfFlood.charAt(pos));
	}

	@Test
	public void scanExclMultilineBytesCoversSingleStopCrlfNonAsciiAndOverflow() {
		// 1. Guards: DESC_CTRL_RANGE, non-ASCII absent, unsupported stopCount
		long ctrlMultiline = packCtrlDesc(1, true, false, 0x08, '*', 0, 0, 0);
		byte[] sampleCtrl = new byte[] { 'a', 'b', 'c', 0x01, '*', 'd', 'e', 'f' };
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultilineBytes(sampleCtrl, sampleCtrl.length, 0, ctrlMultiline, true));
		long noNonAscii = 1L | (((long) '*') << 8);
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultilineBytes(sampleCtrl, sampleCtrl.length, 0, noNonAscii, true));
		long unsupportedThree = 3L | FlatLexerExclusionScanner.DESC_NON_ASCII
			| (((long) '*') << 8) | (((long) '/') << 16) | (((long) '"') << 24);
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultilineBytes(sampleCtrl, sampleCtrl.length, 0, unsupportedThree, true));
		long singleNoCr = 1L | FlatLexerExclusionScanner.DESC_NON_ASCII | (((long) '*') << 8);
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultilineBytes(sampleCtrl, sampleCtrl.length, 0, singleNoCr, false));

		// 2. stopCount == 1 && crLoop == true (block comment body /* ... */ with LF, CRLF, bare CR, and Latin-1 non-ASCII 0xC3/0xA9/0xFF)
		long starDesc = 1L | FlatLexerExclusionScanner.DESC_NON_ASCII | (((long) '*') << 8);
		byte[] blockBytes = new byte[] {
			'l', '1', '\n',
			'l', '2', '\r', '\n',
			'l', '3', '\r',
			(byte) 0xC3, (byte) 0xA9, (byte) 0xFF, 'x', '*', '/'
		};
		long r1 = FlatLexerLineBreakWalker.scanExclMultilineBytes(blockBytes, blockBytes.length, 0, starDesc, true);
		assertEquals(14, (int) (r1 & 0xFFFFFL));
		assertEquals(3, (int) (r1 >>> 40));
		assertEquals(10, (int) ((r1 >>> 20) & 0xFFFFFL));

		// Reaching limit without hitting stopChar returns limit cleanly
		byte[] noStop = new byte[] { 'a', '\n', (byte) 0xE9, 'b' };
		long rEof = FlatLexerLineBreakWalker.scanExclMultilineBytes(noStop, noStop.length, 0, starDesc, true);
		assertEquals(noStop.length, (int) (rEof & 0xFFFFFL));
		assertEquals(1, (int) (rEof >>> 40));
		assertEquals(2, (int) ((rEof >>> 20) & 0xFFFFFL));

		// 3. stopCount == 2 && !crLoop && a == '\r', b == '*' (stops on both '\r' and '*')
		long crStarDesc = 2L | FlatLexerExclusionScanner.DESC_NON_ASCII
			| (((long) '\r') << 8) | (((long) '*') << 16);
		byte[] mixed = "line1\nline2\r\nline3*".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
		long rCr = FlatLexerLineBreakWalker.scanExclMultilineBytes(mixed, mixed.length, 0, crStarDesc, false);
		assertEquals(11, (int) (rCr & 0xFFFFFL)); // stops at '\r'
		assertEquals(1, (int) (rCr >>> 40));
		assertEquals(6, (int) ((rCr >>> 20) & 0xFFFFFL));
		long rStar = FlatLexerLineBreakWalker.scanExclMultilineBytes(mixed, mixed.length, 13, crStarDesc, false);
		assertEquals(18, (int) (rStar & 0xFFFFFL)); // stops at '*'
		assertEquals(0, (int) (rStar >>> 40));

		// 4. Overflow guard: lineDelta >= (1 << 14) returns -1L
		byte[] manyLf = new byte[(1 << 14) + 2];
		java.util.Arrays.fill(manyLf, 0, (1 << 14) + 1, (byte) '\n');
		manyLf[manyLf.length - 1] = '*';
		assertEquals(-1L, FlatLexerLineBreakWalker.scanExclMultilineBytes(manyLf, manyLf.length, 0, starDesc, true));
	}
}
