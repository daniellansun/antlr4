/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.analysis.LeftRecursiveRuleAnalyzer;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.ActionTranslator;
import org.antlr.v4.codegen.CodeGenPipeline;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.UnicodeEscapes;
import org.antlr.v4.codegen.model.SerializedATN;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.misc.Graph;
import org.antlr.v4.misc.MutableInt;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.misc.Func1;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Predicate;
import org.antlr.v4.semantics.AttributeChecks;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.semantics.SymbolCollector;
import org.antlr.v4.semantics.UseDefAnalyzer;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTErrorNode;
import org.antlr.v4.tool.ast.GrammarASTVisitor;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RangeAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.antlr.v4.unicode.UnicodeData;
import org.antlr.v4.unicode.UnicodeDataTemplateController;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.Permission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link Tool} CLI/path/main/ATN-DOT/depend handling,
 * {@link ErrorManager} format/severity/panic paths, {@link Grammar} / {@link Rule} /
 * {@link Alternative} / {@link LeftRecursiveRule} / {@link GrammarLexerAliasExtractor},
 * {@link GrammarParserInterpreter} ambiguity/lookahead/derive APIs, {@link DOTGenerator},
 * {@link BuildDependencyGenerator}, {@link ATNSerializationCache}, AST contracts,
 * and {@code org.antlr.v4.misc} utilities.
 */
public class TestToolApiCliAndErrorManager extends BaseTest {

	private static GrammarAST node(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static URL memoryUrl(final String content) throws IOException {
		return new URL("memory", "", 0, "/fake.stg", new URLStreamHandler() {
			@Override protected URLConnection openConnection(URL u) {
				return new URLConnection(u) {
					@Override public void connect() { }
					@Override public InputStream getInputStream() {
						return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
					}
				};
			}
		});
	}

	@Test
	public void testToolCliMainOutputDirsDependAndErrorManagerDeepPaths() throws Exception {
		mkdir(tmpdir);
		File dir = new File(tmpdir);
		File outDir = new File(dir, "out");
		File hi = ToolTestSupport.writeUtf8(dir, "Hi.g4", "grammar Hi;\nr : 'hi' ;\n");

		// 1. Tool.main() exit interception (JDK 8 SecurityManager; safe fallback on JDK 17+)
		final class Exit extends SecurityException {
			final int code;
			Exit(int c) { this.code = c; }
		}
		ToolTestSupport.AntlrLogGuard logGuard = ToolTestSupport.guardAntlrLogs();
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			SecurityManager oldSm = System.getSecurityManager();
			boolean smInstalled = false;
			try {
				System.setSecurityManager(new SecurityManager() {
					@Override public void checkPermission(Permission perm) { }
					@Override public void checkPermission(Permission perm, Object ctx) { }
					@Override public void checkExit(int status) { throw new Exit(status); }
				});
				smInstalled = true;
				try {
					Tool.main(new String[0]);
					fail();
				}
				catch (Exit e) {
					assertEquals(0, e.code);
				}
				try {
					Tool.main(new String[] { "-o", tmpdir, "-lib", tmpdir, "-Xlog", "-long-messages",
						"-no-listener", "-no-visitor", "-Xexact-output-dir", hi.getAbsolutePath() });
				}
				catch (Exit e) {
					assertTrue(e.code == 0 || e.code == 1);
				}
			}
			catch (UnsupportedOperationException | SecurityException ignored) {
				// SecurityManager unavailable on JDK 24+
			}
			finally {
				if (smInstalled) {
					try {
						System.setSecurityManager(oldSm);
					}
					catch (UnsupportedOperationException | SecurityException ignored) {
					}
				}
			}
			if (smInstalled) {
				assertTrue(std.out().contains("ANTLR Parser Generator"));
			}
		}
		finally {
			logGuard.close();
		}

		// 2. CLI options, invalid flags, -XdbgST (with try/finally restore), PrintGrammarTree, listeners, panic, output dirs
		Tool optTool = ToolTestSupport.newQuietTool(new ErrorQueue(),
			"-o", tmpdir, "-lib", tmpdir, "-encoding", "UTF-8", "-listener", "-visitor", "-package", "com.foo", "-Werror");
		assertEquals(tmpdir, optTool.outputDirectory);
		assertEquals("UTF-8", optTool.grammarEncoding);
		assertTrue(optTool.gen_listener && optTool.gen_visitor && optTool.warnings_are_errors);
		assertEquals("com.foo", optTool.genPackage);

		File notDir = ToolTestSupport.writeUtf8(dir, "notadir", "x");
		ErrorQueue badEq = new ErrorQueue();
		Tool badTool;
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			badTool = ToolTestSupport.newQuietTool(badEq,
				"-Dlanguage=Java", "-DsuperClass=Base", "-DbogusOption=1", "-D=", "-DnoEquals", "-unknownFlag",
				"-o", tmpdir + "/", "-lib", tmpdir + "/", "-message-format", "antlr", "-Xlog", "DoesNotExist.g4");
			assertEquals(".", ToolTestSupport.newQuietTool(null, "-o", notDir.getAbsolutePath()).outputDirectory);
			assertEquals(".", ToolTestSupport.newQuietTool(null, "-lib", "/no/such/antlr4_dir").libDirectory);
			assertFalse(std.err().isEmpty());
		}
		assertEquals("Java", badTool.grammarOptions.get("language"));
		assertTrue(badTool.getNumErrors() > 0);

