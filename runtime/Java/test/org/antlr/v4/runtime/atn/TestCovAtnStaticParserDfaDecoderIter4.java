/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.TestCovAtnContextFollowFlatBuilderAndDecoderIter4.addBasic;
import static org.antlr.v4.runtime.atn.TestCovAtnContextFollowFlatBuilderAndDecoderIter4.addBlock;
import static org.antlr.v4.runtime.atn.TestCovAtnContextFollowFlatBuilderAndDecoderIter4.addState;
import static org.antlr.v4.runtime.atn.TestCovAtnContextFollowFlatBuilderAndDecoderIter4.finalizeAtn;
import static org.antlr.v4.runtime.atn.TestCovAtnContextFollowFlatBuilderAndDecoderIter4.newParserAtn;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Iteration 4 validation, RLE, precedence-entry, and 16 MiB decompression-bomb
 * guard coverage suite for {@link StaticParserDfaDecoder}
 * (split from {@link TestCovAtnContextFollowFlatBuilderAndDecoderIter4}).
 */
public class TestCovAtnStaticParserDfaDecoderIter4 {

	private static final class PBuf {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();

		static PBuf withHeader(int maxTok, int decCount) {
			PBuf b = new PBuf();
			b.raw('A');
			b.raw('P');
			b.raw(1);
			b.uInt(maxTok);
			b.uInt(decCount);
			return b;
		}

		PBuf raw(int b) {
			out.write(b & 0xFF);
			return this;
		}

		PBuf uInt(int v) {
			long u = v & 0xFFFFFFFFL;
			while ((u & ~0x7FL) != 0L) {
				out.write((int) ((u & 0x7FL) | 0x80L));
				u >>>= 7;
			}
			out.write((int) u);
			return this;
		}

		PBuf sInt(int v) {
			return uInt((v << 1) ^ (v >> 31));
		}

		void rleBytesRun(int count, int val) {
			uInt((count - 1) << 1);
			raw(val);
		}

		void rleBytesLit(int... vals) {
			uInt(((vals.length - 1) << 1) | 1);
			for (int v : vals) {
				raw(v);
			}
		}

		void rleShortsRun(int count, int val) {
			uInt((count - 1) << 1);
			sInt(val);
		}

		void rleShortsLit(int... vals) {
			uInt(((vals.length - 1) << 1) | 1);
			for (int v : vals) {
				sInt(v);
			}
		}

		StaticParserDfaSupport.BlobSource toSource() {
			final String b64 = Base64.getEncoder().encodeToString(out.toByteArray());
			return new StaticParserDfaSupport.BlobSource() {
				@Override public int getSegmentCount() { return 1; }
				@Override public String getSegment(int index) { return b64; }
			};
		}
	}

	private static void writeFlatTable(PBuf b, int alphaLen, int numNonTerm, int numClasses,
									   int classShift, int hasConflicts, boolean litBytes, boolean litShorts) {
		b.uInt(numNonTerm);
		b.uInt(numClasses);
		b.uInt(classShift);
		b.raw(hasConflicts);
		if (litBytes) {
			b.rleBytesLit(new int[alphaLen]);
		}
		else {
			b.rleBytesRun(alphaLen, 0);
		}
		if (litShorts) {
			int[] ls = new int[alphaLen];
			Arrays.fill(ls, FlatParserDfaTable.EDGE_BAIL);
			ls[0] = -2;
			b.rleShortsLit(ls);
		}
		else {
			b.rleShortsRun(alphaLen, -2);
		}
		b.rleShortsRun(numNonTerm * (1 << classShift), -2);
	}

