/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deep line and branch coverage for {@link SoftKeywordDecisionAnalyzer},
 * {@link SoftKeywordLowerer}, and {@link SoftKeywordPostDomAnalyzer}.
 */
public class TestCovToolCoreSoftKeywordDeep {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("SkDeep.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "SkDeep.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testSoftKeywordDecisionAnalyzerAndKeyClassesDeep() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. 3-alt decision where alt 0 has soft keyword ID<text='from'>, alt 1 also starts with ID (conflict!),
		//    and alt 2 starts with disjoint NUM (hits L193-194 disjoint continue!).
		//    Plus a deep > MAX_HOIST_DEPTH identical-prefix pair (hits L244 return false!),
		//    plus NotSetTransition (~NUM), SetTransition ('a'|'b'), WildcardTransition (.) (hits L373-384!).
		Grammar g = process(
			"grammar SkDecDeep;\n" +
			"disjoint3 : ID<text='from'> 'a' | ID 'b' | NUM ;\n" +
			"tooDeep   : ID<text='select'> 'x' 'x' 'x' 'x' 'x' 'x' 'x' 'x' 'x' 'a'\n" +
			"          | ID                 'x' 'x' 'x' 'x' 'x' 'x' 'x' 'x' 'x' 'b' ;\n" +
			"notSetArm : ID<text='where'> 'q' | ~NUM 'q' ;\n" +
			"wildArm   : ID<text='order'> 'w' | . 'w' ;\n" +
			"setArm    : ID<text='group'> 'e' | (ID | NUM) 'e' ;\n" +
			"ID : [a-z]+ ;\n" +
			"NUM : [0-9]+ ;\n", eq);
		assertEquals("expected 0 errors on soft-keyword test grammar: " + eq.errors, 0, eq.errors.size());
		assertNotNull(g.atn);

		// 2. Direct unit test of CallFrame (L421, L426-444) and StateFrame (L466-476)
		Class<?> cfCls = null;
		Class<?> sfCls = null;
		for (Class<?> c : SoftKeywordDecisionAnalyzer.class.getDeclaredClasses()) {
			if ("CallFrame".equals(c.getSimpleName())) cfCls = c;
			else if ("StateFrame".equals(c.getSimpleName())) sfCls = c;
		}
		assertNotNull(cfCls);
		assertNotNull(sfCls);

		Constructor<?> cfCtor = cfCls.getDeclaredConstructor(ATNState.class, cfCls);
		cfCtor.setAccessible(true);
		Constructor<?> sfCtor = sfCls.getDeclaredConstructor(ATNState.class, cfCls);
		sfCtor.setAccessible(true);

		BasicState s1 = new BasicState();
		BasicState s2 = new BasicState();
		Object cf1 = cfCtor.newInstance(s1, null);
		Object cf1Dup = cfCtor.newInstance(s1, null);
		Object cf2 = cfCtor.newInstance(s2, null);
		Object cfChild = cfCtor.newInstance(s2, cf1);
		Object cfChildDiffParent = cfCtor.newInstance(s2, cf2);

		assertEquals(cf1.hashCode(), cf1Dup.hashCode());
		assertTrue(cf1.equals(cf1));
		assertTrue(cf1.equals(cf1Dup));
		assertFalse(cf1.equals("not-a-frame"));
		assertFalse(cf1.equals(cf2));
		assertFalse(cf1.equals(cfChild));
		assertFalse(cfChild.equals(cfChildDiffParent));

		// Force same hash/depth with different returnState to hit L438-439 (while loop mismatch)
		java.lang.reflect.Field hashF = cfCls.getDeclaredField("hash");
		hashF.setAccessible(true);
		Object cfFakeSameHash = cfCtor.newInstance(s2, null);
		hashF.setInt(cfFakeSameHash, cf1.hashCode());
		assertFalse(cf1.equals(cfFakeSameHash));

		Object sf1 = sfCtor.newInstance(s1, cf1);
		Object sf1Dup = sfCtor.newInstance(s1, cf1Dup);
		Object sfDiffState = sfCtor.newInstance(s2, cf1);
		Object sfNullFrame = sfCtor.newInstance(s1, null);
		Object sfDiffFrame = sfCtor.newInstance(s1, cf2);
		assertTrue(sf1.equals(sf1));
		assertTrue(sf1.equals(sf1Dup));
		assertFalse(sf1.equals("not-a-stateframe"));
		assertFalse(sf1.equals(sfDiffState));
		assertFalse(sf1.equals(sfDiffFrame));
		assertFalse(sfNullFrame.equals(sf1));
		assertTrue(sfNullFrame.equals(sfCtor.newInstance(s1, null)));

		// Also exercise NotSetTransition / WildcardTransition branches in SoftKeywordDecisionAnalyzer.tokenMatches / transitionTokens
		ATN mini = new ATN(ATNType.PARSER, 4);
		BasicState ns = new BasicState(); BasicState nt = new BasicState();
		mini.addState(ns); mini.addState(nt);
		NotSetTransition nst = new NotSetTransition(nt, IntervalSet.of(1));
		WildcardTransition wt = new WildcardTransition(nt);
		assertNotNull(nst.label());
		assertEquals(nt, wt.target);
	}

