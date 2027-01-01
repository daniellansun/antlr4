/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AtnConflictWitnessFinder;
import org.antlr.v4.analysis.ConflictWitnessVerifier;
import org.antlr.v4.analysis.MinDerivationTable;
import org.antlr.v4.analysis.WitnessSentenceBuilder;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.gui.TestRig;
import org.antlr.v4.misc.Graph;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.semantics.GrammarPredicateAllowList;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.antlr.v4.unicode.UnicodeData;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 final handwritten sweep covering single-line and branch tails across
 * {@code tool}, {@code automata}, {@code analysis}, {@code misc}, {@code unicode},
 * and {@code gui}.
 */
public class TestCovToolCoreHandwrittenSweepFinal {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testCoreModelAstAndPipelineSingleLineSweeps() throws Exception {
		// 1. GrammarAST.deleteChild returning false (L253 -> 0L)
		GrammarAST parent = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		GrammarAST child = new GrammarAST(new CommonToken(ANTLRParser.ID, "a"));
		GrammarAST stranger = new GrammarAST(new CommonToken(ANTLRParser.ID, "b"));
		parent.addChild(child);
		assertFalse(parent.deleteChild(stranger));
		assertTrue(parent.deleteChild(child));

		// 2. ANTLRMessage.getArgs with null args (L105 -> 0L)
		ANTLRMessage nullArgsMsg = new ANTLRMessage(ErrorType.INTERNAL_ERROR, (Throwable) null, null, (Object[]) null);
		assertEquals(0, nullArgsMsg.getArgs().length);

		// 3. Rule.setCaseInsensitive (L197-198 -> 0L)
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("Sw1.g4", new ANTLRStringStream(
			"grammar Sw1; s : 'a' ;")));
		g.fileName = "Sw1.g4";
		tool.process(g, false);
		org.antlr.v4.tool.Rule r = g.getRule("s");
		assertNotNull(r);
		r.setCaseInsensitive(true);
		assertTrue(r.isCaseInsensitive());
		r.setCaseInsensitive(false);
		assertFalse(r.isCaseInsensitive());

		// 4. GrammarASTWithOptions.getOptionString on ActionAST (L86 -> 0L)
		TerminalAST optNode = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		optNode.setOption("fail", new ActionAST(new CommonToken(ANTLRParser.ACTION, "{msg}")));
		assertEquals("{msg}", optNode.getOptionString("fail"));

		// 5. Empty token stream for allow-list guard checks
		CommonTokenStream emptyCts = new CommonTokenStream(
			new ListTokenSource(Collections.<org.antlr.v4.runtime.Token>emptyList()));

		// 6. Graph.sort on empty graph (L107 -> 0L)
		assertTrue(new Graph<String>().sort().isEmpty());

		// 7. UnicodeData.getPropertyCodePoints null & empty (L135 -> 0L)
		assertNull(UnicodeData.getPropertyCodePoints(null));
		assertNull(UnicodeData.getPropertyCodePoints(""));

		// 8. GrammarPredicateAllowList null arguments (L100 -> 0L)
		GrammarPredicateAllowList allowList = GrammarPredicateAllowList.forGrammar(g);
		assertNull(allowList.evaluate(null, emptyCts));
		assertNull(allowList.evaluate("true", null));

		// 9. ScopeParser.parseTypedArgList with missing name (emits error, empty dict)
		ErrorQueue spEq = new ErrorQueue();
		Tool spTool = ToolTestSupport.newQuietTool(spEq);
		Grammar spG = spTool.createGrammar(spTool.parse("Sp.g4", new ANTLRStringStream("grammar Sp; s : 'a' ;")));
		AttributeDict parsedDict = ScopeParser.parseTypedArgList(null, ": int", spG);
		assertEquals(0, parsedDict.size());
		assertFalse(spEq.errors.isEmpty());

