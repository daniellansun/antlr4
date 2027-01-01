/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AtnConflictWitnessFinder;
import org.antlr.v4.analysis.ConflictWitnessVerifier;
import org.antlr.v4.analysis.MinDerivationTable;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenFactory;
import org.antlr.v4.runtime.TokenSource;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Final Iteration 5 headless coverage for {@link Interpreter}, {@link TestRig},
 * and remaining {@code analysis} tail branches
 * ({@code DirectLeftRecursiveRuleAnalyzer}, {@code AtnConflictWitnessFinder},
 * {@code ConflictWitnessVerifier}).
 */
public class TestCovToolCoreGuiCliAndAnalysisFinal {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	/** Minimal Token implementation that is NOT a CommonToken (tests Interpreter L355-359). */
	private static final class CustomNonCommonToken implements Token {
		@Override public String getText() { return "custom"; }
		@Override public int getType() { return 1; }
		@Override public int getLine() { return 1; }
		@Override public int getCharPositionInLine() { return 0; }
		@Override public int getChannel() { return Token.DEFAULT_CHANNEL; }
		@Override public int getTokenIndex() { return 0; }
		@Override public int getStartIndex() { return 0; }
		@Override public int getStopIndex() { return 5; }
		@Override public TokenSource getTokenSource() { return null; }
		@Override public CharStream getInputStream() { return null; }
		@Override public String toString() { return "<CustomTok>"; }
	}

	/** Minimal in-memory Lexer + Parser pair for headless TestRig.process verification. */
	public static final class MiniRigLexer extends Lexer {
		private static final ATN MINI_ATN = new ATN(ATNType.LEXER, 128);
		public MiniRigLexer(CharStream input) {
			super(input);
			_interp = new LexerATNSimulator(this, MINI_ATN);
		}
		@Override public String[] getRuleNames() { return new String[] { "A" }; }
		@Override public String getGrammarFileName() { return "MiniRig.g4"; }
		@Override public ATN getATN() { return MINI_ATN; }
		@Override public Token nextToken() {
			if (_input.LA(1) == CharStream.EOF) {
				return new org.antlr.v4.runtime.CommonToken(Token.EOF, "<EOF>");
			}
			_input.consume();
			return new org.antlr.v4.runtime.CommonToken(1, "a");
		}
	}

