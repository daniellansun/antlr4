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
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Tail line and branch coverage for {@link PredicatePurityAnalyzer},
 * {@link LexerFastPathLint}, {@link StructuralCliffLint},
 * {@link LexerShadowingNfa}, and {@link BasicSemanticCheckEngine}.
 */
public class TestCovToolCoreLintAndNfaTail {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("LintTail.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "LintTail.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testPredicatePurityAnalyzerAndBasicSemanticCheckTail() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. PredicatePurityAnalyzer:
		//    - computeRuleReachesPostPred on null grammar, lexer grammar, empty sempreds (L284-288!)
		//    - TraversalScratch.nextStamp wraparound from Integer.MAX_VALUE -> resets visited array and returns 1 (L197-199!)
		//    - canReachPureEpsilon when start == targetEnd -> returns true immediately (L475-476!)
		assertEquals(0, PredicatePurityAnalyzer.computeRuleReachesPostPred(null).length);
		LexerGrammar lg = (LexerGrammar) process("lexer grammar LexPpa; A : 'a' ;", eq);
		assertEquals(1, PredicatePurityAnalyzer.computeRuleReachesPostPred(lg).length);
		Grammar noPredG = process("grammar NoPredPpa; s : 'a' ;", eq);
		boolean[] none = PredicatePurityAnalyzer.computeRuleReachesPostPred(noPredG);
		assertEquals(1, none.length);
		assertFalse(none[0]);

		Class<?> scratchCls = null;
		for (Class<?> c : PredicatePurityAnalyzer.class.getDeclaredClasses()) {
			if ("TraversalScratch".equals(c.getSimpleName())) {
				scratchCls = c;
				break;
			}
		}
		assertNotNull(scratchCls);
		Method nextStampM = scratchCls.getDeclaredMethod("nextStamp", int[].class, int.class);
		nextStampM.setAccessible(true);
		int[] visited = new int[] { 5, 9, 12 };
		assertEquals(Integer.valueOf(1), nextStampM.invoke(null, visited, -1));
		assertEquals(0, visited[0]);
		assertEquals(0, visited[2]);

		Constructor<?> scratchCtor = scratchCls.getDeclaredConstructor(ATN.class);
		scratchCtor.setAccessible(true);
		Object scratch = scratchCtor.newInstance(noPredG.atn);
		Method canReachM = PredicatePurityAnalyzer.class.getDeclaredMethod(
			"canReachPureEpsilon", ATNState.class, ATNState.class, int.class, boolean[].class, scratchCls);
		canReachM.setAccessible(true);
		ATNState st0 = noPredG.atn.ruleToStartState[0];
		assertEquals(Boolean.TRUE, canReachM.invoke(null, st0, st0, 0, new boolean[1], scratch));
		BasicState outOfBounds = new BasicState(); outOfBounds.stateNumber = -1;
		assertEquals(Boolean.FALSE, canReachM.invoke(null, outOfBounds, st0, 0, new boolean[1], scratch));

		// 2. BasicSemanticCheckEngine remaining error & warning branches:
		//    - duplicate options / duplicate tokens / duplicate imports (L648, L651, L654)
		//    - lowercase rule in lexer grammar (L691), illegal lexer block option (L825), illegal grammar option (L844)
		//    - caseInsensitive option true/false/bad (L857)
		String[] semErrGrammars = {
			"grammar DupOpts; options { language=Java; } options { superClass=Parser; } s : 'a' ;",
			"grammar DupToks; tokens { A } tokens { B } s : A B ;",
			"grammar BadGramOpt; options { bogusOpt=1; } s : 'a' ;",
			"lexer grammar LexBad; lowerRule : 'a' ; A : (options { bogus=1; }: 'a') ;",
			"lexer grammar LexCase; options { caseInsensitive = true; } A : 'a' ;"
		};
		for (int i = 0; i < semErrGrammars.length; i++) {
			ErrorQueue q = new ErrorQueue();
			Grammar semG = process(semErrGrammars[i], q);
			assertNotNull(semG);
			if (i < 4) {
				assertFalse("expected semantic errors/warnings for case " + i, q.errors.isEmpty() && q.warnings.isEmpty());
			}
		}
	}

	@Test
	public void testLexerFastPathStructuralCliffAndShadowingNfaTail() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. LexerFastPathLint:
		//    - non-lexer grammar returns immediately (L76)
		//    - lexer grammar with fragment rule (L120-121), null-ast rule (L120-121), empty mode (L110),
		//      two skip WS rules + two channel(HIDDEN) WS rules (L142-145, L337), empty lexerActions (L313)
		LexerFastPathLint lfp = new LexerFastPathLint();
		Grammar parserG = process("grammar NotLex; s : 'a' ;", eq);
		assertFalse(lfp.appliesTo(parserG));
		assertFalse(lfp.appliesTo(null));

