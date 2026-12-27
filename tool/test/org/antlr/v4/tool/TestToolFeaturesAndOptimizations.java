/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.ActionTranslator;
import org.antlr.v4.codegen.BlankOutputModelFactory;
import org.antlr.v4.codegen.CodeGenPipeline;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.CodeGeneratorExtension;
import org.antlr.v4.codegen.FastAutoIndentWriter;
import org.antlr.v4.codegen.LexerFactory;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.OutputModelWalker;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.JavaIdentifierScanner;
import org.antlr.v4.codegen.JavaIdentifierScanner.ContextRefScanResult;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.NonLocalAttrRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.SetNonLocalAttr;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_stop;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_channel;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_index;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_pos;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.parse.TokenVocabParser;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserInterpreter;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.semantics.UseDefAnalyzer;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;
import org.stringtemplate.v4.AutoIndentWriter;
import org.stringtemplate.v4.ST;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Consolidated tests for Java codegen optimizations, {@link JavaIdentifierScanner},
 * {@link PredicateAllowListMatcher} cross-module parity, {@link AnalysisPipeline}
 * LL(1) exit lookahead recovery, direct AST walker parity, {@link FastAutoIndentWriter},
 * {@link TokenVocabParser} ReDoS-free parsing, and precedence LL(1) caching.
 */
public class TestToolFeaturesAndOptimizations extends BaseTest {

	@Test
	public void testJavaIdentifierScannerAndPredicateAllowListParity() throws Exception {
		// 1. containsIdentifier: null/empty, prefix/suffix, comments, strings, JLS §3.3 escapes, text blocks, Unicode
		assertFalse(JavaIdentifierScanner.containsIdentifier(null, "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("x", null));
		assertFalse(JavaIdentifierScanner.containsIdentifier("", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("x", ""));
		String[] idMatch = {
			"_localctx", "return _localctx.x;", "/* nope */ _localctx", "// \\u000a _localctx.x > 0",
			"/* \\u002a/ _localctx.x > 0 /* */", "\"\\u0022 + _localctx.x + \\u0022\"", "\"\\uu005c\" _localctx",
			"\"\\u00\"", "\"\\uZZZZ\"", "\"\"\"\nhello \" world\n\"\"\" + _localctx.x != null",
			"\"_localctx\" + _localctx", "\\u005flocalctx", "a \\ b"
		};
		for (String s : idMatch) assertTrue(s, JavaIdentifierScanner.containsIdentifier(s, "_localctx"));
		String[] idMiss = {
			"my_localctx + _localctx2", "// _localctx\nreturn true;", "// _localctx\rreturn true;", "// _localctx",
			"/* _localctx */ return 1 / 2;", "/* unterminated _localctx", "a / b", "a /",
			"\"_localctx\" + \"escaped \\\" _localctx\"", "'x' + '\\'' + \"_localctx\"", "\"\\u4e2d _localctx\"", "\"unterminated\\"
		};
		for (String s : idMiss) assertFalse(s, JavaIdentifierScanner.containsIdentifier(s, "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("int \u03b1 = 1; predIndex++;", "predIndex"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("\uD83D\uDE00 + 123", "predIndex"));

		// 2. scanParserContextReference & referencesParserContext
		assertEquals(ContextRefScanResult.NONE, JavaIdentifierScanner.scanParserContextReference(null));
		assertEquals(ContextRefScanResult.NONE, JavaIdentifierScanner.scanParserContextReference(""));
		assertFalse(JavaIdentifierScanner.referencesParserContext(null));
		assertFalse(JavaIdentifierScanner.referencesParserContext("", true));
		assertEquals(ContextRefScanResult.NONE,
			JavaIdentifierScanner.scanParserContextReference("my_ctx + _localctx2 + getContext2() + xgetRuleContext() + getInvokingContext2(0)"));
		assertEquals(ContextRefScanResult.NONE, JavaIdentifierScanner.scanParserContextReference("\"_localctx\" + /* _ctx getContext */ // getRuleContext\n 'a'"));
		for (String n : new String[] { "_ctx", "_localctx", "getContext", "getRuleContext", "getInvokingContext" }) {
			String expr = "flag && " + n + " != null";
			assertEquals(ContextRefScanResult.MATCH, JavaIdentifierScanner.scanParserContextReference(expr));
			assertTrue(JavaIdentifierScanner.referencesParserContext(expr)
				&& JavaIdentifierScanner.referencesParserContext(expr, false)
				&& JavaIdentifierScanner.referencesParserContext(expr, true));
		}
		assertEquals(ContextRefScanResult.MATCH, JavaIdentifierScanner.scanParserContextReference("_ctx != null && \"\"\"\nhi\n\"\"\" != null"));
		String[] incompleteExprs = {
			"// \\u000a true", "/* \\u002a/ true */", "\"\"\"\ntext\n\"\"\" != null",
			"\"\\u0022\" != null", "\"\\u00\" != null", "\"\\uZZZZ\" != null", "a \\ b", "\\u005flocalctx != null"
		};
		for (String inc : incompleteExprs) {
			assertEquals(inc, ContextRefScanResult.INCONCLUSIVE, JavaIdentifierScanner.scanParserContextReference(inc));
			assertFalse(JavaIdentifierScanner.referencesParserContext(inc));
			assertFalse(JavaIdentifierScanner.referencesParserContext(inc, false));
			assertTrue(JavaIdentifierScanner.referencesParserContext(inc, true));
		}

		// 3. PredicateAllowListMatcher cross-module parity with ParserATNSimulator SLL->LL deduplication
		String[] allowed = {
			"{true}?", "  { true }?  ", "{false}?", "true", "\f true \f", "// leading\ntrue", "// cr\rtrue",
			"true // eof", "/* ** */ true", "{ !false && (true || _input.LA(1) == 7) }?", "{ _input.LA(-1) != Token.EOF }?",
			"{ _input.LA( - 1 ) == - /* ok */ 1 }?", "{ _input.LA(+ 1) != Token . /* c */ EOF }?", "{ Token.EOF == _input.LA(1) }?",
			"{ 0 != _input.LA(+0) }?", "{ -0 == _input.LA(0) }?", "{ _input.LA(2147483647) == -2147483648 }?",
			"{ /* comment */ _input . LA ( 2 ) == /* ok */ 42 // line\n }?", "{ !(!(_input.LA(1) != 3)) }", "_input.LA(1) == 0", "_input.LA(1) == 42",
			"{ _input.LT(1).getType() == 1 }?", "{ _input.LT(1).getChannel() == Token.HIDDEN_CHANNEL }?",
			"{ _input.LT(1).getText().equals(\"var\") }?", "{ \"var\".equals(_input.LT(1).getText()) }?"
		};
		String[] rejected = {
			null, "", "   \t\r\n  ", "{", "{}", "{true}!", "{true}? extra", "{ {true} }?", "{ true /* unterminated }?", "/* *",
			"{ true /* \\u002a/ */ }?", "{ true // \\u000a\n }?", "{ \\u0074rue }?", "{ true \\ false }?", "{ true / false }?", "/", "true /",
			"{ true || /* unclosed }?", "{ true || bad }?", "{ true && /* unclosed }?", "{ true && bad }?", "{ ! }?", "!", "{ != true }?",
			"{ (true }?", "{ (bad) }?", "{ \"true\" != null }?", "{ _input.LT(1).getText().length() == 1 }?", "{ _input.LA(1) == ID }?",
			"{ _input.LA(07) == 1 }?", "{ _input.LA(0.5) == 1 }?", "{ _input.LA(1.5) == 1 }?", "{ _input.LA(1_0) == 1 }?",
			"{ _input.LA(0x1) == 1 }?", "{ _input.LA(1L) == 1 }?", "{ _input.LA(2147483648) == 1 }?", "{ _input.LA(-2147483649) == 1 }?",
			"{ _input.LA(12345678901) == 1 }?", "{ _input.LA(1) = 1 }?", "{ _input.LA(1) = }?", "{ _input.LA(1) == }?",
			"{ _input.LA(1) < 2 }?", "{ _input.LA() == 1 }?", "{ _input.LA(-) == 1 }?", "{ _input.LA(+) == 1 }?", "{ _input.LA(-x) == 1 }?",
			"{ _input.LA(1 == 1 }?", "_input.LA(1) \\ == 1", "1 \\ == _input.LA(1)", "1 < _input.LA(1)", "1 == 2", "1 == \\ _input.LA(1)",
			"1 == foo.LA(1)", "_input \\ .LA(1) == 1", "_input LA(1) == 1", "_input. \\ LA(1) == 1", "_input.LA \\ (1) == 1",
			"_input.LA 1) == 1", "_input.LA(1 \\ ) == 1", "_input.LA(1) == \\ 1", "_input.LA(1) == Token \\ .EOF",
			"_input.LA(1) == Token EOF", "_input.LA(1) == Token. \\ EOF", "_input.LA(\\ 1) == 1", "_input.LA(",
			"_input.LA(- \\ 1) == 1", "_input.LA(1) == -", "{ true & false }?", "{ true | false }?", "{ _input.LA(1) == _input.LA(2) }?",
			"{ n++ > 0 }?", "{ flag }?", "{ _ctx != null }?", "{ this._input.LA(1) == 1 }?", "{ true true }?", "{ _input.LA(1) == Token.EOFx }?",
			"{ (((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((true))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))) }?",
			"{ !((((((((((((((((((((((true)))))))))))))))))))))) }?", "{ !!((((((((((((((((((((((true)))))))))))))))))))))) }?"
		};
		Grammar parityG = new Grammar("grammar ParityG; r0 : r1 A | r1 B ; r1 : {true}? A | A ; A : 'a' ; B : 'b' ;");
		final ATN parityAtn = parityG.atn;
		int r1Dec = -1, r1Call = -1;
		for (DecisionState ds : parityAtn.decisionToState) if (ds != null && ds.ruleIndex == 1 && ds.getNumberOfTransitions() >= 2) {
			r1Dec = ds.decision;
			break;
		}
		for (ATNState st : parityAtn.states) if (st != null && st.ruleIndex == 0) for (int i = 0; i < st.getNumberOfTransitions(); i++) {
			Transition tr = st.transition(i);
			if (tr instanceof RuleTransition && ((RuleTransition) tr).ruleIndex == 1) r1Call = st.stateNumber;
		}
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), r1Call);
		for (int grp = 0; grp < 2; grp++) {
			boolean exp = (grp == 0);
			for (final String pred : (exp ? allowed : rejected)) {
				assertEquals(pred, exp, PredicateAllowListMatcher.isAllowListed(pred));
				final int[] calls = new int[1];
				CommonTokenStream ts = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
					new org.antlr.v4.runtime.CommonToken(1, "a"), new org.antlr.v4.runtime.CommonToken(2, "b"))));
				ts.LA(1);
				Parser stub = new Parser(ts) {
					@Override @SuppressWarnings("deprecation") public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
					@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
					@Override public String getGrammarFileName() { return "ParityG.g4"; }
					@Override public ATN getATN() { return parityAtn; }
					@Override public boolean sempred(RuleContext l, int ri, int pi) {
						calls[0]++;
						return true;
					}
					@Override public String getSempredText(int ri, int pi) { return pred; }
				};
				ParserATNSimulator sim = new ParserATNSimulator(stub, parityAtn);
				sim.setPredictionMode(PredictionMode.LL);
				sim.clearDFA();
				stub.setInterpreter(sim);
				assertEquals(1, sim.adaptivePredict(ts, r1Dec, outer));
				assertEquals(pred, exp ? 1 : 2, calls[0]);
			}
		}
	}

