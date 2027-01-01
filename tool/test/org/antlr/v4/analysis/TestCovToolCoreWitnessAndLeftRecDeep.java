/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Deep line and branch coverage for {@link DirectLeftRecursiveAstMatcher},
 * {@link DirectLeftRecursiveRuleAnalyzer}, {@link AtnConflictWitnessFinder},
 * {@link ConflictWitnessVerifier}, and {@link MinDerivationTable}.
 */
public class TestCovToolCoreWitnessAndLeftRecDeep {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("Wlr.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "Wlr.g4";
		tool.process(g, false);
		return g;
	}

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static void setChildren(GrammarAST parent, Object... kids) throws Exception {
		Field f = org.antlr.runtime.tree.BaseTree.class.getDeclaredField("children");
		f.setAccessible(true);
		f.set(parent, new ArrayList<Object>(Arrays.asList(kids)));
	}

	@Test
	public void testDirectLeftRecursiveAstMatcherAndRuleAnalyzerDeep() throws Exception {
		// 1. DirectLeftRecursiveAstMatcher: all 6 missed lines (L80, L168, L200, L212, L232, L246) + partial branches
		// isElementOptions with null child (L79-80), bad ASSIGN rhs (non-leaf / bad type / null), valid INT/ACTION/STRING/ID
		GrammarAST eoNullChild = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		setChildren(eoNullChild, (Object) null);
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(eoNullChild));

