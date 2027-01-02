/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Targeted branch coverage for remaining partial branches in
 * {@link ActionPredicatePurityLint}, {@link LookaheadCliffLint},
 * {@link PredicatePurityAnalyzer}, and {@link ZeroTokenCycleLint}.
 */
public class TestCovToolCoreRemainingBranches {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("RemBr.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "RemBr.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testActionPredicatePurityLintRemainingScannerAndGraphBranches() {
		ActionPredicatePurityLint lint = new ActionPredicatePurityLint();
		ErrorQueue eq = new ErrorQueue();

		// Exercise remaining lexical scanner branches:
		// - empty action text "", null action text
		// - prefix '+' / '-' single (not '++'/'--'), prefix at index 0, postfix single '+' / '-' at end of string
		// - compound ops missing '=' (+ , - , * , / , | , & , ^ , %)
		// - array bracket with non-assignment after ']', dot followed by space + non-ident, method not followed by '('
		// - local decl of type followed by non-ident ("int = 1") and at end of string ("int")
		// - comment/literal edge cases: '/' at EOF, '/*' with '*' not followed by '/', single-quoted escape at EOF,
		//   Java keyword 'return' / 'super' followed by '='
		// - null PredAST entry in g.sempreds, null Rule entry / null actions list
		Grammar g = process(
			"grammar PurEdges;\n" +
			"s : ID { a = 1; } { b = 2; } { c = 3; } pred1 ;\n" +
			"pred1 : {a > 0 && b > 0 && c > 0 && d > 0 && e > 0}? ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		List<ActionAST> acts = g.getRule("s").actions;
		((CommonToken) acts.get(0).token).setText("");
		((CommonToken) acts.get(1).token).setText(
			"+d; -e; d+; e-; d + 1; d - 1; d * 1; d / 1; d | 1; d & 1; d ^ 1; d % 1; " +
			"arr[0] + 1; col . 1; col.add + 1; int ; return = 1; super = 1; /* a * b */ 'a\\'");
		((CommonToken) acts.get(2).token).setText("a = 1; d[0] += 1; /");

		// Exercise EOF-boundary scanner branches: trailing id/spaces, a.add at EOF, a= at EOF,
		// a+ at EOF, a %= 1, +a at index 0, int x at EOF, int at EOF, // eof without newline, "esc\ at EOF
		String[] boundarySnippets = {
			"e",
			"e   ",
			"e.add",
			"e.foo()",
			"e=",
			"e+",
			"e %= 1",
			"+e",
			"int e",
			"int",
			"e = 1; // eof comment",
			"e = 1; \"unterminated\\"
		};
		for (String snippet : boundarySnippets) {
			ActionAST extra = new ActionAST(new CommonToken(ANTLRParser.ACTION, snippet));
			acts.add(extra);
		}
		acts.add(null); // null action slot skipped cleanly

		// Also include a rule with null actions list, a null Rule slot in indexToRule, and null PredAST key safely
		g.getRule("pred1").actions = null;
		g.indexToRule.add(null);
		g.sempreds.put(null, Integer.valueOf(99));
		PerfLintReport rep = new PerfLintReport(g);
		lint.run(g, rep);
		List<String> lines = rep.render();
		assertFalse("expected PL109 finding", lines.isEmpty());
		assertTrue(lines.get(0).contains("PL109") && lines.get(0).contains("a") && lines.get(0).contains("d") && lines.get(0).contains("e"));

		// Grammar with null sempreds returns cleanly
		Grammar noPreds = process("grammar NoPreds; s : 'a' ;", eq);
		noPreds.sempreds = null;
		PerfLintReport noPredRep = new PerfLintReport(noPreds);
		lint.run(noPreds, noPredRep);
		assertTrue(noPredRep.render().isEmpty());

		// Outer non-LL(1) decision whose arm enters a nested non-LL(1) decision (stops at inner decision)
		// AND a RuleTransition whose target ruleIndex is valid vs a state belonging to another ruleIndex
		Grammar nested = process(
			"grammar Nested108;\n" +
			"outer : 'a' ('x' post | 'x' 'y') | 'a' 'z' ;\n" +
			"post : ID {ok()}? ;\n" +
			"ID : [a-z]+ ;\n", eq);
		// Add null decision slot and 1-transition decision slot in decisionToState (L83 branches)
		nested.atn.decisionToState.add(null);
		BasicBlockStartState oneArm = new BasicBlockStartState();
		oneArm.ruleIndex = 0;
		oneArm.decision = nested.atn.decisionToState.size();
		nested.atn.addState(oneArm);
		nested.atn.decisionToState.add(oneArm);
		// Add an edge from outer's decision arm to a state with mismatched ruleIndex (hits s.ruleIndex != ds.ruleIndex)
		BasicBlockStartState outerDec = (BasicBlockStartState) nested.atn.decisionToState.get(0);
		BasicState foreign = new BasicState();
		foreign.ruleIndex = 999;
		nested.atn.addState(foreign);
		outerDec.addTransition(new EpsilonTransition(foreign));

		PerfLintReport nestedRep = new PerfLintReport(nested);
		lint.run(nested, nestedRep);
		assertFalse(nestedRep.render().isEmpty());
	}

	@Test
	public void testLookaheadCliffLintAndZeroTokenCycleRemainingBranches() {
		LookaheadCliffLint cliff = new LookaheadCliffLint();
		ErrorQueue eq = new ErrorQueue();

		// 1. LookaheadCliffLint:
		//    - decision with null state & 1-transition decision skipped
		//    - non-LL(1) decision whose colliding arm contains a PredicateTransition (collectAfterToken returns null)
		//    - checkDecisionPredicates with missing indexToPred entry (summarizePred(null) -> "{...}?")
		//    - locateDecision on rule with null ast & rule without children & unknown ruleIndex
		//    - RuleStopState inside collectAfterToken climbing callersByRule
		Grammar g = process(
			"grammar CliffRem;\n" +
			"top : sub '1' | sub '2' ;\n" +
			"sub : 'a' | 'a' ;\n" +
			"predDec : {p1()}? 'x' '1' | 'x' '2' ;\n" +
			"ID : [a-z]+ ;\n", eq);
		// Clear sempreds + indexToPredMap so indexToPred.get(predIndex) == null -> summarizePred(null) = "{...}?"
		g.sempreds.clear();
		g.indexToPredMap = null;
		// Also add a synthetic decision whose ruleIndex maps to a null Rule slot in g.indexToRule
		int orphanRuleIdx = g.indexToRule.size();
		g.indexToRule.add(null);
		BasicBlockStartState orphanDec = new BasicBlockStartState();
		orphanDec.ruleIndex = orphanRuleIdx;
		orphanDec.decision = g.atn.decisionToState.size();
		BasicState o1 = new BasicState(); o1.ruleIndex = orphanRuleIdx;
		BasicState o2 = new BasicState(); o2.ruleIndex = orphanRuleIdx;
		BasicState oEnd = new BasicState(); oEnd.ruleIndex = orphanRuleIdx;
		for (org.antlr.v4.runtime.atn.ATNState st : new org.antlr.v4.runtime.atn.ATNState[] { orphanDec, o1, o2, oEnd }) {
			g.atn.addState(st);
		}
		orphanDec.addTransition(new EpsilonTransition(o1));
		orphanDec.addTransition(new EpsilonTransition(o2));
		o1.addTransition(new AtomTransition(oEnd, 1));
		o2.addTransition(new AtomTransition(oEnd, 1));
		g.atn.decisionToState.add(orphanDec);

		// Also add a null state slot in g.atn.states (L510-511), a null decision slot, a decision < 0 slot,
		// and a decision >= 0 with < 2 transitions (closes L97-98!)
		g.atn.states.add(null);
		g.atn.decisionToState.add(null);
		BasicBlockStartState negDec = new BasicBlockStartState();
		negDec.ruleIndex = 0;
		negDec.decision = -1;
		g.atn.addState(negDec);
		g.atn.decisionToState.add(negDec);
		BasicBlockStartState singleArmDec = new BasicBlockStartState();
		singleArmDec.ruleIndex = 0;
		singleArmDec.decision = g.atn.decisionToState.size();
		singleArmDec.addTransition(new EpsilonTransition(g.atn.ruleToStopState[0]));
		g.atn.addState(singleArmDec);
		g.atn.decisionToState.add(singleArmDec);

		// Add a synthetic decision with an EMPTY_FULL_STATE_KEY RuleStopState return path
		// (hits L256-257 in collectAfterToken) AND a PrecedencePredicateTransition in firstDeterministicTransition (L381)
		BasicBlockStartState emptyRetDec = new BasicBlockStartState();
		emptyRetDec.ruleIndex = 0;
		emptyRetDec.decision = g.atn.decisionToState.size();
		BasicState er1 = new BasicState(); er1.ruleIndex = 0;
		BasicState er2 = new BasicState(); er2.ruleIndex = 0;
		BasicState erMid1 = new BasicState(); erMid1.ruleIndex = 0;
		BasicState erMid2 = new BasicState(); erMid2.ruleIndex = 0;
		RuleStopState erStop = g.atn.ruleToStopState[0];
		for (org.antlr.v4.runtime.atn.ATNState st : new org.antlr.v4.runtime.atn.ATNState[] {
			emptyRetDec, er1, er2, erMid1, erMid2
		}) {
			g.atn.addState(st);
		}
		emptyRetDec.addTransition(new EpsilonTransition(er1));
		emptyRetDec.addTransition(new EpsilonTransition(er2));
		er1.addTransition(new PrecedencePredicateTransition(erMid1, 1));
		erMid1.addTransition(new AtomTransition(erStop, 1));
		er2.addTransition(new AtomTransition(erMid2, 1));
		erMid2.addTransition(new AtomTransition(erStop, 2));
		g.atn.decisionToState.add(emptyRetDec);

		// Also exercise StepNode.hashCode / StepNode.equals (L599, L623-627) directly
		Class<?> stepNodeCls = null;
		for (Class<?> c : LookaheadCliffLint.class.getDeclaredClasses()) {
			if ("StepNode".equals(c.getSimpleName())) {
				stepNodeCls = c;
				break;
			}
		}
		assertNotNull("StepNode inner class must exist", stepNodeCls);
		try {
			Constructor<?> ctor = stepNodeCls.getDeclaredConstructor(
				org.antlr.v4.runtime.atn.ATNState.class, PredictionContext.class, int.class);
			ctor.setAccessible(true);
			Object snNullCtx = ctor.newInstance(er1, null, 0);
			Object snA = ctor.newInstance(er1, PredictionContext.EMPTY_LOCAL, 0);
			Object snA2 = ctor.newInstance(er1, PredictionContext.EMPTY_LOCAL, 1);
			Object snDiffState = ctor.newInstance(er2, PredictionContext.EMPTY_LOCAL, 0);
			Object snDiffCtx = ctor.newInstance(er1, PredictionContext.EMPTY_FULL, 0);
			assertEquals(er1.stateNumber * 31, snNullCtx.hashCode());
			assertFalse(snA.equals("not-a-step-node"));
			assertTrue(snA.equals(snA2));
			assertFalse(snA.equals(snDiffState));
			assertFalse(snA.equals(snDiffCtx));
		}
		catch (Exception e) {
			throw new AssertionError(e);
		}

		// Also exercise > MAX_SLL2_COLLISION_TOKENS (10 colliding tokens) and rule with args in findSharedPrefixHint
		Grammar manyColl = process(
			"grammar ManyColl;\n" +
			"r : sub[1] 'z' | sub[2] 'w' ;\n" +
			"sub[int k] : 't1'|'t2'|'t3'|'t4'|'t5'|'t6'|'t7'|'t8'|'t9' ;\n", eq);
		PerfLintReport mcRep = new PerfLintReport(manyColl);
		cliff.run(manyColl, mcRep);
		assertFalse(mcRep.render().isEmpty());

		PerfLintReport rep = new PerfLintReport(g);
		cliff.run(g, rep);
		List<String> lines = rep.render();
		assertTrue("expected PL101 on orphan #" + orphanRuleIdx + ": " + lines, contains(lines, "PL101", "#" + orphanRuleIdx));
		assertTrue("expected PL105 with '{...}?': " + lines, contains(lines, "PL105", "{...}?"));

		// 2. ZeroTokenCycleLint: Tarjan lowlink propagation across 3-node cycle a -> b -> c -> a
		//    where parent lowlink update (lowlink[u] < lowlink[parent]) executes on deep unwind
		Grammar cyc3 = process("grammar Cyc3; a : 'x'; b : 'y'; c : 'z';", eq);
		ATN atn = new ATN(ATNType.PARSER, 4);
		atn.ruleToStartState = new RuleStartState[3];
		atn.ruleToStopState = new RuleStopState[3];
		for (int i = 0; i < 3; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			atn.ruleToStartState[i] = rs; atn.ruleToStopState[i] = stop;
		}
		// 0 -> 1 -> 2 -> 0 AND 0 -> 2 (cross-edge on stack)
		atn.ruleToStartState[0].addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, atn.ruleToStopState[0]));
		atn.ruleToStartState[0].addTransition(new RuleTransition(atn.ruleToStartState[2], 2, 0, atn.ruleToStopState[0]));
		atn.ruleToStartState[1].addTransition(new RuleTransition(atn.ruleToStartState[2], 2, 0, atn.ruleToStopState[1]));
		atn.ruleToStartState[2].addTransition(new RuleTransition(atn.ruleToStartState[0], 0, 0, atn.ruleToStopState[2]));
		cyc3.atn = atn;
		ZeroTokenCycleLint zLint = new ZeroTokenCycleLint();
		PerfLintReport zRep = new PerfLintReport(cyc3);
		zLint.run(cyc3, zRep);
		List<String> zLines = zRep.render();
		assertEquals(1, zLines.size());
		assertTrue(zLines.get(0).contains("PL104") && zLines.get(0).contains("a") && zLines.get(0).contains("b") && zLines.get(0).contains("c"));
	}

