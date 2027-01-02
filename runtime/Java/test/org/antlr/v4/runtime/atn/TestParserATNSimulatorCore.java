/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.dfa.*;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.*;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestConflictDetectorAndWarmSll.cfg;
import static org.antlr.v4.runtime.atn.TestConflictDetectorAndWarmSll.cfgs;
import static org.antlr.v4.runtime.atn.TestParserATNSimulatorBranchesAndClosure.buildTwoAltSeqAtn;
import static org.junit.Assert.*;

/**
 * Core {@link ParserATNSimulator} unit tests: basic prediction, LL(1) dense/overflow
 * and static reject bounds, precedence filtering, no-viable-alt handling, null-parser
 * and generic-stream fallbacks, CAS/context-edge mechanics, and token-stream fill/reset.
 */
public class TestParserATNSimulatorCore {

	// ---- Shared package-private fixtures for ParserATNSimulator test suites ----

	static void epsAll(ATNState src, ATNState... dsts) {
		for (ATNState dst : dsts) {
			eps(src, dst);
		}
	}

	static BasicState[] basics(AtnBuilder b, int ruleIndex, int count) {
		BasicState[] out = new BasicState[count];
		for (int i = 0; i < count; i++) {
			out[i] = b.basic(ruleIndex);
		}
		return out;
	}

	static BasicBlockStartState singleRuleBlock(AtnBuilder b) {
		RuleStartState r0 = b.rule(0);
		BasicBlockStartState dec = b.block(0);
		eps(r0, dec);
		eps(dec.endState, r0.stopState);
		return dec;
	}

	static ATN finish(AtnBuilder b) {
		b.atn.decisionToDFA = null;
		return b.build();
	}

	static void callAtom(ATNState from, RuleStartState target, ATNState follow, ATNState after, int tok) {
		call(from, target, 0, follow);
		atom(follow, after, tok);
	}

	static void setTargets(DFAState s, int[] syms, DFAState... targets) {
		for (int i = 0; i < syms.length; i++) {
			s.setTarget(syms[i], targets[i]);
		}
	}

	static BasicState basic(int num) {
		BasicState s = new BasicState();
		s.stateNumber = num;
		return s;
	}

	static BitSet bitset(int... alts) {
		BitSet b = new BitSet();
		for (int a : alts) {
			b.set(a);
		}
		return b;
	}

	static ParserRuleContext nestCtx(ParserRuleContext base, int invokingState, int depth) {
		ParserRuleContext ctx = base;
		for (int i = 0; i < depth; i++) {
			ctx = new ParserRuleContext(ctx, invokingState);
		}
		return ctx;
	}

	static ATN sllDecision(ATN atn) {
		atn.decisionToState.get(0).sll = true;
		atn.decisionToDFA[0] = new DFA(atn.decisionToState.get(0), 0);
		return atn;
	}

	static ParserATNSimulator noLl1(ATN atn) {
		ParserATNSimulator sim = new ParserATNSimulator(atn);
		sim.optimize_ll1 = false;
		return sim;
	}

	static int predict(ParserATNSimulator sim, int... toks) {
		return sim.adaptivePredict(primedStream(toks), 0, ParserRuleContext.EMPTY);
	}

	static int predict(ParserATNSimulator sim, int dec, ParserRuleContext ctx, int... toks) {
		return sim.adaptivePredict(primedStream(toks), dec, ctx);
	}

	static int predict(ParserATNSimulator sim, ParserRuleContext ctx, boolean useCtx, int... toks) {
		return sim.adaptivePredict(primedStream(toks), 0, ctx, useCtx);
	}

	static int seekPredict(ParserInterpreter p, int dec, ParserRuleContext ctx, boolean useCtx) {
		p.getInputStream().seek(0);
		return p.getInterpreter().adaptivePredict(p.getInputStream(), dec, ctx, useCtx);
	}

	static void runAtIndex(TokenStream ts, int targetIdx, Runnable action) {
		int saved = ts.index();
		ts.seek(targetIdx);
		try {
			action.run();
		}
		finally {
			ts.seek(saved);
		}
	}

	static ParserInterpreter parser(ATN atn, List<String> rules, int... toks) {
		return createParser(atn, vocabABC(), rules, toks);
	}

	static ParserInterpreter primedParser(ATN atn, int... toks) {
		return primedParser(atn, Collections.singletonList("s"), toks);
	}

	static ParserInterpreter primedParser(ATN atn, List<String> rules, int... toks) {
		ParserInterpreter p = parser(atn, rules, toks);
		p.getInputStream().LA(1);
		return p;
	}

