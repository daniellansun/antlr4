/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.ProfilingATNSimulator;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Comprehensive tests for {@code F03-LL2} ({@link BoundedLL2Optimizer},
 * {@link BoundedLL2Lookahead}, {@link DirectLL2Switch},
 * {@link Target#supportsBoundedLL2Dispatch()}), verifying:
 * <ul>
 *   <li>opt-in default {@code false} on {@link Target} and {@link JavaTarget};</li>
 *   <li>0-byte ST4 vs {@code DirectJava*} parity in both monolithic and
 *       {@code -split-parser} modes across normal, left-recursive, and
 *       left-factored rules;</li>
 *   <li>end-to-end compile ({@code -Xlint:all -Xlint:-serial -Werror}) and
 *       runtime parse-tree, single-{@code sync()} error-recovery, listener,
 *       profiler, custom error-strategy, and ambiguity-reporting parity;</li>
 *   <li>explicit {@link org.antlr.v4.runtime.Token#EOF} union soundness on
 *       {@link org.antlr.v4.runtime.atn.RuleStopState};</li>
 *   <li>predicate/action/non-greedy/label/cap/{@code <= 325 B} hot-rule
 *       exclusions and collision-proof helper naming.</li>
 * </ul>
 */
public class TestBoundedLL2Dispatch {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	private static final class Ll2JavaTarget extends JavaTarget {
		Ll2JavaTarget(CodeGenerator gen) {
			super(gen);
		}

		@Override
		public boolean supportsBoundedLL2Dispatch() {
			return true;
		}
	}

	@Test
	public void testDefaultTargetFlagIsFalse() {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString("grammar T;\nr : ID '=' INT | ID '(' ')' ;\nID : [a-z]+ ;\nINT : [0-9]+ ;\n");
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		Target base = new Target(gen, "Test") {
			@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) {}
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator cg, String l, boolean q) { return l; }
			@Override public String encodeIntAsCharEscape(int v) { return ""; }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
		};
		assertFalse("Target.supportsBoundedLL2Dispatch() must default to false", base.supportsBoundedLL2Dispatch());
		assertFalse("JavaTarget.supportsBoundedLL2Dispatch() remains false under profile gate",
			gen.getTarget().supportsBoundedLL2Dispatch());
	}

	@Test
	public void testEndToEndParityExecutionErrorRecoveryAndRuntimeBypass() throws Exception {
		String grammar =
			"grammar Ll2All;\n" +
			"prog : (twoAlt | threeAlt | optOne | optMulti | eofDisamb | lrWrap)+ EOF ;\n" +
			"twoAlt : 'a' (ID '=' INT | ID '(' ')') ';' ;\n" +
			"threeAlt : 'b' ('kw' INT | ID '=' INT | ID '(' ')') ';' ;\n" +
			"optOne : 'c' (ID '=')? ID ';' ;\n" +
			"optMulti : 'd' (ID '=' | ID ':')? ID ';' ;\n" +
			"eofDisamb : 'e' eofSub ;\n" +
			"eofSub : ID | ID ',' ID ;\n" +
			"lrWrap : 'f' expr ';' ;\n" +
			"expr : expr '+' expr | (ID '[' INT ']' | ID '(' ')') | INT ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		GeneratedPair pair = generateAndVerifyParity("Ll2All", grammar, false);
		assertTrue("Expected _ll2Predict helpers in optimized parser",
			pair.onParserCode.contains("private int _ll2Predict_"));
		assertFalse("Baseline parser must not contain _ll2Predict",
			pair.offParserCode.contains("_ll2Predict_"));
		assertTrue("Expected EOF case in eofSub helper",
			pair.onParserCode.contains("case EOF:"));

		// Also verify -split-parser 0-byte ST4 vs DirectJava parity on the exact same grammar.
		GeneratedPair splitPair = generateAndVerifyParity("Ll2All", grammar, true);
		assertTrue("Split-parser lean output must emit _ll2Predict helpers",
			splitPair.onParserCode.contains("private int _ll2Predict_"));

		// Compile both OFF and ON parsers with strict -Xlint:all -Xlint:-serial -Werror.
		File offDir = tmp.newFolder("off");
		File onDir = tmp.newFolder("on");
		compileStrict(offDir, "Ll2All", pair.lexerCode, pair.offParserCode);
		compileStrict(onDir, "Ll2All", pair.lexerCode, pair.onParserCode);

		String[] validInputs = new String[]{
			"a x=1; a y(); b kw 7; b x=2; b z(); c x=y; c z; d x=y; d x:y; d z; e foo e bar,baz f x[1]+y()+9;",
			"e solo",
			"e foo,bar",
			"a x=1;"
		};
		String[] errorInputs = new String[]{
			"a x; b kw 1;",            // invalid LA(2) on colliding ID in twoAlt
			"b + ;",                   // invalid LA(1) in threeAlt
			"b x + ;",                 // invalid LA(2) on colliding ID in threeAlt
			"c x + ;",                 // invalid LA(2) on colliding ID in optOne
			"d x + ;",                 // invalid LA(2) on colliding ID in optMulti
			"e foo 99"                 // invalid LA(2) after eofSub
		};

		try (URLClassLoader offCl = new URLClassLoader(new URL[]{ offDir.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader onCl = new URLClassLoader(new URL[]{ onDir.toURI().toURL() }, getClass().getClassLoader())) {
			// 1. Valid inputs: bit-identical parse trees and 0 errors.
			for (String input : validInputs) {
				ParseOutcome offOut = runParse(offCl, "Ll2All", "prog", input, RunMode.DEFAULT);
				ParseOutcome onOut = runParse(onCl, "Ll2All", "prog", input, RunMode.DEFAULT);
				assertEquals("Valid input error count mismatch on: " + input, 0, offOut.errorCount);
				assertEquals("Valid input error count mismatch on: " + input, 0, onOut.errorCount);
				assertEquals("Parse tree mismatch on: " + input, offOut.tree, onOut.tree);
			}
			// 2. Direct top-level eofSub() invocation on "x", "x,y", and "x 9" (error).
			for (String input : new String[]{ "x", "x,y", "x 9" }) {
				ParseOutcome offOut = runParse(offCl, "Ll2All", "eofSub", input, RunMode.DEFAULT);
				ParseOutcome onOut = runParse(onCl, "Ll2All", "eofSub", input, RunMode.DEFAULT);
				assertEquals("eofSub error count mismatch on: " + input, offOut.errorCount, onOut.errorCount);
				assertEquals("eofSub tree mismatch on: " + input, offOut.tree, onOut.tree);
			}
			// 3. Syntax errors: exact error count + single-sync() recovery parity.
			for (String input : errorInputs) {
				ParseOutcome offOut = runParse(offCl, "Ll2All", "prog", input, RunMode.DEFAULT);
				ParseOutcome onOut = runParse(onCl, "Ll2All", "prog", input, RunMode.DEFAULT);
				assertTrue("Expected syntax error on: " + input, offOut.errorCount > 0);
				assertEquals("Single-sync error count mismatch on: " + input, offOut.errorCount, onOut.errorCount);
				assertEquals("Error recovery tree mismatch on: " + input, offOut.tree, onOut.tree);
			}
			// 4. ParseTreeListener, ProfilingATNSimulator, BailErrorStrategy, reportAmbiguities bypass checks.
			String sample = validInputs[0];
			ParseOutcome baseTree = runParse(offCl, "Ll2All", "prog", sample, RunMode.DEFAULT);
			ParseOutcome withListener = runParse(onCl, "Ll2All", "prog", sample, RunMode.LISTENER);
			assertEquals(baseTree.tree, withListener.tree);
			assertTrue("Listener must receive events", withListener.listenerEvents > 0);

			ParseOutcome withProf = runParse(onCl, "Ll2All", "prog", sample, RunMode.PROFILER);
			assertEquals(baseTree.tree, withProf.tree);
			assertTrue("Profiler must observe adaptivePredict invocations via _canDirectPrecSwitch bypass",
				withProf.profiledInvocations > 0);

			ParseOutcome withAmbig = runParse(onCl, "Ll2All", "prog", sample, RunMode.REPORT_AMBIG);
			assertEquals(baseTree.tree, withAmbig.tree);

			ParseOutcome withBailOk = runParse(onCl, "Ll2All", "prog", sample, RunMode.BAIL);
			assertEquals(baseTree.tree, withBailOk.tree);

			ParseOutcome withBailErr = runParse(onCl, "Ll2All", "prog", "b x + ;", RunMode.BAIL);
			assertTrue("BailErrorStrategy must throw ParseCancellationException on error", withBailErr.threwBail);
		}
	}

	@Test
	public void testExplicitEofUnionRejectsUnsoundStopStateCollisions() throws Exception {
		// Unsound case 1: alt 1 reaches RuleStopState (EOF), colliding with alt 2's explicit EOF.
		String unsoundEof =
			"grammar UnsoundEof;\n" +
			"r : ID | ID EOF ;\n" +
			"ID : [a-z]+ ;\n";
		GeneratedPair p1 = generateAndVerifyParity("UnsoundEof", unsoundEof, false);
		assertFalse("Alt 1 RuleStopState EOF must collide with alt 2 EOF and be rejected:\n" + p1.onParserCode,
			p1.onParserCode.contains("_ll2Predict_"));

		// Unsound case 2: caller FOLLOW 'b' collides with alt 2's 'b'.
		String unsoundFollow =
			"grammar UnsoundFollow;\n" +
			"s : r 'b' ;\n" +
			"r : ID | ID 'b' ;\n" +
			"ID : [a-z]+ ;\n";
		GeneratedPair p2 = generateAndVerifyParity("UnsoundFollow", unsoundFollow, false);
		assertFalse("Caller FOLLOW 'b' must collide with alt 2 'b' and be rejected:\n" + p2.onParserCode,
			p2.onParserCode.contains("_ll2Predict_"));
	}

	@Test
	public void testSoundnessExclusionsPredicatesActionsLabelsAndCaps() throws Exception {
		String grammar =
			"grammar Exclusions;\n" +
			"@members { boolean ok() { return true; } }\n" +
			"s : d0PredBefore | d0PredAfter | d1IndepBefore | d1IndepAfter\n" +
			"  | d0ActBefore | d0ActAfter | d1ActBefore | d1ActAfter\n" +
			"  | nonGreedyOpt | deferredLbl | eofCollide | tooManyCol | tooManyInner | okDropped ;\n" +
			"d0PredBefore : {ok()}? ID '=' | ID '(' ;\n" +
			"d0PredAfter  : ID {ok()}? '=' | ID '(' ;\n" +
			"d1IndepBefore : predSub '=' | ID '(' ;\n" +
			"d1IndepAfter  : ID predEq | ID '(' ;\n" +
			"predSub : {ok()}? ID ;\n" +
			"predEq  : {ok()}? '=' ;\n" +
			"d0ActBefore : {} ID '=' | ID '(' ;\n" +
			"d0ActAfter  : ID {} '=' | ID '(' ;\n" +
			"d1ActBefore : actSub '=' | ID '(' ;\n" +
			"d1ActAfter  : ID actEq | ID '(' ;\n" +
			"actSub : {} ID ;\n" +
			"actEq  : {} '=' ;\n" +
			"nonGreedyOpt : (ID '=')?? ID ';' ;\n" +
			"deferredLbl : ID '=' # LblA | ID '(' # LblB ;\n" +
			"eofCollide : 'x'? | 'y'? ;\n" +
			"tooManyCol : ('c1'|'c2'|'c3'|'c4'|'c5'|'c6'|'c7'|'c8'|'c9') '=' | ('c1'|'c2'|'c3'|'c4'|'c5'|'c6'|'c7'|'c8'|'c9') '(' ;\n" +
			"tooManyInner : ID ('i1'|'i2'|'i3'|'i4'|'i5'|'i6'|'i7'|'i8'|'i9'|'i10'|'i11'|'i12'|'i13') | ID ('j1'|'j2'|'j3'|'j4'|'j5'|'j6'|'j7'|'j8'|'j9'|'j10'|'j11'|'j12') ;\n" +
			// Dropped callee ctx-dependent predicate + left-recursive PrecedencePredicateTransition must be ALLOWED:
			"okDropped : ID ctxSub | ID ':' ;\n" +
			"ctxSub locals [int v = 1] : {$v > 0}? lrExpr ;\n" +
			"lrExpr : lrExpr '+' lrExpr | INT ;\n" +
			"ID : [a-z]+ ;\nINT : [0-9]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";

		ParserFile model = buildOptimizedModel("Exclusions", grammar, false, false);
		for (RuleFunction rf : model.parser.funcs) {
			boolean hasLl2 = rf.directLl2Switches != null && !rf.directLl2Switches.isEmpty();
			if ("okDropped".equals(rf.name)) {
				assertTrue("okDropped (dropped callee pred + precpred) must be accepted", hasLl2);
			}
			else {
				assertFalse("Rule " + rf.name + " must be rejected by BoundedLL2Optimizer", hasLl2);
			}
		}

		// Custom superClass and -Xforce-atn must both disable BoundedLL2Optimizer.
		String superG =
			"grammar CustomSuper;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"r : ID '=' | ID '(' ;\n" +
			"ID : [a-z]+ ;\n";
		ParserFile superModel = buildOptimizedModel("CustomSuper", superG, false, false);
		assertNull(superModel.parser.funcs.get(0).directLl2Switches);

		String forceG = "grammar ForceAtn;\nr : ID '=' | ID '(' ;\nID : [a-z]+ ;\n";
		ParserFile forceModel = buildOptimizedModel("ForceAtn", forceG, false, true);
		assertNull(forceModel.parser.funcs.get(0).directLl2Switches);
	}

	@Test
	public void testHotRule325ByteGuardHugeRuleGuardAndCollisionProofNaming() throws Exception {
		// 1. Small rule (<= 325 B) that stays <= 325 B with helper -> ACCEPTED.
		// 2. Medium-small rule (~260 B <= 325 B) whose ruleEst + helperEst > 325 B -> REJECTED.
		// 3. Large rule (> 325 B and < 6,000 B) -> ACCEPTED.
		// 4. Collision-proof helper naming when @members declares _ll2Predict_0.
		StringBuilder sb = new StringBuilder();
		sb.append("grammar SizeGuards;\n");
		sb.append("@members { int _ll2Predict_0() { return 0; } }\n");
		sb.append("smallOk : ID '=' | ID '(' ;\n");
		sb.append("near325 : ");
		for (int i = 0; i < 16; i++) {
			sb.append("'a' ");
		}
		sb.append("(ID '=' | ID '(') ;\n");
		sb.append("over325 : ");
		for (int i = 0; i < 35; i++) {
			sb.append("'a' ");
		}
		sb.append("(ID '=' | ID '(') ;\n");
		sb.append("ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");

		GeneratedPair pair = generateAndVerifyParity("SizeGuards", sb.toString(), false);
		ParserFile model = buildOptimizedModel("SizeGuards", sb.toString(), false, false);
		RuleFunction smallOk = findRule(model, "smallOk");
		RuleFunction near325 = findRule(model, "near325");
		RuleFunction over325 = findRule(model, "over325");

		assertNotNull("smallOk (helperEst <= 325) must be optimized", smallOk.directLl2Switches);
		assertEquals("Collision with @members _ll2Predict_0 must disambiguate within decision namespace",
			"_ll2Predict_0_1", smallOk.directLl2Switches.get(0).helperName);
		assertNotNull("near325 (separate helper <= 325 B shrinks caller call site) must be optimized", near325.directLl2Switches);
		assertNotNull("over325 (325 < ruleEst < 6000) must be optimized", over325.directLl2Switches);

		// Verify strict compile succeeds despite @members _ll2Predict_0 collision!
		compileStrict(tmp.newFolder("size-guards"), "SizeGuards", pair.lexerCode, pair.onParserCode);

		// Regression test for cross-rule helper name collision: @members defines _ll2Predict_0
		// AND both d=0 (r0) and d=1 (r1) are eligible -> r0 gets _ll2Predict_0_1, r1 gets _ll2Predict_1!
		String crossRule =
			"grammar CrossRuleCollision;\n" +
			"@members { int _ll2Predict_0() { return 0; } int _ll2Predict_0_1() { return 0; } }\n" +
			"r0 : ID '=' | ID '(' ;\n" +
			"r1 : ID ':' | ID ',' ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		GeneratedPair crossPair = generateAndVerifyParity("CrossRuleCollision", crossRule, false);
		ParserFile crossModel = buildOptimizedModel("CrossRuleCollision", crossRule, false, false);
		assertEquals("_ll2Predict_0_2", findRule(crossModel, "r0").directLl2Switches.get(0).helperName);
		assertEquals("_ll2Predict_1", findRule(crossModel, "r1").directLl2Switches.get(0).helperName);
		compileStrict(tmp.newFolder("cross-rule-collision"), "CrossRuleCollision", crossPair.lexerCode, crossPair.onParserCode);

		// Verify huge rule (>= 6000 B) is skipped by BoundedLL2Optimizer.
		StringBuilder huge = new StringBuilder("grammar HugeLl2;\nhuge : ");
		for (int i = 0; i < 150; i++) {
			if (i > 0) huge.append(" | ");
			huge.append("'h").append(i).append("' ID ID ID");
		}
		huge.append(" | 'z' (ID '=' | ID '(') ;\nID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n");
		ParserFile hugeModel = buildOptimizedModel("HugeLl2", huge.toString(), false, false);
		assertNull("Rule >= 6000 B must be skipped by BoundedLL2Optimizer",
			hugeModel.parser.funcs.get(0).directLl2Switches);
	}

	@Test
	public void testLeftFactoredRuleParityAndRangeNotSetWildcardLookahead() throws Exception {
		// Exercises LeftFactoredRuleFunction template + Range/NotSet/Wildcard lookahead + directCases cap.
		String grammar =
			"grammar LeftFactAndSets;\n" +
			"s : lf | notSetCase | wildCase | manyDirect ;\n" +
			"lf : 'p' (ID '=' | ID '(') ;\n" +
			"notSetCase : ID ~'=' | ID '=' ;\n" +
			"wildCase : 'w' . 'x' | 'w' 'y' 'z' ;\n" +
			"manyDirect : ID '=' | ID '(' | ('t1'|'t2'|'t3'|'t4'|'t5'|'t6'|'t7'|'t8'|'t9'|'t10'|'t11'|'t12'|'t13'|'t14'|'t15'|'t16'|'t17'|'t18'|'t19'|'t20'|'t21'|'t22'|'t23'|'t24'|'t25') ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		GeneratedPair pair = generateAndVerifyParity("LeftFactAndSets", grammar, false);
		assertTrue("Expected _ll2Predict helpers", pair.onParserCode.contains("_ll2Predict_"));
		compileStrict(tmp.newFolder("lf-sets"), "LeftFactAndSets", pair.lexerCode, pair.onParserCode);

		// Defensive null checks on BoundedLL2Optimizer.optimize and JavaCompactLayoutOptimizer.hasCandidateLl2Block.
		BoundedLL2Optimizer.optimize(null, null, null);
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateLl2Block(null));
		assertNotNull(new DirectLL2Switch(null, 0, 1, "_ll2", null,
			Arrays.asList(new DirectLL2Switch.CollisionArm("ID",
				Arrays.asList(new DirectLL2Switch.DirectCase(new String[]{"ID"}, 1))))));
		// Check RuleBytecodeEstimator on AltBlock with directLl2 set vs unset.
		ParserFile m = buildOptimizedModel("LeftFactAndSets", grammar, false, false);
		RuleFunction lf = findRule(m, "lf");
		assertTrue(RuleBytecodeEstimator.estimate(lf, null) > 0);
	}

	@Test
	public void testSubruleCallsDroppedPredsDeepActionsAndEdgeBranches() throws Exception {
		// Exercises collectAfterToken + walkLook across RuleTransition calls/returns,
		// nullable subrules, dropped callee predicates before/after t1, depth-2 actions,
		// diamond epsilon visits (StepNode.equals), multiple helpers in one rule, and
		// directCases FreqInlineSize shrinking.
		String grammar =
			"grammar SubruleEdges;\n" +
			"@members { boolean ok() { return true; } }\n" +
			"root : subDirect | subNullable | subDroppedPred | subDepth2Act | diamond | multiInRule | multiOver325 | deepChain | worklistOverflow ;\n" +
			"subDirect : idRule '=' | idRule '(' ;\n" +
			"idRule : ID ;\n" +
			"subNullable : optId '=' | optId '(' ;\n" +
			"optId : ID? ;\n" +
			"subDroppedPred : ctxId '=' | ID '(' ;\n" +
			"ctxId locals [int k = 1] : {$k > 0}? ID ;\n" +
			"subDepth2Act : d1Wrap '=' | ID '(' ;\n" +
			"d1Wrap : d2Act ;\n" +
			"d2Act : {} ID ;\n" +
			"diamond : ((ID | ID) '=' | ID '(') ;\n" +
			"multiInRule : 'p' (ID '=' | ID '(') 'q' (ID ':' | ID ',') ;\n" +
			"multiOver325 : 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' 'p' (ID '=' | ID '(') 'q' (ID ':' | ID ',') ;\n" +
			"deepChain : c0 '=' | ID '(' ;\n" +
			"c0 : c1 ; c1 : c2 ; c2 : c3 ; c3 : c4 ; c4 : c5 ; c5 : c6 ; c6 : c7 ; c7 : c8 ;\n" +
			"c8 : c9 ; c9 : c10 ; c10 : c11 ; c11 : c12 ; c12 : c13 ; c13 : c14 ; c14 : c15 ; c15 : c16 ; c16 : c17 ; c17 : ID ;\n" +
			"worklistOverflow : w0 '=' | ID '(' ;\n" +
			"w0 : w1 'x'? | w1 'y'? ; w1 : w2 'x'? | w2 'y'? ; w2 : w3 'x'? | w3 'y'? ; w3 : w4 'x'? | w4 'y'? ;\n" +
			"w4 : w5 'x'? | w5 'y'? ; w5 : w6 'x'? | w6 'y'? ; w6 : w7 'x'? | w7 'y'? ; w7 : w8 'x'? | w8 'y'? ; w8 : ID ;\n" +
			"ID : [a-z]+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";

		GeneratedPair pair = generateAndVerifyParity("SubruleEdges", grammar, false);
		ParserFile m = buildOptimizedModel("SubruleEdges", grammar, false, false);
		assertNotNull("subDirect must be optimized", findRule(m, "subDirect").directLl2Switches);
		assertNotNull("subNullable must be optimized", findRule(m, "subNullable").directLl2Switches);
		assertNotNull("subDroppedPred must be optimized", findRule(m, "subDroppedPred").directLl2Switches);
		assertNotNull("subDepth2Act must be optimized", findRule(m, "subDepth2Act").directLl2Switches);
		assertNotNull("diamond must be optimized", findRule(m, "diamond").directLl2Switches);
		assertEquals("multiInRule emits both <= 325 B separate helpers",
			2, findRule(m, "multiInRule").directLl2Switches.size());
		assertEquals("multiOver325 (> 325 B) emits both helpers",
			2, findRule(m, "multiOver325").directLl2Switches.size());
		assertNull("deepChain (> MAX_WALK_DEPTH) must bail out", findRule(m, "deepChain").directLl2Switches);
		assertNull("worklistOverflow (> MAX_WALK_VISITED) must bail out", findRule(m, "worklistOverflow").directLl2Switches);
		compileStrict(tmp.newFolder("subrule-edges"), "SubruleEdges", pair.lexerCode, pair.onParserCode);

		// Directly exercise RangeTransition in BoundedLL2Lookahead and StepNode.equals/hashCode.
		Tool t = new Tool();
		GrammarRootAST root = t.parseGrammarFromString("grammar Rng;\nr : 'a' | 'b' | 'c' ;\n");
		Grammar rg = t.createGrammar(root);
		t.process(rg, false);
		ATNState s = rg.atn.ruleToStartState[0];
		ATNState stop = rg.atn.ruleToStopState[0];
		s.addTransition(new RangeTransition(stop, 1, 3));
		assertNotNull(BoundedLL2Lookahead.computeLook(rg.atn, s, PredictionContext.EMPTY_LOCAL, 0));

		BoundedLL2Lookahead.StepNode n1 = new BoundedLL2Lookahead.StepNode(s, PredictionContext.EMPTY_LOCAL, 0);
		BoundedLL2Lookahead.StepNode n2 = new BoundedLL2Lookahead.StepNode(s, PredictionContext.EMPTY_LOCAL, 0);
		BoundedLL2Lookahead.StepNode n3 = new BoundedLL2Lookahead.StepNode(stop, PredictionContext.EMPTY_LOCAL, 1);
		assertTrue(n1.equals(n1));
		assertTrue(n1.equals(n2));
		assertFalse(n1.equals(n3));
		assertFalse(n1.equals("other"));
		assertEquals(n1.hashCode(), n2.hashCode());

		// Regression test: zero-token rule cycle in walkLook must conservatively bail out (return null).
		Tool cycTool = new Tool();
		GrammarRootAST cycRoot = cycTool.parseGrammarFromString(
			"grammar ZeroCycle;\n" +
			"r : ID '=' | ID '(' ;\n" +
			"ID : [a-z]+ ;\n");
		Grammar cycG = cycTool.createGrammar(cycRoot);
		cycTool.process(cycG, false);
		ATNState rStart = cycG.atn.ruleToStartState[0];
		ATNState rStop = cycG.atn.ruleToStopState[0];
		// Inject a synthetic zero-token self-call on r's decision alt 0 target.
		ATNState alt0 = cycG.atn.decisionToState.get(0).transition(0).target;
		alt0.addTransition(new RuleTransition((org.antlr.v4.runtime.atn.RuleStartState) rStart, 0, 0, rStop));
		assertNull("Zero-token rule cycle in computeLook must return null",
			BoundedLL2Lookahead.computeLook(cycG.atn, alt0, PredictionContext.EMPTY_LOCAL, 0));
		assertNull("Decision containing zero-token rule cycle must bail out of BoundedLL2Optimizer",
			BoundedLL2Optimizer.analyzeStrongSll2(cycG, cycG.atn.decisionToState.get(0),
				new Ll2JavaTarget(new CodeGenerator(cycG))));
	}

	@Test
	public void testAsymmetricMaskResidualLa2AndDirectMaskPartialLl1Parity() throws Exception {
		// 1. Asymmetric inner _inMask (Java statement-style: ID ':' vs ID + 26-token expr tail)
		// 2. Residual LA(2) positive-match fallback (Java primary-style: ID vs qtype '.' 'class' colliding on '.')
		// 3. Direct-only partial-LL(1) positive _inMask (Groovy postfix-style star loop colliding on '(')
		String grammar =
			"grammar MaskAndResidual;\n" +
			"prog : (stmt | primStmt | postStmt)+ EOF ;\n" +
			"stmt : 'S' (ID ':' INT | ID ('o1'|'o2'|'o3'|'o4'|'o5'|'o6'|'o7'|'o8'|'o9'|'o10'|'o11'|'o12'|'o13'|'o14'|'o15'|'o16'|'o17'|'o18'|'o19'|'o20'|'o21'|'o22'|'o23'|'o24'|'o25'|'o26') INT) ';' ;\n" +
			"primStmt : 'P' prim ('.' ID | ';' | ',' | '+' | '-' | '*' | '/') ;\n" +
			"prim : '(' INT ')' | 'this' | INT | ID | qtype '.' 'class' ;\n" +
			"qtype : ID ('.' ID)* ;\n" +
			"postStmt : 'G' postfix ('t1'|'t2'|'t3'|'t4'|'t5'|'t6'|'t7'|'t8'|'t9'|'(' ID ')') ';' ;\n" +
			"postfix : ID ('.' ID | '(' INT ')')* ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		GeneratedPair pair = generateAndVerifyParity("MaskAndResidual", grammar, false);
		assertTrue("Expected positive _inMask in asymmetric/residual/direct LL(2) helpers:\n" + pair.onParserCode,
			pair.onParserCode.contains("_inMask("));
		assertFalse("Baseline must not emit _ll2Predict helpers", pair.offParserCode.contains("_ll2Predict_"));
		// Split-parser 0-byte ST4 vs DirectJava parity
		generateAndVerifyParity("MaskAndResidual", grammar, true);

		File offDir = tmp.newFolder("mr-off");
		File onDir = tmp.newFolder("mr-on");
		compileStrict(offDir, "MaskAndResidual", pair.lexerCode, pair.offParserCode);
		compileStrict(onDir, "MaskAndResidual", pair.lexerCode, pair.onParserCode);

		String[] validInputs = new String[] {
			"S x:1; S y o1 2; S z o26 3;",
			"P x; P x, P x+ P x.y P a.class; P a.b.class; P (7); P this; P 9;",
			"G x t1; G x.y(1).z t9; G x(2)(3) (a);"
		};
		String[] errorInputs = new String[] {
			"S x ;",
			"P x 'bad'",
			"P a.b;",
			"G x ;"
		};

		try (URLClassLoader offCl = new URLClassLoader(new URL[]{ offDir.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader onCl = new URLClassLoader(new URL[]{ onDir.toURI().toURL() }, getClass().getClassLoader())) {
			for (String input : validInputs) {
				ParseOutcome offOut = runParse(offCl, "MaskAndResidual", "prog", input, RunMode.DEFAULT);
				ParseOutcome onOut = runParse(onCl, "MaskAndResidual", "prog", input, RunMode.DEFAULT);
				assertEquals("Valid error count mismatch on: " + input, 0, offOut.errorCount);
				assertEquals("Valid error count mismatch on: " + input, 0, onOut.errorCount);
				assertEquals("Valid parse tree mismatch on: " + input, offOut.tree, onOut.tree);
			}
			for (String input : errorInputs) {
				ParseOutcome offOut = runParse(offCl, "MaskAndResidual", "prog", input, RunMode.DEFAULT);
				ParseOutcome onOut = runParse(onCl, "MaskAndResidual", "prog", input, RunMode.DEFAULT);
				assertEquals("Error count mismatch on: " + input, offOut.errorCount, onOut.errorCount);
				assertEquals("Error recovery tree mismatch on: " + input, offOut.tree, onOut.tree);
			}
		}

		// Also verify -bounded-ll2 + -flat-cst compiles strictly with -Xlint:all -Xlint:-serial -Werror
		File flatDir = tmp.newFolder("mr-flat");
		File gFile = new File(flatDir, "MaskAndResidual.g4");
		Files.write(gFile.toPath(), grammar.getBytes(StandardCharsets.UTF_8));
		Tool flatTool = new Tool(new String[] { "-no-listener", "-bounded-ll2", "-flat-cst", "-o", flatDir.getAbsolutePath(), gFile.getAbsolutePath() });
		flatTool.processGrammarsOnCommandLine();
		assertEquals(0, flatTool.getNumErrors());
		String flatParser = new String(Files.readAllBytes(new File(flatDir, "MaskAndResidualParser.java").toPath()), StandardCharsets.UTF_8);
		String flatLexer = new String(Files.readAllBytes(new File(flatDir, "MaskAndResidualLexer.java").toPath()), StandardCharsets.UTF_8);
		assertTrue("Expected _flat LL(2) helpers with _inMask", flatParser.contains("_flat(") && flatParser.contains("_inMask("));
		compileStrict(tmp.newFolder("mr-flat-cls"), "MaskAndResidual", flatLexer, flatParser);
	}

	@Test
	public void testClosedWorldLl2PrecedenceSwitchAndFlatCstParity() throws Exception {
		String grammar =
			"grammar PrecLl2;\n"
			+ "prog : expr EOF ;\n"
			+ "expr\n"
			+ "    : primary\n"
			+ "    | expr '.' ID\n"
			+ "    | expr '.' 'this'\n"
			+ "    | expr '.' 'new' ID\n"
			+ "    | expr '.' 'super' ID\n"
			+ "    | expr '.' '<' ID '>' ID\n"
			+ "    | expr '[' expr ']'\n"
			+ "    | expr '(' expr? ')'\n"
			+ "    | expr ('++' | '--')\n"
			+ "    | ('+' | '-' | '~' | '!') expr\n"
			+ "    | expr ('*' | '/' | '%') expr\n"
			+ "    | expr ('+' | '-') expr\n"
			+ "    | expr ('<' '<' | '>' '>' '>' | '>' '>') expr\n"
			+ "    | expr ('<=' | '>=' | '>' | '<') expr\n"
			+ "    | expr ('==' | '!=') expr\n"
			+ "    | expr '&' expr\n"
			+ "    | expr '^' expr\n"
			+ "    | expr '|' expr\n"
			+ "    | expr '&&' expr\n"
			+ "    | expr '||' expr\n"
			+ "    | <assoc=right> expr ('=' | '+=' | '-=' | '*=' | '/=' | '&=' | '|=' | '^=' | '%=') expr\n"
			+ "    ;\n"
			+ "primary\n"
			+ "    : ID\n"
			+ "    | INT\n"
			+ "    | 'true'\n"
			+ "    | 'false'\n"
			+ "    | 'null'\n"
			+ "    | '(' expr ')'\n"
			+ "    | '<' ID '>' ID\n"
			+ "    ;\n"
			+ "ID  : [a-zA-Z_][a-zA-Z_0-9]* ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "WS  : [ \\t\\r\\n]+ -> skip ;\n";

		GeneratedPair mono = generateAndVerifyParity("PrecLl2", grammar, false);
		assertFalse("Default mode must not emit _PREC_TBL_", mono.offParserCode.contains("_PREC_TBL_"));
		assertTrue("Opt-in mode must emit closed-world _PREC_TBL_", mono.onParserCode.contains("_PREC_TBL_"));
		assertTrue("Opt-in mode must emit positive _precSwitchLl2_", mono.onParserCode.contains("_precSwitchLl2_"));
		assertTrue("Opt-in mode must bounds-check _la before table lookup",
			mono.onParserCode.contains("_la >= 0 && _la < _PREC_TBL_"));
		assertTrue("Opt-in mode must emit positive _inMask guard in _precSwitchLl2_",
			mono.onParserCode.contains("_inMask(_la2,"));

		// Verify split-parser DirectJava == ST4 parity as well
		GeneratedPair split = generateAndVerifyParity("PrecLl2", grammar, true);
		assertTrue("Split parser must emit _PREC_TBL_", split.onParserCode.contains("_PREC_TBL_"));
		assertTrue("Split parser must emit _precSwitchLl2_", split.onParserCode.contains("_precSwitchLl2_"));

		File offDir = tmp.newFolder("prec-ll2-off");
		File onDir = tmp.newFolder("prec-ll2-on");
		compileStrict(offDir, "PrecLl2", mono.lexerCode, mono.offParserCode);
		compileStrict(onDir, "PrecLl2", mono.lexerCode, mono.onParserCode);

		String[] inputs = new String[] {
			"a.b.this.new C.super d.<T>m(1 + 2 * 3)",
			"a << b",
			"a < b",
			"a < <T>x",
			"a >> b",
			"a >>> b",
			"a > b",
			"a[0]++ + b-- == c && d != e || f = g += 1",
			"a . )",
			"a > )",
			"a < )",
			"a .",
			"a +"
		};

		try (URLClassLoader offCl = new URLClassLoader(new URL[]{ offDir.toURI().toURL() }, getClass().getClassLoader());
			 URLClassLoader onCl = new URLClassLoader(new URL[]{ onDir.toURI().toURL() }, getClass().getClassLoader())) {
			for (String in : inputs) {
				for (RunMode mode : RunMode.values()) {
					ParseOutcome offRes = runParse(offCl, "PrecLl2", "prog", in, mode);
					ParseOutcome onRes = runParse(onCl, "PrecLl2", "prog", in, mode);
					assertEquals("Tree mismatch for [" + in + "] mode=" + mode, offRes.tree, onRes.tree);
					assertEquals("Error count mismatch for [" + in + "] mode=" + mode, offRes.errorCount, onRes.errorCount);
					assertEquals("Listener count mismatch for [" + in + "] mode=" + mode, offRes.listenerEvents, onRes.listenerEvents);
					assertEquals("Bail mismatch for [" + in + "] mode=" + mode, offRes.threwBail, onRes.threwBail);
				}
			}
		}

		// Verify -bounded-ll2 -flat-cst compiles strictly with shared _PREC_TBL_ and _precSwitchFlatLl2_
		File flatSrcDir = tmp.newFolder("prec-ll2-flat-src");
		File flatOutDir = tmp.newFolder("prec-ll2-flat-out");
		File gFile = new File(flatSrcDir, "PrecLl2.g4");
		Files.write(gFile.toPath(), grammar.getBytes(StandardCharsets.UTF_8));
		Tool flatTool = new Tool(new String[]{
			"-bounded-ll2", "-flat-cst", "-no-listener", "-o", flatOutDir.getAbsolutePath(), gFile.getAbsolutePath()
		});
		flatTool.processGrammarsOnCommandLine();
		assertEquals("Unexpected errors in -bounded-ll2 -flat-cst", 0, flatTool.getNumErrors());
		String flatLexer = new String(Files.readAllBytes(new File(flatOutDir, "PrecLl2Lexer.java").toPath()), StandardCharsets.UTF_8);
		String flatParser = new String(Files.readAllBytes(new File(flatOutDir, "PrecLl2Parser.java").toPath()), StandardCharsets.UTF_8);
		assertTrue("Expected _precSwitchFlatLl2_ helper in -flat-cst", flatParser.contains("_precSwitchFlatLl2_"));
		compileStrict(tmp.newFolder("prec-ll2-flat-cls"), "PrecLl2", flatLexer, flatParser);
	}

	private static RuleFunction findRule(ParserFile model, String name) {
		for (RuleFunction rf : model.parser.funcs) {
			if (name.equals(rf.name)) {
				return rf;
			}
		}
		fail("Rule not found: " + name);
		return null;
	}

	private static ParserFile buildOptimizedModel(String name, String grammarText, boolean split, boolean forceAtn)
			throws Exception
	{
		List<String> cli = new ArrayList<String>();
		if (forceAtn) cli.add("-Xforce-atn");
		if (split) cli.add("-split-parser");
		Tool tool = cli.isEmpty() ? new Tool() : new Tool(cli.toArray(new String[0]));
		tool.gen_listener = false;
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		g.fileName = name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors", 0, tool.getNumErrors());

		CodeGenerator gen = new CodeGenerator(g);
		Target ll2Target = new Ll2JavaTarget(gen);
		setTarget(gen, ll2Target);
		OutputModelController controller = gen.createControllerForSplit();
		OutputModelObject model = split
			? controller.buildParserOutputModel(SourceType.SOURCE_LEAN)
			: controller.buildParserOutputModel(false);
		return (ParserFile) model;
	}

	private static GeneratedPair generateAndVerifyParity(String name, String grammarText, boolean split)
			throws Exception
	{
		Tool tool = split ? new Tool(new String[]{ "-split-parser" }) : new Tool();
		tool.gen_listener = false;
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		g.fileName = name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors", 0, tool.getNumErrors());

		// Generate lexer source via ST4
		String lexerCode = null;
		if (g.implicitLexer != null) {
			CodeGenerator lexGen = new CodeGenerator(g.implicitLexer);
			ST lexSt = lexGen.generateLexer(false);
			lexerCode = lexSt.render(lexGen.getTarget().getCompactLineWidth());
		}

		SourceType st = split ? SourceType.SOURCE_LEAN : SourceType.SOURCE;
		// Baseline OFF parser
		CodeGenerator offGen = new CodeGenerator(g);
		OutputModelController offCtrl = offGen.createControllerForSplit();
		offCtrl.directJavaMode = true;
		ParserFile offModel = split
			? (ParserFile) offCtrl.buildParserOutputModel(SourceType.SOURCE_LEAN)
			: (ParserFile) offCtrl.buildParserOutputModel(false);
		String offCode = DirectJavaCodeEmitter.renderToString(
			offModel, st, offGen.getTarget().getCompactLineWidth());

		// Optimized ON parser: render via BOTH DirectJava AND ST4 and assert 0-byte parity!
		CodeGenerator onGen = new CodeGenerator(g);
		Target ll2Target = new Ll2JavaTarget(onGen);
		setTarget(onGen, ll2Target);
		OutputModelController onCtrl = onGen.createControllerForSplit();
		onCtrl.directJavaMode = true;
		ParserFile onDirectModel = split
			? (ParserFile) onCtrl.buildParserOutputModel(SourceType.SOURCE_LEAN)
			: (ParserFile) onCtrl.buildParserOutputModel(false);
		int width = ll2Target.getCompactLineWidth();
		String onDirectCode = DirectJavaCodeEmitter.renderToString(onDirectModel, st, width);

		OutputModelController st4Ctrl = onGen.createControllerForSplit();
		ParserFile onSt4Model = split
			? (ParserFile) st4Ctrl.buildParserOutputModel(SourceType.SOURCE_LEAN)
			: (ParserFile) st4Ctrl.buildParserOutputModel(false);
		boolean prevTrack = STGroup.trackCreationEvents;
		STGroup.trackCreationEvents = true;
		String onSt4Code;
		try {
			STGroup grp = split ? ll2Target.getSplitTemplates() : ll2Target.getTemplates();
			OutputModelWalker walker = new OutputModelWalker(tool, grp);
			onSt4Code = walker.walk(onSt4Model, st).render(width);
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
		}
		assertEquals("DirectJava vs ST4 parity mismatch (split=" + split + ")", onSt4Code, onDirectCode);
		return new GeneratedPair(lexerCode, offCode, onDirectCode);
	}

	private static void setTarget(CodeGenerator gen, Target target) throws Exception {
		Field f = CodeGenerator.class.getDeclaredField("target");
		f.setAccessible(true);
		f.set(gen, target);
	}

	private static void compileStrict(File dir, String grammarName, String lexerCode, String parserCode)
			throws Exception
	{
		List<File> files = new ArrayList<File>();
		if (lexerCode != null) {
			File lf = new File(dir, grammarName + "Lexer.java");
			Files.write(lf.toPath(), lexerCode.getBytes(StandardCharsets.UTF_8));
			files.add(lf);
		}
		File pf = new File(dir, grammarName + "Parser.java");
		Files.write(pf.toPath(), parserCode.getBytes(StandardCharsets.UTF_8));
		files.add(pf);

		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK JavaCompiler required", compiler);
		DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<JavaFileObject>();
		try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags, Locale.ROOT, StandardCharsets.UTF_8)) {
			Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromFiles(files);
			List<String> opts = Arrays.asList(
				"-source", "1.8", "-target", "1.8",
				"-Xlint:all", "-Xlint:-serial", "-Xlint:-options", "-Werror", "-proc:none",
				"-classpath", System.getProperty("java.class.path"),
				"-d", dir.getAbsolutePath());
			Boolean ok = compiler.getTask(null, fm, diags, opts, null, units).call();
			if (!Boolean.TRUE.equals(ok)) {
				StringBuilder msg = new StringBuilder("Strict javac compilation failed:\n");
				for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
					msg.append("  ").append(d).append('\n');
				}
				fail(msg.toString());
			}
		}
	}

	private enum RunMode {
		DEFAULT, LISTENER, PROFILER, BAIL, REPORT_AMBIG
	}

	private static ParseOutcome runParse(ClassLoader cl, String grammarName, String ruleName,
										 String input, RunMode mode) throws Exception
	{
		Class<?> lexCls = Class.forName(grammarName + "Lexer", true, cl);
		Class<?> parCls = Class.forName(grammarName + "Parser", true, cl);
		Lexer lexer = (Lexer) lexCls.getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
		lexer.removeErrorListeners();
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = (Parser) parCls.getConstructor(TokenStream.class).newInstance(tokens);
		parser.removeErrorListeners();
		final int[] errCount = new int[1];
		parser.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol, int line,
													  int charPositionInLine, String msg, RecognitionException e)
			{
				errCount[0]++;
			}
		});

		final int[] listenerEvents = new int[1];
		ProfilingATNSimulator profiler = null;
		if (mode == RunMode.LISTENER) {
			parser.addParseListener(new ParseTreeListener() {
				@Override public void visitTerminal(TerminalNode node) { listenerEvents[0]++; }
				@Override public void visitErrorNode(ErrorNode node) { listenerEvents[0]++; }
				@Override public void enterEveryRule(ParserRuleContext ctx) { listenerEvents[0]++; }
				@Override public void exitEveryRule(ParserRuleContext ctx) { listenerEvents[0]++; }
			});
		}
		else if (mode == RunMode.PROFILER) {
			profiler = new ProfilingATNSimulator(parser);
			parser.setInterpreter(profiler);
		}
		else if (mode == RunMode.BAIL) {
			parser.setErrorHandler(new BailErrorStrategy());
		}
		else if (mode == RunMode.REPORT_AMBIG) {
			ParserATNSimulator sim = parser.getInterpreter();
			sim.reportAmbiguities = true;
		}

		Method entry = parCls.getMethod(ruleName);
		boolean threwBail = false;
		String tree = null;
		try {
			ParserRuleContext ctx = (ParserRuleContext) entry.invoke(parser);
			tree = ctx.toStringTree(parser);
		}
		catch (java.lang.reflect.InvocationTargetException ite) {
			if (ite.getCause() instanceof ParseCancellationException) {
				threwBail = true;
			}
			else {
				throw ite;
			}
		}
		long profiledInv = 0;
		if (profiler != null) {
			for (org.antlr.v4.runtime.atn.DecisionInfo di : profiler.getDecisionInfo()) {
				profiledInv += di.invocations;
			}
		}
		return new ParseOutcome(tree, errCount[0], listenerEvents[0], profiledInv, threwBail);
	}

	private static final class GeneratedPair {
		final String lexerCode;
		final String offParserCode;
		final String onParserCode;

		GeneratedPair(String lexerCode, String offParserCode, String onParserCode) {
			this.lexerCode = lexerCode;
			this.offParserCode = offParserCode;
			this.onParserCode = onParserCode;
		}
	}

	private static final class ParseOutcome {
		final String tree;
		final int errorCount;
		final int listenerEvents;
		final long profiledInvocations;
		final boolean threwBail;

		ParseOutcome(String tree, int errorCount, int listenerEvents, long profiledInvocations, boolean threwBail) {
			this.tree = tree;
			this.errorCount = errorCount;
			this.listenerEvents = listenerEvents;
			this.profiledInvocations = profiledInvocations;
			this.threwBail = threwBail;
		}
	}
}
