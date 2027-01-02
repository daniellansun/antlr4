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
import static org.junit.Assert.assertNull;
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

	@Test
	public void testVerifierBudgetMsllFinderCapsAndMinDerivBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. ConflictWitnessVerifier L298: shallow non-nullable step with 2^7 = 128 decisions/step * 200 A tokens
		//    (> 25,600 > 20,000 MAX_PARSE_DECISIONS) cleanly with zero LL1Analyzer recursion blowup
		StringBuilder dblG = new StringBuilder(
			"parser grammar DblBudget;\ntokens { A, B }\ns : step+ ;\nstep : A a1 ;\n");
		for (int i = 1; i < 8; i++) {
			dblG.append("a").append(i).append(" : a").append(i + 1).append(" a").append(i + 1).append(" ;\n");
		}
		dblG.append("a8 : B? ;\n");
		Grammar gBudget = process(dblG.toString(), eq);
		org.antlr.v4.runtime.atn.DecisionState budDec = gBudget.atn.decisionToState.get(0);
		BitSet twoAlts = new BitSet(); twoAlts.set(1); twoAlts.set(2);
		int[] budgetTokens = new int[200];
		Arrays.fill(budgetTokens, gBudget.getTokenType("A"));
		AtnConflictWitnessFinder.CandidateWitness budCw = new AtnConflictWitnessFinder.CandidateWitness(
			budDec, 0, budgetTokens, new int[0], new int[0], twoAlts, true, false);
		List<ConflictWitnessVerifier.VerificationResult> budRes =
			ConflictWitnessVerifier.verifyAll(gBudget, Collections.singletonList(budCw));
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, budRes.get(0).verdict);

		// 2. ConflictWitnessVerifier L189 & L373 (msllUnallowed[0] == true via allow-listed pred marked isCtxDependent=true)
		//    tested on BOTH combined grammar (hasRealLexer=true) and pure parser grammar (hasRealLexer=false)
		for (String gSpec : new String[] {
			"grammar MsllCtxComb; s : a | b ; a : {_kw(1, \"x\")}? 'x' ; b : 'x' ;",
			"parser grammar MsllCtxPure; tokens { X } s : a | b ; a : {_input.LA(1) == 1}? X ; b : X ;"
		}) {
			Grammar gMc = process(gSpec, eq);
			for (ATNState st : gMc.atn.states) {
				if (st == null) continue;
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					if (st.transition(i) instanceof PredicateTransition) {
						PredicateTransition pt = (PredicateTransition) st.transition(i);
						st.setTransition(i, new PredicateTransition(pt.target, pt.ruleIndex, pt.predIndex, true));
					}
				}
			}
			List<AtnConflictWitnessFinder.CandidateWitness> mcCands =
				AtnConflictWitnessFinder.findCandidates(gMc, MinDerivationTable.build(gMc));
			assertFalse(mcCands.isEmpty());
			List<ConflictWitnessVerifier.VerificationResult> mcRes = ConflictWitnessVerifier.verifyAll(gMc, mcCands);
			assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_PREDICATED_CONFLICT, mcRes.get(0).verdict);
		}

		// 3. ConflictWitnessVerifier: identical parse trees (L191, L382), MSLL stack overflow > 64 (L373),
		//    pure parser SLL->LL + pred + EOF-only + over-cap (>256) (L161, L163, L174, L181, L204),
		//    non-target decision ambig/full-context (L311, L320), non-EOF trailing token (L328),
		//    VerificationResult(null trees) (L122), g.atn == null (L138), implicitLexer.atn == null (L145), null sempred val (L403)
		Grammar sameTreeG = process("parser grammar SameTree; tokens { A, B } s : (A B | A B) ;", eq);
		List<ConflictWitnessVerifier.VerificationResult> sameRes = ConflictWitnessVerifier.verifyAll(
			sameTreeG, AtnConflictWitnessFinder.findCandidates(sameTreeG, MinDerivationTable.build(sameTreeG)));
		assertFalse(sameRes.isEmpty());
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, sameRes.get(0).verdict);

		Grammar msllOverflowG = process(
			"parser grammar MsllOv;\n" +
			"tokens { X }\n" +
			"s : a a a a a a a ;\n" +
			"a : x1 | x2 ;\n" +
			"x1 : X ;\n" +
			"x2 : X ;\n", eq);
		List<ConflictWitnessVerifier.VerificationResult> ovRes = ConflictWitnessVerifier.verifyAll(
			msllOverflowG, AtnConflictWitnessFinder.findCandidates(msllOverflowG, MinDerivationTable.build(msllOverflowG)));
		assertFalse(ovRes.isEmpty());

		Grammar pureSll = process(
			"parser grammar PureSll;\n" +
			"tokens { LP, LB, ID, PLUS, SEMI }\n" +
			"s : LP r PLUS SEMI | LB r SEMI ;\n" +
			"r : ID PLUS | ID ;\n", eq);
		List<AtnConflictWitnessFinder.CandidateWitness> psCands =
			AtnConflictWitnessFinder.findCandidates(pureSll, MinDerivationTable.build(pureSll));
		List<ConflictWitnessVerifier.VerificationResult> psRes = ConflictWitnessVerifier.verifyAll(pureSll, psCands);
		boolean sawPureSll = false;
		for (ConflictWitnessVerifier.VerificationResult r : psRes) {
			if (r.verdict == ConflictWitnessVerifier.Verdict.VERIFIED_SLL_TO_LL_CONFLICT) {
				sawPureSll = true;
				assertTrue(r.tokenLevelOnly);
			}
		}
		assertTrue("expected VERIFIED_SLL_TO_LL_CONFLICT on pure parser grammar", sawPureSll);

		// Pure parser unallow-listed pred (L181), EOF-only (L174), over-cap witness (L161/L163), trailing token (L328), non-target decision (L311/L320)
		Grammar purePred = process("parser grammar PurePr; tokens { A } s : {ok()}? A | A ;", eq);
		List<ConflictWitnessVerifier.VerificationResult> ppRes = ConflictWitnessVerifier.verifyAll(
			purePred, AtnConflictWitnessFinder.findCandidates(purePred, MinDerivationTable.build(purePred)));
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_PREDICATED_CONFLICT, ppRes.get(0).verdict);

		int[] overCap = new int[WitnessSentenceBuilder.MAX_WITNESS_TOKENS + 5];
		Arrays.fill(overCap, 1);
		org.antlr.v4.runtime.atn.DecisionState psDec0 = pureSll.atn.decisionToState.get(0);
		AtnConflictWitnessFinder.CandidateWitness cwOver = new AtnConflictWitnessFinder.CandidateWitness(
			psDec0, 0, overCap, new int[0], new int[0], twoAlts, false, false);
		AtnConflictWitnessFinder.CandidateWitness cwEofOnly = new AtnConflictWitnessFinder.CandidateWitness(
			psDec0, 0, new int[] { org.antlr.v4.runtime.Token.EOF }, new int[0], new int[0], twoAlts, false, false);
		AtnConflictWitnessFinder.CandidateWitness cwTrailing = new AtnConflictWitnessFinder.CandidateWitness(
			sameTreeG.atn.decisionToState.get(0), 0, new int[] { 1, 2, 2 }, new int[0], new int[0], twoAlts, true, false);
		// Non-target decision id (decision 999 while decision 0 reports ambig / full-ctx -> L311, L320 false)
		BasicBlockStartState fakeDec999 = new BasicBlockStartState();
		fakeDec999.decision = 999;
		AtnConflictWitnessFinder.CandidateWitness cwWrongDecAmb = new AtnConflictWitnessFinder.CandidateWitness(
			fakeDec999, 0, new int[] { 1, 2 }, new int[0], new int[0], twoAlts, true, false);
		AtnConflictWitnessFinder.CandidateWitness cwWrongDecSll = new AtnConflictWitnessFinder.CandidateWitness(
			fakeDec999, 0, psCands.get(0).fullWitness, new int[0], new int[0], twoAlts, false, false);
		assertEquals(2, ConflictWitnessVerifier.verifyAll(pureSll, Arrays.asList(cwOver, cwEofOnly)).size());
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT,
			ConflictWitnessVerifier.verifyAll(sameTreeG, Collections.singletonList(cwTrailing)).get(0).verdict);
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT,
			ConflictWitnessVerifier.verifyAll(sameTreeG, Collections.singletonList(cwWrongDecAmb)).get(0).verdict);
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT,
			ConflictWitnessVerifier.verifyAll(pureSll, Collections.singletonList(cwWrongDecSll)).get(0).verdict);

		assertNotNull(new ConflictWitnessVerifier.VerificationResult(
			cwOver, ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT, true, "x", null).derivationTrees);
		Grammar gNullLexAtn = process("grammar NullLexA; s : 'a' | 'a' ;", eq);
		gNullLexAtn.implicitLexer.atn = null;
		gNullLexAtn.sempreds.put(new org.antlr.v4.tool.ast.PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?")), null);
		assertFalse(ConflictWitnessVerifier.verifyAll(
			gNullLexAtn, Collections.singletonList(cwOver)).isEmpty());
		gNullLexAtn.atn = null;
		assertTrue(ConflictWitnessVerifier.verifyAll(gNullLexAtn, Collections.singletonList(cwOver)).isEmpty());

		// 4. AtnConflictWitnessFinder L266 & L330 (> MAX_CONFIGS_PER_BFS_STATE = 256 in step())
		//    plus L127 (atn==null, minTable==null), L231 (ruleIndex < 0), L395/L399/L414
		StringBuilder wideBfs = new StringBuilder("parser grammar WideBfs;\ntokens { A, B, C }\ns : p | q ;\np : A big ;\nq : A B C ;\nbig : ");
		for (int i = 0; i < 265; i++) {
			if (i > 0) wideBfs.append(" | ");
			wideBfs.append("B C");
		}
		wideBfs.append(" ;\n");
		Grammar gWide = process(wideBfs.toString(), eq);
		assertTrue("oversized config set in step() should return null and skip candidate",
			AtnConflictWitnessFinder.findCandidates(gWide, MinDerivationTable.build(gWide)).isEmpty());
		assertTrue(AtnConflictWitnessFinder.findCandidates(gWide, null).isEmpty());
		gWide.atn = null;
		assertTrue(AtnConflictWitnessFinder.findCandidates(gWide, MinDerivationTable.build(sameTreeG)).isEmpty());
	}

	@Test
	public void testLeftRecAnalyzerMinDerivClampingAnalysisPipelineAndCycleDetector() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. MinDerivationTable: length clamping (> 128 -> L188, L215, L305, L319),
		//    PrecedencePredicateTransition with prec < curPrec (L293), LoopEndState with != 1 transition (L94),
		//    relaxPrefixTarget equal-len lower-prec (L340)
		StringBuilder longG = new StringBuilder("parser grammar LongMin;\ntokens { A }\ns : sub A ;\nsub : ");
		for (int i = 0; i < 135; i++) {
			longG.append("A ");
		}
		longG.append(";\n");
		Grammar gLong = process(longG.toString(), eq);
		MinDerivationTable longTbl = MinDerivationTable.build(gLong);
		assertNull("rule exceeding MAX_MIN_DERIVATION_LEN=128 has null min derivation", longTbl.getMinRuleTokens(1));

		// PrecedencePredicateTransition with precedence (1) < curPrec (5) via RuleTransition(prec=5) -> L293 false
		Grammar gPrec = process("grammar PrecMin; e : e '+' e | 'x' ;", eq);
		BasicState hiPrecStart = new BasicState(); hiPrecStart.ruleIndex = 0;
		BasicState loPrecTgt = new BasicState(); loPrecTgt.ruleIndex = 0;
		BasicState dummyFollow = new BasicState(); dummyFollow.ruleIndex = 0;
		org.antlr.v4.runtime.atn.RuleStartState precCallee = new org.antlr.v4.runtime.atn.RuleStartState();
		precCallee.ruleIndex = 0;
		for (ATNState st : new ATNState[] { hiPrecStart, loPrecTgt, dummyFollow, precCallee }) gPrec.atn.addState(st);
		gPrec.atn.ruleToStartState[0].addTransition(new org.antlr.v4.runtime.atn.RuleTransition(precCallee, 0, 5, dummyFollow));
		precCallee.addTransition(new PrecedencePredicateTransition(loPrecTgt, 1)); // 1 < 5 -> L293 false!
		// Equal length with lower precedence (0 < 5) reaches precCallee -> L340
		gPrec.atn.ruleToStartState[0].addTransition(new EpsilonTransition(precCallee));
		assertNotNull(MinDerivationTable.build(gPrec));

		// isSyntheticPrecedenceStar with LoopEndState having 0 transitions (L94 false)
		org.antlr.v4.runtime.atn.StarLoopEntryState badStar = new org.antlr.v4.runtime.atn.StarLoopEntryState();
		badStar.ruleIndex = 0;
		badStar.addTransition(new EpsilonTransition(new BasicState()));
		badStar.addTransition(new EpsilonTransition(new LoopEndState())); // 0 transitions!
		assertFalse(MinDerivationTable.isSyntheticPrecedenceStar(gPrec, badStar));

		// 2. LeftRecursiveRuleAnalyzer: stripAltLabel (L372-373) & getArtificialOpPrecRule without loaded templates (L278)
		Grammar gLra = process("grammar LraCov; e : e '+' e #Add | '-' other #Neg | ID #Id ; other : ID ; ID : [a-z]+ ;", eq);
		org.antlr.v4.tool.LeftRecursiveRule lrRule = (org.antlr.v4.tool.LeftRecursiveRule) gLra.getRule("e");
		LeftRecursiveRuleAnalyzer lra = new LeftRecursiveRuleAnalyzer(
			lrRule.getOriginalAST(), gLra.tool, "e", "Java");
		Field coreF = LeftRecursiveRuleAnalyzer.class.getDeclaredField("core");
		coreF.setAccessible(true);
		DirectLeftRecursiveRuleAnalyzer core = (DirectLeftRecursiveRuleAnalyzer) coreF.get(lra);
		assertTrue(core.analyzeRule(lrRule.getOriginalAST()));
		AltAST firstAlt = (AltAST) ((GrammarAST) lrRule.getOriginalAST().getFirstChildWithType(ANTLRParser.BLOCK)).getChild(0);
		lra.stripAltLabel(firstAlt); // L372-373!
		lra.numAlts = core.numAlts;
		String directRule = lra.getArtificialOpPrecRule(); // L278 recRuleTemplates==null && codegenTemplates==null
		assertTrue(directRule.contains("_prec("));
		lra.loadPrecRuleTemplates();
		String stRule = lra.getArtificialOpPrecRule();
		assertTrue(stRule.contains("e"));

		// DirectLeftRecursiveRuleAnalyzer remaining branches: L149 (null id / non-leaf id), L156 (modifier),
		// L213 (isLeftRec && !matchExceptionGroup), L268 (options==null), L421-422 (non-rec stripLeftRecursion),
		// L524 (unregistered alt nextPrecedence), L536/L555/L629/L644/L677
		RuleAST nullIdRule = new RuleAST(ANTLRParser.RULE);
		setChildren(nullIdRule, null, new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		assertFalse(core.analyzeRule(nullIdRule));
		RuleAST nonLeafIdRule = new RuleAST(ANTLRParser.RULE);
		GrammarAST rrChild = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "e"));
		rrChild.addChild(node(ANTLRParser.ID, "extra"));
		nonLeafIdRule.addChild(rrChild);
		nonLeafIdRule.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		assertFalse(core.analyzeRule(nonLeafIdRule));

		// Valid left-rec rule with trailing invalid child after BLOCK -> isLeftRec==true && matchExceptionGroup==false (L213)
		RuleAST trailingBad = (RuleAST) lrRule.getOriginalAST().dupTree();
		trailingBad.addChild(node(ANTLRParser.SEMI, ";"));
		assertFalse(new DirectLeftRecursiveRuleAnalyzer(lrRule.getOriginalAST(), gLra.tool, "e").analyzeRule(trailingBad));

		AltAST noOptAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		noOptAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		assertFalse(core.setAltAssoc(noOptAlt, 99)); // options == null (L268)
		assertEquals(null, core.stripLeftRecursion(noOptAlt)); // non-recursive alt (L421-422)
		assertEquals(core.precedence(777) + 1, core.nextPrecedence(777)); // right == null (L524)

		Method renderM = DirectLeftRecursiveRuleAnalyzer.class.getDeclaredMethod(
			"renderSynthesizedAst", GrammarAST.class, StringBuilder.class);
		renderM.setAccessible(true);
		AltAST altWithNull = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		setChildren(altWithNull, (Object) null);
		BlockAST blkWithNull = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		setChildren(blkWithNull, (Object) null);
		TerminalAST emptyOptTok = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		emptyOptTok.setOption("k", node(ANTLRParser.ID, "v"));
		emptyOptTok.getOptions().clear();
		StringBuilder rsb = new StringBuilder();
		renderM.invoke(null, altWithNull, rsb);
		renderM.invoke(null, blkWithNull, rsb);
		renderM.invoke(null, emptyOptTok, rsb);
		assertTrue(rsb.toString().contains("ID"));

		// 3. AnalysisPipeline L271: multi-alt optional (non-collapsible) whose exitLook is empty -> exitLook.add(Token.EOF)
		Grammar gExitNil = process("grammar ExitNil; a : 'c' b ; b : ('a' 'x' | 'b' 'y')? | 'd' a ;", new ErrorQueue());
		assertNotNull(gExitNil.decisionLOOK);

		// 4. LeftRecursionDetector L210: RuleTransition targeting active rs0 with out-of-range rule index (-1)
		//    hits syncRulesVisited -> rulesVisitedPerRuleCheck.contains(rs0) -> addRulesToCycle (L209-210)
		Grammar gLrd = process("grammar LrdCycle; a : 'x' ; b : 'y' ; c : 'z' ;", new ErrorQueue());
		gLrd.getRule("c").index = -1;
		org.antlr.v4.runtime.atn.ATN lrdAtn = new org.antlr.v4.runtime.atn.ATN(org.antlr.v4.runtime.atn.ATNType.PARSER, 4);
		org.antlr.v4.runtime.atn.RuleStartState rs0 = new org.antlr.v4.runtime.atn.RuleStartState(); rs0.ruleIndex = 0;
		org.antlr.v4.runtime.atn.RuleStopState stop0 = new org.antlr.v4.runtime.atn.RuleStopState(); stop0.ruleIndex = 0;
		rs0.stopState = stop0;
		lrdAtn.addState(rs0); lrdAtn.addState(stop0);
		lrdAtn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { rs0 };
		lrdAtn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { stop0 };
		rs0.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(rs0, 2, 0, stop0));
		gLrd.atn = lrdAtn;
		LeftRecursionDetector det = new LeftRecursionDetector(gLrd, lrdAtn);
		det.check();
		assertFalse("expected left-recursion cycle via out-of-range rule index", det.listOfRecursiveCycles.isEmpty());

		// 5. DirectLeftRecursiveRuleAnalyzer additional branches: L156 (modifier public), L405 (non-self rightmost RULE_REF),
		//    L585 (greedy QuantifierAST), plus ConflictWitnessVerifier L161 (null fullWitness) & L403 (null key in sempreds)
		Grammar gMod = process("grammar LrMod; e : e '+' e | '-' other | ID ; other : ID ; ID : [a-z]+ ;", new ErrorQueue());
		assertNotNull(gMod.atn);
		// Build a left-rec rule AST carrying a RULEMODIFIERS child to cover L156 cleanly
		RuleAST modRule = (RuleAST) lrRule.getOriginalAST().dupTree();
		modRule.insertChild(1, node(ANTLRParser.PUBLIC, "public"));
		assertTrue(new DirectLeftRecursiveRuleAnalyzer(lrRule.getOriginalAST(), gLra.tool, "e").analyzeRule(modRule));
		OptionalBlockAST greedyOpt = new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null);
		greedyOpt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		StringBuilder gsb = new StringBuilder();
		renderM.invoke(null, greedyOpt, gsb);
		assertEquals("ID?", gsb.toString());

		AtnConflictWitnessFinder.CandidateWitness nullWitnessCw = new AtnConflictWitnessFinder.CandidateWitness(
			gMod.atn.decisionToState.get(0), 0, new int[0], new int[0], new int[0], new BitSet(), false, false);
		Field fwF = AtnConflictWitnessFinder.CandidateWitness.class.getDeclaredField("fullWitness");
		fwF.setAccessible(true);
		fwF.set(nullWitnessCw, null);
		gMod.sempreds.put(null, Integer.valueOf(7));
		assertEquals(ConflictWitnessVerifier.Verdict.UNVERIFIED_SLL_CONFLICT,
			ConflictWitnessVerifier.verifyAll(gMod, Collections.singletonList(nullWitnessCw)).get(0).verdict);
	}
}