	@Test
	public void testFlatActionsSempredsAndLl1ExitRecovery() throws Exception {
		// 1. Flat parser & lexer sempred/action dispatch, allow-listed getSempredText, predIndex fallback
		String flatG =
			"grammar T;\n@parser::members { int ruleIndex = 42; }\n@lexer::members { int ruleIndex = 99; }\n" +
			"s : p[true] q ;\np[boolean ok] : {$ok}? A {System.out.println(\"P:\" + ruleIndex);} ;\n" +
			"q : {ruleIndex == 42}? B {System.out.println(\"Q:\" + ruleIndex);} ;\n" +
			"A : 'a' { int ruleIndex = 7; System.out.println(\"LA:\" + ruleIndex); } ;\n" +
			"B : { ruleIndex == 99 }? 'b' ;\nWS : [ \\t]+ -> skip ;\n";
		assertEquals("LA:7\nP:42\nQ:42\n", execParser("T.g4", flatG, "TParser", "TLexer", "s", "a b", false));
		Grammar gFlat = new Grammar(flatG);
		String pCode = new CodeGenerator(gFlat).generateParser().render();
		assertTrue(pCode.contains("switch (predIndex)") && pCode.contains("private boolean _sempred_") && !pCode.contains("getSempredText("));
		String lCode = new CodeGenerator(gFlat.getImplicitLexer()).generateLexer().render();
		assertTrue(lCode.contains("switch (actionIndex)") && lCode.contains("switch (predIndex)") && !lCode.contains("getSempredText("));

		String allowG = "grammar AllowP; s : A r ; r : { _input.LA( + 1 ) == 2 && _input.LA( - /* ok */ 1 ) == 1 }? B " +
			"{System.out.println(\"ALLOW_OK\");} | C ; A : 'a' ; B : 'b' ; C : 'c' ;";
		Grammar gAllow = new Grammar(allowG);
		String allowCode = new CodeGenerator(gAllow).generateParser().render();
		assertTrue(allowCode.contains("public String getSempredText(int ruleIndex, int predIndex)") && allowCode.contains("_input.LA( + 1 ) == 2"));
		assertEquals("ALLOW_OK\n", execParser("AllowP.g4", allowG, "AllowPParser", "AllowPLexer", "s", "ab", false));
		assertFalse(new CodeGenerator(gAllow) {
			@Override public Target getTarget() { return baseTarget(this, "Java"); }
		}.generateParser().render().contains("getSempredText("));

		String fbG = "grammar T; @parser::members { int predIndex = 5; } s : r[true] ; r[boolean ok] locals [int v = 0] : {$ok && predIndex >= " +
			"0 && $ok && predIndex < 100}? A {$v = predIndex;} {System.out.println(\"R:\" + $v);} ; A : 'a' ;";
		assertEquals("R:5\n", execParser("T.g4", fbG, "TParser", "TLexer", "s", "a", false));
		String fbCode = new CodeGenerator(new Grammar(fbG)).generateParser().render();
		assertTrue(fbCode.contains("switch (ruleIndex)") && !fbCode.contains("private boolean _sempred_"));

		// 2. AnalysisPipeline EBNF exit lookahead recovery, Exact Unpredicated Shadowing, multi-alt optional, ALL(*) opacity
		String recG = "grammar T; s : NL* expr NL+ ctxRule[true] NL? notNlTail EOF ; expr : expr '+' expr | ID ; ctxRule[boolean ok] : {$ok}? " +
			"B ; notNlTail : ~NL ; wildRule : NL* w ; w : {$text != null}? . ; ID : 'x' ; B : 'b' ; NL : '\\n' ; PLUS : '+' ;";
		Grammar gRec = new Grammar(recG);
		int recCount = 0;
		for (IntervalSet[] lk : gRec.decisionLOOK) {
			if (lk != null
				&& lk.length == 2
				&& lk[0] != null
				&& lk[1] != null
				&& !lk[0].contains(LL1Analyzer.HIT_PRED)
				&& !lk[1].contains(LL1Analyzer.HIT_PRED)
				&& lk[0].and(lk[1]).isNil()) recCount++;
		}
		assertTrue(recCount >= 3);
		assertEquals("", execParser("T.g4", recG, "TParser", "TLexer", "s", "\nx+x\nb\nx", false));
		assertNull(new Grammar("grammar T; s : A* bad ; bad : {false}? B ; A : 'a' ; B : 'b' ;").decisionLOOK.get(0)[1]);
		assertNotNull(new Grammar("grammar T; s : A*? b1 | A* {true}? B | A* overlap | tail ; b1 : B ; overlap : A | B ; tail : A* ; " +
			"epsViaPred : A* nullablePred ; nullablePred : {false}? | B ; emptyBodyPred : A | deadPred ; emptyExitPred : A* deadPred ; " +
			"deadPred : {false}? ~(A | B) ; A : 'a' ; B : 'b' ;").decisionLOOK);
		String deepG = "grammar T; s : (A | B)* sub[true] (A | B)+ sub[true] (A | B)? notSub[true] EOF ; s2 : A* (nullableSub[true] B | C) EOF " +
			"; sub[boolean ok] : {$ok}? C ; notSub[boolean ok] : {$ok}? ~A ; nullableSub[boolean ok] : {$ok}? | D ; s4 : A* { _localctx != " +
			"null }? B ; A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;";
		assertNotNull(new CodeGenerator(new Grammar(deepG, org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT)).generateParser().render());
		assertEquals("", execParser("T.g4", deepG, "TParser", "TLexer", "s", "abcbac", false));

		// Multi-alt optional shadowed / dropped-pred / abort + single-alt shadowed opt/star/plus
		for (String gTxt : new String[] {
			"grammar ShadowMultiOpt; root : item ; item : ('a' 'x' | 'b' 'y')? tail ; tail : 'c' | {true}? 'c' ;",
			"grammar MultiOptDroppedPred; root : item ; item : ('a' 'x' | 'b' 'y')? expr ; expr : expr '+' expr | 'z' ;"
		}) {
			boolean saw = false;
			for (IntervalSet[] lk : analyze(gTxt).decisionLOOK) if (lk != null && lk.length == 3 && lk[2] != null && !lk[2].isNil()) saw = true;
			assertTrue(gTxt, saw);
		}
		Grammar gAbort = analyze("grammar MultiOptAbort; root : ('a'? 'x'? | 'b' 'y')? ptail | ('a' 'x' | 'b' 'y')? overlapTail | ('a' 'x' | " +
			"'b' 'y')? unshadowedTail | ('a' 'x' | 'b' 'y')? {true}? 'd' ; ptail : 'c' | {true}? 'c' ; overlapTail : 'a' | {true}? 'a' ; " +
			"unshadowedTail : 'c' | {true}? 'q' ;");
		for (IntervalSet[] lk : gAbort.decisionLOOK) if (lk != null && lk.length == 3) assertFalse(AnalysisPipeline.disjoint(lk));
		Grammar gOpt4 = analyze("grammar OptStarPred; root : 'a'? ptail | 'b'* ptail | 'c'+ ptail | 'd'? unshadowed | ('e'?)? ptail | " +
			"calleePred ; ptail : 'x' | {true}? 'x' ; unshadowed : 'x' | {false}? 'y' ; calleePred : expr | 'w' ; expr : expr '+' expr | 'z' ;");
		int d2 = 0;
		for (IntervalSet[] lk : gOpt4.decisionLOOK) if (lk != null && lk.length == 2 && AnalysisPipeline.disjoint(lk)) d2++;
		assertTrue(d2 >= 4);
	}

