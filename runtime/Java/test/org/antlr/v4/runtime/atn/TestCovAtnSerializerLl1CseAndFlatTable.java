/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral line and branch coverage tests for {@link ATN},
 * {@link ATNVarint32Serializer}, {@link ATNSerializer}, {@link StaticLL1Analyzer},
 * {@link PredicateCseSupport}, {@link FlatParserDfaTable}, {@link ShadowFullDFA},
 * and {@link LexerKeywordAnalyzer}.
 */
public class TestCovAtnSerializerLl1CseAndFlatTable {

	private static ATN newParserAtn(int nRules, int maxTok) {
		ATN atn = new ATN(ATNType.PARSER, maxTok);
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int i = 0; i < nRules; i++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[i] = rs;
			atn.ruleToStopState[i] = stop;
		}
		return atn;
	}

	@Test
	public void testAtnEvictorHooksLookupLl1EofAndCachedContextVisited() {
		ATN atn = newParserAtn(1, 5);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; atn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; atn.addState(be);
		dec.endState = be; be.startState = dec; atn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; atn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; atn.addState(a2);
		eps(atn.ruleToStartState[0], dec);
		eps(dec, a1); eps(dec, a2);
		atom(a1, be, 1);
		eps(a2, be);
		eps(be, atn.ruleToStopState[0]);
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		ATNDeserializationOptimizer.freezeAndFinalize(atn);

		// 1. onDfaStateAdded(int) and onLexerModeAccessed(int) with evictor inactive vs active.
		atn.onDfaStateAdded(0);
		atn.onLexerModeAccessed(0);
		DfaEvictor ev = new DfaEvictor(100, DfaEvictionPolicy.DEFAULT, 10);
		assertTrue(atn.getOptRegistry().setDfaEvictor(ev));
		atn.onDfaStateAdded(0);
		atn.onLexerModeAccessed(0);
		assertTrue(atn.getOptRegistry().setDfaEvictor(null));

		// 2. denseIndexForPacked with EOF (0xFFFF) and out-of-range token index (lines 754..757).
		byte[] dense = new byte[12];
		assertEquals(0, ATN.denseIndexForPacked((0 << 16) | 0xFFFF, dense, 6));
		assertEquals(6, ATN.denseIndexForPacked((1 << 16) | 0xFFFF, dense, 6));
		assertEquals(-1, ATN.denseIndexForPacked((0 << 16) | 999, dense, 6));
		assertEquals(-1, ATN.denseIndexForPacked((0 << 16) | 0, dense, 6));

		// 3. getCachedContext(ctx, visited) on a 2-deep context ALREADY in shared cache -> populates visited map (line 823!).
		PredictionContext p1 = new SingletonPredictionContext(PredictionContext.EMPTY_FULL, 1);
		PredictionContext ctx = new SingletonPredictionContext(p1, 2);
		PredictionContext cached1 = atn.getCachedContext(ctx);
		ContextIdentityMap visited = new ContextIdentityMap(16);
		PredictionContext cached2 = atn.getCachedContext(ctx, visited);
		assertSame(cached1, cached2);
		assertSame(cached1, visited.get(ctx));
	}

	@Test
	public void testAtnVarint32SerializerAndAtnSerializerColdPaths() {
		// 1. ATNVarint32Serializer: null state slot (lines 116..117), LoopEndState (line 124),
		//    empty IntervalSet (lines 223..224), IntervalSet.of(EOF) (line 230), and removed target error (line 249).
		ATN atn = newParserAtn(1, 5);
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0; atn.addState(sle);
		StarLoopbackState slb = new StarLoopbackState(); slb.ruleIndex = 0; atn.addState(slb);
		LoopEndState le = new LoopEndState(); le.ruleIndex = 0; le.loopBackState = slb; atn.addState(le);
		BasicState setEmpty = new BasicState(); setEmpty.ruleIndex = 0; atn.addState(setEmpty);
		BasicState setEof = new BasicState(); setEof.ruleIndex = 0; atn.addState(setEof);
		BasicState setEofRange = new BasicState(); setEofRange.ruleIndex = 0; atn.addState(setEofRange);
		atn.defineDecisionState(sle);
		eps(atn.ruleToStartState[0], sle);
		eps(sle, setEmpty);
		eps(sle, le);
		setEmpty.addTransition(new SetTransition(setEof, new IntervalSet()));
		setEof.addTransition(new SetTransition(setEofRange, IntervalSet.of(Token.EOF)));
		setEofRange.addTransition(new SetTransition(slb, IntervalSet.of(Token.EOF, 2)));
		eps(slb, sle);
		eps(le, atn.ruleToStopState[0]);
		atn.states.add(null); // null state slot -> writes ATNState.INVALID_TYPE!

		IntegerList encoded = ATNVarint32Serializer.serialize(atn, Collections.singletonList("r0"));
		assertNotNull(encoded);
		assertTrue(encoded.size() > 10);

		// Transition pointing to a removed (null) state -> throws IllegalStateException (line 249!).
		ATN broken = newParserAtn(1, 5);
		BasicState removedTarget = new BasicState(); removedTarget.ruleIndex = 0; broken.addState(removedTarget);
		eps(broken.ruleToStartState[0], removedTarget);
		broken.states.set(removedTarget.stateNumber, null);
		try {
			ATNVarint32Serializer.serialize(broken, Collections.singletonList("r0"));
			fail("Expected IllegalStateException for transition to removed state");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("removed state"));
		}

		// 2. ATNSerializer: SetIndexTable() no-arg constructor (lines 68..69).
		ATNSerializer.SetIndexTable defaultTable = new ATNSerializer.SetIndexTable();
		assertEquals(0, defaultTable.add(IntervalSet.of(1, 3)));
		assertEquals(0, defaultTable.add(IntervalSet.of(1, 3)));
	}

	@Test
	public void testStaticLl1AnalyzerBudgetNullGuardsAndSeedPaths() {
		// 1. ruleStarts == null / empty / mismatched ruleStops -> buildSummary returns null, seed returns cleanly (lines 111, 134!).
		ATN empty = new ATN(ATNType.PARSER, 5);
		assertNull(StaticLL1Analyzer.buildSummary(empty));
		StaticLL1Analyzer.seed(empty, new byte[4], 4);

		empty.ruleToStartState = new RuleStartState[0];
		empty.ruleToStopState = new RuleStopState[0];
		assertNull(StaticLL1Analyzer.buildSummary(empty));
		StaticLL1Analyzer.seed(empty, new byte[4], 4);

		ATN mismatch = newParserAtn(2, 5);
		mismatch.ruleToStopState = new RuleStopState[1];
		assertNull(StaticLL1Analyzer.buildSummary(mismatch));
		StaticLL1Analyzer.seed(mismatch, new byte[4], 4);

		// 2. Exceed budget counts (maxTokenType = 200_000 -> isWithinBudgetCounts == false, zero heap -> lines 117, 143!).
		ATN hugeTok = newParserAtn(1, 200000);
		BasicBlockStartState hDec = new BasicBlockStartState(); hDec.ruleIndex = 0; hugeTok.addState(hDec);
		hugeTok.defineDecisionState(hDec);
		assertFalse(StaticLL1Analyzer.isWithinBudget(hugeTok));
		assertNull(StaticLL1Analyzer.buildSummary(hugeTok));
		StaticLL1Analyzer.seed(hugeTok, new byte[4], 4);

		// 3. ruleStarts[r] == null skipped in computeFirstUnderAll (line 236!) when nDecs > 0.
		ATN nullRuleStart = newParserAtn(2, 5);
		BasicBlockStartState nrDec = new BasicBlockStartState(); nrDec.ruleIndex = 0; nullRuleStart.addState(nrDec);
		BlockEndState nrBe = new BlockEndState(); nrBe.ruleIndex = 0; nullRuleStart.addState(nrBe);
		nrDec.endState = nrBe; nrBe.startState = nrDec; nullRuleStart.defineDecisionState(nrDec);
		BasicState mid1 = new BasicState(); mid1.ruleIndex = 0; nullRuleStart.addState(mid1);
		BasicState mid2 = new BasicState(); mid2.ruleIndex = 0; nullRuleStart.addState(mid2);
		eps(nullRuleStart.ruleToStartState[0], nrDec);
		eps(nrDec, mid1); eps(nrDec, mid2);
		atom(mid1, nrBe, 1); atom(mid2, nrBe, 2);
		eps(nrBe, nullRuleStart.ruleToStopState[0]);
		nullRuleStart.ruleToStartState[1] = null; // exercises start == null continue!
		ATNStaticSummary sum = StaticLL1Analyzer.buildSummary(nullRuleStart);
		assertNotNull(sum);
		assertEquals(2, sum.ruleCount);
	}

	private static final class EligiblePredParser extends Parser {
		private final ATN atn;

		EligiblePredParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
		}

		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
		@Override public String getGrammarFileName() { return "Elig.g4"; }
		@Override public ATN getATN() { return atn; }

		@Override
		public boolean sempred(RuleContext _localctx, int ruleIndex, int predIndex) {
			return true;
		}

		@Override
		public String getSempredText(int ruleIndex, int predIndex) {
			if (predIndex == 0) return "_input.LA(1) == 1";
			if (predIndex == 1) return "_input.LA(0) == 1";
			return null;
		}
	}

	private static final class IneligiblePredParser extends Parser {
		private final ATN atn;

		IneligiblePredParser(TokenStream input, ATN atn) {
			super(input);
			this.atn = atn;
		}

		@Override public String[] getRuleNames() { return new String[] { "r0" }; }
		@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A" }; }
		@Override public String getGrammarFileName() { return "Inelig.g4"; }
		@Override public ATN getATN() { return atn; }
		// Does NOT override sempred -> policy.eligible == false!
	}

	private static final class SlowBufferedTokenStream extends BufferedTokenStream {
		SlowBufferedTokenStream(ListTokenSource src) {
			super(src);
			this.tokens = new java.util.ArrayList<Token>();
		}
	}

	@Test
	public void testPredicateCseSupportForwardOnlyAndSlowBufferedStream() {
		ATN atn = newParserAtn(1, 5);
		BasicState mid = new BasicState(); mid.ruleIndex = 0; atn.addState(mid);
		atn.ruleToStartState[0].addTransition(new PredicateTransition(mid, 0, 0, false));
		atom(mid, atn.ruleToStopState[0], 1);
		ATNDeserializationOptimizer.freezeAndFinalize(atn);

		ListTokenSource src = new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a")));
		CommonTokenStream fastTs = new CommonTokenStream(src);
		fastTs.fill();

		EligiblePredParser elig = new EligiblePredParser(fastTs, atn);
		IneligiblePredParser inelig = new IneligiblePredParser(fastTs, atn);

		// 1. isForwardOnlyForRecognizer: ctx-dependent (line 297), ineligible class (line 301),
		//    null sempred text (line 305), lookbehind false, forward-only true!
		assertFalse(PredicateCseSupport.isForwardOnlyForRecognizer(elig, new SemanticContext.Predicate(0, 0, true)));
		assertFalse(PredicateCseSupport.isForwardOnlyForRecognizer(inelig, new SemanticContext.Predicate(0, 0, false)));
		assertFalse(PredicateCseSupport.isForwardOnlyForRecognizer(elig, new SemanticContext.Predicate(0, 99, false)));
		assertFalse(PredicateCseSupport.isForwardOnlyForRecognizer(elig, new SemanticContext.Predicate(0, 1, false)));
		assertTrue(PredicateCseSupport.isForwardOnlyForRecognizer(elig, new SemanticContext.Predicate(0, 0, false)));

		// 2. prepareCrossCache with BufferedTokenStream subclass overriding LT(int) -> _isFastBufferedTokens() == false (line 342!)
		SlowBufferedTokenStream slowBts = new SlowBufferedTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		slowBts.fill();
		assertFalse(slowBts._isFastBufferedTokens());
		ParserATNSimulator sim = new ParserATNSimulator(elig, atn);
		PredicateCseSupport.PredicateCseTable tbl = PredicateCseSupport.resolveForSimulator(sim, slowBts);
		assertNotNull(tbl);
		assertTrue(tbl.hasPurePreds);
		assertNull(PredicateCseSupport.prepareCrossCache(sim, slowBts, tbl));
	}

	@Test
	public void testFlatParserDfaTableWalkEofTwiceOobAndShadowFullDfaStats() {
		ATN atn = newParserAtn(1, 5);
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0; atn.addState(dec);
		BlockEndState be = new BlockEndState(); be.ruleIndex = 0; atn.addState(be);
		dec.endState = be; be.startState = dec; atn.defineDecisionState(dec);
		BasicState a1 = new BasicState(); a1.ruleIndex = 0; atn.addState(a1);
		BasicState a2 = new BasicState(); a2.ruleIndex = 0; atn.addState(a2);
		eps(atn.ruleToStartState[0], dec);
		eps(dec, a1); eps(dec, a2);
		atom(a1, be, 1); atom(a2, be, 2);
		eps(be, atn.ruleToStopState[0]);
		atn.decisionToDFA = new DFA[] { new DFA(dec, 0) };
		ATNDeserializationOptimizer.freezeAndFinalize(atn);

		// 1. FlatParserDfaTable: hasSllConflicts() (line 154!), double EOF -> EDGE_BAIL (lines 410..414!),
		//    and out-of-range token type tIdx >= clsLen -> EDGE_BAIL (line 418!).
		//    tokenClass covers [-1..3] (length 5); startTrans[la+1] -> state 1; trans[1, cls(EOF=0)] -> state 1 (loops on EOF!).
		byte[] tokenClass = new byte[] { 0, 1, 1, 1, 1 }; // idx 0 = EOF(-1) -> cls 0; idx 1..4 -> cls 1
		short[] startTrans = new short[] { 1, 1, 1, 1, 1 }; // idx = la + 1 in [0..4] -> state 1 (non-terminal!)
		short[] trans = new short[4]; // state 0 unused, state 1: cls 0 -> state 1, cls 1 -> accept alt 1 (-2)
		trans[(1 << 1) | 0] = 1;  // EOF loops in state 1 so 2nd EOF triggers sawEof -> EDGE_BAIL!
		trans[(1 << 1) | 1] = -2; // token 1..3 accepts alt 1
		FlatParserDfaTable flat = new FlatParserDfaTable(tokenClass, startTrans, trans, 1, 1, 2, true, false);
		assertTrue(flat.hasSllConflicts());
		assertFalse(flat.isAot());
		assertTrue(flat.estimateRetainedBytes() > 0L);

		// Stream [tok(1), EOF]: start on tok(1) -> state 1 -> next is EOF (sawEof=true, loops state 1) -> next is EOF again -> EDGE_BAIL!
		CommonTokenStream eofStream = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"))));
		eofStream.fill();
		int rDoubleEof = FlatParserDfaTable.walkOrWarm(atn, atn.decisionToDFA[0], flat, eofStream, 1, 0);
		assertEquals(FlatParserDfaTable.EDGE_BAIL, rDoubleEof);

		// Stream [tok(1), tok(99)]: tok(99) has tIdx=100 >= clsLen=5 -> EDGE_BAIL (line 418!)
		CommonTokenStream oobStream = new CommonTokenStream(
			new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(99, "oob"))));
		oobStream.fill();
		int rOob = FlatParserDfaTable.walkOrWarm(atn, atn.decisionToDFA[0], flat, oobStream, 1, 0);
		assertEquals(FlatParserDfaTable.EDGE_BAIL, rOob);

		// 2. ShadowFullDFA.estimateRetainedBytes() (line 68!) and evictorActive touch (line 289!).
		ShadowFullDFA shadow = ShadowFullDFA.getOrCreate(atn, atn.decisionToDFA[0]);
		assertNotNull(shadow);
		assertTrue(shadow.estimateRetainedBytes() >= 32L);
		DfaEvictor ev = new DfaEvictor(100, DfaEvictionPolicy.DEFAULT, 10);
		assertTrue(atn.getOptRegistry().setDfaEvictor(ev));
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		int shRes = ShadowFullDFA.tryWarmPredict(sim, atn.decisionToDFA[0], eofStream, 0, org.antlr.v4.runtime.ParserRuleContext.EMPTY, false);
		assertEquals(ATN.INVALID_ALT_NUMBER, shRes);
		assertTrue(atn.getOptRegistry().setDfaEvictor(null));
	}

	@Test
	public void testLexerKeywordAnalyzerCapAndRuleOrderBranches() {
		// 1. Exceed MAX_TOTAL_KEYWORDS (4096) via 260 rules x 16 keywords = 4160 keywords -> analyze returns null (line 401!)
		int nRulesKw = 260;
		int kwPerRule = 16;
		int totalRules = nRulesKw + 1;
		ATN atn = new ATN(ATNType.LEXER, totalRules + 2);
		atn.ruleToStartState = new RuleStartState[totalRules];
		atn.ruleToStopState = new RuleStopState[totalRules];
		atn.ruleToTokenType = new int[totalRules];
		TokensStartState m0 = new TokensStartState(); m0.ruleIndex = -1; atn.addState(m0);
		atn.modeToStartState.add(m0);
		atn.defineDecisionState(m0);

		int seq = 0;
		for (int i = 0; i < nRulesKw; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = stop; atn.ruleToTokenType[i] = i + 1;
			for (int k = 0; k < kwPerRule; k++) {
				int id = seq++;
				String w = "k" + (char) ('a' + ((id / 676) % 26)) + (char) ('a' + ((id / 26) % 26)) + (char) ('a' + (id % 26));
				BasicState armStart = new BasicState(); armStart.ruleIndex = i; atn.addState(armStart);
				eps(rs, armStart);
				ATNState cur = armStart;
				for (int c = 0; c < w.length(); c++) {
					ATNState nxt = (c + 1 == w.length()) ? stop : new BasicState();
					if (nxt != stop) { nxt.ruleIndex = i; atn.addState(nxt); }
					cur.addTransition(new AtomTransition(nxt, w.charAt(c)));
					cur = nxt;
				}
			}
			eps(m0, rs);
		}
		// Last rule: IDENT -> [a-z]+
		int idIdx = nRulesKw;
		RuleStartState idStart = new RuleStartState(); idStart.ruleIndex = idIdx;
		RuleStopState idStop = new RuleStopState(); idStop.ruleIndex = idIdx;
		idStart.stopState = idStop;
		atn.addState(idStart); atn.addState(idStop);
		atn.ruleToStartState[idIdx] = idStart; atn.ruleToStopState[idIdx] = idStop; atn.ruleToTokenType[idIdx] = idIdx + 1;
		BasicState idBody = new BasicState(); idBody.ruleIndex = idIdx; atn.addState(idBody);
		BasicState idLoop = new BasicState(); idLoop.ruleIndex = idIdx; atn.addState(idLoop);
		eps(idStart, idBody);
		idBody.addTransition(new RangeTransition(idLoop, 'a', 'z'));
		eps(idLoop, idBody);
		eps(idLoop, idStop);
		eps(m0, idStart);

		assertNull(LexerKeywordAnalyzer.analyze(atn, 0, 1));

		// 2. Keyword rule with altStarts[k].ruleIndex >= rsI.ruleIndex skipped (line 273!):
		//    Put IDENT at ruleIndex 0 and keyword "foo" at ruleIndex 1, but list keyword FIRST in modeStart transitions!
		ATN orderAtn = new ATN(ATNType.LEXER, 5);
		orderAtn.ruleToStartState = new RuleStartState[2];
		orderAtn.ruleToStopState = new RuleStopState[2];
		orderAtn.ruleToTokenType = new int[] { 1, 2 };
		TokensStartState om0 = new TokensStartState(); om0.ruleIndex = -1; orderAtn.addState(om0);
		orderAtn.modeToStartState.add(om0);
		orderAtn.defineDecisionState(om0);

		RuleStartState rId = new RuleStartState(); rId.ruleIndex = 0;
		RuleStopState sId = new RuleStopState(); sId.ruleIndex = 0; rId.stopState = sId;
		orderAtn.addState(rId); orderAtn.addState(sId);
		orderAtn.ruleToStartState[0] = rId; orderAtn.ruleToStopState[0] = sId;
		BasicState oBody = new BasicState(); oBody.ruleIndex = 0; orderAtn.addState(oBody);
		BasicState oLoop = new BasicState(); oLoop.ruleIndex = 0; orderAtn.addState(oLoop);
		eps(rId, oBody); oBody.addTransition(new RangeTransition(oLoop, 'a', 'z'));
		eps(oLoop, oBody); eps(oLoop, sId);

		RuleStartState rKw = new RuleStartState(); rKw.ruleIndex = 1;
		RuleStopState sKw = new RuleStopState(); sKw.ruleIndex = 1; rKw.stopState = sKw;
		orderAtn.addState(rKw); orderAtn.addState(sKw);
		orderAtn.ruleToStartState[1] = rKw; orderAtn.ruleToStopState[1] = sKw;
		BasicState k1 = new BasicState(); k1.ruleIndex = 1; orderAtn.addState(k1);
		BasicState k2 = new BasicState(); k2.ruleIndex = 1; orderAtn.addState(k2);
		rKw.addTransition(new AtomTransition(k1, 'f'));
		k1.addTransition(new AtomTransition(k2, 'o'));
		k2.addTransition(new AtomTransition(sKw, 'o'));

		// Mode lists rKw (ruleIndex 1) BEFORE rId (ruleIndex 0) -> triggers altStarts[k].ruleIndex >= rsI.ruleIndex (line 273!)
		eps(om0, rKw);
		eps(om0, rId);
		assertNull(LexerKeywordAnalyzer.analyze(orderAtn, 0, 1));
	}

	@Test
	public void testPredicateCseSupportAndSymbolResolverDeepBranches() throws Exception {
		// 1. PredicateCseSupport L186-187 (+2 L!) & L161: findDeclaringClass catching NoSuchMethodException -> returns null!
		Class<?>[] fdcSig = new Class<?>[] { Class.class, String.class, Class[].class };
		assertNull(ReflectTestSupport.invokeStatic(PredicateCseSupport.class, "findDeclaringClass",
			fdcSig, Object.class, "noSuchMethodOnObject", new Class<?>[0]));

		// 2. PredicateCseSupport.ClassPredPolicy L94 (eligible==true && cacheableByClass==false)
		//    & CachedEntry L136/L146 (hasLexer==true with lexerClassRef==null, targetLexer==null, wrong targetLexer)!
		Class<?> policyCls = Class.forName("org.antlr.v4.runtime.atn.PredicateCseSupport$ClassPredPolicy");
		Object nonCacheablePolicy = ReflectTestSupport.newInstance(policyCls,
			new Class<?>[] { boolean.class, boolean.class }, true, false);
		ATN pAtn = new ATN(ATNType.PARSER, 4);
		pAtn.ruleToStartState = new RuleStartState[0];
		pAtn.ruleToStopState = new RuleStopState[0];
		StubRecognizers.StubParser stubP = new StubRecognizers.StubParser(pAtn,
			new org.antlr.v4.runtime.CommonTokenStream(new org.antlr.v4.runtime.ListTokenSource(Collections.<org.antlr.v4.runtime.Token>emptyList())),
			new org.antlr.v4.runtime.VocabularyImpl(new String[0], new String[] { null, "" }),
			new String[0]);
		assertNull(ReflectTestSupport.invoke(nonCacheablePolicy, "resolveSharedOrNull",
			new Class<?>[] { org.antlr.v4.runtime.Recognizer.class, ATN.class, int.class, Class.class, String[].class },
			stubP, pAtn, pAtn.structuralEpoch(), null, null));

		Class<?> entryCls = Class.forName("org.antlr.v4.runtime.atn.PredicateCseSupport$CachedEntry");
		Object withLexEntry = ReflectTestSupport.newInstance(entryCls,
			new Class<?>[] { ATN.class, int.class, Class.class, PredicateCseSupport.PredicateCseTable.class },
			pAtn, 0, F12TopLevelTestLexer.class, PredicateCseSupport.PredicateCseTable.DISABLED);
		assertFalse((Boolean) ReflectTestSupport.invoke(withLexEntry, "isExpired", new Class<?>[0]));
		assertFalse((Boolean) ReflectTestSupport.invoke(withLexEntry, "matchesIdentity",
			new Class<?>[] { ATN.class, Class.class }, pAtn, null)); // targetLexer == null (L146!)
		assertFalse((Boolean) ReflectTestSupport.invoke(withLexEntry, "matchesIdentity",
			new Class<?>[] { ATN.class, Class.class }, pAtn, Object.class)); // wrong targetLexer (L146!)
		assertTrue((Boolean) ReflectTestSupport.invoke(withLexEntry, "matchesIdentity",
			new Class<?>[] { ATN.class, Class.class }, pAtn, F12TopLevelTestLexer.class));
		// Clear lexerClassRef to null while hasLexer == true -> hits L136 & L146 lexerClassRef == null!
		ReflectTestSupport.setField(withLexEntry, "lexerClassRef", null);
		assertTrue((Boolean) ReflectTestSupport.invoke(withLexEntry, "isExpired", new Class<?>[0]));
		assertFalse((Boolean) ReflectTestSupport.invoke(withLexEntry, "matchesIdentity",
			new Class<?>[] { ATN.class, Class.class }, pAtn, F12TopLevelTestLexer.class));

		// 3. PredicateCseTable L422 (predIndex < 0 & >= ids.length), CrossDecisionPredCache L621 (slotKey != canonicalId collision),
		//    isPredRecorded L732 (RULE_COLLISION with null overflowMap & missing key), assembleTable L806 (empty overflowMap)!
		PredicateCseSupport.PredicateCseTable tbl = new PredicateCseSupport.PredicateCseTable(
			true, false, false, new int[] { 1, 65 }, new int[] { 0, 0 }, null, null, null, 65);
		assertEquals(0, tbl.canonicalId(stubP, new SemanticContext.Predicate(0, -1, false))); // idx < 0 (L422)
		assertEquals(0, tbl.canonicalId(stubP, new SemanticContext.Predicate(0, 99, false))); // idx >= ids.length (L422)
		assertEquals(1, tbl.canonicalId(stubP, new SemanticContext.Predicate(0, 0, false)));

		// L621: two predicates with canonicalIds 1 and 65 (both map to slot 1 mod 64!) in the SAME epoch -> slotEpoch matches, slotKey mismatches!
		PredicateCseSupport.CrossDecisionPredCache cseMemo = new PredicateCseSupport.CrossDecisionPredCache();
		cseMemo.reset();
		ReflectTestSupport.setField(cseMemo, "cseTable", tbl);
		SemanticContext.Predicate predSlotA = new SemanticContext.Predicate(0, 0, false); // canonicalId = 1
		SemanticContext.Predicate predSlotB = new SemanticContext.Predicate(0, 1, false); // canonicalId = 65 (same slot!)
		cseMemo.evalUnmemoized(stubP, predSlotA);
		cseMemo.evalUnmemoized(stubP, predSlotB); // hits L621 slotEpoch[slot] == epoch && slotKey[slot] != canonicalId!
		cseMemo.evalUnmemoized(stubP, predSlotB); // cache hit!

		// L732: isPredRecorded with RULE_COLLISION (-2) & null overflowMap / empty overflowMap!
		Class<?>[] iprSig = new Class<?>[] { int.class, int.class, int.class, int[].class, java.util.Map.class };
		int[] ruleIdxArr = new int[] { -2 }; // RULE_COLLISION
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(PredicateCseSupport.class, "isPredRecorded",
			iprSig, 1, 0, 1, ruleIdxArr, null));
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(PredicateCseSupport.class, "isPredRecorded",
			iprSig, 1, 0, 1, ruleIdxArr, new java.util.HashMap<Long, Integer>()));

		// L806: assembleTable with non-null EMPTY overflowMap!
		Class<?>[] asmSig = new Class<?>[] {
			boolean.class, boolean.class, int[].class, int[].class, java.util.Map.class, java.util.Map.class,
			PredicateRuntimeSymbolResolver.class, int.class
		};
		PredicateCseSupport.PredicateCseTable assembled = (PredicateCseSupport.PredicateCseTable)
			ReflectTestSupport.invokeStatic(PredicateCseSupport.class, "assembleTable", asmSig,
				false, false, new int[0], new int[0], new java.util.HashMap<Long, Integer>(),
				new java.util.HashMap<String, Integer>(), null, 0);
		assertNotNull(assembled);

		// 4. PredicateRuntimeSymbolResolver L59 (empty symbolicName ""), L119 (attachedLexerRef == null),
		//    L128 (getPackage() == null via int[].class), L141 (verifyUnshadowedField walk to Object.class),
		//    L184 & L193 (isDeclaredLexerChannel attachedChannelNames mismatches & static channelNames mismatch)!
		PredicateRuntimeSymbolResolver symRes = new PredicateRuntimeSymbolResolver(
			stubP, F12TopLevelTestLexer.class, new String[] { "DEFAULT_TOKEN_CHANNEL", "HIDDEN" });
		// L59 covered by VocabularyImpl returning "" for token type 1!
		// L128: resolveLexerClass with parserClass.getPackage() == null (array class has null Package!)
		assertNull(ReflectTestSupport.invoke(symRes, "resolveLexerClass",
			new Class<?>[] { Class.class, String.class }, int[].class, "NoSuchLexer"));
		// L119: attachedLexerSimpleName matches qualifier while attachedLexerRef == null (falls through to Class.forName)!
		ReflectTestSupport.setField(symRes, "attachedLexerRef", null);
		assertEquals(F12TopLevelTestLexer.class, ReflectTestSupport.invoke(symRes, "resolveLexerClass",
			new Class<?>[] { Class.class, String.class }, StubRecognizers.StubParser.class, "F12TopLevelTestLexer"));
		// L141: verifyUnshadowedField walking class hierarchy to Object.class without finding field -> unshadowed (true!)
		assertTrue((Boolean) ReflectTestSupport.invokeStatic(PredicateRuntimeSymbolResolver.class, "verifyUnshadowedField",
			new Class<?>[] { Class.class, String.class, int.class }, StubRecognizers.StubParser.class, "NON_EXISTENT_CONST", 1));
		// L184 & L193: isDeclaredLexerChannel with wrong lexClass, value < 0, value >= length, wrong name!
		Class<?>[] dlcSig = new Class<?>[] { Class.class, String.class, int.class };
		PredicateRuntimeSymbolResolver symRes2 = new PredicateRuntimeSymbolResolver(
			stubP, F12TopLevelTestLexer.class, new String[] { "DEFAULT_TOKEN_CHANNEL", "HIDDEN" });
		assertTrue((Boolean) ReflectTestSupport.invoke(symRes2, "isDeclaredLexerChannel",
			dlcSig, F12TopLevelTestLexer.class, "HIDDEN", 1));
		assertFalse((Boolean) ReflectTestSupport.invoke(symRes2, "isDeclaredLexerChannel",
			dlcSig, F12TopLevelTestLexer.class, "HIDDEN", -1)); // value < 0
		assertFalse((Boolean) ReflectTestSupport.invoke(symRes2, "isDeclaredLexerChannel",
			dlcSig, F12TopLevelTestLexer.class, "HIDDEN", 99)); // value >= length
		assertFalse((Boolean) ReflectTestSupport.invoke(symRes2, "isDeclaredLexerChannel",
			dlcSig, F12TopLevelTestLexer.class, "OTHER", 1)); // name mismatch
		assertFalse((Boolean) ReflectTestSupport.invoke(symRes2, "isDeclaredLexerChannel",
			dlcSig, Object.class, "HIDDEN", 1)); // attachedLexerRef.get() != lexClass
	}
}