	public static final class MiniRigParser extends Parser {
		private static final ATN MINI_ATN = new ATN(ATNType.PARSER, 2);
		static {
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0;
			rs.stopState = stop;
			MINI_ATN.addState(rs); MINI_ATN.addState(stop);
			MINI_ATN.ruleToStartState = new RuleStartState[] { rs };
			MINI_ATN.ruleToStopState = new RuleStopState[] { stop };
		}
		public MiniRigParser(TokenStream input) {
			super(input);
			_interp = new ParserATNSimulator(this, MINI_ATN);
		}
		@Override public String[] getRuleNames() { return new String[] { "s" }; }
		@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "'a'" }; }
		@Override public String getGrammarFileName() { return "MiniRig.g4"; }
		@Override public ATN getATN() { return MINI_ATN; }
		@Override public Vocabulary getVocabulary() {
			return new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" });
		}
		public static final class SContext extends ParserRuleContext {
			SContext() { super(null, 0); }
			@Override public int getRuleIndex() { return 0; }
		}
		public ParserRuleContext s() {
			ParserRuleContext ctx = new SContext();
			ctx.addChild(new org.antlr.v4.runtime.tree.TerminalNodeImpl(_input.LT(1)));
			return ctx;
		}
	}

	@Test
	public void testInterpreterAndTestRigHeadlessCliPaths() throws Exception {
		// 1. Interpreter:
		//    - createDiagnosticListener().info(msg) hits L309-310
		//    - printTokens with a non-CommonToken hits L355-359
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		PrintStream psOut = new PrintStream(outBuf, true, "UTF-8");
		PrintStream psErr = new PrintStream(errBuf, true, "UTF-8");
		Interpreter interp = new Interpreter(new String[0], psOut, psErr);
		assertNull("no grammar args must return null ParseInfo", interp.interp());

		Method createListM = Interpreter.class.getDeclaredMethod("createDiagnosticListener", Tool.class);
		createListM.setAccessible(true);
		ANTLRToolListener diag = (ANTLRToolListener) createListM.invoke(interp, new Tool());
		diag.info("diag-info-line");
		assertTrue(outBuf.toString("UTF-8").contains("diag-info-line"));

		// printTokens with non-CommonToken inside CommonTokenStream
		CommonTokenStream customCts = new CommonTokenStream(new TokenSource() {
			private boolean emitted;
			@Override public Token nextToken() {
				if (!emitted) {
					emitted = true;
					return new CustomNonCommonToken();
				}
				return new org.antlr.v4.runtime.CommonToken(Token.EOF, "<EOF>");
			}
			@Override public int getLine() { return 1; }
			@Override public int getCharPositionInLine() { return 0; }
			@Override public CharStream getInputStream() { return null; }
			@Override public String getSourceName() { return "custom"; }
			@Override public void setTokenFactory(TokenFactory factory) { }
			@Override public TokenFactory getTokenFactory() { return null; }
		});
		customCts.fill();
		Method printToksM = Interpreter.class.getDeclaredMethod(
			"printTokens", CommonTokenStream.class, org.antlr.v4.runtime.LexerInterpreter.class);
		printToksM.setAccessible(true);
		printToksM.invoke(interp, customCts, null);
		assertTrue(outBuf.toString("UTF-8").contains("<CustomTok>"));

		// 2. TestRig.process headless coverage: -diagnostics, -SLL, -tree, and missing startRuleName (L344-375)
		ToolTestSupport.StdCapture cap = new ToolTestSupport.StdCapture();
		try {
			TestRig rigOk = new TestRig(new String[] {
				"MiniRig", "s", "-diagnostics", "-SLL", "-tree"
			});
			MiniRigLexer lex = new MiniRigLexer(CharStreams.fromString("a"));
			MiniRigParser par = new MiniRigParser(new CommonTokenStream(lex));
			rigOk.process(lex, MiniRigParser.class, par, CharStreams.fromString("a"));

			// Also run with non-existent startRuleName to hit NoSuchMethodException catch (L374-375)
			TestRig rigMissing = new TestRig(new String[] { "MiniRig", "noSuchStartRule" });
			MiniRigLexer lex2 = new MiniRigLexer(CharStreams.fromString("a"));
			MiniRigParser par2 = new MiniRigParser(new CommonTokenStream(lex2));
			rigMissing.process(lex2, MiniRigParser.class, par2, CharStreams.fromString("a"));
		}
		finally {
			cap.close();
		}
		assertTrue("expected parse tree output from -tree", cap.out().contains("(s a)"));
		assertTrue("expected NoSuchMethodException message on stderr", cap.err().contains("No method for rule noSuchStartRule"));
	}

	private static boolean hasSystemFontMetrics() {
		try {
			new SystemFontMetrics("Dialog");
			return true;
		}
		catch (Throwable unavailable) {
			return false;
		}
	}

	@Test
	public void testTestRigPostScriptOutput() throws Exception {
		Assume.assumeTrue("requires JVM fontconfig metrics for PostScript rendering", hasSystemFontMetrics());
		File psFile = new File(tmp.getRoot(), "rig_tree.ps");
		ToolTestSupport.StdCapture cap = new ToolTestSupport.StdCapture();
		try {
			TestRig rigPs = new TestRig(new String[] {
				"MiniRig", "s", "-ps", psFile.getAbsolutePath()
			});
			MiniRigLexer lex = new MiniRigLexer(CharStreams.fromString("a"));
			MiniRigParser par = new MiniRigParser(new CommonTokenStream(lex));
			rigPs.process(lex, MiniRigParser.class, par, CharStreams.fromString("a"));
		}
		finally {
			cap.close();
		}
		assertTrue("PostScript output must be generated by -ps", psFile.isFile() && psFile.length() > 0);
	}

	@Test
	public void testAnalysisNullTokenStreamConfigExplosionAndVerifierCatches() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. DirectLeftRecursiveRuleAnalyzer null tokenStream -> NPE (L90-91 -> 0 L_miss!)
		Grammar gLr = tool.createGrammar(tool.parse("NullTs.g4", new ANTLRStringStream("grammar NullTs; e : e '+' e | 'a' ;")));
		gLr.fileName = "NullTs.g4";
		RuleAST lrRule = (RuleAST) gLr.ast.getFirstDescendantWithType(ANTLRParser.RULE);
		Grammar gNullTs = tool.createGrammar(tool.parse("NullTs2.g4", new ANTLRStringStream("grammar NullTs2; e : 'a' ;")));
		Field tsField = Grammar.class.getDeclaredField("tokenStream");
		tsField.setAccessible(true);
		tsField.set(gNullTs, null);
		RuleAST detachedRule = new RuleAST(ANTLRParser.RULE);
		detachedRule.g = gNullTs;
		Class<?> dlraCls = Class.forName("org.antlr.v4.analysis.DirectLeftRecursiveRuleAnalyzer");
		Constructor<?> dlraCtor = dlraCls.getDeclaredConstructor(
			org.antlr.v4.tool.ast.GrammarAST.class, Tool.class, String.class);
		dlraCtor.setAccessible(true);
		try {
			dlraCtor.newInstance(detachedRule, tool, "e");
			fail("expected NullPointerException when grammar.tokenStream == null");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof NullPointerException);
			assertTrue(expected.getCause().getMessage().contains("token stream"));
		}
		assertNotNull(lrRule);

		// 2. AtnConflictWitnessFinder config-explosion cap (> MAX_CONFIGS_PER_BFS_STATE = 256 -> L240-241)
		Grammar gBlow = tool.createGrammar(tool.parse("Blow.g4", new ANTLRStringStream("grammar Blow; s : 'a' | 'a' ;")));
		gBlow.fileName = "Blow.g4";
		tool.process(gBlow, false);
		BasicBlockStartState blowDec = new BasicBlockStartState();
		blowDec.ruleIndex = 0; blowDec.decision = gBlow.atn.decisionToState.size();
		gBlow.atn.addState(blowDec);
		BasicState fork = new BasicState(); fork.ruleIndex = 0;
		gBlow.atn.addState(fork);
		blowDec.addTransition(new EpsilonTransition(fork));
		blowDec.addTransition(new EpsilonTransition(gBlow.atn.ruleToStopState[0]));
		// 270 distinct epsilon-reachable states from fork pushes startSet.size() > 256 (L240-241!)
		for (int i = 0; i < 270; i++) {
			BasicState leaf = new BasicState(); leaf.ruleIndex = 0;
			gBlow.atn.addState(leaf);
			fork.addTransition(new EpsilonTransition(leaf));
			leaf.addTransition(new AtomTransition(gBlow.atn.ruleToStopState[0], 1));
		}
		gBlow.atn.decisionToState.add(blowDec);
		List<AtnConflictWitnessFinder.CandidateWitness> blowCands =
			AtnConflictWitnessFinder.findCandidates(gBlow, MinDerivationTable.build(gBlow));
		assertNotNull(blowCands);

		// 3. ConflictWitnessVerifier:
		//    - isLexerRealizable RuntimeException catch (L257-258): corrupted implicitLexer.atn throws NPE -> returns false
		//    - confirmDualParseTrees RuntimeException catch (L390-391): invalid startRuleIndex throws -> returns null
		//    - replay budget exhaustion (L297-298): loop rule with 4,000 tokens
		Grammar gComb = tool.createGrammar(tool.parse("VerComb.g4", new ANTLRStringStream(
			"grammar VerComb; s : 'a' | 'a' ; loop : ('a' | 'b')* ;")));
		gComb.fileName = "VerComb.g4";
		tool.process(gComb, false);

		Method realM = ConflictWitnessVerifier.class.getDeclaredMethod("isLexerRealizable", Grammar.class, int[].class);
		realM.setAccessible(true);
		Grammar gBrokenLex = tool.createGrammar(tool.parse("BrkLex.g4", new ANTLRStringStream("grammar BrkLex; s : 'a' ;")));
		gBrokenLex.fileName = "BrkLex.g4";
		tool.process(gBrokenLex, false);
		gBrokenLex.implicitLexer.atn = null;
		assertEquals(Boolean.FALSE, realM.invoke(null, gBrokenLex, new int[] { 1 }));

		Method confirmM = ConflictWitnessVerifier.class.getDeclaredMethod(
			"confirmDualParseTrees",
			Grammar.class, ATN.class, int[].class, int.class,
			org.antlr.v4.semantics.GrammarPredicateAllowList.class, java.util.Map.class, boolean[].class);
		confirmM.setAccessible(true);
		boolean[] unallowed = new boolean[1];
		assertNull(confirmM.invoke(null, gComb, gComb.atn, new int[] { 1 }, 999, null, Collections.emptyMap(), unallowed));

		// Trigger replay budget exhaustion (L297-298) via 4,000-token witness on 'loop'
		int tokA = gComb.getTokenType("'a'");
		int[] longW = new int[4000];
		java.util.Arrays.fill(longW, tokA);
		Method replayM = ConflictWitnessVerifier.class.getDeclaredMethod(
			"replay",
			Grammar.class, ATN.class, CommonTokenStream.class, int.class, int.class,
			org.antlr.v4.runtime.atn.PredictionMode.class,
			org.antlr.v4.semantics.GrammarPredicateAllowList.class, java.util.Map.class);
		replayM.setAccessible(true);
		CommonTokenStream longCts = org.antlr.v4.analysis.WitnessSentenceBuilder.toTokenStream(gComb, longW);
		Object outcome = replayM.invoke(null, gComb, gComb.atn, longCts, gComb.getRule("loop").index, 0,
			org.antlr.v4.runtime.atn.PredictionMode.LL,
			org.antlr.v4.semantics.GrammarPredicateAllowList.forGrammar(gComb),
			Collections.emptyMap());
		assertNotNull(outcome);
	}
}
