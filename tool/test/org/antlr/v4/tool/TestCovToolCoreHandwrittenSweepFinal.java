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

	@Test
	public void testGrammarInterpreterAndExpanderRemainingBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. Grammar:
		//    - ast.tokenStream == null -> IllegalArgumentException (L317-318)
		//    - loadImportedGrammars with non-ASSIGN/non-ID import child (L429)
		//    - LexerGrammar with implicitLexer != null -> getRecognizerName() (L680)
		//    - getTokenDisplayName(-1), OOB, and null entry in typeToTokenList (L746)
		//    - getTokenStream() & getGrammarRegion() when ast == null (L1246, L1368)
		org.antlr.v4.tool.ast.GrammarRootAST nullStreamAst = new org.antlr.v4.tool.ast.GrammarRootAST(
			new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"), new org.antlr.runtime.CommonTokenStream());
		java.lang.reflect.Field tsField = org.antlr.v4.tool.ast.GrammarRootAST.class.getDeclaredField("tokenStream");
		tsField.setAccessible(true);
		tsField.set(nullStreamAst, null);
		try {
			new Grammar(tool, nullStreamAst);
			fail("expected IllegalArgumentException when ast.tokenStream == null");
		}
		catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("token stream"));
		}

		Grammar baseG = tool.createGrammar(tool.parse("GramEdge.g4", new ANTLRStringStream("grammar GramEdge; s : ID ; ID : [a-z]+ ;")));
		baseG.fileName = "GramEdge.g4";
		tool.process(baseG, false);
		assertEquals("EOF", baseG.getTokenDisplayName(-1));
		assertEquals("-2", baseG.getTokenDisplayName(-2));
		assertEquals("9999", baseG.getTokenDisplayName(9999));
		baseG.typeToTokenList.add(null);
		int nullIdx = baseG.typeToTokenList.size() - 1;
		assertEquals(String.valueOf(nullIdx), baseG.getTokenDisplayName(nullIdx));
		assertNotNull(baseG.getTokenStream());
		org.antlr.v4.tool.ast.GrammarRootAST savedAst = baseG.ast;
		baseG.ast = null;
		assertNull(baseG.getTokenStream());
		assertNull(baseG.getStateToGrammarRegion(0));
		baseG.ast = savedAst;

		// Non-ASSIGN, non-ID child inside IMPORT tree (L429)
		Grammar impG = tool.createGrammar(tool.parse("ImpBadChild.g4", new ANTLRStringStream("grammar ImpBadChild; import Sub; s : 'a' ;")));
		impG.fileName = "ImpBadChild.g4";
		impG.name = null;
		org.antlr.v4.tool.ast.GrammarAST impNode = (org.antlr.v4.tool.ast.GrammarAST) impG.ast.getFirstChildWithType(ANTLRParser.IMPORT);
		impNode.setChild(0, new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";")));
		impG.loadImportedGrammars();
		assertTrue(impG.importedGrammars.isEmpty());

		// LexerGrammar with implicitLexer != null (L680)
		LexerGrammar lexWithImp = new LexerGrammar("lexer grammar LexImp; A : 'a' ;");
		lexWithImp.implicitLexer = lexWithImp;
		assertTrue(lexWithImp.getRecognizerName().endsWith("Lexer"));

		// 2. GrammarParserInterpreter: overrideDecision visited at a different input index first (L211)
		Grammar ovG = tool.createGrammar(tool.parse("OvInterp.g4", new ANTLRStringStream(
			"grammar OvInterp; s : item item ; item : 'a' 'x' | 'b' 'y' ;")));
		ovG.fileName = "OvInterp.g4";
		tool.process(ovG, false);
		int tokA = ovG.getTokenType("'a'");
		int tokX = ovG.getTokenType("'x'");
		int itemDec = ovG.atn.decisionToState.get(0).decision;
		GrammarParserInterpreter ovInterp = ovG.createGrammarParserInterpreter(
			WitnessSentenceBuilder.toTokenStream(ovG, new int[] { tokA, tokX, tokA, tokX }));
		ovInterp.addDecisionOverride(itemDec, 0, 1);
		assertNotNull(ovInterp.parse(0));
		GrammarParserInterpreter ovInterp2 = ovG.createGrammarParserInterpreter(
			WitnessSentenceBuilder.toTokenStream(ovG, new int[] { tokA, tokX, tokA, tokX }));
		ovInterp2.addDecisionOverride(itemDec, 2, 1);
		assertNotNull(ovInterp2.parse(0));

		// 2b. GrammarTransformPipeline edge branches: containsParameterizedConstruct null child (L95),
		//     setGrammarPtr null token (L225), and integrateImportedGrammars with null ast/actions/modes/rules (L283, L331, L335, L394, L435)
		Method gtpParamM = GrammarTransformPipeline.class.getDeclaredMethod("containsParameterizedConstruct", GrammarAST.class);
		gtpParamM.setAccessible(true);
		GrammarAST gtpNullParent = new GrammarAST(ANTLRParser.BLOCK);
		gtpNullParent.addChild(new GrammarAST(ANTLRParser.ID));
		gtpNullParent.getChildren().set(0, null);
		assertEquals(Boolean.FALSE, gtpParamM.invoke(null, gtpNullParent));

		GrammarTransformPipeline.setGrammarPtr(baseG, new GrammarAST((CommonToken) null));

		Grammar hostImp = tool.createGrammar(tool.parse("HostImp.g4", new ANTLRStringStream(
			"lexer grammar HostImp; A : 'a' ; mode M1; B : 'b' ;")));
		hostImp.fileName = "HostImp.g4";
		Grammar childImp = tool.createGrammar(tool.parse("ChildImp.g4", new ANTLRStringStream(
			"lexer grammar ChildImp; @members { } C : 'c' ; mode M1; D : 'd' ;")));
		childImp.fileName = "ChildImp.g4";
		childImp.ast.parameterizedState = org.antlr.v4.tool.ast.GrammarRootAST.PARAM_PRESENT;
		hostImp.importedGrammars = Collections.singletonList(childImp);
		new GrammarTransformPipeline(hostImp, tool).process();
		assertNotNull(hostImp.ast);

		// 3. ParameterizedRuleExpander:
		//    - outer<A> template calling @inline inner<A> -> templateRuleAsts.contains(r) in checkInlineBytecodeBudgets (L493-494!)
		//    - AltAST with non-empty options map (L425), null child in containsParameterizedConstruct (L134) & hasOtherChildren (L437),
		//      AT node with non-inline name / childCount != 1 (L236)
		ErrorQueue pEq = new ErrorQueue();
		Tool pTool = ToolTestSupport.newQuietTool(pEq);
		Grammar pG = pTool.createGrammar(pTool.parse("ParamInline.g4", new ANTLRStringStream(
			"grammar ParamInline;\n" +
			"inner<X> @inline : X ;\n" +
			"outer<Y> : inner<Y> ;\n" +
			"s @init { } : outer<'a'> ;\n")));
		pG.fileName = "ParamInline.g4";
		pTool.process(pG, false);
		assertEquals("expected zero errors: " + pEq.errors, 0, pEq.errors.size());

		// Direct helpers: containsParameterizedConstruct with null child (L134), hasAltElementOptions with options map (L425),
		// hasOtherChildren with null & ELEMENT_OPTIONS (L437), and checkInlineBytecodeBudgets with template rule in inlineModifiedRules (L493-494)
		GrammarAST nullParent = new GrammarAST(ANTLRParser.BLOCK);
		nullParent.addChild(new GrammarAST(ANTLRParser.ID));
		nullParent.getChildren().set(0, null);
		Method hasParamM = ParameterizedRuleExpander.class.getDeclaredMethod("containsParameterizedConstruct", GrammarAST.class);
		hasParamM.setAccessible(true);
		assertEquals(Boolean.FALSE, hasParamM.invoke(null, nullParent));

		org.antlr.v4.tool.ast.AltAST optAlt = new org.antlr.v4.tool.ast.AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		optAlt.setOption("assoc", new GrammarAST(new CommonToken(ANTLRParser.ID, "right")));
		Method hasAltOptsM = ParameterizedRuleExpander.class.getDeclaredMethod("hasAltElementOptions", org.antlr.v4.tool.ast.AltAST.class);
		hasAltOptsM.setAccessible(true);
		assertEquals(Boolean.TRUE, hasAltOptsM.invoke(null, optAlt));

		GrammarAST altWithNullAndOpt = new GrammarAST(ANTLRParser.ALT);
		altWithNullAndOpt.addChild(new GrammarAST(ANTLRParser.ID));
		altWithNullAndOpt.getChildren().set(0, null);
		altWithNullAndOpt.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		altWithNullAndOpt.addChild(new GrammarAST(ANTLRParser.ID));
		Method hasOtherM = ParameterizedRuleExpander.class.getDeclaredMethod("hasOtherSemanticElements", GrammarAST.class, int.class);
		hasOtherM.setAccessible(true);
		assertEquals(Boolean.FALSE, hasOtherM.invoke(null, altWithNullAndOpt, 2));
		assertEquals(Boolean.TRUE, hasOtherM.invoke(null, altWithNullAndOpt, 0));

		// Check checkInlineBytecodeBudgets skipping a RuleAST in templateRuleAsts (L493-494)
		java.lang.reflect.Constructor<ParameterizedRuleExpander> expCtor = ParameterizedRuleExpander.class.getDeclaredConstructor(
			Grammar.class, GrammarAST.class, boolean.class);
		expCtor.setAccessible(true);
		ParameterizedRuleExpander expInst = expCtor.newInstance(pG, (GrammarAST) pG.ast.getFirstChildWithType(ANTLRParser.RULES), false);
		org.antlr.v4.tool.ast.RuleAST fakeTplRule = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		java.lang.reflect.Field tplSetF = ParameterizedRuleExpander.class.getDeclaredField("templateRuleAsts");
		tplSetF.setAccessible(true);
		@SuppressWarnings("unchecked")
		java.util.Set<org.antlr.v4.tool.ast.RuleAST> tplSet = (java.util.Set<org.antlr.v4.tool.ast.RuleAST>) tplSetF.get(expInst);
		tplSet.add(fakeTplRule);
		java.lang.reflect.Field modSetF = ParameterizedRuleExpander.class.getDeclaredField("inlineModifiedRules");
		modSetF.setAccessible(true);
		@SuppressWarnings("unchecked")
		java.util.Set<org.antlr.v4.tool.ast.RuleAST> modSet = (java.util.Set<org.antlr.v4.tool.ast.RuleAST>) modSetF.get(expInst);
		modSet.add(fakeTplRule);
		Method chkBudgetM = ParameterizedRuleExpander.class.getDeclaredMethod("checkInlineBytecodeBudgets");
		chkBudgetM.setAccessible(true);
		chkBudgetM.invoke(expInst);
	}

	@Test
	public void testIter4ToolModelsInterpretersManglerAndOverlayClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar baseG = tool.createGrammar(tool.parse("T4Base.g4", new ANTLRStringStream(
			"grammar T4Base;\n" +
			"e : e '+' e | 'a' ;\n" +
			"r : 'b' ;\n")));
		baseG.fileName = "T4Base.g4";
		tool.process(baseG, false);
		baseG.getRule("r").ast.setOption("baseContext", new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "''")));
		assertEquals("r", baseG.getRule("r").getBaseContext());

		// 1. DirectBlockSetTransformer L125 (null / non-BLOCK) & L269/L271 (malformed ELEMENT_OPTIONS children)
		Method tryRedM = DirectBlockSetTransformer.class.getDeclaredMethod(
			"tryReduceBlockToSet", Grammar.class, GrammarAST.class, boolean.class, boolean.class);
		tryRedM.setAccessible(true);
		assertNull(tryRedM.invoke(null, baseG, null, true, false));
		assertNull(tryRedM.invoke(null, baseG, new GrammarAST(ANTLRParser.ID), true, false));

		Method hasOptM = DirectBlockSetTransformer.class.getDeclaredMethod("hasOptionNamed", GrammarAST.class, String.class);
		hasOptM.setAccessible(true);
		GrammarAST elemOpts = new GrammarAST(new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		elemOpts.addChild(new GrammarAST(ANTLRParser.ID));
		elemOpts.getChildren().set(0, null); // null child -> L269!
		elemOpts.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "nonAssign"))); // != ASSIGN -> L269!
		GrammarAST oneKidAssign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		oneKidAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "k")));
		elemOpts.addChild(oneKidAssign); // childCount != 2 -> L269!
		GrammarAST nullKeyAssign = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		nullKeyAssign.addChild(new GrammarAST(ANTLRParser.ID));
		nullKeyAssign.getChildren().set(0, null); // k == null -> L271!
		nullKeyAssign.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "v")));
		elemOpts.addChild(nullKeyAssign);
		assertEquals(Boolean.FALSE, hasOptM.invoke(null, elemOpts, "text"));

		// 2. ParamRuleMangler L171 & L201: all ASCII boundary regions (<'0', '0'..'9', '9'..'A', 'A'..'Z', 'Z'..'a', 'a'..'z', >'z', '_')
		ParamRuleMangler mangler = new ParamRuleMangler(new java.util.HashSet<String>());
		GrammarAST litArg = new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'aZ09@~_:/[{'"));
		assertNotNull(mangler.mangleRuleName("r", Collections.singletonList(litArg), "sig1"));
		GrammarAST refArg = new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "aZ09@~_:/[{"));
		assertNotNull(mangler.mangleRuleName("r", Collections.singletonList(refArg), "sig2"));
		assertNotNull(mangler.mangleAltLabel("r", "aZ09@~_:/[{"));

		// 3. ParameterizedRuleExpander L236 (isMarkedInline null/2-child/non-inline AT), L425 (empty options map),
		//    L468 (callNode.token == null) & ParameterizedAstCloner L51-52, L251 (empty options map), L271 (null token)
		Method isInlM = ParameterizedRuleExpander.class.getDeclaredMethod("isMarkedInline", org.antlr.v4.tool.ast.RuleAST.class);
		isInlM.setAccessible(true);
		org.antlr.v4.tool.ast.RuleAST inlRule = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		inlRule.addChild(new GrammarAST(ANTLRParser.ID));
		inlRule.getChildren().set(0, null);
		GrammarAST at2 = new GrammarAST(new CommonToken(ANTLRParser.AT, "@"));
		at2.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "init")));
		at2.addChild(new GrammarAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		inlRule.addChild(at2);
		GrammarAST atOther = new GrammarAST(new CommonToken(ANTLRParser.AT, "@"));
		atOther.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "other")));
		inlRule.addChild(atOther);
		assertEquals(Boolean.FALSE, isInlM.invoke(null, inlRule));

		org.antlr.v4.tool.ast.AltAST emptyMapAlt = new org.antlr.v4.tool.ast.AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		java.lang.reflect.Field optsMapF = org.antlr.v4.tool.ast.GrammarASTWithOptions.class.getDeclaredField("options");
		optsMapF.setAccessible(true);
		optsMapF.set(emptyMapAlt, Collections.<String, GrammarAST>emptyMap()); // non-null empty options map -> L425 & cloner L251!
		Method hasAltOptsM = ParameterizedRuleExpander.class.getDeclaredMethod("hasAltElementOptions", org.antlr.v4.tool.ast.AltAST.class);
		hasAltOptsM.setAccessible(true);
		assertEquals(Boolean.FALSE, hasAltOptsM.invoke(null, emptyMapAlt));

		java.lang.reflect.Constructor<ParameterizedRuleExpander> expCtor = ParameterizedRuleExpander.class.getDeclaredConstructor(
			Grammar.class, GrammarAST.class, boolean.class);
		expCtor.setAccessible(true);
		ParameterizedRuleExpander exp = expCtor.newInstance(baseG, (GrammarAST) baseG.ast.getFirstChildWithType(ANTLRParser.RULES), false);
		ParameterizedAstCloner cloner = new ParameterizedAstCloner(exp, baseG, new ParamRuleMangler(new java.util.HashSet<String>()));
		assertNotNull(cloner.cloneShallowNode(emptyMapAlt));
		org.antlr.v4.tool.ast.RuleAST tplNullTok = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		tplNullTok.addChild(new GrammarAST((CommonToken) null) {
			@Override public int getType() { return ANTLRParser.RULE_REF; }
		}); // type == RULE_REF && c.token == null -> cloner L52!
		assertNotNull(cloner.cloneRuleForInstantiation(tplNullTok, "tpl__m", Collections.<String, GrammarAST>emptyMap()));
		org.antlr.v4.tool.ast.RuleAST tplNonRef = new org.antlr.v4.tool.ast.RuleAST(ANTLRParser.RULE);
		tplNonRef.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "notRef"))); // i == 0 && type != RULE_REF -> cloner L51!
		assertNotNull(cloner.cloneRuleForInstantiation(tplNonRef, "tpl__m2", Collections.<String, GrammarAST>emptyMap()));

		GrammarAST tArgsNullTok = new GrammarAST(new CommonToken(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS"));
		GrammarAST nullTokChild = new GrammarAST(new CommonToken(ANTLRParser.ID, "opt"));
		tArgsNullTok.addChild(nullTokChild);
		tArgsNullTok.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "opt2"))); // c.token != null -> cloner L271!
		GrammarAST restoreHost = new org.antlr.v4.tool.ast.RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		restoreHost.g = baseG;
		restoreHost.addChild(tArgsNullTok);
		tArgsNullTok.token = null;
		nullTokChild.token = null; // c.token == null -> cloner L271!
		cloner.restoreAsElementOptions(restoreHost, tArgsNullTok);
		assertEquals(ANTLRParser.ELEMENT_OPTIONS, restoreHost.getChild(0).getType());

		// ParameterizedRuleExpander L468 (callNode.token == null in instantiateRule)
		Class<?> tplDefCls = Class.forName("org.antlr.v4.tool.ParameterizedRuleExpander$TemplateDef");
		java.lang.reflect.Constructor<?> tplDefCtor = tplDefCls.getDeclaredConstructor(
			String.class, java.util.List.class, org.antlr.v4.tool.ast.RuleAST.class,
			org.antlr.v4.tool.ast.BlockAST.class, boolean.class);
		tplDefCtor.setAccessible(true);
		Object tplDef = tplDefCtor.newInstance("tpl", Collections.<String>emptyList(), tplNullTok, null, false);
		Method instRuleM = ParameterizedRuleExpander.class.getDeclaredMethod(
			"expandMonomorphizedCall", GrammarAST.class, GrammarAST.class, tplDefCls, java.util.List.class, java.util.Map.class, int.class);
		instRuleM.setAccessible(true);
		GrammarAST nullCallNode = new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "tpl"));
		nullCallNode.token = null;
		GrammarAST callTArgs = new GrammarAST(new CommonToken(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS"));
		nullCallNode.addChild(callTArgs);
		instRuleM.invoke(exp, nullCallNode, callTArgs, tplDef, Collections.<GrammarAST>emptyList(), Collections.<String, GrammarAST>emptyMap(), 0);
		assertNotNull(nullCallNode.token);

		// 4. DOTGenerator L136 (null edge target), L162 (null DFAState), L504 (null ATNState)
		DOTGenerator dotGen = new DOTGenerator(baseG);
		assertEquals("null", dotGen.getStateLabel((org.antlr.v4.runtime.dfa.DFAState) null));
		assertEquals("null", dotGen.getStateLabel((org.antlr.v4.runtime.atn.ATNState) null));
		org.antlr.v4.runtime.dfa.DFA fakeDfa = new org.antlr.v4.runtime.dfa.DFA(baseG.atn.decisionToState.get(0), 0);
		org.antlr.v4.runtime.dfa.DFAState nullEdgeState = new org.antlr.v4.runtime.dfa.DFAState(
			fakeDfa, new org.antlr.v4.runtime.atn.ATNConfigSet())
		{
			@Override
			public java.util.Map<Integer, org.antlr.v4.runtime.dfa.DFAState> getEdgeMap() {
				return Collections.singletonMap(Integer.valueOf(1), (org.antlr.v4.runtime.dfa.DFAState) null);
			}
		};
		fakeDfa.s0.set(nullEdgeState);
		fakeDfa.states.put(nullEdgeState, nullEdgeState);
		assertNotNull(dotGen.getDOT(fakeDfa, false));

		// 6. GrammarInterpreterFactory L61 (non-LexerGrammar & LexerGrammar with modes == null)
		assertNotNull(GrammarInterpreterFactory.createLexerInterpreter(baseG, org.antlr.v4.runtime.CharStreams.fromString("a")));
		LexerGrammar nullModesLg = new LexerGrammar("lexer grammar NullModes; A : 'a' ;");
		tool.process(nullModesLg, false);
		Grammar plainLexG = new Grammar(tool, nullModesLg.ast);
		plainLexG.atn = nullModesLg.atn;
		plainLexG.rules = nullModesLg.rules;
		plainLexG.indexToRule.addAll(nullModesLg.indexToRule);
		plainLexG.tokenNameToTypeMap.putAll(nullModesLg.tokenNameToTypeMap);
		plainLexG.typeToTokenList.addAll(nullModesLg.typeToTokenList);
		assertNotNull(GrammarInterpreterFactory.createLexerInterpreter(plainLexG, org.antlr.v4.runtime.CharStreams.fromString("a")));
		nullModesLg.modes = null;
		assertNotNull(GrammarInterpreterFactory.createLexerInterpreter(nullModesLg, org.antlr.v4.runtime.CharStreams.fromString("a")));

		// 7. LeftRecursiveRule L64 & L167 (false before altLabel, then true via super.hasAltSpecificContexts())
		LeftRecursiveRule lrRule = (LeftRecursiveRule) baseG.getRule("e");
		assertFalse(lrRule.hasAltSpecificContexts());
		lrRule.alt[1].ast.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, "SuperLbl"));
		assertTrue(lrRule.hasAltSpecificContexts());
		assertTrue(lrRule.getAltLabels().containsKey("SuperLbl"));

		// 8. GrammarASTWithOptions L90 (double-quoted option value) & L118 (null vs non-null options),
		//    GrammarAST L191 (null token in getNodeWithTokenIndex), RuleAST L76 (multi-alt getLexerAction),
		//    Rule L211 (empty baseContext option)
		org.antlr.v4.tool.ast.TerminalAST optNode = new org.antlr.v4.tool.ast.TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		assertEquals(0, optNode.getNumberOfOptions());
		optNode.g = baseG;
		optNode.setOption("dq", new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "\"hello\"")));
		assertEquals(1, optNode.getNumberOfOptions());
		assertEquals("hello", optNode.getOptionString("dq"));

		GrammarAST nullTokNode = new GrammarAST((CommonToken) null);
		assertNull(nullTokNode.getNodeWithTokenIndex(0));

		LexerGrammar multiAltLg = new LexerGrammar("lexer grammar MultiAltL;\nA : 'a' 'b' | 'c' 'd' ;\n");
		assertNull(multiAltLg.getRule("A").ast.getLexerAction());

		assertEquals("r", baseG.getRule("r").getBaseContext());

		// 9. OverlayToolFileSystem L60 (null upper) & L312 (closeLowerOnClose with non-AutoCloseable lower),
		//    OverlayIndex L110 (lower dir, masked lower file, missing file) & L152 (upperDir == null & regular file)
		final MemoryToolFileSystem lowerMem = MemoryToolFileSystem.create();
		lowerMem.createDirectories("/ldir");
		lowerMem.putText("/ldir/a.txt", "a");
		ToolFileSystem nonCloseableLower = new ToolFileSystem() {
			@Override public boolean exists(String p) { return lowerMem.exists(p); }
			@Override public boolean isDirectory(String p) { return lowerMem.isDirectory(p); }
			@Override public void createDirectories(String p) throws java.io.IOException { lowerMem.createDirectories(p); }
			@Override public java.io.InputStream openInputStream(String p) throws java.io.IOException { return lowerMem.openInputStream(p); }
			@Override public java.io.OutputStream openOutputStream(String p) throws java.io.IOException { return lowerMem.openOutputStream(p); }
			@Override public String toAbsolutePath(String p) { return lowerMem.toAbsolutePath(p); }
			@Override public java.util.List<String> list(String p) throws java.io.IOException { return lowerMem.list(p); }
		};
		try {
			new OverlayToolFileSystem(null, nonCloseableLower);
			fail("expected NullPointerException when upper is null");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		OverlayToolFileSystem ov = new OverlayToolFileSystem(MemoryToolFileSystem.create(), nonCloseableLower, "/", true);
		java.lang.reflect.Field idxF = OverlayToolFileSystem.class.getDeclaredField("index");
		idxF.setAccessible(true);
		OverlayIndex ovIdx = (OverlayIndex) idxF.get(ov);
		assertFalse(ovIdx.isRegularFileMerged("/ldir"));
		assertFalse(ovIdx.isRegularFileMerged("/missing"));
		ov.delete("/ldir/a.txt");
		assertFalse(ovIdx.isRegularFileMerged("/ldir/a.txt"));
		assertTrue(ov.list("/ldir").isEmpty());
		try (java.io.OutputStream uos = ov.openOutputStream("/ufile")) {
			uos.write('x');
		}
		assertTrue(ovIdx.listMerged("/ufile").isEmpty()); // upperDir != null && !upperDir.isDirectory() -> L152!
		ov.close();
	}
}
