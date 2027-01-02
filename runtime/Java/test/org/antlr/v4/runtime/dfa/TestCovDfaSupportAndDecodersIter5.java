/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.dfa;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerActionExecutor;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerMintermEdgeCache;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 5 deep coverage sweep for {@link PredDecisionTree},
 * {@link FlatLexerTableBuilder}, {@link FlatLexerState},
 * {@link StaticLexerDfaV2Decoder}, {@link StaticLexerDfaDecoder},
 * {@link FlatLexerLineBreakWalker}, {@link FlatLexerExclusionScanner},
 * {@link FlatLexerNonAsciiWalker}, {@link FlatLexerHopcroftMinimizer},
 * {@link DFAStateEdgeSupport}, {@link HashEdgeMap}, {@link ArrayEdgeMap},
 * {@link DFASerializer}, and {@link DfaStats}.
 */
public class TestCovDfaSupportAndDecodersIter5 {

	private static void addState(ATN atn, ATNState s, int ruleIndex) {
		s.ruleIndex = ruleIndex;
		atn.addState(s);
	}

	private static ATN buildSimpleLexerAtn(int extraNonAsciiAtoms) {
		ATN atn = new ATN(ATNType.LEXER, 10);
		TokensStartState mode0 = new TokensStartState();
		addState(atn, mode0, -1);
		atn.modeToStartState.add(mode0);
		atn.defineDecisionState(mode0);

		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = new RuleStopState();
		r0.stopState = s0;
		addState(atn, r0, 0);
		addState(atn, s0, 0);
		BasicState b0 = new BasicState();
		addState(atn, b0, 0);
		mode0.addTransition(new EpsilonTransition(r0));
		r0.addTransition(new RangeTransition(b0, 'a', 'z'));
		for (int i = 0; i < extraNonAsciiAtoms; i++) {
			r0.addTransition(new AtomTransition(b0, 200 + i * 2));
		}
		b0.addTransition(new EpsilonTransition(s0));

		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { s0 };
		atn.ruleToTokenType = new int[] { 1 };
		atn.lexerActions = new LexerAction[0];
		DFA dfa0 = new DFA(mode0, 0);
		atn.modeToDFA = new DFA[] { dfa0 };
		atn.decisionToDFA = new DFA[] { dfa0 };
		for (ATNState st : atn.states) {
			if (st != null) {
				st.freezeOptimizedTransitions();
			}
		}
		return atn;
	}

	private static final class CustomSemanticContext extends SemanticContext {
		@Override
		public <T> boolean eval(Recognizer<T, ?> parser, RuleContext parserCallStack) {
			return false;
		}
	}