	@Test
	public void testLookaheadCliffAndLexerShadowingRemainingBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. LookaheadCliffLint remaining branches:
		//    - L185: > MAX_SLL2_COLLISION_TOKENS (128) AND collisions containing EOF
		//    - L127/L132: look == null fallback to ll1.LOOK
		//    - L333: 3-alt block where 3rd alt doesn't intersect collisions
		//    - L376: > MAX_PREFIX_EPSILON_HOPS (16) chain of epsilon states
		//    - L410: two arms pointing to same target state in checkDecisionPredicates
		//    - L432: depth > 0 context-dependent predicate skipped
		//    - L490-497: LeftRecursiveRule with 0-child originalAST / null originalAST / null rule.ast
		StringBuilder bigColl = new StringBuilder("parser grammar BigSll2;\ntokens { ");
		for (int i = 1; i <= 135; i++) {
			if (i > 1) bigColl.append(", ");
			bigColl.append("T").append(i);
		}
		bigColl.append(" }\nr : sub T133 | sub T134 | T135 ;\nsub : ");
		for (int i = 1; i <= 132; i++) {
			if (i > 1) bigColl.append(" | ");
			bigColl.append("T").append(i);
		}
		bigColl.append(" ;\n");
		Grammar gBigColl = process(bigColl.toString(), eq);
		PerfLintReport bigRep = new PerfLintReport(gBigColl);
		new LookaheadCliffLint().run(gBigColl, bigRep);
		assertFalse(bigRep.render().isEmpty());

