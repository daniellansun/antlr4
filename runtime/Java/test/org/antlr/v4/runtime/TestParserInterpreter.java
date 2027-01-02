/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.runtime.ParserTestSupport.addState;
import static org.antlr.v4.runtime.ParserTestSupport.buildChoiceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildSequenceAtn;
import static org.antlr.v4.runtime.ParserTestSupport.buildStarPairAtn;
import static org.antlr.v4.runtime.ParserTestSupport.streamOfTypes;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link ParserInterpreter}: basic rule parsing,
 * precedence/left-recursion fast-parent stack growth &amp; trimming,
 * subclass hook overrides, high-rule (&gt;= 64) active-spine cycle detection,
 * {@code parseAndEvaluate}, decision overrides, and set/recovery edge cases.
 */
public class TestParserInterpreter {

	private static final Vocabulary VOCAB5 = new VocabularyImpl(
		new String[] { null, "'a'", "'b'", "'c'", "'+'", "'^'" },
		new String[] { null, "A", "B", "C", "PLUS", "POW" });

	private static class EmptyInterpSubA extends ParserInterpreter {
		EmptyInterpSubA(String g, Vocabulary v, List<String> rules, ATN atn, TokenStream in) {
			super(g, v, rules, atn, in);
		}
	}

	private static class EmptyInterpSubB extends EmptyInterpSubA {
		EmptyInterpSubB(String g, Vocabulary v, List<String> rules, ATN atn, TokenStream in) {
			super(g, v, rules, atn, in);
		}
	}

	@Test
	@SuppressWarnings("deprecation")
	public void coreParsingHookOverridesPrecedenceAndFastParentTrimming() {
		// 1. Minimal parse, metadata, copy ctor, single-transition decision, precedence failure, unknown transition
		ATN seq1 = buildSequenceAtn(2, 1);
		ParserInterpreter minPi = new ParserInterpreter("P.g4", VOCAB5, Collections.singletonList("r"), seq1, streamOfTypes(1));
		assertEquals("P.g4", minPi.getGrammarFileName());
		assertEquals("r", minPi.getRuleNames()[0]);
		assertEquals("A", minPi.getVocabulary().getSymbolicName(1));
		assertNotNull(minPi.getTokenNames());
		assertTrue(minPi.getErrorHandler() instanceof DefaultErrorStrategy);
		ParserInterpreter copyPi = new ParserInterpreter(minPi);
		assertEquals(minPi.getATN(), copyPi.getATN());
		ParserRuleContext minTree = minPi.parse(0);
		assertEquals("a", minTree.getText());
		assertNotNull(minPi.getRootContext());

		ATN singleDecAtn = buildChoiceAtn(2, 1);
		assertNotNull(new ParserInterpreter("SD.g4", VOCAB5, Collections.singletonList("s"), singleDecAtn, streamOfTypes(1)).parse(0));

		BasicState src = addState(seq1, new BasicState(), 0), dst = addState(seq1, new BasicState(), 0);
		src.addTransition(new PrecedencePredicateTransition(dst, 0));
		minPi.setState(src.stateNumber);
		minPi._precedenceStack.push(10);
		try {
			minPi.visitState(src);
			fail();
		}
		catch (FailedPredicateException ex) {
			assertTrue(ex.getMessage().contains("precpred"));
		}

		BasicState bogusSrc = new BasicState();
		bogusSrc.addTransition(new Transition(dst) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean matches(int s, int min, int max) { return false; }
		});
		try {
			minPi.visitState(bogusSrc);
			fail();
		}
		catch (UnsupportedOperationException ex) {
			assertTrue(ex.getMessage().contains("Unrecognized"));
		}

