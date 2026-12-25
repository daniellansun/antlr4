/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Iteration 3 deep branch and edge-case tests for {@link ErrorManager},
 * {@link Tool}, {@link Grammar}, {@link GrammarTransformPipeline},
 * {@link GrammarASTWithOptions}, {@link RuleAST}, and
 * {@link GrammarLexerAliasExtractor}.
 */
public class TestCovIter3ToolCoreErrorAndToolDeep {

	@org.junit.Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	private static URL memoryUrl(final String content) throws IOException {
		return new URL("memory", "", 0, "/fake.stg", new URLStreamHandler() {
			@Override
			protected URLConnection openConnection(URL u) {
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
	public void testErrorManagerSetFormatFallbackCorruptAndPanicPaths() throws Exception {
		Tool tool = new Tool();
		tool.addListener(new CapturingListener());
		ErrorManager em = tool.errMgr;

		// 1. setFormat("gnu") twice exercises early-return guard when format != null (L254)
		em.setFormat("gnu");
		em.setFormat("gnu");
		assertTrue(em.formatWantsSingleLineMessage());

		// 2. setFormat with null TCCL exercises fallback to ErrorManager.class.getClassLoader() (L278)
		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		try {
			Thread.currentThread().setContextClassLoader(null);
			em.setFormat("vs2005");
			assertTrue(em.formatWantsSingleLineMessage());
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevCl);
		}

		// 3. setFormat(null) exercises formatName != null false branch (L254) and missing-format retry
		PrintStream origErr = System.err;
		try {
			System.setErr(new PrintStream(new ByteArrayOutputStream(), true, "UTF-8"));
			em.setFormat(null);
			assertFalse(em.formatWantsSingleLineMessage());

			// 4. Corrupt format .stg via custom TCCL triggers initSTListener error -> panic() (L291-294)
			final URL corruptUrl = memoryUrl("location(file,line,column) ::= <<<BROKEN");
			ClassLoader corruptCl = new ClassLoader(prevCl) {
				@Override
				public URL getResource(String name) {
					if (name.endsWith("/corrupt_iter3.stg")) {
						return corruptUrl;
					}
					return super.getResource(name);
				}
			};
			try {
				Thread.currentThread().setContextClassLoader(corruptCl);
				em.setFormat("corrupt_iter3");
				fail("Expected ErrorManager panic on corrupt format template");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}
			finally {
				Thread.currentThread().setContextClassLoader(prevCl);
			}

			// 5. Shadowing antlr.stg with an incomplete template triggers L299-300 panic()
			//    when antlr.stg is forced to reload (via custom ErrorManager with fresh formatName)
			final URL incompleteAntlr = memoryUrl("only_one() ::= \"x\"\n");
			ClassLoader shadowAntlrCl = new ClassLoader(prevCl) {
				@Override
				public URL getResource(String name) {
					if (name.endsWith("/formats/antlr.stg")) {
						return incompleteAntlr;
					}
					return super.getResource(name);
				}
			};
			ErrorManager emShadow = new ErrorManager(tool);
			try {
				Thread.currentThread().setContextClassLoader(shadowAntlrCl);
				// First switch to non-antlr missing name so setFormat("antlr") is not deferred, or invoke via getMessageTemplate
				emShadow.setFormat("antlr");
				emShadow.getMessageTemplate(new ToolMessage(ErrorType.INTERNAL_ERROR, "x"));
				fail("Expected ErrorManager panic on incomplete antlr.stg");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}
			finally {
				Thread.currentThread().setContextClassLoader(prevCl);
			}

			// 6. panic(ErrorType, Object...) on both multi-line ("antlr") and single-line ("gnu") formats (L352-365)
			ErrorManager emMulti = new ErrorManager(tool);
			emMulti.setFormat("antlr");
			try {
				emMulti.panic(ErrorType.INTERNAL_ERROR, "line1\nline2");
				fail("Expected panic Error");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}

			ErrorManager emSingle = new ErrorManager(tool);
			emSingle.setFormat("gnu");
			try {
				emSingle.panic(ErrorType.INTERNAL_ERROR, "line1\nline2");
				fail("Expected panic Error");
			}
			catch (Error expected) {
				assertTrue(expected.getMessage().contains("panic"));
			}

			// 7. WARNING_ONE_OFF duplicate suppression (L227) if any WARNING_ONE_OFF ErrorType exists
			for (ErrorType et : ErrorType.values()) {
				if (et.severity == ErrorSeverity.WARNING_ONE_OFF) {
					ErrorManager emWarn = new ErrorManager(tool);
					emWarn.emit(et, new ToolMessage(et, "x"));
					int w1 = emWarn.warnings;
					emWarn.emit(et, new ToolMessage(et, "x"));
					assertEquals(w1, emWarn.warnings);
					break;
				}
			}
		}
		finally {
			System.setErr(origErr);
		}
	}

	@Test
	public void testToolGenerateATNsWithImportAndGrammarEdgeBranches() throws Exception {
		File dir = tmp.getRoot();
		File outDir = new File(dir, "out");
		File impFile = new File(dir, "ImpAtns.g4");
		File mainFile = new File(dir, "MainAtns.g4");
		Files.write(impFile.toPath(), "grammar ImpAtns; sub : 'b' ;".getBytes(StandardCharsets.UTF_8));
		Files.write(mainFile.toPath(), "grammar MainAtns; import ImpAtns; top : sub 'a' ;".getBytes(StandardCharsets.UTF_8));

		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool(new String[] {
			"-lib", dir.getAbsolutePath(),
			"-o", outDir.getAbsolutePath(),
			"-atn",
			"-DsuperClass=Parser",
			mainFile.getAbsolutePath()
		});
		tool.addListener(listener);
		Grammar g = tool.loadGrammar(mainFile.getAbsolutePath());
		tool.process(g, false);
		assertEquals(0, listener.errors.size());
		assertTrue(new File(outDir, "MainAtns.top.dot").exists());
		assertTrue(new File(outDir, "MainAtns.sub.dot").exists());

		// Grammar edge branches:
		// - implicitLexer.getRecognizerName() (L687)
		assertNotNull(g.implicitLexer);
		assertEquals("MainAtnsLexer", g.implicitLexer.getRecognizerName());

		// - getTokenDisplayName / getTokenName / getVocabulary / defineTokenAlias overwrite (L735, 753, 776, 881, 1108)
		int litType = g.defineStringLiteral("'overrideLit'");
		assertTrue(litType > 0);
		int aliasType = g.defineTokenAlias("OVERRIDE_TOK", "'overrideLit'");
		assertTrue(aliasType > 0);
		assertNotNull(g.getVocabulary());
		assertNotNull(g.getTokenDisplayName(aliasType));
		assertNotNull(g.getTokenName(aliasType));

		// - getStateToGrammarRegion on processed g (non-invalid) and unprocessed gEmptyComb (L1375 null map -> INVALID)
		assertNotEquals(Interval.INVALID, g.getStateToGrammarRegion(0));

		// - GrammarASTWithOptions (L39-40, 44, 64) and RuleAST (L24, 38, 41-42)
		TerminalAST optNode = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		assertNull(optNode.getOptionString("missing"));
		optNode.setOption("k", new GrammarAST(new CommonToken(ANTLRParser.ID, "v")));
		assertEquals("v", optNode.getOptionString("k"));
		assertNull(optNode.getOptionString("other"));
		assertNotNull(optNode.dupNode());

		RuleAST emptyRuleAst = new RuleAST(ANTLRParser.RULE);
		assertFalse(emptyRuleAst.isLexerRule());
		RuleAST lowerRuleAst = new RuleAST(ANTLRParser.RULE);
		lowerRuleAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "abc")));
		assertFalse(lowerRuleAst.isLexerRule());
		RuleAST upperRuleAst = new RuleAST(ANTLRParser.RULE);
		upperRuleAst.addChild(new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "ABC")));
		assertTrue(upperRuleAst.isLexerRule());

		// GrammarTransformPipeline edge branches:
		// - augmentTokensWithOriginalPosition with null-token AST (L159)
		GrammarAST nullTokAst = new GrammarAST((org.antlr.runtime.Token) null);
		GrammarTransformPipeline.augmentTokensWithOriginalPosition(g, nullTokAst);

		// - root with actions importing delegate with NO actions & NO rules (L255, L259, L359)
		File emptyDel = new File(dir, "EmptyDel.g4");
		File actRoot = new File(dir, "ActRoot.g4");
		Files.write(emptyDel.toPath(), "grammar EmptyDel;".getBytes(StandardCharsets.UTF_8));
		Files.write(actRoot.toPath(), "grammar ActRoot; import EmptyDel; @members { int z; } s : 'a' ;".getBytes(StandardCharsets.UTF_8));
		Tool tPipe = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		tPipe.addListener(new CapturingListener());
		Grammar gActRoot = tPipe.loadGrammar(actRoot.getAbsolutePath());
		new GrammarTransformPipeline(gActRoot, tPipe).integrateImportedGrammars(gActRoot);
		assertNotNull(gActRoot.ast);

		// - lexer root WITHOUT modes importing lexer delegate WITH modes (L318, L325)
		File lexDelModes = new File(dir, "LexDelOnlyModes.g4");
		File lexNoModesRoot = new File(dir, "LexNoModesRoot.g4");
		Files.write(lexDelModes.toPath(), "lexer grammar LexDelOnlyModes; A : 'a' ; mode M_ONLY; M1 : 'm' ;".getBytes(StandardCharsets.UTF_8));
		Files.write(lexNoModesRoot.toPath(), "lexer grammar LexNoModesRoot; import LexDelOnlyModes; B : 'b' ;".getBytes(StandardCharsets.UTF_8));
		Tool tLex = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		tLex.addListener(new CapturingListener());
		Grammar gLexNoModes = tLex.loadGrammar(lexNoModesRoot.getAbsolutePath());
		new GrammarTransformPipeline(gLexNoModes, tLex).integrateImportedGrammars(gLexNoModes);
		assertNotNull(gLexNoModes.ast);

		// - extractImplicitLexer on combined grammar with 0 rules (L475) + empty stateToGrammarRegionMap
		GrammarRootAST emptyCombinedAst = tPipe.parseGrammarFromString("grammar EmptyComb;");
		Grammar gEmptyComb = new Grammar(tPipe, emptyCombinedAst);
		assertNull(gEmptyComb.getStateToGrammarRegion(0));
		assertNull(new GrammarTransformPipeline(gEmptyComb, tPipe).extractImplicitLexer(gEmptyComb));
	}
}