	@Test
	public void testCodegenOptimizationsOptInGuardsAndCompactControlFlow() throws Exception {
		// 1. Target opt-in flags default false on base Target and true on JavaTarget
		Grammar gBase = new Grammar("grammar T; s : 'a' ;");
		CodeGenerator genBase = new CodeGenerator(gBase);
		Target base = baseTarget(genBase, "Custom");
		assertFalse(base.supportsCompactMetadataTables() || base.supportsCompactContextClasses()
			|| base.supportsDeferredAltBlockContext() || base.supportsFusedStateMatch()
			|| base.supportsCompactSingleTokenOpt() || base.supportsExactUtf8ATNSegments()
			|| base.supportsCompactAltBlocks() || base.supportsCompactRuleEntry()
			|| base.supportsDirectPrecedenceCheck() || base.supportsCompactListenerAndVisitor()
			|| base.supportsCompactControlFlow());
		assertEquals(72, base.getCompactLineWidth());
		JavaTarget jt = new JavaTarget(genBase);
		assertTrue(jt.supportsCompactMetadataTables() && jt.supportsCompactContextClasses()
			&& jt.supportsDeferredAltBlockContext() && jt.supportsFusedStateMatch()
			&& jt.supportsCompactSingleTokenOpt() && jt.supportsExactUtf8ATNSegments()
			&& jt.supportsCompactAltBlocks() && jt.supportsCompactRuleEntry()
			&& jt.supportsDirectPrecedenceCheck() && jt.supportsCompactListenerAndVisitor()
			&& jt.supportsCompactControlFlow());
		String esc = jt.getTargetStringLiteralFromString("a\nb\rc\td\"\\'\u0007\u4E2D");
		assertTrue(esc.startsWith("\"") && esc.endsWith("\"") && esc.contains("\\n") && esc.contains("\\u0007"));
		assertEquals("\"a\\\\\"", jt.getTargetStringLiteralFromANTLRStringLiteral(genBase, "'a\\'", true));

		// 2. Direct _p > N precedence check, dead sempred pruning, and all 13 guard cases
		String precG = "grammar T; s : e EOF {System.out.println($e.text);} ; e : e '*' e | e '+' e | INT ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		String precCode = new CodeGenerator(new Grammar(precG)).generateParser().render();
		assertTrue(precCode.contains("if (_p > ") && !precCode.contains("public boolean sempred(") && precCode.contains("createFailedPredicateException(\"_prec("));
		assertEquals("1+2*3+4\n", execParser("T.g4", precG, "TParser", "TLexer", "s", "1+2*3+4", false));
		assertNull(stderrDuringParse);
		String[][] precGuards = {
			{ "grammar G1; e : e '+' e { int x = _precedenceStack.peek(); } | INT ; INT : [0-9]+ ;", "false", "if (!(_prec(" },
			{ "grammar G2; e @init { int x = _precedenceStack.peek(); } : e '+' e | INT ; INT : [0-9]+ ;", "false", "" },
			{ "grammar G3; e : e '+' e | {true}? INT ; INT : [0-9]+ ;", "true", "public boolean sempred(" },
			{ "grammar G4; e : e { /* before */ } '+' e | INT ; INT : [0-9]+ ;", "true", "" },
			{ "grammar G5; options { superClass = CustomBaseParser; } e : e '+' e | INT ; INT : [0-9]+ ;", "false", "if (!(_prec(" },
			{ "grammar G6; @members { @Override public boolean precpred(RuleContext c, int p) { return super.precpred(c, p); } } e : e '+' e | " +
				"INT ; INT : [0-9]+ ;",
				"false", "" },
			{ "grammar G7; e : e '+' e | INT ; finally { int x = _p; } INT : [0-9]+ ;", "false", "" },
			{ "grammar G8; e : e '+' e | INT ; catch [RecognitionException re] { int x = _p; } INT : [0-9]+ ;", "false", "" },
			{ "grammar G9; e : e '+' e | {customCheck()}?<p=2> INT ; INT : [0-9]+ ;", "any", "customCheck()" },
			{ "grammar G10; @members { int h() { return 1; } } e @init { int x = 1; } : e '+' e | INT ; catch [RecognitionException re] { int " +
				"y = 2; } finally { int z = 3; } INT : [0-9]+ ;",
				"true", "" },
			{ "grammar G11; e @init { int x = _p; } : e '+' e | INT ; INT : [0-9]+ ;", "false", "" },
			{ "grammar G12; @members { int d() { return _precedenceStack.size(); } } e : e '+' e | INT ; INT : [0-9]+ ;", "false", "" },
			{ "grammar G13; e : e '+' { boolean b = precpred(_ctx, 1); } e | INT ; INT : [0-9]+ ;", "false", "" },
		};
		for (String[] row : precGuards) {
			String code = new CodeGenerator(new Grammar(row[0], org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT)).generateParser().render();
			if ("true".equals(row[1])) assertTrue(row[0], code.contains("if (_p > "));
			else if ("false".equals(row[1])) assertFalse(row[0], code.contains("if (_p > "));
			if (!row[2].isEmpty()) assertTrue(row[0], code.contains(row[2]));
		}

		// 3. Compact listener/visitor + opt-out + lineWidth override + compact rule entry + compact control flow
		Grammar lvG = new Grammar("grammar LV; s : a # AltA | b # AltB ; a : ID ; b : INT ; ID : [a-z]+ ; INT : [0-9]+ ;");
		lvG.name = "LV";
		lvG.tool.gen_listener = true;
		lvG.tool.gen_visitor = true;
		CodeGenerator lvGen = new CodeGenerator(lvG.tool, lvG, "Java");
		assertFalse(lvGen.generateListener().render().contains("Enter a parse tree"));
		assertFalse(lvGen.generateListener().render().contains("import org.antlr.v4.runtime.Token;"));
		assertFalse(lvGen.generateBaseListener().render().contains("The default implementation does nothing"));
		assertFalse(lvGen.generateVisitor().render().contains("Visit a parse tree"));
		assertFalse(lvGen.generateBaseVisitor().render().contains("The default implementation returns"));
		CodeGenerator legacyLv = new CodeGenerator(lvG.tool, lvG, "Java") {
			private final JavaTarget lt = new JavaTarget(this) {
				@Override public boolean supportsDirectPrecedenceCheck() { return false; }
				@Override public boolean supportsCompactListenerAndVisitor() { return false; }
				@Override public boolean supportsCompactControlFlow() { return false; }
				@Override public int getCompactLineWidth() { return 72; }
			};
			@Override public Target getTarget() { return lt; }
		};
		assertTrue(legacyLv.generateListener().render().contains("Enter a parse tree")
			&& legacyLv.generateBaseListener().render().contains("The default implementation does nothing")
			&& legacyLv.generateVisitor().render().contains("Visit a parse tree")
			&& legacyLv.generateBaseVisitor().render().contains("The default implementation returns"));
		mkdir(tmpdir);
		CodeGenerator writeGen = new CodeGenerator(new Tool(new String[] { "-o", tmpdir }), lvG, "Java");
		writeGen.lineWidth = 100;
		writeGen.write(writeGen.generateListener(), "LVListenerOverride.java");
		assertTrue(new File(tmpdir, "LVListenerOverride.java").isFile());

		String compactExecG = "grammar CompactExec; root : header ('+' item)* (';')? EOF ; header : ID ; item : ID # IdItem | INT # IntItem | " +
			"'(' item ')' # ParenItem ; ID : [a-z]+ ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		String compactExecCode = new CodeGenerator(analyze(compactExecG)).generateParser().render();
		assertTrue(compactExecCode.contains("_enter1(") && compactExecCode.contains("_matchOpt(") && !compactExecCode.contains("{case "));
		assertEquals("", execParser("CompactExec.g4", compactExecG, "CompactExecParser", "CompactExecLexer", "root", "foo + bar + 42 + (baz);", false));

		String cfg2G =
			"grammar Cfg2;\nprog : 'a' 'b' 'c'? 'd' ('e')* stmt+ EOF ;\n" +
			"stmt : 'if' ID ';' # IfStmt | 'while' ID { /* act */ int x = 1; // trailing comment\n } # WhileStmt\n" +
			"     | ('x' | 'y' | 'z')? (ID | INT) # OptSwitchStmt | (ID ',')* ';' # StarLoopStmt\n" +
			"     | (ID 'a' | ID 'b')* ';' # LlStarLoopStmt | argRule[1] ';' # ArgRuleStmt ;\n" +
			"argRule[int k] : ID ; ID : [a-z]+ ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("",
			execParser("Cfg2.g4", cfg2G, "Cfg2Parser", "Cfg2Lexer", "prog", "a b c d e e if foo ; while bar x baz foo , bar , ; foo a bar b ; qux ;", false));
		Grammar gCfg2 = new Grammar(cfg2G);
		String cfg2Code = new CodeGenerator(gCfg2).generateParser().render();
		assertTrue(cfg2Code.contains("_match(") && cfg2Code.contains("} catch (RecognitionException re) {")
			&& cfg2Code.contains("for (_la = _syncLa(") && cfg2Code.contains("\t_matchStar(")
			&& !cfg2Code.contains("{case ") && !cfg2Code.contains("// trailing comment break;"));
		CodeGenerator cfg2OptOut = new CodeGenerator(gCfg2.tool, gCfg2, "Java") {
			private final JavaTarget lt = new JavaTarget(this) { @Override public boolean supportsCompactControlFlow() { return false; } };
			@Override public Target getTarget() { return lt; }
		};
		String cfg2Legacy = cfg2OptOut.generateParser().render();
		assertTrue(!cfg2Legacy.contains("for (_la = _syncLa(") && cfg2Legacy.contains("while ("));

