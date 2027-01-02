/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.InputMismatchException;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.NoViableAltException;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.atn.ATNTestHelpers.*;
import static org.antlr.v4.runtime.atn.TestATNDeserializerAndLegacyUuids.opts;
import static org.antlr.v4.runtime.atn.TestATNDeserializerAndLegacyUuids.ser;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.altBlock;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.branchAtom;
import static org.antlr.v4.runtime.atn.TestATNStatesAndTransitions.state;
import static org.antlr.v4.runtime.atn.TestEpsilonClosureAndCycles.epsChain;
import static org.junit.Assert.*;

/**
 * Coverage for {@link ATNSerializer}, {@link ATNDeserializationOptimizer}
 * (rule bypass, set-rule inlining, chained-epsilon collapsing, set folding,
 * tail-call analysis), and interpreter/error-strategy serialization paths.
 */
public class TestATNSerializationAndOptimizer {

	private static ATN roundTrip(ATN atn, ATNDeserializationOptions o, String... ruleNames) {
		return new ATNDeserializer(o).deserialize(ser(atn, ruleNames));
	}

	private static int invokeOpt(String method, ATN atn) {
		return ((Integer) ReflectTestSupport.invokeStatic(
			ATNDeserializationOptimizer.class, method, new Class<?>[] { ATN.class }, atn)).intValue();
	}

	@Test
	public void serializerRoundTripsDecodedNamesAndLeftFactoredReturns() {
		ATN lex = buildLexerMatchA();
		List<String> lexRules = Collections.singletonList("A");
		List<String> lexTokens = Arrays.asList("EOF", "A");
		assertEquals(ATNDeserializer.SERIALIZED_VERSION, ATNSerializer.getSerialized(lex, lexRules).get(0));
		char[] chars = ATNSerializer.getSerializedAsChars(lex, lexRules);
		assertNotNull(ATNSerializer.getSerializedAsString(lex, lexRules));
		ATN restored = new ATNDeserializer(opts(true, true, false)).deserialize(chars);
		assertTrue(restored.grammarType == ATNType.LEXER && restored.states.size() == lex.states.size()
			&& restored.ruleToTokenType[0] == lex.ruleToTokenType[0] && restored.modeToStartState.size() == 1);

		ATNSerializer serObj = new ATNSerializer(lex, lexRules, lexTokens);
		assertTrue(ATNSerializer.getDecoded(lex, lexRules, lexTokens).length() > 0
			&& serObj.decode(chars) != null && serObj.getTokenName(Token.EOF) != null
			&& serObj.getTokenName(1) != null && serObj.getTokenName(999) != null
			&& ATNSerializer.getDecoded(buildParserAorB(), Collections.singletonList("s"), Arrays.asList("EOF", "A", "B")) != null);

		// Lexer with set, RuleTransition from TokensStartState, negative action sentinels, null state & null names
		AtnBuilder lab = AtnBuilder.lexer(2);
		TokensStartState lts = lab.mode("DEFAULT_MODE");
		RuleStartState lr0 = lab.lexerRule(0, 1);
		call(lts, lr0, 0, lts);
		set(lr0, lr0.stopState, 'a', 'b');
		lab.lexerActions(
			LexerSkipAction.INSTANCE, LexerMoreAction.INSTANCE, LexerPopModeAction.INSTANCE,
			new LexerTypeAction(1), new LexerChannelAction(1), new LexerModeAction(0),
			new LexerPushModeAction(0), new LexerCustomAction(0, 0));
		assertEquals(8, roundTrip(lab.buildRaw(), opts(true, true, false), "AB").lexerActions.length);

		ATN lexSentinels = buildLexerMatchA();
		lexSentinels.states.add(null);
		lexSentinels.lexerActions = new LexerAction[] {
			new LexerTypeAction(-1), new LexerChannelAction(-1),
			new LexerModeAction(-1), new LexerPushModeAction(-1)
		};
		assertTrue(ATNSerializer.getSerialized(lexSentinels, lexRules) != null
			&& ATNSerializer.getDecoded(lexSentinels, null, null) != null
			&& ATNSerializer.getDecoded(lexSentinels, Collections.<String>emptyList(), Collections.<String>emptyList()) != null);

		// Parser decode: null state, PlusBlock, nonGreedy, sll, precedence, duplicate equal IntervalSets containing EOF
		ATN plus = buildParserAPlus();
		plus.decisionToState.get(0).nonGreedy = true;
		plus.decisionToState.get(0).sll = true;
		plus.ruleToStartState[0].isPrecedenceRule = true;
		plus.states.add(null);
		String decPlus = ATNSerializer.getDecoded(plus, Collections.singletonList("s"), Arrays.asList("EOF", "A", "B"));
		assertTrue(decPlus.contains("max type") && decPlus.contains("rule 0:"));

		AtnBuilder dupSetB = AtnBuilder.parser(4);
		RuleStartState sr0 = dupSetB.precRule(0);
		PlusBlockStartState pblk = dupSetB.add(new PlusBlockStartState(), 0);
		PlusLoopbackState pback = dupSetB.add(new PlusLoopbackState(), 0);
		BlockEndState pend = dupSetB.add(new BlockEndState(), 0);
		pblk.endState = pend;
		pend.startState = pblk;
		pblk.loopBackState = pback;
		pblk.sll = true;
		eps(sr0, pblk);
		for (int i = 0; i < 2; i++) {
			BasicState sa = dupSetB.basic(0);
			eps(pblk, sa);
			set(sa, pend, IntervalSet.of(Token.EOF, 2));
		}
		eps(pend, pback);
		eps(pback, pblk);
		eps(pback, sr0.stopState);
		dupSetB.atn.defineDecisionState(pblk);
		dupSetB.atn.defineDecisionState(pback);
		assertNotNull(ATNSerializer.getDecoded(dupSetB.buildRaw(), Collections.singletonList("r0"), Collections.singletonList("EOF")));

		ATNDeserializationOptions noVerify = opts(false, true, false);
		assertTrue(roundTrip(buildParserAPlus(), noVerify, "s").grammarType == ATNType.PARSER
			&& roundTrip(buildParserOptionalAthenB(), noVerify, "s").getNumberOfDecisions() >= 1
			&& roundTrip(buildParserWithPredicate(), noVerify, "s").grammarType == ATNType.PARSER
			&& roundTrip(buildParserContextSensitive(), noVerify, "s", "t").ruleToStartState.length == 2
			&& roundTrip(buildParserRuleCall(), opts(true, true, false), "s", "t").ruleToStartState.length == 2);

		// Left-factored caller return-edge preservation across flag, delimiter, both-lf, null & short ruleNames
		ATNDeserializationOptions rawOpts = opts(false, false, false);
		ATN lfFlag = buildParserRuleCall();
		lfFlag.ruleToStartState[0].leftFactored = true;
		for (ATN r : new ATN[] {
			roundTrip(lfFlag, rawOpts, "s", "t"),
			roundTrip(buildParserRuleCall(), rawOpts, "s" + ATNSimulator.RULE_VARIANT_DELIMITER + "lf", "t"),
			new ATNDeserializer(rawOpts).deserialize(ATNSerializer.getSerializedAsChars(lfFlag, null)),
			new ATNDeserializer(rawOpts).deserialize(ATNSerializer.getSerializedAsChars(lfFlag, Collections.<String>singletonList(null)))
		}) {
			assertTrue(r.ruleToStartState[0].leftFactored && !r.ruleToStartState[1].leftFactored
				&& r.ruleToStopState[1].getNumberOfTransitions() == 1);
		}
		ATN lfBoth = buildParserRuleCall();
		lfBoth.ruleToStartState[0].leftFactored = true;
		lfBoth.ruleToStartState[1].leftFactored = true;
		ATN rBoth = roundTrip(lfBoth, rawOpts, "s", "t");
		assertTrue(rBoth.ruleToStartState[0].leftFactored && rBoth.ruleToStartState[1].leftFactored
			&& rBoth.ruleToStopState[1].getNumberOfTransitions() == 1);
	}