	@Test
	public void testStaticParserDfaDecoderAllValidationBranchesAndBombGuard() {
		// ATN with decision 0 = non-precedence (2 alts), decision 1 = precedence StarLoopEntry (2 alts)
		ATN atn = newParserAtn(1, 4);
		BasicBlockStartState d0 = addBlock(atn, 0);
		atom(d0, d0.endState, 1);
		atom(d0, d0.endState, 2);

		StarLoopEntryState d1 = addState(atn, new StarLoopEntryState(), 0);
		d1.precedenceRuleDecision = true;
		atn.defineDecisionState(d1);
		eps(d1, addBasic(atn, 0));
		eps(d1, addBasic(atn, 0));
		finalizeAtn(atn);
		int alphaLen = atn.maxTokenType + 2; // 6

		// 1. Valid bundle with BOTH non-precedence (litBytes + litShorts) AND precedence entry
		PBuf ok = PBuf.withHeader(4, 2).uInt(1).uInt(0);
		writeFlatTable(ok, alphaLen, 1, 1, 0, 0, true, true);
		ok.uInt(1).uInt(1).uInt(2).sInt(5).sInt(2).uInt(1).uInt(1).uInt(1).uInt(0);
		writeFlatTable(ok, alphaLen, 1, 1, 0, 1, false, false);
		StaticParserDfaDecoder.DecodedParserBundle bundle = StaticParserDfaDecoder.decode(atn, ok.toSource());
		assertNotNull(bundle);
		assertNotNull(bundle.nonPrecTables[0]);
		assertNotNull(bundle.precedenceEntries[1]);

		// 2. Header / non-prec / prec rejections
		assertNull(StaticParserDfaDecoder.decode(atn, PBuf.withHeader(99, 2).toSource()));
		assertNull(StaticParserDfaDecoder.decode(atn, PBuf.withHeader(4, 9).toSource()));
		assertNull(StaticParserDfaDecoder.decode(atn, PBuf.withHeader(4, 2).uInt(5).toSource()));

		PBuf dupNp = PBuf.withHeader(4, 2).uInt(2).uInt(0);
		writeFlatTable(dupNp, alphaLen, 1, 1, 0, 0, false, false);
		dupNp.uInt(0);
		writeFlatTable(dupNp, alphaLen, 1, 1, 0, 0, false, false);
		assertNull(StaticParserDfaDecoder.decode(atn, dupNp.toSource()));

		PBuf precInNp = PBuf.withHeader(4, 2).uInt(1).uInt(1);
		writeFlatTable(precInNp, alphaLen, 1, 1, 0, 0, false, false);
		assertNull(StaticParserDfaDecoder.decode(atn, precInNp.toSource()));

		PBuf nonPrecInPrec = PBuf.withHeader(4, 2)
			.uInt(0).uInt(1).uInt(0).uInt(1).sInt(3).uInt(1).uInt(1).uInt(0);
		assertNull(StaticParserDfaDecoder.decode(atn, nonPrecInPrec.toSource()));

		PBuf badCutoffs = PBuf.withHeader(4, 2)
			.uInt(0).uInt(1).uInt(1).uInt(2).sInt(2).sInt(5);
		assertNull(StaticParserDfaDecoder.decode(atn, badCutoffs.toSource()));

		PBuf badBucket = PBuf.withHeader(4, 2)
			.uInt(0).uInt(1).uInt(1).uInt(1).sInt(2).uInt(1).uInt(9).uInt(0);
		assertNull(StaticParserDfaDecoder.decode(atn, badBucket.toSource()));

		PBuf badTblCnt = PBuf.withHeader(4, 2)
			.uInt(0).uInt(1).uInt(1).uInt(1).sInt(2).uInt(0);
		assertNull(StaticParserDfaDecoder.decode(atn, badTblCnt.toSource()));

		int[][] badParams = new int[][] {
			{ 0, 1, 0, 0 }, { 600, 1, 0, 0 }, { 1, 0, 0, 0 }, { 1, 2, 0, 0 }, { 1, 1, 9, 0 }, { 1, 1, 0, 2 }
		};
		for (int[] bp : badParams) {
			PBuf b = PBuf.withHeader(4, 2).uInt(1).uInt(0).uInt(bp[0]).uInt(bp[1]).uInt(bp[2]).raw(bp[3]);
			assertNull(StaticParserDfaDecoder.decode(atn, b.toSource()));
		}

		PBuf badRleByte = PBuf.withHeader(4, 2).uInt(1).uInt(0).uInt(1).uInt(1).uInt(0).raw(0);
		badRleByte.rleBytesRun(alphaLen, 5);
		assertNull(StaticParserDfaDecoder.decode(atn, badRleByte.toSource()));

		PBuf badRleLitByte = PBuf.withHeader(4, 2).uInt(1).uInt(0).uInt(1).uInt(1).uInt(0).raw(0);
		badRleLitByte.rleBytesLit(0, 5, 0, 0, 0, 0);
		assertNull(StaticParserDfaDecoder.decode(atn, badRleLitByte.toSource()));

		// 3. 16 MiB decompression-bomb guard (line 351!) with a tiny RLE blob
		ATN bombAtn = newParserAtn(1, 4);
		for (int i = 0; i < 70; i++) {
			BasicBlockStartState d = addBlock(bombAtn, 0);
			atom(d, d.endState, 1);
			atom(d, d.endState, 2);
		}
		finalizeAtn(bombAtn);
		PBuf bomb = PBuf.withHeader(4, 70).uInt(70);
		for (int i = 0; i < 70; i++) {
			bomb.uInt(i);
			writeFlatTable(bomb, 6, 512, 256, 8, 0, false, false);
		}
		bomb.uInt(0);
		assertNull("Expected 16 MiB decompression-bomb guard to reject",
			StaticParserDfaDecoder.decode(bombAtn, bomb.toSource()));
	}
}