		// 10. Grammar null ast / null regionMap (L1246, L1368) & GrammarRootAST null tokenStream guard
		org.antlr.runtime.CommonTokenStream dummyV3Stream = new org.antlr.runtime.CommonTokenStream();
		try {
			new GrammarRootAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), null);
			fail("expected NullPointerException for null tokenStream");
		}
		catch (NullPointerException expected) {
			assertTrue(expected.getMessage().contains("tokenStream"));
		}

		Grammar savedAstG = tool.createGrammar(tool.parse("Sw2.g4", new ANTLRStringStream("grammar Sw2; s : 'a' ;")));
		savedAstG.ast = null;
		assertNull(savedAstG.getTokenStream());
		assertNull(savedAstG.getStateToGrammarRegion(0));

		// 11. DirectBlockSetTransformer.transformNode(g, null, null) (L50 -> 0L)
		Method txNode = DirectBlockSetTransformer.class.getDeclaredMethod(
			"transformNode", Grammar.class, GrammarAST.class, String.class);
		txNode.setAccessible(true);
		txNode.invoke(null, g, null, null);

		// 12. ToolOptionDispatcher.sortGrammarByTokenVocab with missing/error grammar files (L271, L277 -> 0L!)
		File badFile = tmp.newFile("BadSort.g4");
		Files.write(badFile.toPath(), "grammar BadSort; s : @@@ ;".getBytes(StandardCharsets.UTF_8));
		ErrorQueue sortEq = new ErrorQueue();
		Tool sortTool = ToolTestSupport.newQuietTool(sortEq);
		Class<?> todCls = Class.forName("org.antlr.v4.ToolOptionDispatcher");
		Method sortM = todCls.getDeclaredMethod("sortGrammarByTokenVocab", Tool.class, List.class);
		sortM.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<String> sorted = (List<String>) sortM.invoke(null, sortTool,
			Arrays.asList(new File(tmp.getRoot(), "Missing.g4").getAbsolutePath(), badFile.getAbsolutePath()));
		assertTrue(sorted.isEmpty());

		// 13. GrammarTransformPipeline import with null option value (L457 -> 0L!)
		Grammar rootG = tool.createGrammar(tool.parse("RootOpt.g4", new ANTLRStringStream(
			"grammar RootOpt; options { superClass=Object; } s : 'a' ;")));
		Grammar impG = tool.createGrammar(tool.parse("ImpOpt.g4", new ANTLRStringStream(
			"grammar ImpOpt; options { superClass=Object; } t : 'b' ;")));
		impG.ast.setOption("nullOpt", null);
		rootG.importedGrammars = Collections.singletonList(impG);
		new GrammarTransformPipeline(rootG, tool).integrateImportedGrammars(rootG);
		assertEquals(0, eq.errors.size());

		// 14. DirectAltLabelExtractor & DirectRuleIssueChecker fallback getErrorManager (L145, L193 -> 0L!)
		GrammarRootAST brokenAst = new GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), dummyV3Stream);
		brokenAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";")));
		Class<?> altCollCls = Class.forName("org.antlr.v4.tool.DirectAltLabelExtractor$LegacyStringLiteralFallback");
		Method altCollM = altCollCls.getDeclaredMethod("collect", GrammarRootAST.class, ErrorManager.class);
		altCollM.setAccessible(true);
		ErrorQueue fbEq = new ErrorQueue();
		Tool fbTool = ToolTestSupport.newQuietTool(fbEq);
		Class<?> ruleChkCls = Class.forName("org.antlr.v4.DirectRuleIssueChecker$LegacyFallback");
		Method ruleChkM = ruleChkCls.getDeclaredMethod("check", Grammar.class, Map.class, ErrorManager.class);
		ruleChkM.setAccessible(true);
		Grammar brokenG = tool.createGrammar(tool.parse("Brk.g4", new ANTLRStringStream("grammar Brk; s : 'a' ;")));
		brokenG.ast = brokenAst;
		try (ToolTestSupport.StdCapture cap = ToolTestSupport.captureStd()) {
			assertNotNull(altCollM.invoke(null, brokenAst, fbTool.errMgr));
			assertNotNull(ruleChkM.invoke(null, brokenG, Collections.<String, RuleAST>emptyMap(), fbTool.errMgr));
			assertTrue("expected GrammarTreeVisitor error diagnostics", cap.err().contains("mismatched tree node"));
		}
	}

	@Test
	public void testAutomataSandboxExpanderAnalysisAndGuiFinal() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. LexerATNFactory.containsOutOfRangeExtendedEscape loop exit (L445 -> 0L!)
		Method extEscM = LexerATNFactory.class.getDeclaredMethod("containsOutOfRangeExtendedEscape", String.class);
		extEscM.setAccessible(true);
		assertEquals(Boolean.FALSE, extEscM.invoke(null, "\\u{41}"));
		assertEquals(Boolean.FALSE, extEscM.invoke(null, "\\u{ZZZZ}"));
		assertEquals(Boolean.TRUE, extEscM.invoke(null, "\\u{110000}"));

		// 2. ParserATNFactory getTokenType on lexer grammar (L335) & connectElements null guard (L614)
		LexerGrammar lg = new LexerGrammar("lexer grammar LexPaf; A : 'a' ;");
		ParserATNFactory lexPaf = new ParserATNFactory(lg);
		lexPaf.setCurrentRuleName("A");
		TerminalAST chAst = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		assertNotNull(lexPaf.set(chAst, Collections.<GrammarAST>singletonList(chAst), false));
		ParserATNFactory.Handle h1 = lexPaf.epsilon(chAst);
		ParserATNFactory.Handle h2 = lexPaf.epsilon(chAst);
		assertNotNull(lexPaf.alt(Arrays.asList(h1, null, h2)));

		// 3. NioSandboxSupport: symlink escape (L77) & resolveUnjailed (L122)
		Path sandbox = tmp.newFolder("sbx").toPath();
		Path outsideDir = tmp.newFolder("outside").toPath();
		Path outsideFile = outsideDir.resolve("secret.txt");
		Files.write(outsideFile, "x".getBytes(StandardCharsets.UTF_8));
		Path insideLink = sandbox.resolve("escapeLink");
		boolean symlinkCreated = false;
		try {
			Files.createSymbolicLink(insideLink, outsideFile);
			symlinkCreated = true;
		}
		catch (UnsupportedOperationException | java.io.IOException ignored) {
			// Host filesystem or OS policy does not permit symbolic links
		}
		if (symlinkCreated) {
			Path sandboxReal = sandbox.toRealPath();
			try {
				NioSandboxSupport.resolveChrooted(sandbox, sandboxReal, "/", "/escapeLink", false, false);
				fail("expected AccessDeniedException for escaping symlink");
			}
			catch (AccessDeniedException expected) {
				assertTrue(expected.getMessage().contains("escapes"));
			}
		}
		assertEquals(".", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), null, ""));
		assertEquals(".", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), "", ""));
		assertEquals("/base", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), "/base", ""));

		// 4. ParameterizedRuleExpander with -DstdMacros=true & -DstdMacros=false (L124)
		ErrorQueue macroEq = new ErrorQueue();
		Tool macroTool = ToolTestSupport.newQuietTool(macroEq, "-DstdMacros=true");
		Grammar macroG = macroTool.createGrammar(macroTool.parse("MacroD.g4", new ANTLRStringStream(
			"grammar MacroD;\n" +
			"s : separatedList<'a', ','> ;\n")));
		macroG.fileName = "MacroD.g4";
		macroTool.process(macroG, false);
		assertEquals(0, macroEq.errors.size());

		ErrorQueue macroEq2 = new ErrorQueue();
		Tool macroTool2 = ToolTestSupport.newQuietTool(macroEq2, "-DstdMacros=false");
		Grammar macroG2 = macroTool2.createGrammar(macroTool2.parse("MacroD2.g4", new ANTLRStringStream(
			"grammar MacroD2; s : 'a' ;")));
		macroG2.fileName = "MacroD2.g4";
		macroTool2.process(macroG2, false);
		assertEquals(0, macroEq2.errors.size());

		// 5. WitnessSentenceBuilder null ATNState slot (L75 -> 0L!) & MinDerivationTable.build (null state)
		Grammar wG = tool.createGrammar(tool.parse("Wsb.g4", new ANTLRStringStream(
			"grammar Wsb; s : 'a' | 'b' | 'c' | 'd' | 'e' | 'f' | 'g' | 'h' | 'i' | 'j' | 'k' | 'l' | 'm' | 'n' | 'o' | 'p' | 'q' | 'r' | 's' | 't' | 'u' | 'v' | 'w' | 'x' | 'y' | 'z' | '0' | '1' | '2' | '3' | '4' | '5' ;")));
		wG.fileName = "Wsb.g4";
		tool.process(wG, false);
		ATN wAtn = ErrorSiteWitnessReplay.deserializeIsolated(wG);
		wAtn.states.add(null);
		assertTrue(WitnessSentenceBuilder.computeParserTokenRepresentatives(wAtn).length > 0);
		assertNotNull(MinDerivationTable.build(wG));

		// 6. AnalysisPipeline safe exitLook empty -> adds EOF (L271 -> 0L!)
		Grammar apG = tool.createGrammar(tool.parse("ApEof.g4", new ANTLRStringStream(
			"grammar ApEof; s : ('a')* ;")));
		apG.fileName = "ApEof.g4";
		tool.process(apG, false);
		assertEquals(0, eq.errors.size());

		// 7. ErrorSiteEnumerator unreachable decision state (prefix == null -> L187 -> 0L!)
		Grammar eseG = tool.createGrammar(tool.parse("EseUnreach.g4", new ANTLRStringStream(
			"grammar EseUnreach; s : 'a' ; unreach : ('x' | 'y') ;")));
		eseG.fileName = "EseUnreach.g4";
		tool.process(eseG, false);
		assertNotNull(ErrorSiteEnumerator.enumerate(eseG));

		// 8. DirectLeftRecursiveRuleAnalyzer & DirectLeftRecursiveAstMatcher branch sweep
		Grammar lrG = tool.createGrammar(tool.parse("LrBr.g4", new ANTLRStringStream(
			"grammar LrBr;\n" +
			"e\n" +
			"  : e '+'<assoc=right> e\n" +
			"  | <assoc=right> e '^' e\n" +
			"  | e '!'?\n" +
			"  | e ('?' e ':' e)*?\n" +
			"  | x=e '.' y=ID\n" +
			"  | xs+=ID\n" +
			"  | ~'a'\n" +
			"  | .\n" +
			"  | ID\n" +
			"  ;\n" +
			"  catch [Exception ex] { }\n" +
			"  finally { }\n" +
			"ID : [a-z]+ ;\n")));
		lrG.fileName = "LrBr.g4";
		tool.process(lrG, false);
		assertNotNull(lrG.getRule("e"));

		// 9. AtnConflictWitnessFinder closure with EMPTY_FULL_STATE_KEY + OOB return state (L402)
		ATN cwAtn = ErrorSiteWitnessReplay.deserializeIsolated(apG);
		RuleStopState stop0 = cwAtn.ruleToStopState[0];
		ATNConfigSet cfgOut = new ATNConfigSet();
		PredictionContext joinedCtx = PredictionContext.join(
			PredictionContext.EMPTY_FULL,
			PredictionContext.EMPTY_FULL.getChild(99999));
		ATNConfig mixedCfg = ATNConfig.create(stop0, 1, joinedCtx);
		Method closureM = AtnConflictWitnessFinder.class.getDeclaredMethod(
			"closure", ATN.class, ATNConfig.class, ATNConfigSet.class, ATNState[][].class, int[].class);
		closureM.setAccessible(true);
		ATNState[][] callers = new ATNState[cwAtn.ruleToStartState.length][0];
		int[] budget = new int[] { 100 };
		closureM.invoke(null, cwAtn, mixedCfg, cfgOut, callers, budget);
		assertTrue(cfgOut.size() >= 1);

		// 10. ConflictWitnessVerifier replay budget exceeded (L298)
		Grammar loopG = tool.createGrammar(tool.parse("LoopBud.g4", new ANTLRStringStream(
			"grammar LoopBud; s : 'a'* ;")));
		loopG.fileName = "LoopBud.g4";
		tool.process(loopG, false);
		ATN loopAtn = ErrorSiteWitnessReplay.deserializeIsolated(loopG);
		int[] longToks = new int[20050];
		Arrays.fill(longToks, loopG.getTokenType("'a'"));
		CommonTokenStream longCts = WitnessSentenceBuilder.toTokenStream(loopG, longToks);
		Method replayM = ConflictWitnessVerifier.class.getDeclaredMethod(
			"replay", Grammar.class, ATN.class, CommonTokenStream.class, int.class, int.class,
			PredictionMode.class, GrammarPredicateAllowList.class, Map.class);
		replayM.setAccessible(true);
		Object replayRes = replayM.invoke(null, loopG, loopAtn, longCts, 0, 0,
			PredictionMode.SLL, GrammarPredicateAllowList.forGrammar(loopG),
			Collections.<Integer, String>emptyMap());
		assertNotNull(replayRes);

		// 11. TestRig.main(args) with >= 2 args under StdCapture (L184 -> 0L reachable!)
		try (ToolTestSupport.StdCapture cap = ToolTestSupport.captureStd()) {
			TestRig.main(new String[] { "NonExistentGrammarXYZ", "s" });
			assertTrue("expected TestRig error output for missing grammar: " + cap.err(),
				cap.err().contains("NonExistentGrammarXYZ"));
		}
	}
}