	static ParserInterpreter predInterpreter(ATN atn, boolean result, int... toks) {
		return new ParserInterpreter("P", vocabABC(), Collections.singletonList("s"), atn, streamOf(toks)) {
			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				return result;
			}
		};
	}

	static DFAState makeMidState(DFA dfa, int uniqueStateNum) {
		return dfa.addState(new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(),
			cfgs(cfg(basic(uniqueStateNum), 1, PredictionContext.EMPTY_LOCAL)).clone(true)));
	}

	static DFAState makeAcceptState(DFA dfa, int alt, boolean conflicted, boolean predicated) {
		ATNConfigSet cs = cfgs(cfg(basic(50 + alt + (conflicted ? 100 : 0) + (predicated ? 200 : 0)),
			alt, PredictionContext.EMPTY_LOCAL));
		if (conflicted) {
			cs.add(cfg(basic(70 + alt), alt + 1, PredictionContext.EMPTY_LOCAL));
			cs.setConflictInfo(new ConflictInfo(bitset(alt, alt + 1), false));
		}
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cs.clone(true));
		s.setAcceptState(new AcceptStateInfo(alt));
		if (predicated) {
			s.predicates = new DFAState.PredPrediction[] { new DFAState.PredPrediction(SemanticContext.NONE, alt) };
		}
		return dfa.addState(s);
	}

	static ATN buildSimpleDecisionAtn(boolean precedence, boolean sllFlag) {
		AtnBuilder b = AtnBuilder.parser(16);
		RuleStartState r0 = b.rule(0, precedence);
		DecisionState dec = precedence ? b.add(new StarLoopEntryState(), 0) : b.block(0);
		if (precedence) {
			((StarLoopEntryState) dec).precedenceRuleDecision = true;
			b.atn.defineDecisionState(dec);
		}
		dec.sll = sllFlag;
		BasicState[] a = basics(b, 0, 2);
		eps(r0, dec);
		epsAll(dec, a[0], a[1]);
		atom(a[0], r0.stopState, 1);
		b.chainAtoms(0, a[1], r0.stopState, 2, 3);
		return finish(b);
	}

	static ATN buildPrecAtn() {
		AtnBuilder b = AtnBuilder.parser(6);
		RuleStartState r0 = b.precRule(0);
		StarLoopEntryState loop = b.starLoop(0);
		loop.precedenceRuleDecision = true;
		StarBlockStartState blk = (StarBlockStartState) loop.transition(0).target;
		LoopEndState loopEnd = (LoopEndState) loop.transition(1).target;
		b.atn.defineDecisionState(blk);
		BasicState[] s = basics(b, 0, 2);
		atom(r0, loop, 1);
		eps(blk, s[0]);
		precPred(s[0], s[1], 2);
		atom(s[1], blk.endState, 2);
		eps(loopEnd, r0.stopState);
		return finish(b);
	}

	static ATN eofThenWildcard() {
		AtnBuilder b = AtnBuilder.parser(1);
		BasicBlockStartState block = singleRuleBlock(b);
		BasicState[] s = basics(b, 0, 3);
		eps(block, s[0]);
		atom(s[0], s[1], Token.EOF);
		eps(s[1], block.endState);
		wild(s[1], s[2]);
		return finish(b);
	}

	static ATN buildEInTwoCallers() {
		AtnBuilder b = AtnBuilder.parser(4);
		BasicBlockStartState sDec = singleRuleBlock(b);
		RuleStartState a = b.rule(1);
		RuleStartState br = b.rule(2);
		RuleStartState e = b.rule(3);
		BasicState[] st = basics(b, 0, 4);
		epsAll(sDec, st[0], st[2]);
		atom(st[0], st[1], 1);
		call(st[1], a, 0, sDec.endState);
		atom(st[2], st[3], 2);
		call(st[3], br, 0, sDec.endState);

		BasicState aAfter = b.basic(1);
		BasicState bAfter = b.basic(2);
		callAtom(a, e, aAfter, a.stopState, 3);
		call(br, e, 0, bAfter);
		b.chainAtoms(2, bAfter, br.stopState, 4, 3);

		BasicBlockStartState eDec = b.block(3);
		BasicState eInt = b.basic(3);
		eps(e, eDec);
		epsAll(eDec, eInt, eDec.endState);
		atom(eInt, eDec.endState, 4);
		eps(eDec.endState, e.stopState);
		epsAll(e.stopState, aAfter, bAfter);
		return finish(b);
	}

	private static ATN buildSingleAltDecisionAtn(int maxTokenType) {
		AtnBuilder b = AtnBuilder.parser(maxTokenType);
		BasicBlockStartState dec = singleRuleBlock(b);
		BasicState alt = b.basic(0);
		eps(dec, alt);
		atom(alt, dec.endState, 1);
		return finish(b);
	}

	static void resetAndParse(ParserInterpreter p) {
		p.getInputStream().seek(0);
		p.reset();
		assertNotNull(p.parse(0));
	}

	private static void resetPrecMiss(ATN atn) {
		atn.clearDFA();
		atn.precedenceLL1 = null;
		atn.ll1Table = new ATN.Ll1Table(new byte[17], 17, 1);
	}

	private static TokenSource failingSource(final Token[] emit, final String errMsg) {
		final int[] calls = { 0 };
		return new ListTokenSource(Arrays.asList(emit), errMsg) {
			@Override
			public Token nextToken() {
				int idx = calls[0]++;
				if (idx < emit.length) {
					return emit[idx];
				}
				if (idx == emit.length) {
					throw new IllegalStateException(errMsg);
				}
				throw new AssertionError("fill() finally must NOT re-invoke tokenSource.nextToken()");
			}
		};
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testBasicPredictionsLoopsTransitionsNamesAndRawUniqueAlt() {
		List<String> sRule = Collections.singletonList("s");
		ATN aOrB = ATNTestHelpers.buildParserAorB();
		ParserInterpreter p = parser(aOrB, sRule, 1);
		ParserATNSimulator sim = p.getInterpreter();
		assertTrue(sim.getPredictionMode() == PredictionMode.LL && sim.getParser() != null
			&& "TestParser".equals(p.getGrammarFileName()) && p.parse(0) != null);
		resetAndParse(p);
		assertNotNull(parser(aOrB, sRule, 2).parse(0));

		sim.clearDFA();
		sim.reset();
		ParserATNSimulator bare = new ParserATNSimulator(aOrB);
		assertTrue(sim.getTokenName(1) != null && sim.getTokenName(Token.EOF) != null
			&& sim.getLookaheadName(p.getInputStream()) != null && sim.getRuleName(0) != null
			&& "<rule -1>".equals(sim.getRuleName(-1)) && bare.getParser() == null
			&& bare.getTokenName(1) != null && bare.getTokenName(Token.EOF).contains("EOF")
			&& bare.getRuleName(99) != null && "<rule -1>".equals(bare.getRuleName(-1)));

		ATNConfig c1 = cfg(aOrB.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig c2 = cfg(aOrB.ruleToStartState[0], 1, PredictionContext.EMPTY_LOCAL);
		ATNConfig c3 = cfg(aOrB.ruleToStartState[0], 2, PredictionContext.EMPTY_LOCAL);
		assertTrue(bare.getUniqueAlt(Arrays.asList(c1, c2)) == 1
			&& bare.getUniqueAlt(Arrays.asList(c1, c3)) == ATN.INVALID_ALT_NUMBER
			&& bare.getUniqueAlt(Collections.<ATNConfig>emptyList()) == ATN.INVALID_ALT_NUMBER);

		ATN star = ATNTestHelpers.buildParserAStar();
		ATN opt = ATNTestHelpers.buildParserOptionalAthenB();
		for (int[] seq : new int[][] { {}, { 1 }, { 1, 1, 1 } }) {
			assertNotNull(parser(star, sRule, seq).parse(0));
		}
		assertTrue(parser(ATNTestHelpers.buildParserAPlus(), sRule, 1, 1).parse(0) != null
			&& parser(opt, sRule, 2).parse(0) != null && parser(opt, sRule, 1, 2).parse(0) != null
			&& parser(ATNTestHelpers.buildParserRuleCall(), Arrays.asList("s", "t"), 1).parse(0) != null
			&& parser(ATNTestHelpers.buildParserWildcardThenB(), sRule, 3, 2).parse(0) != null);

		// Ambiguity + listeners + context-sensitive (SLL & force_global_context with optimize_ll1=true) + predicates
		ParserInterpreter amb = parser(ATNTestHelpers.buildParserAmbiguousAA(), sRule, 1);
		amb.removeErrorListeners();
		amb.addErrorListener(new DiagnosticErrorListener(false));
		amb.addErrorListener(new BaseErrorListener());
		amb.getInterpreter().reportAmbiguities = true;
		amb.getInterpreter().setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertNotNull(amb.parse(0));

		ParserInterpreter cs1 = parser(ATNTestHelpers.buildParserContextSensitive(), Arrays.asList("s", "t"), 1, 1);
		cs1.getInterpreter().setPredictionMode(PredictionMode.SLL);
		assertNotNull(cs1.parse(0));
		cs1.getInterpreter().setPredictionMode(PredictionMode.LL);
		cs1.getInterpreter().force_global_context = true;
		resetAndParse(cs1);

		ATN predAtn = ATNTestHelpers.buildParserWithPredicate();
		assertTrue(predInterpreter(predAtn, true, 1).parse(0) != null && predInterpreter(predAtn, false, 2).parse(0) != null);
		try {
			predInterpreter(predAtn, false, 1).parse(0);
		}
		catch (RecognitionException ignored) {
		}
		ParserInterpreter predLL = predInterpreter(ATNTestHelpers.buildParserWithPredicate(), true, 1);
		predLL.getInterpreter().optimize_ll1 = false;
		assertNotNull(predLL.parse(0));

		// Action, PrecedencePredicate, Set, NotSet transitions + deprecated 3-arg RuleTransition.matches
		AtnBuilder actB = AtnBuilder.parser(2);
		BasicBlockStartState ablk = singleRuleBlock(actB);
		BasicState[] as = basics(actB, 0, 2);
		action(ablk, as[0], 0, 0, false);
		atom(as[0], ablk.endState, 1);
		precPred(ablk, as[1], 0);
		atom(as[1], ablk.endState, 2);
		ATN actAtn = finish(actB);
		assertTrue(parser(actAtn, sRule, 1).parse(0) != null && parser(actAtn, sRule, 2).parse(0) != null
			&& !new RuleTransition(actAtn.ruleToStartState[0], 0, actAtn.ruleToStopState[0]).matches(1, 0, 10));

		AtnBuilder setB = AtnBuilder.parser(5);
		BasicBlockStartState sblk = singleRuleBlock(setB);
		BasicState[] ss = basics(setB, 0, 2);
		epsAll(sblk, ss[0], ss[1]);
		set(ss[0], sblk.endState, IntervalSet.of(1, 2));
		notSet(ss[1], sblk.endState, IntervalSet.of(1));
		ATN setAtn = finish(setB);
		assertTrue(parser(setAtn, sRule, 1).parse(0) != null && parser(setAtn, sRule, 2).parse(0) != null);

		ParserInterpreter bad = parser(ATNTestHelpers.buildParserAorB(), sRule, 3);
		bad.removeErrorListeners();
		bad.setErrorHandler(new BailErrorStrategy());
		assertThrows(RuntimeException.class, () -> bad.parse(0));

		ParserInterpreter pFlag = parser(ATNTestHelpers.buildParserAorB(), sRule, 1);
		ParserATNSimulator flagSim = pFlag.getInterpreter();
		flagSim.reportAmbiguities = true;
		flagSim.optimize_unique_closure = true;
		flagSim.optimize_tail_calls = true;
		flagSim.tail_call_preserves_sll = true;
		flagSim.treat_sllk1_conflict_as_ambiguity = true;
		assertNotNull(pFlag.parse(0));
		pFlag.getInputStream().seek(0);
		pFlag.reset();
		assertTrue(flagSim.adaptivePredict(pFlag.getInputStream(), 0, new ParserRuleContext()) >= 1
			&& seekPredict(pFlag, 0, new ParserRuleContext(), true) >= 1);
		assertThrows(NullPointerException.class, () -> flagSim.dumpDeadEndConfigs(new NoViableAltException(pFlag)));

		ParserInterpreter rec = parser(ATNTestHelpers.buildParserAorB(), sRule, 1);
		rec.enterRecursionRule(new ParserRuleContext(), 0, 0, 0);
		assertTrue(rec.getPrecedence() >= 0 && rec.parse(0) != null);
	}

	@Test
	public void testNullParserGenericStreamAndPrecedenceFilterAndNoViableDump() {
		ParserATNSimulator bare = new ParserATNSimulator(buildSingleAltDecisionAtn(2));
		CommonTokenStream implicitEof = new CommonTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "t1"))));
		implicitEof.seek(0);
		implicitEof.fill();
		assertTrue(bare.adaptivePredict(implicitEof, 0, ParserRuleContext.EMPTY) == 1 && implicitEof.index() == 0
			&& predict(bare, 0, null, 1) == 1 && predict(bare, 1) == 1);
		assertEquals(1, predict(bare, 2));

		BufferedTokenStream generic = new BufferedTokenStream(new ListTokenSource(Collections.<Token>singletonList(new CommonToken(1, "t1"))));
		generic.LA(1);
		ParserATNSimulator genSim = StubRecognizers.stubParser(buildSingleAltDecisionAtn(1), generic, "s").getInterpreter();
		assertTrue(genSim.adaptivePredict(generic, 0, ParserRuleContext.EMPTY) == 1
			&& genSim.adaptivePredict(bufferedStream(1), 0, ParserRuleContext.EMPTY) == 1);

		ParserInterpreter p = primedParser(ATNTestHelpers.buildParserAorB(), 1);
		ParserATNSimulator sim = p.getInterpreter();
		sim.optimize_ll1 = false;
		sim.reportAmbiguities = true;

		BasicState st = basic(42);
		PredictionContextCache cache = new PredictionContextCache();
		ATNConfigSet filtered = sim.applyPrecedenceFilter(
			cfgs(cfg(st, 1, PredictionContext.EMPTY_FULL), cfg(st, 2, PredictionContext.EMPTY_FULL)),
			ParserRuleContext.emptyContext(), cache);
		ATNConfig supAlt2 = cfg(st, 2, PredictionContext.EMPTY_FULL);
		supAlt2.setPrecedenceFilterSuppressed(true);
		assertTrue(filtered.size() >= 1 && (!PredictionMode.getAlts(filtered).get(2) || filtered.size() < 2)
			&& PredictionMode.getAlts(sim.applyPrecedenceFilter(cfgs(cfg(st, 1, PredictionContext.EMPTY_FULL), supAlt2),
				ParserRuleContext.EMPTY, cache)).get(2));

		ParserInterpreter badP = primedParser(ATNTestHelpers.buildParserAorB(), 3);
		badP.getInterpreter().optimize_ll1 = false;
		BasicState sEdge = new BasicState();
		sEdge.addTransition(new AtomTransition(sEdge, 1));
		java.io.PrintStream origErr = muteErr();
		try {
			badP.getInterpreter().dumpDeadEndConfigs(new NoViableAltException(badP, badP.getInputStream(),
				badP.getInputStream().LT(1), badP.getInputStream().LT(1),
				cfgs(cfg(sEdge, 1, PredictionContext.EMPTY_LOCAL)), ParserRuleContext.emptyContext()));
			sim.dumpDeadEndConfigs(new NoViableAltException(p, p.getInputStream(),
				p.getInputStream().LT(1), p.getInputStream().LT(1),
				cfgs(cfg(new BasicState(), 1, PredictionContext.EMPTY_LOCAL)), p.getContext()));
		}
		finally {
			System.setErr(origErr);
		}
		assertTrue(badP.getInterpreter().adaptivePredict(badP.getInputStream(), 0, ParserRuleContext.emptyContext()) >= 1);

		AtnBuilder pb = AtnBuilder.parser(3);
		RuleStartState r0 = pb.precRule(0);
		StarLoopEntryState entry = pb.starLoop(0);
		entry.precedenceRuleDecision = true;
		StarBlockStartState starBlk = (StarBlockStartState) entry.transition(0).target;
		LoopEndState loopEnd = (LoopEndState) entry.transition(1).target;
		BasicState primary = pb.basic(0);
		eps(r0, entry);
		atom(starBlk, starBlk.endState, 2);
		starBlk.endState.removeTransition(0);
		precPred(starBlk.endState, entry.loopBackState, 0);
		eps(loopEnd, primary);
		atom(primary, r0.stopState, 1);
		ParserInterpreter precP = createParser(finish(pb), vocabOf("INT", "MUL"), Collections.singletonList("e"), 1);
		precP.getInterpreter().optimize_ll1 = false;
		precP.enterRecursionRule(new ParserRuleContext(), r0.stateNumber, 0, 0);
		assertTrue(precP.getInterpreter().adaptivePredict(precP.getInputStream(), 0, precP.getContext()) >= 1);
	}

	@Test
	public void testLl1DenseOverflowStaticRejectPrecedenceCasAndContextEdges() {
		ATN.Ll1Table normal = new ATN.Ll1Table(new byte[] { 0, 2, 0, 0, 3, 0 }, 3, 2);
		assertTrue(normal.probe(0, 1) == 2 && normal.probe(1, 1) == 3);
		for (int[] bad : new int[][] { { -1, 1 }, { 0, -1 }, { 2, 1 }, { 0, 3 } }) {
			assertEquals(0, normal.probe(bad[0], bad[1]));
		}
		assertTrue(new ATN.Ll1Table(new byte[4], 0, 1).probe(0, 0) == 0
			&& new ATN.Ll1Table(new byte[4], 2, 0).probe(0, 0) == 0
			&& new ATN.Ll1Table(new byte[4], Integer.MAX_VALUE, 2).probe(0, 0) == 0);

		PredictionContext ef = PredictionContext.EMPTY_FULL;
		assertTrue(PredictionContext.calculateHashCode(new PredictionContext[] { ef }, new int[] { 7 }, 1) == PredictionContext.calculateHashCode(ef, 7)
			&& PredictionContext.calculateHashCode(new PredictionContext[] { null }, new int[] { 7 }, 1)
				== PredictionContext.calculateHashCode((PredictionContext) null, 7)
			&& PredictionContext.calculateHashCode(ef, 7) != PredictionContext.calculateHashCode((PredictionContext) null, 7)
			&& PredictionContext.calculateHashCodePair(null, 1, null, 2)
				== PredictionContext.calculateHashCode(new PredictionContext[] { null, null }, new int[] { 1, 2 }, 2)
			&& PredictionContext.calculateHashCodePair(ef, 1, null, 2)
				== PredictionContext.calculateHashCode(new PredictionContext[] { ef, null }, new int[] { 1, 2 }, 2));

		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		lexAtn.ensureStaticLl1Seeded();
		lexAtn.ensureStaticLl1Seeded();
		ATN mismatchAtn = ATNTestHelpers.buildParserAorB();
		mismatchAtn.ll1Table = new ATN.Ll1Table(new byte[1], mismatchAtn.ll1Table.stride, 1);
		mismatchAtn.ensureStaticLl1Seeded();
		assertEquals(ATN.INVALID_ALT_NUMBER, mismatchAtn.cachedPrecedenceAlt(0, 0, 1));
		ATN nullLl1Atn = ATNTestHelpers.buildParserAorB();
		nullLl1Atn.ll1Table = null;
		nullLl1Atn.ensureStaticLl1Seeded();

		ATN atn = ATNTestHelpers.buildParserAorB();
		atn.buildAndPublishStaticSummary();
		atn.ensureStaticLl1Seeded();
		atn.ensureLl1Dense(1);
		atn.LL1Table.put(1, 1);
		atn.LL1Table.put(2, 2);
		ParserInterpreter p1 = primedParser(atn, 1);
		ParserATNSimulator sim = p1.getInterpreter();
		resetAndParse(p1);
		resetAndParse(p1);
		assertTrue(atn.ll1Table.dense[1] == 1 && atn.ll1Table.dense[2] == 2
			&& primedParser(atn, 2).parse(0) != null
			&& sim.tryFastLl1(p1.getInputStream(), -1) == 0 && sim.tryFastLl1(p1.getInputStream(), 99) == 0
			&& sim.tryFastLl1(primedStream(99), 0) == 0 && sim.tryFastSll(primedStream(99), 0) == 0
			&& sim.tryFastLl1(primedStream(), 0) == 0 && sim.tryFastSll(primedStream(), 0) == 0
			&& predict(sim, 99) == 1);
		assertThrows(ArrayIndexOutOfBoundsException.class, () -> sim.adaptivePredict(p1.getInputStream(), -1, ParserRuleContext.emptyContext()));
		assertThrows(ArrayIndexOutOfBoundsException.class, () -> sim.tryFastSll(p1.getInputStream(), -1));

		atn.LL1Table.clear();
		atn.ll1Table = null;
		// After predict(sim, 99) built s0, buildParserAorB()'s s0 is a local exact conflict (B2) -> tryFastSll returns 1.
		assertTrue(sim.tryFastSll(p1.getInputStream(), 0) == 1 && sim.tryFastLl1(p1.getInputStream(), 0) == 0);
		resetAndParse(p1);
		resetAndParse(p1);
		atn.ensureLl1Dense(0);
		assertTrue(sim.tryFastSll(p1.getInputStream(), 0) == 1
			&& sim.adaptivePredict(p1.getInputStream(), 0, ParserRuleContext.emptyContext()) == 1);
		atn.ll1Table = new ATN.Ll1Table(new byte[1], 1000, 1);
		resetAndParse(p1);
		sim.clearDFA();
		assertEquals(0, sim.tryFastSll(p1.getInputStream(), 0));
		atn.ll1Table = new ATN.Ll1Table(new byte[1], 1000, 1);
		resetAndParse(p1);
		atn.ll1Table = new ATN.Ll1Table(new byte[1], 1, 1);
		assertEquals(1, seekPredict(p1, 0, ParserRuleContext.emptyContext(), false));
		atn.ll1Table = new ATN.Ll1Table(new byte[] { 0, (byte) 200, 2 }, 3, 1);
		p1.getInputStream().seek(0);
		assertTrue(sim.tryFastLl1(p1.getInputStream(), 0) == 200 && sim.tryFastSll(p1.getInputStream(), 0) == 200
			&& sim.adaptivePredict(p1.getInputStream(), 0, ParserRuleContext.emptyContext()) == 200);

		ATN rejAtn = ATNTestHelpers.buildParserAorB();
		ParserInterpreter pRej = primedParser(rejAtn, 1);
		pRej.setState(0);
		ParserATNSimulator simRej = pRej.getInterpreter();
		Runnable rejPred = () -> simRej.adaptivePredict(pRej.getInputStream(), 0, ParserRuleContext.EMPTY);
		rejAtn.ll1Table = new ATN.Ll1Table(new byte[] { 0, (byte) ATN.LL1_NO_VIABLE_ALT, 2, (byte) ATN.LL1_NO_VIABLE_ALT }, 4, 1);
		assertThrows(NoViableAltException.class, rejPred::run);
		simRej.optimize_ll1 = false;
		assertEquals(1, simRej.adaptivePredict(pRej.getInputStream(), 0, ParserRuleContext.EMPTY));
		simRej.optimize_ll1 = true;
		rejAtn.staticSummary = null;
		pRej.getInputStream().seek(0);
		assertTrue(simRej.tryFastLl1(pRej.getInputStream(), 0) == 0 && simRej.tryFastSll(pRej.getInputStream(), 0) == 0);
		assertThrows(NoViableAltException.class, () -> simRej.adaptivePredict(pRej.getInputStream(), 0, null));
		assertThrows(NoViableAltException.class, () -> seekPredict(pRej, 0, ParserRuleContext.EMPTY, false));
		rejAtn.getStaticSummary();
		DecisionState savedDs = rejAtn.decisionToState.get(0);
		rejAtn.decisionToState.set(0, null);
		assertThrows(NoViableAltException.class, rejPred::run);
		rejAtn.decisionToState.clear();
		assertThrows(NoViableAltException.class, rejPred::run);
		rejAtn.decisionToState.add(savedDs);
		assertEquals(2, predict(primedParser(rejAtn, 2).getInterpreter(), ParserRuleContext.EMPTY, false, 2));
		assertThrows(NoViableAltException.class, () -> predict(simRej, 3));
		rejAtn.ll1Table = new ATN.Ll1Table(new byte[4], 4, 2);
		assertEquals(1, predict(simRej, 1));
		assertThrows(IndexOutOfBoundsException.class, () -> simRej.adaptivePredict(primedStream(1), -1, ParserRuleContext.EMPTY, false));

		// Null-parser 2-token warm slow, BufferedTokenStream, precedence LL1/cachePrecedenceAlt/merge/filterStartPrecedence
		ATN twoTok = buildTwoAltSeqAtn(3, false, false, new int[] { 1, 1 }, new int[] { 1, 2 });
		ParserATNSimulator nullSim = noLl1(twoTok);
		BufferedTokenStream bts = bufferedStream(1, 1);
		assertTrue(predict(nullSim, 1, 1) == 1 && predict(nullSim, 1, 2) == 2
			&& nullSim.adaptivePredict(bts, 0, ParserRuleContext.EMPTY) == 1);
		ParserInterpreter nonNullTwo = primedParser(twoTok, 1, 1);
		nonNullTwo.getInterpreter().optimize_ll1 = false;
		bts.seek(0);
		assertEquals(1, nonNullTwo.getInterpreter().adaptivePredict(bts, 0, ParserRuleContext.EMPTY));

		ATN precSummaryAtn = buildPrecAtn();
		precSummaryAtn.buildAndPublishStaticSummary();
		precSummaryAtn.ensureStaticLl1Seeded();
		precSummaryAtn.precedenceLL1 = null;
		ATNLl1TableSupport.mergePrecedenceFromSummary(precSummaryAtn, precSummaryAtn.getStaticSummary());
		ATNLl1TableSupport.mergePrecedenceFromSummary(precSummaryAtn, precSummaryAtn.getStaticSummary());

		ATN precAtn = buildSimpleDecisionAtn(true, false);
		ParserInterpreter pPrec = primedParser(precAtn, 1);
		ParserInterpreter emptyPrec = new ParserInterpreter("P.g4", vocabABC(), Collections.singletonList("e"), precAtn, primedStream(1)) {
			{ _precedenceStack.clear(); }
		};
		emptyPrec.removeErrorListeners();
		DFA precDfa = precAtn.decisionToDFA[0];
		assertTrue(emptyPrec.getPrecedence() == -1 && precDfa.isPrecedenceDfa()
			&& pPrec.getInterpreter().getStartState(precDfa, pPrec.getInputStream(), ParserRuleContext.EMPTY, false) == null);

		resetPrecMiss(precAtn);
		assertTrue(predict(pPrec.getInterpreter(), ParserRuleContext.EMPTY, false, 1) == 1
			&& pPrec.getInterpreter().getStartState(precDfa, pPrec.getInputStream(), ParserRuleContext.EMPTY, false) != null);
		resetPrecMiss(precAtn);
		assertEquals(1, predict(emptyPrec.getInterpreter(), ParserRuleContext.EMPTY, false, 1));
		resetPrecMiss(precAtn);
		SimulatorState precStart = pPrec.getInterpreter().computeStartState(precDfa, ParserRuleContext.EMPTY, false);
		precAtn.clearDFA();
		assertTrue(pPrec.getInterpreter().computeStartState(precDfa, ParserRuleContext.EMPTY, false) != null
			&& new ParserATNSimulator(precAtn).execATN(precDfa, primedStream(1), 0, precStart) == 1);
		precAtn.clearDFA();
		assertTrue(new ProfilingATNSimulator(pPrec).computeStartState(precDfa, ParserRuleContext.EMPTY, false) != null
			&& !new SingletonEdgeMap<DFAState>(0, 10, 1, precDfa.s0.get()).isEmpty()
			&& new SingletonEdgeMap<DFAState>(0, 10, 1, null).isEmpty());

		precAtn.ll1Table = new ATN.Ll1Table(new byte[] { 0, 1, 0, 0 }, 4, 1);
		assertEquals(1, predict(pPrec.getInterpreter(), ParserRuleContext.EMPTY, false, 1));
		precAtn.cachePrecedenceAlt(0, 0, 1, 1);
		precAtn.ll1Table = new ATN.Ll1Table(
			new byte[] { 0, (byte) ATN.LL1_CHECK_PRECEDENCE, (byte) ATN.LL1_CHECK_PRECEDENCE, 0 }, 4, 1);
		assertTrue(precAtn.cachedPrecedenceAlt(-1, 0, 1) == ATN.INVALID_ALT_NUMBER
			&& precAtn.cachedPrecedenceAlt(99, 0, 1) == ATN.INVALID_ALT_NUMBER
			&& precAtn.cachedPrecedenceAlt(0, 99, 1) == ATN.INVALID_ALT_NUMBER
			&& predict(pPrec.getInterpreter(), 1) == 1
			&& predict(pPrec.getInterpreter(), ParserRuleContext.EMPTY, false, 1) == 1
			&& predict(pPrec.getInterpreter(), 2, 3) == 2
			&& predict(emptyPrec.getInterpreter(), 1) == 1
			&& predict(emptyPrec.getInterpreter(), ParserRuleContext.EMPTY, false, 1) == 1
			&& new ParserATNSimulator(precAtn).execDFA(precDfa, primedStream(1), 0, precStart) == 1);
		assertThrows(NullPointerException.class, () -> predict(new ParserATNSimulator(precAtn), 1));

		// Reused error edge, eofThenWildcard, buildEInTwoCallers global context, CAS race, context-edge walk
		ParserInterpreter errP = primedParser(ATNTestHelpers.buildParserAorB(), 3);
		errP.removeErrorListeners();
		errP.getInterpreter().optimize_ll1 = false;
		ParserInterpreter eofP = primedParser(eofThenWildcard());
		eofP.removeErrorListeners();
		eofP.getInterpreter().optimize_ll1 = false;
		assertTrue(seekPredict(errP, 0, errP.getContext(), false) >= 1
			&& seekPredict(errP, 0, errP.getContext(), false) >= 1
			&& eofP.getInterpreter().adaptivePredict(eofP.getInputStream(), 0, eofP.getContext()) >= 0);

		ATN twoCall = buildEInTwoCallers();
		Vocabulary v4 = new VocabularyImpl(new String[] { null, "'$'", "'@'", "ID", "INT" }, new String[] { null, "DOLLAR", "AT", "ID", "INT" });
		for (int[] seq : new int[][] { { 1, 4, 3 }, { 2, 4, 3 } }) {
			ParserInterpreter cp = createParser(twoCall, v4, Arrays.asList("s", "a", "b", "e"), seq);
			cp.removeErrorListeners();
			cp.getInterpreter().reportAmbiguities = true;
			cp.getInterpreter().enable_global_context_dfa = true;
			cp.getInterpreter().optimize_ll1 = false;
			assertNotNull(cp.parse(0));
		}

		ATN casAtn1 = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator casSim1 = new ParserATNSimulator(casAtn1);
		ATN casAtn2 = ATNTestHelpers.buildParserAorB();
		ParserATNSimulator casSim2 = new ParserATNSimulator(casAtn2) {
			@Override
			protected DFAState addDFAState(DFA dfa, ATNConfigSet configs, PredictionContextCache cache) {
				DFAState state = super.addDFAState(dfa, configs, cache);
				dfa.s0.compareAndSet(null, state);
				return state;
			}
		};
		casSim2.optimize_ll1 = false;
		assertTrue(casSim1.computeStartState(casAtn1.decisionToDFA[0], ParserRuleContext.EMPTY, false).s0
			== casSim1.computeStartState(casAtn1.decisionToDFA[0], ParserRuleContext.EMPTY, false).s0
			&& casSim2.computeStartState(casAtn2.decisionToDFA[0], ParserRuleContext.EMPTY, false) != null);

		ATN walkAtn = ATNTestHelpers.buildParserAorB();
		BasicState[] ws = new BasicState[5];
		for (int i = 0; i < ws.length; i++) {
			ws[i] = new BasicState();
			ws[i].ruleIndex = 0;
			walkAtn.addState(ws[i]);
		}
		RuleStartState target = new RuleStartState();
		target.stopState = new RuleStopState();
		walkAtn.addState(target);
		call(ws[4], target, 0, ws[3]);
		PredictionContextCache cache = new PredictionContextCache();
		ParserATNSimulator wSim = new ParserATNSimulator(walkAtn);
		DFA wDfa = walkAtn.decisionToDFA[0];
		ATNConfigSet outermost = cfgs(cfg(ws[0], 1, PredictionContext.EMPTY_LOCAL));
		outermost.setOutermostConfigSet(true);
		wDfa.s0full.set(new DFAState(wDfa, new ATNConfigSet()));
		IntegerList ctxs = new IntegerList();
		ctxs.add(PredictionContext.EMPTY_FULL_STATE_KEY);
		assertTrue(wSim.addDFAState(wDfa, cfgs(cfg(ws[0], 1, ef), cfg(ws[0], 2, ef),
			cfg(ws[1], 1, ef), cfg(ws[2], 1, ef), cfg(ws[2], 2, ef)), cache) != null
			&& wSim.addDFAEdge(wDfa, new DFAState(wDfa, outermost), 1, ctxs, outermost, cache) != null);

		ATNConfigSet callCfg = cfgs(cfg(ws[4], 1, ef));
		DFAState ctxS = new DFAState(wDfa, callCfg);
		DFAState missS = new DFAState(wDfa, callCfg);
		ctxS.setContextSensitive(walkAtn);
		ctxS.setContextSymbol(1);
		ctxS.setContextTarget(ws[3].stateNumber, new DFAState(wDfa, new ATNConfigSet()));
		missS.setContextSensitive(walkAtn);
		missS.setContextSymbol(1);
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), ws[4].stateNumber);
		wSim.computeReachSet(wDfa, new SimulatorState(outer, ctxS, true, outer), 1, cache);
		ParserInterpreter wp = primedParser(ATNTestHelpers.buildParserAorB(), 1);
		assertThrows(RuntimeException.class, () -> new ParserATNSimulator(wp, walkAtn).execDFA(
			wDfa, wp.getInputStream(), 0, new SimulatorState(outer, missS, true, outer)));
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testOverflowBranchlessSllAndTokenStreamFillAndSetTokenSource() {
		ATN atn = buildSimpleDecisionAtn(false, false);
		DFA dfa = atn.decisionToDFA[0];
		DFAState s0 = makeMidState(dfa, 20);
		DFAState mid = makeMidState(dfa, 21);
		DFAState accConf = makeAcceptState(dfa, 1, true, false);
		setTargets(s0, new int[] { 1, 2 }, accConf, mid);
		mid.setTarget(3, accConf);
		dfa.s0.set(s0);

		CommonTokenStream cts = streamOf(1, 2, 3);
		cts.fill();
		ParserATNSimulator sim = createParser(atn, vocabABC(), Collections.singletonList("r0"), 1, 2, 3).getInterpreter();
		ParserRuleContext ctx = ParserRuleContext.EMPTY;
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));
		cts.consume();
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));
		sim.setPredictionMode(PredictionMode.LL);
		cts.seek(0);
		assertEquals(1, sim.adaptivePredict(cts, 0, null));
		atn.putLl1Overflow(0, 1, 1);
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));
		cts.consume();
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));
		dfa.s0.set(null);
		cts.seek(0);
		atn.ll1Overflow.clear();
		assertEquals(1, sim.adaptivePredict(cts, 0, ctx));

		// BufferedTokenStream.fill(), CommonTokenStream.fill() exception safety, EOF consume guard
		BufferedTokenStream btsFail = new BufferedTokenStream(failingSource(new Token[] { new CommonToken(1, "ok") }, "boom"));
		assertThrows(IllegalStateException.class, btsFail::fill);
		CommonToken hidden = new CommonToken(99, " ");
		hidden.setChannel(Token.HIDDEN_CHANNEL);
		CommonTokenStream ctsHidden = new CommonTokenStream(failingSource(new Token[] { hidden }, "boom-original"));
		CommonTokenStream ctsMixed = new CommonTokenStream(failingSource(new Token[] { hidden, new CommonToken(1, "on") }, "boom-mixed"));
		assertTrue(btsFail.index() == 0 && btsFail.get(0).getType() == 1
			&& "boom-original".equals(assertThrows(IllegalStateException.class, ctsHidden::fill).getMessage())
			&& ctsHidden.index() == -1 && ctsHidden.size() == 1
			&& "boom-mixed".equals(assertThrows(IllegalStateException.class, ctsMixed::fill).getMessage())
			&& ctsMixed.index() == 1);

		BufferedTokenStream eofBts = bufferedStream();
		eofBts.fill();
		assertThrows(IllegalStateException.class, eofBts::consume);

		List<Token> many = new ArrayList<Token>(Collections.nCopies(1050, new CommonToken(1, "x")));
		many.add(new CommonToken(Token.EOF, "<EOF>"));
		BufferedTokenStream preInit = new BufferedTokenStream(new ListTokenSource(many));
		assertEquals(1, preInit.LA(1));
		preInit.fill();
		assertEquals(1051, preInit.size());

		ATN lexAtn = ATNTestHelpers.buildLexerMatchA();
		Vocabulary vocab = new VocabularyImpl(new String[] { null, null }, new String[] { null, "A" });
		List<String> lexRules = Collections.singletonList("A");
		List<String> lexModes = Collections.singletonList("DEFAULT_MODE");
		CommonTokenStream swapTs = new CommonTokenStream(
			new LexerInterpreter("A.g4", vocab, lexRules, lexModes, lexAtn, CharStreams.fromString("aaa")));
		assertEquals(1, swapTs.LA(1));
		swapTs.consume();
		swapTs.setTokenSource(new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(Token.EOF, ""))));
		assertEquals(1, swapTs.LA(1));
		Lexer lex2 = new LexerInterpreter("A.g4", vocab, lexRules, null, lexModes, lexAtn, CharStreams.fromString("aa"));
		lex2.setTokenFactory(new CommonTokenFactory(true));
		swapTs.setTokenSource(lex2);
		assertTrue(swapTs.LA(1) == 1 && swapTs.LA(2) == 1);
		swapTs.consume();
		assertEquals(1, swapTs.LA(1));
	}

	@Test
	public void parserSimLogReportWarmSlowCompleteAcceptAndStartEdgeBranches() throws Exception {
		// 1. logReport L3132-3134 with captured System.out (zero stdout leakage)
		ATN atn = ATNTestHelpers.buildParserAorB();
		CommonTokenStream ts = primedStream(1, 2);
		StubRecognizers.StubParser parser = new StubRecognizers.StubParser(atn, ts, vocabOf("A", "B"), new String[] { "r0" });
		ParserATNSimulator sim = new ParserATNSimulator(parser, atn);
		java.io.PrintStream prevOut = System.out;
		java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
		try {
			System.setOut(new java.io.PrintStream(baos, true, "UTF-8"));
			ReflectTestSupport.invoke(sim, "logReport",
				new Class<?>[] { String.class, int.class, int.class, Object.class }, "p:", 0, 0, "det");
		}
		finally {
			System.setOut(prevOut);
		}
		assertTrue(baos.toString("UTF-8").contains("p:det"));

		// 2. canUseFlatParserDfa (L814), walkFastSllMultiToken on prec DFA (L827),
		//    adaptivePredictInternal !optimize_ll1 (L1041) & prec DFA with parser==null (L1052, L1184, L2232)
		ATN precAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pr0 = new RuleStartState(); pr0.ruleIndex = 0; pr0.isPrecedenceRule = true;
		RuleStopState pstop = new RuleStopState(); pstop.ruleIndex = 0; pr0.stopState = pstop;
		StarLoopEntryState loop = new StarLoopEntryState(); loop.ruleIndex = 0; loop.precedenceRuleDecision = true;
		BasicState body = new BasicState(); body.ruleIndex = 0;
		LoopEndState lend = new LoopEndState(); lend.ruleIndex = 0;
		precAtn.addState(pr0); precAtn.addState(pstop); precAtn.addState(loop); precAtn.addState(body); precAtn.addState(lend);
		precAtn.ruleToStartState = new RuleStartState[] { pr0 };
		precAtn.ruleToStopState = new RuleStopState[] { pstop };
		precAtn.defineDecisionState(loop);
		eps(pr0, loop); eps(loop, body); atom(body, loop, 1); eps(loop, lend); eps(lend, pstop);
		precAtn.clearDFA();
		DFA precDfa = precAtn.decisionToDFA[0];
		assertFalse((Boolean) ReflectTestSupport.invoke(sim, "canUseFlatParserDfa", new Class<?>[] { DFA.class }, precDfa));
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertFalse((Boolean) ReflectTestSupport.invoke(sim, "canUseFlatParserDfa", new Class<?>[] { DFA.class }, atn.decisionToDFA[0]));
		sim.reportAmbiguities = true;
		assertFalse((Boolean) ReflectTestSupport.invoke(sim, "canUseFlatParserDfa", new Class<?>[] { DFA.class }, atn.decisionToDFA[0]));
		sim.reportAmbiguities = false;
		sim.setPredictionMode(PredictionMode.LL);

		ParserATNSimulator nullPrecSim = new ParserATNSimulator(null, precAtn);
		CommonTokenStream pts = primedStream(1, 2);
		DFAState ps0 = new DFAState(precDfa, new ATNConfigSet().clone(true));
		assertEquals(0, ((Integer) ReflectTestSupport.invoke(nullPrecSim, "walkFastSllMultiToken",
			new Class<?>[] { DFA.class, CommonTokenStream.class, DFAState.class, int.class, boolean.class },
			precDfa, pts, ps0, 1, false)).intValue());
		nullPrecSim.optimize_ll1 = false;
		assertThrows(NullPointerException.class,
			() -> nullPrecSim.adaptivePredict(pts, 0, ParserRuleContext.emptyContext(), false)); // L1041
		nullPrecSim.optimize_ll1 = true;
		pts.seek(0);
		assertThrows(NullPointerException.class,
			() -> nullPrecSim.adaptivePredict(pts, 0, ParserRuleContext.emptyContext(), false)); // L1052 parser==null
		pts.seek(0);
		assertEquals(1, nullPrecSim.adaptivePredict(pts, 0, ParserRuleContext.emptyContext(), true)); // L1184 parser==null

		// 3. execDFASllWarmSlow kind==0 with s.predicates != null (L1268, L1271),
		//    execDFASllWarm with target accept fastAlt==0 (L1004), completeAccept non-DecisionState & restoreStart (L1346, L1440)
		DFA dfa0 = atn.decisionToDFA[0];
		ATNConfigSet accCfgs = new ATNConfigSet();
		accCfgs.add(ATNConfig.create(atn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		DFAState predAcc = new DFAState(dfa0, accCfgs.clone(true));
		predAcc.setAcceptState(new AcceptStateInfo(1));
		predAcc.predicates = new DFAState.PredPrediction[] {
			new DFAState.PredPrediction(SemanticContext.NONE, 1)
		};
		Class<?>[] wsSig = new Class<?>[] {
			DFA.class, TokenStream.class, ParserRuleContext.class, DFAState.class, DFAState.class,
			int.class, int.class, boolean.class, int.class
		};
		CommonTokenStream ts2 = primedStream(1, 2);
		assertEquals(1, ((Integer) ReflectTestSupport.invoke(sim, "execDFASllWarmSlow", wsSig,
			dfa0, ts2, null, predAcc, predAcc, 0, 0, false, 0)).intValue());
		DFAState s0Wrap = new DFAState(dfa0, new ATNConfigSet().clone(true));
		s0Wrap.setTarget(1, predAcc);
		assertEquals(1, ((Integer) ReflectTestSupport.invoke(sim, "execDFASllWarm",
			new Class<?>[] { DFA.class, TokenStream.class, ParserRuleContext.class, DFAState.class, int.class },
			dfa0, ts2, null, s0Wrap, 1)).intValue());
		// completeAccept with restoreStartOnReturn == true & input.index() != startIndex (L1440) + dfa.s0full != null (L1351)
		ts2.consume(); // index == 1 != startIndex 0
		Class<?>[] caSig = new Class<?>[] {
			DFA.class, TokenStream.class, ParserRuleContext.class, ParserRuleContext.class,
			DFAState.class, int.class, int.class, boolean.class, boolean.class, boolean.class
		};
		assertEquals(1, ((Integer) ReflectTestSupport.invoke(sim, "completeAccept", caSig,
			dfa0, ts2, ParserRuleContext.emptyContext(), ParserRuleContext.emptyContext(),
			predAcc, 0, 0, false, false, true)).intValue());
		assertEquals(0, ts2.index());

		// 4. computeStartState (L2147 startSynth==null, L2157 globalContext==null),
		//    buildFullContextInitial (L2338 tailCall && !optimizedTailCall),
		//    ruleTransition (L2875), addDFAEdge (L3027 optRegistry==null), addDFAState (L3082 setConflictInfo hook)
		DFA precNoSynth = new DFA(loop, 0);
		precNoSynth.s0.set(null);
		ParserATNSimulator precSim = new ParserATNSimulator(
			new StubRecognizers.StubParser(precAtn, pts, vocabOf("A", "B"), new String[] { "r0" }), precAtn);
		assertNotNull(precSim.computeStartState(precNoSynth, null, false)); // L2147 + L2157

		RuleTransition rtTail = new RuleTransition(pr0, 0, 0, pstop);
		rtTail.tailCall = true;
		rtTail.optimizedTailCall = false;
		BasicState invSt = new BasicState(); invSt.ruleIndex = 0; invSt.addTransition(rtTail);
		precAtn.addState(invSt);
		precAtn.statesSnapshot = null;
		ParserRuleContext tailCtx = new ParserRuleContext(ParserRuleContext.emptyContext(), invSt.stateNumber);
		assertNotNull(precSim.buildFullContextInitial(tailCtx, new PredictionContextCache())); // L2338
		rtTail.optimizedTailCall = true;
		ATNConfig localCfg = ATNConfig.create(pr0, 1, PredictionContext.EMPTY_LOCAL);
		assertNotNull(precSim.ruleTransition(localCfg, rtTail, null)); // L2875 EMPTY_LOCAL with tail_call_preserves_sll=true
		precSim.tail_call_preserves_sll = false;
		assertNotNull(precSim.ruleTransition(localCfg, rtTail, null)); // L2875 tail_call_preserves_sll=false
		precSim.tail_call_preserves_sll = true;

		// addDFAEdge L3027 with optRegistry == null and addDFAState L3082 with setConflictInfo hook populating dfa.states
		ATN freshAtn = ATNTestHelpers.buildParserAorB();
		freshAtn.optRegistry = null;
		DFA freshDfa = freshAtn.decisionToDFA[0];
		ParserATNSimulator freshSim = new ParserATNSimulator(freshAtn);
		DFAState fromSt = new DFAState(freshDfa, new ATNConfigSet().clone(true));
		ATNConfigSet toCfgs = new ATNConfigSet() {
			@Override
			public void setConflictInfo(ConflictInfo info) {
				if (freshDfa.states.isEmpty()) {
					freshDfa.addState(new DFAState(freshDfa, new ATNConfigSet().clone(true)));
				}
				super.setConflictInfo(info);
			}
		};
		toCfgs.add(ATNConfig.create(freshAtn.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		toCfgs.add(ATNConfig.create(freshAtn.states.get(0), 2, PredictionContext.EMPTY_LOCAL));
		assertNotNull(freshSim.addDFAEdge(freshDfa, fromSt, 1, null, toCfgs, new PredictionContextCache()));
	}
}