		LexerGrammar lg = (LexerGrammar) process(
			"lexer grammar LfpTail;\n" +
			"channels { EXTRA }\n" +
			"WS1 : [ \\t]+ -> skip ;\n" +
			"WS2 : [\\r\\n]+ -> skip ;\n" +
			"H1 : ' ' -> channel(HIDDEN) ;\n" +
			"H2 : '\\t' -> channel(EXTRA) ;\n" +
			"ID : [a-z]+ ;\n" +
			"fragment FRAG : [0-9] ;\n", eq);
		lg.modes.put("EMPTY_MODE", Collections.<Rule>emptyList());
		Rule nullAstLexRule = new Rule(lg, "NULL_AST_TOK", null, lg.rules.size());
		lg.modes.get("DEFAULT_MODE").add(nullAstLexRule);
		PerfLintReport lRep = new PerfLintReport(lg);
		lfp.run(lg, lRep);
		assertNotNull(lRep.render());

		// Also run on a minimal lexer with zero lexer actions (L313)
		LexerGrammar lgNoActs = (LexerGrammar) process("lexer grammar LfpNoAct; A : 'a' ;", eq);
		PerfLintReport naRep = new PerfLintReport(lgNoActs);
		lfp.run(lgNoActs, naRep);
		assertNotNull(naRep.render());

		// 2. StructuralCliffLint:
		//    - Rule with null ast skipped (L61-62!)
		//    - unused fragment rule (L176 PL107), non-greedy inner quantifier (L120, L263), ASSIGN/PLUS_ASSIGN labels (L242)
		//    - extractInnerQuantifier on 0-child QuantifierAST -> returns null (L267-268!)
		StructuralCliffLint scLint = new StructuralCliffLint();
		Grammar scG = process(
			"grammar ScTail;\n" +
			"s : x=('a'+?)+ xs+=ID ;\n" +
			"ID : [a-z]+ ;\n", eq);
		scG.rules.put("__nullAstRule", new Rule(scG, "__nullAstRule", null, scG.rules.size()));
		PerfLintReport scRep = new PerfLintReport(scG);
		scLint.run(scG, scRep);
		assertNotNull(scRep.render());

		LexerGrammar scLex = (LexerGrammar) process(
			"lexer grammar ScLexTail;\n" +
			"A : ('a'+?)+ -> skip ;\n" +
			"fragment UNUSED_FRAG : 'z' ;\n", eq);
		PerfLintReport scLexRep = new PerfLintReport(scLex);
		scLint.run(scLex, scLexRep);
		List<String> scLexLines = scLexRep.render();
		assertFalse("expected PL107 for UNUSED_FRAG", scLexLines.isEmpty());

		Method extractInnerM = StructuralCliffLint.class.getDeclaredMethod(
			"singleQuantifiedElement", org.antlr.v4.tool.ast.GrammarAST.class);
		extractInnerM.setAccessible(true);
		OptionalBlockAST emptyQuant = new OptionalBlockAST(
			ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null);
		assertNull(extractInnerM.invoke(null, emptyQuant));

		// 3. LexerShadowingNfa:
		//    - rule with EOF / predicate / out-of-range ruleIndex / null start state / RangeTransition & SetTransition with EOF
		LexerGrammar shLex = (LexerGrammar) process(
			"lexer grammar ShTail;\n" +
			"P1 : {true}? 'a' ;\n" +
			"E1 : 'b' EOF ;\n" +
			"R1 : 'a'..'z' ;\n" +
			"S1 : [0-9] ;\n" +
			"S2 : '5' ;\n", eq);
		LexerRuleShadowingAnalyzer shLint = new LexerRuleShadowingAnalyzer();
		PerfLintReport shRep = new PerfLintReport(shLex);
		shLint.run(shLex, shRep);
		assertFalse("expected shadowing finding for S2 shadowed by S1", shRep.render().isEmpty());

		// Direct test of LexerShadowingNfa.matchesEof (L375, L379) & build on invalid ruleIndex / null start (L115, L285)
		Method isEofM = LexerShadowingNfa.class.getDeclaredMethod(
			"matchesEof", org.antlr.v4.runtime.atn.Transition.class);
		isEofM.setAccessible(true);
		BasicState dummyTgt = new BasicState();
		assertEquals(Boolean.TRUE, isEofM.invoke(null, new RangeTransition(dummyTgt, Token.EOF, 'a')));
		assertEquals(Boolean.FALSE, isEofM.invoke(null, new RangeTransition(dummyTgt, 'a', 'z')));
		assertEquals(Boolean.TRUE, isEofM.invoke(null, new SetTransition(dummyTgt, IntervalSet.of(Token.EOF))));
		assertEquals(Boolean.FALSE, isEofM.invoke(null, new SetTransition(dummyTgt, IntervalSet.of('a'))));