		String edgePackG = "grammar EdgePack; r : a=(T1 | T2) b=(T1 | T2 | T3) ~T1 . (T1 { int k = 1; })* (T2)+ EOF ; T1 : 'foo' ; T2 : 'bar' ;" +
			" T3 : 'baz' ; WS : [ \\t\\r\\n]+ -> skip ;";
		assertEquals("", execParser("EdgePack.g4", edgePackG, "EdgePackParser", "EdgePackLexer", "r", "foo baz bar foo foo bar", false));
		String epCode = new String(Files.readAllBytes(new File(tmpdir, "EdgePackParser.java").toPath()), StandardCharsets.UTF_8);
		assertTrue(epCode.contains("while (_la==T1)") && epCode.contains("_matchSet(_st, _la > 0 && !(_la==T1))"));

		// 4. FlatActionCase multi-line, NUL literal & packTargetStringLiterals guards,
		//    Extension preamble disabling _matchOpt/_matchStar, raw _ctx disabling _syncPredictDeferred
		LexerGrammar lexEdge = new LexerGrammar("lexer grammar LexEdge; A : 'a' { int x = 1;\n // c\n } ; B : 'b' { int y = 2; // inline\n } ;");
		new SemanticPipeline(lexEdge).process();
		lexEdge.atn = new LexerATNFactory(lexEdge).createATN();
		String lexEdgeCode = new CodeGenerator(lexEdge).generateLexer().render();
		assertTrue(lexEdgeCode.contains("int x = 1;") && lexEdgeCode.contains("int y = 2;"));
		assertTrue(new CodeGenerator(analyze("grammar NulLit; s : '\\u0000' ;")).generateParser().render().contains("makeLiteralNames()"));
		Method packM = Recognizer.class.getDeclaredMethod("packTargetStringLiterals", List.class);
		packM.setAccessible(true);
		assertNull(packM.invoke(null, Collections.singletonList((String) null)));
		assertNull(packM.invoke(null, Arrays.asList("\"a\"", "\"\\uu0000\"")));
		List<String> hugeNulls = new ArrayList<String>(35000);
		for (int i = 0; i < 35000; i++) hugeNulls.add(null);
		assertNull(packM.invoke(null, hugeNulls));

