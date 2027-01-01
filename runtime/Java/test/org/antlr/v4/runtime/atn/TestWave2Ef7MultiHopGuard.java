/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Soundness, stack-hijack, hop-cap, crash-safety, and {@code k >= 2} Band-2
 * tests for Wave 2A {@code EF7} ({@link MultiHopContextGuard},
 * {@link ContextFollowAnalyzer}, {@link FlatParserDfaTable},
 * {@link FlatParserDfaBuilder}, and {@link ParserSimulatorColdSupport}).
 */
public class TestWave2Ef7MultiHopGuard {

	private static final int TOK_A = 1;
	private static final int TOK_B = 2;
	private static final int TOK_C = 3;
	private static final int TOK_D = 4;
	private static final int TOK_E = 5;

	private static Parser dummyParser(ATN atn, TokenStream input) {
		return new Parser(input) {
			@SuppressWarnings("deprecation") @Override public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() {
				String[] names = new String[atn.ruleToStartState.length];
				for (int i = 0; i < names.length; i++) {
					names[i] = "r" + i;
				}
				return names;
			}
			@Override public String getGrammarFileName() { return "Ef7Test.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static CommonTokenStream streamOf(int... types) {
		CommonToken[] tokens = new CommonToken[types.length + 1];
		for (int i = 0; i < types.length; i++) {
			tokens[i] = new CommonToken(types[i], "t" + types[i]);
		}
		tokens[types.length] = new CommonToken(Token.EOF, "<EOF>");
		CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.asList(tokens)));
		ts.fill();
		return ts;
	}

	private static final class MultiHopLl1Fixture {
		final ATN atn;
		final int invPass1;     // r1: r0
		final int invPass2;     // r2: r1
		final int invSafeRoot;  // r3: r2 B
		final int invDangerRoot;// r4: r2 A
		final int invHijack;    // r5: r0 (A | eps)  <-- BOTH danger(A) AND pass!
		final int invSafeAboveHijack; // r6: r5 B
		final int invSelfPass;  // r7: r0 | r7 (self-recursive pass chain for MAX_GUARD_HOPS)
		final int invSelfPassFromR7;
		final int invSafeAboveR7; // r8: r7 B
		final int nonRuleState;

		MultiHopLl1Fixture(ATN atn, int invPass1, int invPass2, int invSafeRoot, int invDangerRoot,
						   int invHijack, int invSafeAboveHijack, int invSelfPass,
						   int invSelfPassFromR7, int invSafeAboveR7, int nonRuleState)
		{
			this.atn = atn;
			this.invPass1 = invPass1;
			this.invPass2 = invPass2;
			this.invSafeRoot = invSafeRoot;
			this.invDangerRoot = invDangerRoot;
			this.invHijack = invHijack;
			this.invSafeAboveHijack = invSafeAboveHijack;
			this.invSelfPass = invSelfPass;
			this.invSelfPassFromR7 = invSelfPassFromR7;
			this.invSafeAboveR7 = invSafeAboveR7;
			this.nonRuleState = nonRuleState;
		}
	}