	@Test
	public void serializerRejectsMalformedAtnAndOutOfRangeValues() {
		ATN removed = buildParserAorB();
		BasicState orphan = new BasicState();
		removed.addState(orphan);
		removed.states.set(orphan.stateNumber, null);
		atom(removed.ruleToStartState[0], state(orphan.stateNumber), 1);
		assertThrows(IllegalStateException.class, () -> ATNSerializer.getSerialized(removed, Collections.singletonList("s")));

		ATN noEnd = buildParserAorB();
		((BlockStartState) noEnd.decisionToState.get(0)).endState = null;
		assertThrows(RuntimeException.class, () -> ser(noEnd, "s"));

		// BC-1: > 65,535 maxTokenType & atom labels now auto-promote to ADDED_VARINT32_ENCODING and round-trip losslessly
		ATN bigLex = buildLexerWithModesAndActions();
		char[] bigChars = ATNSerializer.getSerializedAsChars(bigLex, Collections.<String>emptyList());
		ATN bigRestored = new ATNDeserializer(opts(false, false, false)).deserialize(bigChars);
		assertEquals(Character.MAX_CODE_POINT, bigRestored.maxTokenType);
		assertTrue(ATNSerializer.getDecoded(bigLex, Arrays.asList("A", "WS", "B"), Arrays.asList("EOF", "A", "B")).contains("max type " + Character.MAX_CODE_POINT));

		AtnBuilder ob = AtnBuilder.parser(2);
		RuleStartState or0 = ob.rule(0);
		atom(or0, or0.stopState, 70000);
		ATN restored70k = new ATNDeserializer(opts(false, false, false))
			.deserialize(ATNSerializer.getSerializedAsChars(ob.buildRaw(), Collections.<String>emptyList()));
		assertEquals(70000, ((AtomTransition) restored70k.ruleToStartState[0].transition(0)).label);

		// Truly invalid negative values still throw UnsupportedOperationException
		AtnBuilder negMax = AtnBuilder.parser(-1);
		negMax.rule(0);
		assertThrows(UnsupportedOperationException.class, () -> ATNSerializer.getSerializedAsChars(negMax.buildRaw(), Collections.<String>emptyList()));
		AtnBuilder negAtom = AtnBuilder.parser(2);
		RuleStartState nar0 = negAtom.rule(0);
		atom(nar0, nar0.stopState, -2);
		assertThrows(UnsupportedOperationException.class, () -> ATNSerializer.getSerializedAsChars(negAtom.buildRaw(), Collections.<String>emptyList()));

		ATN badAction = buildLexerMatchA();
		badAction.lexerActions = new LexerAction[] {
			new LexerAction() {
				@Override public LexerActionType getActionType() { return null; }
				@Override public boolean isPositionDependent() { return false; }
				@Override public void execute(Lexer lexer) { }
			}
		};
		assertThrows(RuntimeException.class, () -> ATNSerializer.getSerialized(badAction, Collections.singletonList("A")));
	}