		// Rule with invalid ruleIndex (-1) returns null cleanly (L115)
		Rule badIdxRule = new Rule(shLex, "BAD", null, -1);
		assertNull(LexerShadowingNfa.build(shLex.atn, badIdxRule));

		// ATN with null RuleStartState for rule 0 returns null cleanly (L285)
		ATN nullRsAtn = new ATN(ATNType.LEXER, 128);
		nullRsAtn.ruleToStartState = new RuleStartState[] { null };
		nullRsAtn.ruleToStopState = new RuleStopState[] { new RuleStopState() };
		Rule r0 = new Rule(shLex, "R0", null, 0);
		assertNull(LexerShadowingNfa.build(nullRsAtn, r0));
	}

	@Test
	public void testSymbolChecksAmbiguityAndZeroTokenCycleFinal() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. SymbolChecks: getBaseContextRule fallback (L352-353 -> 0 L_miss!) + checkRuleArgs missing/extra args (L602-612)
		Grammar argG = process(
			"grammar SymFinal;\n" +
			"s : needsArg noArg[1] missingRule[2] ;\n" +
			"needsArg[int x] : 'a' ;\n" +
			"noArg : 'b' ;\n", eq);
		assertFalse("missing/extra rule args must report semantic errors", eq.errors.isEmpty());

		Grammar okSymG = process(
			"grammar SymOk;\n" +
			"s : needsArg[1] noArg ;\n" +
			"needsArg[int x] : 'a' ;\n" +
			"noArg : 'b' ;\n", new ErrorQueue());
		SymbolChecks sc = new SymbolChecks(okSymG, new SymbolCollector(okSymG));
		sc.process();
		sc.nameToRuleMap.clear(); // force fallback to g.getRule(baseContext) on L352-353!
		Method getBaseM = SymbolChecks.class.getDeclaredMethod("getBaseContextRule", Rule.class);
		getBaseM.setAccessible(true);
		Rule noArgRule = okSymG.getRule("noArg");
		assertNotNull(noArgRule);
		assertNull("rule without baseContext option returns null", getBaseM.invoke(sc, noArgRule));
		Rule aliasRule = new Rule(okSymG, "aliasR", noArgRule.ast, 99) {
			@Override public String getBaseContext() { return "needsArg"; }
		};
		assertEquals(okSymG.getRule("needsArg"), getBaseM.invoke(sc, aliasRule));
		Rule selfBase = new Rule(okSymG, "selfB", noArgRule.ast, 100) {
			@Override public String getBaseContext() { return "selfB"; }
		};
		assertNull(getBaseM.invoke(sc, selfBase));

		// 2. AmbiguityCounterexampleLint remaining branches (L86-88, L115-127)
		Grammar poAmb = process(
			"parser grammar PoAmb;\n" +
			"tokens { A, B }\n" +
			"s : x | y ;\n" +
			"x : A B ;\n" +
			"y : A B ;\n", new ErrorQueue());
		poAmb.getRule("s").ast = null;
		AmbiguityCounterexampleLint ambLint = new AmbiguityCounterexampleLint();
		PerfLintReport ambRep = new PerfLintReport(poAmb);
		ambLint.run(poAmb, ambRep);
		List<String> ambLines = ambRep.render();
		assertFalse("expected PL102 on parser-only ambiguous grammar", ambLines.isEmpty());
		assertTrue("expected token-level witness text: " + ambLines, ambLines.get(0).contains("token-level witness"));

		// 3. ZeroTokenCycleLint remaining branches (L82, L87, L152, L276-317)
		Grammar zG = process("grammar ZFinal; a : 'x' ; b : 'y' ;", new ErrorQueue());
		ATN zAtn = new ATN(ATNType.PARSER, 4);
		zAtn.ruleToStartState = new RuleStartState[2];
		zAtn.ruleToStopState = new RuleStopState[2];
		for (int i = 0; i < 2; i++) {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = i;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = i;
			rs.stopState = stop;
			zAtn.addState(rs); zAtn.addState(stop);
			zAtn.ruleToStartState[i] = rs; zAtn.ruleToStopState[i] = stop;
		}
		zAtn.ruleToStartState[0].addTransition(new RuleTransition(zAtn.ruleToStartState[1], 1, 0, zAtn.ruleToStopState[0]));
		zAtn.ruleToStartState[1].addTransition(new RuleTransition(zAtn.ruleToStartState[0], 0, 0, zAtn.ruleToStopState[1]));
		zAtn.ruleToStartState[0].addTransition(new RuleTransition(zAtn.ruleToStartState[0], -1, 0, zAtn.ruleToStopState[0]));
		StarLoopEntryState emptyLoop = new StarLoopEntryState();
		emptyLoop.ruleIndex = 0; emptyLoop.decision = 0;
		zAtn.addState(emptyLoop);
		zAtn.decisionToState.add(emptyLoop);
		zG.atn = zAtn;
		zG.indexToRule.set(0, null);
		zG.indexToRule.get(1).ast = null;
		PerfLintReport zRep = new PerfLintReport(zG);
		new ZeroTokenCycleLint().run(zG, zRep);
		List<String> zLines = zRep.render();
		assertEquals(1, zLines.size());
		assertTrue("expected #0 fallback in PL104: " + zLines.get(0), zLines.get(0).contains("#0"));

		// 4. SoftKeywordPostDomAnalyzer (L61 -> 0L!) & SoftKeywordDecisionAnalyzer (L194, L244, L317, L355 -> 0L!)
		ErrorQueue skEq = new ErrorQueue();
		Grammar skG = process(
			"grammar SkDeep;\n" +
			"prog : stmt | 'z' ;\n" +
			"stmt\n" +
			"  : 'a' 'b' 'c' 'd' 'e' 'f' 'g' 'h' 'i' ID<text='kw'>\n" +
			"  | 'a' 'b' 'c' 'd' 'e' 'f' 'g' 'h' 'i' ID\n" +
			"  | 'x' expr\n" +
			"  | ID<text='kw'> expr\n" +
			"  ;\n" +
			"expr : expr '+' expr | ID<text='kw'> | ID ;\n" +
			"ID : [a-z]+ ;\n", skEq);
		assertNotNull(skG.atn);

		// Directly hit armsSharePrefixToSite > MAX_HOIST_DEPTH (L244) and epsilon-transition skip (L317, L355)
		ATN synAtn = new ATN(ATNType.PARSER, 4);
		BasicState a0 = new BasicState(); a0.stateNumber = 0; synAtn.addState(a0);
		BasicState b0 = new BasicState(); b0.stateNumber = 1; synAtn.addState(b0);
		BasicState epsA = new BasicState(); epsA.stateNumber = 2; synAtn.addState(epsA);
		BasicState epsB = new BasicState(); epsB.stateNumber = 3; synAtn.addState(epsB);
		BasicState curA = a0;
		BasicState curB = b0;
		for (int i = 0; i < 18; i++) {
			BasicState na = new BasicState(); na.stateNumber = synAtn.states.size(); synAtn.addState(na);
			BasicState nb = new BasicState(); nb.stateNumber = synAtn.states.size(); synAtn.addState(nb);
			curA.addTransition(new AtomTransition(na, 1));
			curB.addTransition(new AtomTransition(nb, 1));
			curA = na;
			curB = nb;
		}
		// Epsilon-only wrapper states ahead of a0/b0 so collectTokenEdges & anyCompetingStateMatchesToken
		// skip epsilon transitions (L317, L355) without triggering mixed-transition stderr warnings.
		epsA.addTransition(new EpsilonTransition(a0));
		epsB.addTransition(new EpsilonTransition(b0));
		BasicState endA = new BasicState(); endA.stateNumber = synAtn.states.size(); synAtn.addState(endA);
		AtomTransition siteTr = new AtomTransition(endA, 2);
		curA.addTransition(siteTr);
		curB.addTransition(new WildcardTransition(endA));
		SoftKeywordLowerer.SoftSite fakeSite = new SoftKeywordLowerer.SoftSite(
			null, null, curA, siteTr, "'kw'", "kw");
		Method armsShareM = SoftKeywordDecisionAnalyzer.class.getDeclaredMethod(
			"armsSharePrefixToSite", ATN.class, ATNState.class, ATNState.class, SoftKeywordLowerer.SoftSite.class);
		armsShareM.setAccessible(true);
		assertEquals(Boolean.FALSE, armsShareM.invoke(null, synAtn, epsA, epsB, fakeSite));

		Method anyCompM = SoftKeywordDecisionAnalyzer.class.getDeclaredMethod(
			"anyCompetingStateMatchesToken", ATN.class, Set.class, SoftKeywordLowerer.SoftSite.class);
		anyCompM.setAccessible(true);
		Class<?> sfCls = Class.forName("org.antlr.v4.semantics.SoftKeywordDecisionAnalyzer$StateFrame");
		Constructor<?> sfCtor = sfCls.getDeclaredConstructors()[0];
		sfCtor.setAccessible(true);
		Set<Object> compSet = new HashSet<Object>();
		compSet.add(sfCtor.newInstance(epsB, null));
		compSet.add(sfCtor.newInstance(curB, null));
		assertEquals(Boolean.TRUE, anyCompM.invoke(null, synAtn, compSet, fakeSite));

		// 5. BasicSemanticCheckEngine altLabelToRuleName missing key (L580 -> 0L!)
		Grammar bscG = process("grammar BscAlt; s : 'a' #LblA | 'b' #LblB ;", new ErrorQueue());
		BasicSemanticCheckEngine bsce = new BasicSemanticCheckEngine(bscG, new RuleCollectorData(bscG));
		bsce.finishRule(bscG.getRule("s").ast, null, null);
		assertEquals(2, bscG.getRule("s").getAltLabels().size());

		// 6. LexerFastPathLint remaining branches: non-lexer, channel(HIDDEN), dual skip WS, empty lexerActions (L76, L110, L142, L313, L337)
		LexerFastPathLint fastLint = new LexerFastPathLint();
		assertFalse(fastLint.appliesTo(bscG));

		LexerGrammar chanLg = new LexerGrammar(
			"lexer grammar ChanFast;\n" +
			"ID : [a-z]+ ;\n" +
			"WS1 : [ \\t]+ -> skip ;\n" +
			"WS2 : [ \\r\\n]+ -> skip ;\n" +
			"WS3 : '\\u000B'+ -> channel(HIDDEN) ;\n");
		Tool lexTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		lexTool.process(chanLg, false);
		assertTrue(fastLint.appliesTo(chanLg));
		PerfLintReport lexFastRep = new PerfLintReport(chanLg);
		fastLint.run(chanLg, lexFastRep);
		assertNotNull(lexFastRep.render());
		chanLg.modes.put("EMPTY_MODE", Collections.<Rule>emptyList());
		fastLint.run(chanLg, new PerfLintReport(chanLg));
		LexerGrammar noActLg = new LexerGrammar("lexer grammar NoActLex; A : 'a' ;");
		lexTool.process(noActLg, false);
		fastLint.run(noActLg, new PerfLintReport(noActLg));
		chanLg.modes = null;
		assertFalse(fastLint.appliesTo(chanLg));
		chanLg.atn = null;
		assertFalse(fastLint.appliesTo(chanLg));

		// 7. ActionPredicatePurityLint remaining branches: decrement '--' in action (L291), null/empty actions (L160, L212, L223)
		Grammar decG = process(
			"grammar DecAct;\n" +
			"s : 'a' { count--; } 'b' | 'a' 'c' ;\n", new ErrorQueue());
		PerfLintReport decRep = new PerfLintReport(decG);
		new ActionPredicatePurityLint().run(decG, decRep);
		assertNotNull(decRep.render());

		// 8. SoftKeywordLowerer remaining branches: lexer rule, empty literal, non-Java target (L95, L117, L161)
		ErrorQueue skValEq = new ErrorQueue();
		Tool skValTool = ToolTestSupport.newQuietTool(skValEq);
		Grammar skValG = skValTool.createGrammar(skValTool.parse("SkVal.g4", new ANTLRStringStream(
			"grammar SkVal; s : ID ; ID : [a-z]+ ;")));
		skValG.fileName = "SkVal.g4";
		skValTool.process(skValG, false);
		TerminalAST tokAst = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		TerminalAST emptyLit = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "''"));
		assertFalse(SoftKeywordLowerer.validateOption(skValG, "ID", tokAst, null, emptyLit));
		assertFalse(SoftKeywordLowerer.validateOption(skValG, "s", tokAst, null, emptyLit));
		assertFalse(skValEq.errors.isEmpty());

		// 9. LookaheadCliffLint on left-recursive rule & SLL(2) collision (L490-492, L185, L340)
		Grammar lcG = process(
			"grammar LcCliff;\n" +
			"e : e '+' e | a[1] | b ;\n" +
			"a[int k] : 'x' 'y' ;\n" +
			"b : 'x' 'y' 'z' ;\n", new ErrorQueue());
		PerfLintReport lcRep = new PerfLintReport(lcG);
		new LookaheadCliffLint().run(lcG, lcRep);
		assertNotNull(lcRep.render());
	}
}