		GrammarAST eoBadAssign1 = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST asgNonIdLhs = node(ANTLRParser.ASSIGN, "=");
		asgNonIdLhs.addChild(node(ANTLRParser.INT, "1"));
		asgNonIdLhs.addChild(node(ANTLRParser.ID, "v"));
		eoBadAssign1.addChild(asgNonIdLhs);
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(eoBadAssign1));

		GrammarAST eoBadAssign2 = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST asgNullVal = node(ANTLRParser.ASSIGN, "=");
		setChildren(asgNullVal, node(ANTLRParser.ID, "k"), null);
		eoBadAssign2.addChild(asgNullVal);
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(eoBadAssign2));

		GrammarAST eoBadAssign3 = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		GrammarAST asgBadValType = node(ANTLRParser.ASSIGN, "=");
		asgBadValType.addChild(node(ANTLRParser.ID, "k"));
		asgBadValType.addChild(node(ANTLRParser.SEMI, ";"));
		eoBadAssign3.addChild(asgBadValType);
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(eoBadAssign3));

		GrammarAST eoValid = node(ANTLRParser.ELEMENT_OPTIONS, "EO");
		eoValid.addChild(node(ANTLRParser.ID, "flag"));
		for (int vt : new int[] { ANTLRParser.ID, ANTLRParser.STRING_LITERAL, ANTLRParser.ACTION, ANTLRParser.INT }) {
			GrammarAST a = node(ANTLRParser.ASSIGN, "=");
			a.addChild(node(ANTLRParser.ID, "k"));
			a.addChild(node(vt, "v"));
			eoValid.addChild(a);
		}
		assertTrue(DirectLeftRecursiveAstMatcher.isElementOptions(eoValid));

		// isElement / isAtom / isRuleRefAtomWithChildren / isSetElement / isBlock / isAlternative
		// RANGE with null child (L168!), DOT inside RANGE (L180-181), RULE_REF with ARG_ACTION + ELEMENT_OPTIONS (L193-195)
		GrammarAST rangeNull = node(ANTLRParser.RANGE, "..");
		setChildren(rangeNull, null, node(ANTLRParser.STRING_LITERAL, "'z'"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(rangeNull));

		GrammarAST rangeDot = node(ANTLRParser.RANGE, "..");
		GrammarAST dotAtom = node(ANTLRParser.DOT, ".");
		dotAtom.addChild(node(ANTLRParser.ID, "p"));
		dotAtom.addChild(node(ANTLRParser.TOKEN_REF, "ID"));
		rangeDot.addChild(dotAtom);
		GrammarAST rrArgOpt = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		rrArgOpt.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "[1]")));
		rrArgOpt.addChild(eoValid);
		rangeDot.addChild(rrArgOpt);
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(rangeDot));

		// Invalid RULE_REF with 2 bad children (L193-195 false branches)
		GrammarAST rrBad2 = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		rrBad2.addChild(node(ANTLRParser.SEMI, ";"));
		rrBad2.addChild(node(ANTLRParser.SEMI, ";"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(rrBad2));

		// SET with null child (L200!), bad child type, and STRING_LITERAL with EO (L207)
		GrammarAST setNull = node(ANTLRParser.SET, "SET");
		setChildren(setNull, (Object) null);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(setNull));

		GrammarAST setValid = node(ANTLRParser.SET, "SET");
		GrammarAST slWithEo = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		slWithEo.addChild(eoValid);
		setValid.addChild(slWithEo);
		assertTrue(DirectLeftRecursiveAstMatcher.isElement(setValid));

		// OPTIONAL with null/non-BLOCK child (L211-212!), BLOCK with leading ACTION (L216), empty BLOCK,
		// BLOCK with non-ALT child (L231-232!), ALT with EO (L236), ALT with invalid element (L245-246!)
		GrammarAST optNull = node(ANTLRParser.OPTIONAL, "?");
		setChildren(optNull, (Object) null);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(optNull));

		GrammarAST optBadChild = node(ANTLRParser.OPTIONAL, "?");
		optBadChild.addChild(node(ANTLRParser.SEMI, ";"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(optBadChild));

		BlockAST blkWithAction = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkWithAction.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(blkWithAction)); // action only, no ALT

		BlockAST blkNonAlt = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		blkNonAlt.addChild(node(ANTLRParser.SEMI, ";"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(blkNonAlt));

		BlockAST blkBadAltElem = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST altWithBad = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		altWithBad.addChild(eoValid);
		altWithBad.addChild(node(ANTLRParser.SEMI, ";"));
		blkBadAltElem.addChild(altWithBad);
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(blkBadAltElem));

		// matchExceptionGroup with FINALLY valid & invalid (L31)
		RuleAST ruleFinBad = new RuleAST(ANTLRParser.RULE);
		GrammarAST finBad = node(ANTLRParser.FINALLY, "finally");
		finBad.addChild(node(ANTLRParser.SEMI, ";"));
		ruleFinBad.addChild(finBad);
		assertFalse(DirectLeftRecursiveAstMatcher.matchExceptionGroup(ruleFinBad, 0, 1));

		RuleAST ruleFinOk = new RuleAST(ANTLRParser.RULE);
		GrammarAST finOk = node(ANTLRParser.FINALLY, "finally");
		finOk.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		ruleFinOk.addChild(finOk);
		assertTrue(DirectLeftRecursiveAstMatcher.matchExceptionGroup(ruleFinOk, 0, 1));

		// 2. DirectLeftRecursiveRuleAnalyzer:
		//    - Invalid rule shapes in analyzeRule() (L151-199)
		ErrorQueue eq = new ErrorQueue();
		Grammar g = process("grammar LrDeep; e : e '+' e | '-' e | e '!' | ID ; ID : [a-z]+ ;", eq);
		RuleAST origRule = (RuleAST) g.ast.getFirstDescendantWithType(ANTLRParser.RULE);

		DirectLeftRecursiveRuleAnalyzer analyzer = new DirectLeftRecursiveRuleAnalyzer(origRule, g.tool, "e");
		assertFalse(analyzer.analyzeRule(null));
		RuleAST badIdRule = new RuleAST(ANTLRParser.RULE);
		badIdRule.addChild(node(ANTLRParser.TOKEN_REF, "E"));
		badIdRule.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		assertFalse(analyzer.analyzeRule(badIdRule));

		RuleAST badReturns = new RuleAST(ANTLRParser.RULE);
		badReturns.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		GrammarAST retNode = node(ANTLRParser.RETURNS, "returns");
		retNode.addChild(node(ANTLRParser.SEMI, ";"));
		badReturns.addChild(retNode);
		assertFalse(analyzer.analyzeRule(badReturns));

		RuleAST badLocals = new RuleAST(ANTLRParser.RULE);
		badLocals.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		GrammarAST locNode = node(ANTLRParser.LOCALS, "locals");
		locNode.addChild(node(ANTLRParser.SEMI, ";"));
		badLocals.addChild(locNode);
		assertFalse(analyzer.analyzeRule(badLocals));

		RuleAST badAt = new RuleAST(ANTLRParser.RULE);
		badAt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		GrammarAST atNode = node(ANTLRParser.AT, "@");
		atNode.addChild(node(ANTLRParser.ID, "init"));
		atNode.addChild(node(ANTLRParser.SEMI, ";"));
		badAt.addChild(atNode);
		assertFalse(analyzer.analyzeRule(badAt));

		RuleAST noBlk = new RuleAST(ANTLRParser.RULE);
		noBlk.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		noBlk.addChild(node(ANTLRParser.PUBLIC, "public"));
		assertFalse(analyzer.analyzeRule(noBlk));

		// renderSynthesizedAst (L575-687): null (L576), EPSILON (L581), non-greedy quantifiers (L595),
		// NOT, ASSIGN/PLUS_ASSIGN, SET, BLOCK with OPTIONS, ALT with ELEMENT_OPTIONS/EPSILON, node with options
		Method renderM = DirectLeftRecursiveRuleAnalyzer.class.getDeclaredMethod(
			"renderSynthesizedAst", GrammarAST.class, StringBuilder.class);
		renderM.setAccessible(true);
		StringBuilder sb = new StringBuilder();
		renderM.invoke(null, null, sb);
		assertEquals("", sb.toString());
		renderM.invoke(null, node(ANTLRParser.EPSILON, "EPS"), sb);
		assertEquals("", sb.toString());

		AltAST synthAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		synthAlt.addChild(eoValid);
		synthAlt.addChild(node(ANTLRParser.EPSILON, "EPS"));
		OptionalBlockAST ngOpt = new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), new CommonToken(ANTLRParser.QUESTION, "?"));
		BlockAST optInnerBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		optInnerBlk.addChild(node(ANTLRParser.OPTIONS, "options"));
		AltAST innerAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		TerminalAST optTok = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		optTok.setOption("assoc", node(ANTLRParser.ID, "right"));
		innerAlt.addChild(optTok);
		optInnerBlk.addChild(innerAlt);
		ngOpt.addChild(optInnerBlk);
		synthAlt.addChild(ngOpt);
		StarBlockAST ngStar = new StarBlockAST(ANTLRParser.CLOSURE, new CommonToken(ANTLRParser.CLOSURE, "*"), new CommonToken(ANTLRParser.QUESTION, "?"));
		ngStar.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		synthAlt.addChild(ngStar);
		PlusBlockAST gPlus = new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null);
		gPlus.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		synthAlt.addChild(gPlus);
		NotAST notAst = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		notAst.addChild(new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET"));
		synthAlt.addChild(notAst);
		GrammarAST assignAst = node(ANTLRParser.PLUS_ASSIGN, "+=");
		assignAst.addChild(node(ANTLRParser.ID, "xs"));
		assignAst.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		synthAlt.addChild(assignAst);
		renderM.invoke(null, synthAlt, sb);
		String rendered = sb.toString();
		assertTrue("expected non-greedy '? ?' and '+=' in: " + rendered, rendered.contains("??") && rendered.contains("xs+="));

		// Span > 4096 exercises byTokenMap fallback in text(GrammarAST) (L472, L491, L556)
		StringBuilder bigG = new StringBuilder("grammar BigSpan; e : e '+' e | ");
		for (int i = 0; i < 2100; i++) {
			if (i > 0) bigG.append(' ');
			bigG.append("ID");
		}
		bigG.append(" ; ID : 'a' ;");
		Grammar gBig = process(bigG.toString(), eq);
		assertNotNull(gBig.atn);
	}

	@Test
	public void testWitnessFinderVerifierAndMinDerivationTableDeep() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. AtnConflictWitnessFinder guards & StateContextKey (L127, L142-143, L167-168, L229-231, L312-313, L435-456)
		assertTrue(AtnConflictWitnessFinder.findCandidates(null, null).isEmpty());
		LexerGrammar lg = new LexerGrammar("lexer grammar LexOnly; A : 'a' ;");
		assertTrue(AtnConflictWitnessFinder.findCandidates(lg, null).isEmpty());

		Grammar gAmb = process(
			"grammar AmbDeep;\n" +
			"s : a | b ;\n" +
			"a : 'x' 'y' ;\n" +
			"b : 'x' 'y' ;\n" +
			"ng : 'p'+? 'p' ;\n", eq);
		MinDerivationTable mdt = MinDerivationTable.build(gAmb);
		// Add null state, null decision, 1-arm decision, and unreachable non-LL(1) decision with dead-end arm
		gAmb.atn.states.add(null);
		gAmb.atn.decisionToState.add(null);
		BasicBlockStartState oneArm = new BasicBlockStartState();
		oneArm.ruleIndex = 0; oneArm.decision = gAmb.atn.decisionToState.size();
		oneArm.addTransition(new EpsilonTransition(gAmb.atn.ruleToStopState[0]));
		gAmb.atn.addState(oneArm);
		gAmb.atn.decisionToState.add(oneArm);

		BasicBlockStartState unreachDec = new BasicBlockStartState();
		unreachDec.ruleIndex = 0; unreachDec.decision = gAmb.atn.decisionToState.size();
		BasicState u1 = new BasicState(); u1.ruleIndex = 0;
		BasicState u2 = new BasicState(); u2.ruleIndex = 0;
		BasicState deadEnd = new BasicState(); deadEnd.ruleIndex = 0; // cannot reach RuleStopState -> fallbackSuffix == null (L312-313!)
		for (ATNState st : new ATNState[] { unreachDec, u1, u2, deadEnd }) gAmb.atn.addState(st);
		unreachDec.addTransition(new EpsilonTransition(u1));
		unreachDec.addTransition(new EpsilonTransition(u2));
		u1.addTransition(new AtomTransition(deadEnd, 1));
		u2.addTransition(new AtomTransition(deadEnd, 1));
		gAmb.atn.decisionToState.add(unreachDec);

		List<AtnConflictWitnessFinder.CandidateWitness> cands =
			AtnConflictWitnessFinder.findCandidates(gAmb, mdt);
		assertFalse("expected conflict candidates on ambiguous grammar", cands.isEmpty());

		// Direct StateContextKey hashCode & equals tests (L435-456)
		Class<?> sckCls = null;
		for (Class<?> c : AtnConflictWitnessFinder.class.getDeclaredClasses()) {
			if ("StateContextKey".equals(c.getSimpleName())) {
				sckCls = c;
				break;
			}
		}
		assertNotNull(sckCls);
		Constructor<?> sckCtor = sckCls.getDeclaredConstructor(int.class, PredictionContext.class);
		sckCtor.setAccessible(true);
		Object k1 = sckCtor.newInstance(5, PredictionContext.EMPTY_LOCAL);
		Object k1b = sckCtor.newInstance(5, PredictionContext.EMPTY_LOCAL);
		Object kNull = sckCtor.newInstance(5, null);
		Object kDiffState = sckCtor.newInstance(6, PredictionContext.EMPTY_LOCAL);
		Object kDiffCtx = sckCtor.newInstance(5, PredictionContext.EMPTY_FULL);
		assertEquals(5 * 31, kNull.hashCode());
		assertTrue(k1.equals(k1));
		assertTrue(k1.equals(k1b));
		assertFalse(k1.equals("not-a-key"));
		assertFalse(k1.equals(kDiffState));
		assertFalse(k1.equals(kDiffCtx));
		assertFalse(kNull.equals(k1));

		// 2. ConflictWitnessVerifier guards & edge verdicts (L138, L200-201, L243-244, L257-258, L353-355, L390-391, L397)
		assertTrue(ConflictWitnessVerifier.verifyAll(null, cands).isEmpty());
		assertTrue(ConflictWitnessVerifier.verifyAll(gAmb, null).isEmpty());
		assertTrue(ConflictWitnessVerifier.verifyAll(gAmb, Collections.<AtnConflictWitnessFinder.CandidateWitness>emptyList()).isEmpty());

		// Grammar with context-dependent semantic predicate on an ambiguous decision triggers L353-355 / L200-201
		Grammar gCtxPred = process(
			"grammar CtxPredAmb;\n" +
			"s : a | b ;\n" +
			"a : {true}? 'x' ;\n" +
			"b : {true}? 'x' ;\n", eq);
		// Mark predicate 0 as context-dependent in ATN so MSLL evaluator hits isCtxDependent == true (L353-355)
		for (ATNState st : gCtxPred.atn.states) {
			if (st == null) continue;
			for (int i = 0; i < st.getNumberOfTransitions(); i++) {
				if (st.transition(i) instanceof PredicateTransition) {
					PredicateTransition pt = (PredicateTransition) st.transition(i);
					st.setTransition(i, new PredicateTransition(pt.target, pt.ruleIndex, pt.predIndex, true));
				}
			}
		}
		List<AtnConflictWitnessFinder.CandidateWitness> cpCands =
			AtnConflictWitnessFinder.findCandidates(gCtxPred, MinDerivationTable.build(gCtxPred));
		List<ConflictWitnessVerifier.VerificationResult> cpRes = ConflictWitnessVerifier.verifyAll(gCtxPred, cpCands);
		assertFalse(cpRes.isEmpty());

		// Lexer realizability mismatch: token skipped by WS or merged into single token -> actual.size() != expectedCount (L243-244)
		Grammar gLexReal = process(
			"grammar LexReal;\n" +
			"s : A A | A A ;\n" +
			"A : 'a' ;\n" +
			"AA : 'aa' ;\n" +
			"WS : [ \\t]+ -> skip ;\n", eq);
		int tokA = gLexReal.getTokenType("A");
		// Call isLexerRealizable directly via reflection with [A, A] vs invalid token sequence
		Method realM = ConflictWitnessVerifier.class.getDeclaredMethod("isLexerRealizable", Grammar.class, int[].class);
		realM.setAccessible(true);
		assertEquals(Boolean.TRUE, realM.invoke(null, gLexReal, new int[] { tokA, tokA }));
		// Single-char literal tokens without spaces concatenate or skip channel -> test count mismatch with SKIP token
		Grammar gSkip = process("grammar LexSkip; s : 'a' | 'b' ; SKIP_A : 'a' -> channel(HIDDEN) ;", eq);
		assertEquals(Boolean.FALSE, realM.invoke(null, gSkip, new int[] { gSkip.getTokenType("'a'") }));

		// buildPredTextMap with null sempreds and null entry (L397, L403)
		Method mapM = ConflictWitnessVerifier.class.getDeclaredMethod("buildPredTextMap", Grammar.class);
		mapM.setAccessible(true);
		Grammar gNoPred = process("grammar NoP; s : 'a' ;", eq);
		gNoPred.sempreds = null;
		assertTrue(((java.util.Map<?, ?>) mapM.invoke(null, gNoPred)).isEmpty());

		// 3. MinDerivationTable: null state (L423-424 -> 0 L_miss!), WildcardTransition (L477),
		//    EOF transition (L208), PrecedencePredicateTransition (L293), unreachable rule, non-stop LoopEndState (L92-96)
		Grammar gMin = process(
			"grammar MinDeep;\n" +
			"s : e EOF | . ;\n" +
			"e : e '+' e | 'x' ;\n" +
			"unreach : 'z' ;\n", eq);
		gMin.atn.states.add(null);
		LoopEndState danglingLoopEnd = new LoopEndState();
		danglingLoopEnd.ruleIndex = 0;
		BasicState afterLoop = new BasicState();
		afterLoop.ruleIndex = 0;
		gMin.atn.addState(danglingLoopEnd);
		gMin.atn.addState(afterLoop);
		danglingLoopEnd.addTransition(new EpsilonTransition(afterLoop));
		// Also test PrecedencePredicateTransition with precedence < curPrec
		BasicState precSt = new BasicState(); precSt.ruleIndex = 1;
		BasicState precTgt = new BasicState(); precTgt.ruleIndex = 1;
		gMin.atn.addState(precSt); gMin.atn.addState(precTgt);
		gMin.atn.ruleToStartState[1].addTransition(new PrecedencePredicateTransition(precSt, 5));
		precSt.addTransition(new PrecedencePredicateTransition(precTgt, 1));
		precTgt.addTransition(new AtomTransition(gMin.atn.ruleToStopState[1], 1));
		MinDerivationTable tMin = MinDerivationTable.build(gMin);
		assertNotNull(tMin);
		assertNotNull(tMin.getMinPrefixTokens(gMin.atn.ruleToStartState[0].stateNumber));

		// Verify synthetic CandidateWitness with empty witness on clean grammar (L161-163)
		BitSet alts = new BitSet(); alts.set(1); alts.set(2);
		AtnConflictWitnessFinder.CandidateWitness emptyCw = new AtnConflictWitnessFinder.CandidateWitness(
			oneArm, 0, new int[0], new int[0], new int[0], alts, false, false);
		List<ConflictWitnessVerifier.VerificationResult> emptyRes =
			ConflictWitnessVerifier.verifyAll(gNoPred, Collections.singletonList(emptyCw));
		assertEquals(1, emptyRes.size());
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, emptyRes.get(0).verdict);
		assertNotNull(emptyRes.get(0).derivationTrees);
	}
}