	/**
	 * Builds a 9-rule parser ATN exercising:
	 * <ul>
	 *   <li>{@code r0}: {@code dec0 = (A | eps)} (reaches stop -> context-sensitive on A)</li>
	 *   <li>{@code r1}: {@code r0} (pass hop 1, non-optimized so tail-call skip does not bypass guard)</li>
	 *   <li>{@code r2}: {@code r1} (pass hop 2)</li>
	 *   <li>{@code r3}: {@code r2 B} (safe 3-hop caller)</li>
	 *   <li>{@code r4}: {@code r2 A} (dangerous 3-hop caller)</li>
	 *   <li>{@code r5}: {@code r0 (A | eps)} (BOTH {@code danger(A)} AND {@code pass} — stack-hijack hazard!)</li>
	 *   <li>{@code r6}: {@code r5 B} (safe caller above hijack caller {@code r5})</li>
	 *   <li>{@code r7}: {@code r0 | r7} (recursive {@code pass} chain to test {@code MAX_GUARD_HOPS})</li>
	 *   <li>{@code r8}: {@code r7 B} (safe caller above {@code r7})</li>
	 * </ul>
	 */
	private static MultiHopLl1Fixture buildMultiHopLl1Fixture() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		int numRules = 10;
		RuleStartState[] starts = new RuleStartState[numRules];
		RuleStopState[] stops = new RuleStopState[numRules];
		for (int r = 0; r < numRules; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]);
			atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// r0: dec0 = A | eps
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState(); d0End.ruleIndex = 0; d0.endState = d0End;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		atn.addState(d0); atn.addState(d0End); atn.addState(a1); atn.addState(a2);
		atn.defineDecisionState(d0);
		starts[0].addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(a1));
		d0.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(d0End, TOK_A));
		a2.addTransition(new EpsilonTransition(d0End));
		d0End.addTransition(new EpsilonTransition(stops[0]));

		// r1: r0 (pass)
		BasicState invPass1 = new BasicState(); invPass1.ruleIndex = 1;
		atn.addState(invPass1);
		starts[1].addTransition(new EpsilonTransition(invPass1));
		invPass1.addTransition(new RuleTransition(starts[0], 0, 0, stops[1]));
		stops[0].addTransition(new EpsilonTransition(stops[1]));

		// r2: r1 (pass)
		BasicState invPass2 = new BasicState(); invPass2.ruleIndex = 2;
		atn.addState(invPass2);
		starts[2].addTransition(new EpsilonTransition(invPass2));
		invPass2.addTransition(new RuleTransition(starts[1], 1, 0, stops[2]));
		stops[1].addTransition(new EpsilonTransition(stops[2]));

		// r3: r2 B (safe)
		BasicState invSafeRoot = new BasicState(); invSafeRoot.ruleIndex = 3;
		BasicState folSafeRoot = new BasicState(); folSafeRoot.ruleIndex = 3;
		atn.addState(invSafeRoot); atn.addState(folSafeRoot);
		starts[3].addTransition(new EpsilonTransition(invSafeRoot));
		invSafeRoot.addTransition(new RuleTransition(starts[2], 2, 0, folSafeRoot));
		folSafeRoot.addTransition(new AtomTransition(stops[3], TOK_B));
		stops[2].addTransition(new EpsilonTransition(folSafeRoot));

		// r4: r2 A (danger)
		BasicState invDangerRoot = new BasicState(); invDangerRoot.ruleIndex = 4;
		BasicState folDangerRoot = new BasicState(); folDangerRoot.ruleIndex = 4;
		atn.addState(invDangerRoot); atn.addState(folDangerRoot);
		starts[4].addTransition(new EpsilonTransition(invDangerRoot));
		invDangerRoot.addTransition(new RuleTransition(starts[2], 2, 0, folDangerRoot));
		folDangerRoot.addTransition(new AtomTransition(stops[4], TOK_A));
		stops[2].addTransition(new EpsilonTransition(folDangerRoot));

		// r5: r0 (A | eps)  -> invHijack is BOTH danger(A) AND pass!
		BasicState invHijack = new BasicState(); invHijack.ruleIndex = 5;
		BasicBlockStartState d5 = new BasicBlockStartState(); d5.ruleIndex = 5;
		BlockEndState d5End = new BlockEndState(); d5End.ruleIndex = 5; d5.endState = d5End;
		BasicState h1 = new BasicState(); h1.ruleIndex = 5;
		BasicState h2 = new BasicState(); h2.ruleIndex = 5;
		atn.addState(invHijack); atn.addState(d5); atn.addState(d5End); atn.addState(h1); atn.addState(h2);
		atn.defineDecisionState(d5);
		starts[5].addTransition(new EpsilonTransition(invHijack));
		invHijack.addTransition(new RuleTransition(starts[0], 0, 0, d5));
		d5.addTransition(new EpsilonTransition(h1));
		d5.addTransition(new EpsilonTransition(h2));
		h1.addTransition(new AtomTransition(d5End, TOK_A));
		h2.addTransition(new EpsilonTransition(d5End));
		d5End.addTransition(new EpsilonTransition(stops[5]));
		stops[0].addTransition(new EpsilonTransition(d5));

		// r6: r5 B
		BasicState invSafeAboveHijack = new BasicState(); invSafeAboveHijack.ruleIndex = 6;
		BasicState folSafeAboveHijack = new BasicState(); folSafeAboveHijack.ruleIndex = 6;
		atn.addState(invSafeAboveHijack); atn.addState(folSafeAboveHijack);
		starts[6].addTransition(new EpsilonTransition(invSafeAboveHijack));
		invSafeAboveHijack.addTransition(new RuleTransition(starts[5], 5, 0, folSafeAboveHijack));
		folSafeAboveHijack.addTransition(new AtomTransition(stops[6], TOK_B));
		stops[5].addTransition(new EpsilonTransition(folSafeAboveHijack));

		// r7: r0 | r7 (recursive pass chain)
		BasicBlockStartState d7 = new BasicBlockStartState(); d7.ruleIndex = 7;
		BlockEndState d7End = new BlockEndState(); d7End.ruleIndex = 7; d7.endState = d7End;
		BasicState invSelfPass = new BasicState(); invSelfPass.ruleIndex = 7;
		BasicState invSelfPassFromR7 = new BasicState(); invSelfPassFromR7.ruleIndex = 7;
		atn.addState(d7); atn.addState(d7End); atn.addState(invSelfPass); atn.addState(invSelfPassFromR7);
		atn.defineDecisionState(d7);
		starts[7].addTransition(new EpsilonTransition(d7));
		d7.addTransition(new EpsilonTransition(invSelfPass));
		d7.addTransition(new EpsilonTransition(invSelfPassFromR7));
		invSelfPass.addTransition(new RuleTransition(starts[0], 0, 0, d7End));
		invSelfPassFromR7.addTransition(new RuleTransition(starts[7], 7, 0, d7End));
		d7End.addTransition(new EpsilonTransition(stops[7]));
		stops[0].addTransition(new EpsilonTransition(d7End));
		stops[7].addTransition(new EpsilonTransition(d7End));

		// r8: r7 B (safe caller above r7)
		BasicState invSafeAboveR7 = new BasicState(); invSafeAboveR7.ruleIndex = 8;
		BasicState folSafeAboveR7 = new BasicState(); folSafeAboveR7.ruleIndex = 8;
		atn.addState(invSafeAboveR7); atn.addState(folSafeAboveR7);
		starts[8].addTransition(new EpsilonTransition(invSafeAboveR7));
		invSafeAboveR7.addTransition(new RuleTransition(starts[7], 7, 0, folSafeAboveR7));
		folSafeAboveR7.addTransition(new AtomTransition(stops[8], TOK_B));
		stops[7].addTransition(new EpsilonTransition(folSafeAboveR7));

		// r9: r7 A (conflicting caller above r7 so followOver[7] contains TOK_A -> forces multi-hop guard!)
		BasicState invDangerAboveR7 = new BasicState(); invDangerAboveR7.ruleIndex = 9;
		BasicState folDangerAboveR7 = new BasicState(); folDangerAboveR7.ruleIndex = 9;
		atn.addState(invDangerAboveR7); atn.addState(folDangerAboveR7);
		starts[9].addTransition(new EpsilonTransition(invDangerAboveR7));
		invDangerAboveR7.addTransition(new RuleTransition(starts[7], 7, 0, folDangerAboveR7));
		folDangerAboveR7.addTransition(new AtomTransition(stops[9], TOK_A));
		stops[7].addTransition(new EpsilonTransition(folDangerAboveR7));

		atn.freezeStatesSnapshot();
		atn.clearDFA();
		return new MultiHopLl1Fixture(atn,
			invPass1.stateNumber, invPass2.stateNumber, invSafeRoot.stateNumber, invDangerRoot.stateNumber,
			invHijack.stateNumber, invSafeAboveHijack.stateNumber,
			invSelfPass.stateNumber, invSelfPassFromR7.stateNumber, invSafeAboveR7.stateNumber,
			a1.stateNumber);
	}

	@Test
	public void testLl1MultiHopPassChainDangerHijackHopCapAndCrashSafety() {
		MultiHopLl1Fixture fx = buildMultiHopLl1Fixture();
		fx.atn.ensureStaticLl1Seeded();
		CommonTokenStream sAB = streamOf(TOK_A, TOK_B);
		Parser p = dummyParser(fx.atn, sAB);
		ParserATNSimulator sim = new ParserATNSimulator(p, fx.atn);
		p.setInterpreter(sim);
		sim.setPredictionMode(PredictionMode.LL);

		// 1. 3-hop safe chain: r3 -> r2 -> r1 -> r0 resolves alt 1 via EF7 guard:
		//    with force_global_context=true resolves with ZERO DFA construction, and with default
		//    always_try_local_context=true runs SLL first then resolves post-SLL with ZERO ShadowFullDFA!
		ParserRuleContext ctxR3 = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invSafeRoot);
		ParserRuleContext ctxR2Safe = new ParserRuleContext(ctxR3, fx.invPass2);
		ParserRuleContext ctxR1Safe = new ParserRuleContext(ctxR2Safe, fx.invPass1);
		sim.force_global_context = true;
		assertEquals(1, sim.adaptivePredict(sAB, 0, ctxR1Safe));
		assertNull("force_global_context=true 3-hop EF7 guard must resolve without building DFA",
			fx.atn.decisionToDFA[0].s0.get());
		sim.force_global_context = false;
		assertEquals(1, sim.adaptivePredict(sAB, 0, ctxR1Safe));
		assertNotNull("Default always_try_local_context=true must run SLL first",
			fx.atn.decisionToDFA[0].s0.get());
		assertNull("Post-SLL 3-hop EF7 guard must resolve without ShadowFullDFA",
			fx.atn.shadowFullDfas);
		assertNull(fx.atn.decisionToDFA[0].s0full.get());

		// 2. 3-hop dangerous chain: r4 -> r2 -> r1 -> r0 MUST defer (probe == 0)!
		ParserRuleContext ctxR4 = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invDangerRoot);
		ParserRuleContext ctxR2Danger = new ParserRuleContext(ctxR4, fx.invPass2);
		ParserRuleContext ctxR1Danger = new ParserRuleContext(ctxR2Danger, fx.invPass1);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxR1Danger, TOK_A));

		// 3. danger ∩ pass stack-hijack hazard: r6(safe) -> r5(danger & pass) -> r0 MUST defer!
		ParserRuleContext ctxR6 = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invSafeAboveHijack);
		ParserRuleContext ctxR5 = new ParserRuleContext(ctxR6, fx.invHijack);
		assertEquals("danger must be checked strictly BEFORE pass to avoid stack hijack",
			0, ContextFollowAnalyzer.probe(sim, 0, ctxR5, TOK_A));

		// 4. Hop budget boundary: 15 pass frames -> safe resolves; 16 pass frames -> defers!
		ParserRuleContext ctxSafeBase = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invSafeAboveR7);
		ParserRuleContext chain15 = ctxSafeBase;
		for (int i = 0; i < 14; i++) {
			chain15 = new ParserRuleContext(chain15, fx.invSelfPassFromR7);
		}
		chain15 = new ParserRuleContext(chain15, fx.invSelfPass);
		assertEquals(1, ContextFollowAnalyzer.probe(sim, 0, chain15, TOK_A));

		ParserRuleContext chain16 = ctxSafeBase;
		for (int i = 0; i < 15; i++) {
			chain16 = new ParserRuleContext(chain16, fx.invSelfPassFromR7);
		}
		chain16 = new ParserRuleContext(chain16, fx.invSelfPass);
		assertEquals("16 pass frames hit MAX_GUARD_HOPS -> conservative defer",
			0, ContextFollowAnalyzer.probe(sim, 0, chain16, TOK_A));

		// 5. Root frame safety: empty root defers conservatively (0) for skippedStopStates soundness
		ParserRuleContext passToRoot = new ParserRuleContext(ParserRuleContext.EMPTY, fx.invPass1);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, passToRoot, TOK_A));
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, passToRoot, Token.EOF));

		// 5b. tail_call_preserves_sll == false must bypass multi-hop guard cleanly
		sim.tail_call_preserves_sll = false;
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, ctxR1Safe, TOK_A));
		sim.tail_call_preserves_sll = true;

		// 6. Crash safety: invalid / out-of-range / non-RuleTransition / cyclic ParserRuleContext
		ParserRuleContext invalidHigh = new ParserRuleContext(ParserRuleContext.EMPTY, 999_999);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, invalidHigh, TOK_A));
		ParserRuleContext nonRule = new ParserRuleContext(ParserRuleContext.EMPTY, fx.nonRuleState);
		assertEquals(0, ContextFollowAnalyzer.probe(sim, 0, nonRule, TOK_A));
		ParserRuleContext cycA = new ParserRuleContext(null, fx.invSelfPassFromR7);
		ParserRuleContext cycB = new ParserRuleContext(cycA, fx.invSelfPassFromR7);
		cycA.parent = cycB;
		ParserRuleContext cycLeaf = new ParserRuleContext(cycB, fx.invSelfPass);
		assertEquals("Cyclic ParserRuleContext must terminate cleanly via MAX_GUARD_HOPS",
			0, ContextFollowAnalyzer.probe(sim, 0, cycLeaf, TOK_A));
	}

	/**
	 * Builds a {@code k = 3} multi-hop context-sensitive parser ATN:
	 * <ul>
	 *   <li>{@code r0 (sub)}: {@code dec0 = (A B | A B D)} (alt 1 exits to caller; alt 2 is local!)</li>
	 *   <li>{@code r1 (midPass)}: {@code sub} (pass caller, hop 1)</li>
	 *   <li>{@code r2 (safeOuter)}: {@code midPass C} (safe caller -> alt 2 on {@code A B D}!)</li>
	 *   <li>{@code r3 (dangerOuter)}: {@code midPass D} (danger caller -> alt 1 on {@code A B D EOF}!)</li>
	 * </ul>
	 */
	private static ATN buildK3MultiHopConflictAtn(int[] invOut) {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState[] starts = new RuleStartState[4];
		RuleStopState[] stops = new RuleStopState[4];
		for (int r = 0; r < 4; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]);
			atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// r0: dec0 = (A B | A B D)
		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState(); d0End.ruleIndex = 0; d0.endState = d0End;
		BasicState a1s0 = new BasicState(); a1s0.ruleIndex = 0;
		BasicState a1s1 = new BasicState(); a1s1.ruleIndex = 0;
		BasicState a2s0 = new BasicState(); a2s0.ruleIndex = 0;
		BasicState a2s1 = new BasicState(); a2s1.ruleIndex = 0;
		BasicState a2s2 = new BasicState(); a2s2.ruleIndex = 0;
		atn.addState(d0); atn.addState(d0End);
		atn.addState(a1s0); atn.addState(a1s1);
		atn.addState(a2s0); atn.addState(a2s1); atn.addState(a2s2);
		atn.defineDecisionState(d0);
		starts[0].addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(a1s0));
		d0.addTransition(new EpsilonTransition(a2s0));
		a1s0.addTransition(new AtomTransition(a1s1, TOK_A));
		a1s1.addTransition(new AtomTransition(d0End, TOK_B));
		a2s0.addTransition(new AtomTransition(a2s1, TOK_A));
		a2s1.addTransition(new AtomTransition(a2s2, TOK_B));
		a2s2.addTransition(new AtomTransition(d0End, TOK_D));
		d0End.addTransition(new EpsilonTransition(stops[0]));

		// r1: midPass -> r0
		BasicState invMid = new BasicState(); invMid.ruleIndex = 1;
		atn.addState(invMid);
		starts[1].addTransition(new EpsilonTransition(invMid));
		invMid.addTransition(new RuleTransition(starts[0], 0, 0, stops[1]));
		stops[0].addTransition(new EpsilonTransition(stops[1]));

		// r2: safeOuter -> r1 C
		BasicState invSafe = new BasicState(); invSafe.ruleIndex = 2;
		BasicState folSafe = new BasicState(); folSafe.ruleIndex = 2;
		atn.addState(invSafe); atn.addState(folSafe);
		starts[2].addTransition(new EpsilonTransition(invSafe));
		invSafe.addTransition(new RuleTransition(starts[1], 1, 0, folSafe));
		folSafe.addTransition(new AtomTransition(stops[2], TOK_C));
		stops[1].addTransition(new EpsilonTransition(folSafe));

		// r3: dangerOuter -> r1 D
		BasicState invDanger = new BasicState(); invDanger.ruleIndex = 3;
		BasicState folDanger = new BasicState(); folDanger.ruleIndex = 3;
		atn.addState(invDanger); atn.addState(folDanger);
		starts[3].addTransition(new EpsilonTransition(invDanger));
		invDanger.addTransition(new RuleTransition(starts[1], 1, 0, folDanger));
		folDanger.addTransition(new AtomTransition(stops[3], TOK_D));
		stops[1].addTransition(new EpsilonTransition(folDanger));

		atn.freezeStatesSnapshot();
		atn.clearDFA();
		invOut[0] = invMid.stateNumber;
		invOut[1] = invSafe.stateNumber;
		invOut[2] = invDanger.stateNumber;
		return atn;
	}

	@Test
	public void testK3Band2GuardedFlatParserDfaMultiHopAndReportAmbiguityBypass() {
		int[] invs = new int[3];
		ATN atn = buildK3MultiHopConflictAtn(invs);
		CommonTokenStream stream = streamOf(TOK_A, TOK_B, TOK_D);
		Parser p = dummyParser(atn, stream);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);

		ParserRuleContext ctxSafe = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, invs[1]), invs[0]);
		ParserRuleContext ctxDanger = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, invs[2]), invs[0]);

		// Warm SLL DFA on (A, B, D) -> SLL conflict (alt 1 vs alt 2; sllAlt == 1, localAlt == 2!)
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(stream, 0, ctxSafe));
		DFA dfa = atn.decisionToDFA[0];
		FlatParserDfaTable tbl = FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa, dfa.s0.get(), 1);
		assertNotNull(tbl);
		assertTrue(tbl.hasSllConflicts);
		assertEquals("SLL mode must still return sllAlt=1", 1, tbl.walkMulti(stream, TOK_A, 0, true));
		assertEquals("LL mode must return Band-2 guard slot 0 (-3)",
			-FlatParserDfaTable.GUARD_RETURN_BASE, tbl.walkMulti(stream, TOK_A, 0, false));
		MultiHopContextGuard.FlatGuardSet gs = atn.getOptRegistry().getFlatParserGuardSet(0);
		assertNotNull("FlatGuardSet must be atomically published alongside FlatParserDfaTable", gs);

		// Switch to LL: safe 2-hop caller MUST resolve directly to localAlt=2 with ZERO ShadowFullDFA!
		sim.setPredictionMode(PredictionMode.LL);
		assertEquals(2, sim.adaptivePredict(stream, 0, ctxSafe));
		assertNull("Guarded safe caller must not construct ShadowFullDFA", atn.shadowFullDfas);

		// Dangerous 2-hop caller defers to ShadowFullDFA / full-LL and returns alt 1!
		assertEquals(1, sim.adaptivePredict(stream, 0, ctxDanger));
		assertEquals(2, sim.adaptivePredict(stream, 0, ctxSafe));
		assertEquals(1, sim.adaptivePredict(stream, 0, ctxDanger));

		// Diagnostic listener requiring context-sensitivity reports MUST bypass Band-2 guard!
		final AtomicInteger ctxSensCount = new AtomicInteger();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public void reportContextSensitivity(Parser recognizer, DFA d, int startIndex, int stopIndex,
												 int prediction, SimulatorState acceptState)
			{
				ctxSensCount.incrementAndGet();
			}
		});
		assertEquals(2, sim.adaptivePredict(stream, 0, ctxSafe));
		assertTrue("Context-sensitivity listener must bypass Band-2 guard", ctxSensCount.get() > 0);
	}

	/**
	 * Verifies the {@code j == k} empty-outer-suffix disqualification rule:
	 * {@code r0: dec0 = (A B | A B)} where alt 1 reaches outer context at {@code j == k == 2}
	 * without consuming any outer token must NOT be certified as a Band-2 guard.
	 */
	@Test
	public void testEmptyOuterSuffixAtStepKIsDisqualifiedFromBand2Guard() {
		ATN atn = new ATN(ATNType.PARSER, 6);
		RuleStartState[] starts = new RuleStartState[3];
		RuleStopState[] stops = new RuleStopState[3];
		for (int r = 0; r < 3; r++) {
			starts[r] = new RuleStartState(); starts[r].ruleIndex = r;
			stops[r] = new RuleStopState(); stops[r].ruleIndex = r;
			starts[r].stopState = stops[r];
			atn.addState(starts[r]);
			atn.addState(stops[r]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		BasicBlockStartState d0 = new BasicBlockStartState(); d0.ruleIndex = 0;
		BlockEndState d0End = new BlockEndState(); d0End.ruleIndex = 0; d0.endState = d0End;
		BasicState a1s0 = new BasicState(); a1s0.ruleIndex = 0;
		BasicState a1s1 = new BasicState(); a1s1.ruleIndex = 0;
		BasicState a2s0 = new BasicState(); a2s0.ruleIndex = 0;
		BasicState a2s1 = new BasicState(); a2s1.ruleIndex = 0;
		BasicState localTail = new BasicState(); localTail.ruleIndex = 0;
		atn.addState(d0); atn.addState(d0End);
		atn.addState(a1s0); atn.addState(a1s1);
		atn.addState(a2s0); atn.addState(a2s1); atn.addState(localTail);
		atn.defineDecisionState(d0);
		starts[0].addTransition(new EpsilonTransition(d0));
		d0.addTransition(new EpsilonTransition(a1s0));
		d0.addTransition(new EpsilonTransition(a2s0));
		// Alt 1: A B -> stop[0] (reaches outer context at j=2!)
		a1s0.addTransition(new AtomTransition(a1s1, TOK_A));
		a1s1.addTransition(new AtomTransition(stops[0], TOK_B));
		// Alt 2: A B -> d0End -> E -> stop[0] (stays strictly local at k=2, expects E!)
		a2s0.addTransition(new AtomTransition(a2s1, TOK_A));
		a2s1.addTransition(new AtomTransition(d0End, TOK_B));
		d0End.addTransition(new AtomTransition(localTail, TOK_E));
		localTail.addTransition(new EpsilonTransition(stops[0]));

		// r1: r0 C
		BasicState inv1 = new BasicState(); inv1.ruleIndex = 1;
		BasicState fol1 = new BasicState(); fol1.ruleIndex = 1;
		atn.addState(inv1); atn.addState(fol1);
		starts[1].addTransition(new EpsilonTransition(inv1));
		inv1.addTransition(new RuleTransition(starts[0], 0, 0, fol1));
		fol1.addTransition(new AtomTransition(stops[1], TOK_C));
		stops[0].addTransition(new EpsilonTransition(fol1));

		// r2: r0 E (same as localTail's E!)
		BasicState inv2 = new BasicState(); inv2.ruleIndex = 2;
		BasicState fol2 = new BasicState(); fol2.ruleIndex = 2;
		atn.addState(inv2); atn.addState(fol2);
		starts[2].addTransition(new EpsilonTransition(inv2));
		inv2.addTransition(new RuleTransition(starts[0], 0, 0, fol2));
		fol2.addTransition(new AtomTransition(stops[2], TOK_E));
		stops[0].addTransition(new EpsilonTransition(fol2));

		atn.freezeStatesSnapshot();
		atn.clearDFA();

		CommonTokenStream stream = streamOf(TOK_A, TOK_B, TOK_E);
		Parser p = dummyParser(atn, stream);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(stream, 0, new ParserRuleContext(ParserRuleContext.EMPTY, inv2.stateNumber)));

		DFA dfa = atn.decisionToDFA[0];
		org.antlr.v4.runtime.dfa.DFAState sA = dfa.s0.get().getTarget(TOK_A);
		assertNotNull(sA);
		// Build a fresh DFA with s0 -> sA -> conflictAtK2 where alt 1 reached outer context on edge TOK_B (j == k == 2)
		DFA synthetic = new DFA(d0, 0);
		org.antlr.v4.runtime.dfa.DFAState syn0 = new org.antlr.v4.runtime.dfa.DFAState(synthetic, dfa.s0.get().configs);
		org.antlr.v4.runtime.dfa.DFAState synA = new org.antlr.v4.runtime.dfa.DFAState(synthetic, sA.configs);
		ATNConfigSet conflictConfigs = new ATNConfigSet();
		ATNConfig c1 = ATNConfig.create(stops[0], 1, PredictionContext.EMPTY_LOCAL);
		c1.setOuterContextDepth(1); // alt 1 exited at j == k == 2!
		ATNConfig c2 = ATNConfig.create(d0End, 2, PredictionContext.EMPTY_LOCAL); // alt 2 local
		conflictConfigs.add(c1);
		conflictConfigs.add(c2);
		BitSet confAlts = new BitSet();
		confAlts.set(1);
		confAlts.set(2);
		conflictConfigs.setConflictInfo(new ConflictInfo(confAlts, false));
		conflictConfigs.optimizeConfigs(sim);
		org.antlr.v4.runtime.dfa.DFAState synAB = new org.antlr.v4.runtime.dfa.DFAState(synthetic, conflictConfigs.clone(true));
		synAB.setAcceptState(new org.antlr.v4.runtime.dfa.AcceptStateInfo(1));
		syn0.setTarget(TOK_A, synA);
		synA.setTarget(TOK_B, synAB);
		synthetic.s0.set(syn0);

		FlatParserDfaBuilder.BuildOutput out = FlatParserDfaBuilder.buildWithGuards(atn, synthetic, syn0, 1);
		assertNotNull(out);
		assertNull("j == k empty-outer-suffix conflict MUST be disqualified from Band-2 guard", out.toGuardSet());
		assertEquals("Disqualified conflict must fall back to unguarded WALK_SLL_CONFLICT (-2)",
			FlatParserDfaTable.WALK_SLL_CONFLICT, out.table.walkMulti(stream, TOK_A, 0, false));
	}

	/**
	 * Verifies Band-2 runtime soundness guards:
	 * <ol>
	 *   <li>Root caller chain ({@code mid -> EMPTY}) MUST defer Band-2 to preserve
	 *       {@code skippedStopStates} semantics (allocating {@code ShadowFullDFA}
	 *       rather than short-circuiting);</li>
	 *   <li>{@code tail_call_preserves_sll == false} MUST bypass Band-2;</li>
	 *   <li>Stale/mismatched {@code FlatParserDfaTable} owner token MUST bypass
	 *       Band-2 cleanly (fixes ABA race against concurrent {@code FlatGuardSet}
	 *       republication).</li>
	 * </ol>
	 */
	@Test
	public void testBand2RootSkippedStopStatesSoundnessAndTailCallGuard() {
		int[] invs = new int[3];
		ATN atn = buildK3MultiHopConflictAtn(invs);
		CommonTokenStream stream = streamOf(TOK_A, TOK_B, TOK_D);
		Parser p = dummyParser(atn, stream);
		ParserATNSimulator sim = new ParserATNSimulator(p, atn);

		ParserRuleContext ctxRootMid = new ParserRuleContext(ParserRuleContext.EMPTY, invs[0]);
		ParserRuleContext ctxSafe = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, invs[1]), invs[0]);

		// Warm SLL DFA on (A, B, D) and publish Band-2 guarded FlatParserDfaTable
		sim.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim.adaptivePredict(stream, 0, ctxSafe));
		DFA dfa = atn.decisionToDFA[0];
		FlatParserDfaTable tbl = FlatParserDfaBuilder.buildAndPublishForTest(atn, dfa, dfa.s0.get(), 1);
		assertNotNull(tbl);
		assertEquals(-FlatParserDfaTable.GUARD_RETURN_BASE, tbl.walkMulti(stream, TOK_A, 0, false));
		MultiHopContextGuard.FlatGuardSet gs = atn.getOptRegistry().getFlatParserGuardSet(0);
		assertNotNull(gs);
		assertEquals("Direct MultiHopContextGuard.eval must defer at root (EMPTY)",
			ATN.INVALID_ALT_NUMBER, gs.guards[0].eval(sim, gs.invokingReturnStates, ctxRootMid));
		assertEquals("Direct MultiHopContextGuard.eval must resolve for safe non-root chain",
			2, gs.guards[0].eval(sim, gs.invokingReturnStates, ctxSafe));

		// 1. tail_call_preserves_sll == false must NOT short-circuit Band-2 (falls through to ShadowFullDFA)
		sim.setPredictionMode(PredictionMode.LL);
		sim.tail_call_preserves_sll = false;
		assertNull(atn.shadowFullDfas);
		assertEquals(2, sim.adaptivePredict(stream, 0, ctxSafe));
		assertNotNull("Disabling tail_call_preserves_sll must bypass Band-2 into ShadowFullDFA", atn.shadowFullDfas);
		sim.tail_call_preserves_sll = true;

		// 2. Root caller chain (mid -> EMPTY) must NOT short-circuit Band-2 either (fresh ATN with no ShadowFullDFA)
		int[] invs2 = new int[3];
		ATN atn2 = buildK3MultiHopConflictAtn(invs2);
		CommonTokenStream stream2 = streamOf(TOK_A, TOK_B, TOK_D);
		Parser p2 = dummyParser(atn2, stream2);
		ParserATNSimulator sim2 = new ParserATNSimulator(p2, atn2);
		sim2.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim2.adaptivePredict(stream2, 0, new ParserRuleContext(ParserRuleContext.EMPTY, invs2[0])));
		DFA dfa2 = atn2.decisionToDFA[0];
		FlatParserDfaTable tbl2 = FlatParserDfaBuilder.buildAndPublishForTest(atn2, dfa2, dfa2.s0.get(), 1);
		assertNotNull(tbl2);
		sim2.setPredictionMode(PredictionMode.LL);
		assertNull(atn2.shadowFullDfas);
		assertEquals(2, sim2.adaptivePredict(stream2, 0, new ParserRuleContext(ParserRuleContext.EMPTY, invs2[0])));
		assertNotNull("Root caller must defer Band-2 into ShadowFullDFA for skippedStopStates soundness", atn2.shadowFullDfas);

		// 3. Stale flat table passed to handleFlatSllConflict (ownerToken != flat) must bypass Band-2 cleanly
		int[] invs3 = new int[3];
		ATN atn3 = buildK3MultiHopConflictAtn(invs3);
		CommonTokenStream stream3 = streamOf(TOK_A, TOK_B, TOK_D);
		Parser p3 = dummyParser(atn3, stream3);
		ParserATNSimulator sim3 = new ParserATNSimulator(p3, atn3);
		ParserRuleContext ctxSafe3 = new ParserRuleContext(
			new ParserRuleContext(ParserRuleContext.EMPTY, invs3[1]), invs3[0]);
		sim3.setPredictionMode(PredictionMode.SLL);
		assertEquals(1, sim3.adaptivePredict(stream3, 0, ctxSafe3));
		DFA dfa3 = atn3.decisionToDFA[0];
		FlatParserDfaTable tbl3 = FlatParserDfaBuilder.buildAndPublishForTest(atn3, dfa3, dfa3.s0.get(), 1);
		assertNotNull(tbl3);
		sim3.setPredictionMode(PredictionMode.LL);
		assertNull(atn3.shadowFullDfas);
		// Pass a DIFFERENT FlatParserDfaTable (tbl2) as the walked table -> ABA ownerToken check rejects Band-2!
		assertEquals(2, ParserSimulatorColdSupport.handleFlatSllConflict(
			sim3, dfa3, tbl2, stream3, ctxSafe3, -FlatParserDfaTable.GUARD_RETURN_BASE));
		assertNotNull("Mismatched ownerToken must bypass Band-2 into ShadowFullDFA", atn3.shadowFullDfas);
	}
}
