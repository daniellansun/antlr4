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
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link SemanticPipeline}, {@link LegacySemanticFallback},
 * {@link BasicSemanticChecks}, {@link BasicSemanticCheckEngine}, {@link SymbolChecks},
 * {@link RuleCollectorData}, {@link UseDefAnalyzer}, {@link PredicatePurityAnalyzer},
 * and {@link Tool#checkForRuleIssues}.
 */
public class TestSemanticsPipelinesAndPurity extends BaseTest {

	private static boolean hasMsg(List<ANTLRMessage> msgs, ErrorType type) {
		for (ANTLRMessage m : msgs) if (m.getErrorType() == type) return true;
		return false;
	}

	private static List<ANTLRMessage> msgsOf(List<ANTLRMessage> msgs, ErrorType type) {
		List<ANTLRMessage> out = new ArrayList<ANTLRMessage>();
		for (ANTLRMessage m : msgs) if (m.getErrorType() == type) out.add(m);
		return out;
	}

	private static boolean firstPredCtxDep(ATN atn) {
		for (ATNState s : atn.states) {
			if (s == null) continue;
			for (int i = 0; i < s.getNumberOfTransitions(); i++) {
				Transition t = s.transition(i);
				if (t instanceof PredicateTransition) return ((PredicateTransition) t).isCtxDependent;
			}
		}
		throw new AssertionError("No PredicateTransition found");
	}

	private static Grammar processWithCapture(String text, ErrorQueue eq, String langOverride, boolean werr) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		tool.warnings_are_errors = werr;
		if (langOverride != null) tool.grammarOptions = Collections.singletonMap("language", langOverride);
		GrammarRootAST root = tool.parse("Test.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		if (langOverride != null) root.cmdLineOptions = tool.grammarOptions;
		Grammar g = tool.createGrammar(root);
		g.fileName = "Test.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testRawJavaContextRefsAndUseDefAnalyzer() throws Exception {
		// 1. Raw Java context refs keep isCtxDependent=false and emit WARNING 207 with line
		for (String pred : new String[] {
			"{_localctx != null}?", "{_ctx != null}?", "{getContext() != null}?",
			"{getRuleContext() != null}?", "{getInvokingContext(0) != null}?", "{foo.getContext() != null}?"
		}) {
			ErrorQueue eq = new ErrorQueue();
			Grammar g = processWithCapture("grammar G;\nr : " + pred + " A | B ;\nA : 'a' ; B : 'b' ;\n", eq, null, false);
			assertFalse(firstPredCtxDep(g.atn));
			List<ANTLRMessage> rw = msgsOf(eq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE);
			assertEquals(1, rw.size());
			assertNotNull(rw.get(0).offendingToken);
			assertEquals(2, rw.get(0).line);
		}

		// 2. Strings/comments -> pure; $ctx / $param -> ctxDep=true & 0 raw warnings
		ErrorQueue pureEq = new ErrorQueue();
		Grammar pure = processWithCapture(
			"grammar PureG;\nr : { \"_localctx\".length() > 0 /* _ctx getContext */ // getRuleContext\n }? A | B ;\nA : 'a' ; B : 'b' ;\n",
			pureEq, null, false);
		assertFalse(firstPredCtxDep(pure.atn));
		assertTrue(msgsOf(pureEq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());

		for (String depRule : new String[] { "r : {$ctx != null}? A | B ;", "r[boolean ok] : {$ok}? A | B ;" }) {
			ErrorQueue eq = new ErrorQueue();
			Grammar depG = processWithCapture("grammar DepG;\n" + depRule + "\nA : 'a' ; B : 'b' ;\n", eq, null, false);
			assertTrue(firstPredCtxDep(depG.atn));
			assertTrue(msgsOf(eq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());
		}

		// 3. Inconclusive scans warn without disabling _syncPredictDeferred; strict _ctx disables deferred
		for (String pred : new String[] { "{ \"\"\"\nhi\n\"\"\" != null }?", "{ // \\u000a\n true }?", "{ a \\ b }?" }) {
			ErrorQueue eq = new ErrorQueue();
			Grammar incG = processWithCapture(
				"grammar IncDef;\ns : " + pred + " A B # Alt1 | A C # Alt2 ;\nA : 'a' ; B : 'b' ; C : 'c' ;\n", eq, null, false);
			assertFalse(firstPredCtxDep(incG.atn));
			assertEquals(1, msgsOf(eq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).size());
			assertTrue(new CodeGenerator(incG).generateParser().render().contains("_syncPredictDeferred("));
		}
		Grammar strictG = processWithCapture(
			"grammar StrictDef;\ns : {_ctx != null}? A B # Alt1 | A C # Alt2 ;\nA : 'a' ; B : 'b' ; C : 'c' ;\n",
			new ErrorQueue(), null, false);
		assertFalse(firstPredCtxDep(strictG.atn));
		assertFalse(new CodeGenerator(strictG).generateParser().render().contains("_syncPredictDeferred("));

		// 4. Non-Java targets skip Java scan; explicit Java & null cmdLineOptions language run scan; detached/null/lexer guards
		ErrorQueue pyEq = new ErrorQueue();
		Grammar pyG = processWithCapture("parser grammar PyG; options { language=Python3; } tokens { A, B } r : {_localctx != null}? A | { a \\ b }? B ;",
			pyEq, null, false);
		assertFalse(firstPredCtxDep(pyG.atn));
		assertTrue(msgsOf(pyEq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());

		ErrorQueue cppEq = new ErrorQueue();
		Grammar cppG = processWithCapture("parser grammar CppG; tokens { A, B } r : {_ctx != null}? A | B ;", cppEq, "Cpp", false);
		assertFalse(firstPredCtxDep(cppG.atn));
		assertTrue(msgsOf(cppEq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());

		ErrorQueue ejEq = new ErrorQueue();
		Grammar ejG = processWithCapture("parser grammar EjG; options { language=Java; } tokens { A, B } r : {_ctx != null}? A | B ;", ejEq, null, false);
		assertEquals(1, msgsOf(ejEq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).size());
		ejG.ast.cmdLineOptions = Collections.singletonMap("language", (String) null);
		PredAST nlPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_ctx != null}?"));
		nlPred.g = ejG;
		assertFalse(UseDefAnalyzer.actionIsContextDependent(nlPred));

		assertFalse(UseDefAnalyzer.actionIsContextDependent(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{_localctx != null}"))));
		assertFalse(UseDefAnalyzer.actionIsContextDependent(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_localctx != null}?"))));
		Grammar noToolG = new Grammar("grammar NoTool; r : A ; A : 'a' ;", SILENT);
		PredAST pGuard = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_ctx != null}?"));
		pGuard.g = noToolG;
		noToolG.tool.errMgr = null;
		assertFalse(UseDefAnalyzer.actionIsContextDependent(pGuard));
		pGuard.g = new Grammar((Tool) null, noToolG.ast);
		assertFalse(UseDefAnalyzer.actionIsContextDependent(pGuard));

		ErrorQueue lexEq = new ErrorQueue();
		processWithCapture("lexer grammar LexRaw; A : {_ctx != null}? 'a' ;", lexEq, null, false);
		assertTrue(msgsOf(lexEq.warnings, ErrorType.RAW_JAVA_CONTEXT_IN_PREDICATE).isEmpty());

		// 5. Direct UseDefAnalyzer.actionIsContextDependent with '$', qualified, non-local, setNonLocal, raw _ctx + lexer deps
		Grammar gUd = new Grammar("grammar Ud; start : a=sub ; sub : ID ; ID : [a-z]+ ;", SILENT);
		Alternative alt1 = gUd.getRule("start").alt[1];
		String[][] udCases = {
			{ "P", "{true}?", "F" }, { "P", "{$a != null}?", "T" }, { "P", "{$a.text != null}?", "T" },
			{ "A", "{$a = null;}", "T" }, { "P", "{$S::x != 0}?", "T" }, { "A", "{$S::x = 1;}", "T" },
			{ "P", "{ _ctx.getText().equals(\"$\") }?", "F" }
		};
		for (String[] c : udCases) {
			ActionAST act = "P".equals(c[0])
				? new PredAST(new CommonToken(ANTLRParser.SEMPRED, c[1]))
				: new ActionAST(new CommonToken(ANTLRParser.ACTION, c[1]));
			act.resolver = alt1;
			assertEquals(c[1], "T".equals(c[2]), UseDefAnalyzer.actionIsContextDependent(act));
		}
		LexerGrammar depLex = new LexerGrammar("lexer grammar LD; A : B C ; fragment B : 'b' ; fragment C : 'c' ;", SILENT);
		assertNotNull(UseDefAnalyzer.getRuleDependencies(depLex));
	}

	@Test
	public void testPredicatePurityAnalyzerBehavioralAndSyntheticAtnEdgeCases() throws Exception {
		// 1. Direct post-token, post-rule, multi-case (8 warnings), callee left-edge (0), depth-0 (0), -Werror escalation
		ErrorQueue eq1 = new ErrorQueue();
		Grammar g1 = processWithCapture("grammar PostTok;\ns : A {true}? B | A C ;\nA : 'a' ; B : 'b' ; C : 'c' ;\n", eq1, null, false);
		List<ANTLRMessage> p1 = msgsOf(eq1.warnings, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION);
		assertEquals(1, p1.size());
		assertEquals(2, p1.get(0).line);
		assertTrue(p1.get(0).charPosition > 0);
		String r1 = g1.tool.errMgr.getMessageTemplate(p1.get(0)).render();
		assertTrue(r1.contains("not used while predicting") && r1.contains("committed alternative still evaluates it"));

		ErrorQueue eq2 = new ErrorQueue();
		processWithCapture("grammar PostRule;\ns : A r {true}? B | A C ;\nr : X ;\nA : 'a' ; B : 'b' ; C : 'c' ; X : 'x' ;\n", eq2, null, false);
		assertEquals(1, msgsOf(eq2.warnings, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).size());

		ErrorQueue eq3 = new ErrorQueue();
		processWithCapture(
			"grammar PostMulti;\ns1 : r {true}? B | A C ;\ns2 : {int x = 1;} {x > 0}? A | B ;\n" +
			"s3 : (A B | C D) {true}? B | A D ;\ns4 : A+ {true}? B | A C ;\ns5 : A (A B | C D) {true}? B | A D ;\n" +
			"s6 : (r | A B) {true}? B | A D ;\ns7 : ({int y = 0;} | A B) {true}? B | A D ;\ns8 : (A* B | C D) {true}? B | A D ;\n" +
			"r : A ;\nA : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n", eq3, null, false);
		assertTrue(eq3.errors.isEmpty());
		assertEquals(8, msgsOf(eq3.warnings, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).size());

		ErrorQueue eqCallee = new ErrorQueue();
		processWithCapture("grammar CalleeLeft;\ns : A r | A C ;\ns2 : r | C ;\nr : {true}? B ;\nA : 'a' ; B : 'b' ; C : 'c' ;\n", eqCallee, null, false);
		assertTrue(msgsOf(eqCallee.warnings, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).isEmpty());

		ErrorQueue eqD0 = new ErrorQueue();
		processWithCapture(
			"grammar DepthZero;\ns1 : {true}? A | B ;\ns2 : emptyR {true}? B | A C ;\ns3 : (A B | ) {true}? B | A C ;\n" +
			"s4 : A* {true}? B | A C ;\ns5 : ({true}? A | B) | C ;\ns6 : A* X {true}? B ;\ns7 : emptyChain {true}? B | A C ;\n" +
			"s8 : (emptyR | A B) {true}? B | A C ;\ns9 : ({true}? A)* ;\nemptyR : ;\nemptyChain : emptyR ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; X : 'x' ;\n", eqD0, null, false);
		assertTrue(eqD0.errors.isEmpty() && msgsOf(eqD0.warnings, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).isEmpty());

		ErrorQueue eqWerr = new ErrorQueue();
		processWithCapture("grammar WerrPred;\ns : A {true}? B | A C ;\nA : 'a' ; B : 'b' ; C : 'c' ;\n", eqWerr, null, true);
		assertEquals(1, msgsOf(eqWerr.warnings, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION).size());
		assertTrue(hasMsg(eqWerr.errors, ErrorType.WARNING_TREATED_AS_ERROR));

		// 2. Null / lexer / empty guards
		assertEquals(0, PredicatePurityAnalyzer.check(null));
		Grammar clean = new Grammar("grammar Clean; s : A | B ; A : 'a' ; B : 'b' ;", SILENT);
		assertEquals(0, PredicatePurityAnalyzer.check(clean));
		clean.atn = null;
		assertEquals(0, PredicatePurityAnalyzer.check(clean));
		Grammar nullSem = new Grammar("grammar NS; s : A | B ; A : 'a' ; B : 'b' ;", SILENT);
		nullSem.sempreds = null;
		assertEquals(0, PredicatePurityAnalyzer.check(nullSem));
		assertEquals(0, PredicatePurityAnalyzer.check(new LexerGrammar("lexer grammar L; A : 'a' ;", SILENT)));
	}

	@Test
	public void testPredicatePurityAnalyzerSyntheticAtnEdgeCases() throws Exception {
		// Synthetic ATN covering all defensive null/bounds/loop/nested/dedup/rule_N guards
		ErrorQueue synEq = new ErrorQueue();
		Grammar g = new Grammar("grammar SynthPred; s : {true}? A | B ; A : 'a' ; B : 'b' ;", synEq);
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0s = new RuleStartState();
		r0s.ruleIndex = 0;
		RuleStopState r0e = new RuleStopState();
		r0e.ruleIndex = 0;
		r0s.stopState = r0e;
		RuleStartState r1s = new RuleStartState();
		r1s.ruleIndex = 1;
		RuleStopState r1e = new RuleStopState();
		r1e.ruleIndex = 1;
		r1s.stopState = r1e;
		RuleStartState r2s = new RuleStartState();
		r2s.ruleIndex = 2;
		RuleStartState r3s = new RuleStartState();
		r3s.ruleIndex = 3;
		r3s.stateNumber = -1;
		RuleStopState r3e = new RuleStopState();
		r3e.ruleIndex = 3;
		r3s.stopState = r3e;
		r3s.addTransition(new EpsilonTransition(r3e));
		RuleStartState r4s = new RuleStartState();
		r4s.ruleIndex = 4;
		RuleStopState r4e = new RuleStopState();
		r4e.ruleIndex = 4;
		r4s.stopState = r4e;
		r4s.addTransition(new EpsilonTransition(r4e));
		atn.addState(r0s);
		atn.addState(r0e);
		atn.addState(null);
		atn.addState(r1s);
		atn.addState(r1e);
		atn.addState(r2s);
		atn.addState(r3e);
		atn.addState(r4s);
		atn.addState(r4e);
		BasicState negRule = new BasicState();
		negRule.ruleIndex = -1;
		BasicState foreign = new BasicState();
		foreign.ruleIndex = 99;
		BasicState unnum = new BasicState();
		unnum.ruleIndex = 0;
		unnum.stateNumber = -1;
		BasicState r0Loop = new BasicState();
		r0Loop.ruleIndex = 0;
		atn.addState(negRule);
		atn.addState(foreign);
		atn.addState(r0Loop);
		r0Loop.addTransition(new EpsilonTransition(r0s));
		r0s.addTransition(new RuleTransition(r4s, -1, 0, r0e));
		r0s.addTransition(new RuleTransition(r4s, 99, 0, r0e));
		r0s.addTransition(new RuleTransition(r4s, 4, 0, null));
		r0s.addTransition(new EpsilonTransition(foreign));
		r0s.addTransition(new EpsilonTransition(unnum));
		r0s.addTransition(new EpsilonTransition(r0Loop));
		atn.ruleToStartState = new RuleStartState[] { r0s, null, r2s, r3s, r4s };
		atn.ruleToStopState = new RuleStopState[] { r0e, null, null, r3e, r4e };

		atn.decisionToState.add(null);
		BasicBlockStartState d1 = new BasicBlockStartState();
		d1.ruleIndex = 0;
		BlockEndState d1e = new BlockEndState();
		d1e.ruleIndex = 0;
		d1.endState = d1e;
		atn.addState(d1);
		atn.addState(d1e);
		d1.addTransition(new EpsilonTransition(d1e));
		atn.defineDecisionState(d1);

		java.io.PrintStream prevErr = System.err;
		System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream()));
		try {
			TokensStartState d2 = new TokensStartState();
			d2.ruleIndex = 4;
			atn.addState(d2);
			d2.addTransition(new EpsilonTransition(r4e));
			d2.addTransition(new AtomTransition(r4e, 1));
			atn.defineDecisionState(d2);

			StarLoopEntryState d3 = new StarLoopEntryState();
			d3.ruleIndex = 0;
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
			atn.defineDecisionState(d3);

			// Decision 4: nested null-end, nested start==end, nested unreg, nested guards, Phase 1/2 self-edges, shared unmapped PredicateTransition
			BasicBlockStartState d4 = new BasicBlockStartState();
			d4.ruleIndex = 0;
			BlockEndState d4e = new BlockEndState();
			d4e.ruleIndex = 0;
			d4.endState = d4e;
			BasicBlockStartState nbNull = new BasicBlockStartState();
			nbNull.ruleIndex = 0;
			BasicBlockStartState nbG = new BasicBlockStartState();
			nbG.ruleIndex = 0;
			nbG.endState = d4e;
			BasicState nbL = new BasicState();
			nbL.ruleIndex = 0;
			BasicBlockStartState nbBypass = new BasicBlockStartState();
			nbBypass.ruleIndex = 0;
			BlockEndState nbBypassE = new BlockEndState();
			nbBypassE.ruleIndex = 0;
			nbBypass.endState = nbBypassE;
			BasicBlockStartState nbUnreg = new BasicBlockStartState();
			nbUnreg.ruleIndex = 0;
			nbUnreg.stateNumber = -1;
			BlockEndState nbUnregE = new BlockEndState();
			nbUnregE.ruleIndex = 0;
			nbUnreg.endState = nbUnregE;
			BasicState p1s = new BasicState();
			p1s.ruleIndex = 0;
			BasicState p2a = new BasicState();
			p2a.ruleIndex = 0;
			BasicState p2b = new BasicState();
			p2b.ruleIndex = 0;
			BasicState p2d = new BasicState();
			p2d.ruleIndex = 0;
			atn.addState(d4);
			atn.addState(d4e);
			atn.addState(nbNull);
			atn.addState(nbG);
			atn.addState(nbL);
			atn.addState(nbBypass);
			atn.addState(nbBypassE);
			atn.addState(nbUnregE);
			atn.addState(p1s);
			atn.addState(p2a);
			atn.addState(p2b);
			atn.addState(p2d);
			nbNull.addTransition(new AtomTransition(d4e, 1));
			nbNull.addTransition(new AtomTransition(d4e, 2));
			nbL.addTransition(new EpsilonTransition(nbG));
			nbG.addTransition(new RuleTransition(r4s, -1, 0, d4e));
			nbG.addTransition(new RuleTransition(r4s, 99, 0, d4e));
			nbG.addTransition(new RuleTransition(r4s, 4, 0, null));
			nbG.addTransition(new EpsilonTransition(foreign));
			nbG.addTransition(new EpsilonTransition(unnum));
			nbG.addTransition(new EpsilonTransition(nbL));
			nbBypass.addTransition(new EpsilonTransition(nbBypassE));
			nbBypassE.addTransition(new AtomTransition(p2a, 1));
			p1s.addTransition(new RuleTransition(r4s, -1, 0, p2a));
			p1s.addTransition(new RuleTransition(r4s, 99, 0, p2b));
			p1s.addTransition(new EpsilonTransition(d4));
			p1s.addTransition(new EpsilonTransition(r0e));
			p1s.addTransition(new EpsilonTransition(foreign));
			p1s.addTransition(new EpsilonTransition(unnum));
			p1s.addTransition(new AtomTransition(p2a, 1));
			PredicateTransition sharedPt = new PredicateTransition(p2d, 0, 999, false);
			p2a.addTransition(sharedPt);
			p2a.addTransition(new EpsilonTransition(d4));
			p2b.addTransition(sharedPt);
			d4.addTransition(new EpsilonTransition(nbNull));
			d4.addTransition(new EpsilonTransition(nbG));
			d4.addTransition(new EpsilonTransition(nbBypass));
			d4.addTransition(new EpsilonTransition(nbUnreg));
			d4.addTransition(new EpsilonTransition(d3));
			d4.addTransition(new EpsilonTransition(p1s));
			atn.defineDecisionState(d4);
		}
		finally { System.setErr(prevErr); }

		// Decision 5 (StarLoopEntryState with LoopEndState + ruleIndex=4 -> "rule_4") & Decision 6 (PlusLoopbackState)
		StarLoopEntryState d5 = new StarLoopEntryState();
		d5.ruleIndex = 4;
		StarBlockStartState sb5 = new StarBlockStartState();
		sb5.ruleIndex = 4;
		LoopEndState le5 = new LoopEndState();
		le5.ruleIndex = 4;
		BasicState sa5 = new BasicState();
		sa5.ruleIndex = 4;
		atn.addState(d5);
		atn.addState(sb5);
		atn.addState(le5);
		atn.addState(sa5);
		atn.defineDecisionState(d5);
		d5.addTransition(new EpsilonTransition(sb5));
		d5.addTransition(new EpsilonTransition(le5));
		sb5.addTransition(new AtomTransition(sa5, 1));
		sa5.addTransition(new PredicateTransition(d5, 4, 0, false));
		le5.addTransition(new EpsilonTransition(r4e));

		PlusLoopbackState d6 = new PlusLoopbackState();
		d6.ruleIndex = 0;
		PlusBlockStartState pb6 = new PlusBlockStartState();
		pb6.ruleIndex = 0;
		BasicState pa6 = new BasicState();
		pa6.ruleIndex = 0;
		atn.addState(d6);
		atn.addState(pb6);
		atn.addState(pa6);
		atn.defineDecisionState(d6);
		d6.addTransition(new EpsilonTransition(pb6));
		d6.addTransition(new EpsilonTransition(r0e));
		pb6.addTransition(new AtomTransition(pa6, 1));
		pa6.addTransition(new PredicateTransition(d6, 0, 0, false));

		g.atn = atn;
		while (g.indexToRule.size() <= 4) g.indexToRule.add(null);
		g.indexToPredMap = null;
		assertEquals(3, PredicatePurityAnalyzer.check(g));
		assertTrue(hasMsg(synEq.warnings, ErrorType.PREDICATE_AFTER_TOKEN_OR_ACTION_IN_DECISION));
		g.tool.errMgr = null;
		assertEquals(3, PredicatePurityAnalyzer.check(g));
		Grammar nullToolG = new Grammar((Tool) null, g.ast);
		nullToolG.atn = atn;
		nullToolG.sempreds.putAll(g.sempreds);
		nullToolG.indexToRule.addAll(g.indexToRule);
		assertEquals(3, PredicatePurityAnalyzer.check(nullToolG));
		ATN noRulesAtn = new ATN(ATNType.PARSER, 1);
		noRulesAtn.ruleToStartState = null;
		noRulesAtn.ruleToStopState = null;
		nullToolG.atn = noRulesAtn;
		assertEquals(0, PredicatePurityAnalyzer.check(nullToolG));
	}

}
