/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link ActionPredicatePurityLint}
 * ({@code PL108}/{@code PL109}) and {@link ZeroTokenCycleLint} ({@code PL104}).
 */
public class TestCovToolCorePurityAndCycleLint {

	private static Grammar compileGrammar(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("Lint.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "Lint.g4";
		tool.process(g, false);
		return g;
	}

	private static boolean containsCode(List<String> lines, String code, String snippet) {
		for (String line : lines) {
			if (line.contains(code) && (snippet == null || line.contains(snippet))) {
				return true;
			}
		}
		return false;
	}

	@Test
	public void testActionPredicatePurityLintAppliesToAndPl108InnermostDecisions() {
		ActionPredicatePurityLint lint = new ActionPredicatePurityLint();
		assertFalse(lint.appliesTo(null));

		ErrorQueue eq = new ErrorQueue();
		Grammar lex = compileGrammar("lexer grammar L; A : 'a';", eq);
		assertTrue(lex instanceof LexerGrammar);
		assertFalse(lint.appliesTo(lex));

		Grammar parser = compileGrammar(
			"grammar P108;\n" +
			"start : outer | 'z' ;\n" +
			"outer : 'a' inner | 'a' 'b' ;\n" +
			"inner : 'x' postCallee | 'x' 'y' ;\n" +
			"ll1Only : 'm' postCallee | 'n' 'p' ;\n" +
			"postCallee : ID {ok()}? ;\n" +
			"lr : lr '+' lr | ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		assertTrue(lint.appliesTo(parser));

		PerfLintReport report = new PerfLintReport(parser);
		lint.run(parser, report);
		List<String> lines = report.render();
		// Inner non-LL(1) decision in 'inner' owns PL108; LL(1) 'll1Only' and outer ancestor do not duplicate
		assertTrue("expected PL108 on inner: " + lines, containsCode(lines, "PL108", "in rule inner"));
		assertTrue(containsCode(lines, "PL108", "postCallee"));
		assertFalse("LL(1) decision must not emit PL108", containsCode(lines, "PL108", "in rule ll1Only"));

		// Grammar with no post-token predicates (only leading predicate) emits no PL108 and no PL109 without actions
		Grammar leadingOnly = compileGrammar(
			"grammar LeadOnly;\n" +
			"s : {flag}? ID | ID 'x' ;\n" +
			"ID : [a-z]+ ;\n", eq);
		PerfLintReport leadReport = new PerfLintReport(leadingOnly);
		lint.run(leadingOnly, leadReport);
		assertEquals(0, leadReport.render().size());

		// Grammar with empty sempreds returns early
		Grammar noPreds = compileGrammar("grammar NoPreds; s : ID; ID : 'a';", eq);
		PerfLintReport noPredReport = new PerfLintReport(noPreds);
		lint.run(noPreds, noPredReport);
		assertEquals(0, noPredReport.render().size());

		// Null ATN / null rules checks on appliesTo
		Grammar gNullAtn = compileGrammar("grammar NullAtn; s : ID; ID : 'a';", eq);
		ATN origAtn = gNullAtn.atn;
		gNullAtn.atn = null;
		assertFalse(lint.appliesTo(gNullAtn));
		gNullAtn.atn = origAtn;
		gNullAtn.rules = null;
		assertFalse(lint.appliesTo(gNullAtn));
	}

	@Test
	public void testActionPredicatePurityLintPl109MutationsLocalsCommentsAndAllowList() {
		ActionPredicatePurityLint lint = new ActionPredicatePurityLint();
		ErrorQueue eq = new ErrorQueue();

		// Exercise every lexical mutation pattern, comment/literal stripping, local decl filtering,
		// Java keywords, array writes, compound assignments, prefix/postfix ++/--, collection mutators,
		// allow-listed predicates, precedence predicates, and single general fallback advisory.
		String grammar =
			"grammar P109;\n" +
			"@members {\n" +
			"  int pInc, pDec, postInc, postDec, aEq, aPlus, aMinus, aMul, aDiv, aOr, aAnd, aXor, aMod;\n" +
			"  int[] arr = new int[4];\n" +
			"  java.util.List<String> cAdd, cPush, cPop, cPut, cSet, cClear, cRem, cGet;\n" +
			"  int cleanRead, commentedVar, stringVar, charVar;\n" +
			"}\n" +
			"s : mutator predAll predGeneral1 predGeneral2 predAllow lr ;\n" +
			"mutator : ID {\n" +
			"  // commentedVar = 1;\n" +
			"  /* block commentedVar = 2; */\n" +
			"  String s1 = \"stringVar = \\\"3\\\"\";\n" +
			"  char ch = '\\'';\n" +
			"  int locInt = 1; long locLong = 2; boolean locBool = true;\n" +
			"  short locShort = 1; byte locByte = 1; char locChar = 'a';\n" +
			"  double locD = 1.0; float locF = 1.0f;\n" +
			"  int[] localArr = null;\n" +
			"  if (cleanRead == 0) { cleanRead = cleanRead; }\n" +
			"  else if (true || false || this == null) {}\n" +
			"  for (int i = 0; i < 1; i++) { while (false) { new Object(); } }\n" +
			"  ++pInc; --pDec; postInc++; postDec--;\n" +
			"  aEq = 1; aPlus += 1; aMinus -= 1; aMul *= 2; aDiv /= 2;\n" +
			"  aOr |= 1; aAnd &= 1; aXor ^= 1; aMod %= 2;\n" +
			"  arr[0] = 5; arr[1] == 2;\n" +
			"  cAdd.add(\"x\"); cPush.push(\"x\"); cPop.pop(); cPut.put(\"k\");\n" +
			"  cSet.set(0); cClear.clear(); cRem.remove(0);\n" +
			"  cGet.get(0); cGet.size; cGet.1;\n" +
			"} ;\n" +
			"predAll : {pInc > 0 && pDec > 0 && postInc > 0 && postDec > 0\n" +
			"  && aEq > 0 && aPlus > 0 && aMinus > 0 && aMul > 0 && aDiv > 0\n" +
			"  && aOr > 0 && aAnd > 0 && aXor > 0 && aMod > 0 && arr[0] > 0\n" +
			"  && cAdd != null && cPush != null && cPop != null && cPut != null\n" +
			"  && cSet != null && cClear != null && cRem != null\n" +
			"  && locInt == 1 && commentedVar == 0 && stringVar == 0 && cGet != null}? ID ;\n" +
			"predGeneral1 : {unrelatedCheck()}? ID ;\n" +
			"predGeneral2 : {anotherUnrelated()}? ID ;\n" +
			"predAllow : {_kw(1, \"if\")}? ID ;\n" +
			"lr : lr '+' lr | ID ;\n" +
			"ID : [a-z]+ ;\n";

		Grammar g = compileGrammar(grammar, eq);
		PerfLintReport report = new PerfLintReport(g);
		lint.run(g, report);
		List<String> lines = report.render();

		// Specific PL109 must capture all mutated globals and exclude locals, comments, strings, and read-only cGet
		String specific = null;
		int generalCount = 0;
		for (String line : lines) {
			if (line.contains("PL109") && line.contains("action-mutated identifier(s)")) {
				specific = line;
			}
			else if (line.contains("PL109") && line.contains("combines embedded actions")) {
				generalCount++;
			}
		}
		assertNotNull("expected specific PL109 finding: " + lines, specific);
		for (String expectedId : new String[] {
			"pInc", "pDec", "postInc", "postDec",
			"aEq", "aPlus", "aMinus", "aMul", "aDiv", "aOr", "aAnd", "aXor", "aMod",
			"arr", "cAdd", "cPush", "cPop", "cPut", "cSet", "cClear", "cRem"
		}) {
			assertTrue("missing mutated id " + expectedId + " in: " + specific, specific.contains(expectedId));
		}
		assertFalse("local decl must not be flagged", specific.contains("locInt"));
		assertFalse("commented var must not be flagged", specific.contains("commentedVar"));
		assertFalse("string literal var must not be flagged", specific.contains("stringVar"));
		assertFalse("non-mutator cGet must not be flagged", specific.contains("cGet"));
		// Because specific PL109 already set emittedGeneral=true, general advisory is suppressed
		assertEquals(0, generalCount);

		// Separate grammar with ONLY non-overlapping un-allow-listed predicates emits general PL109 exactly once
		Grammar genOnly = compileGrammar(
			"grammar Gen109;\n" +
			"s : ID { helper(); } ({check1()}? ID | {check2()}? ID) ;\n" +
			"ID : [a-z]+ ;\n", eq);
		PerfLintReport genReport = new PerfLintReport(genOnly);
		lint.run(genOnly, genReport);
		int genLines = 0;
		for (String line : genReport.render()) {
			if (line.contains("PL109") && line.contains("combines embedded actions")) {
				genLines++;
			}
		}
		assertEquals("general PL109 must be emitted at most once", 1, genLines);
	}

	@Test
	public void testActionPredicatePurityLintSyntheticOuterRuleAndEdgeSyntax() {
		ActionPredicatePurityLint lint = new ActionPredicatePurityLint();
		ErrorQueue eq = new ErrorQueue();

		// Unclosed block comment, unclosed string, trailing slash, unclosed array bracket, == vs = at EOF
		// Mutate ActionAST tokens in-memory to avoid lexer syntax errors on stdout/stderr
		Grammar edgeAct = compileGrammar(
			"grammar EdgeAct;\n" +
			"s : ID { x = 1; } ;\n" +
			"t : ID { y = 1; } ;\n" +
			"u : ID { z = 1; } ;\n" +
			"v : {x > 0 && y != null && z > 0 && w != null}? ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		ActionAST sAct = edgeAct.getRule("s").actions.get(0);
		((CommonToken) sAct.token).setText("{ x = 1; /* unclosed");
		ActionAST tAct = edgeAct.getRule("t").actions.get(0);
		((CommonToken) tAct.token).setText("{ y[0 \"unclosed");
		ActionAST uAct = edgeAct.getRule("u").actions.get(0);
		((CommonToken) uAct.token).setText("{ z == 1; w. ; /");
		PerfLintReport edgeRep = new PerfLintReport(edgeAct);
		lint.run(edgeAct, edgeRep);
		assertTrue(containsCode(edgeRep.render(), "PL109", "x"));

		// Synthetic ATN with ds.ruleIndex == -1 and nested non-LL(1) decision skipping
		Grammar g = compileGrammar(
			"grammar Synth108;\n" +
			"s : a | b ;\n" +
			"a : 'x' post ;\n" +
			"b : 'x' 'y' ;\n" +
			"post : ID {p()}? ;\n" +
			"ID : [a-z]+ ;\n", eq);
		// Add a synthetic decision with ruleIndex = -1 pointing to post
		Rule postRule = g.getRule("post");
		RuleStartState postStart = g.atn.ruleToStartState[postRule.index];
		BasicBlockStartState synthDec = new BasicBlockStartState();
		synthDec.ruleIndex = -1;
		synthDec.decision = g.atn.decisionToState.size();
		g.atn.addState(synthDec);
		g.atn.decisionToState.add(synthDec);
		BasicState arm1 = new BasicState();
		arm1.ruleIndex = -1;
		BasicState arm2 = new BasicState();
		arm2.ruleIndex = -1;
		BasicState follow = new BasicState();
		follow.ruleIndex = -1;
		g.atn.addState(arm1);
		g.atn.addState(arm2);
		g.atn.addState(follow);
		synthDec.addTransition(new EpsilonTransition(arm1));
		synthDec.addTransition(new EpsilonTransition(arm2));
		arm1.addTransition(new RuleTransition(postStart, postRule.index, 0, follow));
		arm2.addTransition(new RuleTransition(postStart, postRule.index, 0, follow));

		PerfLintReport rep = new PerfLintReport(g);
		lint.run(g, rep);
		assertTrue("synthetic ruleIndex=-1 should format as rule_-1",
			containsCode(rep.render(), "PL108", "rule_-1"));
	}

	@Test
	public void testZeroTokenCycleLintTarjanSccBridgeAndNullableLeftRecLoop() {
		ZeroTokenCycleLint lint = new ZeroTokenCycleLint();
		ErrorQueue eq = new ErrorQueue();

		// 1. appliesTo edge cases
		Grammar base = compileGrammar("grammar ZBase; s : ID; ID : 'a';", eq);
		assertTrue(lint.appliesTo(base));
		ATN savedAtn = base.atn;
		base.atn = null;
		assertFalse(lint.appliesTo(base));
		base.atn = savedAtn;
		RuleStartState[] savedStarts = base.atn.ruleToStartState;
		base.atn.ruleToStartState = null;
		assertFalse(lint.appliesTo(base));
		base.atn.ruleToStartState = savedStarts;
		base.rules = null;
		assertFalse(lint.appliesTo(base));

		// 2. Empty ruleToStartState -> no findings
		Grammar emptyAtnG = compileGrammar("grammar ZEmpty; s : ID; ID : 'a';", eq);
		emptyAtnG.atn = new ATN(ATNType.PARSER, 1);
		emptyAtnG.atn.ruleToStartState = new RuleStartState[0];
		PerfLintReport emptyRep = new PerfLintReport(emptyAtnG);
		lint.run(emptyAtnG, emptyRep);
		assertEquals(0, emptyRep.render().size());

		// 3. Acyclic grammar -> no findings
		Grammar acyclic = compileGrammar("grammar ZAcyclic; s : a; a : ID; ID : 'a';", eq);
		PerfLintReport acyclicRep = new PerfLintReport(acyclic);
		lint.run(acyclic, acyclicRep);
		assertEquals(0, acyclicRep.render().size());

		// 4. Disjoint SCCs connected by a non-cyclic bridge: bridge must be excluded from PL104
		//    c1 <-> c2 (SCC 1), bridge -> c1 and bridge -> c3, c3 <-> c4 (SCC 2), plus self-cycle selfR
		//    Build synthetic parser ATN on a parsed grammar so indirect left-rec check doesn't abort Tool.process
		Grammar bridgeG = compileGrammar(
			"grammar ZBridge;\n" +
			"bridge : 'a' ;\n" +
			"c1 : 'a' ;\n" +
			"c2 : 'a' ;\n" +
			"c3 : 'a' ;\n" +
			"c4 : 'a' ;\n" +
			"selfR : 'a' ;\n", eq);
		ATN atn = new ATN(ATNType.PARSER, 2);
		int nRules = bridgeG.rules.size();
		atn.ruleToStartState = new RuleStartState[nRules];
		atn.ruleToStopState = new RuleStopState[nRules];
		for (int i = 0; i < nRules; i++) {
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
		int idxBridge = bridgeG.getRule("bridge").index;
		int idxC1 = bridgeG.getRule("c1").index;
		int idxC2 = bridgeG.getRule("c2").index;
		int idxC3 = bridgeG.getRule("c3").index;
		int idxC4 = bridgeG.getRule("c4").index;
		int idxSelf = bridgeG.getRule("selfR").index;
		// bridge -> c1, bridge -> c3; c1 <-> c2; c3 <-> c4; selfR -> selfR (also nullable)
		atn.ruleToStartState[idxBridge].addTransition(new RuleTransition(atn.ruleToStartState[idxC1], idxC1, 0, atn.ruleToStopState[idxBridge]));
		atn.ruleToStartState[idxBridge].addTransition(new RuleTransition(atn.ruleToStartState[idxC3], idxC3, 0, atn.ruleToStopState[idxBridge]));
		atn.ruleToStartState[idxC1].addTransition(new RuleTransition(atn.ruleToStartState[idxC2], idxC2, 0, atn.ruleToStopState[idxC1]));
		atn.ruleToStartState[idxC2].addTransition(new RuleTransition(atn.ruleToStartState[idxC1], idxC1, 0, atn.ruleToStopState[idxC2]));
		atn.ruleToStartState[idxC3].addTransition(new RuleTransition(atn.ruleToStartState[idxC4], idxC4, 0, atn.ruleToStopState[idxC3]));
		atn.ruleToStartState[idxC4].addTransition(new RuleTransition(atn.ruleToStartState[idxC3], idxC3, 0, atn.ruleToStopState[idxC4]));
		atn.ruleToStartState[idxSelf].addTransition(new RuleTransition(atn.ruleToStartState[idxSelf], idxSelf, 0, atn.ruleToStopState[idxSelf]));
		atn.ruleToStartState[idxSelf].addTransition(new EpsilonTransition(atn.ruleToStopState[idxSelf]));
		bridgeG.atn = atn;

		PerfLintReport bridgeRep = new PerfLintReport(bridgeG);
		lint.run(bridgeG, bridgeRep);
		List<String> bridgeLines = bridgeRep.render();
		assertEquals(1, bridgeLines.size());
		String msg = bridgeLines.get(0);
		assertTrue(msg.contains("PL104"));
		assertTrue(msg.contains("c1") && msg.contains("c2") && msg.contains("c3") && msg.contains("c4") && msg.contains("selfR"));
		assertFalse("non-cyclic bridge rule must be excluded by Tarjan SCC", msg.contains("bridge"));

		// 5. Left-recursive rule with nullable suffix loop (e : e opt | e '+' e | ID ; opt : ;)
		//    Deserialize ATN so StarLoopEntryState.precedenceRuleDecision is populated just like runtime ATNs.
		Grammar lrNull = compileGrammar(
			"grammar ZLrNull;\n" +
			"e : e opt | e '+' e | e nonNull | ID ;\n" +
			"opt : ;\n" +
			"nonNull : 'k' ;\n" +
			"ID : [a-z]+ ;\n", eq);
		lrNull.atn = new ATNDeserializer().deserialize(
			ATNSerializer.getSerializedAsChars(lrNull.atn, Arrays.asList(lrNull.getRuleNames())));
		int eIdx = lrNull.getRule("e").index;
		RuleStartState eStart = lrNull.atn.ruleToStartState[eIdx];
		eStart.addTransition(new RuleTransition(eStart, eIdx, 0, lrNull.atn.ruleToStopState[eIdx]));
		PerfLintReport lrRep = new PerfLintReport(lrNull);
		lint.run(lrNull, lrRep);
		List<String> lrLines = lrRep.render();
		assertTrue("expected PL104 with nullable left-recursive loop detail: " + lrLines,
			containsCode(lrLines, "PL104", "precedence-rewritten nullable left-recursive loop"));

		// Also verify non-nullable precedence loop returns false from hasNullablePrecedenceLoop
		Grammar lrStrict = compileGrammar(
			"grammar ZLrStrict;\n" +
			"e : e '+' e | e nonNull | ID ;\n" +
			"nonNull : 'k' ;\n" +
			"ID : [a-z]+ ;\n", eq);
		lrStrict.atn = new ATNDeserializer().deserialize(
			ATNSerializer.getSerializedAsChars(lrStrict.atn, Arrays.asList(lrStrict.getRuleNames())));
		int esIdx = lrStrict.getRule("e").index;
		RuleStartState esStart = lrStrict.atn.ruleToStartState[esIdx];
		esStart.addTransition(new RuleTransition(esStart, esIdx, 0, lrStrict.atn.ruleToStopState[esIdx]));
		PerfLintReport lrStrictRep = new PerfLintReport(lrStrict);
		lint.run(lrStrict, lrStrictRep);
		List<String> lrStrictLines = lrStrictRep.render();
		assertTrue(containsCode(lrStrictLines, "PL104", "[e]"));
		assertFalse(containsCode(lrStrictLines, "PL104", "precedence-rewritten nullable left-recursive loop"));
	}
}