		Grammar gCliffDeep = process(
			"grammar CliffDeep2;\n" +
			"eofColl : ('a' | ) 'b' | 'b' ;\n" +
			"deepPred : callee[1] 'x' | 'y' ;\n" +
			"callee[int k] : {$k > 0}? 'z' ;\n" +
			"diam : ('a' | 'a') 'x' | 'a' 'y' ;\n", eq);
		BasicBlockStartState hopDec = new BasicBlockStartState();
		hopDec.ruleIndex = 0; hopDec.decision = gCliffDeep.atn.decisionToState.size();
		BasicState hCur = new BasicState(); hCur.ruleIndex = 0;
		gCliffDeep.atn.addState(hopDec); gCliffDeep.atn.addState(hCur);
		hopDec.addTransition(new EpsilonTransition(hCur));
		hopDec.addTransition(new EpsilonTransition(hCur)); // same target state twice -> L410!
		for (int i = 0; i < 18; i++) {
			BasicState nxt = new BasicState();
			nxt.ruleIndex = 0;
			gCliffDeep.atn.addState(nxt);
			hCur.addTransition(new EpsilonTransition(nxt));
			hCur = nxt;
		}
		hCur.addTransition(new AtomTransition(gCliffDeep.atn.ruleToStopState[0], 1));
		gCliffDeep.atn.decisionToState.add(hopDec);
		gCliffDeep.decisionLOOK.set(0, null); // L127 fallback
		PerfLintReport cdRep = new PerfLintReport(gCliffDeep);
		new LookaheadCliffLint().run(gCliffDeep, cdRep);
		assertEquals("Expected 3 PL101 advisories on CliffDeep2: " + cdRep.render(), 3, cdRep.render().size());
		assertTrue("Expected SLL(2) PL101 advisory on diam: " + cdRep.render(),
			cdRep.render().toString().contains("PL101") && cdRep.render().toString().contains("in rule diam"));

