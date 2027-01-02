/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNOptimizer;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.gui.GraphicsSupport;
import org.antlr.v4.parse.TokenVocabParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.semantics.GrammarPerfLinter;
import org.antlr.v4.semantics.SoftKeywordLowerer;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.swing.JPanel;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Tool-package verification suite for Wave 1 soundness, security, and
 * optimization slices ({@code CQ-1}, {@code CQ-2}, {@code CT-2}).
 */
public class TestToolWave1QualityAndPerf {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testPrecedenceRuleDecisionSetAtBuildTimeAndAllDownstreamConsumers() throws Exception {
		File outDir = tmp.newFolder("prec_ll2_out");
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq, "-o", outDir.getAbsolutePath(), "-bounded-ll2");
		Grammar g = tool.createGrammar(tool.parse("PrecBuild.g4", new ANTLRStringStream(
			"grammar PrecBuild;\n"
			+ "prog : expr EOF ;\n"
			+ "expr : expr '+' expr | expr '*' expr | ID<text='val'> | NUM ;\n"
			+ "plain : (ID)* ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "NUM : [0-9]+ ;\n")));
		g.fileName = "PrecBuild.g4";
		tool.process(g, true);
		assertEquals("unexpected errors: " + eq.errors, 0, eq.errors.size());

		int exprIdx = g.getRule("expr").index;
		int plainIdx = g.getRule("plain").index;
		boolean sawExprPrec = false;
		boolean sawPlainNonPrec = false;
		for (DecisionState ds : g.atn.decisionToState) {
			if (ds instanceof StarLoopEntryState) {
				StarLoopEntryState s = (StarLoopEntryState) ds;
				if (s.ruleIndex == exprIdx) {
					assertTrue("left-recursive expr StarLoopEntryState must have precedenceRuleDecision=true",
						s.precedenceRuleDecision);
					sawExprPrec = true;
				}
				else if (s.ruleIndex == plainIdx) {
					assertFalse("non-LR plain StarLoopEntryState must have precedenceRuleDecision=false",
						s.precedenceRuleDecision);
					sawPlainNonPrec = true;
				}
			}
		}
		assertTrue(sawExprPrec);
		assertTrue(sawPlainNonPrec);

		// Lexer StarLoopEntryStates must never be marked precedenceRuleDecision
		assertNotNull(g.implicitLexer);
		for (DecisionState ds : g.implicitLexer.atn.decisionToState) {
			if (ds instanceof StarLoopEntryState) {
				assertFalse(((StarLoopEntryState) ds).precedenceRuleDecision);
			}
		}

		// Verify downstream consumers directly on build-time g.atn (without ATNDeserializer):
		// 1. SoftKeywordLowerer (DecisionAnalyzer + PostDomAnalyzer)
		SoftKeywordLowerer.lower(g);
		// 2. BoundedLL2Optimizer already ran during tool.process(g, true) with -bounded-ll2
		assertTrue(new File(outDir, "PrecBuildParser.java").isFile());
		// 3. ErrorSiteEnumerator
		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(g);
		assertNotNull(sites);
		// 4. ZeroTokenCycleLint via GrammarPerfLinter directly on build-time precedence ATN
		ErrorQueue zEq = new ErrorQueue();
		Tool zTool = ToolTestSupport.newQuietTool(zEq);
		Grammar zg = zTool.createGrammar(zTool.parse("PrecZero.g4", new ANTLRStringStream(
			"grammar PrecZero;\n"
			+ "e : e ('+' e)? | ID ;\n"
			+ "ID : [a-z]+ ;\n")));
		zg.fileName = "PrecZero.g4";
		zTool.process(zg, false);
		List<String> advisories = GrammarPerfLinter.analyze(zg);
		assertNotNull(advisories);
		assertFalse(advisories.isEmpty());

		// 5. ATNOptimizer.markPrecedenceDecisions edge guards (null, lexer, null ruleToStartState, OOB/null ruleStart,
		//    0 transitions, non-LoopEndState, non-epsilon LoopEndState, 0-trans LoopEndState, non-RuleStopState target)
		java.lang.reflect.Method markPrec = ATNOptimizer.class.getDeclaredMethod("markPrecedenceDecisions", ATN.class);
		markPrec.setAccessible(true);
		markPrec.invoke(null, new Object[] { null });
		markPrec.invoke(null, new ATN(ATNType.LEXER, 2));
		ATN noStarts = new ATN(ATNType.PARSER, 2);
		noStarts.ruleToStartState = null;
		markPrec.invoke(null, noStarts);

		ATN syn = new ATN(ATNType.PARSER, 2);
		RuleStartState lrStart = new RuleStartState();
		lrStart.ruleIndex = 0;
		lrStart.isPrecedenceRule = true;
		RuleStartState nonLrStart = new RuleStartState();
		nonLrStart.ruleIndex = 1;
		syn.ruleToStartState = new RuleStartState[] { lrStart, nonLrStart, null };
		syn.addState(lrStart);
		syn.addState(nonLrStart);

		BasicState target = new BasicState();
		syn.addState(target);
		// OOB negative & >= numRules & null ruleStart & non-LR & 0-trans StarLoopEntryState
		StarLoopEntryState oobNeg = new StarLoopEntryState(); oobNeg.ruleIndex = -1; syn.addState(oobNeg);
		StarLoopEntryState oobHi = new StarLoopEntryState(); oobHi.ruleIndex = 9; syn.addState(oobHi);
		StarLoopEntryState nullStart = new StarLoopEntryState(); nullStart.ruleIndex = 2; syn.addState(nullStart);
		StarLoopEntryState nonLrLoop = new StarLoopEntryState(); nonLrLoop.ruleIndex = 1; syn.addState(nonLrLoop);
		StarLoopEntryState zeroTrans = new StarLoopEntryState(); zeroTrans.ruleIndex = 0; syn.addState(zeroTrans);
		// LoopEndState variants: non-LoopEnd target, non-epsilon LoopEnd, 0-trans LoopEnd, non-RuleStop LoopEnd
		StarLoopEntryState toBasic = new StarLoopEntryState(); toBasic.ruleIndex = 0;
		toBasic.addTransition(new EpsilonTransition(target)); syn.addState(toBasic);
		org.antlr.v4.runtime.atn.LoopEndState nonEpsEnd = new org.antlr.v4.runtime.atn.LoopEndState();
		nonEpsEnd.addTransition(new AtomTransition(target, 1)); syn.addState(nonEpsEnd);
		StarLoopEntryState toNonEps = new StarLoopEntryState(); toNonEps.ruleIndex = 0;
		toNonEps.addTransition(new EpsilonTransition(nonEpsEnd)); syn.addState(toNonEps);
		org.antlr.v4.runtime.atn.LoopEndState emptyEnd = new org.antlr.v4.runtime.atn.LoopEndState();
		emptyEnd.epsilonOnlyTransitions = true; syn.addState(emptyEnd);
		StarLoopEntryState toEmptyEnd = new StarLoopEntryState(); toEmptyEnd.ruleIndex = 0;
		toEmptyEnd.addTransition(new EpsilonTransition(emptyEnd)); syn.addState(toEmptyEnd);
		org.antlr.v4.runtime.atn.LoopEndState nonStopEnd = new org.antlr.v4.runtime.atn.LoopEndState();
		nonStopEnd.addTransition(new EpsilonTransition(target)); syn.addState(nonStopEnd);
		StarLoopEntryState toNonStop = new StarLoopEntryState(); toNonStop.ruleIndex = 0;
		toNonStop.addTransition(new EpsilonTransition(nonStopEnd)); syn.addState(toNonStop);

		markPrec.invoke(null, syn);
		assertFalse(oobNeg.precedenceRuleDecision);
		assertFalse(toBasic.precedenceRuleDecision);
		assertFalse(toNonEps.precedenceRuleDecision);
		assertFalse(toEmptyEnd.precedenceRuleDecision);
		assertFalse(toNonStop.precedenceRuleDecision);
	}

	@Test
	public void testErrorFormatLoaderFileAndCustomProtocolsAndIoErrorAndOversized() throws Exception {
		Tool tool = ToolTestSupport.newQuietTool(new ErrorQueue());
		ErrorManager em = new ErrorManager(tool);

		// 1. Real file:// URL with valid format
		File validStg = tmp.newFile("valid_fmt.stg");
		Files.write(validStg.toPath(), (
			"location(file, line, column) ::= \"<file>:<line>:<column>:\"\n"
			+ "message(id, text) ::= \"(<id>) <text>\"\n"
			+ "report(location, message, type) ::= \"<type>: <location> <message>\"\n"
			+ "wantsSingleLineMessage() ::= \"false\"\n").getBytes(StandardCharsets.UTF_8));
		ErrorFormatLoader.loadFormatGroup(em, validStg.toURI().toURL());
		assertFalse(ErrorFormatLoader.hasInitErrors(em));

		// 2. Real file:// URL with corrupt syntax populates initSTListener
		File badStg = tmp.newFile("bad_fmt.stg");
		Files.write(badStg.toPath(), "location(file) ::= <<unterminated".getBytes(StandardCharsets.UTF_8));
		ErrorFormatLoader.loadFormatGroup(em, badStg.toURI().toURL());
		assertTrue("corrupt file:// .stg must populate initSTListener", ErrorFormatLoader.hasInitErrors(em));

		// 3. Reloading a valid file:// URL resets initSTListener cleanly
		ErrorFormatLoader.loadFormatGroup(em, validStg.toURI().toURL());
		assertFalse("valid reload must clear stale initSTListener errors", ErrorFormatLoader.hasInitErrors(em));

		// 4. Custom-protocol URL throwing IOException records IOError cleanly
		URL failingUrl = new URL("memory", "localhost", 0, "/io_fail.stg", new URLStreamHandler() {
			@Override
			protected URLConnection openConnection(URL u) {
				return new URLConnection(u) {
					@Override public void connect() {}
					@Override public InputStream getInputStream() throws IOException {
						throw new IOException("simulated read failure");
					}
				};
			}
		});
		ErrorFormatLoader.loadFormatGroup(em, failingUrl);
		assertTrue("IOException on custom URL must populate initSTListener", ErrorFormatLoader.hasInitErrors(em));

		// 5. Custom-protocol URL exceeding 1 MiB cap records IOError cleanly
		final byte[] oversized = new byte[(1 << 20) + 64];
		URL bigUrl = new URL("memory", "localhost", 0, "/huge.stg", new URLStreamHandler() {
			@Override
			protected URLConnection openConnection(URL u) {
				return new URLConnection(u) {
					@Override public void connect() {}
					@Override public InputStream getInputStream() {
						return new ByteArrayInputStream(oversized);
					}
				};
			}
		});
		ErrorFormatLoader.loadFormatGroup(em, bigUrl);
		assertTrue("oversized custom URL must populate initSTListener", ErrorFormatLoader.hasInitErrors(em));
	}

	@Test
	public void testTokenVocabForwardSlashAndGraphicsSaveAndNullChecks() throws Exception {
		// 1. TokenVocabParser forward-slash directory resolution
		File subDir = tmp.newFolder("vocab_sub");
		File tokensFile = new File(subDir, "MyToks.tokens");
		Files.write(tokensFile.toPath(), "FOO=1\n".getBytes(StandardCharsets.UTF_8));
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("UseVocab.g4", new ANTLRStringStream(
			"parser grammar UseVocab;\noptions { tokenVocab = MyToks; }\ns : FOO ;\n")));
		// Force forward slashes in fileName regardless of host File.separatorChar
		g.fileName = subDir.getAbsolutePath().replace('\\', '/') + "/UseVocab.g4";
		TokenVocabParser tvp = new TokenVocabParser(g);
		File resolved = tvp.getImportedVocabFile();
		assertEquals(tokensFile.getCanonicalFile(), resolved.getCanonicalFile());
		assertEquals(Integer.valueOf(1), tvp.load().get("FOO"));

		// 2. GraphicsSupport.saveImage closes stream and disposes Graphics cleanly in headless mode
		JPanel panel = new JPanel();
		panel.setSize(16, 16);
		File png = new File(tmp.getRoot(), "panel.png");
		GraphicsSupport.saveImage(panel, png.getAbsolutePath());
		assertTrue("PNG output should be non-empty", png.isFile() && png.length() > 0);

		// 3. Grammar.getTypeString Locale.ROOT & Objects.requireNonNull checks
		assertEquals("parser", g.getTypeString());
		try {
			new Grammar(tool, null);
			fail("expected NullPointerException");
		}
		catch (NullPointerException expected) {
			assertEquals("ast", expected.getMessage());
		}
		try {
			new GrammarRootAST((org.antlr.runtime.Token) null, null);
			fail("expected NullPointerException");
		}
		catch (NullPointerException expected) {
			assertEquals("tokenStream", expected.getMessage());
		}
		try {
			new ParserATNFactory(null);
			fail("expected NullPointerException");
		}
		catch (NullPointerException expected) {
			assertEquals("g", expected.getMessage());
		}
	}

	@Test
	public void testSemanticPipelineDupTreeSkipParityOnSetsLabelsAndLeftRec() throws Exception {
		File outDir = tmp.newFolder("sem_parity");
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq, "-o", outDir.getAbsolutePath(), "-visitor", "-listener");
		Grammar g = tool.createGrammar(tool.parse("SemMix.g4", new ANTLRStringStream(
			"grammar SemMix;\n"
			+ "prog : stmt+ EOF ;\n"
			+ "stmt : kind=('a' | 'b' | 'c') expr # KindStmt\n"
			+ "     | 'd' ID                      # IdStmt\n"
			+ "     ;\n"
			+ "expr : expr '+' expr\n"
			+ "     | ID\n"
			+ "     ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "WS : [ \\t\\r\\n]+ -> skip ;\n")));
		g.fileName = "SemMix.g4";
		tool.process(g, true);
		assertEquals("unexpected errors: " + eq.errors, 0, eq.errors.size());
		// Non-left-recursive rule 'stmt' shares AST directly; left-recursive 'expr' cloned for contextASTs
		assertTrue(g.contextASTs.get("stmt").get(0) == g.getRule("stmt").ast);
		assertTrue(g.contextASTs.get("expr").get(0) != g.getRule("expr").ast);
		assertTrue(new File(outDir, "SemMixParser.java").isFile());
		assertTrue(new File(outDir, "SemMixListener.java").isFile());
		assertTrue(new File(outDir, "SemMixVisitor.java").isFile());
	}
}
