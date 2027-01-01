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
		g.atn.addState(orphanDec); g.atn.addState(o1); g.atn.addState(o2); g.atn.addState(oEnd);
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

	private static boolean contains(List<String> lines, String code, String snippet) {
		for (String l : lines) {
			if (l.contains(code) && l.contains(snippet)) {
				return true;
			}
		}
		return false;
	}
}
