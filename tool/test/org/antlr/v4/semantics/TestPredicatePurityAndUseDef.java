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
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.gui.TestRig;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.DefaultToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral tests for tool static analyses:
 * {@link UseDefAnalyzer#actionIsContextDependent} ({@link org.antlr.v4.parse.ActionSplitter}
 * as sole writer of {@code isCtxDependent} + Java-only raw parser-context
 * warning), {@link PredicatePurityAnalyzer} wired through {@link Tool#process},
 * {@link org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind}
 * classification, and {@link TestRig} interactive {@code -msll} execution.
 */
public class TestPredicatePurityAndUseDef {

	private static boolean findFirstPredCtxDependent(ATN atn) {
		for (ATNState s : atn.states) {
			if (s == null) {
				continue;
			}
			for (int i = 0; i < s.getNumberOfTransitions(); i++) {
				Transition t = s.transition(i);
				if (t instanceof PredicateTransition) {
					return ((PredicateTransition) t).isCtxDependent;
				}
			}
		}
		throw new AssertionError("No PredicateTransition found in ATN");
	}

	private static List<ANTLRMessage> warningsOfType(List<ANTLRMessage> msgs, ErrorType type) {
		List<ANTLRMessage> out = new ArrayList<ANTLRMessage>();
		for (ANTLRMessage m : msgs) {
			if (m.getErrorType() == type) {
				out.add(m);
			}
		}
		return out;
	}

	private static Grammar processGrammarWithCapture(String grammarText,
													 final List<ANTLRMessage> warnings,
													 final List<ANTLRMessage> errors,
													 String languageOverride,
													 boolean warningsAsErrors)
	{
		Tool tool = new Tool();
		tool.warnings_are_errors = warningsAsErrors;
		if (languageOverride != null) {
			tool.grammarOptions = Collections.singletonMap("language", languageOverride);
		}
		tool.addListener(new DefaultToolListener(tool) {
			@Override
			public void warning(ANTLRMessage msg) {
				if (warnings != null) {
					warnings.add(msg);
				}
			}

			@Override
			public void error(ANTLRMessage msg) {
				if (errors != null) {
					errors.add(msg);
				}
			}
		});
		GrammarRootAST root = tool.parse("Test.g4", new ANTLRStringStream(grammarText));
		assertNotNull("Grammar failed to parse", root);
		if (languageOverride != null) {
			root.cmdLineOptions = tool.grammarOptions;
		}
		Grammar g = tool.createGrammar(root);
		g.fileName = "Test.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testRawJavaContextRefsWarnWithoutFlippingIsCtxDependent() throws Exception {
		// 1. Raw Java context references + foo.getContext() MUST keep isCtxDependent=false
		//    (ActionSplitter is sole writer) and emit distinct Java-only WARNING 207 with source location.
		String[] ctxRefPreds = {
			"{_localctx != null}?",
			"{_ctx != null}?",
			"{getContext() != null}?",
			"{getRuleContext() != null}?",
			"{getInvokingContext(0) != null}?",
			"{foo.getContext() != null}?"
		};
		for (String pred : ctxRefPreds) {
			List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();
			String gText =
				"grammar G;\n" +
				"r : " + pred + " A | B ;\n" +
				"A : 'a' ; B : 'b' ;\n";
			Grammar g = processGrammarWithCapture(gText, warnings, null, null, false);
			assertFalse("Raw Java predicate " + pred + " must NOT flip isCtxDependent",
				findFirstPredCtxDependent(g.atn));
			List<ANTLRMessage> rawWarns = warningsOfType(warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE);
			assertEquals("Expected 1 RAW_JAVA_CONTEXT_IN_PREDICATE warning for " + pred, 1, rawWarns.size());
			assertNotNull("Warning must carry offending token", rawWarns.get(0).offendingToken);
			assertEquals("Warning must report predicate line", 2, rawWarns.get(0).line);
		}

		// 2. Identifiers inside string literals or comments: isCtxDependent=false and ZERO warnings
		List<ANTLRMessage> pureWarnings = new ArrayList<ANTLRMessage>();
		Grammar pure = processGrammarWithCapture(
			"grammar PureG;\n" +
			"r : { \"_localctx\".length() > 0 /* _ctx getContext */ // getRuleContext\n }? A | B ;\n" +
			"A : 'a' ; B : 'b' ;\n",
			pureWarnings, null, null, false);
		assertFalse("Strings and comments must keep isCtxDependent=false", findFirstPredCtxDependent(pure.atn));
		assertTrue("Strings and comments must not emit RAW_JAVA_CONTEXT_IN_PREDICATE",
			warningsOfType(pureWarnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());

		// 3. $ctx and rule parameter predicates stay isCtxDependent=true with ZERO raw-ctx warnings
		for (String depRule : new String[] {
			"r : {$ctx != null}? A | B ;",
			"r[boolean ok] : {$ok}? A | B ;"
		}) {
			List<ANTLRMessage> depWarnings = new ArrayList<ANTLRMessage>();
			Grammar depG = processGrammarWithCapture(
				"grammar DepG;\n" + depRule + "\nA : 'a' ; B : 'b' ;\n",
				depWarnings, null, null, false);
			assertTrue("$ attribute predicate must keep isCtxDependent=true: " + depRule,
				findFirstPredCtxDependent(depG.atn));
			assertTrue("ActionSplitter-marked predicate must not emit RAW_JAVA_CONTEXT_IN_PREDICATE",
				warningsOfType(depWarnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());
		}

		// 4. Inconclusive scans warn (207), keep isCtxDependent=false, and do NOT disable deferred AltBlock
		String[] inconclusivePreds = {
			"{ \"\"\"\nhi\n\"\"\" != null }?",
			"{ // \\u000a\n true }?",
			"{ a \\ b }?"
		};
		for (String pred : inconclusivePreds) {
			List<ANTLRMessage> incWarnings = new ArrayList<ANTLRMessage>();
			String gText =
				"grammar IncDef;\n" +
				"s : " + pred + " A B # Alt1\n" +
				"  | A C # Alt2\n" +
				"  ;\n" +
				"A : 'a' ; B : 'b' ; C : 'c' ;\n";
			Grammar incG = processGrammarWithCapture(gText, incWarnings, null, null, false);
			assertFalse("Inconclusive scan must NOT flip isCtxDependent: " + pred,
				findFirstPredCtxDependent(incG.atn));
			assertEquals("Inconclusive scan must emit RAW_JAVA_CONTEXT_IN_PREDICATE: " + pred,
				1, warningsOfType(incWarnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).size());
			String code = new CodeGenerator(incG).generateParser().render();
			assertTrue("Inconclusive scan must NOT disable deferred AltBlock (_syncPredictDeferred): " + pred,
				code.contains("_syncPredictDeferred("));
		}

		// 5. Strict match STILL disables deferred AltBlock (so enterRule moves before predicate) while isCtxDependent stays false
		Grammar strictCtxG = processGrammarWithCapture(
			"grammar StrictDef;\n" +
			"s : {_ctx != null}? A B # Alt1\n" +
			"  | A C # Alt2\n" +
			"  ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n",
			new ArrayList<ANTLRMessage>(), null, null, false);
		assertFalse("Strict raw _ctx must still keep isCtxDependent=false", findFirstPredCtxDependent(strictCtxG.atn));
		assertFalse("Strict raw _ctx match must still disable _syncPredictDeferred",
			new CodeGenerator(strictCtxG).generateParser().render().contains("_syncPredictDeferred("));

		// 6. Non-Java targets (grammar option AND -Dlanguage) MUST NOT run the Java scan or warn
		List<ANTLRMessage> pyWarnings = new ArrayList<ANTLRMessage>();
		Grammar pyG = processGrammarWithCapture(
			"parser grammar PyG;\n" +
			"options { language = Python3; }\n" +
			"tokens { A, B }\n" +
			"r : {_localctx != null}? A | { a \\ b }? B ;\n",
			pyWarnings, null, null, false);
		assertFalse(findFirstPredCtxDependent(pyG.atn));
		assertTrue("Non-Java options{language=Python3} must not emit RAW_JAVA_CONTEXT_IN_PREDICATE",
			warningsOfType(pyWarnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());

		List<ANTLRMessage> cppWarnings = new ArrayList<ANTLRMessage>();
		Grammar cppG = processGrammarWithCapture(
			"parser grammar CppG;\n" +
			"tokens { A, B }\n" +
			"r : {_ctx != null}? A | B ;\n",
			cppWarnings, null, "Cpp", false);
		assertFalse(findFirstPredCtxDependent(cppG.atn));
		assertTrue("Non-Java -Dlanguage=Cpp must not emit RAW_JAVA_CONTEXT_IN_PREDICATE",
			warningsOfType(cppWarnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());

		// 6b. Explicit options { language = Java; } and cmdLineOptions language=null BOTH default to Java and emit warning
		List<ANTLRMessage> explicitJavaWarnings = new ArrayList<ANTLRMessage>();
		Grammar explicitJavaG = processGrammarWithCapture(
			"parser grammar ExplicitJavaG;\n" +
			"options { language = Java; }\n" +
			"tokens { A, B }\n" +
			"r : {_ctx != null}? A | B ;\n",
			explicitJavaWarnings, null, null, false);
		assertFalse(findFirstPredCtxDependent(explicitJavaG.atn));
		assertEquals("Explicit options{language=Java} must emit RAW_JAVA_CONTEXT_IN_PREDICATE",
			1, warningsOfType(explicitJavaWarnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).size());

		explicitJavaG.ast.cmdLineOptions = Collections.singletonMap("language", (String) null);
		PredAST nullLangPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_ctx != null}?"));
		nullLangPred.g = explicitJavaG;
		assertFalse(UseDefAnalyzer.actionIsContextDependent(nullLangPred));

		// 7. Edge guards: non-PredAST ActionAST, detached PredAST (g == null), null tool / null errMgr, and lexer grammar
		ActionAST plainAction = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{_localctx != null}"));
		assertFalse(UseDefAnalyzer.actionIsContextDependent(plainAction));
		PredAST detachedPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_localctx != null}?"));
		assertFalse(UseDefAnalyzer.actionIsContextDependent(detachedPred));
		Grammar noToolG = new Grammar("grammar NoTool;\nr : A ;\nA : 'a' ;\n");
		PredAST noErrMgrPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_ctx != null}?"));
		noErrMgrPred.g = noToolG;
		noToolG.tool.errMgr = null;
		assertFalse(UseDefAnalyzer.actionIsContextDependent(noErrMgrPred));
		noErrMgrPred.g = new Grammar((Tool) null, noToolG.ast);
		assertFalse(UseDefAnalyzer.actionIsContextDependent(noErrMgrPred));
		List<ANTLRMessage> lexWarnings = new ArrayList<ANTLRMessage>();
		processGrammarWithCapture("lexer grammar LexRaw;\nA : {_ctx != null}? 'a' ;\n", lexWarnings, null, null, false);
		assertTrue("Lexer predicates must not emit RAW_JAVA_CONTEXT_IN_PREDICATE",
			warningsOfType(lexWarnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());
	}

	@Test
	public void testPredicatePurityAnalyzerWiredThroughToolProcess() throws Exception {
		// 1. Direct post-token predicate via Tool.process (no direct PredicatePurityAnalyzer.check call)
		List<ANTLRMessage> w1 = new ArrayList<ANTLRMessage>();
		Grammar g1 = processGrammarWithCapture(
			"grammar PostTok;\n" +
			"s : A {true}? B | A C ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n",
			w1, null, null, false);
		List<ANTLRMessage> p1 = warningsOfType(w1, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION);
		assertEquals("Expected 1 warning on s : A {true}? B | A C ;", 1, p1.size());
		assertNotNull("Warning must attach PredAST token", p1.get(0).offendingToken);
		assertEquals("Warning must point to line 2", 2, p1.get(0).line);
		assertTrue("Warning must point to predicate column", p1.get(0).charPosition > 0);
		String rendered1 = g1.tool.errMgr.getMessageTemplate(p1.get(0)).render();
		assertTrue("Message must state prediction does not use it: " + rendered1,
			rendered1.contains("not used while predicting"));
		assertTrue("Message must state committed alternative still evaluates it: " + rendered1,
			rendered1.contains("committed alternative still evaluates it"));

		// 2. Predicate after a rule call in the same alternative: A r {p}? B | A C
		List<ANTLRMessage> w2 = new ArrayList<ANTLRMessage>();
		processGrammarWithCapture(
			"grammar PostRule;\n" +
			"s : A r {true}? B | A C ;\n" +
			"r : X ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; X : 'x' ;\n",
			w2, null, null, false);
		List<ANTLRMessage> p2 = warningsOfType(w2, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION);
		assertEquals("Expected 1 warning on A r {true}? B | A C", 1, p2.size());
		assertEquals(2, p2.get(0).line);

		// 3. Predicate directly after a non-nullable rule call, after an action, after a nested multi-token non-nullable block
		//    (including RuleTransition, ActionTransition, and internal loop), and after a plus loop
		List<ANTLRMessage> w3 = new ArrayList<ANTLRMessage>();
		List<ANTLRMessage> e3 = new ArrayList<ANTLRMessage>();
		processGrammarWithCapture(
			"grammar PostMulti;\n" +
			"s1 : r {true}? B | A C ;\n" +
			"s2 : {int x = 1;} {x > 0}? A | B ;\n" +
			"s3 : (A B | C D) {true}? B | A D ;\n" +
			"s4 : A+ {true}? B | A C ;\n" +
			"s5 : A (A B | C D) {true}? B | A D ;\n" +
			"s6 : (r | A B) {true}? B | A D ;\n" +
			"s7 : ({int y = 0;} | A B) {true}? B | A D ;\n" +
			"s8 : (A* B | C D) {true}? B | A D ;\n" +
			"r : A ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n",
			w3, e3, null, false);
		assertTrue("Unexpected errors in PostMulti: " + e3, e3.isEmpty());
		List<ANTLRMessage> p3 = warningsOfType(w3, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION);
		assertEquals("Expected 8 warnings across s1..s8", 8, p3.size());

		// 4. Callee's own left-edge predicate MUST NOT warn against the caller
		List<ANTLRMessage> wCallee = new ArrayList<ANTLRMessage>();
		processGrammarWithCapture(
			"grammar CalleeLeft;\n" +
			"s : A r | A C ;\n" +
			"s2 : r | C ;\n" +
			"r : {true}? B ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n",
			wCallee, null, null, false);
		assertTrue("Callee left-edge predicate must not warn as if belonging to caller",
			warningsOfType(wCallee, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).isEmpty());

		// 5. Predicates still collected by closure at depth 0 MUST NOT warn
		List<ANTLRMessage> wDepth0 = new ArrayList<ANTLRMessage>();
		List<ANTLRMessage> eDepth0 = new ArrayList<ANTLRMessage>();
		processGrammarWithCapture(
			"grammar DepthZero;\n" +
			"s1 : {true}? A | B ;\n" +
			"s2 : emptyR {true}? B | A C ;\n" +
			"s3 : (A B | ) {true}? B | A C ;\n" +
			"s4 : A* {true}? B | A C ;\n" +
			"s5 : ({true}? A | B) | C ;\n" +
			"s6 : A* X {true}? B ;\n" +
			"s7 : emptyChain {true}? B | A C ;\n" +
			"s8 : (emptyR | A B) {true}? B | A C ;\n" +
			"s9 : ({true}? A)* ;\n" +
			"emptyR : ;\n" +
			"emptyChain : emptyR ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; X : 'x' ;\n",
			wDepth0, eDepth0, null, false);
		assertTrue("Unexpected errors in DepthZero: " + eDepth0, eDepth0.isEmpty());
		assertTrue("Depth-0 closure-collectible and single-alt post-loop predicates must not warn, got: " + wDepth0,
			warningsOfType(wDepth0, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).isEmpty());

		// 6. -Werror escalates PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION warning into an error
		List<ANTLRMessage> wErr = new ArrayList<ANTLRMessage>();
		List<ANTLRMessage> eErr = new ArrayList<ANTLRMessage>();
		processGrammarWithCapture(
			"grammar WerrPred;\n" +
			"s : A {true}? B | A C ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n",
			wErr, eErr, null, true);
		assertEquals(1, warningsOfType(wErr, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).size());
		assertFalse("-Werror must report WARNING_TREATED_AS_ERROR",
			warningsOfType(eErr, ErrorType.WARNING_TREATED_AS_ERROR).isEmpty());

		// 7. Defensive null / lexer / no-predicate guards on PredicatePurityAnalyzer.check
		assertEquals(0, PredicatePurityAnalyzer.check(null));
		Grammar clean = new Grammar("grammar CleanNoPred;\ns : A | B ;\nA : 'a' ; B : 'b' ;\n");
		assertEquals(0, PredicatePurityAnalyzer.check(clean));
		clean.atn = null;
		assertEquals(0, PredicatePurityAnalyzer.check(clean));
		Grammar nullSempreds = new Grammar("grammar NullSem;\ns : A | B ;\nA : 'a' ; B : 'b' ;\n");
		nullSempreds.sempreds = null;
		assertEquals(0, PredicatePurityAnalyzer.check(nullSempreds));
		LexerGrammar lex = new LexerGrammar("lexer grammar L; A : 'a' ;");
		assertEquals(0, PredicatePurityAnalyzer.check(lex));
	}

	@Test
	public void testPredicatePurityAnalyzerDefensiveAtnEdgeCases() throws Exception {
		// Synthetic parser ATN exercising every defensive null/bounds/boundary/dedup guard
		// in PredicatePurityAnalyzer without altering production behavior.
		Grammar g = new Grammar("grammar SynthPred;\ns : {true}? A | B ;\nA : 'a' ; B : 'b' ;\n");
		ATN atn = new ATN(ATNType.PARSER, 2);

		// Rule 0: valid rule with decisions; Rule 1: null start; Rule 2: null stop;
		// Rule 3: start.stateNumber < 0; Rule 4: pure-epsilon nullable helper rule.
		RuleStartState r0Start = new RuleStartState();
		r0Start.ruleIndex = 0;
		RuleStopState r0Stop = new RuleStopState();
		r0Stop.ruleIndex = 0;
		r0Start.stopState = r0Stop;
		atn.addState(r0Start);
		atn.addState(r0Stop);

		RuleStartState r2Start = new RuleStartState();
		r2Start.ruleIndex = 2;
		atn.addState(r2Start);

		RuleStartState r3Start = new RuleStartState();
		r3Start.ruleIndex = 3;
		r3Start.stateNumber = -1; // intentionally not added to atn.states
		RuleStopState r3Stop = new RuleStopState();
		r3Stop.ruleIndex = 3;
		atn.addState(r3Stop);
		r3Start.stopState = r3Stop;
		r3Start.addTransition(new EpsilonTransition(r3Stop));

		RuleStartState r4Start = new RuleStartState();
		r4Start.ruleIndex = 4;
		RuleStopState r4Stop = new RuleStopState();
		r4Stop.ruleIndex = 4;
		atn.addState(r4Start);
		atn.addState(r4Stop);
		r4Start.stopState = r4Stop;
		r4Start.addTransition(new EpsilonTransition(r4Stop));

		// In r0Start: transitions testing computePureEpsilonNullableRules guards:
		// ruleIndex < 0, ruleIndex >= numRules, followState == null, wrong ruleIndex, stateNumber < 0, and visited cycle
		BasicState foreignState = new BasicState();
		foreignState.ruleIndex = 99;
		atn.addState(foreignState);
		BasicState unnumbered = new BasicState();
		unnumbered.ruleIndex = 0;
		unnumbered.stateNumber = -1;
		BasicState r0Loop = new BasicState();
		r0Loop.ruleIndex = 0;
		atn.addState(r0Loop);
		r0Loop.addTransition(new EpsilonTransition(r0Start)); // visited.get(r0Start) == true
		r0Start.addTransition(new RuleTransition(r4Start, -1, 0, r0Stop));
		r0Start.addTransition(new RuleTransition(r4Start, 99, 0, r0Stop));
		r0Start.addTransition(new RuleTransition(r4Start, 4, 0, null));
		r0Start.addTransition(new EpsilonTransition(foreignState));
		r0Start.addTransition(new EpsilonTransition(unnumbered));
		r0Start.addTransition(new EpsilonTransition(r0Loop));

		atn.ruleToStartState = new RuleStartState[] { r0Start, null, r2Start, r3Start, r4Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, null, null, r3Stop, r4Stop };

		// Decision 0: null entry in decisionToState
		atn.decisionToState.add(null);

		// Decision 1: < 2 transitions (skipped)
		BasicBlockStartState d1 = new BasicBlockStartState();
		d1.ruleIndex = 0;
		d1.decision = 1;
		BlockEndState d1End = new BlockEndState();
		d1End.ruleIndex = 0;
		d1.endState = d1End;
		atn.addState(d1);
		atn.addState(d1End);
		d1.addTransition(new EpsilonTransition(d1End));
		atn.decisionToState.add(d1);

		// Decision 2: non-BlockStart, non-loop DecisionState (TokensStartState) with unmapped ruleIndex (r == null)
		TokensStartState d2 = new TokensStartState();
		d2.ruleIndex = 4;
		d2.decision = 2;
		atn.addState(d2);
		d2.addTransition(new EpsilonTransition(r4Stop));
		d2.addTransition(new AtomTransition(r4Stop, 1));
		atn.decisionToState.add(d2);

		// Decision 3: StarLoopEntryState with NO LoopEndState target -> findLoopEndState returns null,
		// and d3a loops back to d3 so enqueueBeforeTarget sees v instanceof StarLoopEntryState && v == ds.
		StarLoopEntryState d3 = new StarLoopEntryState();
		d3.ruleIndex = 0;
		d3.decision = 3;
		BasicState d3a = new BasicState();
		d3a.ruleIndex = 0;
		BasicState d3b = new BasicState();
		d3b.ruleIndex = 0;
		atn.addState(d3);
		atn.addState(d3a);
		atn.addState(d3b);
		d3a.addTransition(new EpsilonTransition(d3));
		d3.addTransition(new EpsilonTransition(d3a));
		d3.addTransition(new EpsilonTransition(d3b));
		atn.decisionToState.add(d3);

		// Decision 4: BlockStartState exercising nested block guards (end == null, rt.ruleIndex < 0 / >= len,
		// next == null / wrong ruleIndex / stateNumber < 0 / visited cycle), Phase 1 rt.ruleIndex < 0 / >= len,
		// self-edges back to ds in Phase 1 & Phase 2, RuleStopState boundary (stopBoundary != r0Stop),
		// nested.endState == stopBoundary, shared PredicateTransition dedup, and predAST == null.
		BasicBlockStartState d4 = new BasicBlockStartState();
		d4.ruleIndex = 0;
		d4.decision = 4;
		BlockEndState d4End = new BlockEndState();
		d4End.ruleIndex = 0;
		d4.endState = d4End;
		atn.addState(d4);
		atn.addState(d4End);

		// Nested block A: endState == null
		BasicBlockStartState nbNullEnd = new BasicBlockStartState();
		nbNullEnd.ruleIndex = 0;
		nbNullEnd.endState = null;
		atn.addState(nbNullEnd);
		nbNullEnd.addTransition(new AtomTransition(d4End, 1));
		nbNullEnd.addTransition(new AtomTransition(d4End, 2));

		// Nested block B: exercises blockCanDerivePureEpsilon ruleIndex<0, ruleIndex>=len, next==null, wrong rule,
		// stateNumber<0, visited cycle, and endState == d4End (stopBoundary -> triggers isBoundary inside enqueueIfInScope)
		BasicBlockStartState nbGuards = new BasicBlockStartState();
		nbGuards.ruleIndex = 0;
		nbGuards.endState = d4End;
		BasicState nbLoop = new BasicState();
		nbLoop.ruleIndex = 0;
		atn.addState(nbGuards);
		atn.addState(nbLoop);
		nbLoop.addTransition(new EpsilonTransition(nbGuards)); // visited.get(nbGuards) == true
		nbGuards.addTransition(new RuleTransition(r4Start, -1, 0, d4End));
		nbGuards.addTransition(new RuleTransition(r4Start, 99, 0, d4End));
		nbGuards.addTransition(new RuleTransition(r4Start, 4, 0, null));
		nbGuards.addTransition(new EpsilonTransition(foreignState));
		nbGuards.addTransition(new EpsilonTransition(unnumbered));
		nbGuards.addTransition(new EpsilonTransition(nbLoop));

		// Phase 1 state with out-of-range RuleTransitions, self-edge to d4, RuleStopState, unnumbered, foreign, and token -> Phase 2
		BasicState p1 = new BasicState();
		p1.ruleIndex = 0;
		BasicState p2a = new BasicState();
		p2a.ruleIndex = 0;
		BasicState p2b = new BasicState();
		p2b.ruleIndex = 0;
		BasicState p2Done = new BasicState();
		p2Done.ruleIndex = 0;
		atn.addState(p1);
		atn.addState(p2a);
		atn.addState(p2b);
		atn.addState(p2Done);

		p1.addTransition(new RuleTransition(r4Start, -1, 0, p2a));
		p1.addTransition(new RuleTransition(r4Start, 99, 0, p2b));
		p1.addTransition(new EpsilonTransition(d4));          // v == ds in Phase 1 (BlockStartState)
		p1.addTransition(new EpsilonTransition(r0Stop));      // RuleStopState != stopBoundary (d4End)
		p1.addTransition(new EpsilonTransition(foreignState));// ruleIndex != 0
		p1.addTransition(new EpsilonTransition(unnumbered));  // stateNumber < 0
		p1.addTransition(new AtomTransition(p2a, 1));

		// Shared PredicateTransition with unmapped predIndex (999 -> predAST == null) on two Phase 2 states
		// plus self-edge back to d4 in Phase 2 and merge into p2Done (visitedAfter already set)
		PredicateTransition sharedPt = new PredicateTransition(p2Done, 0, 999, false);
		p2a.addTransition(sharedPt);
		p2a.addTransition(new EpsilonTransition(d4));         // v == ds in Phase 2 (BlockStartState)
		p2b.addTransition(sharedPt);                          // reportedPreds.add(sharedPt) == false

		// Nested StarLoopEntryState with no LoopEndState reached from Phase 1 (findLoopEndState == null -> state == null in isBoundary)
		d4.addTransition(new EpsilonTransition(nbNullEnd));
		d4.addTransition(new EpsilonTransition(nbGuards));
		d4.addTransition(new EpsilonTransition(d3));
		d4.addTransition(new EpsilonTransition(p1));
		atn.decisionToState.add(d4);

		g.atn = atn;
		while (g.indexToRule.size() <= 4) {
			g.indexToRule.add(null);
		}
		// 1. With valid tool + errMgr -> reports sharedPt once (predAST == null -> tok == null)
		assertEquals(1, PredicatePurityAnalyzer.check(g));

		// 2. With g.tool.errMgr == null -> still counts 1 without NPE
		g.tool.errMgr = null;
		assertEquals(1, PredicatePurityAnalyzer.check(g));

		// 3. With g.tool == null -> still counts 1 without NPE
		Grammar nullToolG = new Grammar((Tool) null, g.ast);
		nullToolG.atn = atn;
		nullToolG.sempreds.putAll(g.sempreds);
		nullToolG.indexToRule.addAll(g.indexToRule);
		assertEquals(1, PredicatePurityAnalyzer.check(nullToolG));

		// 4. With atn.ruleToStartState == null -> computePureEpsilonNullableRules handles null safely
		ATN emptyRulesAtn = new ATN(ATNType.PARSER, 1);
		emptyRulesAtn.ruleToStartState = null;
		emptyRulesAtn.ruleToStopState = null;
		nullToolG.atn = emptyRulesAtn;
		assertEquals(0, PredicatePurityAnalyzer.check(nullToolG));
	}

	@Test
	public void testOuterAltEntryKindClassificationAndTestRigMsllCli() throws Exception {
		// Verify JavaOutputModelOptimizer computes explicit OuterAltEntryKind variants
		String gText =
			"grammar Kinds;\n" +
			"single : A # SingleL ;\n" +
			"ll1 : A # L1A | B # L1B ;\n" +
			"llStar : A B # LLA | A C # LLB ;\n" +
			"plain : A ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		Grammar g = new Grammar(gText);
		g.tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);
		ParserFile pf = (ParserFile) controller.buildParserOutputModel(false);
		assertNotNull(pf);

		Set<OuterAltEntryKind> seenKinds = EnumSet.noneOf(OuterAltEntryKind.class);
		for (RuleFunction rf : pf.parser.funcs) {
			for (SrcOp op : rf.code) {
				if (op instanceof CodeBlockForOuterMostAlt) {
					seenKinds.add(((CodeBlockForOuterMostAlt) op).entryKind);
				}
				else if (op instanceof LL1AltBlock) {
					for (CodeBlockForAlt alt : ((LL1AltBlock) op).alts) {
						if (alt instanceof CodeBlockForOuterMostAlt) {
							seenKinds.add(((CodeBlockForOuterMostAlt) alt).entryKind);
						}
					}
				}
			}
		}
		assertTrue("Expected DIRECT_INIT entry kind, saw: " + seenKinds, seenKinds.contains(OuterAltEntryKind.DIRECT_INIT));
		assertTrue("Expected DEFERRED_SYNC_FUSED entry kind, saw: " + seenKinds, seenKinds.contains(OuterAltEntryKind.DEFERRED_SYNC_FUSED));
		assertTrue("Expected MERGED_ALT1 entry kind, saw: " + seenKinds, seenKinds.contains(OuterAltEntryKind.MERGED_ALT1));

		// TestRig -msll executes directly on a .g4 grammar file without javac
		File tmpDir = new File(System.getProperty("java.io.tmpdir"), "antlr4-msll-testrig-" + System.nanoTime());
		assertTrue(tmpDir.mkdirs());
		File gFile = new File(tmpDir, "AmbCli.g4");
		File inFile = new File(tmpDir, "input.txt");
		try {
			try (FileWriter fw = new FileWriter(gFile)) {
				fw.write(
					"grammar AmbCli;\n" +
					"s : p1 | p2 ;\n" +
					"p1 : A B ;\n" +
					"p2 : A B ;\n" +
					"A : 'a' ; B : 'b' ; WS : [ \\t\\r\\n]+ -> skip ;\n");
			}
			try (FileWriter fw = new FileWriter(inFile)) {
				fw.write("a b");
			}
			PrintStream origOut = System.out;
			PrintStream origErr = System.err;
			ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
			ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
			try {
				System.setOut(new PrintStream(outBuf));
				System.setErr(new PrintStream(errBuf));
				TestRig rig = new TestRig(new String[] {
					gFile.getAbsolutePath(), "s", "-msll", "-tree", "-tokens", "-diagnostics", inFile.getAbsolutePath()
				});
				rig.process();
			}
			finally {
				System.setOut(origOut);
				System.setErr(origErr);
			}
			String outStr = outBuf.toString();
			String errStr = errBuf.toString();
			assertTrue("Expected both ambiguous trees in TestRig -msll output: " + outStr,
				outStr.contains("(s (p1 a b))") && outStr.contains("(s (p2 a b))"));
			assertTrue("Expected MSLL telemetry on stderr: " + errStr, errStr.contains("MSLL: trees=2"));
		}
		finally {
			inFile.delete();
			gFile.delete();
			tmpDir.delete();
		}
	}
}
