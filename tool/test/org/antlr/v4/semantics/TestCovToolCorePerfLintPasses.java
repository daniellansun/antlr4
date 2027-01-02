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

	private static RuleStopState makeRulePair(RuleStartState start, int ruleIndex) {
		start.ruleIndex = ruleIndex;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		return stop;
	}

	private static RuleStopState makeStop(ATN atn, int ruleIndex) {
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		stop.atn = atn;
		return stop;
	}

	private static GrammarAST makeIdAstWithState(int stateNumber) {
		GrammarAST node = new GrammarAST(ANTLRParser.ID);
		BasicState st = new BasicState();
		st.stateNumber = stateNumber;
		node.atnState = st;
		return node;
	}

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

	@Test
	public void testLookaheadCliffStructuralCliffLexerFastPathAndShadowingBranchClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. LookaheadCliffLint:
		//    - decisionLOOK with null/empty slot (L127, L132)
		//    - collectAfterToken repeated return state (L261) + > MAX_STEP1_DEPTH (17-deep caller chain, L266)
		//    - findSharedPrefixHint: non-colliding 3rd alt (L333), leading rule WITH args (L340),
		//      > MAX_PREFIX_EPSILON_HOPS nested parens (L376), PrecedencePredicateTransition (L381)
		//    - checkDecisionPredicates: depth > 0 ctx-dependent pred + duplicate pred path (L432)
		//    - locateDecision fallback when decision state absent from stateToAst (L494)
		StringBuilder deepChain = new StringBuilder("grammar DeepLookCliff;\n");
		deepChain.append("s : r0 'q' | 'z' ;\n");
		for (int i = 0; i < 18; i++) {
			deepChain.append("r").append(i).append(" : r").append(i + 1).append(" ;\n");
		}
		deepChain.append("r18 : (dupRet 'a' | dupRet 'b') | ;\n");
		deepChain.append("dupRet : epsTwo ; epsTwo : ( | ) ;\n");
		deepChain.append("argPref : withArg[1] 'x' 'y' | withArg[2] 'x' 'z' | 'other' ;\n");
		deepChain.append("withArg[int k] : 'a' 'b' ;\n");
		deepChain.append("deepEps : (((((((((((((((((('a' 'b' 'c')))))))))))))))))) | 'a' 'b' 'd' ;\n");
		deepChain.append("predRule : (ctxSub[1] | ctxSub[1]) 'a' | (ctxSub[1] | ctxSub[1]) 'b' ;\n");
		deepChain.append("ctxSub[int k] : {$k > 0}? 'm' | {sharedPred()}? 'n' ;\n");
		Grammar lcG = process(deepChain.toString(), eq);
		assertEquals(0, eq.errors.size());
		// Inject a null slot and an empty IntervalSet into decisionLOOK for one decision to close L127 & L132
		if (!lcG.decisionLOOK.isEmpty()) {
			org.antlr.v4.runtime.misc.IntervalSet[] orig0 = lcG.decisionLOOK.get(0);
			if (orig0 != null && orig0.length >= 2) {
				org.antlr.v4.runtime.misc.IntervalSet[] copy0 = orig0.clone();
				copy0[0] = null;
				copy0[1] = new org.antlr.v4.runtime.misc.IntervalSet();
				lcG.decisionLOOK.set(0, copy0);
			}
		}
		// Also attach a synthetic BasicBlockStartState with a PrecedencePredicateTransition (L381 & L494)
		org.antlr.v4.runtime.atn.BasicBlockStartState synBlk = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		synBlk.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BlockEndState synEnd = new org.antlr.v4.runtime.atn.BlockEndState();
		synEnd.ruleIndex = 0;
		synBlk.endState = synEnd;
		BasicState synP1 = new BasicState(); synP1.ruleIndex = 0;
		BasicState synP2 = new BasicState(); synP2.ruleIndex = 0;
		BasicState synA1 = new BasicState(); synA1.ruleIndex = 0;
		BasicState synA2 = new BasicState(); synA2.ruleIndex = 0;
		BasicState synB1 = new BasicState(); synB1.ruleIndex = 0;
		BasicState synB2 = new BasicState(); synB2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { synBlk, synEnd, synP1, synP2, synA1, synA2, synB1, synB2 }) {
			lcG.atn.addState(st);
		}
		synBlk.addTransition(new EpsilonTransition(synP1));
		synBlk.addTransition(new EpsilonTransition(synP2));
		synP1.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(synA1, 1));
		synP2.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(synA2, 1));
		int tokA = lcG.getTokenType("'a'");
		int tokB = lcG.getTokenType("'b'");
		synA1.addTransition(new AtomTransition(synB1, tokA));
		synB1.addTransition(new AtomTransition(synEnd, tokB));
		synA2.addTransition(new AtomTransition(synB2, tokA));
		synB2.addTransition(new AtomTransition(synEnd, tokB));
		lcG.atn.defineDecisionState(synBlk);
		lcG.decisionLOOK.add(new org.antlr.v4.runtime.misc.IntervalSet[] {
			org.antlr.v4.runtime.misc.IntervalSet.of(tokA),
			org.antlr.v4.runtime.misc.IntervalSet.of(tokA)
		});
		PerfLintReport lcRep = new PerfLintReport(lcG);
		new LookaheadCliffLint().run(lcG, lcRep);
		assertTrue(hasLine(lcRep.render(), "PL101", "shared leading token prefix")
			|| hasLine(lcRep.render(), "PL101", "non-LL(1)"));

		// 2. StructuralCliffLint: elems.size() < 2 (L99), no base alt (L108), lexer right-rec with -> skip (L209),
		//    alt with ELEMENT_OPTIONS/ACTION/SEMPRED/ASSIGN/PLUS_ASSIGN (L226, L242), non-greedy inner quantifier (L263),
		//    multi-alt quantified block (L271)
		ErrorQueue scEq = new ErrorQueue();
		Grammar scParser = process(
			"grammar ScBranches;\n" +
			"noBase : 'a' noBase ;\n" +
			"singleElem : ('a' singleElem) | 'b' ;\n" +
			"labeledRr : <assoc=left> 'a' { act(); } { ok() }? x=labeledRr | 'b' ;\n" +
			"listLabeledRr : 'a' xs+=listLabeledRr | 'b' ;\n" +
			"quantCases : ('a'+?)? ('a'+ | 'b'+)* ;\n", scEq);
		assertEquals("expected zero grammar errors on ScBranches: " + scEq.errors, 0, scEq.errors.size());
		PerfLintReport scRep = new PerfLintReport(scParser);
		new StructuralCliffLint().run(scParser, scRep);
		assertTrue(hasLine(scRep.render(), "PL102", "labeledRr"));
		assertTrue(hasLine(scRep.render(), "PL102", "listLabeledRr"));

		LexerGrammar scLex = (LexerGrammar) process(
			"lexer grammar ScLexBranches;\n" +
			"fragment FRR : 'a' FRR | 'b' ;\n" +
			"USE_SKIP : FRR -> skip ;\n" +
			"ID : [a-z]+ ;\n", new ErrorQueue());
		PerfLintReport scLexRep = new PerfLintReport(scLex);
		new StructuralCliffLint().run(scLex, scLexRep);
		assertTrue(hasLine(scLexRep.render(), "PL102", "FRR"));

		// 3. LexerFastPathLint: WS with -> more (L141), nullable rule ds0.isAcceptState() (L166),
		//    nested fragment inside canReachStopOnEpsilon (L265), nullable fragment before WS (L292),
		//    -> type(ID) non-channel/skip/more/custom action (L337)
		LexerGrammar fpExtra = (LexerGrammar) process(
			"lexer grammar FpExtra;\n" +
			"fragment F2 : 'z'? ;\n" +
			"fragment F1 : F2 | ;\n" +
			"WS_MORE : ' ' -> more ;\n" +
			"WS_FRAG : F1 ' ' -> skip ;\n" +
			"TYPE_ACT : 't' -> type(ID) ;\n" +
			"ID : [a-z]+ ;\n" +
			"mode NULLABLE_MODE;\n" +
			"EMPTY_TOK : 'a'* ;\n", new ErrorQueue());
		PerfLintReport fpExtraRep = new PerfLintReport(fpExtra);
		new LexerFastPathLint().run(fpExtra, fpExtraRep);
		assertTrue(hasLine(fpExtraRep.render(), "PL301", "not statically eligible"));

		// 4. LexerRuleShadowingAnalyzer & LexerShadowingNfa:
		//    - appliesTo false cases (L51), null rule in modeRules (L94), 2 non-greedy rules (L109),
		//      tight budget > 2 rules (L115, L211), disjoint nullable rules (L135),
		//      disjoint ranges with identical active edges (Nfa L197), SetTransition(null) & SetTransition(EOF) (Nfa L170, L379)
		LexerRuleShadowingAnalyzer shad = new LexerRuleShadowingAnalyzer();
		assertFalse(shad.appliesTo(scParser));
		LexerGrammar shadNull = (LexerGrammar) process("lexer grammar ShadNull; A : 'a' ;", new ErrorQueue());
		shadNull.modes = null;
		assertFalse(shad.appliesTo(shadNull));
		shadNull.atn = null;
		assertFalse(shad.appliesTo(shadNull));

		LexerGrammar shadCases = (LexerGrammar) process(
			"lexer grammar ShadCases;\n" +
			"NG1 : 'a' .*? 'b' ;\n" +
			"NG2 : 'c' .*? 'd' ;\n" +
			"mode NULLABLE_SHAD;\n" +
			"N_A : 'a'* ;\n" +
			"N_B : 'b'* ;\n" +
			"N_C : 'c'+ ;\n" +
			"N_D : 'd'* ;\n" +
			"R_DUP : [a-z] | [A-Z] ;\n" +
			"R_DUP2 : [a-z] ;\n" +
			"EOF_SET : (EOF | 'q') ;\n", new ErrorQueue());
		// Non-greedy only mode -> !hasLaterCandidate && nfas.size() == 2 (L109)
		PerfLintReport ngRep = new PerfLintReport(shadCases);
		List<Rule> ngWithNull = new ArrayList<Rule>(shadCases.modes.get("DEFAULT_MODE"));
		ngWithNull.add(0, null);
		LexerRuleShadowingAnalyzer.analyzeMode(shadCases, "DEFAULT_MODE", ngWithNull, 100, ngRep);
		assertTrue(ngRep.render().isEmpty());
		// Nullable disjoint + duplicate minterm + tight budget = 1 (L115, L135, L211, Nfa L197)
		PerfLintReport nullRep = new PerfLintReport(shadCases);
		LexerRuleShadowingAnalyzer.analyzeMode(shadCases, "NULLABLE_SHAD", shadCases.modes.get("NULLABLE_SHAD"), 1, nullRep);
		assertTrue("Budget=1 must abort product BFS before proving PL304: " + nullRep.render(),
			nullRep.render().isEmpty());
		PerfLintReport fullNullRep = new PerfLintReport(shadCases);
		LexerRuleShadowingAnalyzer.analyzeMode(shadCases, "NULLABLE_SHAD", shadCases.modes.get("NULLABLE_SHAD"), 4096, fullNullRep);
		assertTrue(hasLine(fullNullRep.render(), "PL304", "R_DUP2"));

		// Synthetic LexerShadowingNfa with SetTransition(set == null) -> L170 & L379
		ATN synSetAtn = new ATN(ATNType.LEXER, 128);
		RuleStartState ss0 = new RuleStartState(); ss0.ruleIndex = 0;
		RuleStopState se0 = new RuleStopState(); se0.ruleIndex = 0;
		synSetAtn.addState(ss0); synSetAtn.addState(se0);
		ss0.addTransition(new org.antlr.v4.runtime.atn.SetTransition(se0, null));
		synSetAtn.ruleToStartState = new RuleStartState[] { ss0 };
		synSetAtn.ruleToStopState = new RuleStopState[] { se0 };
		Rule synRule = new Rule(shadCases, "SYN_NULL_SET", null, 1);
		synRule.index = 0;
		LexerShadowingNfa synNfa = LexerShadowingNfa.build(synSetAtn, synRule);
		assertNotNull(synNfa);
		LexerShadowingNfa.buildMintermTransitions(Collections.singletonList(synNfa));

		// 5. Additional LookaheadCliffLint, StructuralCliffLint, and LexerFastPathLint closures
		// LookaheadCliffLint: null/short decisionLOOK (L127), repeated return state in collectAfterToken (L261),
		// duplicate predIndex across arms (L432), empty args map on leading rule (L340)
		Grammar lcExtra = process(
			"grammar LcExtra;\n" +
			"s : sub 'x' | sub 'y' ;\n" +
			"sub : (eps2 | eps2) ;\n" +
			"eps2 : ( | ) ;\n" +
			"pdec : ps 'a' | ps 'b' ;\n" +
			"ps : {dupPred()}? 'k' ;\n" +
			"ea : er 'x' 'y' | er 'x' 'z' ;\n" +
			"er : 'p' 'q' ;\n", new ErrorQueue());
		lcExtra.getRule("er").args = new org.antlr.v4.tool.AttributeDict();
		if (lcExtra.decisionLOOK.size() >= 2) {
			lcExtra.decisionLOOK.set(0, null);
			lcExtra.decisionLOOK.set(1, new org.antlr.v4.runtime.misc.IntervalSet[1]);
		}
		PerfLintReport lcExtraRep = new PerfLintReport(lcExtra);
		new LookaheadCliffLint().run(lcExtra, lcExtraRep);
		assertFalse(lcExtraRep.render().isEmpty());

		// StructuralCliffLint: unwrapAlt empty LEXER_ALT_ACTION (L209), elements with EPSILON (L226),
		// unlabel 1-child ASSIGN (L242), non-QuantifierAST CLOSURE (L263), non-BLOCK quantifier child (L271),
		// unused fragment & null r.ast / undefined TOKEN_REF target (L150, L169, L176)
		org.antlr.v4.tool.ast.GrammarAST emptyLexAlt = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.LEXER_ALT_ACTION, "LEXER_ALT_ACTION"));
		assertEquals(emptyLexAlt, StructuralCliffLint.unwrapAlt(emptyLexAlt));
		org.antlr.v4.tool.ast.GrammarAST epsAlt = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT"));
		epsAlt.addChild(new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.EPSILON, "EPSILON")));
		assertTrue(StructuralCliffLint.elements(epsAlt).isEmpty());
		org.antlr.v4.tool.ast.GrammarAST badAssign = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ASSIGN, "="));
		badAssign.addChild(new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "x")));
		assertEquals(badAssign, StructuralCliffLint.unlabel(badAssign));
		org.antlr.v4.tool.ast.GrammarAST plainClosure = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.CLOSURE, "*"));
		plainClosure.addChild(new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "notABlock")));
		LexerGrammar scNullAstLex = (LexerGrammar) process(
			"lexer grammar ScNullAst; A : 'a' ; fragment UNUSED : 'u' ;", new ErrorQueue());
		scNullAstLex.getRule("A").ast.addChild(new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "NO_SUCH_FRAG")));
		scNullAstLex.getRule("A").ast.addChild(plainClosure);
		scNullAstLex.rules.put("NULL_AST_RULE", new Rule(scNullAstLex, "NULL_AST_RULE", null, 1));
		PerfLintReport scNullRep = new PerfLintReport(scNullAstLex);
		new StructuralCliffLint().run(scNullAstLex, scNullRep);
		assertTrue(hasLine(scNullRep.render(), "PL303", "UNUSED"));

		// LexerFastPathLint: null modeRules (L110), null atn.lexerActions (L313), diamond epsilon in fragment (L265, L292)
		LexerGrammar fpDia = (LexerGrammar) process(
			"lexer grammar FpDia;\n" +
			"fragment D2 : ('a' | 'b')? ;\n" +
			"fragment D1 : (D2 | D2)? ;\n" +
			"WS : (D1 | D1) ' ' -> skip ;\n" +
			"ID : [a-z]+ ;\n", new ErrorQueue());
		fpDia.modes.put("NULL_MODE", null);
		PerfLintReport fpDiaRep = new PerfLintReport(fpDia);
		new LexerFastPathLint().run(fpDia, fpDiaRep);
		assertEquals("Expected 1 PL301 fastSkipLo advisory for non-flat WS rule: " + fpDiaRep.render(),
			1, fpDiaRep.render().size());
		assertTrue(hasLine(fpDiaRep.render(), "PL301", "rule WS"));
		LexerGrammar fpNullActs = (LexerGrammar) process("lexer grammar FpNullActs; A : 'a' ;", new ErrorQueue());
		fpNullActs.atn.lexerActions = null;
		java.lang.reflect.Method inspectActM = LexerFastPathLint.class.getDeclaredMethod(
			"inspectRuleActions", ATN.class, int.class);
		inspectActM.setAccessible(true);
		Object nullActSummary = inspectActM.invoke(null, fpNullActs.atn, 0);
		for (String fieldName : new String[] { "hasMore", "hasCustom", "hasSkip", "hasChannel" }) {
			java.lang.reflect.Field f = nullActSummary.getClass().getDeclaredField(fieldName);
			f.setAccessible(true);
			assertFalse("Expected " + fieldName + " == false when lexerActions is null",
				f.getBoolean(nullActSummary));
		}
	}

	@Test
	public void testLookaheadCliffLintRemainingBranches() throws Exception {
		// 1. Context-dependent predicate in callee at depth > 0 (L432), leading rule with args (L340),
		//    and diamond epsilon inside callee returning to same follow state (L261)
		Grammar g1 = process(
			"grammar LcBranches;\n" +
			"s : p[1] 'a' | p[2] 'b' ;\n" +
			"p[int x] locals [int y] : {$x > 0 && $y == 0}? 'k' 'm' ;\n" +
			"d : sub 'x' | sub 'y' ;\n" +
			"sub : ('a' | 'a') ;\n" +
			"c1 : c2 'p' | c2 'q' ;\n" +
			"c2 : c3 ;\n" +
			"c3 : c4 ;\n" +
			"c4 : c5 ;\n" +
			"c5 : c6 ;\n" +
			"c6 : c7 ;\n" +
			"c7 : c8 ;\n" +
			"c8 : 'z' ;\n", new ErrorQueue());
		PerfLintReport rep1 = new PerfLintReport(g1);
		new LookaheadCliffLint().run(g1, rep1);
		assertFalse(rep1.render().isEmpty());

		// 2. Direct collectAfterToken:
		//    - RuleStopState with ruleIndex < 0 and ruleIndex >= callersByRule.size() hits L266!
		//    - Direct epsilon from r0Start to followOk pre-visits followOk before r1Stop pops -> L261 visited.add == false!
		ATN synAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0Start = new RuleStartState();
		RuleStopState r0Stop = makeRulePair(r0Start, 0);
		RuleStartState r1Start = new RuleStartState();
		RuleStopState r1Stop = makeRulePair(r1Start, 1);
		BasicState mid = new BasicState();
		mid.ruleIndex = 1;
		BasicState followOk = new BasicState();
		followOk.ruleIndex = 0;
		for (ATNState st : new ATNState[] { r0Start, r0Stop, r1Start, r1Stop, mid, followOk }) {
			synAtn.addState(st);
		}
		synAtn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		synAtn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		r0Start.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(r1Start, 1, 0, followOk));
		r0Start.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(followOk));
		r1Start.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(mid));
		r1Start.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r1Stop));
		mid.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(r1Stop));
		followOk.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(r0Stop, 1));

		java.lang.reflect.Method collectM = LookaheadCliffLint.class.getDeclaredMethod(
			"collectAfterToken", ATNState.class, int.class, List.class, int.class);
		collectM.setAccessible(true);
		List<List<org.antlr.v4.runtime.atn.RuleTransition>> emptyCallers = Collections.emptyList();
		assertNotNull(collectM.invoke(null, r0Start, 1, emptyCallers, 4));

		RuleStopState negStop = makeStop(synAtn, -1);
		RuleStopState oobStop = makeStop(synAtn, 99);
		assertNotNull(collectM.invoke(null, negStop, 1, emptyCallers, 4));
		assertNotNull(collectM.invoke(null, oobStop, 1, emptyCallers, 4));

		// 3. firstDeterministicTransition: long epsilon chain > MAX_PREFIX_EPSILON_HOPS & cur == null (L376)
		java.lang.reflect.Method firstDetM = LookaheadCliffLint.class.getDeclaredMethod(
			"firstDeterministicTransition", ATNState.class, boolean.class);
		firstDetM.setAccessible(true);
		assertEquals(null, firstDetM.invoke(null, null, false));
		BasicState chainHead = new BasicState();
		BasicState prev = chainHead;
		for (int i = 0; i < 40; i++) {
			BasicState nxt = new BasicState();
			prev.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(nxt));
			prev = nxt;
		}
		assertEquals(null, firstDetM.invoke(null, chainHead, false));

		// 4. recordAstStates (L477, L483), locateDecision (L494, L497), indexCallersByRule (L503, L518),
		//    suggestFactoring with null altFirst[a] & null calleeRule (L333, L340), and nil LOOK alt (L132)
		java.lang.reflect.Method recAstM = LookaheadCliffLint.class.getDeclaredMethod(
			"recordAstStates", org.antlr.v4.tool.ast.GrammarAST.class, org.antlr.v4.tool.ast.GrammarAST[].class);
		recAstM.setAccessible(true);
		GrammarAST[] stMap = new GrammarAST[2];
		GrammarAST nNeg = makeIdAstWithState(-1);
		GrammarAST nOob = makeIdAstWithState(99);
		GrammarAST nDup = makeIdAstWithState(0);
		nDup.addChild(new org.antlr.runtime.tree.CommonTree(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "raw")));
		recAstM.invoke(null, nNeg, stMap);
		recAstM.invoke(null, nOob, stMap);
		recAstM.invoke(null, nDup, stMap);
		recAstM.invoke(null, nDup, stMap); // map[0] != null on 2nd pass

		java.lang.reflect.Method locateM = LookaheadCliffLint.class.getDeclaredMethod(
			"locateDecision", org.antlr.v4.runtime.atn.DecisionState.class, org.antlr.v4.tool.ast.GrammarAST[].class, Rule.class);
		locateM.setAccessible(true);
		org.antlr.v4.runtime.atn.BasicBlockStartState negDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		negDec.stateNumber = -1;
		org.antlr.v4.runtime.atn.BasicBlockStartState oobDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		oobDec.stateNumber = 99;
		Rule emptyAstRule = new Rule(g1, "emptyAst", new org.antlr.v4.tool.ast.RuleAST(org.antlr.v4.parse.ANTLRParser.RULE), 1);
		Rule nullAstRule = new Rule(g1, "nullAst", null, 1);
		assertEquals(null, locateM.invoke(null, negDec, stMap, null));
		assertEquals(null, locateM.invoke(null, oobDec, stMap, nullAstRule));
		assertEquals(null, locateM.invoke(null, oobDec, stMap, emptyAstRule));

		java.lang.reflect.Method idxCallersM = LookaheadCliffLint.class.getDeclaredMethod("indexCallersByRule", ATN.class);
		idxCallersM.setAccessible(true);
		ATN noRulesAtn = new ATN(ATNType.PARSER, 4);
		BasicState callerSt = new BasicState(); noRulesAtn.addState(callerSt);
		RuleStartState badNegTarget = new RuleStartState(); badNegTarget.ruleIndex = -1;
		RuleStartState badOobTarget = new RuleStartState(); badOobTarget.ruleIndex = 5;
		callerSt.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(badNegTarget, -1, 0, callerSt));
		callerSt.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(badOobTarget, 5, 0, callerSt));
		assertTrue(((List<?>) idxCallersM.invoke(null, noRulesAtn)).isEmpty());
		noRulesAtn.ruleToStartState = new RuleStartState[1];
		assertEquals(1, ((List<?>) idxCallersM.invoke(null, noRulesAtn)).size());

		// Nil LOOK alt (L132) & null altFirst / null calleeRule in suggestFactoring (L333, L340)
		Grammar gNil = process("grammar LcNil; s : sub 'a' | sub 'b' ; sub : 'k' ;", new ErrorQueue());
		org.antlr.v4.runtime.misc.IntervalSet[] look0 = gNil.decisionLOOK.get(0);
		if (look0 != null && look0.length >= 2) {
			look0[1] = new org.antlr.v4.runtime.misc.IntervalSet();
		}
		gNil.indexToRule.set(gNil.getRule("sub").index, null);
		PerfLintReport nilRep = new PerfLintReport(gNil);
		new LookaheadCliffLint().run(gNil, nilRep);
		assertTrue("Expected zero lookahead collisions once alt 1 lookahead is empty: " + nilRep.render(),
			nilRep.render().isEmpty());
		java.lang.reflect.Method sugM = LookaheadCliffLint.class.getDeclaredMethod(
			"findSharedPrefixHint", Grammar.class, org.antlr.v4.runtime.atn.DecisionState.class,
			org.antlr.v4.runtime.misc.IntervalSet[].class, org.antlr.v4.runtime.misc.IntervalSet.class);
		sugM.setAccessible(true);
		org.antlr.v4.runtime.misc.IntervalSet col = org.antlr.v4.runtime.misc.IntervalSet.of(1);
		assertEquals(null, sugM.invoke(null, gNil, gNil.atn.decisionToState.get(0),
			new org.antlr.v4.runtime.misc.IntervalSet[] { null, col }, col));

		// 5. LexerShadowingNfa remaining branches: rule.index < 0 / >= len (L115),
		//    EOF / predicate / fragment-calling-EOF-and-pred (L120, L279), SetTransition with set == null (L170, L379)
		LexerGrammar shadLex = (LexerGrammar) process(
			"lexer grammar ShadEdges;\n" +
			"fragment F_EOF : EOF ;\n" +
			"fragment F_PRED : {ok()}? 'a' ;\n" +
			"R_EOF : 'x' F_EOF ;\n" +
			"R_PRED : 'y' F_PRED ;\n" +
			"R_BOTH : F_EOF F_PRED ;\n" +
			"R_OK : [a-z]+ ;\n", new ErrorQueue());
		assertEquals(null, LexerShadowingNfa.build(shadLex.atn, shadLex.getRule("R_EOF")));
		assertEquals(null, LexerShadowingNfa.build(shadLex.atn, shadLex.getRule("R_PRED")));
		assertEquals(null, LexerShadowingNfa.build(shadLex.atn, shadLex.getRule("R_BOTH")));
		Rule negIdxRule = new Rule(shadLex, "NEG_IDX", null, 1); negIdxRule.index = -1;
		Rule oobIdxRule = new Rule(shadLex, "OOB_IDX", null, 1); oobIdxRule.index = 999;
		assertEquals(null, LexerShadowingNfa.build(shadLex.atn, negIdxRule));
		assertEquals(null, LexerShadowingNfa.build(shadLex.atn, oobIdxRule));

		ATN nullSetAtn = new ATN(ATNType.LEXER, 128);
		RuleStartState ns0 = new RuleStartState(); ns0.ruleIndex = 0;
		RuleStopState ne0 = new RuleStopState(); ne0.ruleIndex = 0;
		nullSetAtn.addState(ns0); nullSetAtn.addState(ne0);
		org.antlr.v4.runtime.atn.SetTransition nullSetTr = new org.antlr.v4.runtime.atn.SetTransition(ne0, null);
		java.lang.reflect.Field stSetF = org.antlr.v4.runtime.atn.SetTransition.class.getDeclaredField("set");
		stSetF.setAccessible(true);
		stSetF.set(nullSetTr, null);
		ns0.addTransition(nullSetTr);
		nullSetAtn.ruleToStartState = new RuleStartState[] { ns0 };
		nullSetAtn.ruleToStopState = new RuleStopState[] { ne0 };
		Rule nsRule = new Rule(shadLex, "NS_RULE", null, 1); nsRule.index = 0;
		LexerShadowingNfa nsNfa = LexerShadowingNfa.build(nullSetAtn, nsRule);
		assertNotNull(nsNfa);
		LexerShadowingNfa.buildMintermTransitions(Collections.singletonList(nsNfa));
	}
}
