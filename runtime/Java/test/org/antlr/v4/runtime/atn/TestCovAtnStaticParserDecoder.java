/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Comprehensive branch and validation coverage suite for
 * {@link StaticParserDfaDecoder}, covering {@code tryPredictCold},
 * {@code tryPredictWarmMiss}, {@code tryFastSllCold}, non-{@link CommonTokenStream}
 * {@code walkTable}, {@link StaticParserDfaDecoder.PrecedenceAotEntry}, and all
 * malformed RLE / LEB128 / edge / Base64 rejection paths.
 */
public class TestCovAtnStaticParserDecoder {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;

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

	private static StaticParserDfaSupport.BlobSource singleSeg(byte[] raw) {
		final String b64 = Base64.getEncoder().encodeToString(raw);
		return new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return index == 0 ? b64 : null; }
		};
	}

	private static ATN buildAtnWithNonPrecAndPrec() {
		ATNTestHelpers.AtnBuilder b = ATNTestHelpers.AtnBuilder.parser(8);
		RuleStartState r0 = b.rule(0);
		r0.isPrecedenceRule = true;
		// Decision 0: non-precedence (2 alts)
		BasicBlockStartState d0 = b.block(0);
		BasicState a1 = b.basic(0), a2 = b.basic(0);
		ATNTestHelpers.eps(r0, d0);
		ATNTestHelpers.eps(d0, a1);
		ATNTestHelpers.eps(d0, a2);
		ATNTestHelpers.atom(a1, d0.endState, TOK_A);
		ATNTestHelpers.atom(a2, d0.endState, TOK_B);

		// Decision 1: precedence StarLoopEntryState (2 alts)
		StarLoopEntryState d1 = new StarLoopEntryState();
		d1.ruleIndex = 0;
		d1.precedenceRuleDecision = true;
		BasicState lb = b.basic(0);
		LoopEndState le = new LoopEndState();
		le.ruleIndex = 0;
		StarLoopbackState back = new StarLoopbackState();
		back.ruleIndex = 0;
		d1.loopBackState = back;
		le.loopBackState = back;
		b.atn.addState(d1);
		b.atn.addState(le);
		b.atn.addState(back);
		b.atn.defineDecisionState(d1);
		ATNTestHelpers.eps(d0.endState, d1);
		ATNTestHelpers.eps(d1, lb);
		ATNTestHelpers.atom(lb, back, TOK_A);
		ATNTestHelpers.eps(d1, le);
		ATNTestHelpers.eps(le, r0.stopState);
		ATNTestHelpers.eps(back, d1);

		// Decision 2: non-precedence StarLoopEntryState (precedenceRuleDecision == false)
		StarLoopEntryState d2 = b.starLoop(0);
		ATNTestHelpers.eps(r0, d2);

		// Decision 3: precedence StarLoopEntryState NOT included in blob (for entry == null coverage)
		StarLoopEntryState d3 = new StarLoopEntryState();
		d3.ruleIndex = 0;
		d3.precedenceRuleDecision = true;
		BasicState lb3 = b.basic(0);
		LoopEndState le3 = new LoopEndState();
		le3.ruleIndex = 0;
		StarLoopbackState back3 = new StarLoopbackState();
		back3.ruleIndex = 0;
		d3.loopBackState = back3;
		le3.loopBackState = back3;
		b.atn.addState(d3);
		b.atn.addState(le3);
		b.atn.addState(back3);
		b.atn.defineDecisionState(d3);
		ATNTestHelpers.eps(d3, lb3);
		ATNTestHelpers.atom(lb3, back3, TOK_B);
		ATNTestHelpers.eps(d3, le3);
		ATNTestHelpers.eps(back3, d3);
		return b.build();
	}

	private static void writeValidFlatTable(ByteArrayOutputStream out, int alphaLen, boolean hasConflicts) {
		writeUInt(out, 2); // numNonTerm
		writeUInt(out, 4); // numClasses
		writeUInt(out, 2); // classShift
		out.write(hasConflicts ? 1 : 0);
		byte[] tc = new byte[alphaLen];
		tc[TOK_A + 1] = 1;
		tc[TOK_B + 1] = 2;
		tc[TOK_C + 1] = 3;
		writeUInt(out, ((tc.length - 1) << 1) | 1);
		out.write(tc, 0, tc.length);
		short[] st = new short[alphaLen];
		Arrays.fill(st, FlatParserDfaTable.EDGE_BAIL);
		st[TOK_A + 1] = 2; // multi-token state 2
		st[TOK_B + 1] = -2; // direct alt 1
		st[TOK_C + 1] = hasConflicts ? (short) -(FlatParserDfaTable.SLL_CONFLICT_BIAS + 2) : (short) -3;
		writeRleShortsLiteral(out, st);
		short[] tr = new short[] {
			FlatParserDfaTable.EDGE_BAIL, 2, -2, -3,
			FlatParserDfaTable.EDGE_BAIL, FlatParserDfaTable.EDGE_BAIL, -2, -3
		};
		writeRleShortsLiteral(out, tr);
	}

	private static byte[] buildValidBlob(ATN atn) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		int alphaLen = atn.maxTokenType + 2;
		out.write(StaticParserDfaDecoder.MAGIC_0);
		out.write(StaticParserDfaDecoder.MAGIC_1);
		out.write(StaticParserDfaDecoder.FORMAT_VERSION);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());
		// 1 non-prec decision: 0
		writeUInt(out, 1);
		writeUInt(out, 0);
		writeValidFlatTable(out, alphaLen, true);
		// 1 prec decision: 1 (cutoffs [5, 2], buckets [0, 1, 1])
		writeUInt(out, 1);
		writeUInt(out, 1);
		writeUInt(out, 2);
		writeSInt(out, 5);
		writeSInt(out, 2);
		writeUInt(out, 1);
		writeUInt(out, 0);
		writeUInt(out, 1);
		writeUInt(out, 1);
		writeValidFlatTable(out, alphaLen, true);
		return out.toByteArray();
	}

	private static TokenStream bufferedTokensOf(int... types) {
		List<Token> toks = new ArrayList<Token>(types.length);
		for (int i = 0; i < types.length; i++) {
			CommonToken t = new CommonToken(types[i], "t" + i);
			t.setTokenIndex(i);
			toks.add(t);
		}
		return new BufferedTokenStream(new ListTokenSource(toks));
	}

	private static Parser parserWithPrec(final ATN atn, TokenStream ts, final int prec) {
		return new Parser(ts) {
			{
				_precedenceStack.push(prec);
			}
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override public String getGrammarFileName() { return "CovStaticParser.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	@Test
	public void testTryPredictWarmMissTryFastSllColdAndBufferedWalkTable() {
		ATN atn = buildAtnWithNonPrecAndPrec();
		CommonTokenStream sAB = TestF20FlatParserDfaTable.tokensOf(TOK_A, TOK_B);
		CommonTokenStream sC = TestF20FlatParserDfaTable.tokensOf(TOK_C);
		Parser pPos = parserWithPrec(atn, sAB, 3);
		Parser pNeg = parserWithPrec(atn, sAB, -1);
		ParserATNSimulator sim = new ParserATNSimulator(pPos, atn);
		ParserATNSimulator simNoParser = new ParserATNSimulator(null, atn);
		ParserATNSimulator simNegPrec = new ParserATNSimulator(pNeg, atn);
		DFA dfa0 = atn.decisionToDFA[0];
		DFA dfa1 = atn.decisionToDFA[1];
		DFA dfa2 = atn.decisionToDFA[2];
		DFA dfa3 = atn.decisionToDFA[3];
		ParserRuleContext rootCtx = new ParserRuleContext();
		ParserRuleContext nestedCtx = new ParserRuleContext(rootCtx, 1);

		// Before registration (reg == null, then reg != null but !isAotParserRegistered)
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, nestedCtx, TOK_A, -1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sAB, TOK_A));
		atn.getOptRegistry(); // creates registry with aotState == null
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, nestedCtx, TOK_A, -1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sAB, TOK_A));

		// Register valid AOT blob
		StaticParserDfaSupport.register(atn, singleSeg(buildValidBlob(atn)));

		// tryPredictWarmMiss: non-precedence hits (ctxSensitive=false/true, SLL vs LL, sllDecision)
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(1, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sAB, nestedCtx, false));
		assertEquals(2, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sC, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sC, nestedCtx, true));
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sC, nestedCtx, true));
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa2, sAB, nestedCtx, false)); // tbl == null

		// tryPredictWarmMiss: precedence guards (parser==null, outerContext null/empty/root, prec<0, entry==null, bucket bail, hit)
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(simNoParser, dfa1, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa1, sAB, null, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa1, sAB, ParserRuleContext.emptyContext(), false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa1, sAB, rootCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(simNegPrec, dfa1, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa3, sAB, nestedCtx, false)); // entry == null
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(new ParserATNSimulator(parserWithPrec(atn, sAB, 6), atn),
			dfa1, sAB, nestedCtx, false)); // prec=6 > 5 -> bucket 0 -> null
		assertEquals(1, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa1, sAB, nestedCtx, false)); // prec=3 -> hit!

		// tryPredictCold: parser == null on precedence, entry == null on dfa3, outerContext == null on non-prec
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(simNoParser, dfa1, sAB, nestedCtx, TOK_A, 3));
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa3, sAB, nestedCtx, TOK_A, 3));
		assertEquals(2, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sC, null, TOK_C, -1));

		// tryFastSllCold: precedence DFA rejected, non-prec hit in SLL/LL, missing decision -> 0
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa1, sAB, TOK_A));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa2, sAB, TOK_A));
		assertEquals(1, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sAB, TOK_A));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sC, TOK_C)); // LL rejects conflict
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sC, TOK_C)); // SLL accepts conflict
		sim.setPredictionMode(PredictionMode.LL);

		// dfa.isSllDecision() == true allows SLL conflict in LL mode across all 3 entry points
		DecisionState ds0 = atn.decisionToState.get(0);
		ds0.sll = true;
		DFA sllDfa0 = new DFA(ds0, 0);
		ds0.sll = false;
		assertEquals(2, StaticParserDfaDecoder.tryPredictCold(sim, sllDfa0, sC, nestedCtx, TOK_C, -1));
		assertEquals(2, StaticParserDfaDecoder.tryPredictWarmMiss(sim, sllDfa0, sC, nestedCtx, true));
		assertEquals(2, StaticParserDfaDecoder.tryFastSllCold(sim, sllDfa0, sC, TOK_C));

		// Simulator flag rejections on tryPredictWarmMiss, tryFastSllCold, tryPredictCold
		ParserATNSimulator subSim = new ParserATNSimulator(pPos, atn) { };
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(subSim, dfa0, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(subSim, dfa0, sAB, TOK_A));

		sim.enable_global_context_dfa = true;
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sAB, TOK_A));
		sim.enable_global_context_dfa = false;

		sim.reportAmbiguities = true;
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sAB, TOK_A));
		sim.reportAmbiguities = false;

		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sAB, TOK_A));
		sim.setPredictionMode(PredictionMode.LL);

		// walkTable with non-CommonTokenStream (BufferedTokenStream):
		// idx < 0, idx >= len, direct non-conflict (TOK_B -> 1), conflict allowed vs disallowed (TOK_C),
		// multi-token state (TOK_A -> 0), EDGE_BAIL (4 -> 0).
		TokenStream bufB = bufferedTokensOf(TOK_B);
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, bufB, -2));   // idx = -1 < 0
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, bufB, 999));  // idx >= stArr.length
		assertEquals(1, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, bufB, TOK_B)); // direct alt 1
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, bufB, TOK_C)); // conflict disallowed in LL
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(2, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, bufB, TOK_C)); // conflict allowed in SLL
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, bufB, TOK_A)); // positive multi-token -> 0
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, bufB, 4));     // EDGE_BAIL -> 0

		// PrecedenceAotEntry with out-of-range bucket index > tables.length returns null
		FlatParserDfaTable tbl0 = atn.getOptRegistry().getOrDecodeAotParserTable(0);
		assertNotNull(tbl0);
		StaticParserDfaDecoder.PrecedenceAotEntry badEntry = new StaticParserDfaDecoder.PrecedenceAotEntry(
			new int[] { 2 }, new byte[] { 2, 1 }, new FlatParserDfaTable[] { tbl0 });
		assertNull(badEntry.lookupForPrecedence(5));
		assertNotNull(badEntry.lookupForPrecedence(1));

		// FlatParserDfaTable.SKIP sentinel stored in aotParserTables returns 0 cleanly
		AtnAotRegistrySupport.AotState st = (AtnAotRegistrySupport.AotState) atn.getOptRegistry().aotState;
		st.aotParserTables[0] = FlatParserDfaTable.SKIP;
		assertEquals(0, StaticParserDfaDecoder.tryPredictCold(sim, dfa0, sAB, nestedCtx, TOK_A, -1));
		assertEquals(0, StaticParserDfaDecoder.tryPredictWarmMiss(sim, dfa0, sAB, nestedCtx, false));
		assertEquals(0, StaticParserDfaDecoder.tryFastSllCold(sim, dfa0, sAB, TOK_A));
	}

	@Test
	public void testDecodeValidationRejectionsForMalformedHeadersRleEdgesAndVarints() {
		ATN atn = buildAtnWithNonPrecAndPrec();
		int decCount = atn.decisionToState.size();
		int alphaLen = atn.maxTokenType + 2;

		// 1. Short / bad magic[1] / negative varint maxTok / overlong 6-byte varint
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(new byte[] { 0x41, 0x50, 1 })));
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(new byte[] { 0x41, 0x00, 1, 8, (byte) decCount })));
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(new byte[] {
			0x41, 0x50, 1, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x01 }))); // shift >= 35

		// 2. Null DecisionState in atn.decisionToState
		ATN nullDsAtn = buildAtnWithNonPrecAndPrec();
		nullDsAtn.decisionToState.set(0, null);
		assertNull(StaticParserDfaDecoder.decode(nullDsAtn, singleSeg(buildValidBlob(atn))));

		// 3. Negative numNonPrec / negative decision / non-precedence StarLoopEntryState in prec section /
		//    duplicate prec decision / prec decision already in nonPrec / numCutoffs > 64 /
		//    tableCount == 0 / tableCount > 64 / bucket idx > tableCount / truncated cutoffs / bad flat table in prec
		byte[][] precBadCases = {
			buildCustomHeader(atn, -1, null),                                  // numNonPrec < 0
			buildCustomPrec(atn, 0, -1, 1, new int[] { 2 }, 1, new int[] { 1, 1 }, true), // d < 0
			buildCustomPrec(atn, 0, 99, 1, new int[] { 2 }, 1, new int[] { 1, 1 }, true), // d >= decCount
			buildCustomPrec(atn, 0, 0, 1, new int[] { 2 }, 1, new int[] { 1, 1 }, true),  // non-StarLoopEntryState in prec
			buildCustomPrec(atn, 0, 2, 1, new int[] { 2 }, 1, new int[] { 1, 1 }, true),  // StarLoopEntryState with precedenceRuleDecision==false
			buildCustomPrec(atn, 0, 1, 65, new int[0], 1, new int[0], false),             // numCutoffs > 64
			buildCustomPrec(atn, 0, 1, 1, new int[] { 2 }, 0, new int[] { 0, 0 }, true),  // tableCount == 0
			buildCustomPrec(atn, 0, 1, 1, new int[] { 2 }, 65, new int[] { 1, 1 }, true), // tableCount > 64
			buildCustomPrec(atn, 0, 1, 1, new int[] { 2 }, 1, new int[] { 2, 1 }, true),  // bucket idx > tableCount
			buildCustomPrec(atn, 0, 1, 1, new int[] { 2 }, 1, new int[] { -1, 1 }, true), // bucket idx < 0
			buildCustomPrec(atn, 0, 1, 1, new int[] { 2 }, 1, new int[] { 1, 1 }, false)  // invalid flat table in prec
		};
		for (int i = 0; i < precBadCases.length; i++) {
			assertNull("Expected null for precBadCases[" + i + "]",
				StaticParserDfaDecoder.decode(atn, singleSeg(precBadCases[i])));
		}
		// Duplicate precedence decision (decision 1 listed twice)
		ByteArrayOutputStream dupPrec = new ByteArrayOutputStream(256);
		dupPrec.write(0x41); dupPrec.write(0x50); dupPrec.write(1);
		writeUInt(dupPrec, atn.maxTokenType); writeUInt(dupPrec, decCount);
		writeUInt(dupPrec, 0); // numNonPrec
		writeUInt(dupPrec, 2); // numPrec = 2
		for (int k = 0; k < 2; k++) {
			writeUInt(dupPrec, 1); writeUInt(dupPrec, 1); writeSInt(dupPrec, 2);
			writeUInt(dupPrec, 1); writeUInt(dupPrec, 1); writeUInt(dupPrec, 1);
			writeValidFlatTable(dupPrec, alphaLen, false);
		}
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(dupPrec.toByteArray())));

		// 4. Flat-table parameter & RLE & edge rejections
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 0, 2, 1, 0, 0))));    // numNonTerm == 0
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 4097, 2, 1, 0, 0)))); // numNonTerm > MAX
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 2, 0, 1, 0, 0))));    // numClasses == 0
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 2, 257, 8, 0, 0))));  // numClasses > MAX
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 2, 2, 9, 0, 0))));    // classShift > 8
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 2, 3, 1, 0, 0))));    // numClasses > 1<<shift
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 2, 2, 1, 2, 0))));    // hasConflictsByte == 2

		// RLE bytes & shorts failure modes (1..12)
		for (int mode = 1; mode <= 12; mode++) {
			assertNull("Expected null for RLE/edge mode " + mode,
				StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 2, 2, 1, 0, mode))));
		}

		// 5. Base64 multi-segment errors: null segment, exceeding MAX_DECODED_BYTES (reusing 1 shared 64 KiB segment)
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return null; }
		}));
		byte[] chunk64k = new byte[64 * 1024];
		final String seg64k = Base64.getEncoder().encodeToString(chunk64k);
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 130; } // 130 * 64 KiB > 8 MiB
			@Override public String getSegment(int index) { return seg64k; }
		}));
	}

	private static byte[] buildCustomHeader(ATN atn, int numNonPrec, byte[] rest) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(64);
		out.write(0x41); out.write(0x50); out.write(1);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());
		writeUInt(out, numNonPrec);
		if (rest != null) {
			out.write(rest, 0, rest.length);
		}
		return out.toByteArray();
	}

	private static byte[] buildCustomPrec(ATN atn, int numNonPrec, int dec, int numCutoffs,
										  int[] cutoffs, int tableCount, int[] buckets, boolean validTable)
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream(128);
		out.write(0x41); out.write(0x50); out.write(1);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());
		writeUInt(out, numNonPrec);
		writeUInt(out, 1); // numPrec = 1
		writeUInt(out, dec);
		writeUInt(out, numCutoffs);
		for (int c : cutoffs) {
			writeSInt(out, c);
		}
		writeUInt(out, tableCount);
		for (int b : buckets) {
			writeUInt(out, b);
		}
		if (validTable) {
			writeValidFlatTable(out, atn.maxTokenType + 2, false);
		}
		else {
			writeUInt(out, 0); // invalid numNonTerm = 0
		}
		return out.toByteArray();
	}

	private static byte[] buildBadFlat(ATN atn, int numNonTerm, int numClasses, int classShift,
									   int hasConflicts, int mode)
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream(128);
		int alphaLen = atn.maxTokenType + 2;
		out.write(0x41); out.write(0x50); out.write(1);
		writeUInt(out, atn.maxTokenType);
		writeUInt(out, atn.decisionToState.size());
		writeUInt(out, 1); // numNonPrec
		writeUInt(out, 0); // dec 0
		writeUInt(out, numNonTerm);
		writeUInt(out, numClasses);
		writeUInt(out, classShift);
		out.write(hasConflicts);
		if (mode == 0) {
			return out.toByteArray();
		}
		if (mode == 1) {
			// readRleBytes: hdr < 0 (negative 5-byte varint)
			writeUInt(out, -1);
			return out.toByteArray();
		}
		if (mode == 2) {
			// readRleBytes: count > len - i
			writeRleBytesRun(out, alphaLen + 5, 0);
			return out.toByteArray();
		}
		if (mode == 3) {
			// readRleBytes run: v >= numClasses
			writeRleBytesRun(out, alphaLen, numClasses);
			return out.toByteArray();
		}
		if (mode == 4) {
			// readRleBytes literal: count > buf.length - pos (truncated)
			writeUInt(out, ((alphaLen - 1) << 1) | 1);
			out.write(0);
			return out.toByteArray();
		}
		if (mode == 5) {
			// readRleBytes literal: v >= numClasses
			writeUInt(out, ((alphaLen - 1) << 1) | 1);
			for (int i = 0; i < alphaLen; i++) out.write(numClasses);
			return out.toByteArray();
		}
		// Valid tokenClass for modes 6..12
		writeRleBytesRun(out, alphaLen, 0);
		if (mode == 6) {
			// readRleShorts: hdr < 0
			writeUInt(out, -1);
			return out.toByteArray();
		}
		if (mode == 7) {
			// readRleShorts: count > len - i
			writeUInt(out, (alphaLen + 5) << 1);
			writeSInt(out, -1);
			return out.toByteArray();
		}
		if (mode == 8) {
			// readRleShorts run: invalid edge EDGE_MISS (0)
			writeUInt(out, (alphaLen - 1) << 1);
			writeSInt(out, FlatParserDfaTable.EDGE_MISS);
			return out.toByteArray();
		}
		if (mode == 9) {
			// readRleShorts literal: v > Short.MAX_VALUE
			writeUInt(out, ((alphaLen - 1) << 1) | 1);
			writeSInt(out, 40000);
			return out.toByteArray();
		}
		if (mode == 10) {
			// readRleShorts literal: v < Short.MIN_VALUE
			writeUInt(out, ((alphaLen - 1) << 1) | 1);
			writeSInt(out, -40000);
			return out.toByteArray();
		}
		if (mode == 11) {
			// readRleShorts literal: v > numNonTerm (3 > 2)
			writeUInt(out, ((alphaLen - 1) << 1) | 1);
			writeSInt(out, numNonTerm + 1);
			return out.toByteArray();
		}
		// mode == 12: valid startTrans, invalid trans with SLL-conflict alt == 0 (-SLL_CONFLICT_BIAS)
		writeUInt(out, (alphaLen - 1) << 1);
		writeSInt(out, FlatParserDfaTable.EDGE_BAIL);
		writeUInt(out, ((numNonTerm * (1 << classShift) - 1) << 1));
		writeSInt(out, -FlatParserDfaTable.SLL_CONFLICT_BIAS);
		return out.toByteArray();
	}

	@Test
	public void testDecodeBoundaryAndBase64SizeRejections() {
		ATN atn = buildAtnWithNonPrecAndPrec();
		int alphaLen = atn.maxTokenType + 2;

		// 1. L255: maxTok < 0 and maxTok > FlatParserDfaBuilder.MAX_SUPPORTED_TOKEN_TYPE (matching atn.maxTokenType)
		ATN negTokAtn = new ATN(ATNType.PARSER, -1);
		ByteArrayOutputStream negBuf = new ByteArrayOutputStream(32);
		negBuf.write(0x41); negBuf.write(0x50); negBuf.write(1);
		writeUInt(negBuf, -1); writeUInt(negBuf, 0);
		assertNull(StaticParserDfaDecoder.decode(negTokAtn, singleSeg(negBuf.toByteArray())));

		int overMaxTok = FlatParserDfaBuilder.MAX_SUPPORTED_TOKEN_TYPE + 1;
		ATN overTokAtn = new ATN(ATNType.PARSER, overMaxTok);
		ByteArrayOutputStream overBuf = new ByteArrayOutputStream(32);
		overBuf.write(0x41); overBuf.write(0x50); overBuf.write(1);
		writeUInt(overBuf, overMaxTok); writeUInt(overBuf, 0);
		assertNull(StaticParserDfaDecoder.decode(overTokAtn, singleSeg(overBuf.toByteArray())));

		// 2. L291: precedence decision id already present in nonPrec[] (nonPrec[d] != null)
		ByteArrayOutputStream overlap = new ByteArrayOutputStream(256);
		overlap.write(0x41); overlap.write(0x50); overlap.write(1);
		writeUInt(overlap, atn.maxTokenType);
		writeUInt(overlap, atn.decisionToState.size());
		writeUInt(overlap, 1); // numNonPrec = 1
		writeUInt(overlap, 0); // decision 0 in nonPrec
		writeValidFlatTable(overlap, alphaLen, false);
		writeUInt(overlap, 1); // numPrec = 1
		writeUInt(overlap, 0); // decision 0 repeated in prec -> hits nonPrec[d] != null!
		writeUInt(overlap, 1);
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(overlap.toByteArray())));

		// 3. L377 & L420: pos > buf.length in readRleBytes (truncated right after hasConflictsByte)
		//    and in readRleShortsInto (truncated right after tokenClass)
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(buildBadFlat(atn, 2, 2, 1, 0, 0))));
		ByteArrayOutputStream truncShorts = new ByteArrayOutputStream(64);
		truncShorts.write(0x41); truncShorts.write(0x50); truncShorts.write(1);
		writeUInt(truncShorts, atn.maxTokenType);
		writeUInt(truncShorts, atn.decisionToState.size());
		writeUInt(truncShorts, 1); writeUInt(truncShorts, 0);
		writeUInt(truncShorts, 2); writeUInt(truncShorts, 2); writeUInt(truncShorts, 1); truncShorts.write(0);
		writeRleBytesRun(truncShorts, alphaLen, 0); // valid tokenClass, then EOF before startTrans RLE header!
		assertNull(StaticParserDfaDecoder.decode(atn, singleSeg(truncShorts.toByteArray())));

		// 4. L484, L488, L495: Base64 single-segment length > MAX_SINGLE_SEGMENT_BASE64_CHARS,
		//    decoded length > MAX_DECODED_BYTES (8 MiB), and multi-segment length > MAX_SINGLE_SEGMENT_BASE64_CHARS.
		//    'A' repeated 11,184,812 times decodes to 8,388,609 zero bytes (> 8,388,608).
		char[] overChars = new char[11_184_820];
		Arrays.fill(overChars, 'A');
		final String tooLongSeg = new String(overChars);
		final String overDecodedSeg = new String(overChars, 0, 11_184_812);
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return tooLongSeg; }
		}));
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return overDecodedSeg; }
		}));
		assertNull(StaticParserDfaDecoder.decode(atn, new StaticParserDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "AAAA" : tooLongSeg; }
		}));
	}
}
