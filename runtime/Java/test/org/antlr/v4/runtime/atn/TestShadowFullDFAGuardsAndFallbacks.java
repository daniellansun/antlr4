/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.atn.ATNTestHelpers.AtnBuilder;
import org.antlr.v4.runtime.atn.StubRecognizers.StubParser;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.atom;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.bufferedStream;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.call;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.createTokens;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.eps;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.primedStream;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.streamOf;
import static org.antlr.v4.runtime.atn.ATNTestHelpers.vocabOf;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Guard, fallback, post-edge context transition, cap-overflow, scratch-sizing,
 * slot-installation race, and warm SLL/precedence fallback tests for {@link ShadowFullDFA}
 * and {@link ParserATNSimulator}.
 */
public class TestShadowFullDFAGuardsAndFallbacks {

	private static final class CustomCommonTokenStream extends CommonTokenStream {
		CustomCommonTokenStream(TokenSource source) {
			super(source);
		}
	}

	private static final class ContextSensitivitySpyListener extends BaseErrorListener {
		@Override
		public void reportContextSensitivity(Parser recognizer, DFA dfa, int startIndex, int stopIndex,
											 int prediction, SimulatorState acceptState) {
			// Activates context-sensitivity listener flag.
		}
	}

	private static final class PrecControlParser extends Parser {
		private final ATN atn;

		PrecControlParser(ATN atn, TokenStream input) {
			super(input);
			this.atn = atn;
			setInterpreter(new ParserATNSimulator(this, atn));
		}

		void setPrecedence(int p) {
			_precedenceStack.clear();
			_precedenceStack.push(p);
		}

		void clearPrecedence() {
			_precedenceStack.clear();
		}

		@Override public String getGrammarFileName() { return "Prec.g4"; }
		@Override @Deprecated public String[] getTokenNames() { return null; }
		@Override public Vocabulary getVocabulary() { return vocabOf("A", "B"); }
		@Override public String[] getRuleNames() { return new String[] { "s" }; }
		@Override public ATN getATN() { return atn; }
	}

	/**
	 * t : X A B | X A ; m : t ; g1 : m C ; g2 : m D ; wrapOpt : m ; wrapNonOpt : m ;
	 */
	private static final class PostEdgeFixture {
		final ATN atn;
		final int mInv, g1Inv, g2Inv, wrapOptInv, wrapNonOptInv;

		PostEdgeFixture() {
			AtnBuilder b = AtnBuilder.parser(5);
			RuleStartState t = b.rule(0), m = b.rule(1), g1 = b.rule(2), g2 = b.rule(3), wo = b.rule(4), wno = b.rule(5);
			BasicBlockStartState dec = b.block(0);
			BasicState a1 = b.basic(0), a2 = b.basic(0);
			eps(t, dec);
			eps(dec, a1);
			eps(dec, a2);
			b.chainAtoms(0, a1, dec.endState, 5, 1, 2);
			b.chainAtoms(0, a2, dec.endState, 5, 1);
			eps(dec.endState, t.stopState);

			BasicState mCall = b.basic(1);
			eps(m, mCall);
			call(mCall, t, 0, m.stopState);

			BasicState g1Call = b.basic(2), g1After = b.basic(2);
			eps(g1, g1Call);
			call(g1Call, m, 0, g1After);
			atom(g1After, g1.stopState, 3);

			BasicState g2Call = b.basic(3), g2After = b.basic(3);
			eps(g2, g2Call);
			call(g2Call, m, 0, g2After);
			atom(g2After, g2.stopState, 4);

			BasicState woCall = b.basic(4);
			eps(wo, woCall);
			RuleTransition rtOpt = call(woCall, m, 0, wo.stopState);
			rtOpt.tailCall = true;
			rtOpt.optimizedTailCall = true;

			BasicState wnoCall = b.basic(5);
			eps(wno, wnoCall);
			RuleTransition rtNonOpt = call(wnoCall, m, 0, wno.stopState);
			rtNonOpt.tailCall = true;
			rtNonOpt.optimizedTailCall = false;

			eps(t.stopState, m.stopState);
			eps(m.stopState, g1After);
			eps(m.stopState, g2After);
			eps(m.stopState, wo.stopState);
			eps(m.stopState, wno.stopState);
			eps(wo.stopState, g1After);
			eps(wno.stopState, g1After);

			this.atn = b.build();
			this.mInv = mCall.stateNumber;
			this.g1Inv = g1Call.stateNumber;
			this.g2Inv = g2Call.stateNumber;
			this.wrapOptInv = woCall.stateNumber;
			this.wrapNonOptInv = wnoCall.stateNumber;
		}