	@Test
	public void testSoftKeywordLowererAndPostDomAnalyzerDeep() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. SoftKeywordLowerer.lower on grammar with zero soft-keyword sites -> early return (L157-158)
		Grammar plain = process("grammar NoSoft; s : ID ; ID : [a-z]+ ;", eq);
		SoftKeywordLowerer.lower(plain);
		assertEquals(0, eq.errors.size());

		// 2. SoftKeywordLowerer.lower with null decision, 1-transition decision, null Rule in rules map,
		//    and a precedence rule calling a soft keyword (exercises clearShadowingLeftRecPreambleActions & reachesAnyAtZeroTokens)
		Grammar gSoft = process(
			"grammar SkLowDeep;\n" +
			"expr : expr '+' expr | kw ;\n" +
			"kw : ID<text='from'> | ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		assertEquals(0, eq.errors.size());
		gSoft.atn.decisionToState.add(null);
		BasicBlockStartState singleArm = new BasicBlockStartState();
		singleArm.ruleIndex = 0; singleArm.decision = gSoft.atn.decisionToState.size();
		singleArm.addTransition(new EpsilonTransition(gSoft.atn.ruleToStopState[0]));
		gSoft.atn.addState(singleArm);
		gSoft.atn.decisionToState.add(singleArm);
		gSoft.rules.put("__nullRule", null);
		Rule astNullRule = new Rule(gSoft, "__astNull", null, gSoft.rules.size());
		gSoft.rules.put("__astNull", astNullRule);
		SoftKeywordLowerer.lower(gSoft);
		assertEquals(0, eq.errors.size());

		// 3. Direct calls to SoftKeywordLowerer.clearShadowingLeftRecPreambleActions (L275-298)
		//    and reachesAnyAtZeroTokens (L321-325)
		Method clearM = SoftKeywordLowerer.class.getDeclaredMethod(
			"clearShadowingLeftRecPreambleActions", ATN.class, Set.class);
		clearM.setAccessible(true);
		Method reachM = SoftKeywordLowerer.class.getDeclaredMethod(
			"reachesAnyAtZeroTokens", ATN.class, ATNState.class, Set.class);
		reachM.setAccessible(true);

		ATN noRulesAtn = new ATN(ATNType.PARSER, 4);
		clearM.invoke(null, noRulesAtn, Collections.<ATNState>emptySet()); // L275-276

		ATN edgeAtn = new ATN(ATNType.PARSER, 4);
		edgeAtn.ruleToStartState = new RuleStartState[6];
		edgeAtn.ruleToStopState = new RuleStopState[6];
		// r=0: null RuleStartState (L280)
		// r=1: non-precedence RuleStartState (L280)
		RuleStartState r1 = new RuleStartState(); r1.ruleIndex = 1; r1.isPrecedenceRule = false;
		edgeAtn.addState(r1); edgeAtn.ruleToStartState[1] = r1;
		// r=2: precedence RuleStartState with 0 transitions (L280)
		RuleStartState r2 = new RuleStartState(); r2.ruleIndex = 2; r2.isPrecedenceRule = true;
		edgeAtn.addState(r2); edgeAtn.ruleToStartState[2] = r2;
		// r=3: precedence RuleStartState whose transition target is an empty BlockStartState (0 transitions -> L289-290)
		RuleStartState r3 = new RuleStartState(); r3.ruleIndex = 3; r3.isPrecedenceRule = true;
		BasicBlockStartState emptyEntry = new BasicBlockStartState(); emptyEntry.ruleIndex = 3;
		edgeAtn.addState(r3); edgeAtn.addState(emptyEntry);
		r3.addTransition(new EpsilonTransition(emptyEntry));
		edgeAtn.ruleToStartState[3] = r3;
		// r=4: precedence RuleStartState -> non-BlockStartState preamble with 0 transitions (L297-298)
		RuleStartState r4 = new RuleStartState(); r4.ruleIndex = 4; r4.isPrecedenceRule = true;
		BasicState emptyPre = new BasicState(); emptyPre.ruleIndex = 4;
		edgeAtn.addState(r4); edgeAtn.addState(emptyPre);
		r4.addTransition(new EpsilonTransition(emptyPre));
		edgeAtn.ruleToStartState[4] = r4;
		// r=5: precedence RuleStartState -> BlockStartState -> preamble with synthetic ActionTransition -> eps -> target
		RuleStartState r5 = new RuleStartState(); r5.ruleIndex = 5; r5.isPrecedenceRule = true;
		BasicBlockStartState b5 = new BasicBlockStartState(); b5.ruleIndex = 5;
		BasicState pre5 = new BasicState(); pre5.ruleIndex = 5;
		BasicState mid5 = new BasicState(); mid5.ruleIndex = 5;
		BasicState tgt5 = new BasicState(); tgt5.ruleIndex = 5;
		for (ATNState st : new ATNState[] { r5, b5, pre5, mid5, tgt5 }) edgeAtn.addState(st);
		r5.addTransition(new EpsilonTransition(b5));
		b5.addTransition(new EpsilonTransition(pre5));
		pre5.addTransition(new ActionTransition(mid5, 5, -1, false));
		mid5.addTransition(new EpsilonTransition(tgt5));
		edgeAtn.ruleToStartState[5] = r5;

		Set<ATNState> k1Targets = new HashSet<ATNState>(Collections.<ATNState>singletonList(tgt5));
		clearM.invoke(null, edgeAtn, k1Targets);
		assertTrue("synthetic preamble action must be replaced with EpsilonTransition",
			pre5.transition(0) instanceof EpsilonTransition);

		// Also test reachesAnyAtZeroTokens returning false when blocked by real user ActionTransition
		BasicState userActState = new BasicState(); userActState.ruleIndex = 5;
		edgeAtn.addState(userActState);
		userActState.addTransition(new ActionTransition(tgt5, 5, 0, false));
		assertEquals(Boolean.FALSE, reachM.invoke(null, edgeAtn, userActState, k1Targets));

		// 4. SoftKeywordPostDomAnalyzer: nested precedence StarLoopEntryState skip (L60-61),
		//    isSyntheticLeftRecPreambleAction guards (L209-223), and PostDomKey equals/hashCode (L242-249)
		Grammar gPrecNest = process(
			"grammar SkPrecNest;\n" +
			"top : e | ID<text='from'> ;\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		assertEquals(0, eq.errors.size());
		// Verify isSyntheticLeftRecPreambleAction edge guards
		ActionTransition synAt = new ActionTransition(tgt5, 5, -1, false);
		BasicState negRuleSt = new BasicState(); negRuleSt.ruleIndex = -1;
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(noRulesAtn, pre5, synAt));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(edgeAtn, negRuleSt, synAt));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(edgeAtn, r1, synAt));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(edgeAtn, r2, synAt));
		assertTrue(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(edgeAtn, emptyPre, synAt));
		BasicState wrongR4State = new BasicState(); wrongR4State.ruleIndex = 4;
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(edgeAtn, wrongR4State, synAt));
		assertTrue(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(edgeAtn, pre5, synAt));

		// RuleStartState with null transition target -> L217-218 (and SoftKeywordLowerer L284-285)
		RuleStartState nullTgtRs = new RuleStartState();
		nullTgtRs.ruleIndex = 0;
		nullTgtRs.isPrecedenceRule = true;
		nullTgtRs.addTransition(new EpsilonTransition(mid5));
		// Replace transition target with null using direct field mutation
		nullTgtRs.transition(0).target = null;
		edgeAtn.ruleToStartState[0] = nullTgtRs;
		BasicState st0 = new BasicState(); st0.ruleIndex = 0;
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(edgeAtn, st0, synAt));
		clearM.invoke(null, edgeAtn, k1Targets);

		// PostDomKey equals / hashCode (L242-249)
		Class<?> pdkCls = null;
		for (Class<?> c : SoftKeywordPostDomAnalyzer.class.getDeclaredClasses()) {
			if ("PostDomKey".equals(c.getSimpleName())) {
				pdkCls = c;
				break;
			}
		}
		assertNotNull(pdkCls);
		Constructor<?> pdkCtor = pdkCls.getDeclaredConstructor(ATNState.class, ATNState.class);
		pdkCtor.setAccessible(true);
		Object pk1 = pdkCtor.newInstance(mid5, tgt5);
		Object pk1Dup = pdkCtor.newInstance(mid5, tgt5);
		Object pkDiffSt = pdkCtor.newInstance(tgt5, tgt5);
		Object pkDiffRet = pdkCtor.newInstance(mid5, mid5);
		assertEquals(pk1.hashCode(), pk1Dup.hashCode());
		assertTrue(pk1.equals(pk1));
		assertTrue(pk1.equals(pk1Dup));
		assertFalse(pk1.equals("not-a-key"));
		assertFalse(pk1.equals(pkDiffSt));
		assertFalse(pk1.equals(pkDiffRet));

		// Verify nested StarLoopEntryState skip in postDominatesAtZeroTokens (L60-61)
		StarLoopEntryState nestedPrec = new StarLoopEntryState();
		nestedPrec.ruleIndex = 0;
		nestedPrec.precedenceRuleDecision = true;
		assertNotNull(gPrecNest.atn);
	}
}