	@Test
	public void optimizerRuleBypassTransitions() {
		ATNDeserializationOptions bypassOpts = opts(false, false, true);
		ATN aorb = buildParserAorB();
		ATN star = buildParserAStar();
		assertTrue(roundTrip(aorb, bypassOpts, "s").ruleToTokenType[0] > aorb.maxTokenType
			&& roundTrip(star, bypassOpts, "s").ruleToTokenType[0] > star.maxTokenType);

		// Precedence star rule with INVALID_TYPE (null) state slot + fake/real StarLoopEntry bypass
		AtnBuilder bpB = AtnBuilder.parser(3);
		RuleStartState bpS = bpB.precRule(0);
		StarLoopEntryState bpLoop = bpB.starLoop(0);
		StarBlockStartState bpBody = (StarBlockStartState) bpLoop.transition(0).target;
		bpB.atn.defineDecisionState(bpBody);
		atom(bpS, bpLoop, 1);
		branchAtom(bpB, bpBody, bpBody.endState, 2);
		eps(bpLoop.transition(1).target, bpS.stopState);
		ATN bpAtn = bpB.buildRaw();
		bpAtn.addState(null);
		assertNotNull(roundTrip(bpAtn, bypassOpts, "e"));

		AtnBuilder pb = AtnBuilder.parser(4);
		pb.atn.addState(null);
		RuleStartState pr0 = pb.precRule(0);
		StarLoopEntryState sleFake = pb.add(new StarLoopEntryState(), 0);
		LoopEndState leFake = pb.add(new LoopEndState(), 0);
		StarLoopEntryState sleReal = pb.starLoop(0);
		RuleStartState r1 = pb.rule(1);
		atom(pr0, sleReal, 1);
		eps(sleFake, leFake);
		eps(leFake, pb.basic(0));
		eps(sleReal.transition(1).target, pr0.stopState);
		atom(r1, r1.stopState, 2);
		ATN bypassAtn = pb.buildRaw();
		ATNDeserializationOptimizer.generateRuleBypassTransitions(bypassAtn);

		ATN noLoopPrec = buildParserAorB();
		noLoopPrec.ruleToStartState[0].isPrecedenceRule = true;
		assertTrue(bypassAtn.states.size() > 12
			&& assertThrows(UnsupportedOperationException.class, () -> roundTrip(noLoopPrec, bypassOpts, "e")) != null);

		AtnBuilder badB = AtnBuilder.parser(2);
		badB.atn.addState(null);
		RuleStartState bpr0 = badB.precRule(0);
		StarLoopEntryState badSle1 = badB.add(new StarLoopEntryState(), 0);
		StarLoopEntryState badSle2 = badB.add(new StarLoopEntryState(), 0);
		LoopEndState badLe = badB.add(new LoopEndState(), 0);
		RuleStartState other = badB.rule(1);
		eps(badSle1, badB.basic(0));
		eps(badSle2, badLe);
		branchAtom(badB, badLe, bpr0.stopState, 1);
		atom(other, other.stopState, 1);
		ATN badPrecAtn = badB.build();
		assertThrows(UnsupportedOperationException.class, () -> ATNDeserializationOptimizer.generateRuleBypassTransitions(badPrecAtn));
		assertThrows(RuntimeException.class, () -> roundTrip(badPrecAtn, bypassOpts, "e", "other"));
	}