		ParserRuleContext ctxG1M() { return new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, g1Inv), mInv); }
		ParserRuleContext ctxG2M() { return new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, g2Inv), mInv); }
		ParserRuleContext ctxG1WrapOptM() {
			return new ParserRuleContext(new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, g1Inv), wrapOptInv), mInv);
		}
		ParserRuleContext ctxG1WrapNonOptM() {
			return new ParserRuleContext(new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, g1Inv), wrapNonOptInv), mInv);
		}
	}

	/** t : | A ; m : t ; g1 : m C ; g2 : m D ; */
	private static final class StartContextFixture {
		final ATN atn;
		final int mInv, g1Inv, g2Inv;

		StartContextFixture() {
			AtnBuilder b = AtnBuilder.parser(4);
			RuleStartState t = b.rule(0), m = b.rule(1), g1 = b.rule(2), g2 = b.rule(3);
			BasicBlockStartState dec = b.block(0);
			BasicState a2 = b.basic(0);
			eps(t, dec);
			eps(dec, dec.endState);
			eps(dec, a2);
			atom(a2, dec.endState, 1);
			eps(dec.endState, t.stopState);

			BasicState mCall = b.basic(1);
			eps(m, mCall);
			call(mCall, t, 0, m.stopState);

			BasicState g1Call = b.basic(2), g1After = b.basic(2);
			eps(g1, g1Call);
			call(g1Call, m, 0, g1After);
			atom(g1After, g1.stopState, 3);

			BasicState g2Call = b.basic(3), g2After = b.basic(3);
			eps(g2, g2Call);
			call(g2Call, m, 0, g2After);
			atom(g2After, g2.stopState, 4);

			eps(t.stopState, m.stopState);
			eps(m.stopState, g1After);
			eps(m.stopState, g2After);

			this.atn = b.build();
			this.mInv = mCall.stateNumber;
			this.g1Inv = g1Call.stateNumber;
			this.g2Inv = g2Call.stateNumber;
		}

		ParserRuleContext ctxG1M() { return new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, g1Inv), mInv); }
		ParserRuleContext ctxG2M() { return new ParserRuleContext(new ParserRuleContext(ParserRuleContext.EMPTY, g2Inv), mInv); }
	}

	private static TokenStream customStream(int... types) {
		return new CustomCommonTokenStream(new ListTokenSource(createTokens(types)));
	}

	@Test
	public void testExpandScratchAndPostEdgeContextWarmAndExpand() {
		ATN ab = ATNTestHelpers.buildParserAorB();
		ShadowFullDFA.ExpandScratch s1 = new ShadowFullDFA.ExpandScratch();
		assertFalse(s1.isOversized(256));
		for (int i = 0; i < 300; i++) s1.reach.add(new ATNConfig(ab.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		assertTrue(s1.isOversized(256));

		ShadowFullDFA.ExpandScratch s2 = new ShadowFullDFA.ExpandScratch();
		for (int i = 0; i < 300; i++) s2.intermediate.add(new ATNConfig(ab.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		assertTrue(s2.isOversized(256));

		ShadowFullDFA.ExpandScratch s3 = new ShadowFullDFA.ExpandScratch();
		s3.contextConfigs = new ATNConfigSet(4);
		assertFalse(s3.isOversized(256));
		for (int i = 0; i < 300; i++) s3.contextConfigs.add(new ATNConfig(ab.states.get(0), i + 1, PredictionContext.EMPTY_FULL));
		assertTrue(s3.isOversized(256));
		s3.unbind();
		s3.trim(8);
		assertEquals(0, s3.contextConfigs.size());

		PostEdgeFixture fx = new PostEdgeFixture();
		ParserATNSimulator sim = new ParserATNSimulator(fx.atn);
		sim.optimize_tail_calls = true;
		DFA dfa = fx.atn.decisionToDFA[0];

		assertEquals(2, ShadowFullDFA.predict(sim, dfa, streamOf(5, 1, 3), 0, fx.ctxG1M(), false));
		assertEquals(2, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 3), 0, fx.ctxG1M(), false));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, customStream(5, 1, 3), 0, fx.ctxG1M(), false));

		// Tail-call opt & non-opt wrappers
		assertEquals(2, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 3), 0, fx.ctxG1WrapOptM(), false));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, customStream(5, 1, 3), 0, fx.ctxG1WrapOptM(), false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 4), 0, fx.ctxG2M(), false));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, customStream(5, 1, 4), 0, fx.ctxG2M(), false));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, streamOf(5, 1, 3), 0, fx.ctxG1WrapNonOptM(), false));

		// Shallow context (missing parent frame) hits rem == null in Common, Generic, expand
		ParserRuleContext shallow = new ParserRuleContext(null, fx.mInv);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 3), 0, shallow, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, customStream(5, 1, 3), 0, shallow, false));

		// Fresh decision with EMPTY context -> addShadowContextState EMPTY_FULL_STATE_KEY
		fx.atn.clearDFA();
		assertEquals(1, ShadowFullDFA.predict(sim, fx.atn.decisionToDFA[0], streamOf(5, 1, 2), 0, ParserRuleContext.EMPTY, false));
		assertEquals(1, ShadowFullDFA.tryWarmPredict(sim, fx.atn.decisionToDFA[0], streamOf(5, 1, 2), 0, ParserRuleContext.EMPTY, false));
		assertEquals(2, ShadowFullDFA.predict(sim, fx.atn.decisionToDFA[0], streamOf(5, 1, 3), 0, ParserRuleContext.EMPTY, false));
	}

	@Test
	public void testPrefixContextControlledGraphEofFilterCapAndAddShadowState() {
		// 1. buildPrefixContext with consumedFrames & empty/one-frame contexts
		StartContextFixture sfx = new StartContextFixture();
		ParserATNSimulator ssim = new ParserATNSimulator(sfx.atn);
		DFA sdfa = sfx.atn.decisionToDFA[0];
		assertEquals(1, ShadowFullDFA.predict(ssim, sdfa, streamOf(3), 0, sfx.ctxG1M(), false));
		assertEquals(1, ShadowFullDFA.predict(ssim, sdfa, streamOf(4), 0, sfx.ctxG2M(), false));
		PredictionContextCache cache = new PredictionContextCache();
		Class<?>[] prefTypes = new Class<?>[] {
			ParserATNSimulator.class, ParserRuleContext.class, int.class, int.class, PredictionContextCache.class
		};
		assertSame(PredictionContext.EMPTY_FULL,
			ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "buildPrefixContext", prefTypes,
				ssim, ParserRuleContext.EMPTY, 3, PredictionContext.EMPTY_FULL_STATE_KEY, cache));
		PredictionContext oneRes = (PredictionContext) ReflectTestSupport.invokeStatic(
			ShadowFullDFA.class, "buildPrefixContext", prefTypes,
			ssim, new ParserRuleContext(ParserRuleContext.EMPTY, sfx.g1Inv), 3, PredictionContext.EMPTY_FULL_STATE_KEY, cache);
		assertFalse(oneRes.isEmpty());

		sfx.atn.clearDFA();
		assertEquals(2, ShadowFullDFA.predict(ssim, sfx.atn.decisionToDFA[0], streamOf(1), 0, ParserRuleContext.EMPTY, false));
		assertEquals(1, ShadowFullDFA.predict(ssim, sfx.atn.decisionToDFA[0], streamOf(), 0, ParserRuleContext.EMPTY, false));

		// 2. Controlled shadow DFA graph: accept start, shallow ctx start, post-edge accept, ERROR edge, EOF self-loop, expand()
		PostEdgeFixture fx = new PostEdgeFixture();
		ParserATNSimulator sim = new ParserATNSimulator(fx.atn);
		DFA dfa = fx.atn.decisionToDFA[0];
		ShadowFullDFA sh = ShadowFullDFA.getOrCreate(fx.atn, dfa);
		DFA shDfa = sh.shadowDfa;
		ATNConfigSet acceptCfg = new ATNConfigSet();
		acceptCfg.add(new ATNConfig(fx.atn.states.get(0), 1, PredictionContext.EMPTY_FULL));
		DFAState acceptStart = new DFAState(shDfa, acceptCfg);
		acceptStart.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		shDfa.s0full.set(acceptStart);
		assertEquals(1, ShadowFullDFA.predict(sim, dfa, customStream(1), 0, ParserRuleContext.EMPTY, false));

		int mRet = sim.getReturnState(new ParserRuleContext(ParserRuleContext.EMPTY, fx.mInv));
		DFAState ctxStart = new DFAState(shDfa, acceptCfg), stillCtx = new DFAState(shDfa, acceptCfg);
		ctxStart.setContextSensitive(fx.atn);
		stillCtx.setContextSensitive(fx.atn);
		ctxStart.setContextTarget(mRet, stillCtx);
		shDfa.s0full.set(ctxStart);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, customStream(1), 0, new ParserRuleContext(null, fx.mInv), false));

		DFAState root = new DFAState(shDfa, acceptCfg), step1 = new DFAState(shDfa, acceptCfg), accCtx = new DFAState(shDfa, acceptCfg);
		accCtx.setAcceptState(ParserATNSimulator.acceptInfoForAlt(2));
		step1.setContextSensitive(fx.atn);
		step1.setContextTarget(mRet, accCtx);
		step1.setContextSymbol(1);
		step1.setTarget(IntStream.EOF, step1);
		root.setTarget(2, step1);
		root.setTarget(3, ATNSimulator.ERROR);
		shDfa.s0full.set(root);
		ParserRuleContext ctxM = new ParserRuleContext(ParserRuleContext.EMPTY, fx.mInv);

		assertEquals(2, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(2, 1), 0, ctxM, false));
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, customStream(2, 1), 0, ctxM, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(3), 0, ctxM, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, customStream(3), 0, ctxM, false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(sim, dfa, customStream(2), 0, ctxM, false));

		Class<?>[] expTypes = new Class<?>[] {
			ParserATNSimulator.class, ShadowFullDFA.class, TokenStream.class, int.class, ParserRuleContext.class, int.class
		};
		assertEquals(2, ((Integer) ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "expand", expTypes,
			sim, sh, customStream(2, 1), 0, ctxM, -1)).intValue());
		shDfa.s0full.set(acceptStart);
		assertEquals(1, ((Integer) ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "expand", expTypes,
			sim, sh, customStream(1), 0, ctxM, -1)).intValue());

		// 3. stepAndLink EOF filter fallback: alt1: EOF->tStop | alt2: EOF->B->tStop
		AtnBuilder eb = AtnBuilder.parser(3);
		RuleStartState et = eb.rule(0), es = eb.rule(1);
		BasicBlockStartState edec = eb.block(0);
		BasicState ea1 = eb.basic(0), ea2 = eb.basic(0), eAfter = eb.basic(0);
		eps(et, edec);
		eps(edec, ea1);
		eps(edec, ea2);
		atom(ea1, et.stopState, IntStream.EOF);
		atom(ea2, eAfter, IntStream.EOF);
		atom(eAfter, edec.endState, 2);
		eps(edec.endState, et.stopState);
		BasicState esCall = eb.basic(1), esAfter = eb.basic(1);
		eps(es, esCall);
		call(esCall, et, 0, esAfter);
		atom(esAfter, es.stopState, 3);
		eps(et.stopState, esAfter);
		ATN eofAtn = eb.build();
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(new ParserATNSimulator(eofAtn),
			eofAtn.decisionToDFA[0], streamOf(), 0, new ParserRuleContext(ParserRuleContext.EMPTY, esCall.stateNumber), false));

		// 4. Cap overflow at MAX_SHADOW_STATES & MAX_SHADOW_STATES - 1 + outermostConfigSet skip
		PostEdgeFixture cfx = new PostEdgeFixture();
		ParserATNSimulator csim = new ParserATNSimulator(cfx.atn);
		ShadowFullDFA sh2 = ShadowFullDFA.getOrCreate(cfx.atn, cfx.atn.decisionToDFA[0]);
		assertEquals(1, ShadowFullDFA.predict(csim, cfx.atn.decisionToDFA[0], streamOf(5, 1, 2), 0, ParserRuleContext.EMPTY, false));
		for (int alt = 10; sh2.shadowDfa.states.size() < ShadowFullDFA.MAX_SHADOW_STATES; alt++) {
			ATNConfigSet dc = new ATNConfigSet();
			dc.add(new ATNConfig(cfx.atn.states.get(0), alt, PredictionContext.EMPTY_FULL));
			sh2.shadowDfa.addState(new DFAState(sh2.shadowDfa, dc));
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(csim, cfx.atn.decisionToDFA[0], streamOf(5, 1, 3), 0, cfx.ctxG1M(), false));
		assertTrue(sh2.capped);

		cfx.atn.clearDFA();
		ShadowFullDFA sh3 = ShadowFullDFA.getOrCreate(cfx.atn, cfx.atn.decisionToDFA[0]);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(csim, cfx.atn.decisionToDFA[0], streamOf(5, 3), 0, cfx.ctxG1M(), false));
		for (int alt = 1000; sh3.shadowDfa.states.size() < ShadowFullDFA.MAX_SHADOW_STATES - 1; alt++) {
			ATNConfigSet dc = new ATNConfigSet();
			dc.add(new ATNConfig(cfx.atn.states.get(0), alt, PredictionContext.EMPTY_FULL));
			sh3.shadowDfa.addState(new DFAState(sh3.shadowDfa, dc));
		}
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(csim, cfx.atn.decisionToDFA[0], streamOf(5, 1, 3), 0, cfx.ctxG1M(), false));
		assertTrue(sh3.capped);

		cfx.atn.clearDFA();
		ShadowFullDFA sh4 = ShadowFullDFA.getOrCreate(cfx.atn, cfx.atn.decisionToDFA[0]);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(csim, cfx.atn.decisionToDFA[0], streamOf(5, 3), 0, ParserRuleContext.EMPTY, false));
		DFAState origS1 = sh4.shadowDfa.s0full.get().getTarget(5);
		ATNConfigSet om = origS1.configs.clone(false);
		om.setOutermostConfigSet(true);
		sh4.shadowDfa.s0full.get().setTarget(5, new DFAState(sh4.shadowDfa, om.clone(true)));
		assertEquals(1, ShadowFullDFA.predict(csim, cfx.atn.decisionToDFA[0], streamOf(5, 1, 2), 0, ParserRuleContext.EMPTY, false));

		// 5. addShadowState conflict dedup, preset conflictInfo, same-alt multi, read-only empty, single, null cache
		ATN amb = ATNTestHelpers.buildParserAmbiguousAA();
		ParserATNSimulator asim = new ParserATNSimulator(amb);
		ShadowFullDFA ash = ShadowFullDFA.getOrCreate(amb, amb.decisionToDFA[0]);
		Class<?>[] addTypes = new Class<?>[] {
			ParserATNSimulator.class, ShadowFullDFA.class, ATNConfigSet.class, PredictionContextCache.class
		};
		ATNState st0 = amb.states.get(0);
		ATNConfigSet c1 = new ATNConfigSet(), c2 = new ATNConfigSet(), c3 = new ATNConfigSet(), same2 = new ATNConfigSet(), single = new ATNConfigSet();
		c1.add(new ATNConfig(st0, 1, PredictionContext.EMPTY_FULL));
		c1.add(new ATNConfig(st0, 2, PredictionContext.EMPTY_FULL));
		c2.add(new ATNConfig(st0, 1, PredictionContext.EMPTY_FULL));
		c2.add(new ATNConfig(st0, 2, PredictionContext.EMPTY_FULL));
		c3.add(new ATNConfig(st0, 1, PredictionContext.EMPTY_FULL));
		c3.add(new ATNConfig(st0, 2, PredictionContext.EMPTY_FULL));
		DFAState first = (DFAState) ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "addShadowState", addTypes, asim, ash, c1, cache);
		assertTrue(first.isAcceptState());
		assertSame(first, ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "addShadowState", addTypes, asim, ash, c2, cache));
		c3.setConflictInfo(c1.getConflictInfo());
		assertSame(first, ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "addShadowState", addTypes, asim, ash, c3, cache));

		same2.add(new ATNConfig(st0, 1, PredictionContext.EMPTY_FULL));
		same2.add(new ATNConfig(amb.states.get(1), 1, PredictionContext.EMPTY_FULL));
		assertNotNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "addShadowState", addTypes, asim, ash, same2, cache));
		DFAState emptySt = (DFAState) ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "addShadowState",
			addTypes, asim, ash, new ATNConfigSet().clone(true), cache);
		assertFalse(emptySt.isAcceptState());
		single.add(new ATNConfig(st0, 1, PredictionContext.EMPTY_FULL));
		DFAState singleSt = (DFAState) ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "addShadowState", addTypes, asim, ash, single, cache);
		assertEquals(1, singleSt.getPrediction());
		ATNConfigSet dest = new ATNConfigSet();
		ShadowFullDFA.appendContextToConfigs(asim, single, 1, null, dest);
		assertEquals(1, dest.size());
	}

	@Test
	public void testTryWarmGuardsSlotRacesAndSimulatorFallbacks() throws Exception {
		// 1. tryWarmPredict guards: ContextSensitivity listener, reportAmbiguities, generic stream,
		//    LL_EXACT_AMBIG, negative dec/index, OOB fastReturn, occupied shadowExpand
		PostEdgeFixture fx = new PostEdgeFixture();
		Vocabulary vocab = vocabOf("A", "B", "C", "D", "X");
		List<String> rules = Arrays.asList("t", "m", "g1", "g2", "wrapOpt", "wrapNonOpt");
		CommonTokenStream cts = streamOf(5, 1, 3);
		ParserInterpreter pi = new ParserInterpreter("Test", vocab, rules, fx.atn, cts);
		ParserATNSimulator sim = pi.getInterpreter();
		DFA dfa = fx.atn.decisionToDFA[0];
		assertEquals(2, ShadowFullDFA.predict(sim, dfa, cts, 0, fx.ctxG1M(), false));

		pi.addErrorListener(new ContextSensitivitySpyListener());
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 3), 0, fx.ctxG1M(), false));
		pi.removeErrorListeners();

		sim.reportAmbiguities = true;
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 3), 0, fx.ctxG1M(), false));
		sim.reportAmbiguities = false;
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, bufferedStream(5, 1, 3), 0, fx.ctxG1M(), false));
		sim.setPredictionMode(PredictionMode.LL_EXACT_AMBIG_DETECTION);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 3), 0, fx.ctxG1M(), false));
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, new DFA(dfa.atnStartState, -1), streamOf(5, 1, 3), 0, fx.ctxG1M(), false));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(sim, dfa, streamOf(5, 1, 3), -1, fx.ctxG1M(), false));

		ShadowFullDFA sh = ShadowFullDFA.getOrCreate(fx.atn, dfa);
		assertEquals(Integer.MIN_VALUE, ((Integer) ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "fastReturnStateOrNeg",
			new Class<?>[] { int[].class, ParserRuleContext.class },
			sh.invokingReturnStates, new ParserRuleContext(ParserRuleContext.EMPTY, 99999))).intValue());

		ThreadScratchPool.ThreadScratch ts = new ThreadScratchPool.ThreadScratch();
		try {
			sim.scratch.activePool = ts;
			ShadowFullDFA.ExpandScratch occupied = new ShadowFullDFA.ExpandScratch();
			ts.shadowExpand = occupied;
			assertEquals(2, ShadowFullDFA.predict(sim, dfa, streamOf(5, 1, 4), 0, fx.ctxG2M(), false));
			assertSame(occupied, ts.shadowExpand);
		}
		finally {
			sim.scratch.activePool = null;
		}

		// 2. getOrInstallInSlot & allocateOrGrowAndGet stale epoch / structuralEpoch / detached array + 4-thread clear/getOrCreate race
		ATN ab = ATNTestHelpers.buildParserAorB();
		DFA abDfa = ab.decisionToDFA[0];
		int epoch = abDfa.getClearEpoch();
		int sEpoch = ab.structuralEpoch();
		Class<?>[] allocT = new Class<?>[] { ATN.class, DFA.class, int.class, int.class, int.class };
		Class<?>[] instT = new Class<?>[] { ATN.class, AtomicReferenceArray.class, DFA.class, int.class, int.class, int.class };
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "allocateOrGrowAndGet", allocT, ab, abDfa, 0, epoch - 1, sEpoch));
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "allocateOrGrowAndGet", allocT, ab, abDfa, 0, epoch, sEpoch - 1));
		ShadowFullDFA created = (ShadowFullDFA) ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "allocateOrGrowAndGet", allocT, ab, abDfa, 0, epoch, sEpoch);
		assertSame(created, ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "allocateOrGrowAndGet", allocT, ab, abDfa, 0, epoch, sEpoch));
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "getOrInstallInSlot", instT, ab, ab.shadowFullDfas, abDfa, 0, epoch - 1, sEpoch));
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "getOrInstallInSlot", instT, ab, ab.shadowFullDfas, abDfa, 0, epoch, sEpoch - 1));
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "getOrInstallInSlot",
			instT, ab, new AtomicReferenceArray<ShadowFullDFA>(1), abDfa, 0, epoch, sEpoch));

		// Deterministic CAS-loss & mid-build structural-epoch-bump hook on getOrInstallInSlot & allocateOrGrowAndGet
		final AtomicReferenceArray<ShadowFullDFA> raceArr = new AtomicReferenceArray<ShadowFullDFA>(1);
		final ShadowFullDFA[] injectWinner = new ShadowFullDFA[1];
		final boolean[] bumpEpochInHook = new boolean[1];
		ATNState hookState = new ATNState() {
			@Override public int getStateType() { return BASIC; }
			@Override
			public int getNumberOfTransitions() {
				if (injectWinner[0] != null) {
					raceArr.set(0, injectWinner[0]);
					injectWinner[0] = null;
				}
				if (bumpEpochInHook[0]) {
					bumpEpochInHook[0] = false;
					ab.bumpStructuralEpoch();
				}
				return super.getNumberOfTransitions();
			}
		};
		ab.addState(hookState);
		sEpoch = ab.structuralEpoch();
		ab.shadowFullDfas = raceArr;
		ShadowFullDFA freshWinner = ReflectTestSupport.newInstance(ShadowFullDFA.class,
			new Class<?>[] { DFA.class, int.class, int.class, int[].class }, abDfa, epoch, sEpoch, created.invokingReturnStates);
		injectWinner[0] = freshWinner; // matching clearEpoch & structuralEpoch -> returns winner
		assertSame(freshWinner, ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "getOrInstallInSlot", instT, ab, raceArr, abDfa, 0, epoch, sEpoch));
		raceArr.set(0, null);
		ShadowFullDFA staleWinner = ReflectTestSupport.newInstance(ShadowFullDFA.class,
			new Class<?>[] { DFA.class, int.class, int.class, int[].class }, abDfa, epoch - 1, sEpoch, created.invokingReturnStates);
		injectWinner[0] = staleWinner; // stale clearEpoch -> returns null
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "getOrInstallInSlot", instT, ab, raceArr, abDfa, 0, epoch, sEpoch));
		raceArr.set(0, null);
		injectWinner[0] = created; // stale structuralEpoch (pre-addState) on CAS winner -> returns null
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "getOrInstallInSlot", instT, ab, raceArr, abDfa, 0, epoch, sEpoch));
		ab.shadowFullDfas = null;
		bumpEpochInHook[0] = true; // structural epoch changes during buildInvokingReturnStates inside allocateOrGrowAndGet
		assertNull(ReflectTestSupport.invokeStatic(ShadowFullDFA.class, "allocateOrGrowAndGet", allocT, ab, abDfa, 0, epoch, sEpoch));
		assertNull(ab.shadowFullDfas);

		final PostEdgeFixture rfx = new PostEdgeFixture();
		final DFA raceDfa = rfx.atn.decisionToDFA[0];
		ShadowFullDFA.getOrCreate(rfx.atn, raceDfa);
		final int threads = 4;
		final CyclicBarrier barrier = new CyclicBarrier(threads);
		final Throwable[] errs = new Throwable[threads];
		Thread[] workers = new Thread[threads];
		for (int ti = 0; ti < threads; ti++) {
			final int idx = ti;
			workers[ti] = new Thread(new Runnable() {
				@Override
				public void run() {
					ParserATNSimulator lsim = new ParserATNSimulator(rfx.atn);
					try {
						for (int r = 0; r < 150; r++) {
							if (idx == 0) {
								if ((r & 1) == 0) {
									rfx.atn.shadowFullDfas.set(0, null);
								}
								else {
									raceDfa.clear();
								}
							}
							barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
							ShadowFullDFA cur = ShadowFullDFA.getOrCreate(rfx.atn, raceDfa);
							if (cur != null && (r & 15) == 0) {
								int alt = ShadowFullDFA.predict(lsim, raceDfa, streamOf(5, 1, 3), 0, rfx.ctxG1M(), false);
								if (alt != ATN.INVALID_ALT_NUMBER && alt != 2) {
									throw new AssertionError("Unexpected alt: " + alt);
								}
							}
							barrier.await(15, java.util.concurrent.TimeUnit.SECONDS);
						}
					}
					catch (Throwable t) {
						errs[idx] = t;
					}
				}
			});
			workers[ti].start();
		}
		try {
			for (int ti = 0; ti < threads; ti++) {
				workers[ti].join(15_000L);
				assertFalse("ShadowFullDFA race thread hung", workers[ti].isAlive());
				if (errs[ti] != null) throw new AssertionError("Race thread failed", errs[ti]);
			}
		}
		finally {
			boolean interrupted = false;
			for (Thread t : workers) {
				if (t != null && t.isAlive()) t.interrupt();
			}
			for (Thread t : workers) {
				if (t != null) {
					try {
						t.join(5_000L);
					}
					catch (InterruptedException ie) {
						interrupted = true;
					}
				}
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void testWarmAcceptPrecedenceFallbacksAndDeterministicDclRaces() throws Exception {
		// Warm conflicted accept state (unseeded ll1Table exercises execDFASllWarm -> completeAccept),
		// multi-rule contextAtn, precedence cache, and deterministic CAS/DCL coverage hooks
		AtnBuilder ambB = AtnBuilder.parser(1);
		RuleStartState ambs = ambB.rule(0);
		BasicBlockStartState ambd = ambB.block(0);
		BasicState ambl = ambB.basic(0), ambr = ambB.basic(0);
		eps(ambs, ambd);
		eps(ambd, ambl);
		eps(ambd, ambr);
		atom(ambl, ambd.endState, 1);
		atom(ambr, ambd.endState, 1);
		eps(ambd.endState, ambs.stopState);
		ATN amb = ambB.buildRaw();
		amb.decisionToDFA = new DFA[] { new DFA(ambd, 0) };
		TokenStream ambIn = primedStream(1);
		ParserATNSimulator ambSim = new ParserATNSimulator(TestShadowFullDFA.dummyParser(amb, ambIn), amb);
		int first = ambSim.adaptivePredict(ambIn, 0, ParserRuleContext.EMPTY);
		assertTrue(first >= 1);
		ambIn.seek(0);
		assertEquals(first, ambSim.adaptivePredict(ambIn, 0, ParserRuleContext.EMPTY));

		AtnBuilder ctxB = AtnBuilder.parser(3);
		RuleStartState cs = ctxB.rule(0), ca = ctxB.rule(1), cb = ctxB.rule(2);
		BasicBlockStartState cdec = ctxB.block(0);
		BasicState cCallA = ctxB.basic(0), cFolA = ctxB.basic(0), cCallB = ctxB.basic(0), cFolB = ctxB.basic(0);
		eps(cs, cdec);
		eps(cdec, cCallA);
		eps(cdec, cCallB);
		call(cCallA, ca, 0, cFolA);
		call(cCallB, cb, 0, cFolB);
		atom(cFolA, cdec.endState, 2);
		atom(cFolB, cdec.endState, 3);
		eps(cdec.endState, cs.stopState);
		atom(ca, ca.stopState, 1);
		atom(cb, cb.stopState, 1);
		ATN ctxAtn = ctxB.build();
		TokenStream ctxIn = primedStream(1, 2);
		ParserATNSimulator ctxSim = new ParserATNSimulator(TestShadowFullDFA.dummyParser(ctxAtn, ctxIn), ctxAtn);
		ParserRuleContext caller0 = new ParserRuleContext(ParserRuleContext.EMPTY, 0);
		assertEquals(1, ctxSim.adaptivePredict(ctxIn, 0, caller0));
		ctxIn.seek(0);
		assertEquals(1, ctxSim.adaptivePredict(ctxIn, 0, caller0));
		ctxIn.seek(0);
		assertEquals(1, ShadowFullDFA.predict(ctxSim, ctxAtn.decisionToDFA[0], ctxIn, 0, caller0, false));
		ctxIn.seek(0);
		assertEquals(1, ShadowFullDFA.tryWarmPredict(ctxSim, ctxAtn.decisionToDFA[0], ctxIn, 0, caller0, false));
		BufferedTokenStream ctxGen = bufferedStream(1, 2);
		assertEquals(1, ShadowFullDFA.predict(ctxSim, ctxAtn.decisionToDFA[0], ctxGen, 0, caller0, false));
		assertEquals(0, ctxGen.index());

		AtnBuilder pb = AtnBuilder.parser(1);
		RuleStartState ps = pb.precRule(0);
		StarLoopEntryState pdec = pb.add(new StarLoopEntryState(), 0);
		pdec.precedenceRuleDecision = true;
		pb.atn.defineDecisionState(pdec);
		BasicState palt = pb.basic(0);
		eps(ps, pdec);
		eps(pdec, palt);
		atom(palt, ps.stopState, 1);
		ATN precAtn = pb.build();
		TokenStream pin = primedStream(1);
		PrecControlParser pp = new PrecControlParser(precAtn, pin);
		pp.setPrecedence(0);
		ParserATNSimulator psim = new ParserATNSimulator(pp, precAtn);
		assertEquals(1, psim.adaptivePredict(pin, 0, ParserRuleContext.EMPTY));
		pin.seek(0);
		assertEquals(1, psim.adaptivePredict(pin, 0, ParserRuleContext.EMPTY));
		pp.clearPrecedence();
		assertTrue(pp.getPrecedence() < 0);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(psim, precAtn.decisionToDFA[0], pin, 0, ParserRuleContext.EMPTY, true));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(psim, precAtn.decisionToDFA[0], pin, 0, ParserRuleContext.EMPTY, true));
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(
			new ParserATNSimulator(null, precAtn), precAtn.decisionToDFA[0], pin, 0, ParserRuleContext.EMPTY, true));
		pin.seek(0);
		assertTrue(psim.adaptivePredict(pin, 0, ParserRuleContext.EMPTY) >= 0);

		pp.setPrecedence(0);
		precAtn.ll1Table = new ATN.Ll1Table(new byte[4], 4, 1);
		precAtn.cachePrecedenceAlt(0, 0, 1, 1);
		assertEquals(1, precAtn.cachedPrecedenceAlt(0, 0, 1));
		pin.seek(0);
		assertEquals(1, psim.tryFastSll(pin, 0));
		pin.seek(0);
		assertEquals(1, psim.adaptivePredict(pin, 0, ParserRuleContext.EMPTY));

		// Foreign context + NoViableAlt + warm miss on unseen token + ll1Overflow (decision without clearDFA)
		AtnBuilder ab2 = AtnBuilder.parser(3);
		RuleStartState ab2s = ab2.rule(0);
		BasicBlockStartState ab2d = ab2.block(0);
		BasicState ab2l = ab2.basic(0), ab2r = ab2.basic(0);
		eps(ab2s, ab2d);
		eps(ab2d, ab2l);
		eps(ab2d, ab2r);
		atom(ab2l, ab2d.endState, 1);
		atom(ab2r, ab2d.endState, 2);
		eps(ab2d.endState, ab2s.stopState);
		ATN aorb = ab2.buildRaw();
		aorb.decisionToDFA = new DFA[] { new DFA(ab2d, 0) };
		StubParser aorbP = TestShadowFullDFA.dummyParser(aorb, primedStream(1, 2));
		aorbP.setErrorHandler(new DefaultErrorStrategy());
		ParserATNSimulator aorbSim = new ParserATNSimulator(aorbP, aorb);
		ParserRuleContext foreign = new ParserRuleContext(ParserRuleContext.EMPTY, 99);
		assertTrue(ShadowFullDFA.predict(aorbSim, aorb.decisionToDFA[0], aorbP.getInputStream(), 0, foreign, false) >= 1);
		BufferedTokenStream gen = bufferedStream(1);
		assertTrue(ShadowFullDFA.predict(aorbSim, aorb.decisionToDFA[0], gen, 0, foreign, false) >= 1);
		assertEquals(0, gen.index());
		assertEquals(1, aorbSim.adaptivePredict(aorbP.getInputStream(), 0, ParserRuleContext.EMPTY));
		aorbP.getInputStream().seek(0);
		assertEquals(1, aorbSim.adaptivePredict(aorbP.getInputStream(), 0, ParserRuleContext.EMPTY));
		aorbP.getInputStream().seek(1);
		assertEquals(2, aorbSim.adaptivePredict(aorbP.getInputStream(), 0, ParserRuleContext.EMPTY));

		TokenStream badIn = primedStream(9);
		ParserATNSimulator badSim = new ParserATNSimulator(TestShadowFullDFA.dummyParser(aorb, badIn), aorb);
		try {
			int alt = badSim.adaptivePredict(badIn, 0, ParserRuleContext.EMPTY);
			assertTrue(alt == ATN.INVALID_ALT_NUMBER || alt < 1);
		}
		catch (NoViableAltException expected) {
			assertEquals(0, badIn.index());
		}

		// Warm shadow edge miss on unseen token 2
		AtnBuilder singleAlt = AtnBuilder.parser(2);
		RuleStartState ss = singleAlt.rule(0);
		BasicBlockStartState sdec = singleAlt.block(0);
		BasicState sa = singleAlt.basic(0);
		eps(ss, sdec);
		eps(sdec, sa);
		atom(sa, sdec.endState, 1);
		eps(sdec.endState, ss.stopState);
		ATN satn = singleAlt.build();
		ParserATNSimulator sAsim = new ParserATNSimulator(TestShadowFullDFA.dummyParser(satn, primedStream(1)), satn);
		assertEquals(1, ShadowFullDFA.predict(sAsim, satn.decisionToDFA[0], primedStream(1), 0, ParserRuleContext.EMPTY, false));
		int singleMiss = ShadowFullDFA.predict(sAsim, satn.decisionToDFA[0], primedStream(2), 0, ParserRuleContext.EMPTY, false);
		assertTrue(singleMiss == ATN.INVALID_ALT_NUMBER || singleMiss == 1);
		int singleWarm = ShadowFullDFA.tryWarmPredict(sAsim, satn.decisionToDFA[0], primedStream(2), 0, ParserRuleContext.EMPTY, false);
		assertTrue(singleWarm == ATN.INVALID_ALT_NUMBER || singleWarm == 1);
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.tryWarmPredict(aorbSim, aorb.decisionToDFA[0], primedStream(3), 0, ParserRuleContext.EMPTY, false));

		// Direct adaptivePredictSlow(..., useContext=false) on warmed DFA exercises warmS0 != null (L1120, L1124)
		aorbP.getInputStream().seek(0);
		assertEquals(1, ((Integer) ReflectTestSupport.invoke(aorbSim, "adaptivePredictSlow",
			new Class<?>[] { DFA.class, TokenStream.class, ParserRuleContext.class, boolean.class, boolean.class, boolean.class },
			aorb.decisionToDFA[0], aorbP.getInputStream(), ParserRuleContext.EMPTY, false, false, false)).intValue());

		// Deterministic ATN.ensureStaticLl1Seeded double-checked lock hit (ATN:465-466)
		final ATN dclSeedAtn = ATNTestHelpers.buildParserAorB();
		dclSeedAtn.staticLl1Seeded = false;
		final java.util.concurrent.atomic.AtomicReference<Throwable> seedErr =
			new java.util.concurrent.atomic.AtomicReference<Throwable>();
		Thread seedWaiter = new Thread(new Runnable() {
			@Override
			public void run() {
				try {
					dclSeedAtn.ensureStaticLl1Seeded();
				}
				catch (Throwable t) {
					seedErr.set(t);
				}
			}
		});
		Object ll1Lock = ReflectTestSupport.getField(dclSeedAtn, "ll1Lock");
		synchronized (ll1Lock) {
			seedWaiter.start();
			long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
			while (seedWaiter.getState() != Thread.State.BLOCKED && seedWaiter.isAlive() && System.nanoTime() - deadline < 0L) {
				Thread.yield();
			}
			dclSeedAtn.ensureStaticLl1Seeded();
		}
		seedWaiter.join(15_000L);
		assertFalse("seedWaiter thread hung", seedWaiter.isAlive());
		assertNull(seedErr.get());
		assertTrue(dclSeedAtn.staticLl1Seeded);

		// Deterministic ShadowFullDFA.s0full CAS-loss in resolveOrBuildStart (ShadowFullDFA:618-621)
		AtnBuilder casB = AtnBuilder.parser(2);
		RuleStartState casStart = casB.rule(0);
		BasicBlockStartState casDec = casB.block(0);
		final ShadowFullDFA[] casShadowRef = new ShadowFullDFA[1];
		final DFAState[] casExistingRef = new DFAState[1];
		ATNState casMid = new ATNState() {
			@Override public int getStateType() { return BASIC; }
			@Override
			public int getNumberOfOptimizedTransitions() {
				if (casExistingRef[0] != null && casShadowRef[0] != null) {
					casShadowRef[0].shadowDfa.s0full.compareAndSet(null, casExistingRef[0]);
				}
				return super.getNumberOfOptimizedTransitions();
			}
		};
		casB.add(casMid, 0);
		eps(casStart, casDec);
		eps(casDec, casMid);
		atom(casMid, casDec.endState, 1);
		eps(casDec.endState, casStart.stopState);
		ATN casAtn = casB.build();
		ShadowFullDFA casShadow = ShadowFullDFA.getOrCreate(casAtn, casAtn.decisionToDFA[0]);
		DFAState winnerS0 = new DFAState(casShadow.shadowDfa, new ATNConfigSet());
		winnerS0.setAcceptState(ParserATNSimulator.acceptInfoForAlt(1));
		casShadowRef[0] = casShadow;
		casExistingRef[0] = winnerS0;
		assertEquals(1, ShadowFullDFA.predict(new ParserATNSimulator(casAtn), casAtn.decisionToDFA[0], primedStream(1), 0, ParserRuleContext.EMPTY, false));
		assertSame(winnerS0, casShadow.shadowDfa.s0full.get());

		// Deterministic ShadowFullDFA.stepAndLink existing contextTarget branch (ShadowFullDFA:737, 746)
		PostEdgeFixture linkFx = new PostEdgeFixture();
		ParserATNSimulator linkSim = new ParserATNSimulator(linkFx.atn);
		DFA linkDfa = linkFx.atn.decisionToDFA[0];
		assertEquals(ATN.INVALID_ALT_NUMBER, ShadowFullDFA.predict(linkSim, linkDfa, streamOf(5, 3), 0, linkFx.ctxG1M(), false));
		ShadowFullDFA linkSh = ShadowFullDFA.getOrCreate(linkFx.atn, linkDfa);
		DFAState linkS1 = linkSh.shadowDfa.s0full.get().getTarget(5);
		int linkMRet = linkSim.getReturnState(new ParserRuleContext(ParserRuleContext.EMPTY, linkFx.mInv));
		linkS1.setContextSensitive(linkFx.atn);
		linkS1.setContextTarget(linkMRet, new DFAState(linkSh.shadowDfa, new ATNConfigSet()));
		assertEquals(2, ShadowFullDFA.predict(linkSim, linkDfa, streamOf(5, 1, 3), 0, linkFx.ctxG1M(), false));
		assertTrue(linkS1.isContextSensitive());

		// ParserSimulatorColdSupport.createStaticNoViableAlt with staticSummary != null and out-of-range decision
		satn.getStaticSummary();
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(sAsim, primedStream(2), satn.decisionToState.size(), null));
		assertNotNull(ParserSimulatorColdSupport.createStaticNoViableAlt(sAsim, primedStream(2), -1, null));

		// addDFAState when dfa.states transitions from empty -> non-empty during conflict detection (ParserATNSimulator:3251-3252)
		final DFA lateDfa = new DFA(ambd, 0);
		ATNConfigSet lateConflict = new ATNConfigSet() {
			@Override
			public void setConflictInfo(ConflictInfo conflictInfo) {
				super.setConflictInfo(conflictInfo);
				ATNConfigSet other = new ATNConfigSet();
				other.add(new ATNConfig(amb.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
				lateDfa.addState(new DFAState(lateDfa, other.clone(true)));
			}
		};
		lateConflict.add(new ATNConfig(amb.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		lateConflict.add(new ATNConfig(amb.states.get(0), 2, PredictionContext.EMPTY_LOCAL));
		DFAState addedLate = ambSim.addDFAState(lateDfa, lateConflict, new PredictionContextCache());
		assertNotNull(addedLate);
		assertTrue(addedLate.isAcceptState());
	}
}
