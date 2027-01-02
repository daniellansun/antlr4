/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral and branch coverage tests for {@link LexerQuantifierSimplifier}.
 */
public class TestCovToolCoreLexerQuantifierSimplifier {

	private static LexerGrammar buildLexer(String grammarText, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("Lqs.g4", new ANTLRStringStream(grammarText));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "Lqs.g4";
		tool.process(g, false);
		return (LexerGrammar) g;
	}

	private static ATN newBaseLexerAtn(int numRules) {
		ATN atn = new ATN(ATNType.LEXER, 128);
		atn.ruleToStartState = new RuleStartState[numRules];
		atn.ruleToStopState = new RuleStopState[numRules];
		for (int i = 0; i < numRules; i++) {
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
	public void testSimplifyGuardsAndEndToEndLexerPatterns() {
		// Null, non-lexer, empty, and candidate-free ATNs return 0 immediately
		assertEquals(0, LexerQuantifierSimplifier.simplify(null));
		ATN parserAtn = new ATN(ATNType.PARSER, 10);
		assertEquals(0, LexerQuantifierSimplifier.simplify(parserAtn));
		ATN emptyLex = new ATN(ATNType.LEXER, 10);
		assertEquals(0, LexerQuantifierSimplifier.simplify(emptyLex));

		// End-to-end lexer grammar exercising:
		// - chained nested optionals ((('a')?)?)? (fixed-point multi-pass collapse + decision renumbering)
		// - multi-alt plus-in-star (('a' | 'b')+)* (creates decision on starStart + prunes plusStart decision)
		// - pure fragment called twice (hits PURITY_PURE cache)
		// - impure fragments with action, predicate, non-greedy inner, and recursion (hits PURITY_IMPURE / PURITY_VISITING)
		// - non-greedy outer optionals/stars rejected cleanly
		ErrorQueue eq = new ErrorQueue();
		LexerGrammar lg = buildLexer(
			"lexer grammar LqsAll;\n" +
			"R1 : 'x' ((('a')?)?)? ;\n" +
			"R2 : 'y' (('a' | 'b')+)* ;\n" +
			"R3 : 'z' ((PURE PURE)?)? ;\n" +
			"R4 : 'p' ((IMP_ACT)?)? ;\n" +
			"R5 : 'q' ((IMP_PRED)?)? ;\n" +
			"R6 : 'r' ((IMP_NG)?)? ;\n" +
			"R7 : 's' ((REC_FRAG)?)? ;\n" +
			"R8 : 't' (('a'?)??) ;\n" +
			"R9 : 'u' (('a'??)?) ;\n" +
			"R10 : 'v' (('a'+?)*) ;\n" +
			"R11 : 'w' (('a'+)*?) ;\n" +
			"R12 : 'k' ('a' | 'b') ;\n" +
			"fragment PURE : '0'..'9' ;\n" +
			"fragment IMP_ACT : 'a' { setType(R1); } ;\n" +
			"fragment IMP_PRED : { true }? 'a' ;\n" +
			"fragment IMP_NG : 'a'+? ;\n" +
			"fragment REC_FRAG : 'a' REC_FRAG? ;\n", eq);
		assertEquals("expected zero lexer errors: " + eq.errors, 0, eq.errors.size());
		assertNotNull(lg.atn);
		// Re-running simplify on already-simplified ATN is a no-op (fixed point reached)
		assertEquals(0, LexerQuantifierSimplifier.simplify(lg.atn));
		// Verify decisionToState and decisionToDFA remain in lockstep
		assertEquals(lg.atn.decisionToState.size(), lg.atn.decisionToDFA.length);
		for (int i = 0; i < lg.atn.decisionToState.size(); i++) {
			assertEquals(i, lg.atn.decisionToState.get(i).decision);
		}
	}

	@Test
	public void testSyntheticNestedOptionalGuardBranches() {
		// 1. Valid synthetic (A?)? via RuleTransition followState -> tests redirectEdges(RuleTransition) & pruneAndRenumberDecisions(null entry)
		ATN atn = newBaseLexerAtn(2);
		atn.states.add(null); // null state slot handled cleanly
		BasicBlockStartState outer = new BasicBlockStartState();
		outer.ruleIndex = 0;
		BlockEndState outerEnd = new BlockEndState();
		outerEnd.ruleIndex = 0;
		outer.endState = outerEnd;
		outerEnd.startState = outer;

		BasicBlockStartState inner = new BasicBlockStartState();
		inner.ruleIndex = 0;
		BlockEndState innerEnd = new BlockEndState();
		innerEnd.ruleIndex = 0;
		inner.endState = innerEnd;
		innerEnd.startState = inner;

		BasicState atomState = new BasicState();
		atomState.ruleIndex = 0;

		for (ATNState st : new ATNState[] { outer, outerEnd, inner, innerEnd, atomState }) {
			atn.addState(st);
		}
		// Rule 1 is pure ('b')
		BasicState r1Atom = new BasicState();
		r1Atom.ruleIndex = 1;
		atn.addState(r1Atom);
		atn.ruleToStartState[1].addTransition(new EpsilonTransition(r1Atom));
		r1Atom.addTransition(new AtomTransition(atn.ruleToStopState[1], 'b'));

		// Rule 0 calls Rule 1 with followState == outer (so redirectEdges must rewrite rt.followState!)
		atn.ruleToStartState[0].addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, outer));
		outer.addTransition(new EpsilonTransition(inner));
		outer.addTransition(new EpsilonTransition(outerEnd));
		inner.addTransition(new EpsilonTransition(atomState));
		inner.addTransition(new EpsilonTransition(innerEnd));
		atomState.addTransition(new AtomTransition(innerEnd, 'a'));
		innerEnd.addTransition(new EpsilonTransition(outerEnd));
		outerEnd.addTransition(new EpsilonTransition(atn.ruleToStopState[0]));

		atn.defineDecisionState(outer);
		atn.defineDecisionState(inner);
		atn.decisionToState.add(null); // tests null decision entry in pruneAndRenumberDecisions

		int collapsed = LexerQuantifierSimplifier.simplify(atn);
		assertEquals(1, collapsed);
		// RuleTransition followState must now point to inner
		RuleTransition rt = (RuleTransition) atn.ruleToStartState[0].transition(0);
		assertEquals(inner, rt.followState);
		assertEquals(1, atn.decisionToState.size());

		// 2. Rejected nested-optional cases:
		// (a) outerEnd has > 1 transition, (b) outerEnd loops back to outer, (c) inDegree[inner] != 1,
		// (d) outerEnd has inDegree != 2, (e) PrecedencePredicateTransition / RuleStopState / wrong ruleIndex inside inner
		for (int mode = 0; mode < 6; mode++) {
			ATN bad = newBaseLexerAtn(2);
			BasicBlockStartState o = new BasicBlockStartState();
			BlockEndState oe = new BlockEndState();
			BasicBlockStartState in = new BasicBlockStartState();
			BlockEndState ie = new BlockEndState();
			BasicState body = new BasicState();
			o.ruleIndex = 0; oe.ruleIndex = 0; in.ruleIndex = 0; ie.ruleIndex = 0;
			body.ruleIndex = (mode == 5) ? 1 : 0; // mode 5: wrong ruleIndex inside body
			o.endState = oe; oe.startState = o;
			in.endState = ie; ie.startState = in;
			for (ATNState st : new ATNState[] { o, oe, in, ie, body }) bad.addState(st);
			bad.ruleToStartState[0].addTransition(new EpsilonTransition(o));
			o.addTransition(new EpsilonTransition(in));
			o.addTransition(new EpsilonTransition(oe));
			in.addTransition(new EpsilonTransition(body));
			in.addTransition(new EpsilonTransition(ie));
			ie.addTransition(new EpsilonTransition(oe));
			if (mode == 4) {
				body.addTransition(new PrecedencePredicateTransition(ie, 1));
			}
			else {
				body.addTransition(new AtomTransition(ie, 'a'));
			}
			if (mode == 0) {
				// outerEnd > 1 transition
				oe.addTransition(new EpsilonTransition(bad.ruleToStopState[0]));
				oe.addTransition(new EpsilonTransition(bad.ruleToStopState[0]));
			}
			else if (mode == 1) {
				// outerEnd loops back to outer
				oe.addTransition(new EpsilonTransition(o));
			}
			else if (mode == 2) {
				// extra edge into inner -> inDegree[inner] == 2
				bad.ruleToStartState[0].addTransition(new EpsilonTransition(in));
				oe.addTransition(new EpsilonTransition(bad.ruleToStopState[0]));
			}
			else if (mode == 3) {
				// extra edge into outerEnd -> inDegree[outerEnd] == 3
				bad.ruleToStartState[0].addTransition(new EpsilonTransition(oe));
				oe.addTransition(new EpsilonTransition(bad.ruleToStopState[0]));
			}
			else {
				oe.addTransition(new EpsilonTransition(bad.ruleToStopState[0]));
			}
			assertEquals("mode " + mode + " must reject nested optional", 0, LexerQuantifierSimplifier.simplify(bad));
		}
	}