		Grammar gLrCliff = process("grammar LrCl; e : e '+' e | 'a' 'x' | 'a' 'y' ;", eq);
		org.antlr.v4.tool.LeftRecursiveRule lr = (org.antlr.v4.tool.LeftRecursiveRule) gLrCliff.getRule("e");
		org.antlr.v4.tool.ast.RuleAST origSaved = lr.getOriginalAST();
		java.lang.reflect.Field origF = org.antlr.v4.tool.LeftRecursiveRule.class.getDeclaredField("originalAST");
		origF.setAccessible(true);
		origF.set(lr, new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE)); // 0 children -> L492 false!
		PerfLintReport lrEmptyOrigRep = new PerfLintReport(gLrCliff);
		new LookaheadCliffLint().run(gLrCliff, lrEmptyOrigRep);
		assertTrue("Expected PL101 on left-recursive rule e with empty originalAST: " + lrEmptyOrigRep.render(),
			lrEmptyOrigRep.render().toString().contains("PL101"));
		origF.set(lr, null);
		lr.ast = null;
		PerfLintReport lrNullOrigRep = new PerfLintReport(gLrCliff);
		new LookaheadCliffLint().run(gLrCliff, lrNullOrigRep);
		assertTrue("Expected PL101 on left-recursive rule e with null originalAST/ast: " + lrNullOrigRep.render(),
			lrNullOrigRep.render().toString().contains("PL101"));
		origF.set(lr, origSaved);

		// 2. LexerShadowingNfa L292-293 (startId < 0 at exact 512 state cap!) + L115/L151/L160/L165/L170/L176/L279/L285/L375/L379
		org.antlr.v4.tool.LexerGrammar lexBase = (org.antlr.v4.tool.LexerGrammar) process(
			"lexer grammar ShDeep;\n" +
			"REC : F ;\n" +
			"fragment F : 'a' F? ;\n" +
			"OK : 'z' ;\n", eq);
		assertNull(LexerShadowingNfa.build(lexBase.atn, lexBase.getRule("REC")));
		assertNull(LexerShadowingNfa.build(lexBase.atn, new org.antlr.v4.tool.Rule(lexBase, "OOB", null, 999)));

		// Exact 512-state rule 0 calling fragment rule 1 -> rule 1's b.addState() returns -1 -> hits L292-293!
		ATN capAtn = new ATN(ATNType.LEXER, 128);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		RuleStartState r1Start = new RuleStartState(); r1Start.ruleIndex = 1;
		RuleStopState r1Stop = new RuleStopState(); r1Stop.ruleIndex = 1;
		r0Start.stopState = r0Stop; r1Start.stopState = r1Stop;
		capAtn.addState(r0Start);
		org.antlr.v4.runtime.atn.ATNState prev = r0Start;
		for (int i = 0; i < LexerShadowingNfa.MAX_RULE_NFA_STATES - 2; i++) {
			BasicState bs = new BasicState(); bs.ruleIndex = 0;
			capAtn.addState(bs);
			prev.addTransition(new AtomTransition(bs, 'a'));
			prev = bs;
		}
		capAtn.addState(r0Stop);
		capAtn.addState(r1Start);
		capAtn.addState(r1Stop);
		prev.addTransition(new RuleTransition(r1Start, 1, 0, r0Stop));
		r1Start.addTransition(new AtomTransition(r1Stop, 'b'));
		capAtn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		capAtn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		assertNull("512-state caller invoking fragment must abort at startId < 0 (L293)",
			LexerShadowingNfa.build(capAtn, new org.antlr.v4.tool.Rule(lexBase, "CAP512", null, 0)));

		capAtn.ruleToStopState[1] = null;
		assertNull(LexerShadowingNfa.build(capAtn, new org.antlr.v4.tool.Rule(lexBase, "NULLSTOP", null, 1)));

		ATN mtAtn = new ATN(ATNType.LEXER, 128);
		RuleStartState mStart = new RuleStartState(); mStart.ruleIndex = 0;
		RuleStopState mStop = new RuleStopState(); mStop.ruleIndex = 0;
		mStart.stopState = mStop;
		mtAtn.addState(mStart); mtAtn.addState(mStop);
		mtAtn.ruleToStartState = new RuleStartState[] { mStart };
		mtAtn.ruleToStopState = new RuleStopState[] { mStop };
		mStart.addTransition(new AtomTransition(mStop, -2));
		mStart.addTransition(new AtomTransition(mStop, Character.MAX_CODE_POINT + 1));
		mStart.addTransition(new org.antlr.v4.runtime.atn.RangeTransition(mStop, 10, 5));
		mStart.addTransition(new org.antlr.v4.runtime.atn.SetTransition(mStop, null));
		mStart.addTransition(new org.antlr.v4.runtime.atn.SetTransition(mStop, org.antlr.v4.runtime.misc.IntervalSet.of(-5, -2)));
		mStart.addTransition(new org.antlr.v4.runtime.atn.Transition(mStop) {
			@Override public int getSerializationType() { return 0; }
			@Override public boolean matches(int s, int min, int max) { return false; }
		});
		LexerShadowingNfa mtNfa = LexerShadowingNfa.build(mtAtn, new org.antlr.v4.tool.Rule(lexBase, "MT", null, 0));
		assertNotNull(mtNfa);
		LexerShadowingNfa.buildMintermTransitions(java.util.Collections.singletonList(mtNfa));

		java.lang.reflect.Method eofM = LexerShadowingNfa.class.getDeclaredMethod("matchesEof", org.antlr.v4.runtime.atn.Transition.class);
		eofM.setAccessible(true);
		assertEquals(Boolean.FALSE, eofM.invoke(null, new org.antlr.v4.runtime.atn.RangeTransition(mStop, -5, -2)));
	}

	@Test
	public void testBasicSemanticCheckEngineAndPurityTransitiveBranches() {
		// 1. BasicSemanticCheckEngine remaining branches:
		//    - L319-322 (@bad without action block on non-parameterized rule), L483-487 (transitive baseContext),
		//    - L519/L536/L544 (baseContext alt-label group mismatch + rule.ast == null),
		//    - L651 (duplicate import), L691 (uppercase rule in parser grammar),
		//    - L752 (lexer command inside nested block & multi-alt rule), L835/L857 (lexer rule option + null value)
		String[] bscGrammars = {
			"grammar BadAtRule; r @bad : 'a' ;",
			"grammar BaseCtxTrans; a : 'a' ; b options { baseContext = a; } : 'b' ; c options { baseContext = b; } : 'c' ;",
			"grammar BaseCtxLbl; a : 'a' #LblA | 'b' #LblB ; b options { baseContext = a; } : 'c' ;",
			"grammar DupImp; import A; import B; s : 'a' ;",
			"parser grammar UpperInP; BAD : 'a' ; s : 'a' ;",
			"lexer grammar LexCmdPos; A : ('a' -> skip) ; B : 'b' -> skip | 'c' ;",
			"lexer grammar LexRuleOpt; A options { caseInsensitive = true; } : 'a' ; B options { bogus = 1; } : 'b' ;"
		};
		for (int i = 0; i < bscGrammars.length; i++) {
			ErrorQueue q = new ErrorQueue();
			Grammar bg = process(bscGrammars[i], q);
			assertNotNull(bg);
			if (i != 6) {
				assertFalse("expected diagnostic for BasicSemanticCheckEngine case " + i, q.errors.isEmpty() && q.warnings.isEmpty());
			}
		}

		// Direct BasicSemanticCheckEngine L317 (actions == null), L319-322 (null item, empty AT, non-ActionAST child),
		// L519 (empty altLabels list), L544 (rule.ast == null), L648/L651/L654 (checkNumPrequels nulls), L857 (valueAST == null)
		ErrorQueue bscUnitEq = new ErrorQueue();
		Grammar bscUnitG = process("grammar BscU; s : 'a' ;", bscUnitEq);
		assertTrue("Base grammar should have 0 errors", bscUnitEq.errors.isEmpty());
		BasicSemanticCheckEngine bsce = new BasicSemanticCheckEngine(bscUnitG, new RuleCollectorData(bscUnitG));
		org.antlr.v4.tool.ast.GrammarAST sId = (org.antlr.v4.tool.ast.GrammarAST) bscUnitG.getRule("s").ast.getChild(0);
		bsce.discoverRule(bscUnitG.getRule("s").ast, sId, null, null, null, null, null, null, null, null);
		org.antlr.v4.tool.ast.GrammarAST emptyAt = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.AT, "@"));
		org.antlr.v4.tool.ast.GrammarAST bad2At = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.AT, "@"));
		bad2At.addChild(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "init")));
		bad2At.addChild(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.SEMI, ";")));
		bsce.discoverRule(bscUnitG.getRule("s").ast, sId, null, null, null, null, null, null,
			java.util.Arrays.asList(null, emptyAt, bad2At), null);
		bsce.checkNumPrequels(null, null, null);
		assertEquals("Malformed @ actions on non-parameterized rule must emit 2 SYNTAX_ERRORs: " + bscUnitEq.errors,
			2, bscUnitEq.errors.size());
		bsce.checkOptions(bscUnitG.ast, new CommonToken(ANTLRParser.ID, Grammar.CASE_INSENSITIVE_OPTION_NAME), null);
		bsce.checkOptions(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE")),
			new CommonToken(ANTLRParser.ID, "bogusRuleOpt"), null);
		assertEquals("Expected 1 additional option diagnostic from bogusRuleOpt (total 3)",
			3, bscUnitEq.errors.size() + bscUnitEq.warnings.size());

		// 2. ActionPredicatePurityLint L96-97/L127-129/L160/L212/L291 & PredicatePurityAnalyzer L266/L284-296/L326/L355/L377/L384
		Grammar decAndTransG = process(
			"grammar DecTrans;\n" +
			"top : 'a' ('b' mid | 'c' 'd') | 'a' 'z' ;\n" +
			"mid : epsRule leaf ;\n" +
			"epsRule : ;\n" +
			"leaf : 'x' { --cnt; ++cnt; } { cnt > 0 }? | ({ cnt > 0 }? 'y')+ ;\n", new ErrorQueue());
		PerfLintReport dtRep = new PerfLintReport(decAndTransG);
		new ActionPredicatePurityLint().run(decAndTransG, dtRep);
		assertFalse("expected PL108/PL109 on DecTrans", dtRep.render().isEmpty());
		boolean[] reaches = PredicatePurityAnalyzer.computeRuleReachesPostPred(decAndTransG);
		assertTrue("mid should transitively reach leaf post-predicate", reaches[decAndTransG.getRule("mid").index]);

		// LookaheadCliffLint L253/L261 (collectAfterToken RuleStopState with non-empty cur.ctx via nullable callee)
		// & L432 (duplicate predIndex reached via two paths) & PredicatePurityAnalyzer edge guards
		Grammar gNullableStep = process(
			"grammar NullStep;\n" +
			"s : (sub | sub) 'x' | 'a' 'y' ;\n" +
			"sub : 'a' | ;\n" +
			"pRule : ({p1()}? 'x' | 'y') | ({p1()}? 'x' | 'z') ;\n", new ErrorQueue());
		PerfLintReport nsRep = new PerfLintReport(gNullableStep);
		new LookaheadCliffLint().run(gNullableStep, nsRep);
		assertTrue("Expected PL101 and PL105 lookahead advisories on NullStep: " + nsRep.render(),
			nsRep.render().toString().contains("PL101") && nsRep.render().toString().contains("PL105"));

		// PredicatePurityAnalyzer null/OOB/empty guards (L266, L284-287, L296, L377, L430, L682)
		Grammar ppaEdge = process("grammar PpaEdge; s : 'a' {ok()}? | 'b' ;", new ErrorQueue());
		ppaEdge.atn.states.add(null);
		BasicState negState = new BasicState();
		negState.ruleIndex = -1;
		ppaEdge.atn.addState(negState);
		BasicBlockStartState negRuleDec = new BasicBlockStartState(); negRuleDec.ruleIndex = -1;
		negRuleDec.addTransition(new EpsilonTransition(negState));
		negRuleDec.addTransition(new EpsilonTransition(negState));
		ppaEdge.atn.addState(negRuleDec);
		ppaEdge.atn.decisionToState.add(negRuleDec);
		ppaEdge.atn.decisionToState.add(null);
		assertTrue(PredicatePurityAnalyzer.check(ppaEdge) >= 1);
		ppaEdge.atn.ruleToStartState = null;
		assertEquals(0, PredicatePurityAnalyzer.computeRuleReachesPostPred(ppaEdge).length);
		ppaEdge.atn = null;
		assertEquals(0, PredicatePurityAnalyzer.computeRuleReachesPostPred(ppaEdge).length);
	}

	@Test
	public void testIter4SemanticPipelineSymbolChecksAndActionsBranches() throws Exception {
		// 1. SemanticPipeline:
		//    - L175 & L179: hasDollar with ActionAST(token==null) and ActionAST(token text==null)
		//    - L299: identifyStartRules referencing undefined rule (g.getRule(name) == null)
		//    - L313: assignLexerTokenTypes with lowercase token name in tokens { lowerTok }
		//    - L346: conflicting string literals across two lexer rules with edge values in stringLiteralToTypeMap
		//    - L488: assignChannelTypes on non-LexerGrammar
		java.lang.reflect.Method hasDollarM = SemanticPipeline.class.getDeclaredMethod(
			"hasDollar", org.antlr.v4.tool.ast.ActionAST.class);
		hasDollarM.setAccessible(true);
		org.antlr.v4.tool.ast.ActionAST nullTokAct = new org.antlr.v4.tool.ast.ActionAST(new CommonToken(ANTLRParser.ACTION, "{}"));
		nullTokAct.token = null;
		assertEquals(Boolean.FALSE, hasDollarM.invoke(null, nullTokAct));
		org.antlr.v4.tool.ast.ActionAST nullTextAct = new org.antlr.v4.tool.ast.ActionAST(new CommonToken(ANTLRParser.ACTION, (String) null));
		assertEquals(Boolean.FALSE, hasDollarM.invoke(null, nullTextAct));

		ErrorQueue spEq = new ErrorQueue();
		Grammar undefRefG = process("grammar UndefRef;\ns : undefRule ;\n", spEq);
		assertFalse(spEq.errors.isEmpty());
		assertNotNull(undefRefG);

		// assignLexerTokenTypes with lowercase name in tokensDefs (L313) & conflicting literals (L346)
		org.antlr.v4.tool.LexerGrammar lexConf = (org.antlr.v4.tool.LexerGrammar) process(
			"lexer grammar LexConf;\nA : 'x' ;\nB : 'x' ;\n", new ErrorQueue());
		SemanticPipeline lexSp = new SemanticPipeline(lexConf);
		// identifyStartRules with undefined rule ref (L299!)
		java.lang.reflect.Method idStartM = SemanticPipeline.class.getDeclaredMethod("identifyStartRules", List.class);
		idStartM.setAccessible(true);
		idStartM.invoke(lexSp, java.util.Collections.singletonList(
			new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "noSuchRule"))));
		org.antlr.v4.tool.ast.GrammarAST lowerDef = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "lowerName"));
		// Case a: value == null (stringLiteralToTypeMap maps "'x'" -> null)
		lexConf.stringLiteralToTypeMap.put("'x'", null);
		lexSp.assignLexerTokenTypes(lexConf, java.util.Collections.singletonList(lowerDef));
		// Case b: value == 0 (value > 0 false)
		lexConf.stringLiteralToTypeMap.put("'x'", Integer.valueOf(0));
		lexSp.assignLexerTokenTypes(lexConf, java.util.Collections.<org.antlr.v4.tool.ast.GrammarAST>emptyList());
		// Case c: value >= typeToStringLiteralList.size()
		lexConf.stringLiteralToTypeMap.put("'x'", Integer.valueOf(9999));
		lexSp.assignLexerTokenTypes(lexConf, java.util.Collections.<org.antlr.v4.tool.ast.GrammarAST>emptyList());
		// Case d: value valid index but typeToStringLiteralList.get(value) != "'x'"
		while (lexConf.typeToStringLiteralList.size() <= 1) {
			lexConf.typeToStringLiteralList.add(null);
		}
		lexConf.typeToStringLiteralList.set(1, "'other'");
		lexConf.stringLiteralToTypeMap.put("'x'", Integer.valueOf(1));
		lexSp.assignLexerTokenTypes(lexConf, java.util.Collections.<org.antlr.v4.tool.ast.GrammarAST>emptyList());
		assertFalse(lexConf.stringLiteralToTypeMap.containsKey("'x'"));

		// assignChannelTypes on parser (non-LexerGrammar) hits L488 false!
		Grammar parserChanG = process("parser grammar PChan;\ns : 'a' ;\n", new ErrorQueue());
		SemanticPipeline pSp = new SemanticPipeline(parserChanG);
		java.lang.reflect.Method assignChM = SemanticPipeline.class.getDeclaredMethod("assignChannelTypes", Grammar.class, List.class);
		assignChM.setAccessible(true);
		assignChM.invoke(pSp, parserChanG, java.util.Collections.singletonList(
			new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "CUSTOM_CH"))));
		assertTrue(parserChanG.channelNameToValueMap.containsKey("CUSTOM_CH"));

		// 2. SymbolChecks:
		//    - L287: label conflict where 2nd rule label references undefined rule (x=a x=undef)
		//    - L352: getBaseContextRule when baseRule not in nameToRuleMap (direct checkForLabelConflicts without process())
		//    - L491 & L530: checkForTokensConflicts with autogenerated token (empty getSingleTokenValues) & 2-child alt ('a' 'b')
		//    - L607 & L612: checkRuleArgs with undefined rule WITH arg and WITHOUT arg
		ErrorQueue scEq = new ErrorQueue();
		Tool scTool = ToolTestSupport.newQuietTool(scEq);
		Grammar scUndefG = scTool.createGrammar(scTool.parse("ScUndef.g4", new ANTLRStringStream(
			"grammar ScUndef;\n" +
			"a : 'a' ;\n" +
			"b : x=undefA x=a y=a y=undefB z=undefA[1] undefB ;\n")));
		scUndefG.fileName = "ScUndef.g4";
		RuleCollector scRc = new RuleCollector(scUndefG);
		scRc.process(scUndefG.ast);
		for (org.antlr.v4.tool.Rule r : scRc.rules.values()) {
			scUndefG.defineRule(r);
		}
		SymbolCollector scCol = new SymbolCollector(scUndefG);
		scCol.process(scUndefG.ast);
		SymbolChecks scUndefChk = new SymbolChecks(scUndefG, scCol);
		scUndefChk.checkForLabelConflicts(scUndefG.rules.values()); // hits g.getRule(prev)==null & g.getRule(cur)==null (L287!)
		scUndefChk.checkRuleArgs(scUndefG, scCol.rulerefs);          // hits r==null with arg & without arg (L607, L612!)
		assertFalse(scEq.errors.isEmpty());

		Grammar scBaseG = process("grammar ScBase;\na : 'a' ;\nb options { baseContext = a; } : 'b' ;\n", new ErrorQueue());
		SymbolChecks directSc = new SymbolChecks(scBaseG, new SymbolCollector(scBaseG));
		// Calling checkForLabelConflicts directly leaves nameToRuleMap empty -> exercises g.getRule(baseContext) fallback (L352)!
		directSc.checkForLabelConflicts(scBaseG.rules.values());
		java.lang.reflect.Method getBaseM = SymbolChecks.class.getDeclaredMethod("getBaseContextRule", org.antlr.v4.tool.Rule.class);
		getBaseM.setAccessible(true);
		SymbolChecks nullGSc = new SymbolChecks(scBaseG, new SymbolCollector(scBaseG));
		nullGSc.g = null;
		assertEquals(null, getBaseM.invoke(nullGSc, scBaseG.getRule("b")));

		// checkForTokensConflicts L491 (size == 0 from tokenStartIndex == -1) & L530 (2-child alt where child(0) is TerminalAST)
		ErrorQueue tokConfEq = new ErrorQueue();
		org.antlr.v4.tool.LexerGrammar tokConfLg = (org.antlr.v4.tool.LexerGrammar) process(
			"lexer grammar TokConf;\n" +
			"PAIR : 'a' 'b' ;\n" +
			"AUTO : 'c' ;\n", tokConfEq);
		tokConfLg.getRule("AUTO").alt[1].ast.setTokenStartIndex(-1);
		SymbolChecks tokSc = new SymbolChecks(tokConfLg, new SymbolCollector(tokConfLg));
		tokSc.checkForUnreachableTokens(tokConfLg);
		assertTrue("Distinct lexer rules PAIR and AUTO must report zero unreachable-token warnings: " + tokConfEq.warnings,
			tokConfEq.warnings.isEmpty());

		// 3. BasicSemanticCheckEngine L487: targetRule with baseContext field != name (no AST option)
		ErrorQueue bscBaseEq = new ErrorQueue();
		Grammar bscBaseG = process(
			"grammar BscBase;\n" +
			"rootR : 'a' ;\n" +
			"mid2 : 'c' ;\n" +
			"c2 options { baseContext = mid2; } : 'e' ;\n", bscBaseEq);
		assertTrue("Pre-mutation BscBase grammar should have 0 errors", bscBaseEq.errors.isEmpty());
		// Set mid2's baseContext without AST option -> L487 !targetRule.name.equals(targetRule.getBaseContext())!
		java.lang.reflect.Field bcField = org.antlr.v4.tool.Rule.class.getDeclaredField("baseContext");
		bcField.setAccessible(true);
		bcField.set(bscBaseG.getRule("mid2"), "rootR");
		RuleCollectorData bscRcd = new RuleCollectorData(bscBaseG);
		bscRcd.rules.putAll(bscBaseG.rules);
		BasicSemanticCheckEngine bscCheck = new BasicSemanticCheckEngine(bscBaseG, bscRcd);
		bscCheck.finishGrammar(bscBaseG.ast, null);
		assertEquals("Expected BASE_CONTEXT_CANNOT_BE_TRANSITIVE error for c2", 1, bscBaseEq.errors.size());
		assertEquals(org.antlr.v4.tool.ErrorType.BASE_CONTEXT_CANNOT_BE_TRANSITIVE,
			bscBaseEq.errors.get(0).getErrorType());

		// 4. RuleCollectorData L158 (bad action children), L202 (options with null children), L220 (null optionID/valueAST)
		RuleCollectorData rcd = new RuleCollectorData(bscBaseG);
		org.antlr.v4.tool.ast.GrammarAST shortAct = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.AT, "@"));
		org.antlr.v4.tool.ast.GrammarAST nonAct2 = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.AT, "@"));
		nonAct2.addChild(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "init")));
		nonAct2.addChild(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "notAction")));
		org.antlr.v4.tool.ast.RuleAST fakeRAst = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		org.antlr.v4.tool.ast.BlockAST oneAltBlk = new org.antlr.v4.tool.ast.BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		oneAltBlk.addChild(new org.antlr.v4.tool.ast.AltAST(new CommonToken(ANTLRParser.ALT, "ALT")));
		rcd.discoverRule(fakeRAst, new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "rcdR")),
			java.util.Collections.<org.antlr.v4.tool.ast.GrammarAST>emptyList(), null, null, null, null, null,
			java.util.Arrays.asList(shortAct, nonAct2), oneAltBlk);
		// discoverLexerRule with empty OPTIONS node (getChildren() == null -> L202)
		rcd.discoverLexerRule(fakeRAst, new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "RCD_T")),
			java.util.Collections.<org.antlr.v4.tool.ast.GrammarAST>emptyList(),
			new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS")), oneAltBlk);
		java.lang.reflect.Method parseCiM = RuleCollectorData.class.getDeclaredMethod(
			"parseCaseInsensitiveOption", org.antlr.v4.tool.ast.GrammarAST.class, org.antlr.v4.tool.ast.GrammarAST.class);
		parseCiM.setAccessible(true);
		assertEquals(null, parseCiM.invoke(null, null, new org.antlr.v4.tool.ast.GrammarAST(ANTLRParser.ID)));
		assertEquals(null, parseCiM.invoke(null, new org.antlr.v4.tool.ast.GrammarAST(ANTLRParser.ID), null));

		// 5. SymbolCollectorData L301, L316, L331 (stringRef/tokenRef/ruleRef when currentRule == null)
		SymbolCollectorData scd = new SymbolCollectorData(bscBaseG);
		scd.currentRule = null;
		scd.stringRef(new org.antlr.v4.tool.ast.TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'z'")));
		scd.tokenRef(new org.antlr.v4.tool.ast.TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "Z")));
		scd.ruleRef(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "z")), null);
		assertEquals(2, scd.terminals.size());
		assertEquals(1, scd.rulerefs.size());

		// 6. UseDefAnalyzer L71 (null text) & L98 (non-PredAST ActionAST with non-attr '$'),
		//    ActionSniffer L75 & L93 (null text), AttributeChecks L115 (null text) & L329 (non-Rule/non-Alt resolver)
		assertFalse(UseDefAnalyzer.actionIsContextDependent(nullTextAct));
		org.antlr.v4.tool.ast.ActionAST literalDollarAct =
			new org.antlr.v4.tool.ast.ActionAST(new CommonToken(ANTLRParser.ACTION, "{ String s = \"$\"; }"));
		assertFalse(UseDefAnalyzer.actionIsContextDependent(literalDollarAct));

		CommonToken nullTextTok = new CommonToken(ANTLRParser.ACTION, (String) null);
		org.antlr.v4.tool.Rule rootR = bscBaseG.getRule("rootR");
		ActionSniffer sniffer = new ActionSniffer(bscBaseG, rootR, rootR.alt[1],
			new org.antlr.v4.tool.ast.ActionAST(nullTextTok), nullTextTok);
		sniffer.examineAction();
		sniffer.processNested(nullTextTok);

		AttributeChecks nullTextChecks = new AttributeChecks(bscBaseG, rootR, rootR.alt[1],
			new org.antlr.v4.tool.ast.ActionAST(nullTextTok), nullTextTok);
		nullTextChecks.examineAction();
		org.antlr.v4.tool.ast.ActionAST qualAct = new org.antlr.v4.tool.ast.ActionAST(
			new CommonToken(ANTLRParser.ACTION, "{ $foo.text; }"));
		qualAct.resolver = null; // neither Grammar, Rule, nor Alternative -> L329 false!
		AttributeChecks noResolverChecks = new AttributeChecks(bscBaseG, rootR, rootR.alt[1], qualAct, qualAct.token);
		assertEquals(null, noResolverChecks.isolatedRuleRef("foo"));
	}

	private static boolean contains(List<String> lines, String code, String snippet) {
		for (String l : lines) {
			if (l.contains(code) && l.contains(snippet)) {
				return true;
			}
		}
		return false;
	}
}
