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
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link LookaheadCliffLint},
 * {@link AmbiguityCounterexampleLint}, {@link StructuralCliffLint},
 * {@link LexerShadowingNfa}, and {@link LexerFastPathLint}.
 */
public class TestCovToolCorePerfLintPasses {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("PerfLint.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "PerfLint.g4";
		tool.process(g, false);
		return g;
	}

	private static boolean hasLine(List<String> lines, String code, String snippet) {
		for (String l : lines) {
			if (l.contains(code) && (snippet == null || l.contains(snippet))) {
				return true;
			}
		}
		return false;
	}

	@Test
	public void testLookaheadCliffLintClassificationsPredicatesAndCaps() {
		LookaheadCliffLint lint = new LookaheadCliffLint();
		ErrorQueue eq = new ErrorQueue();

		// appliesTo guards
		Grammar lex = process("lexer grammar LlLex; A : 'a';", eq);
		assertFalse(lint.appliesTo(lex));
		Grammar base = process("grammar LlBase; s : 'a';", eq);
		assertTrue(lint.appliesTo(base));
		ATN origAtn = base.atn;
		base.atn = null;
		assertFalse(lint.appliesTo(base));
		base.atn = origAtn;
		List<IntervalSet[]> origLook = base.decisionLOOK;
		base.decisionLOOK = null;
		assertFalse(lint.appliesTo(base));
		base.decisionLOOK = origLook;
		base.rules = null;
		assertFalse(lint.appliesTo(base));

		// Grammar covering:
		// - SLL(2)-resolvable (including via subrule return + caller climb)
		// - shared-prefix @leftfactor candidate (shared arg-free rule vs arg-bearing rule skipped)
		// - shared 2-token prefix (both direct atoms & unfolded rule)
		// - unbounded ALL(*) (non-BasicBlockStartState loop & unfactored multi-token)
		// - > 5 colliding tokens (... (+N more))
		// - PL105 context-dependent predicate at depth 0 (and skipped at depth > 0!)
		// - PL105 un-allow-listed long predicate (> 48 chars with newline) vs allow-listed predicate
		// - left-recursive rule with non-LL(1) internal decision (locateDecision originalAST path)
		String grammar =
			"grammar Cliffs;\n" +
			"prog\n" +
			"  : sll2Direct | sll2Sub | lfRule | lfRuleWithArg | lfTwoTok | unboundedStar\n" +
			"  | manyToks | ctxPred[1] | longPred | deepPredCaller | lrWithConflict ;\n" +
			"sll2Direct : 'a' 'b' | 'a' 'c' ;\n" +
			"sll2Sub : sub1 'x' | sub2 'y' ;\n" +
			"sub1 : 'k' ;\n" +
			"sub2 : 'k' ;\n" +
			"lfRule : pref '1' | pref '2' ;\n" +
			"pref : ID+ ;\n" +
			"lfRuleWithArg : prefArg[1] '1' | prefArg[2] '2' ;\n" +
			"prefArg[int v] : ID+ ;\n" +
			"lfTwoTok : tokWrap1 '1' | tokWrap2 '2' ;\n" +
			"tokWrap1 : 'p' 'q' ;\n" +
			"tokWrap2 : 'p' 'q' ;\n" +
			"unboundedStar : ('m' 'n' | 'm' 'n' 'o')* 'z' ;\n" +
			"manyToks\n" +
			"  : ('t1' | 't2' | 't3' | 't4' | 't5' | 't6' | 't7') 'u'\n" +
			"  | ('t1' | 't2' | 't3' | 't4' | 't5' | 't6' | 't7') 'v' ;\n" +
			"ctxPred[int x] : {$x > 0}? 'c1' | 'c1' ;\n" +
			"longPred : {veryLongUnallowListedPredicateIdentifierNameAlphaBetaGamma()\n && otherCheck()}? 'd1' | {_kw(1, \"if\")}? 'd1' | 'd1' ;\n" +
			"deepPredCaller : 'e1' ctxPred[1] | 'e1' 'e2' ;\n" +
			"lrWithConflict : lrWithConflict '+' lrWithConflict | 'w' '1' | 'w' '2' ;\n" +
			"ID : [a-z]+ ;\n";
		Grammar g = process(grammar, eq);
		// Add a null decision and a negative-decision state to exercise loop skip guards
		g.atn.decisionToState.add(null);
		BasicBlockStartState negDec = new BasicBlockStartState();
		negDec.decision = -1;
		g.atn.decisionToState.add(negDec);

		PerfLintReport report = new PerfLintReport(g);
		lint.run(g, report);
		List<String> lines = report.render();

		assertTrue("expected SLL(2)-resolvable: " + lines, hasLine(lines, "PL101", "[SLL(2)-resolvable]"));
		assertTrue("expected @leftfactor rule candidate: " + lines, hasLine(lines, "PL101", "share leading rule 'pref'"));
		assertTrue("expected shared 2-token prefix: " + lines, hasLine(lines, "PL101", "share leading token prefix"));
		assertTrue("expected unbounded ALL(*): " + lines, hasLine(lines, "PL101", "[unbounded ALL(*)]"));
		assertTrue("expected >5 witness truncation: " + lines, hasLine(lines, "PL101", "more)"));
		assertTrue("expected PL105 context-dependent: " + lines, hasLine(lines, "PL105", "context-dependent semantic predicate"));
		assertTrue("expected PL105 un-allow-listed truncated pred: " + lines, hasLine(lines, "PL105", "..."));

		// Deep chain (> MAX_STEP1_DEPTH = 16) in collectAfterToken + missing decisionLOOK entry fallback + null pred text
		StringBuilder deepChain = new StringBuilder("grammar DeepSll;\ns : c0 'a' | c0 'b' ;\n");
		for (int i = 0; i < 18; i++) {
			deepChain.append("c").append(i).append(" : c").append(i + 1).append(" ;\n");
		}
		deepChain.append("c18 : 'x' ;\n");
		Grammar deepG = process(deepChain.toString(), eq);
		deepG.decisionLOOK = Collections.emptyList(); // forces ll1.LOOK fallback path
		PerfLintReport deepRep = new PerfLintReport(deepG);
		lint.run(deepG, deepRep);
		assertTrue("deep chain should fall back from SLL(2)", hasLine(deepRep.render(), "PL101", "decision 0"));

		// EOF collision in SLL(2) check + null pred AST text ("{...}?")
		Grammar eofCol = process("grammar EofCol; s : (EOF | 'a') | (EOF | 'a') ;", eq);
		PerfLintReport eofRep = new PerfLintReport(eofCol);
		lint.run(eofCol, eofRep);
		assertTrue("EOF collision must report EOF witness", hasLine(eofRep.render(), "PL101", "EOF"));
	}