	@Test
	public void testSyntheticPlusInStarGuardBranchesAndImpurityChecks() {
		// Build rejected (A+)* variants covering matchPlusInStar & trySimplifyPlusInStar guards:
		// mode 0: valid (A+)* -> collapses (1)
		// mode 1: extra external edge into plusEnd -> edgesToPlusEnd != inDegree[plusEnd] -> rejected (0)
		// mode 2: extra edge into starStart -> inDegree[starStart] != 1 -> rejected (0)
		// mode 3: inner ActionTransition -> impure -> rejected (0)
		// mode 4: inner out-of-bounds RuleTransition (ruleIndex = 99) -> isPureGreedyFragment returns false -> rejected (0)
		// mode 5: plusLoop has precedence epsilon (outermostPrecedenceReturn != -1) -> matchPlusInStar rejects (0)
		// mode 6: plusStart ruleIndex != entry ruleIndex -> matchPlusInStar rejects (0)
		// mode 7: starStart has wrong endState.startState -> matchPlusInStar rejects (0)
		for (int mode = 0; mode < 8; mode++) {
			ATN atn = newBaseLexerAtn(1);
			StarLoopEntryState entry = new StarLoopEntryState();
			StarBlockStartState starStart = new StarBlockStartState();
			BlockEndState starEnd = new BlockEndState();
			StarLoopbackState starLoop = new StarLoopbackState();
			LoopEndState starLoopEnd = new LoopEndState();
			PlusBlockStartState plusStart = new PlusBlockStartState();
			BlockEndState plusEnd = new BlockEndState();
			PlusLoopbackState plusLoop = new PlusLoopbackState();
			LoopEndState plusLoopEnd = new LoopEndState();
			BasicState body = new BasicState();

			for (ATNState st : new ATNState[] {
				entry, starStart, starEnd, starLoop, starLoopEnd,
				plusStart, plusEnd, plusLoop, plusLoopEnd, body
			}) {
				st.ruleIndex = 0;
				atn.addState(st);
			}
			entry.loopBackState = starLoop;
			starStart.endState = starEnd;
			starEnd.startState = (mode == 7) ? plusStart : starStart;
			starLoopEnd.loopBackState = starLoop;
			plusStart.endState = plusEnd;
			plusEnd.startState = plusStart;
			plusStart.loopBackState = plusLoop;
			plusLoopEnd.loopBackState = plusLoop;
			if (mode == 6) {
				plusStart.ruleIndex = 1;
			}

			atn.ruleToStartState[0].addTransition(new EpsilonTransition(entry));
			entry.addTransition(new EpsilonTransition(starStart));
			entry.addTransition(new EpsilonTransition(starLoopEnd));
			starStart.addTransition(new EpsilonTransition(plusStart));
			plusStart.addTransition(new EpsilonTransition(body));
			if (mode == 3) {
				body.addTransition(new ActionTransition(plusEnd, 0, 0, false));
			}
			else if (mode == 4) {
				RuleStartState fakeTarget = new RuleStartState();
				fakeTarget.ruleIndex = 99;
				body.addTransition(new RuleTransition(fakeTarget, 99, 0, plusEnd));
			}
			else {
				body.addTransition(new AtomTransition(plusEnd, 'a'));
			}
			plusEnd.addTransition(new EpsilonTransition(plusLoop));
			if (mode == 5) {
				plusLoop.addTransition(new EpsilonTransition(plusStart, 1));
			}
			else {
				plusLoop.addTransition(new EpsilonTransition(plusStart));
			}
			plusLoop.addTransition(new EpsilonTransition(plusLoopEnd));
			plusLoopEnd.addTransition(new EpsilonTransition(starEnd));
			starEnd.addTransition(new EpsilonTransition(starLoop));
			starLoop.addTransition(new EpsilonTransition(entry));
			starLoopEnd.addTransition(new EpsilonTransition(atn.ruleToStopState[0]));

			if (mode == 1) {
				atn.ruleToStartState[0].addTransition(new EpsilonTransition(plusEnd));
			}
			else if (mode == 2) {
				atn.ruleToStartState[0].addTransition(new EpsilonTransition(starStart));
			}

			atn.defineDecisionState(entry);
			atn.defineDecisionState(plusLoop);

			int res = LexerQuantifierSimplifier.simplify(atn);
			if (mode == 0) {
				assertEquals("mode 0 valid (A+)* must collapse", 1, res);
			}
			else {
				assertEquals("mode " + mode + " must NOT collapse", 0, res);
			}
		}

		// Exercise matchPlusInStar early-null guard (line 133: StarLoopEntryState with non-LoopEndState exit)
		// and matchNestedOptional guards (outer == inner, inner.endState == outer.endState, RuleStopState in inner)
		ATN gAtn = newBaseLexerAtn(1);
		StarLoopEntryState badEntry = new StarLoopEntryState();
		StarBlockStartState sb = new StarBlockStartState();
		StarLoopbackState lb = new StarLoopbackState();
		BasicState notLoopEnd = new BasicState();
		badEntry.loopBackState = lb;
		badEntry.ruleIndex = 0; sb.ruleIndex = 0; lb.ruleIndex = 0; notLoopEnd.ruleIndex = 0;
		for (ATNState st : new ATNState[] { badEntry, sb, lb, notLoopEnd }) gAtn.addState(st);
		badEntry.addTransition(new EpsilonTransition(sb));
		badEntry.addTransition(new EpsilonTransition(notLoopEnd)); // !(e1.target instanceof LoopEndState) -> line 133!

		BasicBlockStartState badOptOuter = new BasicBlockStartState();
		BlockEndState badOptEnd = new BlockEndState();
		badOptOuter.endState = badOptEnd;
		badOptOuter.ruleIndex = 0; badOptEnd.ruleIndex = 0;
		gAtn.addState(badOptOuter); gAtn.addState(badOptEnd);
		badOptOuter.addTransition(new EpsilonTransition(badOptOuter)); // inner == outer
		badOptOuter.addTransition(new EpsilonTransition(badOptEnd));
		assertEquals(0, LexerQuantifierSimplifier.simplify(gAtn));
	}

