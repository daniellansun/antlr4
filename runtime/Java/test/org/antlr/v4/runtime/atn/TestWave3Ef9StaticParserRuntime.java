/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Base64;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * Runtime unit tests for Wave 3 {@code EF9} AOT static parser DFA registration,
 * RLE + zigzag-LEB128 decoding for non-precedence and precedence cutoff-class
 * tables, cold-entry {@link StaticParserDfaDecoder#tryPredictCold} dispatch,
 * entry-frame precedence guard, {@link ATN#clearDFA()} retention,
 * {@link ATN#invalidateClosureTables()} release, and corrupt-blob resilience.
 */
public class TestWave3Ef9StaticParserRuntime {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final int TOK_D = 4;

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		int cur = v;
		while ((cur & ~0x7F) != 0) {
			out.write((cur & 0x7F) | 0x80);
			cur >>>= 7;
		}
		out.write(cur);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static void writeRleBytesLiteral(ByteArrayOutputStream out, byte[] data) {
		writeUInt(out, ((data.length - 1) << 1) | 1);
		out.write(data, 0, data.length);
	}

	private static void writeRleBytesRun(ByteArrayOutputStream out, int count, int val) {
		writeUInt(out, (count - 1) << 1);
		out.write(val & 0xFF);
	}

	private static void writeRleShortsLiteral(ByteArrayOutputStream out, short[] data) {
		writeUInt(out, ((data.length - 1) << 1) | 1);
		for (short s : data) {
			writeSInt(out, s);
		}
	}

	private static void writeRleShortsRun(ByteArrayOutputStream out, int count, short val) {
		writeUInt(out, (count - 1) << 1);
		writeSInt(out, val);
	}

	private static void writeFlatTable(ByteArrayOutputStream out, int alphaLen, boolean useRun, boolean hasConflicts) {
		int numNonTerm = 2;
		int numClasses = 4;
		int classShift = 2;
		writeUInt(out, numNonTerm);
		writeUInt(out, numClasses);
		writeUInt(out, classShift);
		out.write(hasConflicts ? 1 : 0);
		// tokenClass[0..alphaLen-1]: TOK_A->1, TOK_B->2, TOK_C->3, rest->0
		byte[] tc = new byte[alphaLen];
		tc[TOK_A + 1] = 1;
		tc[TOK_B + 1] = 2;
		tc[TOK_C + 1] = 3;
		if (useRun) {
			// Split into run + literal so both RLE byte paths execute
			writeRleBytesRun(out, 2, 0);
			byte[] tail = new byte[alphaLen - 2];
			System.arraycopy(tc, 2, tail, 0, tail.length);
			writeRleBytesLiteral(out, tail);
		}
		else {
			writeRleBytesLiteral(out, tc);
		}
		// startTrans[0..alphaLen-1]: TOK_A -> state 2 (multi), TOK_B -> -2 (alt 1 direct), TOK_C -> SLL-conflict alt 2, rest -> EDGE_BAIL (-1)
		short[] st = new short[alphaLen];
		for (int i = 0; i < alphaLen; i++) st[i] = FlatParserDfaTable.EDGE_BAIL;
		st[TOK_A + 1] = 2;
		st[TOK_B + 1] = -2; // alt 1 unconditional
		st[TOK_C + 1] = hasConflicts ? (short) -(FlatParserDfaTable.SLL_CONFLICT_BIAS + 2) : -3;
		writeRleShortsLiteral(out, st);
		// trans rows 1..2 (2 << 2 = 8 entries):
		// row 1 (4 entries): [EDGE_BAIL, 2, -2, -3]
		// row 2 (4 entries): [EDGE_BAIL, EDGE_BAIL, -2 (alt 1 on A B), -3 (alt 2 on A C)]
		short[] tr = new short[] {
			FlatParserDfaTable.EDGE_BAIL, 2, -2, -3,
			FlatParserDfaTable.EDGE_BAIL, FlatParserDfaTable.EDGE_BAIL, -2, -3
		};
		if (useRun) {
			writeRleShortsRun(out, 1, FlatParserDfaTable.EDGE_BAIL);
			short[] rest = new short[tr.length - 1];
			System.arraycopy(tr, 1, rest, 0, rest.length);
			writeRleShortsLiteral(out, rest);
		}
		else {
			writeRleShortsLiteral(out, tr);
		}
	}

	private static ATN buildParserAtnWithPrecedence() {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState r0 = b.rule(0);
		r0.isPrecedenceRule = true;
		// Decision 0: ordinary non-precedence decision
		BasicBlockStartState d0 = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0);
		ATNTestHelpers.eps(r0, d0);
		ATNTestHelpers.eps(d0, a1);
		ATNTestHelpers.eps(d0, a2);
		ATNTestHelpers.atom(a1, d0.endState, TOK_A);
		ATNTestHelpers.atom(a2, d0.endState, TOK_B);
		// Decision 1: StarLoopEntryState marked precedenceRuleDecision = true (2 alts: loop body + exit)
		StarLoopEntryState precDec = new StarLoopEntryState();
		precDec.ruleIndex = 0;
		precDec.precedenceRuleDecision = true;
		BasicState loopBody = b.basic(0);
		LoopEndState loopEnd = new LoopEndState();
		loopEnd.ruleIndex = 0;
		StarLoopbackState loopback = new StarLoopbackState();
		loopback.ruleIndex = 0;
		precDec.loopBackState = loopback;
		loopEnd.loopBackState = loopback;
		b.atn.addState(precDec);
		b.atn.addState(loopEnd);
		b.atn.addState(loopback);
		b.atn.defineDecisionState(precDec);
		ATNTestHelpers.eps(d0.endState, precDec);
		ATNTestHelpers.eps(precDec, loopBody);
		ATNTestHelpers.atom(loopBody, loopback, TOK_A);
		ATNTestHelpers.eps(precDec, loopEnd);
		ATNTestHelpers.eps(loopEnd, r0.stopState);
		ATNTestHelpers.eps(loopback, precDec);
		return b.build();
	}

	private static byte[] buildValidParserBlob(ATN atn, boolean withConflicts) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		int alphaLen = atn.maxTokenType + 2;
		out.write(StaticParserDfaDecoder.MAGIC_0);
		out.write(StaticParserDfaDecoder.MAGIC_1);
		out.write(StaticParserDfaDecoder.FORMAT_VERSION);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());

		// 1 non-precedence decision (decision 0)
		writeUInt(out, 1);
		writeUInt(out, 0);
		writeFlatTable(out, alphaLen, true, withConflicts);

		// 1 precedence decision (decision 1) with cutoffs [4, 2] -> 3 buckets (prec > 4, prec in (2,4], prec <= 2)
		writeUInt(out, 1);
		writeUInt(out, 1);
		writeUInt(out, 2); // numCutoffs
		writeSInt(out, 4);
		writeSInt(out, 2);
		writeUInt(out, 2); // tableCount
		writeUInt(out, 0); // bucket 0 (prec > 4) -> bail (0)
		writeUInt(out, 1); // bucket 1 (2 < prec <= 4) -> table 1
		writeUInt(out, 2); // bucket 2 (prec <= 2) -> table 2
		writeFlatTable(out, alphaLen, false, false);
		writeFlatTable(out, alphaLen, true, false);
		return out.toByteArray();
	}

	private static StaticParserDfaSupport.BlobSource multiSeg(byte[] raw) {
		final int split = (raw.length / 6) * 3;
		byte[] p0 = new byte[split];
		byte[] p1 = new byte[raw.length - split];
		System.arraycopy(raw, 0, p0, 0, split);
		System.arraycopy(raw, split, p1, 0, p1.length);
		final String s0 = Base64.getEncoder().encodeToString(p0);
		final String s1 = Base64.getEncoder().encodeToString(p1);
		return new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? s0 : (index == 1 ? s1 : null); }
		};
	}

	@Test
	public void testNonPrecedenceAndPrecedenceDecodeColdPredictAndLifecycle() {
		ATN atn = buildParserAtnWithPrecedence();
		byte[] raw = buildValidParserBlob(atn, true);
		StaticParserDfaSupport.register(atn, multiSeg(raw));

		CommonTokenStream sAB = TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_B);
		CommonTokenStream sAC = TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_C);
		CommonTokenStream sB = TestF20FlatParserDfaTable.tokensOf(TOK_B);
		CommonTokenStream sC = TestF20FlatParserDfaTable.tokensOf(TOK_C);
		CommonTokenStream sD = TestF20FlatParserDfaTable.tokensOf(TOK_D);
		Parser p = TestF20FlatParserDfaTable.dummyParser(atn, sAB);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		DFA dfa0 = atn.decisionToDFA[0];
		DFA dfa1 = atn.decisionToDFA[1];

		// Non-precedence cold prediction in SLL and LL modes
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, ParserRuleContext.emptyContext(), TOK_A, -1));
		assertEquals(2, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAC, ParserRuleContext.emptyContext(), TOK_A, -1));
		assertEquals(1, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sB, ParserRuleContext.emptyContext(), TOK_B, -1));
		assertEquals(2, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sC, ParserRuleContext.emptyContext(), TOK_C, -1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sD, ParserRuleContext.emptyContext(), TOK_D, -1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, ParserRuleContext.emptyContext(), 999, -1));

		// LL mode rejects SLL-only conflict cell (TOK_C) cleanly (returns 0 -> fall back)
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sC, ParserRuleContext.emptyContext(), TOK_C, -1));
		assertEquals(1, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, ParserRuleContext.emptyContext(), TOK_A, -1));

		// Precedence entry-frame guard: empty / parent==null context MUST bail (0)
		ParserRuleContext rootCtx = new ParserRuleContext();
		ParserRuleContext nestedCtx = new ParserRuleContext(rootCtx, 1);
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAB, null, TOK_A, 1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAB, ParserRuleContext.emptyContext(), TOK_A, 1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAB, rootCtx, TOK_A, 1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAB, nestedCtx, TOK_A, -1));
		// Valid nested context across strict > boundaries: prec=5 (>4)->bail(0), prec=4/3 (2<p<=4)->table1, prec=2/0 (<=2)->table2
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAB, nestedCtx, TOK_A, 5));
		assertEquals(1, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAB, nestedCtx, TOK_A, 4));
		assertEquals(1, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAB, nestedCtx, TOK_A, 3));
		assertEquals(2, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAC, nestedCtx, TOK_A, 2));
		assertEquals(2, StaticParserDfaDecoder.tryPredictCold(sim, dfa1, sAC, nestedCtx, TOK_A, 0));

		// Guard rejections: reportAmbiguities, LL_EXACT_AMBIG_DETECTION, enable_global_context_dfa, debug/dfa_debug
		sim.reportAmbiguities = true;
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, nestedCtx, TOK_A, -1));
		sim.reportAmbiguities = false;
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, nestedCtx, TOK_A, -1));
		sim.setPredictionMode(PredictionMode.LL);
		sim.enable_global_context_dfa = true;
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, nestedCtx, TOK_A, -1));
		sim.enable_global_context_dfa = false;
		ParserATNSimulator subSim = new ParserATNSimulator(p, atn) { };
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(subSim, dfa0, sAB, nestedCtx, TOK_A, -1));

		// Retain across clearDFA(), release on invalidateClosureTables()
		AtnOptRegistry reg = atn.getOptRegistry();
		FlatParserDfaTable cached0 = reg.getOrDecodeAotParserTable(0);
		assertNotNull(cached0);
		assertNotNull(reg.getOrDecodeAotPrecedenceEntry(1));
		atn.clearDFA();
		assertSame(cached0, reg.getOrDecodeAotParserTable(0));
		atn.invalidateClosureTables();
		assertNull(atn.getOptRegistry().getOrDecodeAotParserTable(0));
	}

	@Test
	public void testMalformedAndTruncatedParserBlobsDegradeGracefully() {
		ATN atn = buildParserAtnWithPrecedence();
		byte[][] badBlobs = new byte[][] {
			new byte[0],
			new byte[] { 0x00, 0x50, 1, 8, 2 },                      // bad magic
			new byte[] { 0x41, 0x50, 9, 8, 2 },                      // bad version
			new byte[] { 0x41, 0x50, 1, 99, 2 },                     // mismatched maxTokenType
			new byte[] { 0x41, 0x50, 1, 8, 99 },                     // mismatched decCount
			new byte[] { 0x41, 0x50, 1, 8, 2, 5 },                   // numNonPrec > decCount
			new byte[] { 0x41, 0x50, 1, 8, 2, 1, 9 },                // decision out of range
			new byte[] { 0x41, 0x50, 1, 8, 2, 0, 5 },                // numPrec > decCount
			new byte[] { 0x41, 0x50, 1, 8, 2, 0, 1, 1, 0 },          // numCutoffs == 0
			new byte[] { 0x41, 0x50, 1, 8, 2, 0, 1, 1, 2, 4, 8 },    // non-descending cutoffs (2 < 4)
		};
		for (final byte[] bad : badBlobs) {
			final String b64 = Base64.getEncoder().encodeToString(bad);
			StaticParserDfaSupport.BlobSource src = new StaticParserDfaSupport.BlobSource() {
				@Override public int getSegmentCount() { return 1; }
				@Override public String getSegment(int index) { return index == 0 ? b64 : null; }
			};
			assertNull(StaticParserDfaDecoder.decode(atn, src));
		}
		// Truncated valid payload at several cut points
		byte[] valid = buildValidParserBlob(atn, false);
		for (int cut : new int[] { 7, 14, 25, valid.length - 4 }) {
			byte[] trunc = new byte[cut];
			System.arraycopy(valid, 0, trunc, 0, cut);
			final String b64 = Base64.getEncoder().encodeToString(trunc);
			assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
				@Override public int getSegmentCount() { return 1; }
				@Override public String getSegment(int index) { return index == 0 ? b64 : null; }
			}));
		}
		// Null/empty/corrupt Base64 segments & wrong ATN type
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 0; }
			@Override public String getSegment(int index) { return null; }
		}));
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "AAAA" : null; }
		}));
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "###bad###"; }
		}));
		StaticParserDfaSupport.register(null, null);
		ATN lexAtn = new ATN(ATNType.LEXER, 1);
		StaticParserDfaSupport.register(lexAtn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 0; }
			@Override public String getSegment(int index) { return null; }
		});
		// Ensure registered corrupt parser blob flips aotParserRegistered off cleanly on first decode
		StaticParserDfaSupport.register(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return "AAAA"; }
		});
		assertNull(atn.getOptRegistry().getOrDecodeAotParserTable(0));
		assertNull(atn.getOptRegistry().getOrDecodeAotPrecedenceEntry(1));

		// Trailing garbage byte after valid parser blob rejected
		byte[] validWithTrail = new byte[valid.length + 1];
		System.arraycopy(valid, 0, validWithTrail, 0, valid.length);
		validWithTrail[valid.length] = 0x55;
		assertNull("Trailing bytes must be rejected", StaticParserDfaDecoder.decode(atn, singleSeg(validWithTrail)));

		// Segment count > 256 and count == 1 oversized Base64 cap rejected
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 257; }
			@Override public String getSegment(int index) { return "AAAA"; }
		}));
		final StringBuilder huge = new StringBuilder(6_000_000);
		for (int i = 0; i < 1_500_000; i++) {
			huge.append("AAAA");
		}
		final String hugeStr = huge.toString();
		assertNull("Single oversized Base64 segment > 4 MiB must be rejected",
			StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
				@Override public int getSegmentCount() { return 1; }
				@Override public String getSegment(int index) { return hugeStr; }
			}));

		// Band-2 guard cell (<= -GUARD_CELL_BIAS) in trans rejected
		assertNull("Band-2 guard cell in AOT parser trans must be rejected",
			StaticParserDfaDecoder.decode(atn, singleSeg(
				buildSingleDecisionParserBlob(atn, 0, false, (short) -(FlatParserDfaTable.GUARD_CELL_BIAS + 1), false))));
		// alt > numAlts in startTrans rejected (decision 0 has 2 alts -> -4 means alt 3!)
		assertNull("alt > numAlts in startTrans must be rejected",
			StaticParserDfaDecoder.decode(atn, singleSeg(
				buildSingleDecisionParserBlob(atn, 0, false, (short) -4, true))));
		// Non-precedence section referencing precedence decision (decision 1) rejected
		assertNull("Precedence decision in non-precedence section must be rejected",
			StaticParserDfaDecoder.decode(atn, singleSeg(
				buildSingleDecisionParserBlob(atn, 1, false, (short) -2, false))));
		// Duplicate non-precedence decision index rejected
		assertNull("Duplicate non-precedence decision must be rejected",
			StaticParserDfaDecoder.decode(atn, singleSeg(buildDuplicateDecisionParserBlob(atn))));
		// RLE decompression OOM bomb (> 16 MiB expanded tables) rejected
		assertNull("RLE decompression OOM bomb must be rejected",
			StaticParserDfaDecoder.decode(atn, singleSeg(buildRleOomBombParserBlob(atn))));
	}

	private static StaticParserDfaSupport.BlobSource singleSeg(byte[] raw) {
		final String b64 = Base64.getEncoder().encodeToString(raw);
		return new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return index == 0 ? b64 : null; }
		};
	}

	private static byte[] buildSingleDecisionParserBlob(ATN atn, int dec, boolean isPrec,
														short injectCell, boolean injectInStart) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(256);
		int alphaLen = atn.maxTokenType + 2;
		out.write(StaticParserDfaDecoder.MAGIC_0);
		out.write(StaticParserDfaDecoder.MAGIC_1);
		out.write(StaticParserDfaDecoder.FORMAT_VERSION);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());
		writeUInt(out, isPrec ? 0 : 1);
		if (!isPrec) {
			writeUInt(out, dec);
			writeUInt(out, 2); // numNonTerm
			writeUInt(out, 2); // numClasses
			writeUInt(out, 1); // classShift
			out.write(0);      // hasConflicts
			writeRleBytesRun(out, alphaLen, 0);
			short[] st = new short[alphaLen];
			for (int i = 0; i < alphaLen; i++) st[i] = FlatParserDfaTable.EDGE_BAIL;
			st[TOK_A + 1] = injectInStart ? injectCell : (short) 2;
			writeRleShortsLiteral(out, st);
			short[] tr = new short[] {
				FlatParserDfaTable.EDGE_BAIL, 2,
				injectInStart ? (short) -2 : injectCell, FlatParserDfaTable.EDGE_BAIL
			};
			writeRleShortsLiteral(out, tr);
		}
		writeUInt(out, 0); // numPrec
		return out.toByteArray();
	}

	private static byte[] buildDuplicateDecisionParserBlob(ATN atn) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		int alphaLen = atn.maxTokenType + 2;
		out.write(StaticParserDfaDecoder.MAGIC_0);
		out.write(StaticParserDfaDecoder.MAGIC_1);
		out.write(StaticParserDfaDecoder.FORMAT_VERSION);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());
		writeUInt(out, 2); // 2 entries both targeting decision 0!
		writeUInt(out, 0);
		writeFlatTable(out, alphaLen, false, false);
		writeUInt(out, 0);
		writeFlatTable(out, alphaLen, false, false);
		writeUInt(out, 0);
		return out.toByteArray();
	}

	private static byte[] buildRleOomBombParserBlob(ATN atn) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		int alphaLen = atn.maxTokenType + 2;
		out.write(StaticParserDfaDecoder.MAGIC_0);
		out.write(StaticParserDfaDecoder.MAGIC_1);
		out.write(StaticParserDfaDecoder.FORMAT_VERSION);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());
		writeUInt(out, 0); // numNonPrec = 0
		writeUInt(out, 1); // numPrec = 1 (decision 1 with 17 tables x 2 MiB each -> exceeds 16 MiB cap!)
		writeUInt(out, 1);
		writeUInt(out, 17); // numCutoffs
		for (int i = 0; i < 17; i++) {
			writeSInt(out, 100 - i);
		}
		writeUInt(out, 17); // tableCount = 17
		for (int i = 0; i < 18; i++) {
			writeUInt(out, i < 17 ? (i + 1) : 1);
		}
		for (int t = 0; t < 17; t++) {
			// numNonTerm = 4096, numClasses = 256, classShift = 8 -> trans = 4096 * 256 shorts = 2 MiB each!
			writeUInt(out, 4096);
			writeUInt(out, 256);
			writeUInt(out, 8);
			out.write(0);
			writeRleBytesRun(out, alphaLen, 0);
			writeRleShortsRun(out, alphaLen, FlatParserDfaTable.EDGE_BAIL);
			writeRleShortsRun(out, 4096 << 8, FlatParserDfaTable.EDGE_BAIL);
		}
		return out.toByteArray();
	}
}
