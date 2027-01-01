/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.TargetProvider;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.WildcardTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link SoftKeywordLowerer},
 * {@link SoftKeywordDecisionAnalyzer}, and {@link SoftKeywordPostDomAnalyzer}.
 */
public class TestCovToolCoreSoftKeywords {

	private static Grammar process(String text, ErrorQueue eq, String lang) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		if (lang != null) {
			tool.grammarOptions = Collections.singletonMap("language", lang);
		}
		GrammarRootAST root = tool.parse("SoftKw.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		if (lang != null) {
			root.cmdLineOptions = tool.grammarOptions;
		}
		Grammar g = tool.createGrammar(root);
		g.fileName = "SoftKw.g4";
		tool.process(g, false);
		return g;
	}

	private static boolean hasError(ErrorQueue eq, ErrorType type, String snippet) {
		for (ANTLRMessage m : eq.errors) {
			if (m.getErrorType() == type) {
				if (snippet == null) {
					return true;
				}
				if (m.getArgs() != null) {
					for (Object a : m.getArgs()) {
						if (a != null && a.toString().contains(snippet)) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private static int countPredTransitions(ATN atn) {
		int count = 0;
		for (ATNState s : atn.states) {
			if (s == null) continue;
			for (int i = 0; i < s.getNumberOfTransitions(); i++) {
				if (s.transition(i) instanceof PredicateTransition) {
					count++;
				}
			}
		}
		return count;
	}

	@Test
	public void testValidateOptionAndFormatJavaStringLiteral() {
		// formatJavaStringLiteral: escapes + non-ASCII unicode + plain ASCII
		assertEquals("\"a\\\\b\\\"c\\n\\r\\t\\b\\f\\u00e9\\u4e2d\"",
			SoftKeywordLowerer.formatJavaStringLiteral("a\\b\"c\n\r\t\b\f\u00e9\u4e2d"));

		ErrorQueue eq = new ErrorQueue();
		Grammar g = process("grammar ValOpt; s : ID; ID : [a-z]+;", eq, null);
		Grammar lex = process("lexer grammar ValLex; ID : [a-z]+;", eq, null);

		TerminalAST tokElem = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		GrammarAST optId = new GrammarAST(new CommonToken(ANTLRParser.ID, "text"));
		GrammarAST goodVal = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'select'"));
		GrammarAST emptyVal = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "''"));
		GrammarAST ctrlVal = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a\\nb'"));
		GrammarAST delVal = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a\\u007fb'"));
		GrammarAST intVal = new GrammarAST(new CommonToken(ANTLRParser.INT, "42"));

		// Valid option
		assertTrue(SoftKeywordLowerer.validateOption(g, "s", tokElem, optId, goodVal));

		// Lexer grammar or token rule name rejected
		assertFalse(SoftKeywordLowerer.validateOption(lex, "ID", tokElem, optId, goodVal));
		assertFalse(SoftKeywordLowerer.validateOption(g, "ID", tokElem, null, goodVal));

		// Non-TOKEN_REF element rejected
		RuleRefAST ruleRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", ruleRef, optId, goodVal));

		// Inside NOT or SET rejected
		NotAST notParent = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		TerminalAST insideNot = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		notParent.addChild(insideNot);
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", insideNot, optId, goodVal));

		SetAST setParent = new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET");
		TerminalAST insideSet = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		setParent.addChild(insideSet);
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", insideSet, optId, goodVal));

		// Null value, non-string value, empty string, ASCII control char, DEL (0x7F)
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", tokElem, optId, null));
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", tokElem, optId, intVal));
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", tokElem, optId, emptyVal));
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", tokElem, optId, ctrlVal));
		assertFalse(SoftKeywordLowerer.validateOption(g, "s", tokElem, optId, delVal));
		assertTrue(hasError(eq, ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED, null));
		assertTrue(hasError(eq, ErrorType.SYNTAX_ERROR, "control characters"));
	}

	public static final class NoSoftKwTargetProvider implements TargetProvider {
		@Override
		public String getLanguage() {
			return "NoSoftKwLang";
		}

		@Override
		public Target createTarget(CodeGenerator gen) {
			return new JavaTarget(gen) {
				@Override
				public boolean supportsSoftKeywords() {
					return false;
				}
			};
		}
	}

	private static ClassLoader providerLoader(ClassLoader parent, final String providerClassName) {
		return new ClassLoader(parent) {
			@Override
			public Enumeration<URL> getResources(String name) throws IOException {
				if ("META-INF/services/org.antlr.v4.codegen.TargetProvider".equals(name)) {
					final byte[] data = (providerClassName + "\n").getBytes(StandardCharsets.UTF_8);
					URL url = new URL("memory", "localhost", 0, "/provider", new URLStreamHandler() {
						@Override
						protected URLConnection openConnection(URL u) {
							return new URLConnection(u) {
								@Override
								public void connect() {
								}

								@Override
								public InputStream getInputStream() {
									return new ByteArrayInputStream(data);
								}
							};
						}
					});
					return Collections.enumeration(Collections.singletonList(url));
				}
				return super.getResources(name);
			}
		};
	}

	@Test
	public void testLowerEndToEndK1HoistableUnhoistableLeftRecAndTargetGate() {
		// Null / lexer / no soft sites quick exits
		SoftKeywordLowerer.lower(null);
		ErrorQueue eq0 = new ErrorQueue();
		Grammar lex = process("lexer grammar L0; A : 'a';", eq0, null);
		SoftKeywordLowerer.lower(lex);
		Grammar noAtn = process("grammar NoAtn; s : ID; ID : 'a';", eq0, null);
		noAtn.atn = null;
		SoftKeywordLowerer.lower(noAtn);
		assertEquals(0, eq0.errors.size());

		// Non-supporting custom TargetProvider emits INVALID_TARGET_OPTION_VALUE
		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(
				providerLoader(prevCl, NoSoftKwTargetProvider.class.getName()));
			ErrorQueue eqNoSoft = new ErrorQueue();
			process("grammar NoSoft; s : ID<text='from'> ; ID : [a-z]+ ;", eqNoSoft, "NoSoftKwLang");
			assertTrue("expected INVALID_TARGET_OPTION_VALUE: " + eqNoSoft.errors,
				hasError(eqNoSoft, ErrorType.INVALID_TARGET_OPTION_VALUE, "Java"));
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevCl);
		}

		// 1. Committed (no pred), k=1 competing (in-place _kw(1,...)), k=2 hoistable with diamond & cached pred,
		//    and left-recursive rules (both 1-primary-alt and multi-primary-alt) clearing synthetic {} preamble
		String okGrammar =
			"grammar SoftOk;\n" +
			"start : committed | k1 | k2 | lrSingle | lrMulti ;\n" +
			"committed : ':' ID<text='only'> ;\n" +
			"k1 : ID<text='let'> ID | ID '=' ID ;\n" +
			"k2 : ('+' | '-') ID<text='as'> ID | ('+' | '-') ID ';' ;\n" +
			"k2dup : '*' ID<text='as'> ID | '*' ID ';' ;\n" +
			"lrSingle : lrSingle '.' ID | ID<text='self'> ;\n" +
			"lrMulti : lrMulti '.' ID | ID<text='super'> | ID ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eqOk = new ErrorQueue();
		Grammar gOk = process(okGrammar, eqOk, null);
		assertEquals("expected zero errors: " + eqOk.errors, 0, eqOk.errors.size());
		assertTrue("lowered predicates must exist", countPredTransitions(gOk.atn) >= 3);

		// 2. Unhoistable k >= 2 (variable-length prefix before competing soft keyword) -> SYNTAX_ERROR
		ErrorQueue eqUnhoist = new ErrorQueue();
		process(
			"grammar Unhoist;\n" +
			"s : ('a' | 'a' 'b') ID<text='where'> | ('a' | 'a' 'b') ID ;\n" +
			"ID : [a-z]+ ;\n", eqUnhoist, null);
		assertTrue("expected unhoistable error: " + eqUnhoist.errors,
			hasError(eqUnhoist, ErrorType.SYNTAX_ERROR, "competes at unhoistable lookahead k >= 2"));

		// 3. Intervening user action blocks hoisting at k >= 2 -> SYNTAX_ERROR
		ErrorQueue eqActBlock = new ErrorQueue();
		process(
			"grammar ActBlock;\n" +
			"s : 'a' { int x = 1; } ID<text='where'> | 'a' ID ;\n" +
			"ID : [a-z]+ ;\n", eqActBlock, null);
		assertTrue("expected unhoistable error due to user action: " + eqActBlock.errors,
			hasError(eqActBlock, ErrorType.SYNTAX_ERROR, "competes at unhoistable lookahead k >= 2"));
	}

	@Test
	public void testDecisionAnalyzerTransitionsCallFramesAndSaturation() {
		// Build a clean synthetic ATN exercising:
		// - analyzeArmK1 with RuleStopState returning via CallFrame AND escaping with callers vs no callers (EOF)
		// - addTransitionTokens for AtomTransition, SetTransition (non-null & null), NotSetTransition (non-null & null), WildcardTransition
		// - competesAtDepthGe2 on StarLoopEntryState(precedenceRuleDecision) -> false
		// - competesAtDepthGe2 across subrule CallFrame, StarLoopEntryState exit, self-identical exclusion, and MAX_PRODUCT_STATES cap
		ATN atn = new ATN(ATNType.PARSER, 10);
		atn.ruleToStartState = new RuleStartState[3];
		atn.ruleToStopState = new RuleStopState[3];
		for (int r = 0; r < 3; r++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = r;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = r;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[r] = rs;
			atn.ruleToStopState[r] = stop;
		}
		atn.states.add(null); // exercises null state skip in buildRuleCallers

		// Rule 0 calls Rule 1, which matches token 1 (Atom) and returns to Rule 0's follow (token 2 via SetTransition)
		BasicState r0After = new BasicState();
		r0After.ruleIndex = 0;
		atn.addState(r0After);
		atn.ruleToStartState[0].addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, r0After));
		r0After.addTransition(new SetTransition(atn.ruleToStopState[0], IntervalSet.of(2, 3)));
		r0After.addTransition(new SetTransition(atn.ruleToStopState[0], null));
		r0After.addTransition(new NotSetTransition(atn.ruleToStopState[0], IntervalSet.of(2)));
		r0After.addTransition(new NotSetTransition(atn.ruleToStopState[0], null));
		r0After.addTransition(new WildcardTransition(atn.ruleToStopState[0]));

		// Rule 1 is nullable (epsilon to stop) AND has a self-recursive call (triggers pushFrame cycle detection)
		atn.ruleToStartState[1].addTransition(new EpsilonTransition(atn.ruleToStopState[1]));
		atn.ruleToStartState[1].addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, atn.ruleToStopState[1]));

		// Rule 2 is uncalled and nullable -> analyzeArmK1 escaping rule 2 adds Token.EOF
		atn.ruleToStartState[2].addTransition(new EpsilonTransition(atn.ruleToStopState[2]));

		List<List<RuleTransition>> callers = SoftKeywordDecisionAnalyzer.buildRuleCallers(atn);
		Map<ATNState, SoftKeywordLowerer.SoftSite> emptySites = Collections.emptyMap();

		SoftKeywordDecisionAnalyzer.ArmInfo r1Info =
			SoftKeywordDecisionAnalyzer.analyzeArmK1(atn, atn.ruleToStartState[1], emptySites, callers);
		assertTrue("escaped rule 1 should include caller's follow tokens", r1Info.firstTokens.contains(2));
		assertTrue("wildcard/not-set should include token 5", r1Info.firstTokens.contains(5));

		SoftKeywordDecisionAnalyzer.ArmInfo r2Info =
			SoftKeywordDecisionAnalyzer.analyzeArmK1(atn, atn.ruleToStartState[2], emptySites, callers);
		assertTrue("uncalled nullable rule 2 must include EOF", r2Info.firstTokens.contains(Token.EOF));

		// Precedence StarLoopEntryState returns false immediately from competesAtDepthGe2
		StarLoopEntryState precStar = new StarLoopEntryState();
		precStar.precedenceRuleDecision = true;
		precStar.ruleIndex = 0;
		atn.addState(precStar);
		AtomTransition dummyAtom = new AtomTransition(atn.ruleToStopState[0], 4);
		SoftKeywordLowerer.SoftSite dummySite =
			new SoftKeywordLowerer.SoftSite(null, null, r0After, dummyAtom, "'kw'", "kw");
		assertFalse(SoftKeywordDecisionAnalyzer.competesAtDepthGe2(atn, precStar, 0, new SoftKeywordDecisionAnalyzer.ArmInfo[0], dummySite));

		// Build a decision where arm 0 and arm 1 share a common prefix via a subrule + precedence StarLoopEntryState exit,
		// then arm 0 reaches targetState while arm 1 reaches a DIFFERENT state matching token 4 (competes == true),
		// vs when arm 1 reaches the SAME targetState (self-identical exclusion -> competes == false)
		BasicBlockStartState dec = new BasicBlockStartState();
		dec.ruleIndex = 0;
		atn.addState(dec);
		BasicState aStart = new BasicState();
		BasicState aMid = new BasicState();
		BasicState aSiteState = new BasicState();
		BasicState bStart = new BasicState();
		BasicState bOtherSite = new BasicState();
		BasicState end = new BasicState();
		for (ATNState st : new ATNState[] { aStart, aMid, aSiteState, bStart, bOtherSite, end }) {
			st.ruleIndex = 0;
			atn.addState(st);
		}
		StarLoopEntryState innerPrec = new StarLoopEntryState();
		innerPrec.precedenceRuleDecision = true;
		innerPrec.ruleIndex = 0;
		atn.addState(innerPrec);
		innerPrec.addTransition(new EpsilonTransition(aMid)); // loop arm (ignored)
		innerPrec.addTransition(new EpsilonTransition(aSiteState)); // exit arm (followed)

		// Arm 0: call rule 1 (nullable), then token 1 -> innerPrec -> aSiteState -> token 4
		aStart.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, aMid));
		aMid.addTransition(new AtomTransition(innerPrec, 1));
		AtomTransition siteAtom = new AtomTransition(end, 4);
		aSiteState.addTransition(siteAtom);
		// Arm 1: token 1 -> bOtherSite -> token 4
		bStart.addTransition(new AtomTransition(bOtherSite, 1));
		bOtherSite.addTransition(new AtomTransition(end, 4));
		dec.addTransition(new EpsilonTransition(aStart));
		dec.addTransition(new EpsilonTransition(bStart));

		SoftKeywordLowerer.SoftSite site =
			new SoftKeywordLowerer.SoftSite(null, null, aSiteState, siteAtom, "'kw'", "kw");
		SoftKeywordDecisionAnalyzer.ArmInfo[] arms = new SoftKeywordDecisionAnalyzer.ArmInfo[2];
		arms[0] = SoftKeywordDecisionAnalyzer.analyzeArmK1(atn, aStart, emptySites, callers);
		arms[1] = SoftKeywordDecisionAnalyzer.analyzeArmK1(atn, bStart, emptySites, callers);
		assertTrue(SoftKeywordDecisionAnalyzer.overlapsAnyOtherArm(arms, 0));
		assertTrue("competing state matching token 4 at k=2 must return true",
			SoftKeywordDecisionAnalyzer.competesAtDepthGe2(atn, dec, 0, arms, site));

		// Now redirect arm 1 to the SAME aSiteState -> self-identical site must NOT self-compete
		bStart.setTransition(0, new AtomTransition(aSiteState, 1));
		assertFalse("identical ATNState must not self-compete",
			SoftKeywordDecisionAnalyzer.competesAtDepthGe2(atn, dec, 0, arms, site));

		// Product-state saturation (25 edges x 25 edges = 625 >= 512) -> conservative true
		BasicBlockStartState satDec = new BasicBlockStartState();
		BasicState satA = new BasicState();
		BasicState satB = new BasicState();
		satDec.addTransition(new EpsilonTransition(satA));
		satDec.addTransition(new EpsilonTransition(satB));
		atn.addState(satDec);
		atn.addState(satA);
		atn.addState(satB);
		for (int i = 0; i < 25; i++) {
			BasicState ta = new BasicState();
			BasicState tb = new BasicState();
			atn.addState(ta);
			atn.addState(tb);
			satA.addTransition(new AtomTransition(ta, 1));
			satB.addTransition(new AtomTransition(tb, 1));
		}
		SoftKeywordDecisionAnalyzer.ArmInfo[] satArms = new SoftKeywordDecisionAnalyzer.ArmInfo[2];
		satArms[0] = SoftKeywordDecisionAnalyzer.analyzeArmK1(atn, satA, emptySites, callers);
		satArms[1] = SoftKeywordDecisionAnalyzer.analyzeArmK1(atn, satB, emptySites, callers);
		assertTrue("product-state saturation must conservatively return true",
			SoftKeywordDecisionAnalyzer.competesAtDepthGe2(atn, satDec, 0, satArms, site));
	}

	@Test
	public void testPostDomAnalyzerOffsetsDepthVisitsNestedRulesAndPreambleGuard() {
		ATN atn = new ATN(ATNType.PARSER, 10);
		atn.ruleToStartState = new RuleStartState[3];
		atn.ruleToStopState = new RuleStopState[3];
		for (int r = 0; r < 3; r++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = r;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = r;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[r] = rs;
			atn.ruleToStopState[r] = stop;
		}

		// 1. isSyntheticLeftRecPreambleAction negative & positive checks
		BasicState s0 = new BasicState();
		s0.ruleIndex = 0;
		atn.addState(s0);
		ActionTransition syntheticAct = new ActionTransition(atn.ruleToStopState[0], 0, -1, false);
		ActionTransition userAct = new ActionTransition(atn.ruleToStopState[0], 0, 0, false);
		ActionTransition ctxAct = new ActionTransition(atn.ruleToStopState[0], 0, -1, true);
		EpsilonTransition eps = new EpsilonTransition(atn.ruleToStopState[0]);
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, s0, eps));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(null, s0, syntheticAct));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, null, syntheticAct));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, s0, userAct));
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, s0, ctxAct));
		// non-precedence rule -> false
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, s0, syntheticAct));
		// Direct entry match on precedence rule (1-primary-alt layout)
		atn.ruleToStartState[0].isPrecedenceRule = true;
		atn.ruleToStartState[0].addTransition(new EpsilonTransition(s0));
		assertTrue(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, s0, syntheticAct));
		// BlockStartState entry match (multi-primary-alt layout)
		BasicBlockStartState primaryBlk = new BasicBlockStartState();
		primaryBlk.ruleIndex = 1;
		BasicState preamble = new BasicState();
		preamble.ruleIndex = 1;
		atn.addState(primaryBlk);
		atn.addState(preamble);
		atn.ruleToStartState[1].isPrecedenceRule = true;
		atn.ruleToStartState[1].addTransition(new EpsilonTransition(primaryBlk));
		// 0 transitions on primaryBlk -> false
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, preamble, syntheticAct));
		primaryBlk.addTransition(new EpsilonTransition(preamble));
		assertTrue(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, preamble, syntheticAct));
		// Out-of-bounds ruleIndex -> false
		BasicState oobState = new BasicState();
		oobState.ruleIndex = -1;
		assertFalse(SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, oobState, syntheticAct));

		// 2. computePostDominatedOffset:
		//    - target at depth 0 -> -1
		//    - dead-end (n == 0) -> -1
		//    - bypassing RuleStopState with ret == null -> -1
		//    - single-level RuleTransition consuming 1 token then reaching target (returns 1)
		//    - nested RuleTransition (ret != null) -> -1
		//    - synthetic preamble ActionTransition allowed -> returns 1
		//    - depth > MAX_HOIST_DEPTH -> -1
		//    - visits > MAX_POSTDOM_VISITS -> -1
		BasicBlockStartState d = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		d.endState = end;
		d.ruleIndex = 0;
		end.ruleIndex = 0;
		atn.addState(d);
		atn.addState(end);

		BasicState target = new BasicState();
		target.ruleIndex = 0;
		atn.addState(target);

		// Arm 0: directly target (depth 0 -> -1)
		d.addTransition(new EpsilonTransition(target));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 0, target));

		// Arm 1: dead end state (0 transitions -> -1)
		BasicState dead = new BasicState();
		dead.ruleIndex = 0;
		atn.addState(dead);
		d.addTransition(new EpsilonTransition(dead));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 1, target));

		// Arm 2: RuleTransition to rule 2 (consumes token 1, returns via RuleStopState) -> target at offset 1
		BasicState r2Atom = new BasicState();
		r2Atom.ruleIndex = 2;
		atn.addState(r2Atom);
		atn.ruleToStartState[2].addTransition(new EpsilonTransition(r2Atom));
		r2Atom.addTransition(new AtomTransition(atn.ruleToStopState[2], 1));
		BasicState callStart = new BasicState();
		callStart.ruleIndex = 0;
		atn.addState(callStart);
		callStart.addTransition(new RuleTransition(atn.ruleToStartState[2], 2, 0, target));
		d.addTransition(new EpsilonTransition(callStart));
		assertEquals(1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 2, target));

		// Arm 2 after adding nested RuleTransition (rule 2 calls rule 1) -> returns -1
		atn.ruleToStartState[2].addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, atn.ruleToStopState[2]));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 2, target));

		// Arm 3: synthetic preamble ActionTransition followed by 1 token -> target (offset 1)
		BasicState afterPreamble = new BasicState();
		afterPreamble.ruleIndex = 0;
		atn.addState(afterPreamble);
		s0.addTransition(new ActionTransition(afterPreamble, 0, -1, false));
		afterPreamble.addTransition(new AtomTransition(target, 1));
		d.addTransition(new EpsilonTransition(s0));
		assertEquals(1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 3, target));

		// Arm 4: RuleStopState reached with ret == null -> -1
		d.addTransition(new EpsilonTransition(atn.ruleToStopState[0]));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 4, target));

		// Arm 5: chain of 18 tokens (> MAX_HOIST_DEPTH = 16) -> -1
		BasicState chainHead = new BasicState();
		atn.addState(chainHead);
		ATNState cur = chainHead;
		for (int i = 0; i < 18; i++) {
			BasicState nxt = new BasicState();
			atn.addState(nxt);
			cur.addTransition(new AtomTransition(nxt, 1));
			cur = nxt;
		}
		cur.addTransition(new EpsilonTransition(target));
		d.addTransition(new EpsilonTransition(chainHead));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 5, target));

		// findDeepSoftSites stopping at endState, RuleStopState, StarLoopEntryState(prec), and depth >= MAX_HOIST_DEPTH
		Map<ATNState, SoftKeywordLowerer.SoftSite> siteMap = new HashMap<ATNState, SoftKeywordLowerer.SoftSite>();
		AtomTransition ta = new AtomTransition(end, 4);
		SoftKeywordLowerer.SoftSite deepSite = new SoftKeywordLowerer.SoftSite(null, null, target, ta, "'k'", "k");
		siteMap.put(target, deepSite);
		Set<SoftKeywordLowerer.SoftSite> found = SoftKeywordPostDomAnalyzer.findDeepSoftSites(d, 3, siteMap);
		assertEquals(1, found.size());
		assertTrue(found.contains(deepSite));
		assertTrue(SoftKeywordPostDomAnalyzer.findDeepSoftSites(d, 5, siteMap).isEmpty());

		// Arm 6: Wide fanout (2100 distinct states) exceeding MAX_POSTDOM_VISITS (2048) -> returns -1
		BasicState wideHead = new BasicState();
		wideHead.ruleIndex = 0;
		atn.addState(wideHead);
		for (int i = 0; i < 2100; i++) {
			BasicState branch = new BasicState();
			branch.ruleIndex = 0;
			atn.addState(branch);
			wideHead.addTransition(new EpsilonTransition(branch));
			branch.addTransition(new AtomTransition(target, 1));
		}
		d.addTransition(new EpsilonTransition(wideHead));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 6, target));

		// Arm 7: variable-depth convergence directly into target (1 token vs 2 tokens -> requiredOffset != depth -> -1)
		BasicState varStart = new BasicState();
		BasicState varMid = new BasicState();
		varStart.ruleIndex = 0; varMid.ruleIndex = 0;
		atn.addState(varStart); atn.addState(varMid);
		varStart.addTransition(new AtomTransition(target, 1));
		varStart.addTransition(new AtomTransition(varMid, 2));
		varMid.addTransition(new AtomTransition(target, 3));
		d.addTransition(new EpsilonTransition(varStart));
		assertEquals(-1, SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, 7, target));
	}

	@Test
	public void testDeepCallFrameEqualityDepthCapAndRegisterSoftPredCacheHit() {
		// 1. Two identical k=1 soft keyword sites in the same rule exercise registerSoftPred cache hit,
		//    and a user action in a left-recursive rule exercises reachesAnyAtZeroTokens skipping user ActionTransition
		ErrorQueue eq = new ErrorQueue();
		Grammar gCache = process(
			"grammar SoftCache;\n" +
			"s : ID<text='kw'> 'a' | ID<text='kw'> 'b' | ID 'c' ;\n" +
			"lr : lr '+' lr | { int z = 0; } ID<text='lrkw'> | ID ;\n" +
			"ID : [a-z]+ ;\n", eq, null);
		assertEquals("expected zero errors: " + eq.errors, 0, eq.errors.size());
		assertTrue(countPredTransitions(gCache.atn) >= 2);

		// 2. Deep 18-level nested subrule call chain exercises CallFrame.equals (depth >= 2, same/diff returnState)
		//    and pushFrame MAX_HOIST_DEPTH = 16 cutoff, plus competesAtDepthGe2 exhausting MAX_HOIST_DEPTH -> false
		StringBuilder deep = new StringBuilder("grammar DeepSoft;\n");
		deep.append("s : a0 | b0 ;\n");
		for (int i = 0; i < 18; i++) {
			deep.append("a").append(i).append(" : a").append(i + 1).append(" ;\n");
			deep.append("b").append(i).append(" : b").append(i + 1).append(" ;\n");
		}
		deep.append("a18 : '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' ID<text='deepkw'> ;\n");
		deep.append("b18 : '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' '1' ID ;\n");
		deep.append("ID : [a-z]+ ;\n");
		Grammar gDeep = process(deep.toString(), eq, null);
		assertEquals("deep > MAX_HOIST_DEPTH non-competing grammar should compile cleanly: " + eq.errors, 0, eq.errors.size());

		// Also exercise CallFrame.equals with converging depth-2 call stacks inside analyzeArmK1
		ATN atn = new ATN(ATNType.PARSER, 10);
		atn.ruleToStartState = new RuleStartState[4];
		atn.ruleToStopState = new RuleStopState[4];
		for (int r = 0; r < 4; r++) {
			RuleStartState rs = new RuleStartState();
			rs.ruleIndex = r;
			RuleStopState stop = new RuleStopState();
			stop.ruleIndex = r;
			rs.stopState = stop;
			atn.addState(rs);
			atn.addState(stop);
			atn.ruleToStartState[r] = rs;
			atn.ruleToStopState[r] = stop;
		}
		BasicState f1 = new BasicState(); f1.ruleIndex = 0;
		BasicState f2 = new BasicState(); f2.ruleIndex = 0;
		BasicState m1 = new BasicState(); m1.ruleIndex = 1;
		BasicState m2 = new BasicState(); m2.ruleIndex = 2;
		for (ATNState st : new ATNState[] { f1, f2, m1, m2 }) atn.addState(st);
		// Rule 0 calls Rule 1 twice (distinct follow states f1, f2) and Rule 2; both call Rule 3 (nullable)
		atn.ruleToStartState[0].addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, f1));
		atn.ruleToStartState[0].addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, f2));
		atn.ruleToStartState[0].addTransition(new RuleTransition(atn.ruleToStartState[2], 2, 0, f1));
		atn.ruleToStartState[1].addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, m1));
		atn.ruleToStartState[2].addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, m2));
		atn.ruleToStartState[3].addTransition(new EpsilonTransition(atn.ruleToStopState[3]));
		m1.addTransition(new EpsilonTransition(atn.ruleToStopState[1]));
		m2.addTransition(new EpsilonTransition(atn.ruleToStopState[2]));
		f1.addTransition(new AtomTransition(atn.ruleToStopState[0], 1));
		f2.addTransition(new AtomTransition(atn.ruleToStopState[0], 2));
		List<List<RuleTransition>> callers = SoftKeywordDecisionAnalyzer.buildRuleCallers(atn);
		SoftKeywordDecisionAnalyzer.ArmInfo info = SoftKeywordDecisionAnalyzer.analyzeArmK1(
			atn, atn.ruleToStartState[0], Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(), callers);
		assertTrue(info.firstTokens.contains(1) && info.firstTokens.contains(2));

		// Shared followState across two distinct RuleTransition paths creates two distinct CallFrame instances
		// with identical hashCode and returnState chain, exercising CallFrame.equals & StateFrame.equals fully!
		BasicState dupA = new BasicState(); dupA.ruleIndex = 0;
		BasicState dupB = new BasicState(); dupB.ruleIndex = 0;
		BasicState sharedRet = new BasicState(); sharedRet.ruleIndex = 0;
		BasicState sharedInnerRet = new BasicState(); sharedInnerRet.ruleIndex = 1;
		for (ATNState st : new ATNState[] { dupA, dupB, sharedRet, sharedInnerRet }) atn.addState(st);
		dupA.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, sharedRet));
		dupB.addTransition(new RuleTransition(atn.ruleToStartState[1], 1, 0, sharedRet));
		// Also add a second depth-2 path in rule 1 with same follow state sharedInnerRet -> triggers depth-2 CallFrame.equals
		BasicState r1Alt = new BasicState(); r1Alt.ruleIndex = 1;
		atn.addState(r1Alt);
		atn.ruleToStartState[1].addTransition(new EpsilonTransition(r1Alt));
		r1Alt.addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, sharedInnerRet));
		atn.ruleToStartState[1].addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, sharedInnerRet));
		sharedInnerRet.addTransition(new EpsilonTransition(atn.ruleToStopState[1]));
		sharedRet.addTransition(new AtomTransition(atn.ruleToStopState[0], 3));
		BasicState entryDup = new BasicState(); entryDup.ruleIndex = 0;
		atn.addState(entryDup);
		entryDup.addTransition(new EpsilonTransition(dupA));
		entryDup.addTransition(new EpsilonTransition(dupB));
		// Add 32 distinct follow-state branches into rule 3 to also force HashSet bucket collisions in StateFrame/CallFrame
		for (int i = 0; i < 32; i++) {
			BasicState f = new BasicState(); f.ruleIndex = 0;
			atn.addState(f);
			entryDup.addTransition(new RuleTransition(atn.ruleToStartState[3], 3, 0, f));
			f.addTransition(new AtomTransition(atn.ruleToStopState[0], 4));
		}
		SoftKeywordDecisionAnalyzer.ArmInfo dupInfo = SoftKeywordDecisionAnalyzer.analyzeArmK1(
			atn, entryDup, Collections.<ATNState, SoftKeywordLowerer.SoftSite>emptyMap(), callers);
		assertTrue(dupInfo.firstTokens.contains(3) && dupInfo.firstTokens.contains(4));
	}
}