	@Test
	public void testExhaustiveMatcherAndRewriteGuardBranches() {
		// 1. Valid (A?)? with ruleToStartState == null (L56), outerEnd having 0 transitions (L169),
		//    and outerEnd.startState == null + innerEnd.startState == null (L119-120)
		ATN nullRuleAtn = new ATN(ATNType.LEXER, 128);
		BasicBlockStartState nOuter = new BasicBlockStartState();
		BlockEndState nOuterEnd = new BlockEndState();
		BasicBlockStartState nInner = new BasicBlockStartState();
		BlockEndState nInnerEnd = new BlockEndState();
		BasicState nAtom = new BasicState();
		nOuter.ruleIndex = 0; nOuterEnd.ruleIndex = 0; nInner.ruleIndex = 0; nInnerEnd.ruleIndex = 0; nAtom.ruleIndex = 0;
		nOuter.endState = nOuterEnd; // leave startState == null
		nInner.endState = nInnerEnd; // leave startState == null
		for (ATNState st : new ATNState[] { nOuter, nOuterEnd, nInner, nInnerEnd, nAtom }) nullRuleAtn.addState(st);
		nOuter.addTransition(new EpsilonTransition(nInner));
		nOuter.addTransition(new EpsilonTransition(nOuterEnd));
		nInner.addTransition(new EpsilonTransition(nAtom));
		nInner.addTransition(new EpsilonTransition(nInnerEnd));
		nAtom.addTransition(new AtomTransition(nInnerEnd, 'a'));
		nInnerEnd.addTransition(new EpsilonTransition(nOuterEnd));
		assertEquals(1, LexerQuantifierSimplifier.simplify(nullRuleAtn));

		// 2. Exhaustive matchNestedOptional & trySimplifyNestedOptional rejection cases
		for (int v = 0; v < 15; v++) {
			ATN atn = newBaseLexerAtn(2);
			BasicBlockStartState outer = new BasicBlockStartState();
			BlockEndState outerEnd = new BlockEndState();
			BasicBlockStartState inner = new BasicBlockStartState();
			BlockEndState innerEnd = new BlockEndState();
			BasicState atom = new BasicState();
			BasicState altTarget = new BasicState();
			for (ATNState st : new ATNState[] { outer, outerEnd, inner, innerEnd, atom, altTarget }) {
				st.ruleIndex = 0;
				atn.addState(st);
			}
			outer.endState = (v == 0) ? null : outerEnd;
			outerEnd.startState = (v == 8) ? inner : outer;
			inner.endState = (v == 5) ? null : (v == 6 ? outerEnd : innerEnd);
			innerEnd.startState = (v == 9) ? outer : inner;
			if (v == 4) inner.ruleIndex = 1;

			atn.ruleToStartState[0].addTransition(new EpsilonTransition(outer));
			if (v == 1) {
				// outer has 1 transition != 2
				outer.addTransition(new EpsilonTransition(inner));
			}
			else if (v == 2) {
				// t0 not plain epsilon (precedence epsilon)
				outer.addTransition(new EpsilonTransition(inner, 1));
				outer.addTransition(new EpsilonTransition(outerEnd));
			}
			else if (v == 3) {
				// t1 not plain epsilon / wrong target
				outer.addTransition(new EpsilonTransition(inner));
				outer.addTransition(new EpsilonTransition(altTarget));
			}
			else if (v == 14) {
				// t1 is precedence epsilon (outermostPrecedenceReturn != -1)
				outer.addTransition(new EpsilonTransition(inner));
				outer.addTransition(new EpsilonTransition(outerEnd, 1));
			}
			else {
				outer.addTransition(new EpsilonTransition(inner));
				outer.addTransition(new EpsilonTransition(outerEnd));
			}

			if (v == 7) {
				// inner has m < 2 transitions
				inner.addTransition(new EpsilonTransition(innerEnd));
			}
			else if (v == 10) {
				// inner last transition not plain epsilon (precedence epsilon)
				inner.addTransition(new EpsilonTransition(atom));
				inner.addTransition(new EpsilonTransition(innerEnd, 1));
			}
			else if (v == 11) {
				// inner last transition target != innerEnd
				inner.addTransition(new EpsilonTransition(atom));
				inner.addTransition(new EpsilonTransition(altTarget));
			}
			else {
				inner.addTransition(new EpsilonTransition(atom));
				inner.addTransition(new EpsilonTransition(innerEnd));
			}
			atom.addTransition(new AtomTransition(innerEnd, 'a'));
			innerEnd.addTransition(v == 12
				? new EpsilonTransition(altTarget)
				: new EpsilonTransition(outerEnd));
			// v == 13: outerEnd self-loop (outTarget == outerEnd)
			outerEnd.addTransition(v == 13
				? new EpsilonTransition(outerEnd)
				: new EpsilonTransition(atn.ruleToStopState[0]));

			assertEquals("nested-opt rejection variant " + v, 0, LexerQuantifierSimplifier.simplify(atn));
		}

		// 3. Exhaustive matchPlusInStar & trySimplifyPlusInStar rejection cases
		for (int v = 0; v < 29; v++) {
			ATN atn = newBaseLexerAtn(2);
			StarLoopEntryState entry = new StarLoopEntryState();
			StarBlockStartState starStart = new StarBlockStartState();
			BlockEndState starEnd = new BlockEndState();
			StarLoopbackState starLoop = new StarLoopbackState();
			LoopEndState starLoopEnd = new LoopEndState();
			PlusBlockStartState plusStart = new PlusBlockStartState();
			BlockEndState plusEnd = new BlockEndState();
			PlusLoopbackState plusLoop = new PlusLoopbackState();
			LoopEndState plusLoopEnd = new LoopEndState();
			BasicState body = new BasicState();
			BasicState dummy = new BasicState();
			for (ATNState st : new ATNState[] {
				entry, starStart, starEnd, starLoop, starLoopEnd,
				plusStart, plusEnd, plusLoop, plusLoopEnd, body, dummy
			}) {
				st.ruleIndex = 0;
				atn.addState(st);
			}
			entry.loopBackState = (v == 0) ? null : starLoop;
			starStart.nonGreedy = (v == 4);
			starStart.endState = (v == 5) ? null : starEnd;
			starEnd.startState = (v == 6) ? null : starStart;
			starLoopEnd.loopBackState = (v == 7) ? null : starLoop;
			if (v == 8) starStart.ruleIndex = 1;
			if (v == 9) starEnd.ruleIndex = 1;
			plusStart.nonGreedy = (v == 12);
			plusStart.endState = (v == 13) ? null : (v == 14 ? starEnd : plusEnd);
			plusEnd.startState = (v == 15) ? starStart : plusStart;
			plusStart.loopBackState = (v == 16) ? null : plusLoop;
			plusLoop.nonGreedy = (v == 17);
			if (v == 18) plusEnd.ruleIndex = 1;
			if (v == 19) plusLoop.ruleIndex = 1;
			plusLoopEnd.loopBackState = (v == 24) ? null : plusLoop;
			if (v == 25) plusLoopEnd.ruleIndex = 1;

			atn.ruleToStartState[0].addTransition(new EpsilonTransition(entry));
			if (v == 1) {
				entry.addTransition(new EpsilonTransition(starStart));
			}
			else if (v == 2) {
				entry.addTransition(new EpsilonTransition(starStart, 1));
				entry.addTransition(new EpsilonTransition(starLoopEnd));
			}
			else if (v == 3) {
				entry.addTransition(new EpsilonTransition(dummy));
				entry.addTransition(new EpsilonTransition(starLoopEnd));
			}
			else {
				entry.addTransition(new EpsilonTransition(starStart));
				entry.addTransition(new EpsilonTransition(starLoopEnd));
			}
			starStart.addTransition(new EpsilonTransition(plusStart));
			if (v != 20) { // v == 20: plusStart has 0 transitions
				plusStart.addTransition(new EpsilonTransition(body));
			}
			body.addTransition(new AtomTransition(plusEnd, 'a'));
			plusEnd.addTransition(v == 21 ? new EpsilonTransition(dummy) : new EpsilonTransition(plusLoop));
			if (v == 22) {
				plusLoop.addTransition(new EpsilonTransition(plusStart)); // only 1 transition
			}
			else if (v == 23) {
				plusLoop.addTransition(new EpsilonTransition(dummy)); // transition(0) != plusStart
				plusLoop.addTransition(new EpsilonTransition(plusLoopEnd));
			}
			else if (v == 26) {
				plusLoop.addTransition(new EpsilonTransition(plusStart));
				plusLoop.addTransition(new EpsilonTransition(plusLoopEnd, 1)); // !isPlainEpsilon(t1)
			}
			else if (v == 27) {
				plusLoop.addTransition(new EpsilonTransition(plusStart));
				plusLoop.addTransition(new EpsilonTransition(dummy)); // !(t1.target instanceof LoopEndState)
			}
			else {
				plusLoop.addTransition(new EpsilonTransition(plusStart));
				plusLoop.addTransition(new EpsilonTransition(plusLoopEnd));
			}
			plusLoopEnd.addTransition(v == 28 ? new EpsilonTransition(dummy) : new EpsilonTransition(starEnd));
			starEnd.addTransition(v == 10 ? new EpsilonTransition(dummy) : new EpsilonTransition(starLoop));
			starLoop.addTransition(v == 11 ? new EpsilonTransition(dummy) : new EpsilonTransition(entry));
			starLoopEnd.addTransition(new EpsilonTransition(atn.ruleToStopState[0]));

			if (v == 6) {
				// v == 6 has starEnd.startState == null (valid!) -> add extra inDegree on plusLoop to test L194 & keep result 0
				atn.ruleToStartState[0].addTransition(new EpsilonTransition(plusLoop));
			}
			assertEquals("plus-in-star rejection variant " + v, 0, LexerQuantifierSimplifier.simplify(atn));
		}
	}