		ToolTestSupport.withSTFlags(new ToolTestSupport.ThrowingRunnable() {
			@Override public void run() throws Exception {
				boolean prevPrint = Tool.internalOption_PrintGrammarTree;
				try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
					Tool t = new Tool(new String[] { "-XdbgST", "-o", tmpdir });
					assertTrue(t.launch_ST_inspector);
					t.help();
					t.version();
					t.log("c", "m");
					t.log("m");
					t.info("i");
					t.addListener(new DefaultToolListener(t));
					assertFalse(t.getListeners().isEmpty());
					t.removeListeners();
					try {
						t.panic();
						fail();
					}
					catch (Error e) { assertTrue(e.getMessage().contains("panic")); }
					Tool.internalOption_PrintGrammarTree = true;
					Grammar gp = new Grammar("grammar P; a : 'x' ;", SILENT);
					gp.tool.process(gp, false);
					assertNotNull(std.out());
				}
				finally { Tool.internalOption_PrintGrammarTree = prevPrint; }
			}
		});

		Tool exact = ToolTestSupport.newQuietTool(null, "-o", tmpdir, "-Xexact-output-dir", hi.getAbsolutePath());
		for (String path : new String[] { hi.getAbsolutePath(), "Hi.g4", null, "/abs/path/T.g4" }) assertNotNull(exact.getOutputDirectory(path));
		assertNotNull(ToolTestSupport.newQuietTool(null, "-o", tmpdir, "subdir/T.g4").getOutputDirectory("subdir/T.g4"));
		assertNull(exact.parseGrammar(new File(dir, "does-not-exist.g4").getAbsolutePath()));

		// 3. -atn with imports, -depend with combined/lexer/imports, BuildDependencyGenerator (incl. unknown target & caching)
		ToolTestSupport.writeUtf8(dir, "ImpAtns.g4", "grammar ImpAtns; sub : 'b' ;");
		File mainAtns = ToolTestSupport.writeUtf8(dir, "MainAtns.g4", "grammar MainAtns; import ImpAtns; top : sub 'a' ;");
		ErrorQueue atnEq = new ErrorQueue();
		Tool atnTool = ToolTestSupport.newQuietTool(atnEq, "-lib", tmpdir, "-o", outDir.getAbsolutePath(), "-atn", "-DsuperClass=Parser", mainAtns.getAbsolutePath());
		Grammar gAtn = atnTool.loadGrammar(mainAtns.getAbsolutePath());
		atnTool.process(gAtn, false);
		assertEquals(0, atnEq.errors.size());
		assertTrue(new File(outDir, "MainAtns.top.dot").exists() && new File(outDir, "MainAtns.sub.dot").exists());
		assertEquals("MainAtnsLexer", gAtn.implicitLexer.getRecognizerName());

		File depL = ToolTestSupport.writeUtf8(dir, "DepL.g4", "lexer grammar DepL; A : 'a' ;");
		ToolTestSupport.writeUtf8(dir, "DepP.g4", "parser grammar DepP; options { tokenVocab=DepL; } p : A ;");
		File depR = ToolTestSupport.writeUtf8(dir, "DepR.g4", "grammar DepR; import DepP; s : p A ; A : 'a' ;");
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			ToolTestSupport.newQuietTool(null, "-o", tmpdir, "-lib", tmpdir, "-listener", "-visitor", "-depend", depR.getAbsolutePath()).processGrammarsOnCommandLine();
			ToolTestSupport.newQuietTool(null, "-o", tmpdir, "-lib", tmpdir, "-depend", depL.getAbsolutePath()).processGrammarsOnCommandLine();
			assertTrue(std.out().contains("DepRParser.java"));
		}
		Grammar gDep = atnTool.loadGrammar(depR.getAbsolutePath());
		BuildDependencyGenerator bdg = new BuildDependencyGenerator(ToolTestSupport.newQuietTool(null, "-o", tmpdir, "-listener", "-visitor"), gDep);
		assertEquals("T.g4", bdg.groomQualifiedFileName(".", "T.g4"));
		assertTrue(bdg.groomQualifiedFileName("out dir", "T.g4").contains("T.g4"));
		assertNotNull(bdg.getOutputFile("DepRParser.java"));
		assertFalse(bdg.getGeneratedFileList().isEmpty());
		assertNotNull(bdg.getDependenciesFileList());
		assertNotNull(bdg.getNonImportDependenciesFileList());
		assertNotNull(bdg.getDependencies());
		assertNotNull(bdg.getDependencies());
		Grammar badTgtG = new Grammar("grammar BadTgt; options { language = UnknownTgt; } r : 'a' ;", SILENT);
		badTgtG.fileName = "BadTgt.g4";
		assertTrue(new BuildDependencyGenerator(badTgtG.tool, badTgtG).getGeneratedFileList().isEmpty());

		// 4. ErrorManager: all formats, null TCCL, corrupt/incomplete .stg, panic, one-off dedup, rawError, internalError, fatalInternalError
		ErrorQueue emEq = new ErrorQueue();
		Tool emTool = ToolTestSupport.newQuietTool(emEq);
		ErrorManager em = emTool.errMgr;
		em.setFormat("gnu");
		em.setFormat("gnu");
		assertTrue(em.formatWantsSingleLineMessage());
		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(null);
			em.setFormat("vs2005");
			assertTrue(em.formatWantsSingleLineMessage());
		}
		finally { Thread.currentThread().setContextClassLoader(prevCl); }

		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			em.setFormat(null);
			assertFalse(em.formatWantsSingleLineMessage());
			em.setFormat("nonexistent_format_xyz");
			em.setFormat("antlr");
			em.info("i");
			em.syntaxError(ErrorType.SYNTAX_ERROR, "T.g4", new CommonToken(1, "x"), null, "bad");
			em.toolError(ErrorType.INTERNAL_ERROR, new RuntimeException("boom"), "x");
			em.grammarError(ErrorType.UNDEFINED_RULE_REF, "T.g4", new CommonToken(1, "r"), "r");
			em.leftRecursionCycles("T.g4", Collections.singletonList(Collections.singletonList(new Rule(null, "a", null, 1))));
			em.emit(ErrorType.WARNING_TREATED_AS_ERROR, new ToolMessage(ErrorType.WARNING_TREATED_AS_ERROR));
			int eCnt = emEq.errors.size();
			em.emit(ErrorType.WARNING_TREATED_AS_ERROR, new ToolMessage(ErrorType.WARNING_TREATED_AS_ERROR));
			assertEquals(eCnt, emEq.errors.size());
			for (ErrorType et : ErrorType.values()) {
				assertNotNull(et.severity);
				if (et.severity == ErrorSeverity.WARNING_ONE_OFF) {
					ErrorManager ew = new ErrorManager(emTool);
					ew.emit(et, new ToolMessage(et, "x"));
					int w1 = ew.warnings;
					ew.emit(et, new ToolMessage(et, "x"));
					assertEquals(w1, ew.warnings);
					break;
				}
			}
			ErrorManager.rawError("test raw", new RuntimeException("cause"));
			ErrorManager.internalError("test internal");
			ErrorManager.internalError("test ex", new RuntimeException("x"));
			try {
				ErrorManager.fatalInternalError("fatal", new RuntimeException("x"));
				fail();
			}
			catch (RuntimeException expected) { }
			try {
				ErrorManager.panic("direct");
				fail();
			}
			catch (Error expected) { assertTrue(expected.getMessage().contains("panic")); }
			for (String fmt : new String[] { "antlr", "gnu" }) {
				ErrorManager ep = new ErrorManager(emTool);
				ep.setFormat(fmt);
				try {
					ep.panic(ErrorType.INTERNAL_ERROR, "l1\nl2");
					fail();
				}
				catch (Error expected) { assertTrue(expected.getMessage().contains("panic")); }
			}
			ErrorManager badVerify = new ErrorManager(emTool) { @Override protected boolean verifyFormat() { return false; } };
			badVerify.setFormat("antlr");
			try {
				badVerify.getMessageTemplate(new ToolMessage(ErrorType.NO_RULES, "G"));
				fail();
			}
			catch (Error expected) { }

			final URL corruptUrl = memoryUrl("location(file,line,column) ::= <<<BROKEN");
			ClassLoader corruptCl = new ClassLoader(prevCl) {
				@Override public URL getResource(String name) { return name.endsWith("/corrupt_iter3.stg") ? corruptUrl : super.getResource(name); }
			};
			try {
				Thread.currentThread().setContextClassLoader(corruptCl);
				try {
					em.setFormat("corrupt_iter3");
					fail("expected panic on corrupt_iter3.stg");
				}
				catch (Error expected) {
					assertTrue(expected.getMessage().contains("panic"));
				}
			}
			finally { Thread.currentThread().setContextClassLoader(prevCl); }

			final URL incUrl = memoryUrl("only_one() ::= \"x\"\n");
			ClassLoader shadowCl = new ClassLoader(prevCl) {
				@Override public URL getResource(String name) { return name.endsWith("/formats/antlr.stg") ? incUrl : super.getResource(name); }
			};
			ErrorManager emShadow = new ErrorManager(emTool);
			try {
				Thread.currentThread().setContextClassLoader(shadowCl);
				emShadow.setFormat("antlr");
				emShadow.getMessageTemplate(new ToolMessage(ErrorType.INTERNAL_ERROR, "x"));
				fail();
			}
			catch (Error expected) { assertTrue(expected.getMessage().contains("panic")); }
			finally { Thread.currentThread().setContextClassLoader(prevCl); }
			em.resetErrorState();
			assertNotNull(std.err());
		}
		assertNotNull(new LeftRecursionCyclesMessage("f.g4", null));
		assertNotNull(new LeftRecursionCyclesMessage("f.g4", Collections.<java.util.Collection<Rule>>singletonList(null)));
	}

	@Test
	public void testAstVisitorTargetHelpersAndMiscUtilities() throws Exception {
		mkdir(tmpdir);
		CommonToken tok = new CommonToken(ANTLRParser.ID, "x");
		GrammarASTVisitor v = new GrammarASTVisitor() {
			@Override public Object visit(GrammarAST n) { return n; }
			@Override public Object visit(GrammarRootAST n) { return n; }
			@Override public Object visit(RuleAST n) { return n; }
			@Override public Object visit(BlockAST n) { return n; }
			@Override public Object visit(OptionalBlockAST n) { return n; }
			@Override public Object visit(PlusBlockAST n) { return n; }
			@Override public Object visit(StarBlockAST n) { return n; }
			@Override public Object visit(AltAST n) { return n; }
			@Override public Object visit(NotAST n) { return n; }
			@Override public Object visit(PredAST n) { return n; }
			@Override public Object visit(RangeAST n) { return n; }
			@Override public Object visit(SetAST n) { return n; }
			@Override public Object visit(RuleRefAST n) { return n; }
			@Override public Object visit(TerminalAST n) { return n; }
		};
		for (GrammarAST n : new GrammarAST[] {
			new GrammarAST(tok), new GrammarRootAST(tok, new CommonTokenStream()), new RuleAST(tok), new BlockAST(tok),
			new OptionalBlockAST(ANTLRParser.OPTIONAL, tok, null), new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, tok, null),
			new StarBlockAST(ANTLRParser.CLOSURE, tok, null), new AltAST(tok), new NotAST(ANTLRParser.NOT, tok),
			new PredAST(tok), new RangeAST(tok), new SetAST(ANTLRParser.SET, tok, "set"), new RuleRefAST(tok),
			new TerminalAST(tok), new ActionAST(tok), new GrammarASTErrorNode(null, tok, tok, null)
		}) {
			assertNotNull(n.visit(v));
			assertNotNull(n.dupNode());
		}
		assertNotNull(new GrammarAST());
		assertNotNull(new GrammarAST(ANTLRParser.ID));
		assertNotNull(new GrammarAST(ANTLRParser.ID, tok));
		assertNotNull(new GrammarAST(ANTLRParser.ID, tok, "x"));
		GrammarAST parent = node(ANTLRParser.BLOCK, "B"), child = node(ANTLRParser.ID, "c");
		parent.addChild(child);
		assertEquals(1, parent.getChildrenAsArray().length);
		parent.setType(ANTLRParser.RULE_REF);
		assertEquals(ANTLRParser.RULE_REF, parent.getType());
		parent.deleteChild(child);
		assertNull(parent.getOutermostAltNode());

		TerminalAST optNode = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		assertNull(optNode.getOptionString("missing"));
		optNode.setOption("k", node(ANTLRParser.ID, "v"));
		assertEquals("v", optNode.getOptionString("k"));
		assertNull(optNode.getOptionString("other"));
		assertNotNull(optNode.dupNode());
		RuleAST emptyR = new RuleAST(ANTLRParser.RULE), lowR = new RuleAST(ANTLRParser.RULE), upR = new RuleAST(ANTLRParser.RULE);
		lowR.addChild(node(ANTLRParser.RULE_REF, "abc"));
		upR.addChild(node(ANTLRParser.TOKEN_REF, "ABC"));
		assertFalse(emptyR.isLexerRule() || lowR.isLexerRule());
		assertTrue(upR.isLexerRule());
		assertNull(emptyR.getRuleName());

		// CodeGenerator, JavaTarget, OutputModelController, AnalysisPipeline.disjoint, UseDefAnalyzer, ParserATNFactory
		Grammar g = new Grammar("grammar T; s : a[1] { $a.x; $text; } | . | ~ID | ID+ | ID* | ID? ; a[int i] returns [int x] : ID { $x=$i; } ; " +
			"ID : [a-z]+ ; INT : [0-9]+ ;",
			SILENT);
		g.name = "T";
		if (g.implicitLexer != null) g.implicitLexer.name = "TLexer";
		g.fileName = new File(tmpdir, "T.g4").getAbsolutePath();
		g.tool.outputDirectory = tmpdir;
		new CodeGenPipeline(g).process();
		CodeGenerator gen = new CodeGenerator(g);
		assertTrue(gen.getRecognizerFileName().endsWith(".java") && gen.getListenerFileName().endsWith("Listener.java")
			&& gen.getVisitorFileName().endsWith("Visitor.java") && gen.getBaseListenerFileName().endsWith("BaseListener.java")
			&& gen.getBaseVisitorFileName().endsWith("BaseVisitor.java"));
		CodeGenerator badGen = new CodeGenerator(g.tool, g, "NoSuchLang");
		assertNull(badGen.getTarget());
		assertNull(badGen.getTemplates());
		for (boolean hdr : new boolean[] { true, false }) {
			assertNotNull(gen.generateParser(hdr));
			assertNotNull(gen.generateListener(hdr));
			assertNotNull(gen.generateVisitor(hdr));
			assertNotNull(gen.generateBaseListener(hdr));
			assertNotNull(gen.generateBaseVisitor(hdr));
			assertNotNull(new CodeGenerator(g.implicitLexer).generateLexer(hdr));
		}
		Target target = gen.getTarget();
		JavaTarget jt = (JavaTarget) target;
		assertNotNull(target.getTokenTypeAsTargetLabel(g, 1));
		assertNotNull(target.getTokenTypeAsTargetLabel(g, 99999));
		assertNotNull(target.getTokenTypesAsTargetLabels(g, new int[] { 1, 2 }));
		assertNull(target.getTargetStringLiteralFromString(null));
		assertNotNull(target.getTargetStringLiteralFromString("a\n\t\"'\\"));
		assertNotNull(target.getTargetStringLiteralFromString("a", false));
		assertNotNull(target.getTargetStringLiteralFromString("\u0001\u007f\u0080"));
		assertNotNull(jt.getBadWords());
		for (String lit : new String[] { "'a\\n'", "'\\u0041'", "'\\u{41}'", "'\\\\'", "'\\t\\r\\b\\f'", "'hello'", "'\\\"'" }) {
			assertNotNull(jt.getTargetStringLiteralFromANTLRStringLiteral(gen, lit, true));
		}
		for (int ch : new int[] { '\n', 'A', '8', 1, 0x100 }) assertNotNull(jt.encodeIntAsCharEscape(ch));
		try {
			jt.encodeIntAsCharEscape(Character.MAX_VALUE + 1);
			fail();
		}
		catch (IllegalArgumentException expected) { }
		assertTrue(jt.getSerializedATNSegmentLimit() > 0);
		ParserFactory pfact = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pfact);
		pfact.setController(ctrl);
		assertEquals(gen, ctrl.getGenerator());
		assertEquals(g, ctrl.getGrammar());
		ctrl.setRoot(null);
		assertNull(ctrl.getRoot());
		assertNull(ctrl.getCurrentRuleFunction());
		assertNull(ctrl.popCurrentRule());
		ctrl.getCurrentOuterMostAlternativeBlock();
		ctrl.getCodeBlockLevel();
		ctrl.getCurrentBlock();
		ActionTranslator.toString(Collections.singletonList(new ActionText(null, "x")));
		assertNotNull(new SerializedATN(pfact, g.atn, Arrays.asList(g.getRuleNames())));

		ParserATNFactory patn = new ParserATNFactory(g);
		try {
			patn.action("x");
			fail();
		}
		catch (UnsupportedOperationException expected) { }
		assertNull(patn.charSetLiteral(node(ANTLRParser.LEXER_CHAR_SET, "[a]")));
		TerminalAST strAtom = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		strAtom.g = g;
		Method getTT = ParserATNFactory.class.getDeclaredMethod("getTokenType", GrammarAST.class);
		getTT.setAccessible(true);
		assertNotNull(getTT.invoke(patn, strAtom));
		assertNotNull(new LexerATNFactory(g.implicitLexer));

		UseDefAnalyzer.trackTokenRuleRefsInActions(g);
		new UseDefAnalyzer();
		assertNotNull(UseDefAnalyzer.getRuleDependencies(g));
		assertNotNull(UseDefAnalyzer.getRuleDependencies(g.implicitLexer, "DEFAULT_MODE"));
		AttributeChecks.checkAllAttributeExpressions(g);
		assertFalse(AnalysisPipeline.disjoint(null));
		assertFalse(AnalysisPipeline.disjoint(new IntervalSet[] { null, IntervalSet.of(1) }));
		assertFalse(AnalysisPipeline.disjoint(new IntervalSet[] { IntervalSet.of(1), IntervalSet.of(1) }));
		assertTrue(AnalysisPipeline.disjoint(new IntervalSet[] { IntervalSet.of(1), IntervalSet.of(2) }));
		assertTrue(g.getRule("s").equals(g.getRule("s")) && !g.getRule("s").equals(null));
		assertNotNull(new ScopeParser());
		assertNotNull(new RuleCollector(g).getErrorManager());
		assertNotNull(new SymbolCollector(g).getErrorManager());
		Grammar lrG = new Grammar("grammar LR; e : e '*' e | e '+' e | INT ; INT : [0-9]+ ;", SILENT);
		assertTrue(new LeftRecursiveRuleAnalyzer(lrG.getRule("e").ast, lrG.tool, "e", "Java").toString().contains("PrecRuleOperatorCollector"));
		assertTrue(Modifier.isAbstract(EscapeSequenceParsing.class.getModifiers()) && Modifier.isAbstract(UnicodeDataTemplateController.class.getModifiers()));

		// Misc: MutableInt, OrderedHashMap, Graph, Utils, AttributeDict, EscapeSequenceParsing, CharSupport, UnicodeEscapes
		new Utils();
		new CharSupport();
		MutableInt m1 = new MutableInt(42), m2 = new MutableInt(42), m3 = new MutableInt(100);
		assertEquals(42, m1.intValue());
		assertEquals(42L, m1.longValue());
		assertEquals(42f, m1.floatValue(), 0.001f);
		assertEquals(42d, m1.doubleValue(), 0.001d);
		assertEquals("42", m1.toString());
		assertEquals(42, m1.hashCode());
		assertTrue(m1.equals(m2) && m1.equals(42) && !m1.equals("42") && !m1.equals(null));
		assertTrue(m1.compareTo(42) == 0 && m1.compareTo(m3) < 0 && m3.compareTo(m1) > 0);

		OrderedHashMap<String, Integer> ohm = new OrderedHashMap<String, Integer>();
		ohm.put("a", 1);
		ohm.put("b", 2);
		Map<String, Integer> m = new HashMap<String, Integer>();
		m.put("c", 3);
		ohm.putAll(m);
		assertEquals("a", ohm.getKey(0));
		assertEquals(Integer.valueOf(3), ohm.getElement(2));
		ohm.remove("b");
		assertEquals(2, ohm.size());
		ohm.clear();
		assertEquals(0, ohm.size());

		Graph<String> graph = new Graph<String>();
		graph.addEdge("a", "b");
		assertEquals("a", graph.getNode("a").toString());
		assertEquals(2, graph.sort().size());

		assertNull(Utils.stripFileExtension(null));
		assertEquals("file", Utils.stripFileExtension("file"));
		assertEquals("file", Utils.stripFileExtension("file.txt"));
		assertEquals("file.tar", Utils.stripFileExtension("file.tar.gz"));
		assertEquals("a, b", Utils.join(new String[] { "a", "b" }, ", "));
		assertEquals("a\nb\n", Utils.sortLinesInString("b\na\n"));
		assertNull(Utils.nodesToStrings(null));
		assertEquals("FOO", Utils.nodesToStrings(Collections.<GrammarAST>singletonList(new TerminalAST(new CommonToken(1, "FOO")))).get(0));
		assertEquals("Abc", Utils.capitalize("abc"));
		assertEquals("abc", Utils.decapitalize("Abc"));
		assertNull(Utils.select(null, null));
		assertEquals(Integer.valueOf(5), Utils.select(Collections.singletonList("hello"), new Func1<String, Integer>() {
			@Override public Integer eval(String s) { return s.length(); }
		}).get(0));
		List<Object> mixed = Arrays.<Object>asList("str", 123);
		assertEquals("str", Utils.find(mixed, String.class));
		assertNull(Utils.find(mixed, Double.class));
		List<Integer> nums = new ArrayList<Integer>(Arrays.asList(1, 2, 3, 2));
		Predicate<Integer> is2 = new Predicate<Integer>() { @Override public boolean eval(Integer i) { return i == 2; } };
		Predicate<Integer> is4 = new Predicate<Integer>() { @Override public boolean eval(Integer i) { return i == 4; } };
		assertEquals(1, Utils.indexOf(nums, is2));
		assertEquals(3, Utils.lastIndexOf(nums, is2));
		assertEquals(-1, Utils.indexOf(nums, is4));
		assertEquals(-1, Utils.lastIndexOf(nums, is4));
		Utils.setSize(nums, 2);
		Utils.setSize(nums, 4);
		assertNull(nums.get(2));

		AttributeDict ed = new AttributeDict(), nd = new AttributeDict(), nd2 = new AttributeDict();
		nd.add(new Attribute("x"));
		nd2.add(new Attribute("x"));
		assertTrue(ed.intersection(nd).isEmpty() && nd.intersection(null).isEmpty() && nd.intersection(ed).isEmpty());
		assertEquals(1, nd.intersection(nd2).size());

		String[] badEscapes = {
			"abc", "\\", "\\u12", "\\u{123", "\\uXYZW", "\\u{110000}",
			"\\p", "\\px", "\\pLetter", "\\p{L", "\\p{UnknownProp}", "\\z", "\\\u0100"
		};
		for (String bad : badEscapes) {
			assertEquals(bad, EscapeSequenceParsing.Result.Type.INVALID, EscapeSequenceParsing.parseEscape(bad, 0).type);
		}
		EscapeSequenceParsing.Result pLu = EscapeSequenceParsing.parseEscape("\\p{Lu}", 0), pLl = EscapeSequenceParsing.parseEscape("\\p{Ll}", 0);
		EscapeSequenceParsing.Result cpA = EscapeSequenceParsing.parseEscape("\\u0041", 0), cpB = EscapeSequenceParsing.parseEscape("\\u0042", 0);
		assertEquals('A', EscapeSequenceParsing.parseEscape("\\u{0041}", 0).codePoint);
		assertEquals(']', EscapeSequenceParsing.parseEscape("\\]", 0).codePoint);
		assertEquals('-', EscapeSequenceParsing.parseEscape("\\-", 0).codePoint);
		assertEquals(EscapeSequenceParsing.Result.Type.PROPERTY, EscapeSequenceParsing.parseEscape("\\P{Lu}", 0).type);
		assertEquals(pLu, EscapeSequenceParsing.parseEscape("\\p{Lu}", 0));
		assertEquals(pLu.hashCode(), EscapeSequenceParsing.parseEscape("\\p{Lu}", 0).hashCode());
		assertNotNull(pLu.toString());
		assertFalse(pLu.equals(null) || pLu.equals("x") || pLu.equals(cpA) || pLu.equals(pLl) || cpA.equals(cpB)
			|| cpA.equals(new EscapeSequenceParsing.Result(EscapeSequenceParsing.Result.Type.CODE_POINT, 'A', IntervalSet.EMPTY_SET, 2, 2)));

		for (String badLit : new String[] { "'\\u12'", "'\\u123G'", "'\\u123g'", "'\\u{12G}'", "'\\u{12g}'", "'\\u{12'", "'\\u{}'" }) {
			assertNull(CharSupport.getStringFromGrammarStringLiteral(badLit));
		}
		assertEquals("A", CharSupport.getStringFromGrammarStringLiteral("'\\u0041'"));
		assertEquals("a", CharSupport.getStringFromGrammarStringLiteral("'\\u{61}'"));
		assertEquals("f", CharSupport.getStringFromGrammarStringLiteral("'\\u0066'"));
		assertEquals("F", CharSupport.getStringFromGrammarStringLiteral("'\\u0046'"));
		assertNotNull(CharSupport.getANTLRCharLiteralForChar(-5));
		assertEquals("abAc", CharSupport.getStringFromGrammarStringLiteral("'ab\\u{41}c'"));
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(0x1F600, new StringBuilder());
		assertNotNull(UnicodeData.getPropertyCodePoints("Lu"));
	}

	@Test
	public void testOutputDirCacheRecoveryAndSortMutability() throws Exception {
		mkdir(tmpdir);
		File outDir = new File(tmpdir, "gen_out");
		File grammarFile = new File(tmpdir, "DirRecov.g4");
		writeFile(tmpdir, "DirRecov.g4", "grammar DirRecov; s : 'a' ;");
		Tool tool = new Tool(new String[] { "-o", outDir.getAbsolutePath(), grammarFile.getAbsolutePath() });
		Grammar g = new Grammar("grammar DirRecov; s : 'a' ;", SILENT);
		g.fileName = grammarFile.getAbsolutePath();

		// First write creates outDir and caches it; deleting outDir must recover on next write.
		try (java.io.Writer w1 = tool.getOutputFileWriter(g, "A.java")) {
			w1.write("// a");
		}
		File fileA = new File(outDir, "A.java");
		assertTrue(fileA.isFile());
		assertTrue(fileA.delete());
		assertTrue(outDir.delete());
		assertFalse(outDir.exists());

		try (java.io.Writer w2 = tool.getOutputFileWriter(g, "B.java")) {
			w2.write("// b");
		}
		assertTrue(new File(outDir, "B.java").isFile());

		// Failed mkdirs() (parent is a regular file) must throw IOException without poisoning cache.
		File blocker = new File(tmpdir, "blocker_file");
		writeFile(tmpdir, "blocker_file", "x");
		File blockedOut = new File(blocker, "sub");
		Tool blockedTool = new Tool(new String[] { "-o", blockedOut.getAbsolutePath(), grammarFile.getAbsolutePath() });
		try {
			blockedTool.getOutputFileWriter(g, "C.java").close();
			fail("Expected IOException when outputDir parent is a file");
		}
		catch (IOException expected) {
			// expected
		}
		assertTrue(blocker.delete());
		try (java.io.Writer w3 = blockedTool.getOutputFileWriter(g, "C.java")) {
			w3.write("// c");
		}
		assertTrue(new File(blockedOut, "C.java").isFile());

		// sortGrammarByTokenVocab returns mutable Lists for 0 and 1 files.
		List<GrammarRootAST> emptySorted = tool.sortGrammarByTokenVocab(Collections.<String>emptyList());
		assertTrue(emptySorted.isEmpty());
		emptySorted.add(null);
		assertEquals(1, emptySorted.size());

		List<GrammarRootAST> singleSorted = tool.sortGrammarByTokenVocab(
			Collections.singletonList(grammarFile.getAbsolutePath()));
		assertEquals(1, singleSorted.size());
		singleSorted.clear();
		assertTrue(singleSorted.isEmpty());

		// Drive-letter preservation applies strictly to ASCII letters.
		Tool asciiDrive = new Tool(new String[] { "-o", "C:/" });
		assertEquals("C:/", asciiDrive.outputDirectory);
		Tool nonAsciiDrive = new Tool(new String[] { "-o", "\u00c4:/" });
		assertEquals("\u00c4:", nonAsciiDrive.outputDirectory);
	}

}