		ATN unkAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState us = addState(unkAtn, new RuleStartState(), 0);
		RuleStopState ue = addState(unkAtn, new RuleStopState(), 0);
		us.stopState = ue;
		unkAtn.ruleToStartState = new RuleStartState[] { us };
		unkAtn.ruleToStopState = new RuleStopState[] { ue };
		us.addTransition(new Transition(ue) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean matches(int s, int min, int max) { return false; }
		});
		unkAtn.clearDFA();
		assertThrows(UnsupportedOperationException.class,
			() -> new ParserInterpreter("U.g4", VOCAB5, Collections.singletonList("s"), unkAtn, streamOfTypes(1)).parse(0));

		ATN failPrecAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState fpS = addState(failPrecAtn, new RuleStartState(), 0);
		fpS.isPrecedenceRule = true;
		RuleStopState fpE = addState(failPrecAtn, new RuleStopState(), 0);
		fpS.stopState = fpE;
		failPrecAtn.ruleToStartState = new RuleStartState[] { fpS };
		failPrecAtn.ruleToStopState = new RuleStopState[] { fpE };
		fpS.addTransition(new PrecedencePredicateTransition(fpE, -1));
		failPrecAtn.clearDFA();
		ParserInterpreter fpPi = new ParserInterpreter("FP.g4", VOCAB5, Collections.singletonList("e"), failPrecAtn, streamOfTypes(1));
		fpPi.removeErrorListeners();
		assertNotNull(fpPi.parse(0));

		// 2. Right-associative precedence ATN: 10-level fastParentCtxs growth, EmptyInterpSubB, Bail abort, 4 hook overrides
		ATN precAtn = new ATN(ATNType.PARSER, 5);
		RuleStartState ps = addState(precAtn, new RuleStartState(), 0);
		ps.isPrecedenceRule = true;
		RuleStopState pe = addState(precAtn, new RuleStopState(), 0);
		ps.stopState = pe;
		BasicState pAfterA = addState(precAtn, new BasicState(), 0);
		StarLoopEntryState pEntry = addState(precAtn, new StarLoopEntryState(), 0);
		pEntry.precedenceRuleDecision = true;
		StarBlockStartState pBlk = addState(precAtn, new StarBlockStartState(), 0);
		BlockEndState pBlkEnd = addState(precAtn, new BlockEndState(), 0);
		pBlk.endState = pBlkEnd;
		StarLoopbackState pBack = addState(precAtn, new StarLoopbackState(), 0);
		LoopEndState pLoopEnd = addState(precAtn, new LoopEndState(), 0);
		pEntry.loopBackState = pBack;
		pLoopEnd.loopBackState = pBack;
		BasicState pPred = addState(precAtn, new BasicState(), 0), pRhs = addState(precAtn, new BasicState(), 0);
		precAtn.ruleToStartState = new RuleStartState[] { ps };
		precAtn.ruleToStopState = new RuleStopState[] { pe };
		precAtn.defineDecisionState(pEntry);
		ps.addTransition(new AtomTransition(pAfterA, 1));
		pAfterA.addTransition(new EpsilonTransition(pEntry));
		pEntry.addTransition(new EpsilonTransition(pBlk));
		pEntry.addTransition(new EpsilonTransition(pLoopEnd));
		pBlk.addTransition(new PrecedencePredicateTransition(pPred, 2));
		pPred.addTransition(new AtomTransition(pRhs, 5));
		pRhs.addTransition(new RuleTransition(ps, 0, 2, pBlkEnd));
		pBlkEnd.addTransition(new EpsilonTransition(pBack));
		pBack.addTransition(new EpsilonTransition(pEntry));
		pLoopEnd.addTransition(new EpsilonTransition(pe));
		precAtn.clearDFA();
		precAtn.getStaticSummary();

		int[] deepToks = new int[21];
		for (int i = 0; i < 21; i++) deepToks[i] = (i % 2 == 0) ? 1 : 5;
		assertNotNull(new ParserInterpreter("P.g4", VOCAB5, Collections.singletonList("e"), precAtn, streamOfTypes(deepToks)).parse(0));
		assertNotNull(new EmptyInterpSubB("P.g4", VOCAB5, Collections.singletonList("e"), precAtn, streamOfTypes(1, 5, 1)).parse(0));

		ParserInterpreter bailPi = new ParserInterpreter("P.g4", VOCAB5, Collections.singletonList("e"), precAtn, streamOfTypes(1, 5, 2));
		bailPi.setErrorHandler(new BailErrorStrategy());
		assertThrows(ParseCancellationException.class, () -> bailPi.parse(0));

		final int[] hooks = new int[4];
		assertNotNull(new ParserInterpreter("P.g4", VOCAB5, Collections.singletonList("e"), precAtn, streamOfTypes(1, 5, 1)) {
			@Override protected void visitState(ATNState p) {
				hooks[0]++;
				super.visitState(p);
			}
		}.parse(0));
		assertNotNull(new ParserInterpreter("P.g4", VOCAB5, Collections.singletonList("e"), precAtn, streamOfTypes(1, 5, 1)) {
			@Override protected void visitRuleStopState(ATNState p) {
				hooks[1]++;
				super.visitRuleStopState(p);
			}
		}.parse(0));
		assertNotNull(new ParserInterpreter("P.g4", VOCAB5, Collections.singletonList("e"), precAtn, streamOfTypes(1, 5, 1)) {
			@Override protected InterpreterRuleContext createInterpreterRuleContext(ParserRuleContext par, int inv, int r) {
				hooks[2]++;
				return super.createInterpreterRuleContext(par, inv, r);
			}
		}.parse(0));
		assertNotNull(new ParserInterpreter("P.g4", VOCAB5, Collections.singletonList("e"), precAtn, streamOfTypes(1, 5, 1)) {
			@Override public void enterRecursionRule(ParserRuleContext l, int s, int r, int pr) {
				hooks[3]++;
				super.enterRecursionRule(l, s, r, pr);
			}
		}.parse(0));
		for (int h : hooks) assertTrue(h > 0);

		// 3. 270-depth fastParentCtxs trimming (>256 frames)
		ATN deepAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState ds = addState(deepAtn, new RuleStartState(), 0);
		ds.isPrecedenceRule = true;
		RuleStopState de = addState(deepAtn, new RuleStopState(), 0);
		ds.stopState = de;
		BasicBlockStartState dDec = addState(deepAtn, new BasicBlockStartState(), 0);
		BlockEndState dEnd = addState(deepAtn, new BlockEndState(), 0);
		dDec.endState = dEnd;
		dEnd.startState = dDec;
		BasicState dOpen = addState(deepAtn, new BasicState(), 0), dCall = addState(deepAtn, new BasicState(), 0), dBase = addState(deepAtn, new BasicState(), 0);
		deepAtn.defineDecisionState(dDec);
		deepAtn.ruleToStartState = new RuleStartState[] { ds };
		deepAtn.ruleToStopState = new RuleStopState[] { de };
		ds.addTransition(new EpsilonTransition(dDec));
		dDec.addTransition(new EpsilonTransition(dOpen));
		dDec.addTransition(new EpsilonTransition(dBase));
		dOpen.addTransition(new AtomTransition(dCall, 1));
		dCall.addTransition(new RuleTransition(ds, 0, 0, dEnd));
		dBase.addTransition(new AtomTransition(dEnd, 2));
		dEnd.addTransition(new EpsilonTransition(de));
		int[] deep270 = new int[271];
		Arrays.fill(deep270, 0, 270, 1);
		deep270[270] = 2;
		ParserInterpreter deepPi = new ParserInterpreter("D.g4", VOCAB5, Collections.singletonList("e"), deepAtn, streamOfTypes(deep270));
		assertNotNull(deepPi.parse(0));
		deepPi.setInputStream(streamOfTypes(2));
		deepPi.reset();
		assertNotNull(deepPi.parse(0));

		// 4. Single-edge StarLoopEntryState, maxTokenType==0 SetTransition, directLoop==false conflict
		ATN splAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState splS = addState(splAtn, new RuleStartState(), 0);
		splS.isPrecedenceRule = true;
		RuleStopState splE = addState(splAtn, new RuleStopState(), 0);
		splS.stopState = splE;
		BasicState splA1 = addState(splAtn, new BasicState(), 0), splBody = addState(splAtn, new BasicState(), 0);
		StarLoopEntryState splEB = addState(splAtn, new StarLoopEntryState(), 0);
		splEB.precedenceRuleDecision = true;
		StarLoopEntryState splEE = addState(splAtn, new StarLoopEntryState(), 0);
		splEE.precedenceRuleDecision = true;
		LoopEndState splEnd = addState(splAtn, new LoopEndState(), 0);
		splAtn.ruleToStartState = new RuleStartState[] { splS };
		splAtn.ruleToStopState = new RuleStopState[] { splE };
		splS.addTransition(new AtomTransition(splA1, 1));
		splA1.addTransition(new EpsilonTransition(splEB));
		splEB.addTransition(new EpsilonTransition(splBody));
		splBody.addTransition(new AtomTransition(splEE, 2));
		splEE.addTransition(new EpsilonTransition(splEnd));
		splEnd.addTransition(new EpsilonTransition(splE));
		splAtn.clearDFA();
		assertNotNull(new ParserInterpreter("SPL.g4", VOCAB5, Collections.singletonList("e"), splAtn, streamOfTypes(1, 2)).parse(0));

		ATN zeroMax = new ATN(ATNType.PARSER, 0);
		RuleStartState zmS = addState(zeroMax, new RuleStartState(), 0);
		RuleStopState zmE = addState(zeroMax, new RuleStopState(), 0);
		zmS.stopState = zmE;
		zeroMax.ruleToStartState = new RuleStartState[] { zmS };
		zeroMax.ruleToStopState = new RuleStopState[] { zmE };
		zmS.addTransition(new SetTransition(zmE, IntervalSet.of(1)));
		zeroMax.clearDFA();
		assertNotNull(new ParserInterpreter("ZM.g4", VOCAB5, Collections.singletonList("s"), zeroMax, streamOfTypes(1)).parse(0));
		assertNotNull(new ParserInterpreter("ZM.g4", VOCAB5, Collections.singletonList("s"), zeroMax, streamOfTypes(1)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		}.parse(0));

		ATN conflictAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState cS = addState(conflictAtn, new RuleStartState(), 0);
		RuleStopState cE = addState(conflictAtn, new RuleStopState(), 0);
		cS.stopState = cE;
		BasicBlockStartState cDec = addState(conflictAtn, new BasicBlockStartState(), 0);
		BlockEndState cEnd = addState(conflictAtn, new BlockEndState(), 0);
		cDec.endState = cEnd;
		BasicState c1a = addState(conflictAtn, new BasicState(), 0), c1b = addState(conflictAtn, new BasicState(), 0);
		BasicState c2a = addState(conflictAtn, new BasicState(), 0), c2b = addState(conflictAtn, new BasicState(), 0);
		conflictAtn.ruleToStartState = new RuleStartState[] { cS };
		conflictAtn.ruleToStopState = new RuleStopState[] { cE };
		conflictAtn.defineDecisionState(cDec);
		cS.addTransition(new EpsilonTransition(cDec));
		cDec.addTransition(new EpsilonTransition(c1a));
		cDec.addTransition(new EpsilonTransition(c2a));
		c1a.addTransition(new SetTransition(c1b, IntervalSet.of(1)));
		c1b.addTransition(new AtomTransition(cEnd, 2));
		c2a.addTransition(new AtomTransition(c2b, 1));
		c2b.addTransition(new AtomTransition(cEnd, 3));
		cEnd.addTransition(new EpsilonTransition(cE));
		conflictAtn.clearDFA();
		conflictAtn.getStaticSummary();
		ParserInterpreter slowOk = new ParserInterpreter("SC.g4", VOCAB5, Collections.singletonList("s"), conflictAtn, streamOfTypes(1, 2)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		slowOk.removeErrorListeners();
		assertNotNull(slowOk.parse(0));
		ParserInterpreter slowRec = new ParserInterpreter("SC.g4", VOCAB5, Collections.singletonList("s"), conflictAtn, streamOfTypes(4, 4)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		slowRec.removeErrorListeners();
		assertNotNull(slowRec.parse(0));
	}

	@Test
	public void highRuleSpineParseAndEvaluateOverridesSetTransitionsAndRecovery() {
		// 1. 70-rule ATN: activeSpineLow/High, !directLoop rule 65 exit, cycles <64/>=64/rule#1/rule#67, neg ruleIndex
		ATN highAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState[] hS = new RuleStartState[70];
		RuleStopState[] hE = new RuleStopState[70];
		List<String> hNames = new ArrayList<String>(70);
		for (int i = 0; i < 70; i++) {
			hS[i] = addState(highAtn, new RuleStartState(), i);
			hE[i] = addState(highAtn, new RuleStopState(), i);
			hS[i].stopState = hE[i];
			hNames.add("r" + i);
		}
		highAtn.ruleToStartState = hS;
		highAtn.ruleToStopState = hE;
		for (int i = 0; i < 70; i++) {
			if (i == 0 || i == 1 || i == 2 || i >= 64) continue;
			hS[i].addTransition(new EpsilonTransition(hE[i]));
		}
		BasicState after66 = addState(highAtn, new BasicState(), 66);
		hS[0].addTransition(new RuleTransition(hS[65], 65, 0, hE[0]));
		hS[65].addTransition(new RuleTransition(hS[66], 66, 0, hE[65]));
		hS[66].addTransition(new AtomTransition(after66, 1));
		after66.addTransition(new RuleTransition(hS[64], 64, 0, hE[66]));
		hS[64].addTransition(new AtomTransition(hE[64], 2));
		hS[1].addTransition(new RuleTransition(hS[1], 1, 0, hE[1]));
		hS[67].addTransition(new RuleTransition(hS[67], 67, 0, hE[67]));
		hS[68].addTransition(new AtomTransition(hE[68], 3));
		hS[69].addTransition(new RuleTransition(hS[68], 68, 0, hE[69]));
		RuleStartState negRS = addState(highAtn, new RuleStartState(), -1);
		RuleStopState negRE = addState(highAtn, new RuleStopState(), -1);
		negRS.stopState = negRE;
		hS[2].addTransition(new RuleTransition(negRS, -1, 0, hE[2]));
		negRS.addTransition(new AtomTransition(negRE, 3));
		highAtn.clearDFA();
		highAtn.getStaticSummary();

		assertNotNull(new ParserInterpreter("H.g4", VOCAB5, hNames, highAtn, streamOfTypes(1, 2)).parse(0));
		assertNotNull(new ParserInterpreter("H.g4", VOCAB5, hNames, highAtn, streamOfTypes(2)).parse(64));
		assertNotNull(new ParserInterpreter("H.g4", VOCAB5, hNames, highAtn, streamOfTypes(1, 2)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		}.parse(0));
		try {
			new ParserInterpreter("H.g4", VOCAB5, hNames, highAtn, streamOfTypes(1)).parse(1);
			fail();
		}
		catch (IllegalStateException ex) { assertTrue(ex.getMessage().contains("r1")); }
		try {
			new ParserInterpreter("H.g4", VOCAB5, Collections.singletonList("r0"), highAtn, streamOfTypes(1)).parse(1);
			fail();
		}
		catch (IllegalStateException ex) { assertTrue(ex.getMessage().contains("rule#1")); }
		try {
			new ParserInterpreter("H.g4", VOCAB5, Collections.singletonList("r0"), highAtn, streamOfTypes(1)).parse(67);
			fail();
		}
		catch (IllegalStateException ex) { assertTrue(ex.getMessage().contains("rule#67")); }
		ParserInterpreter highErr = new ParserInterpreter("H.g4", VOCAB5, hNames, highAtn, streamOfTypes(4, 4));
		highErr.removeErrorListeners();
		assertNotNull(highErr.parse(69));
		ParserInterpreter negPi = new ParserInterpreter("H.g4", VOCAB5, hNames, highAtn, streamOfTypes(1));
		negPi.setErrorHandler(new BailErrorStrategy());
		assertThrows(ParseCancellationException.class, () -> negPi.parse(2));

		// 2. parseAndEvaluate (empty, pair, validateAlt false)
		ATN evalAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState e0 = addState(evalAtn, new RuleStartState(), 0), e1 = addState(evalAtn, new RuleStartState(), 1);
		RuleStopState e0S = addState(evalAtn, new RuleStopState(), 0), e1S = addState(evalAtn, new RuleStopState(), 1);
		BasicState e1M = addState(evalAtn, new BasicState(), 1);
		e0.stopState = e0S;
		e1.stopState = e1S;
		evalAtn.ruleToStartState = new RuleStartState[] { e0, e1 };
		evalAtn.ruleToStopState = new RuleStopState[] { e0S, e1S };
		e0.addTransition(new EpsilonTransition(e0S));
		e1.addTransition(new AtomTransition(e1M, 1));
		e1M.addTransition(new AtomTransition(e1S, 2));
		evalAtn.clearDFA();

		assertEquals("E", new ParserInterpreter("E.g4", VOCAB5, Arrays.asList("empty", "pair"), evalAtn, streamOfTypes())
			.parseAndEvaluate(0, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token t) { return t.getText(); }
				@Override public String reduceAlt(int r, int a, List<String> vals, List<Token> toks) { return "E"; }
			}));
		assertEquals("a+b", new ParserInterpreter("E.g4", VOCAB5, Arrays.asList("empty", "pair"), evalAtn, streamOfTypes(1, 2))
			.parseAndEvaluate(1, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token t) { return t.getText(); }
				@Override public String reduceAlt(int r, int a, List<String> vals, List<Token> toks) { return vals.get(0) + "+" + vals.get(1); }
			}));
		try {
			new ParserInterpreter("E.g4", VOCAB5, Arrays.asList("empty", "pair"), evalAtn, streamOfTypes(1, 2))
				.parseAndEvaluate(1, new PureSemanticSpec<String>() {
					@Override public String onTerminal(Token t) { return t.getText(); }
					@Override public boolean validateAlt(int r, int a, List<String> v, List<Token> t) { return false; }
					@Override public String reduceAlt(int r, int a, List<String> v, List<Token> t) { return ""; }
				});
			fail();
		}
		catch (IllegalStateException ex) { assertTrue(ex.getMessage().contains("PureSemanticSpec rejected")); }

		// 3. Decision override (direct & slow) + warm slow LL(1)
		ATN ovAtn = buildStarPairAtn(1, 1);
		ParserInterpreter ovPi = new ParserInterpreter("Ov.g4", VOCAB5, Collections.singletonList("s"), ovAtn, streamOfTypes(1));
		ovPi.removeErrorListeners();
		ovPi.addDecisionOverride(0, 1, 1);
		assertNull(ovPi.getOverrideDecisionRoot());
		assertNotNull(ovPi.parse(0));

		ParserInterpreter slowOv = new ParserInterpreter("SOv.g4", VOCAB5, Collections.singletonList("s"), ovAtn, streamOfTypes(1)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		slowOv.removeErrorListeners();
		slowOv.addDecisionOverride(0, 1, 1);
		assertNotNull(slowOv.parse(0));

		ATN simpleChoice = buildChoiceAtn(4, 1, 2);
		simpleChoice.getStaticSummary();
		ParserInterpreter slowLl1 = new ParserInterpreter("LL1.g4", VOCAB5, Collections.singletonList("s"), simpleChoice, streamOfTypes(1)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		assertNotNull(slowLl1.parse(0));
		slowLl1.setInputStream(streamOfTypes(1));
		assertNotNull(slowLl1.parse(0));

		// 4. matchSetTransition EOF (3 modes) & mismatch (noTree, nullRec, realRec, synthRec)
		ATN eofSet = new ATN(ATNType.PARSER, 4);
		RuleStartState esS = addState(eofSet, new RuleStartState(), 0);
		RuleStopState esE = addState(eofSet, new RuleStopState(), 0);
		esS.stopState = esE;
		eofSet.ruleToStartState = new RuleStartState[] { esS };
		eofSet.ruleToStopState = new RuleStopState[] { esE };
		esS.addTransition(new SetTransition(esE, IntervalSet.of(Token.EOF)));
		eofSet.clearDFA();
		for (int mode = 0; mode < 3; mode++) {
			ParserInterpreter esPi = new ParserInterpreter("ES.g4", VOCAB5, Collections.singletonList("s"), eofSet, streamOfTypes());
			DefaultErrorStrategy h = mode == 1
				? new DefaultErrorStrategy() { @Override public boolean isReportMatchRequired() { return true; } }
				: new DefaultErrorStrategy();
			esPi.setErrorHandler(h);
			if (mode == 2) h.beginErrorCondition(esPi);
			assertNotNull(esPi.parse(0));
			assertTrue(esPi.isMatchedEOF());
		}

		ATN setOnly = new ATN(ATNType.PARSER, 4);
		RuleStartState soS = addState(setOnly, new RuleStartState(), 0);
		RuleStopState soE = addState(setOnly, new RuleStopState(), 0);
		soS.stopState = soE;
		setOnly.ruleToStartState = new RuleStartState[] { soS };
		setOnly.ruleToStopState = new RuleStopState[] { soE };
		soS.addTransition(new SetTransition(soE, IntervalSet.of(1)));
		setOnly.clearDFA();

		ParserInterpreter setNoTree = new ParserInterpreter("SO.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes(2));
		setNoTree.setBuildParseTree(false);
		setNoTree.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return new CommonToken(1, "syn"); }
		});
		assertNotNull(setNoTree.parse(0));

		ParserInterpreter setNullRec = new ParserInterpreter("SO.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes(2));
		setNullRec.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return null; }
		});
		assertEquals(0, setNullRec.parse(0).getChildCount());

		ParserInterpreter setRealRec = new ParserInterpreter("SO.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes(2, 1));
		setRealRec.removeErrorListeners();
		assertNotNull(setRealRec.parse(0));

		ParserInterpreter setSynth = new ParserInterpreter("SO.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes(2));
		setSynth.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) {
				CommonToken c = new CommonToken(1, "<m>");
				c.setTokenIndex(-1);
				return c;
			}
		});
		ParserRuleContext synTree = setSynth.parse(0);
		assertTrue(synTree.getChild(0) instanceof ErrorNode);
		assertNotNull(setSynth.recoverInline());

		// 5. recover: null offendingToken, NoViableAlt no-consume, InputMismatch on dead state (non-EOF & EOF), null _input
		ParserInterpreter nullTokRec = new ParserInterpreter("NT.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes());
		nullTokRec.removeErrorListeners();
		nullTokRec.getInputStream().LA(1);
		ParserRuleContext rCtx = new InterpreterRuleContext(null, -1, 0);
		nullTokRec.setContext(rCtx);
		nullTokRec.recover(new RecognitionException(nullTokRec, nullTokRec.getInputStream(), rCtx) {});
		assertTrue(rCtx.getChild(0) instanceof ErrorNode);

		ParserInterpreter nvaRec = new ParserInterpreter("NV.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes(1));
		nvaRec.removeErrorListeners();
		nvaRec.setErrorHandler(new DefaultErrorStrategy() { @Override public void recover(Parser r, RecognitionException e) {} });
		nvaRec.setContext(new InterpreterRuleContext(null, -1, 0));
		CommonToken badTok = new CommonToken(Tuple.create(nvaRec.getInputStream().getTokenSource(), (CharStream) null), 1, 0, -1, -1);
		badTok.setText("bad");
		badTok.setLine(2);
		badTok.setCharPositionInLine(4);
		nvaRec.recover(new NoViableAltException(nvaRec, nvaRec.getInputStream(), badTok, badTok, null, nvaRec.getContext()));
		assertTrue(nvaRec.getContext().getChildCount() > 0);

		BasicState deadSt = addState(setOnly, new BasicState(), 0);
		ParserInterpreter deadNonEof = new ParserInterpreter("D1.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes(1));
		deadNonEof._ctx = new ParserRuleContext();
		deadNonEof.setState(deadSt.stateNumber);
		deadNonEof.recover(new InputMismatchException(deadNonEof));
		assertEquals(Token.EOF, deadNonEof.getCurrentToken().getType());

		ParserInterpreter deadAtEof = new ParserInterpreter("D2.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes());
		deadAtEof._ctx = new ParserRuleContext();
		deadAtEof.setState(deadSt.stateNumber);
		deadAtEof.recover(new InputMismatchException(deadAtEof));
		assertEquals(Token.INVALID_TYPE, ((TerminalNodeImpl) deadAtEof._ctx.getChild(0)).getSymbol().getType());

		assertThrows(NullPointerException.class, () -> new ParserInterpreter("N1.g4", VOCAB5, Collections.singletonList("s"), setOnly, null).parse(0));
		ParserInterpreter nullInputPi = new ParserInterpreter("N2.g4", VOCAB5, Collections.singletonList("s"), setOnly, streamOfTypes()) {
			@Override public void enterRule(ParserRuleContext c, int s, int r) {
				super.enterRule(c, s, r);
				this._input = null;
			}
		};
		try {
			nullInputPi.parse(0);
			fail("expected NullPointerException when _input is nulled in enterRule");
		}
		catch (NullPointerException expected) {
			org.junit.Assert.assertNull(nullInputPi.getInputStream());
		}
	}

	@Test
	public void testEofAtomOverrideRevisitAndHighRuleCycles() {
		// 6. AtomTransition(Token.EOF) -> _matchEOF() + revisited overrideDecision at same input index
		ATN eofAtomAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState es = addState(eofAtomAtn, new RuleStartState(), 0);
		RuleStopState ee = addState(eofAtomAtn, new RuleStopState(), 0);
		es.stopState = ee;
		es.addTransition(new AtomTransition(ee, Token.EOF));
		eofAtomAtn.ruleToStartState = new RuleStartState[] { es };
		eofAtomAtn.ruleToStopState = new RuleStopState[] { ee };
		eofAtomAtn.clearDFA();
		ParserInterpreter eofPi = new ParserInterpreter("Eof.g4", VOCAB5, Collections.singletonList("s"), eofAtomAtn, streamOfTypes());
		eofPi.parse(0);
		assertTrue(eofPi.isMatchedEOF());

		// Loop decision where alt 1 consumes nothing (epsilon) so decision 0 is revisited at index 0 after overrideDecisionReached == true
		ATN ov2Atn = ParserTestSupport.buildChoiceAtn(2, 1, 2);
		ParserInterpreter ov2Pi = new ParserInterpreter("Ov.g4", VOCAB5, Collections.singletonList("s"), ov2Atn, streamOfTypes(1));
		ov2Pi.addDecisionOverride(0, 0, 2);
		ov2Pi.setState(ov2Atn.getDecisionState(0).stateNumber);
		ov2Pi.getTokenStream().LA(1);
		assertEquals(2, ov2Pi.visitDecisionState(ov2Atn.getDecisionState(0)));
		assertEquals(1, ov2Pi.visitDecisionState(ov2Atn.getDecisionState(0)));

		// 7. High-rule (>=64) exit with activeSpineHigh == null (directLoop=false) & OOB ruleIndex cycle message (L453, L456, L536)
		ATN highNonDirectAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState[] hStarts = new RuleStartState[66];
		RuleStopState[] hStops = new RuleStopState[66];
		for (int r = 0; r < 66; r++) {
			hStarts[r] = addState(highNonDirectAtn, new RuleStartState(), r);
			hStops[r] = addState(highNonDirectAtn, new RuleStopState(), r);
			hStarts[r].stopState = hStops[r];
		}
		BasicState afterCall = addState(highNonDirectAtn, new BasicState(), 0);
		hStarts[0].addTransition(new RuleTransition(hStarts[65], 65, 0, afterCall));
		afterCall.addTransition(new EpsilonTransition(hStops[0]));
		hStarts[65].addTransition(new AtomTransition(hStops[65], 1));
		highNonDirectAtn.ruleToStartState = hStarts;
		highNonDirectAtn.ruleToStopState = hStops;
		highNonDirectAtn.clearDFA();
		// Overriding visitState disables directLoop so rule 65 exits with activeSpineHigh == null (L456)
		ParserInterpreter nonDirectPi = new ParserInterpreter(
			"Hi.g4", VOCAB5, Collections.singletonList("r0"), highNonDirectAtn, streamOfTypes(1)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		assertNotNull(nonDirectPi.parse(0));
		// Direct loop with zero-consumption cycle on rule 65 when ruleNames has length 1 -> formats "rule#65" (L536)
		ATN cycAtn = new ATN(ATNType.PARSER, 2);
		RuleStartState[] cStarts = new RuleStartState[66];
		RuleStopState[] cStops = new RuleStopState[66];
		for (int r = 0; r < 66; r++) {
			cStarts[r] = addState(cycAtn, new RuleStartState(), r);
			cStops[r] = addState(cycAtn, new RuleStopState(), r);
			cStarts[r].stopState = cStops[r];
		}
		BasicState cFollow0 = addState(cycAtn, new BasicState(), 0);
		BasicState cFollow65 = addState(cycAtn, new BasicState(), 65);
		cStarts[0].addTransition(new RuleTransition(cStarts[65], 65, 0, cFollow0));
		cFollow0.addTransition(new EpsilonTransition(cStops[0]));
		cStarts[65].addTransition(new RuleTransition(cStarts[65], 65, 0, cFollow65));
		cFollow65.addTransition(new EpsilonTransition(cStops[65]));
		cycAtn.ruleToStartState = cStarts;
		cycAtn.ruleToStopState = cStops;
		cycAtn.clearDFA();
		ParserInterpreter cycPi = new ParserInterpreter(
			"Cyc.g4", VOCAB5, Collections.singletonList("r0"), cycAtn, streamOfTypes(1));
		try {
			cycPi.parse(0);
			fail("expected zero-consumption cycle IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("rule#65"));
		}
	}
}