	@Test
	public void optimizerInlinesSetsCollapsesEpsilonsAndFoldsSets() {
		ATNDeserializationOptions optOpts = opts(false, true, false);

		// 1. inlineSetRules: mixed calls, range/set/wildcard/notSet, leftFactored, direct edge cases
		assertEquals(7, roundTrip(buildInlineAndTailCallAtn(), optOpts, "s", "u", "v", "t", "w", "n", "r").ruleToStartState.length);
		for (int kind = 1; kind <= 4; kind++) {
			AtnBuilder b = AtnBuilder.parser(5);
			RuleStartState s = b.rule(0);
			BasicState sMid = b.basic(0);
			call(s, addSingleMatchRule(b, 1, kind, true), 0, sMid);
			eps(sMid, s.stopState);
			assertNotNull(roundTrip(b.build(), optOpts, "s", "t"));
		}
		ATN lfCall = buildParserRuleCall();
		lfCall.ruleToStartState[0].leftFactored = true;
		assertNotNull(roundTrip(lfCall, optOpts, "s", "t"));

		AtnBuilder ib = AtnBuilder.parser(10);
		RuleStartState cs = ib.rule(0);
		BasicState cMulti = ib.basic(0);
		eps(cs, cMulti);
		action(cMulti, cs.stopState, 0, 0, false);
		for (int idx = 0; idx < 3; idx++) {
			BasicState after = ib.basic(0);
			call(cMulti, addSingleMatchRule(ib, idx + 1, idx == 0 ? 3 : idx, true), 0, after);
			eps(after, cs.stopState);
		}
		assertEquals(2, invokeOpt("inlineSetRules", ib.buildRaw()));

		AtnBuilder eb = AtnBuilder.parser(4);
		eb.atn.addState(null);
		RuleStartState ir0 = eb.rule(0);
		BasicState ipPost = eb.basic(0);
		RuleStartState ir1 = eb.rule(1);
		eb.basic(-1);
		action(ir0, ipPost, 0, 0, false);
		eps(ipPost, ir0.stopState);
		eps(ir1, ir1);
		assertEquals(0, invokeOpt("inlineSetRules", eb.buildRaw()));

		// 2. combineChainedEpsilons: chained variants, diamond dedup, direct edge branches, >64 passes & >1024 fan-out
		assertNotNull(roundTrip(buildChainedEpsilonVariants(), optOpts, "s", "callee").ruleToStopState[0]);
		AtnBuilder diamB = AtnBuilder.parser(2);
		BasicBlockStartState dblk = altBlock(diamB, diamB.rule(0));
		BasicState db1 = diamB.basic(0);
		BasicState db2 = diamB.basic(0);
		BasicState dJoin = diamB.basic(0);
		eps(dblk, db1);
		eps(dblk, db2);
		eps(db1, dJoin);
		eps(db2, dJoin);
		atom(dJoin, dblk.endState, 1);
		assertNotNull(roundTrip(diamB.buildRaw(), opts(true, true, false), "r0").getStaticSummary());

		AtnBuilder cb = AtnBuilder.parser(2);
		cb.atn.addState(null);
		BasicState ce1 = cb.basic(0);
		BasicState ce2 = cb.basic(0);
		BasicState ce3 = cb.basic(0);
		BasicState ce4 = cb.basic(0);
		BasicState ceGood = cb.basic(0);
		cb.basic(0).stateNumber = -1;
		eps(ce1, ceGood);
		eps(ce1, ce2);
		eps(ce1, ce2);
		eps(ce1, ce3);
		eps(ce1, ce3);
		ce1.addTransition(new EpsilonTransition(ce4, 0));
		eps(ceGood, ce4);
		eps(ce2, ce1);
		eps(ce2, ce3);
		ce3.addTransition(new EpsilonTransition(ce4, 0));
		eps(cb.atn.states.get(cb.atn.states.size() - 1), ce2);
		assertTrue(invokeOpt("combineChainedEpsilons", cb.atn) >= 1);

		AtnBuilder cycB = AtnBuilder.parser(3);
		RuleStartState eoS = cycB.rule(0);
		BasicState eoA = cycB.basic(0);
		BasicState eoB = cycB.basic(0);
		BasicState eoLeaf = cycB.basic(0);
		eps(eoS, eoA);
		eoA.addTransition(new EpsilonTransition(eoLeaf, 0));
		eps(eoA, eoLeaf);
		eps(eoA, eoLeaf);
		eps(eoA, eoB);
		eps(eoB, eoA);
		eps(eoB, eoLeaf);
		atom(eoLeaf, eoS.stopState, 1);
		assertThrows(IllegalStateException.class, () -> roundTrip(cycB.buildRaw(), optOpts, "r"));

		AtnBuilder foB = AtnBuilder.parser(3);
		RuleStartState foS = foB.rule(0);
		BasicState foHub = foB.basic(0);
		BasicState foInter = foB.basic(0);
		for (int i = 0; i < 1030; i++) {
			branchAtom(foB, foInter, foS.stopState, 1);
		}
		eps(foS, foHub);
		eps(foHub, foInter);
		assertThrows(IllegalStateException.class, () -> roundTrip(foB.buildRaw(), optOpts, "r"));

		AtnBuilder dcB = AtnBuilder.parser(3);
		RuleStartState dcS = dcB.rule(0);
		BasicState[] hops = epsChain(dcB, 0, 73);
		eps(dcS, hops[0]);
		atom(hops[72], dcS.stopState, 1);
		assertNotNull(roundTrip(dcB.buildRaw(), optOpts, "r"));

		// 3. optimizeSets: collapsible atoms, contiguous range, disjoint ranges, NotSet skipped
		assertTrue(roundTrip(buildCollapsibleAtomDecision(), optOpts, "s").getNumberOfDecisions() >= 1);
		assertNotNull(roundTrip(buildAtomDecision(1, 2, 4), optOpts, "s"));
		assertNotNull(roundTrip(buildAtomDecision(10, 11, 12), optOpts, "s"));

		AtnBuilder rb = AtnBuilder.parser('z');
		BasicBlockStartState rblk = altBlock(rb, rb.rule(0));
		BasicState rx = rb.basic(0);
		BasicState ry = rb.basic(0);
		eps(rblk, rx);
		range(rx, rblk.endState, 'a', 'c');
		eps(rblk, ry);
		range(ry, rblk.endState, 'x', 'z');
		assertNotNull(roundTrip(rb.build(), optOpts, "s"));

		AtnBuilder nsB = AtnBuilder.parser(5);
		BasicBlockStartState nsBlk = altBlock(nsB, nsB.rule(0));
		branchAtom(nsB, nsBlk, nsBlk.endState, 1);
		BasicState nsY = nsB.basic(0);
		eps(nsBlk, nsY);
		notSet(nsY, nsBlk.endState, IntervalSet.of(2));
		assertNotNull(roundTrip(nsB.build(), optOpts, "s"));

		AtnBuilder nsDirect = AtnBuilder.parser(4);
		BasicBlockStartState nsDec = nsDirect.block(0);
		for (int tok = 1; tok <= 2; tok++) {
			BasicState ns = nsDirect.basic(0);
			eps(nsDec, ns);
			notSet(ns, nsDec.endState, IntervalSet.of(tok));
		}
		assertEquals(0, ((Integer) ReflectTestSupport.invokeStatic(
			ATNDeserializationOptimizer.class, "optimizeSets",
			new Class<?>[] { ATN.class, boolean.class }, nsDirect.atn, false)).intValue());
	}