	@Test
	public void testPredDecisionTreeMixedPrecedenceNonParserAndNegPrecBail() {
		// Mixed PrecedencePredicate + Predicate tree with non-Parser & Parser with _defaultPrecedence() < 0 (L271).
		SemanticContext.Predicate p0 = new SemanticContext.Predicate(0, 0, false);
		BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate> alwaysTrue =
			new BiPredicate<Recognizer<?, ?>, SemanticContext.Predicate>() {
				@Override
				public boolean test(Recognizer<?, ?> r, SemanticContext.Predicate p) {
					return true;
				}
			};
		Lexer dummyLexer = new Lexer(CharStreams.fromString("a")) {
			@Override public String[] getRuleNames() { return new String[] { "A" }; }
			@Override public String getGrammarFileName() { return "D.g4"; }
			@Override public ATN getATN() { return buildSimpleLexerAtn(0); }
		};
		DFAState.PredPrediction[] predsCustom = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new CustomSemanticContext(), 1),
			new DFAState.PredPrediction(p0, 2)
		};
		assertNull(PredDecisionTree.compile(predsCustom));

		DFAState.PredPrediction[] predsPrec = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(new SemanticContext.PrecedencePredicate(2), 1),
			new DFAState.PredPrediction(p0, 2)
		};
		PredDecisionTree treePrec = PredDecisionTree.compile(predsPrec);
		assertNotNull(treePrec);
		assertEquals(PredDecisionTree.EVAL_BAIL, treePrec.eval(dummyLexer, false, alwaysTrue));
		Parser negPrecParser = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()))) {
			@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String getGrammarFileName() { return "P.g4"; }
			@Override public ATN getATN() { return new ATN(ATNType.PARSER, 1); }
		};
		negPrecParser.enterRecursionRule(new org.antlr.v4.runtime.ParserRuleContext(), 0, 0, -1);
		assertEquals(-1, negPrecParser._defaultPrecedence());
		assertEquals(PredDecisionTree.EVAL_BAIL, treePrec.eval(negPrecParser, false, alwaysTrue));
	}

	@Test
	public void testFlatLexerTableBuilderBfsQueueGrowAndClassificationBranches() {
		// 1. L315: BFS queue doubling via mintermCache!
		//    dfa.stateCount() == 1 -> initial queue.length == 32; add 36 distinct target states into mintermCache!
		ATN atn = buildSimpleLexerAtn(42);
		DFA dfa = atn.modeToDFA[0];
		ATNConfigSet s0Cs = new ATNConfigSet();
		s0Cs.add(ATNConfig.create(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = dfa.addState(new DFAState(dfa, s0Cs.clone(true)));
		s0.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
		dfa.s0.set(s0);

		// Populate mintermCache using 36 distinct target DFAStates NOT added to dfa.states (so dfa.stateCount() stays 1!).
		class EdgeSim extends LexerATNSimulator {
			EdgeSim(ATN a) {
				super(null, a);
			}

			void addEdge(DFAState p, int t, DFAState q) {
				addDFAEdge(p, t, q);
			}
		}
		EdgeSim sim = new EdgeSim(atn);
		for (int i = 0; i < 36; i++) {
			ATNConfigSet tcs = new ATNConfigSet();
			tcs.add(ATNConfig.create(atn.ruleToStopState[0], i + 2, PredictionContext.EMPTY_LOCAL));
			DFAState target = new DFAState(dfa, tcs.clone(true));
			target.stateNumber = i + 1;
			target.setAcceptState(new AcceptStateInfo(1));
			// Record non-ASCII edge at 200 + i*2 (distinct minterms) from s0 (which IS in dfa.states!).
			sim.addEdge(s0, 200 + i * 2, target);
		}
		assertEquals(1, dfa.stateCount());
		// Add one ASCII edge to a state with >1 actions & channel > 255 & skip action to cover L440, L499, L638!
		DFAState multiAct = new DFAState(dfa, new ATNConfigSet().clone(true));
		multiAct.setAcceptState(new AcceptStateInfo(1, new LexerActionExecutor(
			new LexerAction[] { LexerSkipAction.INSTANCE, new LexerChannelAction(1) })));
		DFAState highChan = new DFAState(dfa, new ATNConfigSet().clone(true));
		highChan.setAcceptState(new AcceptStateInfo(1, new LexerActionExecutor(
			new LexerAction[] { new LexerChannelAction(300) })));
		DFAState selfLfLoop = new DFAState(dfa, new ATNConfigSet().clone(true));
		selfLfLoop.setAcceptState(new AcceptStateInfo(2));
		selfLfLoop.setTarget('b', selfLfLoop);
		selfLfLoop.setTarget('\n', selfLfLoop);
		selfLfLoop.setTarget('\r', selfLfLoop);
		selfLfLoop.setTarget('c', ATNSimulator.ERROR);
		DFAState selfSealed = new DFAState(dfa, new ATNConfigSet().clone(true));
		selfSealed.setAcceptState(new AcceptStateInfo(3));
		selfSealed.initStaticAsciiSelfLoop(0L, 1L << ('d' - 64), true);
		selfSealed.setTarget('d', selfSealed);
		selfSealed.setTarget('\r', ATNSimulator.ERROR);
		selfSealed.setTarget('\n', ATNSimulator.ERROR);

		s0.setTarget('a', multiAct);
		s0.setTarget('b', highChan);
		s0.setTarget('c', selfLfLoop);
		s0.setTarget('d', selfSealed);
		FlatLexerTableBuilder.BuildResult built = FlatLexerTableBuilder.buildWithSidecar(dfa, s0, dfa.getClearEpoch(), 0);
		assertNotNull(built);
		assertNotNull(built.table);
		assertNotNull(built.nonAsciiSidecar);
	}

	@Test
	public void testFlatLexerStateContentionSaturationAndMissBranches() throws Exception {
		// 1. L339 & L448: saturation on unchanged DFA vs invalidation when stateCount grows!
		ATN atn = buildSimpleLexerAtn(0);
		DFA dfa = atn.modeToDFA[0];
		ATNConfigSet s0Cs = new ATNConfigSet();
		s0Cs.add(ATNConfig.create(atn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
		DFAState s0 = dfa.addState(new DFAState(dfa, s0Cs.clone(true)));
		s0.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
		ATNConfigSet s1Cs = new ATNConfigSet();
		s1Cs.add(ATNConfig.create(atn.ruleToStopState[0], 2, PredictionContext.EMPTY_LOCAL));
		DFAState s1 = new DFAState(dfa, s1Cs.clone(true));
		s1.setAcceptState(new AcceptStateInfo(1));
		s1 = dfa.addState(s1);
		s0.setTarget('a', s1);
		dfa.s0.set(s0);
		FlatLexerState fs = new FlatLexerState();
		FlatLexerTable tbl = fs.buildAndPublish(dfa, s0);
		assertNotNull(tbl);
		// Exhaust REBUILD_MISS_THRESHOLD on unchanged DFA -> saturates at cur == missThreshold (both branches of L339!).
		for (int i = 0; i < FlatLexerTable.REBUILD_MISS_THRESHOLD + 4; i++) {
			fs.recordMiss(dfa, tbl);
		}
		assertEquals(tbl, dfa.rawFlatLexer());
		// Grow dfa.stateCount() > expected.buildStateCount -> next recordMiss invalidates tbl (L448)!
		ATNConfigSet s2Cs = new ATNConfigSet();
		s2Cs.add(ATNConfig.create(atn.ruleToStopState[0], 9, PredictionContext.EMPTY_LOCAL));
		dfa.addState(new DFAState(dfa, s2Cs.clone(true)));
		fs.recordMiss(dfa, tbl);
		assertNull(dfa.rawFlatLexer());

		// 2. Pin L392-394 (casFlatLexer contention in buildAndPublish) deterministically via CyclicBarrier(2).
		final int rounds = 24;
		final AtomicInteger bothNonNullOrNull = new AtomicInteger();
		final AtomicReference<Throwable> err = new AtomicReference<>();
		for (int r = 0; r < rounds; r++) {
			ATN rAtn = buildSimpleLexerAtn(0);
			final DFA rDfa = rAtn.modeToDFA[0];
			ATNConfigSet r0Cs = new ATNConfigSet();
			r0Cs.add(ATNConfig.create(rAtn.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL));
			final DFAState rs0 = rDfa.addState(new DFAState(rDfa, r0Cs.clone(true)));
			rs0.staticLexerStartFlags |= DFAState.FLAG_STATIC_LEXER_START;
			ATNConfigSet r1Cs = new ATNConfigSet();
			r1Cs.add(ATNConfig.create(rAtn.ruleToStopState[0], 2, PredictionContext.EMPTY_LOCAL));
			DFAState rs1 = new DFAState(rDfa, r1Cs.clone(true));
			rs1.setAcceptState(new AcceptStateInfo(1));
			rs1 = rDfa.addState(rs1);
			rs0.setTarget('a', rs1);
			rDfa.s0.set(rs0);
			final FlatLexerState rFs = new FlatLexerState();
			final CyclicBarrier barrier = new CyclicBarrier(2);
			Thread t = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						barrier.await(15L, TimeUnit.SECONDS);
						if (rFs.buildAndPublish(rDfa, rs0) != null) {
							bothNonNullOrNull.incrementAndGet();
						}
					}
					catch (Throwable ex) {
						err.set(ex);
					}
				}
			});
			t.start();
			barrier.await(15L, TimeUnit.SECONDS);
			if (rFs.buildAndPublish(rDfa, rs0) != null) {
				bothNonNullOrNull.incrementAndGet();
			}
			t.join(15_000L);
			assertFalse(t.isAlive());
			if (err.get() != null) {
				throw new AssertionError("Contention worker failed", err.get());
			}
		}
		assertTrue(bothNonNullOrNull.get() >= rounds);
	}

	private static void writeUInt(ByteArrayOutputStream out, int v) {
		int u = v;
		while ((u & ~0x7F) != 0) {
			out.write((u & 0x7F) | 0x80);
			u >>>= 7;
		}
		out.write(u);
	}

	private static void writeSInt(ByteArrayOutputStream out, int v) {
		writeUInt(out, (v << 1) ^ (v >> 31));
	}

	private static void writeULong(ByteArrayOutputStream out, long v) {
		long u = v;
		while ((u & ~0x7FL) != 0L) {
			out.write((int) ((u & 0x7FL) | 0x80L));
			u >>>= 7;
		}
		out.write((int) u);
	}

	private static byte[] v2Prefix(int numModes) {
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		b.write('A'); b.write('L'); b.write(2);
		writeUInt(b, numModes);
		return b.toByteArray();
	}

	private static void writeModeHeader(ByteArrayOutputStream b, int numNt, int numSt, int flags,
										int hidCh, int hidWord, long skipLo, long hidLo) {
		b.write(1); // present = 1
		writeUInt(b, numNt);
		writeUInt(b, numSt);
		b.write(flags);
		writeSInt(b, hidCh);
		writeUInt(b, hidWord);
		writeULong(b, skipLo);
		writeULong(b, hidLo);
	}

	private static void writeSimpleMetaAndStart(ByteArrayOutputStream b, int numNt, int numSt, int ef2Count) {
		// stateMeta[1..numSt]: start state 1 MUST be KIND_NONE (0); remaining states plain type 1.
		for (int s = 1; s <= numSt; s++) {
			writeUInt(b, s == 1 ? 0 : (1 | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT)));
		}
		writeUInt(b, ef2Count);
		if (ef2Count == 0) {
			// startTrans[128]: RLE 128 x EDGE_ERROR (0): hdr = (127<<1)=254, val = 0
			writeUInt(b, 127 << 1);
			writeSInt(b, 0);
		}
	}

	@Test
	public void testStaticLexerDfaV2AndV1DecoderValidationBranches() {
		ATN atn = buildSimpleLexerAtn(0);
		DFA dfa = atn.modeToDFA[0];

		// 1. StaticLexerDfaDecoder guard branches (L62, L63, L67, L76, L170, L177).
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(dfa, 0, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return null; }
		}));
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(dfa, 0, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 2; }
			@Override public String getSegment(int index) { return index == 0 ? "QUw=" : null; }
		}));
		// Bad magic & version.
		final String badMagic = Base64.getEncoder().encodeToString(new byte[] { 'X', 'L', 2, 0 });
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(dfa, 0, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return badMagic; }
		}));
		TokensStartState orphanTs = new TokensStartState();
		orphanTs.atn = atn;
		DFA orphanDfa = new DFA(orphanTs, 0);
		orphanTs.atn = null;
		assertNull(StaticLexerDfaDecoder.decodeAndPublishAll(orphanDfa, 0, new StaticLexerDfaSupport.BlobSource() {
			@Override public int getSegmentCount() { return 1; }
			@Override public String getSegment(int index) { return badMagic; }
		}));

		// 2. StaticLexerDfaV2Decoder validation branches (L59, L146, L181, L190, L333, L365, L377, L384, L460, L469, L473, L506, L510, L515).
		// numModes > actualModes (L59) & truncated after magic.
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, v2Prefix(5)));
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, new byte[] { 'A', 'L', 2 }));

		// fastHiddenLo != 0 with fastHiddenChannel < 0, > 3, and mismatching emitWord channel (L146).
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 1L);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, 5, 0, 0L, 1L);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, 1, ((2 << 2) | 2), 0L, 1L);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		// ef2Count > numNonTerminal (L333).
		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 0L);
		writeSimpleMetaAndStart(b, 1, 1, 5);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		// classShift > 7 (L181).
		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 0L);
		writeSimpleMetaAndStart(b, 1, 1, 0);
		b.write(0); writeUInt(b, 9); writeUInt(b, 1);
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		// numUniqueRows > numNonTerminal (L190) & RLE byte count > remaining (L473).
		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 0L);
		writeSimpleMetaAndStart(b, 1, 1, 0);
		b.write(0); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 200 << 1); b.write(0); // RLE byte count 201 > 128 (L473)!
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 0L);
		writeSimpleMetaAndStart(b, 1, 1, 0);
		b.write(0); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 127 << 1); b.write(0); // valid 128-byte cClass
		writeUInt(b, 5); // numUniqueRows = 5 > numNonTerminal = 1 (L190)!
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		// EF8 validation failures: ef8NumMinterms == 0 (L365), delta == 0 (L377), ef8UniqueRows == 0 (L384), bad edge (L460/L515).
		int[][] ef8BadCases = new int[][] {
			{ 0, 0, 0 },       // ef8NumMinterms == 0 (L365)
			{ 300, 0, 0 },     // ef8NumMinterms > MAX_EF8_MINTERMS (L365)
			{ 2, 128, 0 },     // delta == 0 (L377)
			{ 2, 128, 0x200000 }, // delta > MAX_CODE_POINT - prev (L377)
			{ 1, 128, -1 }     // ef8UniqueRows == 0 (L384)
		};
		for (int[] c : ef8BadCases) {
			b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
			writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 0L);
			writeSimpleMetaAndStart(b, 1, 1, 0);
			b.write(0); writeUInt(b, 0); writeUInt(b, 1);
			writeUInt(b, 127 << 1); b.write(0); // cClass
			writeUInt(b, 1); // numUniqueRows = 1
			writeUInt(b, 0); writeSInt(b, 0); // rowOff[1] = {0}
			writeUInt(b, 0); writeSInt(b, 0); // uniqueTrans[1] = {0}
			b.write(1); // hasEf8 = 1
			writeUInt(b, c[0]);
			if (c[0] >= 1 && c[0] <= 256) {
				writeUInt(b, c[1]);
				if (c[0] == 2) {
					writeUInt(b, c[2]);
				}
				else {
					writeUInt(b, 0); // ef8UniqueRows = 0
				}
			}
			assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
		}

		// RLE short count > len (L510) & short out of range (L515).
		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 0L);
		writeSimpleMetaAndStart(b, 1, 1, 0);
		b.write(0); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 127 << 1); b.write(0);
		writeUInt(b, 1);
		writeUInt(b, 5 << 1); writeSInt(b, 0); // count 6 > numNonTerminal 1 (L510)
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));

		b.reset(); b.write('A'); b.write('L'); b.write(2); writeUInt(b, 1);
		writeModeHeader(b, 1, 1, 0, -1, 0, 0L, 0L);
		writeSimpleMetaAndStart(b, 1, 1, 0);
		b.write(0); writeUInt(b, 0); writeUInt(b, 1);
		writeUInt(b, 127 << 1); b.write(0);
		writeUInt(b, 1);
		writeUInt(b, 0); writeSInt(b, 50000); // > Short.MAX_VALUE (L515)
		assertNull(StaticLexerDfaV2Decoder.decodeAndPublishAllV2(dfa, atn, 0, b.toByteArray()));
	}

	@Test
	public void testLineBreakExclusionNonAsciiAndMinimizerBranches() {
		// 1. FlatLexerLineBreakWalker.scanExclMultiline & scanExclMultilineBytes (L325, L327, L330, L351, L356, L393, L413, L418).
		long desc1Stop = FlatLexerExclusionScanner.DESC_NON_ASCII | 1L | (((long) '"') << 8);
		long desc2StopCr = FlatLexerExclusionScanner.DESC_NON_ASCII | 2L | (((long) '\r') << 8) | (((long) '"') << 16);
		long desc2StopNoCr = FlatLexerExclusionScanner.DESC_NON_ASCII | 2L | (((long) 'a') << 8) | (((long) '"') << 16);

		String sCrLf = "hi\nthere\r\nend\r\"tail";
		byte[] bCrLf = sCrLf.getBytes(StandardCharsets.ISO_8859_1);
		String sEndCr = "hi\r";
		byte[] bEndCr = sEndCr.getBytes(StandardCharsets.ISO_8859_1);
		// stopCount == 1 && crLoop == true (idx < limit, idx >= limit, idx < 0, bare CR at EOF, CRLF).
		assertTrue(FlatLexerLineBreakWalker.scanExclMultiline(sCrLf, sCrLf.length(), 0, desc1Stop, true) > 0L);
		assertTrue(FlatLexerLineBreakWalker.scanExclMultiline(sCrLf, 5, 0, desc1Stop, true) >= 0L); // idx >= limit!
		assertTrue(FlatLexerLineBreakWalker.scanExclMultiline(sEndCr, sEndCr.length(), 0, desc1Stop, true) > 0L); // idx < 0 & p+1==limit!
		assertTrue(FlatLexerLineBreakWalker.scanExclMultilineBytes(bCrLf, bCrLf.length, 0, desc1Stop, true) > 0L);
		assertTrue(FlatLexerLineBreakWalker.scanExclMultilineBytes(bEndCr, bEndCr.length, 0, desc1Stop, true) > 0L);
		// stopCount == 2 && !crLoop && a == '\r' (hits stopChar '"' AND hits '\r'!).
		assertTrue(FlatLexerLineBreakWalker.scanExclMultiline("abc\ndef\"z", 9, 0, desc2StopCr, false) > 0L);
		assertTrue(FlatLexerLineBreakWalker.scanExclMultiline("abc\rdef", 7, 0, desc2StopCr, false) >= 0L);
		assertTrue(FlatLexerLineBreakWalker.scanExclMultilineBytes("abc\ndef\"z".getBytes(StandardCharsets.ISO_8859_1), 9, 0, desc2StopCr, false) > 0L);
		assertTrue(FlatLexerLineBreakWalker.scanExclMultilineBytes("abc\rdef".getBytes(StandardCharsets.ISO_8859_1), 7, 0, desc2StopCr, false) >= 0L);
		// Ineligible combinations -> -2L.
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultiline(sCrLf, 5, 0, desc1Stop, false));
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultiline(sCrLf, 5, 0, desc2StopCr, true));
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultiline(sCrLf, 5, 0, desc2StopNoCr, false));
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultilineBytes(bCrLf, 5, 0, desc1Stop, false));
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultilineBytes(bCrLf, 5, 0, desc2StopCr, true));
		assertEquals(-2L, FlatLexerLineBreakWalker.scanExclMultilineBytes(bCrLf, 5, 0, desc2StopNoCr, false));

		// 2. FlatLexerExclusionScanner (L137, L143, L263, L294, L319, L389, L411).
		// Contiguous low ctrl range 0..9 with remCount == 0 && runLen >= 2 (L137!).
		long loCtrlOnly = ~((1L << 10) - 1L);
		long descCtrl = FlatLexerExclusionScanner.extractExclusionStops(loCtrlOnly, ~0L);
		assertTrue(descCtrl != 0L);
		// More than 4 remaining stops -> returns 0L (L143).
		assertEquals(0L, FlatLexerExclusionScanner.extractExclusionStops(loCtrlOnly, ~(0x1FL)));
		// Single high stop ('z' >= 64 -> L319 stopHi) + scanString & scanBytes (L294, L389, L411).
		long descHigh = FlatLexerExclusionScanner.extractExclusionStops(~0L, ~(1L << ('z' - 64)));
		assertTrue(descHigh != 0L);
		long descCtrlAndHi = descCtrl | FlatLexerExclusionScanner.DESC_STOPS_ON_CRLF;
		assertEquals(3, (int) FlatLexerExclusionScanner.scanString("abc\0def", 7, 0, descCtrlAndHi, true));
		assertEquals(3, (int) FlatLexerExclusionScanner.scanBytes("abc\0def".getBytes(StandardCharsets.ISO_8859_1), 7, 0, descCtrlAndHi, true));
		assertEquals(3, (int) FlatLexerExclusionScanner.scanString("abczdef", 7, 0, descHigh, true));
		assertEquals(3, (int) FlatLexerExclusionScanner.scanBytes("abczdef".getBytes(StandardCharsets.ISO_8859_1), 7, 0, descHigh, true));
		// tagExclusionStates with nonAsciiSelfLoops (L263).
		int[] tagMeta = new int[] { 0, FlatLexerTable.FLAG_HAS_SELF_LOOP };
		long[] tagMasks = new long[] { 0L, 0L, ~((1L << '"') | (1L << '\n') | (1L << '\r')), ~0L };
		long[] tagged = FlatLexerExclusionScanner.tagExclusionStates(1, tagMeta, tagMasks, new boolean[] { false, true });
		assertTrue((FlatLexerExclusionScanner.descriptorOf(tagged, 1) & FlatLexerExclusionScanner.DESC_NON_ASCII) != 0L);

		// 3. FlatLexerNonAsciiWalker branches (L249, L296, L298, L307, L313, L330, L435, L450, L464).
		ATN nAtn = buildSimpleLexerAtn(1);
		DFA nDfa = nAtn.modeToDFA[0];
		DFAState ns0 = new DFAState(nDfa, new ATNConfigSet().clone(true));
		nDfa.s0.set(ns0);
		short[] nStart = new short[128];
		short[] nTrans = new short[4 << 7];
		byte[] nCc = new byte[128];
		for (int c = 0; c < 128; c++) {
			nCc[c] = (byte) c;
		}
		nTrans[(1 << 7) | '\n'] = 2;
		nTrans[(1 << 7) | 'a'] = 2;
		int[] nMeta = new int[] {
			0,
			FlatLexerTable.FLAG_EOF_ERROR, // state 1: KIND_NONE (non-accept!) + EOF_ERROR -> hits acceptState == 0 -> WALK_SLOW!
			(1 | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT) | FlatLexerTable.FLAG_EOF_ERROR),
			0
		};
		FlatLexerTable nTbl = new FlatLexerTable(
			nDfa, ns0, nDfa.getClearEpoch(), 3, 0,
			nStart, null, nCc, 7, nTrans, nMeta, new long[8],
			0L, true, false, 0L, -1, true, 0, FlatLexerTable.TFLAG_HAS_NON_ASCII);
		LexerMintermEdgeCache aotMc = LexerMintermEdgeCache.createAotMintermCache(nDfa, new int[] { 128, 300 });
		short[] hiTrans = new short[] { 0, 0, 1, 1, 2, 0 }; // row 0 (unused), row 1 -> state 1, row 2 -> state 2 / ERROR
		int[] stateHiOff = new int[] { 0, 2 }; // length 2 -> state 2 is >= stateHiOff.length (hits L330/L464!)
		FlatLexerNonAsciiWalker.NonAsciiSidecar sc = new FlatLexerNonAsciiWalker.NonAsciiSidecar(
			nTbl, aotMc, hiTrans, stateHiOff, 2);
		// Ensure AtnOptRegistry is initialized on nAtn before publishing sidecar.
		LexerMintermEdgeCache.getForRunner(new LexerATNSimulator(null, nAtn), 0, ns0);
		assertTrue(LexerMintermEdgeCache.publishNonAsciiSidecar(nDfa, sc));

		// String walk: '\n' in eager mode (L313), EOF with acceptState == 0 (L307), s >= stateHiOff.length (L330).
		assertEquals(FlatLexerTable.WALK_SLOW, FlatLexerNonAsciiWalker.continueStringWalk(
			nTbl, "\u00E9\n", (2L << 32) | 0L, 1, 0L, 0xE9));
		assertEquals(FlatLexerTable.WALK_SLOW, FlatLexerNonAsciiWalker.continueStringWalk(
			nTbl, "\u00E9", (1L << 32) | 0L, 1, 0L, 0xE9));
		assertEquals(FlatLexerTable.WALK_MISS, FlatLexerNonAsciiWalker.continueStringWalk(
			nTbl, "\u00E9a\u00E9", (3L << 32) | 0L, 1, 0L, 0xE9));
		// Byte walk: '\n' in eager mode (L450), s >= stateHiOff.length (L464).
		byte[] bNa1 = new byte[] { (byte) 0xE9, '\n' };
		assertEquals(FlatLexerTable.WALK_SLOW, FlatLexerNonAsciiWalker.continueByteWalk(
			nTbl, bNa1, (2L << 32) | 0L, 1, 0L, 0xE9));
		byte[] bNa2 = new byte[] { (byte) 0xE9, 'a', (byte) 0xE9 };
		assertEquals(FlatLexerTable.WALK_MISS, FlatLexerNonAsciiWalker.continueByteWalk(
			nTbl, bNa2, (3L << 32) | 0L, 1, 0L, 0xE9));

		// 4. FlatLexerHopcroftMinimizer with rawHi != null && nonAsciiSelfLoops (L135, L142, L236).
		short[] rawMin = new short[4 << 7];
		short[] rawHiMin = new short[4 * 2];
		rawHiMin[2] = 1; // state 1 minterm 0 -> 1
		rawHiMin[4] = 2; // state 2 minterm 0 -> 2
		rawHiMin[6] = 2; // state 3 minterm 0 -> 2 (state 2 & 3 merge when identical!)
		int[] minMeta = new int[] {
			0,
			1 | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT),
			1 | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT),
			1 | (FlatLexerTable.KIND_PLAIN << FlatLexerTable.META_KIND_SHIFT)
		};
		FlatLexerHopcroftMinimizer.Result minRes = FlatLexerHopcroftMinimizer.minimize(
			rawMin, minMeta, 3, 3, new boolean[] { false, true, false, false }, rawHiMin, 2);
		assertNotNull(minRes);
		assertEquals(2, minRes.numNonTerminal);
		// L135 (rawHi != null && numMinterms == 0) & L142 (short nonAsciiSelfLoops array id >= length)
		assertNotNull(FlatLexerHopcroftMinimizer.minimize(rawMin, minMeta, 3, 3, new boolean[] { false, true }, rawHiMin, 0));

		// 5. FlatLexerNonAsciiWalker L330 & L464 (minterm >= numMinterms): sidecar with numMinterms == 1 while aotMc returns minterm == 1!
		FlatLexerNonAsciiWalker.NonAsciiSidecar narrowSc = new FlatLexerNonAsciiWalker.NonAsciiSidecar(
			nTbl, aotMc, new short[] { 0, 1 }, new int[] { 0, 1 }, 1);
		assertTrue(LexerMintermEdgeCache.publishNonAsciiSidecar(nDfa, narrowSc));
		assertEquals(FlatLexerTable.WALK_MISS, FlatLexerNonAsciiWalker.continueStringWalk(
			nTbl, "\u0200", (1L << 32) | 0L, 1, 0L, 0x0200));
		// Also L169 FlatLexerLineFreeScanner.scanPage with pos < 0 and outLimit = 0!
		int zeroLf = FlatLexerTable.packPageParams(0, 0, FlatLexerTable.FLAG_SKIP_ELIGIBLE, 0);
		assertEquals(FlatLexerTable.STOP_FULL, DfaTestHelpers.stopOf(
			FlatLexerLineFreeScanner.scanPage(nTbl, "a", new long[2], -1, new LexerATNSimulator(nAtn), zeroLf)));

		// 6. DFAStateEdgeSupport L134 (putNonAsciiEdge key < 0) & L211 (computeUpdatedAsciiSelfSnapshot staticLo==0, staticHi!=0)
		DFAState negKeyState = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 50), EmptyEdgeMap.<DFAState>forDfa(0, 50), new ATNConfigSet());
		negKeyState.setTarget(-1, ns0);
		DFAState hiStaticState = new DFAState(nDfa, new ATNConfigSet());
		hiStaticState.initStaticAsciiSelfLoop(0L, 1L << ('a' - 64), false);
		hiStaticState.setLexerAsciiTarget('b', hiStaticState);
		assertTrue(hiStaticState.hasAsciiSelfLoop());
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testEdgeMapsDfaSerializerAndDfaStatsTailBranches() {
		// 1. DFAStateEdgeSupport L134 (compact direct promotion boundary cases), L360, L833, L890.
		ATN atn = buildSimpleLexerAtn(0);
		DFA dfa = atn.modeToDFA[0];
		DFAState target = new DFAState(dfa, new ATNConfigSet().clone(true));
		// Parser-range EmptyEdgeMap with maxIndex = 50 (< COMPACT_RANGE_PROMOTION_LIMIT) & k = 20 (16 <= k < 32).
		DFAState stCompact = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 50), EmptyEdgeMap.<DFAState>forDfa(0, 50), new ATNConfigSet());
		stCompact.setTarget(20, target);
		assertEquals(target, stCompact.getTarget(20));
		// Direct HashEdgeMap growing 16 -> 32 on key = 20 (HashEdgeMap L673, L674, L676).
		DFAState stGrow = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 50), EmptyEdgeMap.<DFAState>forDfa(0, 50), new ATNConfigSet());
		stGrow.setTarget(5, target);
		stGrow.setTarget(20, target);
		assertEquals(target, stGrow.getTarget(20));
		// Small maxIndex (< 16) stays SingletonEdgeMap; forEachEdge with out-of-range [minSymbol, maxSymbol] (L833).
		DFAState stSmall = new DFAState(EmptyEdgeMap.<DFAState>forDfa(0, 10), EmptyEdgeMap.<DFAState>forDfa(0, 10), new ATNConfigSet());
		stSmall.setTarget(5, target);
		final AtomicInteger visited = new AtomicInteger();
		DfaEdgeConsumer counter = new DfaEdgeConsumer() {
			@Override public void accept(int sym, DFAState t) { visited.incrementAndGet(); }
		};
		stSmall.forEachEdge(6, 10, counter);
		stSmall.forEachEdge(0, 4, counter);
		assertEquals(0, visited.get());
		// SparseEdgeMap forEachEdge out-of-range (L890).
		AbstractEdgeMap<DFAState> spMap = new SparseEdgeMap<DFAState>(0, 100).put(10, target);
		stSmall.edges = spMap;
		stSmall.forEachEdge(0, 5, counter);
		stSmall.forEachEdge(15, 20, counter);
		assertEquals(0, visited.get());

		// 2. ArrayEdgeMap L119, L275, L277 (put null over null, non-null over null, null over non-null).
		ArrayEdgeMap<DFAState> aem = new ArrayEdgeMap<DFAState>(0, 10);
		aem = aem.put(3, null);
		assertEquals(0, aem.size());
		aem = aem.put(3, target);
		assertEquals(1, aem.size());
		aem = aem.put(3, null);
		assertEquals(0, aem.size());
		ArrayEdgeMap<DFAState> narrow = new ArrayEdgeMap<DFAState>(5, 8);
		narrow = narrow.putAll(new ArrayEdgeMap<DFAState>(0, 10).put(2, target).put(6, target).put(9, target));
		assertEquals(1, narrow.size());
		assertEquals(target, narrow.get(6));

		// 3. DFASerializer L139, L151, L202 (context symbol targeting ERROR, out-of-range ruleIndex).
		DFAState ctxErr = new DFAState(dfa, new ATNConfigSet());
		ctxErr.stateNumber = 0;
		ctxErr.setContextSensitive(atn);
		ctxErr.setContextSymbol(1);
		ctxErr.setTarget(1, ATNSimulator.ERROR);
		dfa.s0.set(ctxErr);
		dfa.states.put(ctxErr, ctxErr);
		DFASerializer ser = new DFASerializer(dfa, VocabularyImpl.EMPTY_VOCABULARY, new String[] { "r0" }, atn);
		assertNotNull(ser.toString());

		// 4. DfaStats L52 tie-break comparator with equal bytes & distinct decisions.
		DecisionDfaStats d1 = new DecisionDfaStats(1, "d1", false, false, 2, 0, 0, 0, 1, 0, 0, 100L);
		DecisionDfaStats d0 = new DecisionDfaStats(0, "d0", false, false, 2, 0, 0, 0, 1, 0, 0, 100L);
		DfaStats stats = new DfaStats(2, 0, 0, 4, 0, 2, 0, 0, 0, 0, 0, 0L, 0L, 200L, new DecisionDfaStats[] { d1, d0 });
		List<DecisionDfaStats> top = stats.topDecisionsByBytes(2);
		assertEquals(0, top.get(0).getDecision());
		assertEquals(1, top.get(1).getDecision());
	}
}
