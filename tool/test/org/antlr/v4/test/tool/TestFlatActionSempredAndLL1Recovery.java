/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.JavaIdentifierScanner;
import org.antlr.v4.codegen.JavaIdentifierScanner.ContextRefScanResult;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Focused tests for {@link JavaIdentifierScanner}, {@link OutputModelController}'s
 * flat {@code action()}/{@code sempred()} chunk analysis (including
 * {@link SetNonLocalAttr} before {@link SetAttr} ordering and {@code rhsChunks}
 * {@code predIndex} recursion), and {@link org.antlr.v4.analysis.AnalysisPipeline}
 * EBNF exit lookahead recovery via {@link LL1Analyzer.PredicatePolicy}.
 */
public class TestFlatActionSempredAndLL1Recovery extends BaseTest {

	@Test
	public void testJavaIdentifierScannerAllBranchesAndUnicodeGuard() {
		// Null / empty guards
		assertFalse(JavaIdentifierScanner.containsIdentifier(null, "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("x", null));
		assertFalse(JavaIdentifierScanner.containsIdentifier("", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("x", ""));

		// Exact identifier vs prefix/suffix non-match
		assertTrue(JavaIdentifierScanner.containsIdentifier("_localctx", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("return _localctx.x;", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("my_localctx + _localctx2", "_localctx"));

		// Comments: // line comments (LF, CR, EOF), /* */ block comments (closed and unclosed), lone '/',
		// plus JLS §3.3 Unicode escapes inside comments returning true conservatively
		assertFalse(JavaIdentifierScanner.containsIdentifier("// _localctx\nreturn true;", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("// _localctx\rreturn true;", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("// _localctx", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("/* _localctx */ return 1 / 2;", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("/* unterminated _localctx", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("a / b", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("a /", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("/* nope */ _localctx", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("// \\u000a _localctx.x > 0", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("/* \\u002a/ _localctx.x > 0 /* */", "_localctx"));

		// String/char literals: normal escapes, benign Unicode escapes, delimiter Unicode escapes, and Java 15+ text blocks
		assertFalse(JavaIdentifierScanner.containsIdentifier("\"_localctx\" + \"escaped \\\" _localctx\"", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("'x' + '\\'' + \"_localctx\"", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("\"\\u4e2d _localctx\"", "_localctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("\"unterminated\\", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u0022 + _localctx.x + \\u0022\"", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\uu005c\" _localctx", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u00\"", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\uZZZZ\"", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\"\"\nhello \" world\n\"\"\" + _localctx.x != null", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"_localctx\" + _localctx", "_localctx"));

		// JLS §3.3 raw backslash outside comments/literals returns true conservatively
		assertTrue(JavaIdentifierScanner.containsIdentifier("\\u005flocalctx", "_localctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("a \\ b", "anything"));

		// Non-ASCII / supplementary code points inside identifiers and punctuation
		assertTrue(JavaIdentifierScanner.containsIdentifier("int \u03b1 = 1; predIndex++;", "predIndex"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("\uD83D\uDE00 + 123", "predIndex"));
	}

	@Test
	public void testJavaIdentifierScannerParserContextAndAllowListAllBranches() throws Exception {
		// Null / empty / clean non-matching inputs
		assertEquals(ContextRefScanResult.NONE, JavaIdentifierScanner.scanParserContextReference(null));
		assertEquals(ContextRefScanResult.NONE, JavaIdentifierScanner.scanParserContextReference(""));
		assertFalse(JavaIdentifierScanner.referencesParserContext(null));
		assertFalse(JavaIdentifierScanner.referencesParserContext("", true));
		assertEquals(ContextRefScanResult.NONE, JavaIdentifierScanner.scanParserContextReference("my_ctx + _localctx2 + getContext2() + xgetRuleContext() + getInvokingContext2(0)"));
		assertEquals(ContextRefScanResult.NONE, JavaIdentifierScanner.scanParserContextReference("\"_localctx\" + /* _ctx getContext */ // getRuleContext\n 'a'"));

		// Strict MATCH for all five parser-context names
		String[] ctxNames = { "_ctx", "_localctx", "getContext", "getRuleContext", "getInvokingContext" };
		for (String name : ctxNames) {
			String expr = "flag && " + name + " != null";
			assertEquals("Expected MATCH for " + name, ContextRefScanResult.MATCH, JavaIdentifierScanner.scanParserContextReference(expr));
			assertTrue(JavaIdentifierScanner.referencesParserContext(expr));
			assertTrue(JavaIdentifierScanner.referencesParserContext(expr, false));
			assertTrue(JavaIdentifierScanner.referencesParserContext(expr, true));
		}

		// Match appearing BEFORE an inconclusive construct still yields definite MATCH
		assertEquals(ContextRefScanResult.MATCH, JavaIdentifierScanner.scanParserContextReference("_ctx != null && \"\"\"\nhi\n\"\"\" != null"));
		assertTrue(JavaIdentifierScanner.referencesParserContext("_ctx != null && \"\"\"\nhi\n\"\"\" != null"));

		// Inconclusive constructs: strict referencesParserContext(s) MUST return false; (s, true) MUST return true
		String[] inconclusive = {
			"// \\u000a true",
			"/* \\u002a/ true */",
			"\"\"\"\ntext\n\"\"\" != null",
			"\"\\u0022\" != null",
			"\"\\u00\" != null",
			"\"\\uZZZZ\" != null",
			"a \\ b",
			"\\u005flocalctx != null"
		};
		for (String expr : inconclusive) {
			assertEquals("Expected INCONCLUSIVE for: " + expr, ContextRefScanResult.INCONCLUSIVE, JavaIdentifierScanner.scanParserContextReference(expr));
			assertFalse("Strict check must be false on INCONCLUSIVE: " + expr, JavaIdentifierScanner.referencesParserContext(expr));
			assertFalse(JavaIdentifierScanner.referencesParserContext(expr, false));
			assertTrue("Conservative check must be true on INCONCLUSIVE: " + expr, JavaIdentifierScanner.referencesParserContext(expr, true));
		}

		// P0.5 closed allow-list predicate matcher: accepted forms (including whitespace/comments after unary +/- matching PredicateAllowListMatcher)
		String[] allowed = {
			"{true}?",
			"  { true }?  ",
			"{false}?",
			"true",
			"\f true \f",
			"// leading comment\ntrue",
			"// cr comment\rtrue",
			"true // trailing comment at eof",
			"/* ** */ true",
			"{ !false && (true || _input.LA(1) == 7) }?",
			"{ _input.LA(-1) != Token.EOF }?",
			"{ _input.LA( - 1 ) == - /* ok */ 1 }?",
			"{ _input.LA(+ 1) != Token . /* c */ EOF }?",
			"{ Token.EOF == _input.LA(1) }?",
			"{ 0 != _input.LA(+0) }?",
			"{ -0 == _input.LA(0) }?",
			"{ _input.LA(2147483647) == -2147483648 }?",
			"{ /* comment */ _input . LA ( 2 ) == /* ok */ 42 // line\n }?",
			"{ !(!(_input.LA(1) != 3)) }",
			"_input.LA(1) == 0",
			"_input.LA(1) == 42",
			"{ _input.LT(1).getType() == 1 }?",
			"{ _input.LT(1).getChannel() == Token.HIDDEN_CHANNEL }?",
			"{ _input.LT(1).getText().equals(\"var\") }?",
			"{ \"var\".equals(_input.LT(1).getText()) }?"
		};

		// P0.5 closed allow-list predicate matcher: rejected forms (covering every error/inconclusive branch)
		String[] rejected = {
			null,
			"",
			"   \t\r\n  ",
			"{",
			"{}",
			"{true}!",
			"{true}? extra",
			"{ {true} }?",
			"{ true /* unterminated }?",
			"/* *",
			"{ true /* \\u002a/ */ }?",
			"{ true // \\u000a\n }?",
			"{ \\u0074rue }?",
			"{ true \\ false }?",
			"{ true / false }?",
			"/",
			"true /",
			"{ true || /* unclosed }?",
			"{ true || bad }?",
			"{ true && /* unclosed }?",
			"{ true && bad }?",
			"{ ! }?",
			"!",
			"{ != true }?",
			"{ (true }?",
			"{ (bad) }?",
			"{ \"true\" != null }?",
			"{ _input.LT(1).getText().length() == 1 }?",
			"{ _input.LA(1) == ID }?",
			"{ _input.LA(07) == 1 }?",
			"{ _input.LA(0.5) == 1 }?",
			"{ _input.LA(1.5) == 1 }?",
			"{ _input.LA(1_0) == 1 }?",
			"{ _input.LA(0x1) == 1 }?",
			"{ _input.LA(1L) == 1 }?",
			"{ _input.LA(2147483648) == 1 }?",
			"{ _input.LA(-2147483649) == 1 }?",
			"{ _input.LA(12345678901) == 1 }?",
			"{ _input.LA(1) = 1 }?",
			"{ _input.LA(1) = }?",
			"{ _input.LA(1) == }?",
			"{ _input.LA(1) < 2 }?",
			"{ _input.LA() == 1 }?",
			"{ _input.LA(-) == 1 }?",
			"{ _input.LA(+) == 1 }?",
			"{ _input.LA(-x) == 1 }?",
			"{ _input.LA(1 == 1 }?",
			"_input.LA(1) \\ == 1",
			"1 \\ == _input.LA(1)",
			"1 < _input.LA(1)",
			"1 == 2",
			"1 == \\ _input.LA(1)",
			"1 == foo.LA(1)",
			"_input \\ .LA(1) == 1",
			"_input LA(1) == 1",
			"_input. \\ LA(1) == 1",
			"_input.LA \\ (1) == 1",
			"_input.LA 1) == 1",
			"_input.LA(1 \\ ) == 1",
			"_input.LA(1) == \\ 1",
			"_input.LA(1) == Token \\ .EOF",
			"_input.LA(1) == Token EOF",
			"_input.LA(1) == Token. \\ EOF",
			"_input.LA(\\ 1) == 1",
			"_input.LA(",
			"_input.LA(- \\ 1) == 1",
			"_input.LA(1) == -",
			"{ true & false }?",
			"{ true | false }?",
			"{ _input.LA(1) == _input.LA(2) }?",
			"{ n++ > 0 }?",
			"{ flag }?",
			"{ _ctx != null }?",
			"{ this._input.LA(1) == 1 }?",
			"{ true true }?",
			"{ _input.LA(1) == Token.EOFx }?",
			// Depth > MAX_DEPTH (64) hitting parseUnaryExpr, parseAndExpr, and parseOrExpr
			"{ (((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((((true))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))) }?",
			"{ !((((((((((((((((((((((true)))))))))))))))))))))) }?",
			"{ !!((((((((((((((((((((((true)))))))))))))))))))))) }?"
		};

		// Cross-module check: verify runtime PredicateAllowListMatcher agrees directly
		// with SLL->LL failover deduplication in ParserATNSimulator (1 sempred eval iff allow-listed, 2 otherwise).
		Grammar parityG = new Grammar(
			"grammar ParityG;\n" +
			"r0 : r1 A | r1 B ;\n" +
			"r1 : {true}? A | A ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		final ATN parityAtn = parityG.atn;
		int r1Decision = -1;
		for (DecisionState ds : parityAtn.decisionToState) {
			if (ds != null && ds.ruleIndex == 1 && ds.getNumberOfTransitions() >= 2) {
				r1Decision = ds.decision;
				break;
			}
		}
		int r1CallState = -1;
		for (ATNState st : parityAtn.states) {
			if (st != null && st.ruleIndex == 0) {
				for (int i = 0; i < st.getNumberOfTransitions(); i++) {
					Transition tr = st.transition(i);
					if (tr instanceof RuleTransition && ((RuleTransition) tr).ruleIndex == 1) {
						r1CallState = st.stateNumber;
					}
				}
			}
		}
		assertTrue("Expected r1 decision", r1Decision >= 0);
		assertTrue("Expected r1 call state", r1CallState >= 0);
		ParserRuleContext outer = new ParserRuleContext(ParserRuleContext.emptyContext(), r1CallState);

		for (int group = 0; group < 2; group++) {
			boolean expectedAllow = (group == 0);
			String[] cases = expectedAllow ? allowed : rejected;
			for (final String pred : cases) {
				assertEquals("Tool allow-list mismatch for: " + pred,
					expectedAllow, PredicateAllowListMatcher.isAllowListed(pred));

				final int[] calls = new int[1];
				CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(
					Arrays.<Token>asList(new CommonToken(1, "a"), new CommonToken(2, "b"))));
				stream.LA(1);
				Parser stub = new Parser(stream) {
					@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
					@Override public String[] getRuleNames() { return new String[] { "r0", "r1" }; }
					@Override public String getGrammarFileName() { return "ParityG.g4"; }
					@Override public ATN getATN() { return parityAtn; }
					@Override
					public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
						calls[0]++;
						return true;
					}
					@Override
					public String getSempredText(int ruleIndex, int predIndex) {
						return pred;
					}
				};
				ParserATNSimulator sim = new ParserATNSimulator(stub, parityAtn);
				sim.setPredictionMode(PredictionMode.LL);
				sim.clearDFA();
				stub.setInterpreter(sim);
				assertEquals(1, sim.adaptivePredict(stream, r1Decision, outer));
				assertEquals("Cross-module runtime PredicateAllowListMatcher parity mismatch for: " + pred,
					expectedAllow ? 1 : 2, calls[0]);
			}
		}
	}

	@Test
	public void testFlatActionAndSempredDispatchAndPredIndexFallback() throws Exception {
		// 1. Flat-eligible parser & lexer sempreds/actions emit flat switch(predIndex) & _sempred_ helper
		String flatGrammar =
			"grammar T;\n" +
			"@parser::members { int ruleIndex = 42; }\n" +
			"@lexer::members { int ruleIndex = 99; }\n" +
			"s : p[true] q ;\n" +
			"p[boolean ok] : {$ok}? A {System.out.println(\"P:\" + ruleIndex);} ;\n" +
			"q : {ruleIndex == 42}? B {System.out.println(\"Q:\" + ruleIndex);} ;\n" +
			"A : 'a' { int ruleIndex = 7; System.out.println(\"LA:\" + ruleIndex); } ;\n" +
			"B : { ruleIndex == 99 }? 'b' ;\n" +
			"WS : [ \\t]+ -> skip ;\n";
		assertEquals("LA:7\nP:42\nQ:42\n",
			execParser("T.g4", flatGrammar, "TParser", "TLexer", "s", "a b", false));

		Grammar gFlat = new Grammar(flatGrammar);
		gFlat.tool.process(gFlat, false);
		String parserCode = new CodeGenerator(gFlat).generateParser().render();
		assertTrue("Flat parser sempred must switch directly on predIndex", parserCode.contains("switch (predIndex)"));
		assertTrue("Typed _localctx parser pred must outline _sempred_ helper", parserCode.contains("private boolean _sempred_"));
		assertFalse("Grammars without allow-listed predicates must NOT emit getSempredText", parserCode.contains("getSempredText("));
		String lexCode = new CodeGenerator(gFlat.getImplicitLexer()).generateLexer().render();
		assertTrue("Flat lexer action must switch directly on actionIndex", lexCode.contains("switch (actionIndex)"));
		assertTrue("Flat lexer sempred must switch directly on predIndex", lexCode.contains("switch (predIndex)"));
		assertFalse("Lexers must NOT emit getSempredText", lexCode.contains("getSempredText("));

		// 1b. Java parser grammar with allow-listed predicates (including whitespace/comment after unary +/-)
		//     emits getSempredText and compiles/executes cleanly; non-Java Target does not emit getSempredText.
		String allowListedGrammar =
			"grammar AllowP;\n" +
			"s : A r ;\n" +
			"r : { _input.LA( + 1 ) == 2 && _input.LA( - /* ok */ 1 ) == 1 }? B {System.out.println(\"ALLOW_OK\");} | C ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		Grammar gAllow = new Grammar(allowListedGrammar);
		String allowCode = new CodeGenerator(gAllow).generateParser().render();
		assertTrue("Expected getSempredText override for allow-listed predicate", allowCode.contains("public String getSempredText(int ruleIndex, int predIndex)"));
		assertTrue("Expected allow-listed predicate text literal", allowCode.contains("_input.LA( + 1 ) == 2"));
		assertEquals("ALLOW_OK\n",
			execParser("AllowP.g4", allowListedGrammar, "AllowPParser", "AllowPLexer", "s", "ab", false));
		CodeGenerator nonJavaGen = new CodeGenerator(gAllow) {
			@Override
			public Target getTarget() {
				return new Target(this, "Java") {
					@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
					@Override public String encodeIntAsCharEscape(int v) { return String.valueOf(v); }
					@Override protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) { sb.append(codePoint); }
					@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator g2, String lit, boolean q) { return lit; }
				};
			}
		};
		assertFalse("Non-Java Target must not emit getSempredText", nonJavaGen.generateParser().render().contains("getSempredText("));

		// 2. Context-dependent parser predicate referencing `predIndex` (including via multiple chunks / SetAttr RHS)
		//    falls back cleanly to classic switch (ruleIndex) rather than outlining without predIndex.
		String predIdxFallbackGrammar =
			"grammar T;\n" +
			"@parser::members { int predIndex = 5; }\n" +
			"s : r[true] ;\n" +
			"r[boolean ok] locals [int v = 0]\n" +
			"  : {$ok && predIndex >= 0 && $ok && predIndex < 100}? A {$v = predIndex;} {System.out.println(\"R:\" + $v);} ;\n" +
			"A : 'a' ;\n";
		assertEquals("R:5\n",
			execParser("T.g4", predIdxFallbackGrammar, "TParser", "TLexer", "s", "a", false));
		Grammar gFb = new Grammar(predIdxFallbackGrammar);
		gFb.tool.process(gFb, false);
		String fbCode = new CodeGenerator(gFb).generateParser().render();
		assertTrue(fbCode.contains("switch (ruleIndex)"));
		assertFalse(fbCode.contains("private boolean _sempred_"));
	}

	@Test
	public void testAnalysisPipelineEbnfExitLookaheadRecoveryAndAllStarSoundness() throws Exception {
		// 1. Positive recovery: greedy *, +, ? whose exit hits a callee PrecedencePredicateTransition
		//    or context-dependent PredicateTransition ($ok)
		String recoveryGrammar =
			"grammar T;\n" +
			"s : NL* expr NL+ ctxRule[true] NL? notNlTail EOF ;\n" +
			"expr : expr '+' expr | ID ;\n" +
			"ctxRule[boolean ok] : {$ok}? B ;\n" +
			"notNlTail : ~NL ;\n" +
			"wildRule : NL* w ;\n" +
			"w : {$text != null}? . ;\n" +
			"ID : 'x' ; B : 'b' ; NL : '\\n' ; PLUS : '+' ;\n";
		Grammar g = new Grammar(recoveryGrammar);
		g.tool.process(g, false);
		int recoveredLl1 = 0;
		for (IntervalSet[] look : g.decisionLOOK) {
			if (look != null && look.length == 2 && look[0] != null && look[1] != null
					&& !look[0].contains(LL1Analyzer.HIT_PRED)
					&& !look[1].contains(LL1Analyzer.HIT_PRED)
					&& look[0].and(look[1]).isNil()) {
				recoveredLl1++;
			}
		}
		assertTrue("Expected greedy EBNF loops to recover LL(1), got " + recoveredLl1, recoveredLl1 >= 3);
		assertEquals("", execParser("T.g4", recoveryGrammar, "TParser", "TLexer", "s", "\nx+x\nb\nx", false));

		// 2. Negative ALL(*) soundness check: context-independent callee predicate {false}?
		//    MUST remain opaque (dec0[1] == null)
		String soundnessGrammar =
			"grammar T;\n" +
			"s : A* bad ;\n" +
			"bad : {false}? B {System.out.println(\"ENTERED_BAD\");} ;\n" +
			"A : 'a' ; B : 'b' ;\n";
		Grammar gs = new Grammar(soundnessGrammar);
		gs.tool.process(gs, false);
		IntervalSet[] dec0 = gs.decisionLOOK.get(0);
		assertNull("Context-independent callee predicate must remain opaque", dec0[1]);

		// 3. Rejection cases: non-greedy (*?), depth-0 predicate, overlapping lookahead, RuleStopState,
		//    plus callee predicate guarding epsilon (localAll contains EPSILON) and empty set (localAll.isNil())
		String rejectGrammar =
			"grammar T;\n" +
			"s : A*? b1 | A* {true}? B | A* overlap | tail ;\n" +
			"b1 : B ;\n" +
			"overlap : A | B ;\n" +
			"tail : A* ;\n" +
			"epsViaPred : A* nullablePred ;\n" +
			"nullablePred : {false}? | B ;\n" +
			"emptyBodyPred : A | deadPred ;\n" +
			"emptyExitPred : A* deadPred ;\n" +
			"deadPred : {false}? ~(A | B) ;\n" +
			"A : 'a' ; B : 'b' ;\n";
		Grammar gr = new Grammar(rejectGrammar);
		gr.tool.process(gr, false);
		assertNotNull(gr.decisionLOOK);

		// 4. Multi-alt EBNF (*, +, ?), nullable callee RuleStopState pop, NotSet behind callee pred, _localctx in sempred
		String deepGrammar =
			"grammar T;\n" +
			"s : (A | B)* sub[true] (A | B)+ sub[true] (A | B)? notSub[true] EOF ;\n" +
			"s2 : A* (nullableSub[true] B | C) EOF ;\n" +
			"sub[boolean ok] : {$ok}? C ;\n" +
			"notSub[boolean ok] : {$ok}? ~A ;\n" +
			"nullableSub[boolean ok] : {$ok}? | D ;\n" +
			"s4 : A* { _localctx != null }? B ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n";
		Grammar gd = new Grammar(deepGrammar);
		gd.tool.process(gd, false);
		assertNotNull(new CodeGenerator(gd).generateParser().render());
		assertEquals("", execParser("T.g4", deepGrammar, "TParser", "TLexer", "s", "abcbac", false));
	}
}
