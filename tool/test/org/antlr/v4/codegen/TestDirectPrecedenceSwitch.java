/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.ANTLRErrorStrategy;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.DiagnosticErrorListener;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tests opt-in {@link Target#supportsDirectPrecedenceSwitch()} gating,
 * {@link JavaPrecedenceSwitchOptimizer} soundness and edge-case rejection
 * rules, and end-to-end runtime equivalence across prediction modes,
 * profiling, error strategies, and syntax-error recovery.
 */
public class TestDirectPrecedenceSwitch extends BaseTest {

	private String generateParser(String grammarText) throws Exception {
		return generateParser(grammarText, false);
	}

	private String generateParser(String grammarText, boolean forceAtn) throws Exception {
		Grammar g = new Grammar(grammarText);
		g.tool.force_atn = forceAtn;
		CodeGenerator gen = new CodeGenerator(g);
		return gen.generateParser().render();
	}

	@Test
	public void testTargetGateDefaultsFalseAndForceAtnDisables() throws Exception {
		String grammar =
			"grammar T;\n" +
			"e : e ('*'|'/') e\n" +
			"  | e ('+'|'-') e\n" +
			"  | ID\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar g = new Grammar(grammar);
		CodeGenerator gen = new CodeGenerator(g);
		Target baseTarget = new Target(gen, "Java") {
			@Override
			protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
				return false;
			}

			@Override
			public String encodeIntAsCharEscape(int v) {
				return Integer.toString(v);
			}

			@Override
			public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator generator, String literal, boolean addQuotes) {
				return literal;
			}

			@Override
			protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
				sb.append((char) codePoint);
			}
		};
		assertFalse(baseTarget.supportsDirectPrecedenceSwitch());
		assertTrue(new JavaTarget(gen).supportsDirectPrecedenceSwitch());

		CodeGenerator nonOptInGen = new CodeGenerator(new Grammar(grammar)) {
			@Override
			public Target getTarget() {
				return baseTarget;
			}
		};
		String baseCode = nonOptInGen.generateParser().render();
		assertFalse("non-opt-in target must not emit _precSwitch", baseCode.contains("_precSwitch"));

		String forceAtnCode = generateParser(grammar, true);
		assertFalse("force_atn must disable _precSwitch", forceAtnCode.contains("_precSwitch"));

		String javaCode = generateParser(grammar, false);
		assertTrue("JavaTarget should emit _precSwitch", javaCode.contains("_precSwitch"));
		assertTrue("JavaTarget should guard _precSwitch with _canDirectPrecSwitch()", javaCode.contains("_canDirectPrecSwitch()"));
	}

	@Test
	public void testRuntimeEquivalenceAcrossPredictionModesProfilingAndErrors() throws Exception {
		String grammar =
			"grammar Expr;\n" +
			"s : e EOF ;\n" +
			"e : <assoc=right> e '^' e\n" +
			"  | e ('*'|'/') e\n" +
			"  | e ('+'|'-') e\n" +
			"  | e ('=='|'!=') e\n" +
			"  | '(' e ')'\n" +
			"  | ID\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String generated = generateParser(grammar);
		assertTrue(generated.contains("_precSwitch"));

		boolean ok = rawGenerateAndBuildRecognizer("Expr.g4", grammar, "ExprParser", "ExprLexer", false);
		assertTrue(ok);

		URLClassLoader cl = new URLClassLoader(
			new URL[] { new File(tmpdir).toURI().toURL() },
			getClass().getClassLoader());
		try {
			Class<?> lexerClass = cl.loadClass("ExprLexer");
			Class<?> parserClass = cl.loadClass("ExprParser");
			Constructor<?> lexCtor = lexerClass.getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<?> parseCtor = parserClass.getConstructor(TokenStream.class);
			Method startRule = parserClass.getMethod("s");

			String[] validInputs = {
				"a",
				"a + b * c ^ d ^ e - f / g == h != i",
				"(a + b) * (c - d) ^ e",
				"a == b + c * d"
			};
			for (String input : validInputs) {
				String refTree = parseTree(lexCtor, parseCtor, startRule, input, PredictionMode.LL, false, false, false, null);
				assertEquals(refTree, parseTree(lexCtor, parseCtor, startRule, input, PredictionMode.SLL, true, false, false, new BailErrorStrategy()));
				assertEquals(refTree, parseTree(lexCtor, parseCtor, startRule, input, PredictionMode.LL, true, false, false, null));
				assertEquals(refTree, parseTree(lexCtor, parseCtor, startRule, input, PredictionMode.LL_EXACT_AMBIG_DETECTION, true, false, false, null));
				assertEquals(refTree, parseTree(lexCtor, parseCtor, startRule, input, PredictionMode.SLL, false, true, false, null));
				assertEquals(refTree, parseTree(lexCtor, parseCtor, startRule, input, PredictionMode.LL, true, false, true, null));
				assertEquals(refTree, parseTree(lexCtor, parseCtor, startRule, input, PredictionMode.LL, true, false, false, new DefaultErrorStrategy() {
					@Override
					public void sync(Parser recognizer) {
						super.sync(recognizer);
					}
				}));
			}

			// Error recovery equivalence between direct switch and optimize_ll1=false fallback
			String errInput = "a + * b";
			String errRef = parseTree(lexCtor, parseCtor, startRule, errInput, PredictionMode.LL, false, false, false, null);
			String errDirect = parseTree(lexCtor, parseCtor, startRule, errInput, PredictionMode.LL, true, false, false, null);
			assertEquals(errRef, errDirect);

			// ParseTreeListener event + parser.getState() trace equivalence (verifies
			// _canDirectPrecSwitch() returns false with listeners and <iteration> runs
			// strictly before inner _syncPredict on fallback).
			String traceInput = "a + b * c ^ d - e";
			String traceRef = parseListenerTrace(lexCtor, parseCtor, startRule, traceInput, false);
			String traceOpt = parseListenerTrace(lexCtor, parseCtor, startRule, traceInput, true);
			assertEquals(traceRef, traceOpt);
		}
		finally {
			cl.close();
		}
	}

	private static String parseListenerTrace(Constructor<?> lexCtor,
											 Constructor<?> parseCtor,
											 Method startRule,
											 String input,
											 boolean optimizeLl1) throws Exception
	{
		Lexer lex = (Lexer) lexCtor.newInstance(CharStreams.fromString(input));
		lex.removeErrorListeners();
		CommonTokenStream tokens = new CommonTokenStream(lex);
		final Parser parser = (Parser) parseCtor.newInstance(tokens);
		parser.removeErrorListeners();
		parser.getInterpreter().optimize_ll1 = optimizeLl1;
		final StringBuilder trace = new StringBuilder();
		parser.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) {
				trace.append("T:").append(node.getText()).append('@').append(parser.getState()).append(';');
			}
			@Override public void visitErrorNode(ErrorNode node) {
				trace.append("E:").append(node.getText()).append('@').append(parser.getState()).append(';');
			}
			@Override public void enterEveryRule(ParserRuleContext ctx) {
				trace.append("IN:").append(ctx.getRuleIndex()).append('@').append(parser.getState()).append(';');
			}
			@Override public void exitEveryRule(ParserRuleContext ctx) {
				trace.append("OUT:").append(ctx.getRuleIndex()).append('@').append(parser.getState()).append(';');
			}
		});
		ParserRuleContext ctx = (ParserRuleContext) startRule.invoke(parser);
		return ctx.toStringTree(parser) + "|" + trace;
	}

	private static String parseTree(Constructor<?> lexCtor,
									Constructor<?> parseCtor,
									Method startRule,
									String input,
									PredictionMode mode,
									boolean optimizeLl1,
									boolean profile,
									boolean forceGlobal,
									ANTLRErrorStrategy customHandler) throws Exception
	{
		Lexer lex = (Lexer) lexCtor.newInstance(CharStreams.fromString(input));
		lex.removeErrorListeners();
		CommonTokenStream tokens = new CommonTokenStream(lex);
		Parser parser = (Parser) parseCtor.newInstance(tokens);
		parser.removeErrorListeners();
		if (profile) {
			parser.setProfile(true);
		}
		if (customHandler != null) {
			parser.setErrorHandler(customHandler);
		}
		parser.getInterpreter().setPredictionMode(mode);
		parser.getInterpreter().optimize_ll1 = optimizeLl1;
		parser.getInterpreter().force_global_context = forceGlobal;
		ParserRuleContext ctx = (ParserRuleContext) startRule.invoke(parser);
		return ctx.toStringTree(parser) + "|errs=" + parser.getNumberOfSyntaxErrors();
	}

	@Test
	public void testConservativeRejectionCases() throws Exception {
		// 1. Ambiguous shared operator token across two recursive alts
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e '+' e | e '+' '*' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 2. Direct external FOLLOW overlap
		assertFalse(generateParser(
			"grammar T;\n" +
			"s : e '+' EOF ;\n" +
			"e : e '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 3. Transitive nullable external FOLLOW overlap
		assertFalse(generateParser(
			"grammar T;\n" +
			"s : wrap '+' EOF ;\n" +
			"wrap : e | ;\n" +
			"e : e '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 4. More than 24 switch labels (> MAX_SWITCH_LABELS)
		StringBuilder big = new StringBuilder("grammar T;\ne : e ('t0'");
		for (int i = 1; i < 14; i++) {
			big.append("|'t").append(i).append("'");
		}
		big.append(") e | e ('t14'");
		for (int i = 15; i < 26; i++) {
			big.append("|'t").append(i).append("'");
		}
		big.append(") e | ID ;\nID : [a-z]+ ;\n");
		assertFalse(generateParser(big.toString()).contains("_precSwitch"));

		// 5. Single recursive alt (only 1 alt -> no multi-alt AltBlock)
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 6. Semantic predicate before first token of recursive alt
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e {true}? '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 7. Action before first token of recursive alt
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e {int x=1;} '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 8. Rule call as first element of recursive alt
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e op e | e '+' e | ID ;\n" +
			"op : '*' ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 9. Custom superClass disables direct precedence switch
		assertFalse(generateParser(
			"grammar T;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"e : e '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 10. User action referencing _p disables direct precedence switch
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e '*' e {int k = _p;} | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_precSwitch"));

		// 11. Parenthesized primary self-recursion ('x' e) creates rt.precedence == 0
		// self-loopback (outermostPrecedenceReturn); must NOT be skipped from external FOLLOW!
		String zeroPrecSelfGrammar =
			"grammar ZeroPrecSelf;\n" +
			"s : e EOF ;\n" +
			"e : ('x' e) | e '*' e | e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertFalse("rt.precedence == 0 self-loopback must disable _precSwitch",
			generateParser(zeroPrecSelfGrammar).contains("_precSwitch"));

		// Verify DiagnosticErrorListener + parse equivalence on zero-prec self-loopback grammar
		assertTrue(rawGenerateAndBuildRecognizer("ZeroPrecSelf.g4", zeroPrecSelfGrammar,
			"ZeroPrecSelfParser", "ZeroPrecSelfLexer", false));
		URLClassLoader zcl = new URLClassLoader(
			new URL[] { new File(tmpdir).toURI().toURL() },
			getClass().getClassLoader());
		try {
			Constructor<?> lexCtor = zcl.loadClass("ZeroPrecSelfLexer").getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<?> parseCtor = zcl.loadClass("ZeroPrecSelfParser").getConstructor(TokenStream.class);
			Method startRule = zcl.loadClass("ZeroPrecSelfParser").getMethod("s");
			Lexer lex = (Lexer) lexCtor.newInstance(CharStreams.fromString("x a + b * c"));
			CommonTokenStream cts = new CommonTokenStream(lex);
			Parser p = (Parser) parseCtor.newInstance(cts);
			p.removeErrorListeners();
			p.addErrorListener(new DiagnosticErrorListener(false));
			ParserRuleContext ctx = (ParserRuleContext) startRule.invoke(p);
			assertEquals("(s (e x (e (e a) + (e (e b) * (e c)))) <EOF>)", ctx.toStringTree(p));
		}
		finally {
			zcl.close();
		}

		// 12. Primary StarBlock before the precedence StarBlock must be skipped so the
		// true precedence StarBlock is still found and optimized soundly!
		String primaryStarGrammar =
			"grammar PrimStar;\n" +
			"e : ID* | e '*' e | e '+' e ;\n" +
			"ID : [a-z]+ ;\n";
		assertTrue("Precedence StarBlock after primary StarBlock should still optimize",
			generateParser(primaryStarGrammar).contains("_precSwitch"));

		// 13. StarBlock.PrecCase and DirectPrecSwitch lists are unmodifiable
		StarBlock.PrecCase pc = new StarBlock.PrecCase(Collections.singletonList("PLUS"), 1, 1);
		try {
			pc.tokenNames.add("MINUS");
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			// expected
		}
		StarBlock.DirectPrecSwitch dps = new StarBlock.DirectPrecSwitch(0, 1, 2, 3, Collections.singletonList(pc));
		try {
			dps.cases.add(pc);
			fail("Expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			// expected
		}
	}

	@Test
	public void testSyntheticOptimizerGuardsAndGraphHelpers() throws Exception {
		// Build a synthetic ATN covering every remaining branch of inspectUnambiguousPrefixPrec,
		// isDirectSelfLoopback, reachesOnlyRuleStopEpsilon, and computeExternalFollow.
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		RuleStartState r1Start = addState(atn, new RuleStartState(), 1);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r1Start.stopState = r1Stop;
		atn.ruleToStartState = new RuleStartState[] { r0Start, r1Start };
		atn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };

		// 1. inspectUnambiguousPrefixPrec: RuleStopState -> -1
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(r0Stop, atn));

		// 2. Dead state (0 transitions) -> -1
		BasicState dead = addState(atn, new BasicState(), 0);
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(dead, atn));

		// 3. Token edge with pathPrec <= 0 -> -1
		BasicState noPrec = addState(atn, new BasicState(), 0);
		noPrec.addTransition(new AtomTransition(r0Stop, 1));
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(noPrec, atn));

		// 4. PrecedencePredicateTransition with p <= 0 -> -1
		BasicState zeroPrec = addState(atn, new BasicState(), 0);
		BasicState tokAfter = addState(atn, new BasicState(), 0);
		tokAfter.addTransition(new AtomTransition(r0Stop, 1));
		zeroPrec.addTransition(new PrecedencePredicateTransition(tokAfter, 0));
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(zeroPrec, atn));

		// 5. Two conflicting nested precedence predicates (p=2 then p=3) -> -1
		BasicState nest1 = addState(atn, new BasicState(), 0);
		BasicState nest2 = addState(atn, new BasicState(), 0);
		nest1.addTransition(new PrecedencePredicateTransition(nest2, 2));
		nest2.addTransition(new PrecedencePredicateTransition(tokAfter, 3));
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(nest1, atn));

		// 6. Two parallel branches reaching token edges with different precedences (2 vs 3) -> -1
		BasicState fork = addState(atn, new BasicState(), 0);
		BasicState b1 = addState(atn, new BasicState(), 0);
		BasicState b2 = addState(atn, new BasicState(), 0);
		b1.addTransition(new AtomTransition(r0Stop, 1));
		b2.addTransition(new AtomTransition(r0Stop, 2));
		fork.addTransition(new PrecedencePredicateTransition(b1, 2));
		fork.addTransition(new PrecedencePredicateTransition(b2, 3));
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(fork, atn));

		// 7. Non-epsilon/non-prec transition (PredicateTransition) -> -1
		BasicState predSt = addState(atn, new BasicState(), 0);
		predSt.addTransition(new PredicateTransition(tokAfter, 0, 0, false));
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(predSt, atn));

		// 8. Pure epsilon cycle with no token edge -> -1 (also tests visited bitset skip)
		BasicState cycA = addState(atn, new BasicState(), 0);
		BasicState cycB = addState(atn, new BasicState(), 0);
		cycA.addTransition(new EpsilonTransition(cycB));
		cycB.addTransition(new EpsilonTransition(cycA));
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(cycA, atn));

		// 9. Valid diamond with same prec=4 (revisited seenWithPrec + same requiredPrec) -> 4
		BasicState dStart = addState(atn, new BasicState(), 0);
		BasicState dMid1 = addState(atn, new BasicState(), 0);
		BasicState dMid2 = addState(atn, new BasicState(), 0);
		BasicState dJoin = addState(atn, new BasicState(), 0);
		dJoin.addTransition(new AtomTransition(r0Stop, 1));
		dStart.addTransition(new PrecedencePredicateTransition(dMid1, 4));
		dStart.addTransition(new PrecedencePredicateTransition(dMid2, 4));
		dMid1.addTransition(new PrecedencePredicateTransition(dJoin, 4)); // redundant same prec
		dMid2.addTransition(new EpsilonTransition(dJoin));
		assertEquals(4, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(dStart, atn));

		// 9b. Converging diamond with DISTINCT precedences (PrecPred(2) -> M and PrecPred(3) -> M) -> -1!
		BasicState convStart = addState(atn, new BasicState(), 0);
		BasicState convJoin = addState(atn, new BasicState(), 0);
		convJoin.addTransition(new AtomTransition(r0Stop, 1));
		convStart.addTransition(new PrecedencePredicateTransition(convJoin, 2));
		convStart.addTransition(new PrecedencePredicateTransition(convJoin, 3));
		assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(convStart, atn));

		// 10. isDirectSelfLoopback: all branches
		StarLoopEntryState loopEntry = addState(atn, new StarLoopEntryState(), 0);
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(r0Stop, loopEntry, atn));
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(dead, loopEntry, atn));
		BasicState nonEpsLoop = addState(atn, new BasicState(), 0);
		nonEpsLoop.addTransition(new AtomTransition(loopEntry, 1));
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(nonEpsLoop, loopEntry, atn));
		BasicState actLoop = addState(atn, new BasicState(), 0);
		BasicState actMid = addState(atn, new BasicState(), 0);
		actLoop.addTransition(new ActionTransition(actMid, 0, 0, false));
		actLoop.addTransition(new EpsilonTransition(actMid)); // tests already-visited skip
		actMid.addTransition(new EpsilonTransition(loopEntry));
		assertTrue(JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(actLoop, loopEntry, atn));
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(cycA, loopEntry, atn));

		// 11. isDirectRuleStopLoopEnd & reachesOnlyTargetPureEpsilon: all branches
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(dead));
		LoopEndState badLoopEnd = addState(atn, new LoopEndState(), 0);
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(badLoopEnd)); // 0 transitions
		badLoopEnd.addTransition(new AtomTransition(r0Stop, 1));
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(badLoopEnd)); // non-epsilon
		LoopEndState badTargetLoopEnd = addState(atn, new LoopEndState(), 0);
		badTargetLoopEnd.epsilonOnlyTransitions = true;
		badTargetLoopEnd.addTransition(new EpsilonTransition(dead));
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(badTargetLoopEnd)); // target not RuleStopState
		LoopEndState goodLoopEnd = addState(atn, new LoopEndState(), 0);
		goodLoopEnd.epsilonOnlyTransitions = true;
		goodLoopEnd.addTransition(new EpsilonTransition(r0Stop));
		assertTrue(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(goodLoopEnd));

		assertFalse(JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(dead, r0Stop, atn));
		assertFalse(JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(r0Stop, dead, atn));
		assertFalse(JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(nonEpsLoop, loopEntry, atn));
		assertFalse(JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(cycA, loopEntry, atn));
		BasicState epsMid1 = addState(atn, new BasicState(), 0);
		BasicState epsMid2 = addState(atn, new BasicState(), 0);
		epsMid1.addTransition(new EpsilonTransition(epsMid2));
		epsMid1.addTransition(new EpsilonTransition(epsMid2)); // already-visited skip
		epsMid2.addTransition(new EpsilonTransition(loopEntry));
		assertTrue(JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(epsMid1, loopEntry, atn));

		// 12. computeExternalFollow with null ATN state slot + non-nullable, nullable,
		// positive-prec self-loopback (skipped), and zero-prec self-loopback (kept!)
		atn.states.add(null);
		BasicState callSite1 = addState(atn, new BasicState(), 1);
		BasicState follow1 = addState(atn, new BasicState(), 1);
		follow1.addTransition(new AtomTransition(r1Stop, 5));
		callSite1.addTransition(new RuleTransition(r0Start, 0, 0, follow1));
		// Second nullable call from rule 1 (exercises visitedRule[1] already true)
		BasicState callSite2 = addState(atn, new BasicState(), 1);
		BasicState follow2 = addState(atn, new BasicState(), 1);
		follow2.addTransition(new EpsilonTransition(r1Stop));
		callSite2.addTransition(new RuleTransition(r0Start, 0, 0, follow2));
		// Positive-precedence direct self-loopback call from rule 0 (skipped!)
		BasicState selfCallPos = addState(atn, new BasicState(), 0);
		selfCallPos.addTransition(new RuleTransition(r0Start, 0, 2, actLoop));
		// Zero-precedence self-loopback call from rule 0 (NOT skipped!)
		BasicState selfCallZero = addState(atn, new BasicState(), 0);
		BasicState zeroFollow = addState(atn, new BasicState(), 0);
		zeroFollow.addTransition(new AtomTransition(loopEntry, 6));
		selfCallZero.addTransition(new RuleTransition(r0Start, 0, 0, zeroFollow));
		Grammar g = new Grammar("grammar G; a : 'x' ; b : a ;");
		Rule rule0 = g.getRule("a");
		IntervalSet ext = JavaPrecedenceSwitchOptimizer.computeExternalFollow(atn, rule0, loopEntry, new LL1Analyzer(atn));
		assertTrue(ext.contains(5));
		assertTrue(ext.contains(6));
		assertFalse(ext.contains(-2));

		// 13. optimize() early structural guard branches on synthetic LeftRecursiveRuleFunction
		Grammar lrG = new Grammar("grammar L; e : e '*' e | e '+' e | ID ; ID : [a-z]+ ;");
		CodeGenerator cg = new CodeGenerator(lrG);
		ParserFactory pf = new ParserFactory(cg);
		pf.setController(new OutputModelController(pf));
		LL1Analyzer lrLl1 = new LL1Analyzer(lrG.atn);
		// Build a real LeftRecursiveRuleFunction and mutate guard fields to hit each early return cleanly
		LeftRecursiveRuleFunction fn = new LeftRecursiveRuleFunction(pf, (org.antlr.v4.tool.LeftRecursiveRule) lrG.getRule("e"));
		fn.code = null;
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);

		fn.code = Collections.<SrcOp>emptyList();
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);

		fn.code = Collections.<SrcOp>singletonList(new SrcOp(pf) {});
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);

		CodeBlockForOuterMostAlt emptyOuter = new CodeBlockForOuterMostAlt(pf, lrG.getRule("e").alt[1]);
		emptyOuter.ops = null;
		fn.code = Collections.<SrcOp>singletonList(emptyOuter);
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);

		emptyOuter.ops = Collections.<SrcOp>emptyList();
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);

		// StarBlock with non-greedy (continueAlt == 2) / label / preamble / non-2 transitions / wrong ruleIndex / non-LoopEndState
		StarLoopEntryState slState = new StarLoopEntryState();
		slState.stateNumber = 0;
		slState.ruleIndex = lrG.getRule("e").index;
		slState.loopBackState = new org.antlr.v4.runtime.atn.StarLoopbackState();
		slState.loopBackState.stateNumber = 1;
		GrammarAST starAst = new GrammarAST(1);
		starAst.atnState = slState;
		CodeBlockForAlt cba = new CodeBlockForAlt(pf);
		StarBlock sb = new StarBlock(pf, starAst, Collections.singletonList(cba));
		emptyOuter.ops = Collections.<SrcOp>singletonList(sb);

		// Non-greedy StarBlock (continueAlt == 2)
		StarLoopEntryState ngState = new StarLoopEntryState();
		ngState.stateNumber = 0;
		ngState.nonGreedy = true;
		ngState.loopBackState = slState.loopBackState;
		GrammarAST ngAst = new GrammarAST(1);
		ngAst.atnState = ngState;
		StarBlock ngSb = new StarBlock(pf, ngAst, Collections.singletonList(cba));
		emptyOuter.ops = Collections.<SrcOp>singletonList(ngSb);
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);
		emptyOuter.ops = Collections.<SrcOp>singletonList(sb);

		sb.label = new org.antlr.v4.codegen.model.decl.Decl(pf, "lbl", "int lbl");
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);
		sb.label = null;

		sb.preamble = Collections.<SrcOp>singletonList(new SrcOp(pf) {});
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);
		sb.preamble = null;

		sb.alts = Arrays.asList(cba, cba);
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);
		sb.alts = Collections.singletonList(cba);

		slState.ruleIndex = 99;
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);
		slState.ruleIndex = lrG.getRule("e").index;

		slState.nonGreedy = true;
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);
		slState.nonGreedy = false;

		// 0 transitions != 2
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);

		// 2 transitions where exit is not a direct LoopEndState -> RuleStopState
		slState.addTransition(new EpsilonTransition(dead));
		slState.addTransition(new EpsilonTransition(dead));
		assertNotOptimized(fn, lrG, cg.getTarget(), lrLl1);

		// Wire exit to goodLoopEnd (LoopEndState -> r0Stop) via synthetic ATN
		slState.setTransition(1, new EpsilonTransition(goodLoopEnd));
		ATN origAtn = lrG.atn;
		try {
			lrG.atn = atn;
			LL1Analyzer synLl1 = new LL1Analyzer(atn);
			cba.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<org.antlr.v4.codegen.model.decl.Decl>();
			cba.locals.add(new org.antlr.v4.codegen.model.decl.Decl(pf, "x", "int x"));
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			cba.locals = null;

			cba.preamble = Collections.<SrcOp>singletonList(new SrcOp(pf) {});
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			cba.preamble = null;

			cba.ops = null;
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);

			cba.ops = Collections.<SrcOp>singletonList(new SrcOp(pf) {});
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);

			// Inner AltBlock with guards: deferredRule, deferredLeftRecRule, label, preamble, <2 alts, bad transition count, decision < 0, non-epsilon entry
			BasicBlockStartState bbs = addState(atn, new BasicBlockStartState(), 0);
			bbs.decision = 0;
			GrammarAST altAst = new GrammarAST(1);
			altAst.atnState = bbs;
			List<CodeBlockForAlt> twoAlts = Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf));
			AltBlock inner = new AltBlock(pf, altAst, twoAlts);
			cba.ops = Collections.<SrcOp>singletonList(inner);

			inner.deferredRule = new org.antlr.v4.codegen.model.RuleFunction(pf, lrG.getRule("e"));
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			inner.deferredRule = null;

			inner.deferredLeftRecRule = fn;
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			inner.deferredLeftRecRule = null;

			inner.label = new org.antlr.v4.codegen.model.decl.Decl(pf, "l", "int l");
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			inner.label = null;

			inner.preamble = Collections.<SrcOp>singletonList(new SrcOp(pf) {});
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			inner.preamble = null;

			inner.alts = Collections.singletonList(new CodeBlockForAlt(pf));
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			inner.alts = twoAlts;

			// 0 transitions != 2
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);

			// 2 transitions, decision < 0
			bbs.addTransition(new EpsilonTransition(dead));
			bbs.addTransition(new EpsilonTransition(dead));
			inner.decision = -1;
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
			inner.decision = 0;

			// starState.transition(0).target is dead (does not reach innerState via pure epsilon)
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);

			// Wire starState.transition(0) to bbs -> reachesOnlyTargetPureEpsilon passes, then nullable/empty first set rejects
			slState.setTransition(0, new EpsilonTransition(bbs));
			assertNotOptimized(fn, lrG, cg.getTarget(), synLl1);
		}
		finally {
			lrG.atn = origAtn;
		}
	}

	private static void assertNotOptimized(LeftRecursiveRuleFunction fn, Grammar g, Target target, LL1Analyzer ll1) {
		fn.directPrecSwitch = null;
		JavaPrecedenceSwitchOptimizer.optimize(fn, g, target, ll1);
		assertNull(fn.directPrecSwitch);
	}

	private static <T extends ATNState> T addState(ATN atn, T st, int ruleIdx) {
		st.ruleIndex = ruleIdx;
		atn.addState(st);
		return st;
	}
}