	@Test
	public void testAmbiguityCounterexampleLintDiagnoseAndRun() {
		AmbiguityCounterexampleLint lint = new AmbiguityCounterexampleLint();
		ErrorQueue eq = new ErrorQueue();

		// Guard checks on diagnose & appliesTo
		assertEquals(0, AmbiguityCounterexampleLint.diagnose(null));
		assertFalse(lint.appliesTo(null));
		Grammar lex = process("lexer grammar ALex; A : 'a';", eq);
		assertEquals(0, AmbiguityCounterexampleLint.diagnose(lex));
		assertFalse(lint.appliesTo(lex));

		// 1. Ambiguous combined grammar (PL106 with dual derivation trees)
		ErrorQueue eqAmbig = new ErrorQueue();
		Grammar ambig = process(
			"grammar DiagAmbig;\n" +
			"s : a | b ;\n" +
			"a : 'x' ID ;\n" +
			"b : 'x' ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eqAmbig);
		assertTrue(lint.appliesTo(ambig));
		assertEquals(1, AmbiguityCounterexampleLint.diagnose(ambig));
		assertTrue("expected PL106 info with dual derivations",
			!eqAmbig.infos.isEmpty() && eqAmbig.infos.get(0).contains("PL106") && eqAmbig.infos.get(0).contains("derivation 2:"));
		PerfLintReport ambigRep = new PerfLintReport(ambig);
		lint.run(ambig, ambigRep);
		assertTrue(hasLine(ambigRep.render(), "PL106", "verified static ambiguity"));

		// 2. SLL-to-LL failover grammar (PL107) with fileName == null fallback
		ErrorQueue eqSll = new ErrorQueue();
		Grammar sll = process(
			"grammar DiagSll;\n" +
			"s : '(' r '+' ';' | '[' r ';' ;\n" +
			"r : ID '+' | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n", eqSll);
		sll.fileName = null;
		assertEquals(1, AmbiguityCounterexampleLint.diagnose(sll));
		assertTrue(!eqSll.infos.isEmpty() && eqSll.infos.get(0).contains("PL107"));
		PerfLintReport sllRep = new PerfLintReport(sll);
		lint.run(sll, sllRep);
		assertTrue(hasLine(sllRep.render(), "PL107", "verified SLL-to-LL full-context failover"));

		// 3. Clean grammar -> 0 candidates, 0 reports
		Grammar clean = process("grammar DiagClean; s : 'a' | 'b' ;", eq);
		PerfLintReport cleanRep = new PerfLintReport(clean);
		lint.run(clean, cleanRep);
		assertEquals(0, cleanRep.render().size());

		// 4. Null ATN / null rules guards
		ATN saved = clean.atn;
		clean.atn = null;
		assertFalse(lint.appliesTo(clean));
		assertEquals(0, AmbiguityCounterexampleLint.diagnose(clean));
		clean.atn = saved;
		clean.rules = null;
		assertFalse(lint.appliesTo(clean));
		assertEquals(0, AmbiguityCounterexampleLint.diagnose(clean));
	}

	@Test
	public void testStructuralCliffLintParserAndLexerDiagnostics() {
		StructuralCliffLint lint = new StructuralCliffLint();
		ErrorQueue eq = new ErrorQueue();

		// Parser grammar with: right-recursive rule (with labeled & list-labeled tail),
		// tree-recursive rule (excluded), left-recursive rule (excluded), nested quantifiers (PL103),
		// non-greedy nested quantifier (excluded)
		Grammar parserG = process(
			"grammar StructP;\n" +
			"rightRec : 'a' r=rightRec | 'b' ;\n" +
			"rightRecList : 'a' rs+=rightRecList | 'b' ;\n" +
			"treeRec : 'a' treeRec 'b' treeRec | 'c' ;\n" +
			"lr : lr '+' lr | 'c' ;\n" +
			"nested : ('a'+)* ('b'+)+ ('c'+)? ('d'*)? ('e'?)? ('f'+)*? ('g'*)* ;\n", eq);
		assertTrue(lint.appliesTo(parserG));
		PerfLintReport pRep = new PerfLintReport(parserG);
		lint.run(parserG, pRep);
		List<String> pLines = pRep.render();
		assertTrue(hasLine(pLines, "PL102", "rule rightRec is right-recursive"));
		assertTrue(hasLine(pLines, "PL102", "rule rightRecList is right-recursive"));
		assertFalse("tree-recursive rule must not emit PL102", hasLine(pLines, "PL102", "treeRec"));
		assertTrue(hasLine(pLines, "PL103", "(A+)*"));
		assertTrue(hasLine(pLines, "PL103", "(A+)+"));
		assertTrue(hasLine(pLines, "PL103", "(A+)?"));
		assertTrue(hasLine(pLines, "PL103", "(A*)?"));
		assertTrue(hasLine(pLines, "PL103", "(A?)?"));

		// Lexer grammar with: right-recursive token rule, nested quantifier (PL302),
		// reachable chained fragment, unused fragment (PL303)
		Grammar lexG = process(
			"lexer grammar StructL;\n" +
			"RR : 'a' RR | 'b' ;\n" +
			"NQ : ('x'+)* ;\n" +
			"USE : USED1 ;\n" +
			"fragment USED1 : USED2 ;\n" +
			"fragment USED2 : 'z' ;\n" +
			"fragment DEAD_FRAG : 'q' ;\n", eq);
		PerfLintReport lRep = new PerfLintReport(lexG);
		lint.run(lexG, lRep);
		List<String> lLines = lRep.render();
		assertTrue(hasLine(lLines, "PL102", "rule invocation"));
		assertTrue(hasLine(lLines, "PL302", "(A+)*"));
		assertTrue(hasLine(lLines, "PL303", "DEAD_FRAG"));
		assertFalse(hasLine(lLines, "PL303", "USED1"));

		// Fragment-only lexer (!hasTokenRule) emits no PL303
		Grammar fragOnly = process("lexer grammar FragOnly; fragment F1 : 'a' ;", eq);
		PerfLintReport fRep = new PerfLintReport(fragOnly);
		lint.run(fragOnly, fRep);
		assertEquals(0, fRep.render().size());

		// Direct static helper checks: topLevelAlts without BLOCK, unwrapAlt, elements, unlabel, simplify
		Rule noBlockRule = new Rule(parserG, "noBlk", new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE")), 1);
		assertTrue(StructuralCliffLint.topLevelAlts(noBlockRule).isEmpty());

		GrammarAST lexAltAct = new GrammarAST(new CommonToken(ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION"));
		GrammarAST innerAlt = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		lexAltAct.addChild(innerAlt);
		assertEquals(innerAlt, StructuralCliffLint.unwrapAlt(lexAltAct));

		assertEquals("+", StructuralCliffLint.simplify(ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.POSITIVE_CLOSURE));
		assertEquals("*", StructuralCliffLint.simplify(ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE));
		assertEquals("?", StructuralCliffLint.simplify(ANTLRParser.OPTIONAL, ANTLRParser.OPTIONAL));
		assertEquals("*", StructuralCliffLint.simplify(ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE));
		assertNull(StructuralCliffLint.simplify(ANTLRParser.CLOSURE, ANTLRParser.CLOSURE));
		assertNull(StructuralCliffLint.simplify(ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.OPTIONAL));

		// appliesTo null guards
		GrammarRootAST savedAst = parserG.ast;
		parserG.ast = null;
		assertFalse(lint.appliesTo(parserG));
		parserG.ast = savedAst;
		parserG.rules = null;
		assertFalse(lint.appliesTo(parserG));
	}

	@Test
	public void testLexerShadowingNfaAndLexerFastPathLint() {
		ErrorQueue eq = new ErrorQueue();

		// 1. LexerShadowingNfa: build & minterms across Wildcard, Atom, Range, Set, NotSet, non-greedy,
		//    EOF-anchored (Atom/Range/Set), predicate, recursive fragment, unreachable stop, > 512 states, out-of-bounds rule
		LexerGrammar lg = (LexerGrammar) process(
			"lexer grammar ShadNfa;\n" +
			"A : 'a'..'z' | '0' | [A-Z] | ~[0-9] | . ;\n" +
			"NG : 'x'+? ;\n" +
			"EOF_R : 'k' EOF ;\n" +
			"PRED_R : {true}? 'p' ;\n" +
			"REC_R : REC_F ;\n" +
			"fragment REC_F : 'a' REC_F? ;\n", eq);

		LexerShadowingNfa nfaA = LexerShadowingNfa.build(lg.atn, lg.getRule("A"));
		LexerShadowingNfa nfaNg = LexerShadowingNfa.build(lg.atn, lg.getRule("NG"));
		assertNotNull(nfaA);
		assertNotNull(nfaNg);
		assertTrue(nfaNg.hasNonGreedy);
		assertNull("EOF rule must return null", LexerShadowingNfa.build(lg.atn, lg.getRule("EOF_R")));
		assertNull("predicated rule must return null", LexerShadowingNfa.build(lg.atn, lg.getRule("PRED_R")));
		assertNull("recursive fragment rule must return null", LexerShadowingNfa.build(lg.atn, lg.getRule("REC_R")));

		// Build minterms and test step() returning true & false
		List<LexerShadowingNfa> pair = new ArrayList<LexerShadowingNfa>();
		pair.add(nfaA);
		pair.add(nfaNg);
		LexerShadowingNfa.buildMintermTransitions(pair);
		BitSet dst = new BitSet();
		boolean stepped = false;
		boolean missed = false;
		for (int m = 0; m < nfaA.activeMinterms.length(); m++) {
			if (nfaNg.step(nfaNg.startSet, 0, m, dst)) stepped = true;
			else missed = true;
		}
		assertTrue(stepped);
		assertTrue(missed);

		// Synthetic ATN edge cases for LexerShadowingNfa.build:
		// out-of-bounds ruleIndex, null start/stop, RangeTransition/SetTransition matching EOF, unreachable stop, > 512 states
		Rule dummyRule = new Rule(lg, "D", null, 1);
		dummyRule.index = -1;
		assertNull(LexerShadowingNfa.build(lg.atn, dummyRule));

		ATN synth = new ATN(ATNType.LEXER, 128);
		synth.ruleToStartState = new RuleStartState[4];
		synth.ruleToStopState = new RuleStopState[4];
		// rule 0: null start/stop -> null
		dummyRule.index = 0;
		assertNull(LexerShadowingNfa.build(synth, dummyRule));

		// rule 1: unreachable stop -> null
		RuleStartState rs1 = new RuleStartState();
		RuleStopState st1 = new RuleStopState();
		synth.addState(rs1); synth.addState(st1);
		synth.ruleToStartState[1] = rs1; synth.ruleToStopState[1] = st1;
		dummyRule.index = 1;
		assertNull(LexerShadowingNfa.build(synth, dummyRule));

		// rule 2: RangeTransition(-1..0) matching EOF -> null
		RuleStartState rs2 = new RuleStartState();
		RuleStopState st2 = new RuleStopState();
		synth.addState(rs2); synth.addState(st2);
		rs2.addTransition(new RangeTransition(st2, Token.EOF, 0));
		synth.ruleToStartState[2] = rs2; synth.ruleToStopState[2] = st2;
		dummyRule.index = 2;
		assertNull(LexerShadowingNfa.build(synth, dummyRule));

		// rule 3: > MAX_RULE_NFA_STATES (520 chained states) -> aborted -> null
		RuleStartState rs3 = new RuleStartState();
		RuleStopState st3 = new RuleStopState();
		synth.addState(rs3); synth.addState(st3);
		ATNState prev = rs3;
		for (int i = 0; i < 520; i++) {
			BasicState bs = new BasicState();
			synth.addState(bs);
			prev.addTransition(new AtomTransition(bs, 'a' + (i % 26)));
			prev = bs;
		}
		prev.addTransition(new EpsilonTransition(st3));
		synth.ruleToStartState[3] = rs3; synth.ruleToStopState[3] = st3;
		dummyRule.index = 3;
		assertNull(LexerShadowingNfa.build(synth, dummyRule));

		// 2. LexerFastPathLint: appliesTo guards + modes covering leading pred (via nullable fragment!),
		//    -> more, custom action on WS, unsealed skip WS, unsealed CRLF WS, hidden channel WS,
		//    empty mode, fragment-only mode
		LexerFastPathLint fpLint = new LexerFastPathLint();
		Grammar parserOnly = process("grammar POnly; s : 'a';", eq);
		assertFalse(fpLint.appliesTo(parserOnly));

		ErrorQueue eqFp = new ErrorQueue();
		LexerGrammar fpLex = (LexerGrammar) process(
			"lexer grammar FastPathAll;\n" +
			"MORE_R : 'm' -> more ;\n" +
			"WS_CUST : ' ' { setChannel(HIDDEN); } ;\n" +
			"WS_UNSEALED : ' ' '\\t' -> skip ;\n" +
			"WS_HID : '\\t' ' ' -> channel(HIDDEN) ;\n" +
			"ID : [a-z]+ ;\n" +
			"fragment OPT_F : 'q'? ;\n" +
			"mode PRED_MODE;\n" +
			"P1 : OPT_F {ok()}? 'a' ;\n" +
			"P2 : {ok2()}? 'b' ;\n" +
			"mode CRLF_MODE;\n" +
			"WS_CRLF : ([ \\t]+ | '\\r' '\\n') -> skip ;\n" +
			"W2 : [a-z]+ ;\n", eqFp);
		assertEquals("expected zero errors on FastPathAll: " + eqFp.errors, 0, eqFp.errors.size());
		assertTrue(fpLint.appliesTo(fpLex));
		fpLex.modes.put("EMPTY_MODE", Collections.<Rule>emptyList());
		fpLex.modes.put("FRAG_ONLY_MODE", Collections.singletonList(fpLex.getRule("OPT_F")));
		PerfLintReport fpRep = new PerfLintReport(fpLex);
		fpLint.run(fpLex, fpRep);
		List<String> fpLines = fpRep.render();
		assertTrue("expected -> more PL301: " + fpLines, hasLine(fpLines, "PL301", "'-> more'"));
		assertTrue("expected custom WS action PL301: " + fpLines, hasLine(fpLines, "PL301", "custom embedded action"));
		assertTrue("expected leading pred mode PL301: " + fpLines, hasLine(fpLines, "PL301", "P1, P2"));
		assertTrue("expected fastSkipLo PL301: " + fpLines, hasLine(fpLines, "PL301", "fastSkipLo"));
		assertTrue("expected fastHiddenLo PL301: " + fpLines, hasLine(fpLines, "PL301", "fastHiddenLo"));
	}
}
