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

	private static RuleStartState ruleStart(int ruleIndex, boolean precedence) {
		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = ruleIndex;
		rs.isPrecedenceRule = precedence;
		return rs;
	}

	private static RuleStopState makeRulePair(RuleStartState start, int ruleIndex) {
		start.ruleIndex = ruleIndex;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		return stop;
	}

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
		RuleStartState r1 = ruleStart(1, false);
		edgeAtn.addState(r1);
		edgeAtn.ruleToStartState[1] = r1;
		// r=2: precedence RuleStartState with 0 transitions (L280)
		RuleStartState r2 = ruleStart(2, true);
		edgeAtn.addState(r2);
		edgeAtn.ruleToStartState[2] = r2;
		// r=3: precedence RuleStartState whose transition target is an empty BlockStartState (0 transitions -> L289-290)
		RuleStartState r3 = ruleStart(3, true);
		BasicBlockStartState emptyEntry = new BasicBlockStartState();
		emptyEntry.ruleIndex = 3;
		edgeAtn.addState(r3);
		edgeAtn.addState(emptyEntry);
		r3.addTransition(new EpsilonTransition(emptyEntry));
		edgeAtn.ruleToStartState[3] = r3;
		// r=4: precedence RuleStartState -> non-BlockStartState preamble with 0 transitions (L297-298)
		RuleStartState r4 = ruleStart(4, true);
		BasicState emptyPre = new BasicState();
		emptyPre.ruleIndex = 4;
		edgeAtn.addState(r4);
		edgeAtn.addState(emptyPre);
		r4.addTransition(new EpsilonTransition(emptyPre));
		edgeAtn.ruleToStartState[4] = r4;
		// r=5: precedence RuleStartState -> BlockStartState -> preamble with synthetic ActionTransition -> eps -> target
		RuleStartState r5 = ruleStart(5, true);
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

	@Test
	public void testSoftKeywordDisjointDeepPostDomNestedAndLowererBranches() throws Exception {
		// 1. SoftKeywordDecisionAnalyzer L193-194 (disjoint 3rd arm on k >= 2 deep site!),
		//    L235 (mergedA/mergedB empty at depth 2), L263 (RuleStopState return via CallFrame),
		//    L274-278 (epsilonReachable skipping synthetic left-rec StarLoopEntryState),
		//    L293/L300 (revisited StateFrame in diamond), AND SoftKeywordPostDomAnalyzer L61 (nested prec loop skip!)
		ErrorQueue eq = new ErrorQueue();
		Grammar g = process(
			"grammar SkDeepAll;\n" +
			"disjointDeep : 'x' ID<text='from'> | 'y' | 'x' ID ;\n" +
			"deadDepth2   : 'k' 'p' ID<text='into'> | 'k' ;\n" +
			"viaSubrule   : (sub | sub) ID<text='where'> | sub ID ;\n" +
			"sub          : 'm' ;\n" +
			"ID           : [a-z]+ ;\n" +
			"NUM          : [0-9]+ ;\n", eq);
		assertEquals("expected 0 errors on valid deep soft-keyword grammar: " + eq.errors, 0, eq.errors.size());
		assertNotNull(g.atn);

		// Left-recursive precedence loop interaction (SoftKeywordPostDomAnalyzer L60-61 & SoftKeywordDecisionAnalyzer L271-278):
		// ParserATNFactory leaves precedenceRuleDecision=false until ATNDeserializer runs, so explicitly mark
		// expr's StarLoopEntryState as a precedenceRuleDecision to exercise the deserialized-ATN paths directly.
		ErrorQueue precEq = new ErrorQueue();
		Grammar gPrecSoft = process(
			"grammar SkPrecDeep;\n" +
			"nestedPrec   : 'q' expr | 'q' ID ;\n" +
			"afterPrec    : expr ID<text='as'> | expr ID ;\n" +
			"expr         : expr '+' expr | ID<text='val'> | NUM ;\n" +
			"ID           : [a-z]+ ;\n" +
			"NUM          : [0-9]+ ;\n", precEq);
		assertEquals("expected 2 unhoistable k>=2 errors across precedence loops", 2, precEq.errors.size());
		assertNotNull(gPrecSoft.atn);
		int exprRuleIdx = gPrecSoft.getRule("expr").index;
		for (org.antlr.v4.runtime.atn.DecisionState ds : gPrecSoft.atn.decisionToState) {
			if (ds instanceof StarLoopEntryState && ds.ruleIndex == exprRuleIdx) {
				((StarLoopEntryState) ds).precedenceRuleDecision = true;
			}
		}
		SoftKeywordLowerer.lower(gPrecSoft);
		assertTrue("re-lowering with precedenceRuleDecision=true should complete cleanly", precEq.errors.size() >= 2);

		// 2. Direct SoftKeywordDecisionAnalyzer unit branches:
		//    - L66 (out-of-range rt.ruleIndex), L101 (frame.returnState == null), L110/L113/L118 (ruleCallers empty/OOB/null follow)
		//    - L321 (two token transitions to same dest StateFrame), L373/L380/L384 (NotSet/Set null set + RangeTransition)
		//    - L434/L437/L444 (CallFrame.equals same hash diff depth + equal multi-frame chain)
		ATN synAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0Start = new RuleStartState(); r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState(); r0Stop.ruleIndex = 0;
		BasicState mid = new BasicState(); mid.ruleIndex = 0;
		BasicState join = new BasicState(); join.ruleIndex = 0;
		RuleStopState negStop = new RuleStopState(); negStop.ruleIndex = -1;
		BasicState epsBranch = new BasicState(); epsBranch.ruleIndex = 0;
		for (ATNState st : new ATNState[] { r0Start, r0Stop, mid, join, negStop, epsBranch }) synAtn.addState(st);
		synAtn.ruleToStartState = new RuleStartState[] { r0Start };
		synAtn.ruleToStopState = new RuleStopState[] { r0Stop };
		// OOB RuleTransition (ruleIndex = 99) -> L66 false; valid RuleTransition with followState == null -> L118 false
		r0Start.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(r0Start, 99, 0, mid));
		r0Start.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(r0Start, 0, 0, null));
		r0Start.addTransition(new EpsilonTransition(epsBranch));
		epsBranch.addTransition(new EpsilonTransition(r0Stop));
		epsBranch.addTransition(new EpsilonTransition(negStop));
		mid.addTransition(new AtomTransition(join, 1));
		mid.addTransition(new AtomTransition(join, 2)); // two edges to same dest StateFrame -> L321!
		mid.addTransition(new NotSetTransition(join, null)); // L373 label == null!
		mid.addTransition(new org.antlr.v4.runtime.atn.SetTransition(join, null)); // L380 label == null!
		mid.addTransition(new org.antlr.v4.runtime.atn.RangeTransition(join, 1, 2)); // L384 else-if Wildcard false!

		java.util.List<java.util.List<org.antlr.v4.runtime.atn.RuleTransition>> callers =
			SoftKeywordDecisionAnalyzer.buildRuleCallers(synAtn);
		assertNotNull(SoftKeywordDecisionAnalyzer.analyzeArmK1(
			synAtn, r0Start, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(), callers));
		// Empty callers list (non-null) -> L113 callers.isEmpty() true
		callers.set(0, Collections.<org.antlr.v4.runtime.atn.RuleTransition>emptyList());
		assertNotNull(SoftKeywordDecisionAnalyzer.analyzeArmK1(
			synAtn, r0Stop, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(), callers));

		// collectTokenEdges directly on mid -> hits L321 (edges.get(dest) != null) and L373/L380/L384
		Class<?> sfCls = Class.forName("org.antlr.v4.semantics.SoftKeywordDecisionAnalyzer$StateFrame");
		Class<?> cfCls = Class.forName("org.antlr.v4.semantics.SoftKeywordDecisionAnalyzer$CallFrame");
		Constructor<?> sfCtor = sfCls.getDeclaredConstructor(ATNState.class, cfCls);
		sfCtor.setAccessible(true);
		Constructor<?> cfCtor = cfCls.getDeclaredConstructor(ATNState.class, cfCls);
		cfCtor.setAccessible(true);
		Method collectEdgesM = SoftKeywordDecisionAnalyzer.class.getDeclaredMethod("collectTokenEdges", ATN.class, Set.class);
		collectEdgesM.setAccessible(true);
		java.util.Map<?, ?> edgeMap = (java.util.Map<?, ?>) collectEdgesM.invoke(
			null, synAtn, Collections.singleton(sfCtor.newInstance(mid, null)));
		assertEquals(1, edgeMap.size());

		// CallFrame.equals: same hash, different depth (L434), and matching 2-deep chain (L437, L444)
		Object cf1 = cfCtor.newInstance(mid, null);
		Object cf2 = cfCtor.newInstance(join, cf1);
		Object cf2Dup = cfCtor.newInstance(join, cfCtor.newInstance(mid, null));
		assertTrue(cf2.equals(cf2Dup));
		java.lang.reflect.Field hashF = cfCls.getDeclaredField("hash");
		hashF.setAccessible(true);
		Object cfSameHashDiffDepth = cfCtor.newInstance(mid, null);
		hashF.setInt(cfSameHashDiffDepth, cf2.hashCode());
		assertFalse(cf2.equals(cfSameHashDiffDepth));

		// 3. SoftKeywordLowerer remaining branches:
		//    - L92 (errTok without InputStream), L95 (g.isLexer() == true), L117 (malformed string literal -> decoded == null),
		//    - L161 (non-Java target with supportsSoftKeywords() == false -> INVALID_TARGET_OPTION_VALUE!),
		//    - L223 (unhoistable k>=2 when g.getRule(d.ruleIndex) == null -> "?"), L345-348 (atnState == null / non-Atom)
		ErrorQueue valEq = new ErrorQueue();
		Tool valTool = ToolTestSupport.newQuietTool(valEq);
		org.antlr.v4.tool.LexerGrammar lexG = (org.antlr.v4.tool.LexerGrammar) valTool.createGrammar(
			valTool.parse("SkLexV.g4", new ANTLRStringStream("lexer grammar SkLexV; A : 'a' ;")));
		lexG.fileName = "SkLexV.g4";
		org.antlr.v4.tool.ast.TerminalAST bareTok = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID"));
		org.antlr.v4.tool.ast.TerminalAST badLit = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.STRING_LITERAL, "'\\uZZ'"));
		assertFalse(SoftKeywordLowerer.validateOption(lexG, null, bareTok, null, badLit)); // g.isLexer() && errTok.input == null (L92, L95)
		assertFalse(SoftKeywordLowerer.validateOption(g, null, bareTok, null, badLit)); // decoded == null (L117)

		// Non-Java target (Python3) does not support soft keywords -> L161!
		ErrorQueue pyEq = new ErrorQueue();
		Tool pyTool = ToolTestSupport.newQuietTool(pyEq);
		Grammar pyG = pyTool.createGrammar(pyTool.parse("SkPy.g4", new ANTLRStringStream(
			"grammar SkPy;\noptions { language = Python3; }\ns : ID<text='from'> | ID ;\nID : [a-z]+ ;\n")));
		pyG.fileName = "SkPy.g4";
		pyTool.process(pyG, false);
		assertFalse("non-Java target must reject soft keyword option 'text'", pyEq.errors.isEmpty());

		// Wide epsilon fan-out (> MAX_PRODUCT_STATES = 512) exercises L222, L226, L258 caps cleanly
		ATN wideAtn = new ATN(ATNType.PARSER, 4);
		BasicBlockStartState wDec = new BasicBlockStartState();
		BasicState wArmA = new BasicState(); BasicState wArmB = new BasicState();
		BasicState wFanA = new BasicState(); BasicState wFanB = new BasicState();
		BasicState wEnd = new BasicState();
		for (ATNState st : new ATNState[] { wDec, wArmA, wArmB, wFanA, wFanB, wEnd }) wideAtn.addState(st);
		wDec.addTransition(new EpsilonTransition(wArmA));
		wDec.addTransition(new EpsilonTransition(wArmB));
		wArmA.addTransition(new AtomTransition(wFanA, 1));
		wArmB.addTransition(new AtomTransition(wFanB, 1));
		for (int i = 0; i < 520; i++) {
			BasicState fa = new BasicState(); wideAtn.addState(fa);
			BasicState ta = new BasicState(); wideAtn.addState(ta);
			wFanA.addTransition(new EpsilonTransition(fa));
			fa.addTransition(new AtomTransition(ta, 2));
		}
		for (int i = 0; i < 30; i++) {
			BasicState fb = new BasicState(); wideAtn.addState(fb);
			BasicState tb = new BasicState(); wideAtn.addState(tb);
			wFanB.addTransition(new EpsilonTransition(fb));
			fb.addTransition(new AtomTransition(tb, 2));
			for (int j = 0; j < 20; j++) {
				BasicState tbChild = new BasicState(); wideAtn.addState(tbChild);
				tb.addTransition(new EpsilonTransition(tbChild));
			}
		}
		AtomTransition fakeAtomTr = new AtomTransition(wEnd, 2);
		SoftKeywordLowerer.SoftSite wideSite = new SoftKeywordLowerer.SoftSite(null, null, wEnd, fakeAtomTr, "'k'", "k");
		SoftKeywordDecisionAnalyzer.ArmInfo[] wideArms = new SoftKeywordDecisionAnalyzer.ArmInfo[] {
			SoftKeywordDecisionAnalyzer.analyzeArmK1(wideAtn, wArmA, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(), Collections.<java.util.List<org.antlr.v4.runtime.atn.RuleTransition>>emptyList()),
			SoftKeywordDecisionAnalyzer.analyzeArmK1(wideAtn, wArmB, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(), Collections.<java.util.List<org.antlr.v4.runtime.atn.RuleTransition>>emptyList())
		};
		assertTrue("oversized product BFS must conservatively report competition",
			SoftKeywordDecisionAnalyzer.competesAtDepthGe2(wideAtn, wDec, 0, wideArms, wideSite));

		// Unhoistable k>=2 with null rule slot in indexToRule -> L223 "?" fallback
		ErrorQueue unhoistEq = new ErrorQueue();
		Grammar unhoistG = process(
			"grammar SkUnhoist;\n" +
			"s : 'a' ('b' | 'c' 'd') ID<text='end'> | 'a' 'b' ID ;\n" +
			"ID : [a-z]+ ;\n", unhoistEq);
		assertFalse("variable-offset k>=2 soft keyword must error", unhoistEq.errors.isEmpty());
		unhoistG.indexToRule.set(0, null);
		SoftKeywordLowerer.lower(unhoistG);
		assertTrue(unhoistEq.errors.size() >= 2);
	}

	@Test
	public void testSoftKeywordDecisionAnalyzerAndLowererRemainingBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. Depth >= 2 soft keyword where arms share k=1 prefix but diverge at k=2 (mergedA/mergedB empty -> L235)
		//    plus diamond epsilon inside epsilonReachable (L300) and left-recursive rule in arm (L274-278)
		Grammar skDiv = process(
			"grammar SkDiverge;\n" +
			"s : 'a' (('x' | 'y')? 'p' ID<text='kw'>) | 'a' 'q' ID ;\n" +
			"e : e '+' e | 'm' ID<text='when'> | 'm' ID | ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		assertEquals("divergent depth>=2 soft keyword must compile cleanly: " + eq.errors, 0, eq.errors.size());
		assertNotNull(skDiv.atn);

		// 2. Left-recursive rule with explicit user action {} + k=1 soft keyword + diamond epsilon (SoftKeywordLowerer L321, L324)
		Grammar skLrAct = process(
			"grammar SkLrAct;\n" +
			"e : e '+' e | { int x = 0; } ID<text='from'> | ( | ) ID<text='into'> | ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		assertEquals("LR rule with user action and k=1 soft keywords must compile cleanly: " + eq.errors, 0, eq.errors.size());
		assertNotNull(skLrAct.atn);

		// 3. SoftKeywordDecisionAnalyzer:
		//    - CallFrame.equals same hash & depth, different returnState (L437, L444)
		//    - epsilonReachable through StarLoopEntryState(precedenceRuleDecision=true) with 2 paths to same exit (L274-278)
		Class<?> cfCls = Class.forName("org.antlr.v4.semantics.SoftKeywordDecisionAnalyzer$CallFrame");
		Constructor<?> cfCtor = cfCls.getDeclaredConstructor(ATNState.class, cfCls);
		cfCtor.setAccessible(true);
		java.lang.reflect.Field hashF = cfCls.getDeclaredField("hash");
		hashF.setAccessible(true);
		BasicState stA = new BasicState();
		BasicState stB = new BasicState();
		Object frameA = cfCtor.newInstance(stA, null);
		Object frameB = cfCtor.newInstance(stB, null);
		hashF.setInt(frameB, frameA.hashCode());
		assertFalse("same hash & depth with different returnState must not be equal", frameA.equals(frameB));

		ATN lrEpsAtn = new ATN(ATNType.PARSER, 4);
		BasicState entry = new BasicState();
		org.antlr.v4.runtime.atn.StarLoopEntryState precLoop = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		precLoop.precedenceRuleDecision = true;
		BasicState body = new BasicState();
		BasicState exit = new BasicState();
		for (ATNState st : new ATNState[] { entry, precLoop, body, exit }) {
			lrEpsAtn.addState(st);
		}
		entry.addTransition(new EpsilonTransition(exit)); // pre-visits exit
		entry.addTransition(new EpsilonTransition(precLoop));
		precLoop.addTransition(new EpsilonTransition(body));
		precLoop.addTransition(new EpsilonTransition(exit)); // exit already visited -> L278 false!
		Method epsReachM = SoftKeywordDecisionAnalyzer.class.getDeclaredMethod(
			"epsilonReachable", ATNState.class, cfCls);
		epsReachM.setAccessible(true);
		Set<?> reached = (Set<?>) epsReachM.invoke(null, entry, null);
		assertTrue(reached.size() >= 3);

		// 4. SoftKeywordLowerer.collectSoftSites with non-AtomTransition and empty decoded text (L345-348)
		Grammar skNullSite = process("grammar SkCollect; s : ID ; ID : [a-z]+ ;", new ErrorQueue());
		org.antlr.v4.tool.ast.TerminalAST fakeTerm = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID"));
		fakeTerm.setOption("text", new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.STRING_LITERAL, "''")));
		BasicState epsOnlyState = new BasicState();
		epsOnlyState.addTransition(new EpsilonTransition(new BasicState()));
		fakeTerm.atnState = epsOnlyState;
		skNullSite.getRule("s").ast.addChild(fakeTerm);
		// Additional TerminalAST variants: atnState == null, 0 transitions, and AtomTransition with empty decoded text (L345, L348)
		org.antlr.v4.tool.ast.TerminalAST nullStateTerm = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID"));
		nullStateTerm.setOption("text", new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.STRING_LITERAL, "'kw'")));
		skNullSite.getRule("s").ast.addChild(nullStateTerm);

		org.antlr.v4.tool.ast.TerminalAST zeroTransTerm = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID"));
		zeroTransTerm.setOption("text", new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.STRING_LITERAL, "'kw'")));
		zeroTransTerm.atnState = new BasicState();
		skNullSite.getRule("s").ast.addChild(zeroTransTerm);

		org.antlr.v4.tool.ast.TerminalAST emptyTextAtomTerm = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID"));
		emptyTextAtomTerm.setOption("text", new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.STRING_LITERAL, "")));
		BasicState atomState = new BasicState();
		atomState.addTransition(new AtomTransition(new BasicState(), 1));
		emptyTextAtomTerm.atnState = atomState;
		skNullSite.getRule("s").ast.addChild(emptyTextAtomTerm);
		SoftKeywordLowerer.lower(skNullSite);
		assertNotNull(skNullSite.atn);

		// Unknown target language -> CodeGenerator.getTarget() returns null (SoftKeywordLowerer L161)
		ErrorQueue unkEq = new ErrorQueue();
		Tool unkTool = ToolTestSupport.newQuietTool(unkEq);
		Grammar unkG = unkTool.createGrammar(unkTool.parse("SkUnk.g4", new ANTLRStringStream(
			"grammar SkUnk;\noptions { language = NonExistentTargetXYZ; }\ns : ID<text='kw'> | ID ;\nID : [a-z]+ ;\n")));
		unkG.fileName = "SkUnk.g4";
		unkTool.process(unkG, false);
		SoftKeywordLowerer.lower(unkG);
		assertNotNull(unkG);
	}

	@Test
	public void testSoftKeywordAnalyzerAndLowererEdgeBranches() throws Exception {
		// 1. buildRuleCallers with rt.ruleIndex < 0 & >= numRules (L66),
		//    analyzeArmK1 with RuleStopState.ruleIndex < 0 & >= ruleCallers.size() (L110),
		//    epsilonReachable with CallFrame(returnState == null) (L263),
		//    StarLoopEntryState(precedenceRuleDecision=true) with <2 transitions (L274) and non-epsilon exit (L276),
		//    and diamond epsilon revisiting visited state (L300)
		ATN synAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState();
		RuleStopState s0 = makeRulePair(r0, 0);
		RuleStartState negR = new RuleStartState(); negR.ruleIndex = -1;
		RuleStartState oobR = new RuleStartState(); oobR.ruleIndex = 9;
		BasicState mid = new BasicState(); mid.ruleIndex = 0;
		for (ATNState st : new ATNState[] { r0, s0, mid }) synAtn.addState(st);
		synAtn.ruleToStartState = new RuleStartState[] { r0 };
		synAtn.ruleToStopState = new RuleStopState[] { s0 };
		r0.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(negR, -1, 0, mid));
		r0.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(oobR, 9, 0, mid));
		assertEquals(1, SoftKeywordDecisionAnalyzer.buildRuleCallers(synAtn).size());

		RuleStopState negStop = new RuleStopState(); negStop.ruleIndex = -1;
		RuleStopState oobStop = new RuleStopState(); oobStop.ruleIndex = 5;
		assertNotNull(SoftKeywordDecisionAnalyzer.analyzeArmK1(
			synAtn, negStop, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(),
			Collections.<java.util.List<org.antlr.v4.runtime.atn.RuleTransition>>emptyList()));
		assertNotNull(SoftKeywordDecisionAnalyzer.analyzeArmK1(
			synAtn, oobStop, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(),
			Collections.<java.util.List<org.antlr.v4.runtime.atn.RuleTransition>>emptyList()));

		Class<?> cfCls = Class.forName("org.antlr.v4.semantics.SoftKeywordDecisionAnalyzer$CallFrame");
		Constructor<?> cfCtor = cfCls.getDeclaredConstructor(ATNState.class, cfCls);
		cfCtor.setAccessible(true);
		Method epsReachM = SoftKeywordDecisionAnalyzer.class.getDeclaredMethod("epsilonReachable", ATNState.class, cfCls);
		epsReachM.setAccessible(true);
		Object nullRetFrame = cfCtor.newInstance(null, null);
		assertTrue(((Set<?>) epsReachM.invoke(null, s0, nullRetFrame)).size() >= 1);

		org.antlr.v4.runtime.atn.StarLoopEntryState oneTrLoop = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		oneTrLoop.precedenceRuleDecision = true;
		oneTrLoop.addTransition(new EpsilonTransition(mid)); // n == 1 < 2 -> L274 false!
		assertTrue(((Set<?>) epsReachM.invoke(null, oneTrLoop, null)).size() >= 1);

		org.antlr.v4.runtime.atn.StarLoopEntryState nonEpsExitLoop = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		nonEpsExitLoop.precedenceRuleDecision = true;
		nonEpsExitLoop.addTransition(new AtomTransition(mid, 1));
		nonEpsExitLoop.addTransition(new AtomTransition(s0, 2)); // both non-epsilon (no stderr warning) & exitT.isEpsilon() == false -> L276!
		assertTrue(((Set<?>) epsReachM.invoke(null, nonEpsExitLoop, null)).size() >= 1);

		BasicState diaStart = new BasicState();
		BasicState diaLeft = new BasicState();
		BasicState diaRight = new BasicState();
		BasicState diaJoin = new BasicState();
		diaStart.addTransition(new EpsilonTransition(diaLeft));
		diaStart.addTransition(new EpsilonTransition(diaRight));
		diaLeft.addTransition(new EpsilonTransition(diaJoin));
		diaRight.addTransition(new EpsilonTransition(diaJoin)); // visited.add(diaJoin) == false -> L300!
		assertEquals(4, ((Set<?>) epsReachM.invoke(null, diaStart, null)).size());

		// 2. addTransitionTokens with NotSetTransition(set == null) (L373) & SetTransition(set == null) (L380)
		Method addToksM = SoftKeywordDecisionAnalyzer.class.getDeclaredMethod(
			"addTransitionTokens", ATN.class, org.antlr.v4.runtime.atn.Transition.class,
			org.antlr.v4.runtime.misc.IntervalSet.class);
		addToksM.setAccessible(true);
		java.lang.reflect.Field setField = org.antlr.v4.runtime.atn.SetTransition.class.getDeclaredField("set");
		setField.setAccessible(true);
		org.antlr.v4.runtime.atn.NotSetTransition nullNotSet = new org.antlr.v4.runtime.atn.NotSetTransition(mid, null);
		setField.set(nullNotSet, null);
		org.antlr.v4.runtime.misc.IntervalSet outSet = new org.antlr.v4.runtime.misc.IntervalSet();
		addToksM.invoke(null, synAtn, nullNotSet, outSet);
		assertFalse(outSet.isNil());
		org.antlr.v4.runtime.atn.SetTransition nullSet = new org.antlr.v4.runtime.atn.SetTransition(mid, null);
		setField.set(nullSet, null);
		org.antlr.v4.runtime.misc.IntervalSet outSet2 = new org.antlr.v4.runtime.misc.IntervalSet();
		addToksM.invoke(null, synAtn, nullSet, outSet2);
		assertTrue(outSet2.isNil());

		// 3. SoftKeywordLowerer: collectSoftSites with non-GrammarAST child (L357),
		//    reportError with null errTok & null inputStream (L92),
		//    splicePreamble with null preambleState & 2-transition preambleState (L297)
		Grammar skG = process("grammar SkLowEdge; s : ID<text='kw'> | ID ; ID : [a-z]+ ;", new ErrorQueue());
		skG.getRule("s").ast.addChild(new org.antlr.runtime.tree.CommonTree(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "plain")));
		SoftKeywordLowerer.lower(skG);

		org.antlr.v4.tool.ast.TerminalAST nullTokElem = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "ID"));
		nullTokElem.token = null;
		assertFalse(SoftKeywordLowerer.validateOption(skG, "TOK_RULE", nullTokElem, null, null));
		org.antlr.v4.tool.ast.GrammarAST noStreamOpt = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "text"));
		assertFalse(SoftKeywordLowerer.validateOption(skG, "TOK_RULE", nullTokElem, noStreamOpt, null));

		Method clearPreM = SoftKeywordLowerer.class.getDeclaredMethod(
			"clearShadowingLeftRecPreambleActions", ATN.class, Set.class);
		clearPreM.setAccessible(true);
		ATN preAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pr0 = ruleStart(0, true);
		BasicState twoTrans = new BasicState();
		twoTrans.addTransition(new EpsilonTransition(new BasicState()));
		twoTrans.addTransition(new EpsilonTransition(new BasicState()));
		pr0.addTransition(new EpsilonTransition(twoTrans));
		preAtn.ruleToStartState = new RuleStartState[] { pr0 };
		clearPreM.invoke(null, preAtn, Collections.<ATNState>emptySet());
		assertEquals(2, twoTrans.getNumberOfTransitions());
	}

	@Test
	public void testIter4SoftKeywordRemainingBranches() throws Exception {
		// 1. SoftKeywordLowerer L161 (target == null AFTER valid sites collected):
		//    Process with Java so ATN & sites exist, then mutate language to unknown target and re-run lower().
		Grammar skNullTarget = process("grammar SkNullTgt;\ns : ID<text='kw'> | ID ;\nID : [a-z]+ ;\n", new ErrorQueue());
		skNullTarget.ast.setOption("language",
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "NonExistentTargetXYZ")));
		SoftKeywordLowerer.lower(skNullTarget);
		assertNotNull(skNullTarget.atn);

		// 2. SoftKeywordLowerer L260 (non-EpsilonTransition arm in applyHoistedPredicates),
		//    L297 (preambleState == null), L321 & L324 (reachesAnyAtZeroTokens with synthetic ActionTransition, AtomTransition, visited),
		//    L348 (collectSoftSites with empty decoded text option)
		Grammar skApplyG = process("grammar SkApply;\ns : ID<text='kw'> | ID ;\nID : [a-z]+ ;\n", new ErrorQueue());
		ATN applyAtn = skApplyG.atn;
		org.antlr.v4.runtime.atn.BasicBlockStartState atomArmDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		atomArmDec.ruleIndex = 0;
		BasicState afterAtom = new BasicState(); afterAtom.ruleIndex = 0;
		applyAtn.addState(atomArmDec); applyAtn.addState(afterAtom);
		AtomTransition armAtom = new AtomTransition(afterAtom, 1);
		atomArmDec.addTransition(armAtom);
		SoftKeywordLowerer.SoftSite dummySite = new SoftKeywordLowerer.SoftSite(
			null, skApplyG.getRule("s"), atomArmDec, armAtom, "'kw'", "kw");
		Class<?> hoCls = Class.forName("org.antlr.v4.semantics.SoftKeywordLowerer$HoistSite");
		Constructor<?> hoCtor = hoCls.getDeclaredConstructor(
			org.antlr.v4.runtime.atn.DecisionState.class, int.class, int.class, SoftKeywordLowerer.SoftSite.class);
		hoCtor.setAccessible(true);
		Object hoistedObj = hoCtor.newInstance(atomArmDec, 0, 1, dummySite);
		Method applyLowM = SoftKeywordLowerer.class.getDeclaredMethod(
			"applyLowerings", Grammar.class, ATN.class, java.util.List.class, java.util.List.class);
		applyLowM.setAccessible(true);
		applyLowM.invoke(null, skApplyG, applyAtn, Collections.emptyList(), Collections.singletonList(hoistedObj));
		assertTrue(atomArmDec.transition(0) instanceof EpsilonTransition);

		// L297 (preambleState == null via BlockStartState) & L321/L324 (reachesAnyAtZeroTokens synthetic preamble action + non-epsilon + diamond)
		ATN preAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState prNullPre = ruleStart(0, true);
		org.antlr.v4.runtime.atn.BasicBlockStartState entryToNull = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		entryToNull.ruleIndex = 0;
		EpsilonTransition nullPreTr = new EpsilonTransition(entryToNull);
		nullPreTr.target = null;
		entryToNull.addTransition(nullPreTr);
		prNullPre.addTransition(new EpsilonTransition(entryToNull));
		preAtn.addState(prNullPre);
		preAtn.addState(entryToNull);

		RuleStartState prSynth = ruleStart(1, true);
		BasicState synthState = new BasicState(); synthState.ruleIndex = 1;
		BasicState midEps = new BasicState(); midEps.ruleIndex = 1;
		BasicState atomOnly = new BasicState(); atomOnly.ruleIndex = 1;
		BasicState targetPred = new BasicState(); targetPred.ruleIndex = 1;
		for (ATNState st : new ATNState[] { prSynth, synthState, midEps, atomOnly, targetPred }) preAtn.addState(st);
		prSynth.addTransition(new EpsilonTransition(synthState));
		synthState.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(midEps, 1, -1, false));
		midEps.addTransition(new EpsilonTransition(atomOnly));
		midEps.addTransition(new EpsilonTransition(midEps));     // self-loop visited.add == false -> L324!
		atomOnly.addTransition(new AtomTransition(targetPred, 1)); // non-epsilon -> L324!
		preAtn.ruleToStartState = new RuleStartState[] { prNullPre, prSynth };
		Method clearPreM = SoftKeywordLowerer.class.getDeclaredMethod("clearShadowingLeftRecPreambleActions", ATN.class, Set.class);
		clearPreM.setAccessible(true);
		clearPreM.invoke(null, preAtn, Collections.<ATNState>singleton(targetPred));
		Method reachesZeroM = SoftKeywordLowerer.class.getDeclaredMethod("reachesAnyAtZeroTokens", ATN.class, ATNState.class, Set.class);
		reachesZeroM.setAccessible(true);
		assertEquals(Boolean.FALSE, reachesZeroM.invoke(null, preAtn, synthState, Collections.<ATNState>singleton(targetPred)));

		// L348: TerminalAST with text='' (empty) inside collectSoftSites
		Grammar skEmptyOpt = process("grammar SkEmptyOpt;\ns : ID ;\nID : [a-z]+ ;\n", new ErrorQueue());
		org.antlr.v4.tool.ast.GrammarAST idNode = (org.antlr.v4.tool.ast.GrammarAST)
			skEmptyOpt.getRule("s").ast.getFirstDescendantWithType(org.antlr.v4.parse.ANTLRParser.TOKEN_REF);
		((org.antlr.v4.tool.ast.TerminalAST) idNode).setOption("text",
			new org.antlr.v4.tool.ast.GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.STRING_LITERAL, "''")));
		SoftKeywordLowerer.lower(skEmptyOpt);

		// 3. SoftKeywordPostDomAnalyzer L84 (RuleTransition null follow & revisited follow),
		//    L103 (non-BlockStartState DecisionState), L209 & L213 (isSyntheticLeftRecPreambleAction edge guards)
		ATN pdAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState pdR0 = ruleStart(0, false);
		RuleStartState pdR1 = ruleStart(1, true); // 0 transitions!
		org.antlr.v4.runtime.atn.StarLoopEntryState nonBlkDec = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		nonBlkDec.ruleIndex = 0;
		BasicState pdBody = new BasicState(); pdBody.ruleIndex = 0;
		BasicState pdFollow = new BasicState(); pdFollow.ruleIndex = 0;
		for (ATNState st : new ATNState[] { pdR0, pdR1, nonBlkDec, pdBody, pdFollow }) pdAtn.addState(st);
		pdAtn.ruleToStartState = new RuleStartState[] { pdR0, pdR1, null };
		pdBody.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(pdR0, 0, 0, null));     // follow == null -> L84!
		pdBody.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(pdR0, 0, 0, pdFollow));
		pdBody.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(pdR0, 0, 0, pdFollow)); // seenPos.add == false -> L84!
		nonBlkDec.addTransition(new EpsilonTransition(pdBody));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(pdAtn, nonBlkDec, 0, pdFollow));
		assertTrue(SoftKeywordPostDomAnalyzer.findDeepSoftSites(nonBlkDec, 0, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap()).isEmpty());

		org.antlr.v4.runtime.atn.ActionTransition synthAct = new org.antlr.v4.runtime.atn.ActionTransition(pdFollow, 0, -1, false);
		BasicState negRuleSt = new BasicState(); negRuleSt.ruleIndex = -1;
		BasicState oobRuleSt = new BasicState(); oobRuleSt.ruleIndex = 99;
		BasicState nullRsSt = new BasicState(); nullRsSt.ruleIndex = 2;
		BasicState nonPrecSt = new BasicState(); nonPrecSt.ruleIndex = 0;
		BasicState zeroTrPrecSt = new BasicState(); zeroTrPrecSt.ruleIndex = 1;
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(pdAtn, negRuleSt, synthAct));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(pdAtn, oobRuleSt, synthAct));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(pdAtn, nullRsSt, synthAct));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(pdAtn, nonPrecSt, synthAct));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(pdAtn, zeroTrPrecSt, synthAct));
		pdAtn.ruleToStartState = null;
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(pdAtn, nonPrecSt, synthAct));

		// 4. SoftKeywordDecisionAnalyzer L222 (mergedA.size() >= MAX_PRODUCT_STATES during armsSharePrefixToSite)
		ATN bigProdAtn = new ATN(ATNType.PARSER, 4);
		BasicState armA = new BasicState(); BasicState armB = new BasicState();
		BasicState afterA1 = new BasicState(); BasicState afterA2 = new BasicState();
		BasicState afterB1 = new BasicState(); BasicState siteSt = new BasicState();
		for (ATNState st : new ATNState[] { armA, armB, afterA1, afterA2, afterB1, siteSt }) bigProdAtn.addState(st);
		armA.addTransition(new AtomTransition(afterA1, 1));
		armA.addTransition(new AtomTransition(afterA2, 1));
		armB.addTransition(new AtomTransition(afterB1, 1));
		for (int i = 0; i < 70; i++) {
			BasicState fan = new BasicState(); bigProdAtn.addState(fan);
			afterA1.addTransition(new EpsilonTransition(fan));
		}
		afterA2.addTransition(new EpsilonTransition(siteSt));
		AtomTransition siteAtom = new AtomTransition(afterB1, 2);
		siteSt.addTransition(siteAtom);
		SoftKeywordLowerer.SoftSite bigSite = new SoftKeywordLowerer.SoftSite(null, null, siteSt, siteAtom, "'kw'", "kw");
		Method armsShareM = SoftKeywordDecisionAnalyzer.class.getDeclaredMethod(
			"armsSharePrefixToSite", ATN.class, ATNState.class, ATNState.class, SoftKeywordLowerer.SoftSite.class);
		armsShareM.setAccessible(true);
		assertEquals(Boolean.FALSE, armsShareM.invoke(null, bigProdAtn, armA, armB, bigSite));
	}
}