	@Test
	public void testInDegreeAndFinalPrecisionGuardBranches() {
		// 4. Remaining inDegree guards in trySimplifyPlusInStar (L194-196): plusStart, plusLoopEnd, starEnd, starLoop
		for (int targetSlot = 0; targetSlot < 4; targetSlot++) {
			ATN atn = newBaseLexerAtn(1);
			StarLoopEntryState entry = new StarLoopEntryState();
			StarBlockStartState starStart = new StarBlockStartState();
			BlockEndState starEnd = new BlockEndState();
			StarLoopbackState starLoop = new StarLoopbackState();
			LoopEndState starLoopEnd = new LoopEndState();
			PlusBlockStartState plusStart = new PlusBlockStartState();
			BlockEndState plusEnd = new BlockEndState();
			PlusLoopbackState plusLoop = new PlusLoopbackState();
			LoopEndState plusLoopEnd = new LoopEndState();
			BasicState body = new BasicState();
			for (ATNState st : new ATNState[] {
				entry, starStart, starEnd, starLoop, starLoopEnd,
				plusStart, plusEnd, plusLoop, plusLoopEnd, body
			}) {
				st.ruleIndex = 0;
				atn.addState(st);
			}
			entry.loopBackState = starLoop;
			starStart.endState = starEnd; starEnd.startState = starStart;
			starLoopEnd.loopBackState = starLoop;
			plusStart.endState = plusEnd; plusEnd.startState = null; // covers plusEnd.startState == null too
			plusStart.loopBackState = plusLoop;
			plusLoopEnd.loopBackState = plusLoop;

			atn.ruleToStartState[0].addTransition(new EpsilonTransition(entry));
			entry.addTransition(new EpsilonTransition(starStart));
			entry.addTransition(new EpsilonTransition(starLoopEnd));
			starStart.addTransition(new EpsilonTransition(plusStart));
			plusStart.addTransition(new EpsilonTransition(body));
			body.addTransition(new AtomTransition(plusEnd, 'a'));
			plusEnd.addTransition(new EpsilonTransition(plusLoop));
			plusLoop.addTransition(new EpsilonTransition(plusStart));
			plusLoop.addTransition(new EpsilonTransition(plusLoopEnd));
			plusLoopEnd.addTransition(new EpsilonTransition(starEnd));
			starEnd.addTransition(new EpsilonTransition(starLoop));
			starLoop.addTransition(new EpsilonTransition(entry));
			starLoopEnd.addTransition(new EpsilonTransition(atn.ruleToStopState[0]));

			ATNState extraTarget = targetSlot == 0 ? plusStart
				: targetSlot == 1 ? plusLoopEnd
				: targetSlot == 2 ? starEnd : starLoop;
			atn.ruleToStartState[0].addTransition(new EpsilonTransition(extraTarget));
			assertEquals("extra inDegree slot " + targetSlot, 0, LexerQuantifierSimplifier.simplify(atn));
		}

		// 5. Final precision branch closure:
		//    - L95/L100: single non-epsilon AtomTransition on starStart -> isPlainEpsilon returns false on non-EpsilonTransition
		//    - L132: e1 is precedence epsilon (!isPlainEpsilon(e1))
		//    - L200: edgesToPlusEnd == 0 (body of plusStart does not reach plusEnd)
		//    - L203: multi-alt (A|B)+ inside * where starStart already has decision >= 0
		//    - L223/L261/L265/L266: negative ruleIndex (-1) & fragment with null start/stop state
		//    - L325: unadded DecisionState (stateNumber == -1) in decisionToState during pruning
		ATN nonEpsAtn = newBaseLexerAtn(1);
		StarLoopEntryState neEntry = new StarLoopEntryState();
		StarBlockStartState neStar = new StarBlockStartState();
		BlockEndState neStarEnd = new BlockEndState();
		StarLoopbackState neLoop = new StarLoopbackState();
		LoopEndState neLoopEnd = new LoopEndState();
		PlusBlockStartState nePlus = new PlusBlockStartState();
		for (ATNState st : new ATNState[] { neEntry, neStar, neStarEnd, neLoop, neLoopEnd, nePlus }) {
			st.ruleIndex = 0; nonEpsAtn.addState(st);
		}
		neEntry.loopBackState = neLoop; neStar.endState = neStarEnd; neLoopEnd.loopBackState = neLoop;
		neEntry.addTransition(new EpsilonTransition(neStar));
		neEntry.addTransition(new EpsilonTransition(neLoopEnd));
		neStar.addTransition(new AtomTransition(nePlus, 'x')); // single non-epsilon transition -> L95 & L100!
		StarLoopEntryState precE1 = new StarLoopEntryState();
		precE1.ruleIndex = 0; precE1.loopBackState = neLoop; nonEpsAtn.addState(precE1);
		precE1.addTransition(new EpsilonTransition(neStar));
		precE1.addTransition(new EpsilonTransition(neLoopEnd, 1)); // !isPlainEpsilon(e1) -> L132!
		assertEquals(0, LexerQuantifierSimplifier.simplify(nonEpsAtn));

		// Multi-alt (A|B)+ inside * where starStart already has decision >= 0 (L203) & unadded decision in decisionToState (L325)
		ATN preDecAtn = newBaseLexerAtn(1);
		StarLoopEntryState pEntry = new StarLoopEntryState();
		StarBlockStartState pStar = new StarBlockStartState();
		BlockEndState pStarEnd = new BlockEndState();
		StarLoopbackState pStarLoop = new StarLoopbackState();
		LoopEndState pStarLoopEnd = new LoopEndState();
		PlusBlockStartState pPlus = new PlusBlockStartState();
		BlockEndState pPlusEnd = new BlockEndState();
		PlusLoopbackState pPlusLoop = new PlusLoopbackState();
		LoopEndState pPlusLoopEnd = new LoopEndState();
		BasicState b1 = new BasicState(); BasicState b2 = new BasicState();
		for (ATNState st : new ATNState[] {
			pEntry, pStar, pStarEnd, pStarLoop, pStarLoopEnd,
			pPlus, pPlusEnd, pPlusLoop, pPlusLoopEnd, b1, b2
		}) {
			st.ruleIndex = 0; preDecAtn.addState(st);
		}
		pEntry.loopBackState = pStarLoop; pStar.endState = pStarEnd; pStarEnd.startState = pStar;
		pStarLoopEnd.loopBackState = pStarLoop; pPlus.endState = pPlusEnd; pPlusEnd.startState = pPlus;
		pPlus.loopBackState = pPlusLoop; pPlusLoopEnd.loopBackState = pPlusLoop;
		preDecAtn.ruleToStartState[0].addTransition(new EpsilonTransition(pEntry));
		pEntry.addTransition(new EpsilonTransition(pStar));
		pEntry.addTransition(new EpsilonTransition(pStarLoopEnd));
		pStar.addTransition(new EpsilonTransition(pPlus));
		pPlus.addTransition(new EpsilonTransition(b1));
		pPlus.addTransition(new EpsilonTransition(b2));
		b1.addTransition(new AtomTransition(pPlusEnd, 'a'));
		b2.addTransition(new AtomTransition(pPlusEnd, 'b'));
		pPlusEnd.addTransition(new EpsilonTransition(pPlusLoop));
		pPlusLoop.addTransition(new EpsilonTransition(pPlus));
		pPlusLoop.addTransition(new EpsilonTransition(pPlusLoopEnd));
		pPlusLoopEnd.addTransition(new EpsilonTransition(pStarEnd));
		pStarEnd.addTransition(new EpsilonTransition(pStarLoop));
		pStarLoop.addTransition(new EpsilonTransition(pEntry));
		pStarLoopEnd.addTransition(new EpsilonTransition(preDecAtn.ruleToStopState[0]));
		preDecAtn.defineDecisionState(pEntry);
		preDecAtn.defineDecisionState(pStar); // already decision >= 0 -> L203!
		preDecAtn.defineDecisionState(pPlus);
		preDecAtn.defineDecisionState(pPlusLoop);
		BasicBlockStartState orphanDec = new BasicBlockStartState(); // stateNumber == -1 -> L325!
		preDecAtn.decisionToState.add(orphanDec);
		assertEquals(1, LexerQuantifierSimplifier.simplify(preDecAtn));

		// edgesToPlusEnd == 0 (L200) and negative ruleIndex / null fragment start & stop (L223, L261, L265, L266)
		for (int kind = 0; kind < 4; kind++) {
			ATN atn = newBaseLexerAtn(2);
			StarLoopEntryState entry = new StarLoopEntryState();
			StarBlockStartState starStart = new StarBlockStartState();
			BlockEndState starEnd = new BlockEndState();
			StarLoopbackState starLoop = new StarLoopbackState();
			LoopEndState starLoopEnd = new LoopEndState();
			PlusBlockStartState plusStart = new PlusBlockStartState();
			BlockEndState plusEnd = new BlockEndState();
			PlusLoopbackState plusLoop = new PlusLoopbackState();
			LoopEndState plusLoopEnd = new LoopEndState();
			BasicState body = new BasicState();
			int rIdx = (kind == 1) ? -1 : 0;
			for (ATNState st : new ATNState[] {
				entry, starStart, starEnd, starLoop, starLoopEnd,
				plusStart, plusEnd, plusLoop, plusLoopEnd, body
			}) {
				st.ruleIndex = rIdx; atn.addState(st);
			}
			entry.loopBackState = starLoop; starStart.endState = starEnd; starEnd.startState = starStart;
			starLoopEnd.loopBackState = starLoop; plusStart.endState = plusEnd; plusEnd.startState = plusStart;
			plusStart.loopBackState = plusLoop; plusLoopEnd.loopBackState = plusLoop;
			atn.ruleToStartState[0].addTransition(new EpsilonTransition(entry));
			entry.addTransition(new EpsilonTransition(starStart));
			entry.addTransition(new EpsilonTransition(starLoopEnd));
			starStart.addTransition(new EpsilonTransition(plusStart));
			plusStart.addTransition(new EpsilonTransition(body));
			if (kind == 0) {
				// body does not lead to plusEnd -> edgesToPlusEnd == 0 (L200)
			}
			else if (kind == 1) {
				// negative ruleIndex on state & RuleTransition (-1) -> L223 & L261!
				body.addTransition(new RuleTransition(atn.ruleToStartState[1], -1, 0, plusEnd));
			}
			else if (kind == 2) {
				// fragment rule 1 has null startState -> L266!
				RuleStartState fakeStart = new RuleStartState();
				fakeStart.ruleIndex = 1;
				atn.ruleToStartState[1] = null;
				body.addTransition(new RuleTransition(fakeStart, 1, 0, plusEnd));
			}
			else {
				// atn.ruleToStopState == null -> L265 & L266!
				atn.ruleToStopState = null;
				body.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, plusEnd));
			}
			plusEnd.addTransition(new EpsilonTransition(plusLoop));
			plusLoop.addTransition(new EpsilonTransition(plusStart));
			plusLoop.addTransition(new EpsilonTransition(plusLoopEnd));
			plusLoopEnd.addTransition(new EpsilonTransition(starEnd));
			starEnd.addTransition(new EpsilonTransition(starLoop));
			starLoop.addTransition(new EpsilonTransition(entry));
			starLoopEnd.addTransition(new EpsilonTransition(atn.ruleToStartState[0]));
			assertEquals("edge kind " + kind, 0, LexerQuantifierSimplifier.simplify(atn));
		}
	}

	@Test
	public void testIter4RemainingQuantifierSimplifierBranches() {
		// 1. L171: nested optional ((a)? )? where outerEnd loops back to outer OR outerEnd
		for (int selfKind = 0; selfKind < 2; selfKind++) {
			ATN atn = newBaseLexerAtn(1);
			BasicBlockStartState outer = new BasicBlockStartState();
			BlockEndState outerEnd = new BlockEndState();
			BasicBlockStartState inner = new BasicBlockStartState();
			BlockEndState innerEnd = new BlockEndState();
			BasicState body = new BasicState();
			for (ATNState st : new ATNState[] { outer, outerEnd, inner, innerEnd, body }) {
				st.ruleIndex = 0;
				atn.addState(st);
			}
			outer.endState = outerEnd; outerEnd.startState = outer;
			inner.endState = innerEnd; innerEnd.startState = inner;
			atn.ruleToStartState[0].addTransition(new EpsilonTransition(outer));
			outer.addTransition(new EpsilonTransition(inner));
			outer.addTransition(new EpsilonTransition(outerEnd));
			inner.addTransition(new EpsilonTransition(body));
			inner.addTransition(new EpsilonTransition(innerEnd));
			body.addTransition(new AtomTransition(innerEnd, 'a'));
			innerEnd.addTransition(new EpsilonTransition(outerEnd));
			outerEnd.addTransition(new EpsilonTransition(selfKind == 0 ? outer : outerEnd));
			atn.defineDecisionState(outer);
			atn.defineDecisionState(inner);
			assertEquals("self-looping outerEnd must not collapse", 0, LexerQuantifierSimplifier.simplify(atn));
		}

		// 2. L246 (next == null inside isPureGreedySubgraph) + L277 (tgt == null, stateNumber < 0, >= length)
		ATN nullTgtAtn = newBaseLexerAtn(1);
		BasicBlockStartState outer2 = new BasicBlockStartState();
		BlockEndState outerEnd2 = new BlockEndState();
		BasicBlockStartState inner2 = new BasicBlockStartState();
		BlockEndState innerEnd2 = new BlockEndState();
		BasicState body2 = new BasicState();
		for (ATNState st : new ATNState[] { outer2, outerEnd2, inner2, innerEnd2, body2 }) {
			st.ruleIndex = 0;
			nullTgtAtn.addState(st);
		}
		outer2.endState = outerEnd2; outerEnd2.startState = outer2;
		inner2.endState = innerEnd2; innerEnd2.startState = inner2;
		nullTgtAtn.ruleToStartState[0].addTransition(new EpsilonTransition(outer2));
		outer2.addTransition(new EpsilonTransition(inner2));
		outer2.addTransition(new EpsilonTransition(outerEnd2));
		inner2.addTransition(new EpsilonTransition(body2));
		inner2.addTransition(new EpsilonTransition(innerEnd2));
		EpsilonTransition nullTgtTr = new EpsilonTransition(innerEnd2);
		nullTgtTr.target = null;
		body2.addTransition(nullTgtTr); // transitionTarget == null -> L246 & L277!
		BasicState negTarget = new BasicState(); negTarget.stateNumber = -1;
		BasicState oobTarget = new BasicState(); oobTarget.stateNumber = 9999;
		BasicState dummyHolder = new BasicState(); dummyHolder.ruleIndex = 0; nullTgtAtn.addState(dummyHolder);
		dummyHolder.addTransition(new EpsilonTransition(negTarget));
		dummyHolder.addTransition(new EpsilonTransition(oobTarget));
		innerEnd2.addTransition(new EpsilonTransition(outerEnd2));
		outerEnd2.addTransition(new EpsilonTransition(nullTgtAtn.ruleToStopState[0]));
		nullTgtAtn.defineDecisionState(outer2);
		nullTgtAtn.defineDecisionState(inner2);
		assertEquals(0, LexerQuantifierSimplifier.simplify(nullTgtAtn));

		// 3. L325: pruneAndRenumberDecisions with null, stateNumber == -1, stateNumber >= states.size(), and states.get(sn) != d
		ATN pruneAtn = newBaseLexerAtn(1);
		BasicBlockStartState pOuter = new BasicBlockStartState();
		BlockEndState pOuterEnd = new BlockEndState();
		BasicBlockStartState pInner = new BasicBlockStartState();
		BlockEndState pInnerEnd = new BlockEndState();
		BasicState pBody = new BasicState();
		for (ATNState st : new ATNState[] { pOuter, pOuterEnd, pInner, pInnerEnd, pBody }) {
			st.ruleIndex = 0;
			pruneAtn.addState(st);
		}
		pOuter.endState = pOuterEnd; pOuterEnd.startState = pOuter;
		pInner.endState = pInnerEnd; pInnerEnd.startState = pInner;
		pruneAtn.ruleToStartState[0].addTransition(new EpsilonTransition(pOuter));
		pOuter.addTransition(new EpsilonTransition(pInner));
		pOuter.addTransition(new EpsilonTransition(pOuterEnd));
		pInner.addTransition(new EpsilonTransition(pBody));
		pInner.addTransition(new EpsilonTransition(pInnerEnd));
		pBody.addTransition(new AtomTransition(pInnerEnd, 'x'));
		pInnerEnd.addTransition(new EpsilonTransition(pOuterEnd));
		pOuterEnd.addTransition(new EpsilonTransition(pruneAtn.ruleToStopState[0]));
		pruneAtn.defineDecisionState(pOuter);
		pruneAtn.defineDecisionState(pInner);
		BasicBlockStartState oobDec = new BasicBlockStartState(); oobDec.stateNumber = 9999;
		BasicBlockStartState mismatchDec = new BasicBlockStartState(); mismatchDec.stateNumber = pBody.stateNumber;
		pruneAtn.decisionToState.add(null);
		pruneAtn.decisionToState.add(oobDec);
		pruneAtn.decisionToState.add(mismatchDec);
		assertEquals(1, LexerQuantifierSimplifier.simplify(pruneAtn));
		assertEquals(-1, oobDec.decision);
		assertEquals(-1, mismatchDec.decision);
	}
}
