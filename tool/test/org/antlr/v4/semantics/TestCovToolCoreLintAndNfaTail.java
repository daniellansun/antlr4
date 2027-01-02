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

	private static BasicState addBasicState(ATN atn) {
		BasicState s = new BasicState();
		s.stateNumber = atn.states.size();
		atn.addState(s);
		return s;
	}

	private static RuleStopState makeRulePair(RuleStartState start, int ruleIndex) {
		start.ruleIndex = ruleIndex;
		RuleStopState stop = new RuleStopState();
		stop.ruleIndex = ruleIndex;
		start.stopState = stop;
		return stop;
	}

	private static void assertActionSummary(Object summary, boolean hasMore, boolean hasCustom,
											boolean hasSkip, boolean hasChannel) throws Exception
	{
		Class<?> cls = summary.getClass();
		java.lang.reflect.Field fMore = cls.getDeclaredField("hasMore");
		java.lang.reflect.Field fCustom = cls.getDeclaredField("hasCustom");
		java.lang.reflect.Field fSkip = cls.getDeclaredField("hasSkip");
		java.lang.reflect.Field fChannel = cls.getDeclaredField("hasChannel");
		fMore.setAccessible(true);
		fCustom.setAccessible(true);
		fSkip.setAccessible(true);
		fChannel.setAccessible(true);
		assertEquals("hasMore", hasMore, fMore.getBoolean(summary));
		assertEquals("hasCustom", hasCustom, fCustom.getBoolean(summary));
		assertEquals("hasSkip", hasSkip, fSkip.getBoolean(summary));
		assertEquals("hasChannel", hasChannel, fChannel.getBoolean(summary));
	}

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
		assertTrue("Dual skip whitespace rules must emit PL301: " + lRep.render(),
			lRep.render().toString().contains("PL301"));

		// Also run on a minimal lexer with zero lexer actions (L313)
		LexerGrammar lgNoActs = (LexerGrammar) process("lexer grammar LfpNoAct; A : 'a' ;", eq);
		PerfLintReport naRep = new PerfLintReport(lgNoActs);
		lfp.run(lgNoActs, naRep);
		assertTrue("Single-rule lexer without actions must emit zero advisories: " + naRep.render(),
			naRep.render().isEmpty());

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
		assertTrue("Non-greedy inner quantifier must not emit PL103: " + scRep.render(),
			scRep.render().isEmpty());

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
		BasicState a0 = addBasicState(synAtn);
		BasicState b0 = addBasicState(synAtn);
		BasicState epsA = addBasicState(synAtn);
		BasicState epsB = addBasicState(synAtn);
		BasicState curA = a0;
		BasicState curB = b0;
		for (int i = 0; i < 18; i++) {
			BasicState na = addBasicState(synAtn);
			BasicState nb = addBasicState(synAtn);
			curA.addTransition(new AtomTransition(na, 1));
			curB.addTransition(new AtomTransition(nb, 1));
			curA = na;
			curB = nb;
		}
		// Epsilon-only wrapper states ahead of a0/b0 so collectTokenEdges & anyCompetingStateMatchesToken
		// skip epsilon transitions (L317, L355) without triggering mixed-transition stderr warnings.
		epsA.addTransition(new EpsilonTransition(a0));
		epsB.addTransition(new EpsilonTransition(b0));
		BasicState endA = addBasicState(synAtn);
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
		Class<?> cfCls = Class.forName("org.antlr.v4.semantics.SoftKeywordDecisionAnalyzer$CallFrame");
		Class<?> sfCls = Class.forName("org.antlr.v4.semantics.SoftKeywordDecisionAnalyzer$StateFrame");
		Constructor<?> sfCtor = sfCls.getDeclaredConstructor(ATNState.class, cfCls);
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
		assertFalse("Expected PL302 advisory for dual skip whitespace rules: " + lexFastRep.render(),
			lexFastRep.render().isEmpty());
		chanLg.modes.put("EMPTY_MODE", Collections.<Rule>emptyList());
		PerfLintReport emptyModeRep = new PerfLintReport(chanLg);
		fastLint.run(chanLg, emptyModeRep);
		assertEquals(lexFastRep.render(), emptyModeRep.render());
		LexerGrammar noActLg = new LexerGrammar("lexer grammar NoActLex; A : 'a' ;");
		lexTool.process(noActLg, false);
		PerfLintReport noActRep = new PerfLintReport(noActLg);
		fastLint.run(noActLg, noActRep);
		assertTrue("Simple single-rule lexer must emit no fast-path advisories: " + noActRep.render(),
			noActRep.render().isEmpty());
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
		assertTrue("Action without predicates must emit no PL108/PL109: " + decRep.render(),
			decRep.render().isEmpty());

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
		assertEquals("Expected 1 PL101 lookahead-cliff advisory on rule e: " + lcRep.render(),
			1, lcRep.render().size());
		assertTrue("Expected PL101 on rule e: " + lcRep.render(),
			lcRep.render().get(0).contains("PL101") && lcRep.render().get(0).contains("in rule e"));
	}

	@Test
	public void testIter4SemanticsLinterBranchClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool lexTool = ToolTestSupport.newQuietTool(eq);

		// 1. LexerFastPathLint:
		//    - L141: WS rule with -> more AND non-WS rule with custom action
		//    - L166: nullable lexer rule (ds0.isAcceptState() == true)
		//    - L265 & L292: fragment calling fragment + nullable fragment called twice in diamond before WS
		//    - L326: synthetic ActionTransition with actionIndex = -1 and actionIndex = 999
		LexerGrammar fpEdgeLg = (LexerGrammar) lexTool.createGrammar(lexTool.parse("FpEdge.g4", new ANTLRStringStream(
			"lexer grammar FpEdge;\n" +
			"EMPTY : 'a'* ;\n" +
			"WS_MORE : [ \\t]+ -> more ;\n" +
			"ACT_NON_WS : 'x' { int v = 0; } ;\n" +
			"DIAMOND : (F_NULL | F_NULL) ' ' -> skip ;\n" +
			"fragment F_NULL : F_INNER? ;\n" +
			"fragment F_INNER : 'z' ;\n")));
		fpEdgeLg.fileName = "FpEdge.g4";
		lexTool.process(fpEdgeLg, false);
		PerfLintReport fpRep = new PerfLintReport(fpEdgeLg);
		new LexerFastPathLint().run(fpEdgeLg, fpRep);
		assertFalse("expected PL301 advisories for nullable/more lexer rules", fpRep.render().isEmpty());

		// Also run LexerFastPathLint on non-nullable grammar with OOB/negative ActionTransition indices (L326)
		LexerGrammar actIdxLg = (LexerGrammar) lexTool.createGrammar(lexTool.parse("ActIdx.g4", new ANTLRStringStream(
			"lexer grammar ActIdx;\nA : 'a' -> skip ;\n")));
		actIdxLg.fileName = "ActIdx.g4";
		lexTool.process(actIdxLg, false);
		ATNState aStart = actIdxLg.atn.ruleToStartState[actIdxLg.getRule("A").index];
		ATNState aStop = actIdxLg.atn.ruleToStopState[actIdxLg.getRule("A").index];
		aStart.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(aStop, 0, -1, false));
		aStart.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(aStop, 0, 999, false));
		Method inspectActM = LexerFastPathLint.class.getDeclaredMethod("inspectRuleActions", ATN.class, int.class);
		inspectActM.setAccessible(true);
		Object actSummary = inspectActM.invoke(null, actIdxLg.atn, 0);
		assertActionSummary(actSummary, false, false, true, false);

		// L265 diamond epsilon inside canReachStopOnEpsilon + L292 visited followState in matchesAnyLeadingChar
		ATN diaEpsAtn = new ATN(ATNType.LEXER, 4);
		BasicState ds = new BasicState();
		BasicState dl = new BasicState();
		BasicState dr = new BasicState();
		BasicState dj = new BasicState();
		for (ATNState st : new ATNState[] { ds, dl, dr, dj }) {
			diaEpsAtn.addState(st);
		}
		ds.addTransition(new EpsilonTransition(dl));
		ds.addTransition(new EpsilonTransition(dr));
		dl.addTransition(new EpsilonTransition(dj));
		dr.addTransition(new EpsilonTransition(dj));
		Method canReachM = LexerFastPathLint.class.getDeclaredMethod("canReachStopOnEpsilon", ATN.class, ATNState.class);
		canReachM.setAccessible(true);
		assertEquals(Boolean.FALSE, canReachM.invoke(null, diaEpsAtn, ds));

		ATN leadAtn = new ATN(ATNType.LEXER, 4);
		RuleStartState lr0 = new RuleStartState();
		RuleStopState ls0 = makeRulePair(lr0, 0);
		RuleStartState lFrag = new RuleStartState();
		RuleStopState lFragStop = makeRulePair(lFrag, 1);
		BasicState lFollow = new BasicState();
		lFollow.ruleIndex = 0;
		for (ATNState st : new ATNState[] { lr0, ls0, lFrag, lFragStop, lFollow }) {
			leadAtn.addState(st);
		}
		leadAtn.ruleToStartState = new RuleStartState[] { lr0, lFrag };
		leadAtn.ruleToStopState = new RuleStopState[] { ls0, lFragStop };
		lr0.addTransition(new EpsilonTransition(lFollow));
		lr0.addTransition(new RuleTransition(lFrag, 1, 0, lFollow)); // canReachStopOnEpsilon(lFrag) == true && visited.get(lFollow) == true -> L292!
		lFrag.addTransition(new EpsilonTransition(lFragStop));
		lFollow.addTransition(new EpsilonTransition(ls0));
		Method matchLeadM = LexerFastPathLint.class.getDeclaredMethod("matchesAnyLeadingChar", ATN.class, int.class, int[].class);
		matchLeadM.setAccessible(true);
		assertEquals(Boolean.FALSE, matchLeadM.invoke(null, leadAtn, 0, new int[] { ' ' }));

		LexerGrammar leadActLg = (LexerGrammar) lexTool.createGrammar(lexTool.parse("LeadAct.g4", new ANTLRStringStream(
			"lexer grammar LeadAct;\nA : { int x = 1; } 'a' ;\n")));
		leadActLg.fileName = "LeadAct.g4";
		lexTool.process(leadActLg, false);
		PerfLintReport leadActRep = new PerfLintReport(leadActLg);
		new LexerFastPathLint().run(leadActLg, leadActRep);
		assertTrue("Non-whitespace leading custom action must emit zero fast-path advisories: " + leadActRep.render(),
			leadActRep.render().isEmpty());

		// 2. PerfLintReport L60 (null rule & rule with null ast) & L73 (GrammarAST with null token)
		Grammar simpleG = process("grammar SimpleLint;\ns : 'a' ;\n", eq);
		assertEquals(null, PerfLintReport.ruleLocation(null));
		Rule nullAstRule = new Rule(simpleG, "ghost", null, 1);
		assertEquals(null, PerfLintReport.ruleLocation(nullAstRule));
		PerfLintReport rep = new PerfLintReport(simpleG);
		rep.add("PL999", new org.antlr.v4.tool.ast.GrammarAST((org.antlr.runtime.Token) null), "null-token location");
		assertFalse(rep.render().isEmpty());

		// 3. GrammarPerfLinter L68 (errMgr == null), L158 (g.rules == null), L162 (Java vs Python3)
		org.antlr.v4.tool.ErrorManager savedSimpleEm = simpleG.tool.errMgr;
		simpleG.tool.errMgr = null;
		try {
			assertEquals(0, GrammarPerfLinter.lint(simpleG));
		}
		finally {
			simpleG.tool.errMgr = savedSimpleEm;
		}

		Grammar javaOptG = process("grammar JavaOptL;\noptions { language = Java; }\ns : 'a' ;\n", eq);
		Grammar pyOptG = process("grammar PyOptL;\noptions { language = Python3; }\ns : 'a' ;\n", eq);
		Class<?> adapterCls = Class.forName("org.antlr.v4.semantics.GrammarPerfLinter$JavaFastPathPassAdapter");
		Constructor<?> adapterCtor = adapterCls.getDeclaredConstructor();
		adapterCtor.setAccessible(true);
		Object javaPassObj = adapterCtor.newInstance();
		Method appliesM = adapterCls.getMethod("appliesTo", Grammar.class);
		assertEquals(Boolean.TRUE, appliesM.invoke(javaPassObj, javaOptG));
		assertEquals(Boolean.FALSE, appliesM.invoke(javaPassObj, pyOptG));
		javaOptG.ast.setOption("language", new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "Python3")));
		assertEquals(Boolean.FALSE, appliesM.invoke(javaPassObj, javaOptG)); // atn != null && !"Java".equals(lang) -> L162!
		javaOptG.ast.setOption("language", new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "Java")));
		org.antlr.v4.misc.OrderedHashMap<String, Rule> savedRules = javaOptG.rules;
		javaOptG.rules = null;
		assertEquals(Boolean.FALSE, appliesM.invoke(javaPassObj, javaOptG));
		javaOptG.rules = savedRules;

		// 4. AmbiguityCounterexampleLint L54 & L60 (null errMgr for VERIFIED_AMBIGUITY & VERIFIED_SLL_TO_LL_CONFLICT)
		//    + L127 (formatMessage with includeTrees=true & <2 derivationTrees)
		Grammar ambigG = process("grammar AmbNullT;\ns : a | b ;\na : 'x' ;\nb : 'x' ;\n", eq);
		Grammar sllLlG = process(
			"grammar SllLlNullT;\ns : '(' r '+' ';' | '[' r ';' ;\nr : ID '+' | ID ;\nID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n", eq);
		Grammar[] diagGrammars = { ambigG, sllLlG };
		int[] expectedLintCounts = { 1, 1 };
		for (int gi = 0; gi < diagGrammars.length; gi++) {
			Grammar ag = diagGrammars[gi];
			org.antlr.v4.tool.ErrorManager origEm = ag.tool.errMgr;
			ag.tool.errMgr = null;
			try {
				assertEquals(1, AmbiguityCounterexampleLint.diagnose(ag));
			}
			finally {
				ag.tool.errMgr = origEm;
			}
			Grammar nullToolClone = new Grammar((Tool) null, ag.ast);
			nullToolClone.atn = ag.atn;
			nullToolClone.rules = ag.rules;
			nullToolClone.indexToRule.addAll(ag.indexToRule);
			nullToolClone.implicitLexer = ag.implicitLexer;
			nullToolClone.typeToTokenList.addAll(ag.typeToTokenList);
			nullToolClone.typeToStringLiteralList.addAll(ag.typeToStringLiteralList);
			assertEquals(1, AmbiguityCounterexampleLint.diagnose(nullToolClone));
			assertEquals(expectedLintCounts[gi], GrammarPerfLinter.lint(nullToolClone));
		}
		Method fmtMsgM = AmbiguityCounterexampleLint.class.getDeclaredMethod(
			"formatMessage", String.class, Grammar.class,
			org.antlr.v4.analysis.ConflictWitnessVerifier.VerificationResult.class, boolean.class);
		fmtMsgM.setAccessible(true);
		java.util.BitSet bs12 = new java.util.BitSet();
		bs12.set(1);
		bs12.set(2);
		Constructor<?> cwCtor = org.antlr.v4.analysis.AtnConflictWitnessFinder.CandidateWitness.class
			.getDeclaredConstructor(org.antlr.v4.runtime.atn.DecisionState.class, int.class,
				int[].class, int[].class, int[].class, java.util.BitSet.class, boolean.class, boolean.class);
		cwCtor.setAccessible(true);
		Object cw = cwCtor.newInstance(
			ambigG.atn.decisionToState.get(0), 0, new int[0], new int[] { 1 }, new int[0], bs12, true, false);
		Constructor<?> vrCtor = org.antlr.v4.analysis.ConflictWitnessVerifier.VerificationResult.class
			.getDeclaredConstructor(org.antlr.v4.analysis.AtnConflictWitnessFinder.CandidateWitness.class,
				org.antlr.v4.analysis.ConflictWitnessVerifier.Verdict.class, boolean.class, String.class, List.class);
		vrCtor.setAccessible(true);
		Object oneTreeRes = vrCtor.newInstance(
			cw, org.antlr.v4.analysis.ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY,
			false, "'x'", Collections.singletonList("(s (a x))"));
		assertFalse(((String) fmtMsgM.invoke(null, "PL106", ambigG, oneTreeRes, true)).contains("derivation 2"));
		assertFalse(((String) fmtMsgM.invoke(null, "PL107", ambigG, oneTreeRes, false)).contains("derivation 1"));
		Object nullTreeRes = vrCtor.newInstance(
			cw, org.antlr.v4.analysis.ConflictWitnessVerifier.Verdict.VERIFIED_AMBIGUITY,
			false, "'x'", null);
		assertFalse(((String) fmtMsgM.invoke(null, "PL106", ambigG, nullTreeRes, true)).contains("derivation 1"));

		// 5. GrammarPredicateAllowList L82 (null predicateText)
		assertFalse(GrammarPredicateAllowList.forGrammar(simpleG).isForwardOnlyAllowListed(null));
	}

	@Test
	public void testIter4PurityStructuralAndCycleLintBranchClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool lexTool = ToolTestSupport.newQuietTool(eq);

		// 6. ActionPredicatePurityLint L96 (rule with null/empty ast), L117 (null/duplicate arm target), L147 (cross-rule target)
		Grammar appG = process(
			"grammar AppEdge;\n" +
			"top : 'a' sub | 'a' 'z' ;\n" +
			"sub : 'b' { ok() }? ;\n", eq);
		Rule topR = appG.getRule("top");
		org.antlr.v4.tool.ast.RuleAST savedTopAst = topR.ast;
		topR.ast = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE); // 0 children -> L96!
		PerfLintReport appEmptyAstRep = new PerfLintReport(appG);
		new ActionPredicatePurityLint().run(appG, appEmptyAstRep);
		assertTrue("Expected PL108 even with empty top.ast: " + appEmptyAstRep.render(),
			appEmptyAstRep.render().toString().contains("PL108"));
		topR.ast = null;
		PerfLintReport appNullAstRep = new PerfLintReport(appG);
		new ActionPredicatePurityLint().run(appG, appNullAstRep);
		assertTrue("Expected PL108 even with null top.ast: " + appNullAstRep.render(),
			appNullAstRep.render().toString().contains("PL108"));
		topR.ast = savedTopAst;
		// Shared target + null target + cross-rule target in findInnermostPostPredCallees (L117, L147)
		ATN appAtn = new ATN(ATNType.PARSER, 4);
		org.antlr.v4.runtime.atn.BasicBlockStartState appDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		appDec.ruleIndex = 0; appDec.decision = 0;
		BasicState sharedTgt = new BasicState(); sharedTgt.ruleIndex = 0;
		BasicState otherRuleSt = new BasicState(); otherRuleSt.ruleIndex = 1;
		for (ATNState st : new ATNState[] { appDec, sharedTgt, otherRuleSt }) appAtn.addState(st);
		appDec.addTransition(new EpsilonTransition(sharedTgt));
		appDec.addTransition(new EpsilonTransition(sharedTgt)); // visited.get(tgt) == true -> L117!
		EpsilonTransition nullArmTr = new EpsilonTransition(sharedTgt); nullArmTr.target = null;
		appDec.addTransition(nullArmTr);                      // tgt == null -> L117!
		sharedTgt.addTransition(new EpsilonTransition(otherRuleSt)); // tr.target.ruleIndex != ds.ruleIndex -> L147!
		EpsilonTransition nullStepTr = new EpsilonTransition(otherRuleSt); nullStepTr.target = null;
		sharedTgt.addTransition(nullStepTr);                         // tr.target == null -> L147!
		Method findCalleeM = ActionPredicatePurityLint.class.getDeclaredMethod(
			"findInnermostPostPredCallees", Grammar.class, ATN.class,
			org.antlr.v4.runtime.atn.LL1Analyzer.class,
			org.antlr.v4.runtime.atn.DecisionState.class, boolean[].class);
		findCalleeM.setAccessible(true);
		assertTrue(((Set<?>) findCalleeM.invoke(null, appG, appAtn,
			org.antlr.v4.runtime.atn.LL1Analyzer.createSingleThreaded(appAtn), appDec, new boolean[] { false, false })).isEmpty());

		// 7. LookaheadCliffLint L132 (empty IntervalSet in altFirst) & L432 (all 4 combos of !(depth>0 && isCtxDependent) && reportedPreds.add)
		Grammar ctxCalleeG = process(
			"grammar CtxCallee;\n" +
			"s : sub[1] 'a' | (sub2 | sub2) 'b' | sub[2] 'c' ;\n" +
			"sub[int k] : {$k > 0}? 'x' ;\n" +
			"sub2 : {ok()}? 'x' ;\n", eq);
		PerfLintReport ctxRep = new PerfLintReport(ctxCalleeG);
		new LookaheadCliffLint().run(ctxCalleeG, ctxRep);
		assertEquals("Expected 4 findings (2 PL101 + 2 PL105) on CtxCallee: " + ctxRep.render(),
			4, ctxRep.render().size());
		assertTrue(ctxRep.render().toString().contains("PL101"));
		assertTrue(ctxRep.render().toString().contains("PL105"));
		// Trigger f.isNil() in LookaheadCliffLint L132 via decision with empty alt lookahead
		ctxCalleeG.decisionLOOK.set(0, new org.antlr.v4.runtime.misc.IntervalSet[] {
			new org.antlr.v4.runtime.misc.IntervalSet(), org.antlr.v4.runtime.misc.IntervalSet.of(1)
		});
		PerfLintReport nilLookRep = new PerfLintReport(ctxCalleeG);
		new LookaheadCliffLint().run(ctxCalleeG, nilLookRep);
		assertFalse("Expected lookahead advisories with empty alt lookahead: " + nilLookRep.render(),
			nilLookRep.render().isEmpty());

		// 8. StructuralCliffLint L139 (non-GrammarAST child in parser rule), L152 (duplicate rule name), L169 (undef & null-ast fragment), L176 (null ast)
		Grammar parserStructG = process("grammar ParserStruct;\ns : ('a'+)+ ;\n", eq);
		parserStructG.getRule("s").ast.addChild(new org.antlr.runtime.tree.CommonTree(new CommonToken(ANTLRParser.ID, "ct")));
		PerfLintReport parserStructRep = new PerfLintReport(parserStructG);
		new StructuralCliffLint().run(parserStructG, parserStructRep);
		assertEquals(1, parserStructRep.render().size());
		assertTrue("Expected PL103 ambiguous nested-closure advisory on ('a'+)+: " + parserStructRep.render(),
			parserStructRep.render().get(0).contains("PL103"));

		LexerGrammar structLg = (LexerGrammar) lexTool.createGrammar(lexTool.parse("StructEdge.g4", new ANTLRStringStream(
			"lexer grammar StructEdge;\n" +
			"A : 'a' ;\n" +
			"fragment DEAD_FRAG : 'z' ;\n")));
		structLg.fileName = "StructEdge.g4";
		lexTool.process(structLg, false);
		structLg.getRule("A").ast.addChild(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "UNDEF_FRAG")));
		structLg.getRule("A").ast.addChild(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "NULL_AST_FRAG")));
		Rule nullAstFrag = new Rule(structLg, "NULL_AST_FRAG", null, 99);
		nullAstFrag.modifiers = Collections.singletonList(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.FRAGMENT, "fragment")));
		structLg.rules.put("NULL_AST_FRAG", nullAstFrag);
		structLg.rules.put("DUP_KEY_SAME_NAME", structLg.getRule("A")); // reachable.add("A") == false -> L152!
		PerfLintReport stRep = new PerfLintReport(structLg);
		new StructuralCliffLint().run(structLg, stRep);
		assertFalse(stRep.render().isEmpty());

		// 9. ZeroTokenCycleLint L87 (empty-children / null ast in cycle), L276 (non-precedence StarLoopEntry & nullable LR loop), L317 (next == null / loopEntry / visited)
		Grammar ztcG = process(
			"grammar ZtcTwo;\n" +
			"a : b | 'x' ;\n" +
			"b : a ;\n" +
			"e : e '+' e | 'y'* 'x' ;\n" +
			"e2 : e2 eps e2 | 'z' ;\n" +
			"eps : ;\n", eq);
		PerfLintReport ztcRep = new PerfLintReport(ztcG);
		new ZeroTokenCycleLint().run(ztcG, ztcRep);
		assertTrue("expected PL104 for 2-rule zero-token cycle", ztcRep.render().toString().contains("PL104"));
		Rule ztcA = ztcG.getRule("a");
		org.antlr.v4.tool.ast.RuleAST savedZtcAAst = ztcA.ast;
		ztcA.ast = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE); // 0 children -> L87!
		PerfLintReport ztcEmptyAstRep = new PerfLintReport(ztcG);
		new ZeroTokenCycleLint().run(ztcG, ztcEmptyAstRep);
		assertTrue("Expected PL104 even with empty a.ast: " + ztcEmptyAstRep.render(),
			ztcEmptyAstRep.render().toString().contains("PL104"));
		ztcA.ast = null;
		PerfLintReport ztcNullAstRep = new PerfLintReport(ztcG);
		new ZeroTokenCycleLint().run(ztcG, ztcNullAstRep);
		assertTrue("Expected PL104 even with null a.ast: " + ztcNullAstRep.render(),
			ztcNullAstRep.render().toString().contains("PL104"));
		ztcA.ast = savedZtcAAst;
		org.antlr.v4.runtime.atn.StarLoopEntryState zeroTrStar = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		zeroTrStar.ruleIndex = ztcG.getRule("e").index;
		zeroTrStar.precedenceRuleDecision = true;
		ztcG.atn.addState(zeroTrStar);
		ztcG.atn.decisionToState.add(zeroTrStar);
		Method hasNullPrecM = ZeroTokenCycleLint.class.getDeclaredMethod("hasNullablePrecedenceLoop", ATN.class, int.class, boolean[].class);
		hasNullPrecM.setAccessible(true);
		assertEquals(Boolean.FALSE, hasNullPrecM.invoke(null, ztcG.atn, ztcG.getRule("e").index, new boolean[ztcG.rules.size()]));
		// canReachLoopBackWithZeroTokens where next == loopEntry, next == null, and visited.get(next) == true (L317)
		ATN ztcLoopAtn = new ATN(ATNType.PARSER, 4);
		org.antlr.v4.runtime.atn.StarLoopEntryState loopEnt = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		BasicState bodySt = new BasicState();
		ztcLoopAtn.addState(loopEnt); ztcLoopAtn.addState(bodySt);
		bodySt.addTransition(new EpsilonTransition(loopEnt));
		EpsilonTransition nullLbTr = new EpsilonTransition(loopEnt);
		nullLbTr.target = null;
		bodySt.addTransition(nullLbTr);
		bodySt.addTransition(new EpsilonTransition(bodySt));
		Method canReachLbM = ZeroTokenCycleLint.class.getDeclaredMethod(
			"canReachLoopBackWithZeroTokens", ATN.class, ATNState.class, ATNState.class, boolean[].class);
		canReachLbM.setAccessible(true);
		assertEquals(Boolean.FALSE, canReachLbM.invoke(null, ztcLoopAtn, bodySt, loopEnt, new boolean[1]));

		// 10. PredicatePurityAnalyzer L189 (enqueueNested OOB), L266 (ds.ruleIndex >= numRules), L430 (null ruleToStartState), L479 (startNum OOB), L682 (isBoundary null/OOB)
		Class<?> scratchCls = Class.forName("org.antlr.v4.semantics.PredicatePurityAnalyzer$TraversalScratch");
		Constructor<?> scratchCtor = scratchCls.getDeclaredConstructor(ATN.class);
		scratchCtor.setAccessible(true);
		Object scratch = scratchCtor.newInstance(appG.atn);
		Method compNullRulesM = PredicatePurityAnalyzer.class.getDeclaredMethod(
			"computePureEpsilonNullableRules", ATN.class, scratchCls);
		compNullRulesM.setAccessible(true);
		ATN nullStartAtn = new ATN(ATNType.PARSER, 2);
		nullStartAtn.ruleToStartState = null;
		assertEquals(0, ((boolean[]) compNullRulesM.invoke(null, nullStartAtn, scratch)).length);
		Method enqNestedM = scratchCls.getDeclaredMethod("enqueueNested", int.class);
		enqNestedM.setAccessible(true);
		enqNestedM.invoke(scratch, -1);
		enqNestedM.invoke(scratch, appG.atn.states.size() + 5);
		Method reachPureM = PredicatePurityAnalyzer.class.getDeclaredMethod(
			"canReachPureEpsilon", ATNState.class, ATNState.class, int.class, boolean[].class, scratchCls);
		reachPureM.setAccessible(true);
		BasicState negStart = new BasicState(); negStart.stateNumber = -1;
		BasicState oobStart = new BasicState(); oobStart.stateNumber = appG.atn.states.size() + 5;
		BasicState targetEnd = new BasicState(); targetEnd.stateNumber = 0;
		assertEquals(Boolean.FALSE, reachPureM.invoke(null, negStart, targetEnd, 0, new boolean[4], scratch));
		assertEquals(Boolean.FALSE, reachPureM.invoke(null, oobStart, targetEnd, 0, new boolean[4], scratch));
		Method isBoundM = PredicatePurityAnalyzer.class.getDeclaredMethod(
			"isBoundary", ATNState.class, int.class, ATNState.class, int.class);
		isBoundM.setAccessible(true);
		assertEquals(Boolean.TRUE, isBoundM.invoke(null, null, 0, targetEnd, 5));
		assertEquals(Boolean.TRUE, isBoundM.invoke(null, oobStart, 0, targetEnd, 5));
		// ds.ruleIndex >= numRules (L266)
		Grammar ppaOob = process("grammar PpaOob;\ns : 'a' { ok() }? | 'b' ;\n", eq);
		org.antlr.v4.runtime.atn.BasicBlockStartState oobRuleDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		oobRuleDec.ruleIndex = 99;
		oobRuleDec.addTransition(new EpsilonTransition(ppaOob.atn.states.get(0)));
		oobRuleDec.addTransition(new EpsilonTransition(ppaOob.atn.states.get(0)));
		ppaOob.atn.addState(oobRuleDec);
		ppaOob.atn.decisionToState.add(oobRuleDec);
		assertTrue(PredicatePurityAnalyzer.check(ppaOob) >= 1);
	}
}