	@Test
	public void optimizerIdentifyTailCallsAndScratchDfs() throws Exception {
		ATN rc = buildParserRuleCall();
		ATNState rStart = rc.ruleToStartState[0];
		for (int i = 0; i < rStart.getNumberOfTransitions(); i++) {
			rStart.addOptimizedTransition(rStart.transition(i));
		}
		assertNotNull(roundTrip(rc, opts(false, true, false), "s", "t"));

		// Raw 2-hop DFS & raw 1-hop + optimized 2-hop DFS both allocate TailCallScratch
		for (boolean optOnly : new boolean[] { false, true }) {
			AtnBuilder tb = AtnBuilder.parser(2);
			RuleStartState tr = tb.rule(0);
			BasicState tCall = tb.basic(0);
			BasicState tFollow = tb.basic(0);
			BasicState tM1 = tb.basic(0);
			BasicState tM2 = tb.basic(0);
			eps(tr, tCall);
			RuleTransition rt = call(tCall, tr, 0, tFollow);
			if (optOnly) {
				eps(tFollow, tr.stopState);
				tFollow.addOptimizedTransition(new EpsilonTransition(tM1));
				tFollow.addOptimizedTransition(new EpsilonTransition(tM2));
			}
			else {
				eps(tFollow, tM1);
				eps(tFollow, tM2);
			}
			eps(tM1, tr.stopState);
			eps(tM2, tr.stopState);
			ATNDeserializationOptimizer.identifyTailCalls(tb.buildRaw());
			assertTrue(rt.tailCall && rt.optimizedTailCall);
		}

		// TailCallScratch stamp wrap (-1->1), markVisited growth, DFS 20-way fan-out & non-epsilon, testTailCallFast 0
		Class<?> tcCls = Class.forName("org.antlr.v4.runtime.atn.ATNDeserializationOptimizer$TailCallScratch");
		Object scratch = ReflectTestSupport.newInstance(tcCls, new Class<?>[] { int.class }, 4);
		ReflectTestSupport.setField(scratch, "stamp", -1);
		assertEquals(1, ((Integer) ReflectTestSupport.invoke(scratch, "nextStamp", new Class<?>[0])).intValue());
		Class<?>[] mvSig = new Class<?>[] { int.class, int.class };
		assertTrue((Boolean) ReflectTestSupport.invoke(scratch, "markVisited", mvSig, 50, 1)
			&& !(Boolean) ReflectTestSupport.invoke(scratch, "markVisited", mvSig, 50, 1));

		BasicState fanOut = state(0);
		RuleStopState stopOk = new RuleStopState();
		stopOk.stateNumber = 1;
		for (int i = 0; i < 20; i++) {
			BasicState leaf = state(2 + i);
			eps(leaf, stopOk);
			eps(fanOut, leaf);
		}
		Class<?>[] dfsSig = new Class<?>[] { ATNState.class, boolean.class, tcCls };
		assertTrue((Boolean) ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "testTailCallDfs", dfsSig, fanOut, false, scratch));
		BasicState nonEps = state(30);
		atom(nonEps, stopOk, 1);
		assertFalse((Boolean) ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "testTailCallDfs", dfsSig, nonEps, false, scratch));

		BasicState f1 = new BasicState();
		eps(f1, nonEps);
		assertEquals(0, ((Integer) ReflectTestSupport.invokeStatic(
			ATNDeserializationOptimizer.class, "testTailCallFast",
			new Class<?>[] { RuleTransition.class, boolean.class }, new RuleTransition(new RuleStartState(), 0, 0, f1), false)).intValue());
	}

	@Test
	public void lexerAndParserInterpretersAndDefaultErrorStrategy() {
		CommonTokenStream synthEof = new CommonTokenStream(new ListTokenSource(Collections.singletonList(new CommonToken(1, "a"))));
		assertTrue(synthEof.LA(1) == 1 && synthEof.LA(2) == Token.EOF);
		streamOf(1).seek(0);

		ATN lexA = buildLexerMatchA();
		LexerInterpreter li = createLexer(lexA, "a");
		Token tok = li.nextToken();
		assertTrue(tok.getType() == 1 && "a".equals(tok.getText()) && li.nextToken().getType() == Token.EOF);
		createLexer(buildLexerMatchA(), "x").nextToken();
		assertEquals(1, createLexer(buildLexerMatchLetterRange(), "m").nextToken().getType());

		LexerATNSimulator sim = new LexerATNSimulator(lexA);
		assertEquals(1, sim.match(CharStreams.fromString("a"), 0));
		sim.reset();
		sim.clearDFA();
		LexerATNSimulator sim2 = new LexerATNSimulator(li, lexA);
		sim2.copyState(li.getInterpreter());
		sim2.setLine(2);
		sim2.setCharPositionInLine(3);
		assertTrue(sim2.getLine() == 2 && sim2.getCharPositionInLine() == 3);

		ParserInterpreter pAB = createParser(buildParserAB(), 1, 2);
		assertTrue(pAB.parse(0).getRuleIndex() == 0 && "TestParser".equals(pAB.getGrammarFileName())
			&& pAB.getRuleNames() != null && pAB.getVocabulary() != null && pAB.getRootContext() != null
			&& pAB.getATN() == new ParserInterpreter(pAB).getATN());

		ATN aorb = buildParserAorB();
		new ParserATNSimulator(aorb).reset();
		ParserInterpreter pA = createParser(aorb, 1);
		assertNotNull(pA.parse(0));
		pA.reset();
		assertNotNull(pA.parse(0));
		pA.getInterpreter().clearDFA();
		pA.getInterpreter().reset();
		assertNotNull(createParser(aorb, 2).parse(0));

		// ParserInterpreter precedence & NoViableAlt recovery
		AtnBuilder precB = AtnBuilder.parser(2);
		RuleStartState ps = precB.rule(0);
		BasicState pmid = precB.basic(0);
		precPred(ps, pmid, 99);
		atom(pmid, ps.stopState, 1);
		ParserInterpreter pPrec = createParser(precB.build(), 1);
		pPrec.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void recover(Parser recognizer, RecognitionException e) { }
		});
		assertNotNull(pPrec.parse(0));

		ParserInterpreter pMis = createParser(buildParserAB(), 9);
		pMis.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void recover(Parser recognizer, RecognitionException e) { }
			@Override public Token recoverInline(Parser recognizer) { return recognizer.getCurrentToken(); }
		});
		assertNotNull(pMis.parse(0));

		// DefaultErrorStrategy: PlusLoopbackState without epsilon, recover failsafe at EOF, reportNoViable null stream
		AtnBuilder lb = AtnBuilder.parser(3);
		RuleStartState lr = lb.rule(0);
		PlusLoopbackState loop = lb.add(new PlusLoopbackState(), 0);
		eps(lr, loop);
		atom(loop, lr.stopState, 1);
		lb.atn.defineDecisionState(loop);
		ParserInterpreter pLoop = createParser(lb.build(), 2);
		pLoop.setState(loop.stateNumber);
		pLoop.setContext(new ParserRuleContext());
		new DefaultErrorStrategy().sync(pLoop);

		ParserInterpreter pEof = createParser(aorb);
		pEof.setState(aorb.decisionToState.get(0).stateNumber);
		pEof.setContext(new ParserRuleContext());
		DefaultErrorStrategy strat = new DefaultErrorStrategy();
		RecognitionException ex = new InputMismatchException(pEof);
		strat.recover(pEof, ex);
		strat.recover(pEof, ex);
		NoViableAltException nvae = new NoViableAltException(pEof) {
			@Override public Token getStartToken() { return new CommonToken(Token.EOF, "<EOF>"); }
		};
		Object prevInput = ReflectTestSupport.getField(pEof, "_input");
		ReflectTestSupport.setField(pEof, "_input", null);
		try {
			strat.reportError(pEof, nvae);
		}
		finally {
			ReflectTestSupport.setField(pEof, "_input", prevInput);
		}
	}

	private static RuleStartState addSingleMatchRule(AtnBuilder b, int ruleIndex, int kind, boolean withPreStop) {
		RuleStartState start = b.rule(ruleIndex);
		ATNState target = withPreStop ? b.basic(ruleIndex) : start.stopState;
		if (withPreStop) {
			eps(target, start.stopState);
		}
		switch (kind) {
			case 1:
				range(start, target, 2, 5);
				break;
			case 2:
				set(start, target, IntervalSet.of(6, 8));
				break;
			case 3:
				wild(start, target);
				break;
			case 4:
				notSet(start, target, IntervalSet.of(1));
				break;
			default:
				atom(start, target, 3 + ruleIndex);
				break;
		}
		return start;
	}

	private static ATN buildInlineAndTailCallAtn() {
		AtnBuilder b = AtnBuilder.parser(8);
		RuleStartState s = b.rule(0);
		RuleStartState u = addSingleMatchRule(b, 1, 0, true);
		RuleStartState v = addSingleMatchRule(b, 2, 0, false);
		RuleStartState t = b.rule(3);
		BasicState tPre = b.basic(3);
		call(t, u, 0, tPre);
		eps(tPre, t.stopState);
		addSingleMatchRule(b, 4, 3, true);
		addSingleMatchRule(b, 5, 4, true);
		BlockEndState vFollow = b.add(new BlockEndState(), 0);
		eps(vFollow, vFollow);
		BasicState atomTarget = b.basic(0);
		eps(atomTarget, s.stopState);
		call(s, u, 0, s.stopState);
		atom(s, atomTarget, 1);
		call(s, v, 0, vFollow);
		RuleStartState r = b.rule(6);
		BasicState[] rc = epsChain(b, 6, 2);
		call(r, t, 0, r.stopState);
		eps(r, rc[0]);
		eps(rc[1], r.stopState);
		return b.build();
	}

	private static ATN buildChainedEpsilonVariants() {
		AtnBuilder b = AtnBuilder.parser(4);
		RuleStartState s = b.rule(0);
		RuleStartState callee = b.rule(1);
		BasicState branch = b.basic(0);
		BasicState[] ch = epsChain(b, 0, 2);
		BasicState ruleCar = b.basic(0);
		eps(s, branch);
		branchAtom(b, branch, s.stopState, 1);
		eps(branch, ch[0]);
		eps(ch[1], s.stopState);
		branchAtom(b, branch, s.stopState, 2);
		eps(branch, ruleCar);
		call(ruleCar, callee, 0, s.stopState);
		atom(callee, callee.stopState, 3);
		return b.build();
	}

	private static ATN buildCollapsibleAtomDecision() {
		AtnBuilder b = AtnBuilder.parser(6);
		BasicBlockStartState blk = altBlock(b, b.rule(0));
		atom(branchAtom(b, blk, blk.endState, 1), blk.endState, 2);
		BasicState[] chain = epsChain(b, 0, 2);
		eps(blk, chain[0]);
		atom(chain[1], blk.endState, 5);
		branchAtom(b, blk, blk.endState, 5);
		return b.build();
	}

	private static ATN buildAtomDecision(int... tokens) {
		int maxTok = 1;
		for (int t : tokens) {
			maxTok = Math.max(maxTok, t);
		}
		AtnBuilder b = AtnBuilder.parser(maxTok);
		BasicBlockStartState blk = altBlock(b, b.rule(0));
		for (int t : tokens) {
			branchAtom(b, blk, blk.endState, t);
		}
		return b.build();
	}

	@Test
	public void optimizerGrowStackOverflowLoopbackEdgeGuardsAndSerializerFormatBranches() throws Exception {
		// 1. ATNDeserializationOptimizer.growTailCallStack L866-867 (sp >= nextCap throws IAE without 2GB alloc!)
		ATNDeserializationOptimizer.TailCallScratch scratch = new ATNDeserializationOptimizer.TailCallScratch(4);
		try {
			ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "growTailCallStack",
				new Class<?>[] { ATNDeserializationOptimizer.TailCallScratch.class, int.class }, scratch, 100);
			org.junit.Assert.fail("expected IllegalArgumentException");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("exceeds limit"));
		}

		// 2. ATNDeserializationOptimizer.resolveDeferredStateLinks (L44), wireRuleStopStates (L67),
		//    wireRuleTransitionReturn (L109), registerPrecedenceLoopEntry (L225),
		//    findMaxPrecedenceLoopbackState / buildPrecedenceLoopbackStates (L244, L260, L263),
		//    addDeduplicatedTransition (L542)
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = 0;
		rs.isPrecedenceRule = true;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = 0;
		PlusLoopbackState plb = new PlusLoopbackState();
		plb.ruleIndex = 0;
		StarLoopbackState slb = new StarLoopbackState();
		slb.ruleIndex = 0;
		LoopEndState le = new LoopEndState();
		le.ruleIndex = 0;
		BasicState b0 = new BasicState();
		b0.ruleIndex = 0;
		for (ATNState st : new ATNState[] { rs, stop, plb, slb, le, b0 }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { rs };
		atn.ruleToStopState = new RuleStopState[] { stop };
		// resolveDeferredStateLinks with PlusLoopbackState, StarLoopbackState, null, and invalid state (L44)
		ATNDeserializationOptimizer.resolveDeferredStateLinks(atn,
			java.util.Arrays.asList(org.antlr.v4.runtime.misc.Tuple.create(le, plb.stateNumber),
				org.antlr.v4.runtime.misc.Tuple.create(le, slb.stateNumber)),
			java.util.Collections.<org.antlr.v4.runtime.misc.Tuple2<BlockStartState, Integer>>emptyList());

		// wireRuleStopStates with ruleIndex >= nrules (L67)
		RuleStopState hiStop = new RuleStopState(); hiStop.ruleIndex = 99;
		ATN badStopAtn = new ATN(ATNType.PARSER, 4);
		badStopAtn.addState(hiStop);
		badStopAtn.ruleToStartState = new RuleStartState[1];
		try {
			ATNDeserializationOptimizer.wireRuleStopStates(badStopAtn);
			org.junit.Assert.fail("expected IAE");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid rule index"));
		}

		// wireRuleTransitionReturn with targetRuleIndex < 0 and >= length (L109)
		ATN badRetAtn = new ATN(ATNType.PARSER, 4);
		badRetAtn.ruleToStartState = new RuleStartState[] { rs };
		BasicState badCaller = new BasicState();
		RuleStartState negTarget = new RuleStartState(); negTarget.ruleIndex = -1;
		badCaller.addTransition(new RuleTransition(negTarget, 0, 0, stop));
		badRetAtn.addState(badCaller);
		try {
			ATNDeserializationOptimizer.wirePostEdgeGraph(badRetAtn);
			org.junit.Assert.fail("expected IAE");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid target rule index"));
		}
		negTarget.ruleIndex = 99;
		try {
			ATNDeserializationOptimizer.wirePostEdgeGraph(badRetAtn);
			org.junit.Assert.fail("expected IAE");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid target rule index"));
		}

		// registerPrecedenceLoopEntry with LoopEndState having 0 transitions (L225)
		StarLoopEntryState sle = new StarLoopEntryState(); sle.ruleIndex = 0;
		sle.addTransition(new EpsilonTransition(le)); // le has 0 transitions!
		atn.addState(sle);
		ATNDeserializationOptimizer.markPrecedenceDecisions(atn);
		assertFalse(sle.precedenceRuleDecision);

		// buildPrecedenceLoopbackStates with sn <= maxState (L244), outermostPrecedenceReturn >= 0 (L260), sn < 0 (L263)
		RuleStopState lbStop = new RuleStopState(); lbStop.ruleIndex = 0;
		BasicState st10 = new BasicState(); st10.stateNumber = 10;
		BasicState st5 = new BasicState(); st5.stateNumber = 5;
		BasicState stNeg = new BasicState(); stNeg.stateNumber = -1;
		lbStop.addTransition(new EpsilonTransition(st10, -1));
		lbStop.addTransition(new EpsilonTransition(st5, -1)); // sn <= maxState (L244)
		lbStop.addTransition(new EpsilonTransition(st10, 0)); // outermostPrecedenceReturn != -1 (L260)
		lbStop.addTransition(new EpsilonTransition(stNeg, -1)); // sn < 0 (L263)
		int maxSn = (Integer) ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class,
			"findMaxPrecedenceLoopbackState", new Class<?>[] { RuleStopState.class }, lbStop);
		assertEquals(10, maxSn);
		java.util.BitSet lbs = (java.util.BitSet) ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class,
			"buildPrecedenceLoopbackStates", new Class<?>[] { RuleStopState.class, int.class }, lbStop, maxSn);
		assertTrue(lbs.get(10) && lbs.get(5));

		// addDeduplicatedTransition with outermostPrecedenceReturn >= 0 and target == null (L542)
		java.util.List<Transition> dest = new java.util.ArrayList<Transition>();
		java.util.BitSet seen = new java.util.BitSet();
		Class<?>[] adtSig = new Class<?>[] { java.util.List.class, Transition.class, java.util.BitSet.class };
		ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "addDeduplicatedTransition",
			adtSig, dest, new EpsilonTransition(st10, 0), seen);
		EpsilonTransition nullTgt = new EpsilonTransition(st10, -1);
		ReflectTestSupport.setField(nullTgt, "target", null);
		ReflectTestSupport.invokeStatic(ATNDeserializationOptimizer.class, "addDeduplicatedTransition",
			adtSig, dest, nullTgt, seen);
		assertEquals(2, dest.size());

		// 3. ATNSerializer branches: ruleNames null / oob (L314), needsEarlyVarint32Promotion all 6 sub-terms (L398),
		//    stateSerializationName / transitionSerializationName oob (L767, L774), appendSets bad intervals (L828),
		//    getTokenName lexer negative / > 0xFFFF / parser tokenNames oob (L847, L878)
		ATN lexSer = ATNTestHelpers.AtnBuilder.lexer(256).build();
		lexSer.ruleToTokenType = new int[0];
		ATNSerializer ser = new ATNSerializer(lexSer, java.util.Collections.<String>emptyList());
		assertNotNull(ATNSerializer.getDecoded(lexSer, java.util.Collections.<String>emptyList(), java.util.Collections.<String>emptyList()));
		Class<?>[] promSig = new Class<?>[] { int.class, int.class, int.class, int.class };
		assertFalse((Boolean) ReflectTestSupport.invoke(ser, "needsEarlyVarint32Promotion", promSig, 10, 1, 1, 1));
		assertTrue((Boolean) ReflectTestSupport.invoke(ser, "needsEarlyVarint32Promotion", promSig, 0x10000, 1, 1, 1));
		assertTrue((Boolean) ReflectTestSupport.invoke(ser, "needsEarlyVarint32Promotion", promSig, 10, 0x10000, 1, 1));
		assertTrue((Boolean) ReflectTestSupport.invoke(ser, "needsEarlyVarint32Promotion", promSig, 10, 1, 0x10000, 1));
		assertTrue((Boolean) ReflectTestSupport.invoke(ser, "needsEarlyVarint32Promotion", promSig, 10, 1, 1, 0x10000));
		lexSer.lexerActions = new LexerAction[0x10000];
		assertTrue((Boolean) ReflectTestSupport.invoke(ser, "needsEarlyVarint32Promotion", promSig, 10, 1, 1, 1));
		lexSer.lexerActions = null;

		for (int bad : new int[] { -1, 999 }) {
			try { ATNSerializer.stateSerializationName(bad); org.junit.Assert.fail(); }
			catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("Invalid ATN state type")); }
			try { ATNSerializer.transitionSerializationName(bad); org.junit.Assert.fail(); }
			catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("Invalid ATN transition type")); }
		}
		assertEquals("-2", ser.getTokenName(-2)); // LEXER t < 0 (L847)
		assertEquals("65536", ser.getTokenName(0x10000)); // LEXER t > Character.MAX_VALUE (L847)
		ATN parserSerAtn = ATNTestHelpers.buildParserAorB();
		ATNSerializer pSer = new ATNSerializer(parserSerAtn, java.util.Collections.singletonList("R0"));
		assertEquals("-2", pSer.getTokenName(-2)); // tokenNames != null && t < 0 (L878)
		assertEquals("99", pSer.getTokenName(99)); // tokenNames != null && t >= size (L878)
		// serialize with ruleNames having fewer entries than ruleIndex (L314)
		RuleStartState r0Ser = parserSerAtn.ruleToStartState[0];
		int savedRidx = r0Ser.ruleIndex;
		r0Ser.ruleIndex = -1;
		assertNotNull(new ATNSerializer(parserSerAtn, java.util.Collections.singletonList("R0")).serialize());
		r0Ser.ruleIndex = 99;
		assertNotNull(new ATNSerializer(parserSerAtn, java.util.Collections.singletonList("R0")).serialize());
		r0Ser.ruleIndex = savedRidx;

		// appendSets invalid interval: a < Token.EOF (-2) and b < a (5..3) (L828)
		Class<?>[] asSig = new Class<?>[] {
			StringBuilder.class, char[].class, int.class, int.class, int.class, ATNDeserializer.UnicodeDeserializer.class
		};
		ATNDeserializer.UnicodeDeserializer smpDes = ATNDeserializer.getUnicodeDeserializer(ATNDeserializer.UnicodeDeserializingMode.UNICODE_SMP);
		char[] badNegA = new char[] { 1, 0, (char) 0xFFFE, (char) 0xFFFF, 1, 0 }; // a = -2 < EOF
		try {
			ReflectTestSupport.invoke(pSer, "appendSets", asSig, new StringBuilder(), badNegA, 0, 1, 0, smpDes);
			org.junit.Assert.fail();
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid ATN set interval"));
		}
		char[] badRev = new char[] { 1, 0, 5, 0, 3, 0 }; // a = 5, b = 3 < a
		try {
			ReflectTestSupport.invoke(pSer, "appendSets", asSig, new StringBuilder(), badRev, 0, 1, 0, smpDes);
			org.junit.Assert.fail();
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("Invalid ATN set interval"));
		}
	}
}