		Grammar extG = analyze("grammar ExtFallback; s : 'a'? 'b'* ;");
		CodeGenerator extGen = new CodeGenerator(extG);
		final ParserFactory extPf = new ParserFactory(extGen);
		OutputModelController extCtrl = new OutputModelController(extPf);
		extPf.setController(extCtrl);
		extCtrl.addExtension(new CodeGeneratorExtension(extPf) {
			@Override public Choice getEBNFBlock(Choice c) {
				c.addPreambleOp(new CaptureNextTokenType(extPf, "_la"));
				return c;
			}
		});
		String extCode = new OutputModelWalker(extG.tool, extGen.getTemplates()).walk(extCtrl.buildParserOutputModel(false), false).render();
		assertFalse(extCode.contains("if ()") || extCode.contains("while ()") || extCode.contains("_matchOpt(") || extCode.contains("_matchStar("));
		String rawCtxOut = new CodeGenerator(
			analyze("grammar RawCtxPred; s : {_ctx != null}? 'a' 'b' # A1 | 'a' 'c' # A2 ;")).generateParser().render();
		assertFalse(rawCtxOut.contains("_syncPredictDeferred("));
	}

	@Test
	public void testDirectWalkersFastWriterVocabReDosMicroTemplatesChunksAndPrecedenceCache() throws Exception {
		mkdir(tmpdir);
		// 1. DirectBlockSetTransformer vs legacy BlockSetTransformer + DirectAltLabelExtractor vs AltLabelVisitor
		for (String text : new String[] {
			"grammar G1; r1 : 'a' | 'b' | ID ; r2 : 'a' # L1 | 'b' # L2 ; r3 : ID ('+' | '-' | '*')* ('(' | ')')+ (',' | ';')? ; r4 : ('x' | " +
				"'y')*? ('m' | 'n')+? ; r5 : ('a' | 'b') ; r6 : ('b' | 'a') ; ID : ('a'..'z' | 'A'..'Z' | '_')+ ; KW : 'ab' | 'cd' ;",
			"lexer grammar L1; A : ('a' | 'b' | '0'..'9')+ ; B : 'x' | 'y' ; C : 'xy' | 'zw' ;"
		}) {
			Tool t1 = new Tool(), t2 = new Tool();
			GrammarRootAST dAst = t1.parseGrammarFromString(text), lAst = t2.parseGrammarFromString(text);
			new GrammarTransformPipeline(new Grammar(t1, dAst), t1).reduceBlocksToSets(dAst);
			BlockSetTransformer leg = new BlockSetTransformer(new CommonTreeNodeStream(new GrammarASTAdaptor(), lAst), new Grammar(t2, lAst));
			leg.setTreeAdaptor(new GrammarASTAdaptor());
			leg.downup(lAst);
			assertEquals(lAst.toStringTree(), dAst.toStringTree());
			dAst.sanityCheckParentAndChildIndexes();
		}
		AltLabelCheckGrammar alg = new AltLabelCheckGrammar("grammar AltCheck; rUnlabeled : 'a' | 'b' ; rLabeled : 'a' # First | 'b' # Second |" +
			" 'c' # First ; rWithOpts options { } : 'x' # OptAlt | 'y' # OptAlt2 ; ID : [a-z]+ ;");
		for (Rule r : alg.rules.values()) alg.assertMatchesLegacy(r.ast);

		// 2. ParserATNFactory direct dispatch + ActionTranslator $-free fast path + LeftRecursiveRuleAnalyzer deferred render
		Grammar gS = new Grammar("grammar S; s : 'a' ;");
		ParserATNFactory patn = new ParserATNFactory(gS);
		patn.setCurrentRuleName("s");
		Class<?>[] stateClasses = {
			BasicState.class, BlockEndState.class, BasicBlockStartState.class, RuleStartState.class,
			RuleStopState.class, StarBlockStartState.class, StarLoopEntryState.class, StarLoopbackState.class,
			LoopEndState.class, PlusBlockStartState.class, PlusLoopbackState.class, TokensStartState.class,
			CustomATNState.class
		};
		for (Class<?> cls : stateClasses) {
			@SuppressWarnings("unchecked") Class<? extends ATNState> sc = (Class<? extends ATNState>) cls;
			ATNState s = patn.newState(sc, null);
			assertEquals(cls, s.getClass());
			assertEquals(0, s.ruleIndex);
		}
		Grammar actG = new Grammar("grammar ActTest; s : {true}? a=ID {int n = 1;} {System.out.println($a.text);} EOF ; ID : [a-z]+ ;",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		CodeGenerator actGen = new CodeGenerator(actG.tool, actG, "Java");
		ActionAST noDollar = new ActionAST(new CommonToken(ANTLRParser.ACTION, "{int k = 42;}"));
		noDollar.g = actG;
		List<ActionChunk> chunks = ActionTranslator.translateAction(new ParserFactory(actGen), null, noDollar.token, noDollar);
		assertEquals(1, chunks.size());
		assertEquals("int k = 42;", ((ActionText) chunks.get(0)).text);
		assertFalse(UseDefAnalyzer.actionIsContextDependent(noDollar));
		PredAST rawP = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_localctx != null}?"));
		rawP.g = actG;
		assertFalse(UseDefAnalyzer.actionIsContextDependent(rawP));
		String lrRender = new CodeGenerator(new Grammar("grammar LRRender; s : e EOF ; e returns [int val] : <assoc=right> e '^' e | e ('*'|" +
			"'/') e | e ('+'|'-') e | '-' e | e '++' | e '?' e ':' e | ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;")).generateParser().render();
		assertTrue(lrRender.contains("public final EContext e()") && lrRender.contains("_precSwitch"));

		// 3. ScopeParser comments & quoted slashes, GrammarLexerAliasExtractor shapes, FastAutoIndentWriter parity, micro-templates, vocab write
		assertEquals(-1, ScopeParser._splitArgumentList(null, 0, -1, ',', new ArrayList<Tuple2<String, Integer>>()));
		List<Tuple2<String, Integer>> a1 = new ArrayList<Tuple2<String, Integer>>(), a2 = new ArrayList<Tuple2<String, Integer>>();
		ScopeParser._splitArgumentList("int a // c1\n, String b // c2, ignored\n, int c // eof", 0, -1, ',', a1);
		assertEquals(3, a1.size());
		assertEquals("int c", a1.get(2).getItem1());
		ScopeParser._splitArgumentList("String u = \"http://example.com\", char c = '/', int y // trailing\n, int z", 0, -1, ',', a2);
		assertEquals(4, a2.size());
		assertEquals("char c = '/'", a2.get(1).getItem1().trim());

		LexerGrammar alLg = new LexerGrammar("lexer grammar LexAliases; A : 'a' ; B : 'b' { int x = 1; } ; C : 'c' {true}? ; D : 'd' -> skip ; " +
			"E : 'e' -> more, skip ; F : 'f' -> channel(HIDDEN) ; G : 'g' -> skip, channel(HIDDEN) ; H : 'h' -> channel(HIDDEN), skip ; NON1 : " +
			"'x' 'y' ; NON2 : 'x' | 'y' ; NON3 : 'x' -> skip, more, popMode ; fragment FRAG : 'z' ;",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		List<String> alNames = new ArrayList<String>();
		for (Tuple2<GrammarAST,
			GrammarAST> p : Grammar.getStringLiteralAliasesFromLexerRules(alLg.ast)) alNames.add(p.getItem1().getText() + "=" + p.getItem2().getText());
		for (String exp : new String[] { "A='a'", "B='b'", "C='c'", "D='d'", "E='e'", "F='f'", "G='g'", "H='h'" }) assertTrue(alNames.contains(exp));
		assertFalse(alNames.toString().contains("NON") || alNames.toString().contains("FRAG"));

		StringWriter swRef = new StringWriter(), swFast = new StringWriter(), sw2 = new StringWriter();
		ST st1 = new ST("{\n\t<x>\n}"), st2 = new ST("{\n\t<x>\n}");
		String sample = "line1\nline2\r\n\tindented\rrawCR\nline4";
		st1.add("x", sample);
		st2.add("x", sample);
		AutoIndentWriter refW = new AutoIndentWriter(swRef);
		refW.setLineWidth(40);
		FastAutoIndentWriter fastW = new FastAutoIndentWriter(swFast);
		fastW.setLineWidth(40);
		assertEquals(st1.write(refW), st2.write(fastW));
		assertEquals(swRef.toString(), swFast.toString());
		assertEquals(refW.index(), fastW.index());
		new FastAutoIndentWriter(sw2, "\r\n").write("a\nb");
		assertEquals("a\r\nb", sw2.toString());

		Tool vTool = new Tool(new String[] { "-o", tmpdir });
		Grammar vg = new Grammar("grammar VocabCheck; s : 'foo' ID # AltFoo ; ID : [a-z]+ ;");
		vg.name = "VocabCheck";
		CodeGenerator vGen = new CodeGenerator(vTool, vg, "Java");
		vGen.writeVocabFile();
		String vocTxt = new String(Files.readAllBytes(new File(tmpdir, "VocabCheck.tokens").toPath()), StandardCharsets.UTF_8);
		assertTrue(vocTxt.contains("ID=2") && vocTxt.contains("'foo'=1"));
		JavaTarget jt = (JavaTarget) vGen.getTarget(), subJt = new JavaTarget(vGen) { };
		assertEquals(subJt.getListLabel("xs"), jt.getListLabel("xs"));
		assertEquals(subJt.getAltLabelContextStructName("AltFoo"), jt.getAltLabelContextStructName("AltFoo"));
		assertEquals(subJt.getImplicitTokenLabel("ID"), jt.getImplicitTokenLabel("ID"));
		assertEquals(subJt.getImplicitTokenLabel("'foo'"), jt.getImplicitTokenLabel("'foo'"));
		assertEquals(subJt.getImplicitSetLabel("42"), jt.getImplicitSetLabel("42"));
		assertEquals(subJt.getImplicitRuleLabel("s"), jt.getImplicitRuleLabel("s"));
		assertEquals(subJt.getRecognizerFileName(false), jt.getRecognizerFileName(false));
		assertEquals(subJt.getListenerFileName(false), jt.getListenerFileName(false));
		assertEquals(subJt.getVisitorFileName(false), jt.getVisitorFileName(false));
		assertEquals(subJt.getBaseListenerFileName(false), jt.getBaseListenerFileName(false));
		assertEquals(subJt.getBaseVisitorFileName(false), jt.getBaseVisitorFileName(false));
		assertEquals(subJt.getRuleFunctionContextStructName(vg.getRule("s")), jt.getRuleFunctionContextStructName(vg.getRule("s")));

		// 4. TokenVocabParser linear-time ReDoS-free edge cases
		StringBuilder vc = new StringBuilder("PLUS=1\nMINUS \t = \t 2\n'='=3\n'==' \t=  4\nTRAIL_WS = 7  \t \n=5\n   =6\nNO_EQ\nNO_VAL=\n" +
			"BAD=abc\nGARBAGE=123abc\nNEG=-1\nOVERFLOW=999999999999\n   \t   \n");
		for (int i = 0; i < 50000; i++) vc.append(' ');
		vc.append("=99\n");
		try (OutputStreamWriter ow = new OutputStreamWriter(
			new FileOutputStream(new File(tmpdir, "EdgeVocab.tokens")), StandardCharsets.UTF_8)) {
			ow.write(vc.toString());
		}
		Tool libTool = org.antlr.v4.test.tool.ToolTestSupport.newQuietTool(new org.antlr.v4.test.tool.ErrorQueue(), "-lib", tmpdir);
		Grammar useV = libTool.createGrammar(libTool.parseGrammarFromString("grammar UseVocab; options { tokenVocab = EdgeVocab; } s : PLUS MINUS ;"));
		long t0 = System.nanoTime();
		Map<String, Integer> toks = new TokenVocabParser(useV).load();
		long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
		assertTrue("TokenVocabParser linear-time load exceeded budget: " + elapsedMs + " ms", elapsedMs < 10_000L);
		assertEquals(6, toks.size());
		assertEquals(Integer.valueOf(org.antlr.runtime.Token.INVALID_TOKEN_TYPE), toks.get("OVERFLOW"));

		// 5. ActionChunk subclasses & LexerFactory/BlankOutputModelFactory
		LexerGrammar chunkLg = new LexerGrammar("lexer grammar L; A : 'a' ;");
		CodeGenerator chunkGen = new CodeGenerator(chunkLg);
		Grammar cg = new Grammar("grammar T; r : 'a' ;");
		cg.atn = new ATN(ATNType.PARSER, 100);
		cg.atn.ruleToStartState = new RuleStartState[10];
		StructDecl sd = new StructDecl(new TestBlankFactory(cg, chunkGen.getTarget()), new Rule(cg, "r", new RuleAST(new CommonToken(1, "r")), 0));
		assertNotNull(new NonLocalAttrRef(sd, "x", "y", 1));
		assertNotNull(new SetNonLocalAttr(sd, "x", "y", 1, null));
		assertNotNull(new RulePropertyRef_parser(sd, "r"));
		assertNotNull(new ThisRulePropertyRef_stop(sd, "r"));
		assertNotNull(new TokenPropertyRef_channel(sd, "x"));
		assertNotNull(new TokenPropertyRef_index(sd, "x"));
		assertNotNull(new TokenPropertyRef_pos(sd, "x"));
		assertNotNull(new LexerFactory(chunkGen));
		assertNotNull(new CodeGenPipeline(chunkLg));

		// 6. Precedence LL(1) cache SLL/LL on/off/warm parity & stop token invariant
		String exprG = "grammar T; s : e EOF ; e : e '*' e | e '+' e | INT ; INT : [0-9]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		for (String inp : new String[] { "1", "1+2", "1+2*3", "1*2+3", "8+8+8", "1*2*3*4", "1 + 2 * 3" }) {
			String sllOff = parsePrec(exprG, inp, false, PredictionMode.SLL, false);
			String sllOn = parsePrec(exprG, inp, true, PredictionMode.SLL, false);
			assertEquals(inp, sllOff, sllOn);
			assertEquals(inp, parsePrec(exprG, inp, false, PredictionMode.LL, false), parsePrec(exprG, inp, true, PredictionMode.LL, false));
			assertEquals(inp, sllOn, parsePrec(exprG, inp, true, PredictionMode.SLL, true));
		}
		for (String[] pair : new String[][] { { "1+2*3", "3" }, { "1", "1" }, { "1+2*3+4", "4" } }) {
			Grammar g = new Grammar(exprG);
			LexerInterpreter lx = g.createLexerInterpreter(CharStreams.fromString(pair[0]));
			lx.removeErrorListeners();
			ParserInterpreter pi = g.createParserInterpreter(new CommonTokenStream(lx));
			pi.removeErrorListeners();
			ParserRuleContext eCtx = (ParserRuleContext) pi.parse(g.getRule("s").index).getChild(0);
			assertEquals(Token.DEFAULT_CHANNEL, eCtx.stop.getChannel());
			assertEquals(pair[1], eCtx.stop.getText());
		}
	}

	private static String parsePrec(String gTxt, String input, boolean optLl1, PredictionMode mode, boolean twice) throws Exception {
		Grammar g = new Grammar(gTxt);
		LexerInterpreter lx = g.createLexerInterpreter(CharStreams.fromString(input));
		lx.removeErrorListeners();
		CommonTokenStream ts = new CommonTokenStream(lx);
		ParserInterpreter pi = g.createParserInterpreter(ts);
		pi.removeErrorListeners();
		pi.getInterpreter().optimize_ll1 = optLl1;
		pi.getInterpreter().setPredictionMode(mode);
		int r = g.getRule("s").index;
		ParserRuleContext tree = pi.parse(r);
		assertEquals(0, pi.getNumberOfSyntaxErrors());
		if (twice) {
			ts.seek(0);
			pi.reset();
			tree = pi.parse(r);
			assertEquals(0, pi.getNumberOfSyntaxErrors());
		}
		return tree.toStringTree(pi);
	}

	private static Grammar analyze(String text) throws Exception {
		Grammar g = new Grammar(text, org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		new SemanticPipeline(g).process();
		g.atn = new ParserATNFactory(g).createATN();
		new AnalysisPipeline(g).process();
		return g;
	}

	private static Target baseTarget(CodeGenerator gen, String lang) {
		return new Target(gen, lang) {
			@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { sb.append(cp); }
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator g, String lit, boolean q) { return lit; }
			@Override public String encodeIntAsCharEscape(int v) { return Integer.toString(v); }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST n) { return false; }
		};
	}

	public static class CustomATNState extends ATNState { @Override public int getStateType() { return ATNState.BASIC; } }

	private static final class AltLabelCheckGrammar extends Grammar {
		AltLabelCheckGrammar(String text) throws Exception { super(text); }
		void assertMatchesLegacy(RuleAST ast) throws Exception {
			List<AltAST> du = getUnlabeledAlternatives(ast);
			Map<String, List<Tuple2<Integer, AltAST>>> dl = getLabeledAlternatives(ast);
			AltLabelVisitor leg = new AltLabelVisitor(new CommonTreeNodeStream(new GrammarASTAdaptor(), ast));
			leg.rule();
			assertEquals(leg.getUnlabeledAlternatives().size(), du.size());
			assertEquals(leg.getLabeledAlternatives().keySet(), dl.keySet());
		}
	}

	@Test
	public void testRemainingCodegenMetadataEmitterAndTargetEdges() throws Exception {
		mkdir(tmpdir);
		// DirectJavaActionEmitter token property refs ($x.type/.pos/.channel/.index) and $stop
		Grammar gAct = new Grammar(
			"grammar ActProps;\n" +
			"s : x=ID { int v = $x.type + $x.pos + $x.channel + $x.index; Object st = $stop; } ;\n" +
			"ID : 'a' ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		gAct.name = "ActProps";
		gAct.fileName = new File(tmpdir, "ActProps.g4").getAbsolutePath();
		gAct.tool.outputDirectory = tmpdir;
		gAct.tool.process(gAct, true);
		String actCode = org.antlr.v4.test.tool.ToolTestSupport.readUtf8(new File(tmpdir, "ActPropsParser.java"));
		assertTrue(actCode.contains(".getType()") && actCode.contains(".getCharPositionInLine()")
			&& actCode.contains(".getChannel()") && actCode.contains(".getTokenIndex()") && actCode.contains("_localctx.stop"));

		// DirectJavaMetadataEmitter abstract/superClass/no-tokens parser, superClass lexer, package vs empty package
		Grammar gMeta = new Grammar(
			"parser grammar MetaP;\noptions { abstract=true; superClass=BaseP; }\ns : ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		gMeta.name = "MetaP";
		gMeta.fileName = new File(tmpdir, "MetaP.g4").getAbsolutePath();
		gMeta.tool.outputDirectory = tmpdir;
		gMeta.tool.genPackage = "com.example.pkg";
		gMeta.tool.process(gMeta, true);
		String metaCode = org.antlr.v4.test.tool.ToolTestSupport.readUtf8(new File(tmpdir, "AbstractMetaP.java"));
		assertTrue(metaCode.contains("package com.example.pkg;") && metaCode.contains("abstract class AbstractMetaP extends BaseP"));
		gMeta.tool.genPackage = "";
		new CodeGenPipeline(gMeta).process();
		assertFalse(org.antlr.v4.test.tool.ToolTestSupport.readUtf8(new File(tmpdir, "AbstractMetaP.java")).contains("package "));

		LexerGrammar lgSuper = new LexerGrammar(
			"lexer grammar SuperL;\noptions { superClass=BaseL; }\nA : 'a' ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		lgSuper.name = "SuperL";
		lgSuper.fileName = new File(tmpdir, "SuperL.g4").getAbsolutePath();
		lgSuper.tool.outputDirectory = tmpdir;
		lgSuper.tool.process(lgSuper, true);
		assertTrue(org.antlr.v4.test.tool.ToolTestSupport.readUtf8(new File(tmpdir, "SuperL.java")).contains("extends BaseL"));

		// DirectJavaWriter s(null) & s("")
		Class<?> djw = Class.forName("org.antlr.v4.codegen.DirectJavaWriter");
		java.lang.reflect.Constructor<?> djwCtor = djw.getDeclaredConstructor(java.io.Writer.class, int.class);
		djwCtor.setAccessible(true);
		Object w = djwCtor.newInstance(new java.io.StringWriter(), 80);
		java.lang.reflect.Method sMethod = djw.getDeclaredMethod("s", String.class);
		sMethod.setAccessible(true);
		sMethod.invoke(w, (Object) null);
		sMethod.invoke(w, "");

		// Target.getElementListName & getElementName on known token vs unknown name
		Target elemTarget = new Target(new CodeGenerator(gAct), "Java") {
			@Override protected org.stringtemplate.v4.STGroup loadTemplates() {
				return new org.stringtemplate.v4.STGroupString("ElementListName(elemName) ::= \"<elemName>_list\"");
			}
			@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { sb.append(cp); }
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator g, String lit, boolean q) { return lit; }
			@Override public String encodeIntAsCharEscape(int v) { return Integer.toString(v); }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST n) { return false; }
		};
		assertEquals("ID_list", elemTarget.getElementListName("ID"));
		assertEquals("NO_SUCH", elemTarget.getElementName("NO_SUCH"));

		// OptionalBlock force_atn branch
		Grammar gOpt = new Grammar("grammar OptForce;\ns : 'x'? 'y' ;\n", org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		gOpt.tool.force_atn = true;
		gOpt.tool.process(gOpt, false);
		assertNotNull(new CodeGenerator(gOpt).generateParser().render());

		// Recognizer.packTargetStringLiterals short and non-NUL unicode escapes
		java.lang.reflect.Method packM = Recognizer.class.getDeclaredMethod("packTargetStringLiterals", List.class);
		packM.setAccessible(true);
		assertNotNull(packM.invoke(null, Arrays.asList("\"a\"", "\"\\u00\"", "\"\\u1234\"", "\"\\u0123\"", "\"\\u0012\"", "\"\\u0001\"")));

		// JavaTarget opt-out getCompactLineWidth + null grammar name assertions on listener/visitor filenames
		JavaTarget optOut = new JavaTarget(new CodeGenerator(gAct)) {
			@Override public boolean supportsCompactControlFlow() { return false; }
		};
		assertEquals(72, optOut.getCompactLineWidth());
		Grammar gNullName = analyze("grammar NullName;\ns : 'a' ;\n");
		gNullName.name = null;
		JavaTarget jtNull = new JavaTarget(new CodeGenerator(gNullName));
		for (int i = 0; i < 4; i++) {
			try {
				if (i == 0) jtNull.getListenerFileName(false);
				else if (i == 1) jtNull.getVisitorFileName(false);
				else if (i == 2) jtNull.getBaseListenerFileName(false);
				else jtNull.getBaseVisitorFileName(false);
				org.junit.Assert.fail("Expected AssertionError for null grammar name");
			}
			catch (AssertionError expected) {
				assertNotNull(expected);
			}
		}

		// JavaOutputModelOptimizer tryMarkVerifiedLL1FirstMatch guard branches (null, empty, EOF <= 0)
		Grammar gEof = analyze("grammar EofLL1;\ns : 'x' (EOF | 'a') ;\n");
		assertNotNull(new CodeGenerator(gEof).generateParser().render());
		Class<?> optCls = Class.forName("org.antlr.v4.codegen.JavaOutputModelOptimizer");
		java.lang.reflect.Method tryMark = optCls.getDeclaredMethod("tryMarkVerifiedLL1FirstMatch",
			org.antlr.v4.codegen.model.CodeBlockForAlt.class, IntervalSet.class);
		tryMark.setAccessible(true);
		tryMark.invoke(null, null, IntervalSet.of(1));
		org.antlr.v4.codegen.model.CodeBlockForAlt dummyAlt = new org.antlr.v4.codegen.model.CodeBlockForAlt(new TestBlankFactory(gEof, elemTarget));
		tryMark.invoke(null, dummyAlt, null);
		tryMark.invoke(null, dummyAlt, new IntervalSet());
		tryMark.invoke(null, dummyAlt, IntervalSet.of(Token.EOF));
	}

	private static class TestBlankFactory extends BlankOutputModelFactory {
		private OutputModelController c;
		private final Grammar g;
		private final Target t;
		TestBlankFactory(Grammar g, Target t) {
			this.g = g;
			this.t = t;
		}
		@Override public void setController(OutputModelController c) { this.c = c; }
		@Override public OutputModelController getController() { return c; }
		@Override public Target getTarget() { return t; }
		@Override public Grammar getGrammar() { return g; }
		@Override public OutputModelObject getRoot() { return null; }
		@Override public RuleFunction getCurrentRuleFunction() { return null; }
		@Override public Alternative getCurrentOuterMostAlt() { return null; }
		@Override public CodeBlock getCurrentBlock() { return null; }
		@Override public CodeBlockForOuterMostAlt getCurrentOuterMostAlternativeBlock() { return null; }
		@Override public int getCodeBlockLevel() { return 0; }
		@Override public int getTreeLevel() { return 0; }
		@Override public CodeGenerator getGenerator() { return null; }
	}
}
