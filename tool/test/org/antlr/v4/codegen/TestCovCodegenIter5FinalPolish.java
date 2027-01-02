/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;

import java.io.IOException;
import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 final polish suite targeting remaining reachable lines and branches in
 * {@link StaticDfaCodeGenSupport}, {@link FlatCstCodeGenSupport}, {@link Target},
 * {@link DirectJavaWriter}, {@link PrecompiledSTGroup}, {@link JavaTarget},
 * {@link DirectJavaCodeEmitter}, and {@link RuleFunction}.
 */
public class TestCovCodegenIter5FinalPolish {

	private static final class DummyUnsupportedOp extends SrcOp {
		DummyUnsupportedOp(OutputModelFactory factory) {
			super(factory);
		}
	}

	private static final class MinimalBaseTarget extends Target {
		MinimalBaseTarget(CodeGenerator gen) {
			super(gen, "Java");
		}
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
			sb.append(codePoint);
		}
	}

	private static final class ExposedRuleFunction extends RuleFunction {
		ExposedRuleFunction(OutputModelFactory factory, Rule r) {
			super(factory, r);
		}
		Tuple2<FrequencySet<String>, FrequencySet<String>> callElementFreqs(AltAST ast) {
			return getElementFrequenciesForAlt(ast);
		}
	}

	private static Tool quietTool(String... args) {
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		return tool;
	}

	private static Grammar loadGrammar(Tool tool, String text) {
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		assertNotNull("Grammar ATN must build", g.atn);
		return g;
	}

	@Test
	public void testStaticDfaAndFlatCstSupportGuardsAndBaseTargetDefaultsAndWriterIndent() throws IOException {
		// 1) StaticDfaCodeGenSupport null/atn-null/model-null guards (lines 47, 57 + branches 46, 56!)
		Tool tool = quietTool();
		Grammar pg = loadGrammar(tool, "grammar SdSupport;\nstart : A | B ;\nA : 'a' ; B : 'b' ;\n");
		LexerGrammar lg = (LexerGrammar) loadGrammar(tool, "lexer grammar SdLex;\nA : 'a' ;\n");
		StaticDfaCodeGenSupport.populateStaticLexerDfa(null, null);
		StaticDfaCodeGenSupport.populateStaticLexerDfa(lg, null);
		StaticDfaCodeGenSupport.populateStaticParserDfa(null, null);
		StaticDfaCodeGenSupport.populateStaticParserDfa(pg, null);

		org.antlr.v4.runtime.atn.ATN savedPAtn = pg.atn;
		org.antlr.v4.runtime.atn.ATN savedLAtn = lg.atn;
		CodeGenerator pgen = new CodeGenerator(pg);
		ParserFactory pf = new ParserFactory(pgen);
		OutputModelController pctrl = new OutputModelController(pf);
		pf.setController(pctrl);
		ParserFile pfile = (ParserFile) pctrl.buildParserOutputModel(false);

		CodeGenerator lgen = new CodeGenerator(lg);
		LexerFactory lf = new LexerFactory(lgen);
		OutputModelController lctrl = new OutputModelController(lf);
		lf.setController(lctrl);
		LexerFile lfile = (LexerFile) lctrl.buildLexerOutputModel(false);
		try {
			pg.atn = null;
			lg.atn = null;
			StaticDfaCodeGenSupport.populateStaticParserDfa(pg, pfile.parser);
			StaticDfaCodeGenSupport.populateStaticLexerDfa(lg, lfile.lexer);
			assertNull(pfile.parser.staticDfaSegments);
			assertNull(lfile.lexer.staticDfaSegments);
		}
		finally {
			pg.atn = savedPAtn;
			lg.atn = savedLAtn;
		}
		// Valid parser with only LL(1) decision -> segments == null -> stays null
		StaticDfaCodeGenSupport.populateStaticParserDfa(pg, pfile.parser);
		assertNull(pfile.parser.staticDfaSegments);
		// Valid lexer -> populates staticDfaSegments
		StaticDfaCodeGenSupport.populateStaticLexerDfa(lg, lfile.lexer);
		assertNotNull(lfile.lexer.staticDfaSegments);

		// 2) FlatCstCodeGenSupport null guards, pre-populated append, and UnsupportedFlatOp catch (lines 117-118!)
		FlatCstCodeGenSupport.populateFlatCst(null, pg, pfile.parser);
		FlatCstCodeGenSupport.populateFlatCst(pf, null, pfile.parser);
		FlatCstCodeGenSupport.populateFlatCst(pf, pg, null);
		FlatCstCodeGenSupport.populateFlatCst(pf, lg, pfile.parser);

		pfile.parser.flatCstMethods = new ArrayList<String>(Collections.singletonList("// existing"));
		FlatCstCodeGenSupport.populateFlatCst(pf, pg, pfile.parser);
		assertTrue("Expected flatCstMethods appended to pre-existing list", pfile.parser.flatCstMethods.size() > 1);

		// UnsupportedFlatOp catch inside FlatCstCodeGenSupport.emitFlatCstMethods (lines 117-118!)
		pfile.parser.flatCstMethods = null;
		pfile.parser.flatCstEnabled = false;
		RuleFunction startRf = pfile.parser.funcs.get(0);
		CodeBlockForAlt arm0 = (CodeBlockForAlt) startRf.code.get(0);
		List<SrcOp> savedOps = arm0.ops;
		try {
			arm0.ops = Collections.<SrcOp>singletonList(new DummyUnsupportedOp(pf));
			FlatCstCodeGenSupport.populateFlatCst(pf, pg, pfile.parser);
			assertFalse("UnsupportedFlatOp must leave flatCstEnabled false", pfile.parser.flatCstEnabled);
			assertNull(pfile.parser.flatCstMethods);
		}
		finally {
			arm0.ops = savedOps;
		}

		// 3) Target base default flags (lines 892, 929)
		Target baseTgt = new MinimalBaseTarget(pgen);
		assertFalse(baseTgt.supportsStaticLexerDfa());
		assertFalse(baseTgt.supportsStaticParserDfa());
		assertFalse(baseTgt.supportsSoftKeywords());
		assertFalse(baseTgt.supportsAstProjection());
		assertFalse(baseTgt.supportsGreenCst());
		assertSame(baseTgt.getTemplates(), baseTgt.getSplitTemplates());

		// 4) DirectJavaWriter.i(int) atStartOfLine indent branch (lines 282-283!)
		StringBuilder sb = new StringBuilder();
		DirectJavaWriter dw = new DirectJavaWriter(sb, "\n", 80);
		dw.nl().i(42);
		assertEquals("\n42", sb.toString());
	}

	@Test
	public void testPrecompiledStGroupReloadAndJavaTargetDebugFallback() {
		// 1) PrecompiledSTGroup unload/reload paths via isDefined, isDictionary, load(name), getName, getFileName
		PrecompiledSTGroup pre = PrecompiledSTGroup.loadResource(
			"org/antlr/v4/tool/templates/codegen/Java/Java.stg.bin");
		assertNotNull("Expected bundled precompiled Java.stg.bin", pre);
		assertNotNull(pre.getName());
		assertNotNull(pre.getFileName());
		assertTrue(pre.isDefined("ParserFile"));
		assertTrue(pre.isDictionary("javaTypeInitMap"));

		pre.unload();
		assertTrue("isDefined after unload must reload template group", pre.isDefined("ParserFile"));
		pre.unload();
		assertTrue("isDictionary after unload must reload template group", pre.isDictionary("javaTypeInitMap"));
		pre.unload();
		assertNotNull("getInstanceOf after unload must reload via load(name)", pre.getInstanceOf("ParserFile"));

		// Non-existent resource returns null
		assertNull(PrecompiledSTGroup.loadResource("org/antlr/v4/tool/templates/codegen/NoSuch.stg.bin"));

		// 2) JavaTargetSupport debugTemplates fallback (STGroup.trackCreationEvents = true) + reportInvalidAccessLevel
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			STGroup.trackCreationEvents = true;
			Tool tool = quietTool();
			Grammar g = loadGrammar(tool, "grammar JtDebug;\nstart : A ;\nA : 'a' ;\n");
			CodeGenerator cg = new CodeGenerator(g);
			JavaTarget jt = (JavaTarget) cg.getTarget();
			STGroup tpl = jt.getTemplates();
			assertNotNull(tpl);
			STGroup splitTpl = jt.getSplitTemplates();
			assertNotNull(splitTpl);
			assertFalse("Debug mode should load STGroupFile rather than PrecompiledSTGroup",
				tpl instanceof PrecompiledSTGroup);

			// Also test invalid accessLevel via grammar option vs cmdline vs null grammar
			Grammar gOpt = loadGrammar(tool,
				"grammar BadAccOpt;\noptions { accessLevel = bogus; }\nstart : A ;\nA : 'a' ;\n");
			assertNotNull(gOpt);
			Tool cmdTool = quietTool("-DaccessLevel=bogus");
			Grammar gCmd = loadGrammar(cmdTool, "grammar BadAccCmd;\nstart : A ;\nA : 'a' ;\n");
			assertNotNull(gCmd);
			assertEquals("public ", jt.normalizeAccessLevel(null, "bogus"));
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}
	}

	@Test
	public void testDirectJavaCodeEmitterFallbacksAndReadOnlyIoAndRuleFunctionBranches() {
		// 1) DirectJavaCodeEmitter.renderSplitParserAndWrite hitting UnsupportedModelNode (lines 202-204)
		//    and tryProcess hitting IOException on read-only MemoryToolFileSystem (lines 138-156, 255!)
		MemoryToolFileSystem roFs = MemoryToolFileSystem.builder().readOnly(true).build();
		Tool roTool = new Tool(new String[] { "-visitor", "-listener", "-o", "/out" }, roFs);
		final List<String> roErrors = new ArrayList<String>();
		roTool.removeListeners();
		roTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { roErrors.add(String.valueOf(msg)); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar roG = loadGrammar(roTool, "grammar RoEmit;\nstart : A ;\nA : 'a' ;\n");
		roG.fileName = "/RoEmit.g4";
		CodeGenerator roGen = new CodeGenerator(roG);
		assertTrue(DirectJavaCodeEmitter.tryProcess(roGen, 0));
		assertFalse("Read-only FS must record CANNOT_WRITE_FILE error", roErrors.isEmpty());

		// Also renderSplitParserAndWrite with read-only FS (hits writeRendered IOException + skips ctx/lean!)
		MemoryToolFileSystem roSplitFs = MemoryToolFileSystem.builder().readOnly(true).build();
		Tool roSplitTool = new Tool(new String[] { "-split-parser", "-o", "/out" }, roSplitFs);
		final List<String> roSplitErrors = new ArrayList<String>();
		roSplitTool.removeListeners();
		roSplitTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { roSplitErrors.add(String.valueOf(msg)); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar roSplitG = loadGrammar(roSplitTool, "grammar RoSplit;\nstart : A ;\nA : 'a' ;\n");
		roSplitG.fileName = "/RoSplit.g4";
		CodeGenerator roSplitGen = new CodeGenerator(roSplitG);
		ParserFactory spf = new ParserFactory(roSplitGen);
		OutputModelController sctrl = new OutputModelController(spf);
		spf.setController(sctrl);
		ParserFile spFile = (ParserFile) sctrl.buildParserOutputModel(false);
		assertTrue(DirectJavaCodeEmitter.renderSplitParserAndWrite(roSplitGen, 0, 80, spFile));
		assertFalse("Read-only split FS must record write error", roSplitErrors.isEmpty());

		// UnsupportedModelNode inside renderSplitParserAndWrite (lines 202-204!)
		RuleFunction sRf = spFile.parser.funcs.get(0);
		CodeBlockForAlt sOuter = (CodeBlockForAlt) sRf.code.get(0);
		List<SrcOp> savedSOps = sOuter.ops;
		try {
			sOuter.ops = Collections.<SrcOp>singletonList(new DummyUnsupportedOp(spf));
			assertFalse("UnsupportedModelNode must return false from renderSplitParserAndWrite",
				DirectJavaCodeEmitter.renderSplitParserAndWrite(roSplitGen, roSplitTool.errMgr.getNumErrors(), 80, spFile));
		}
		finally {
			sOuter.ops = savedSOps;
		}

		// 2) RuleFunction: getElementFrequenciesForAlt null/fallback paths (lines 620-621, 645-653!)
		//    and collectNonPredRefsBfs with PredAST parent (line 558!)
		Tool rfTool = quietTool();
		Grammar rfG = loadGrammar(rfTool,
			"grammar RfBranches;\n" +
			"start : {true}? A | B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator rfGen = new CodeGenerator(rfG);
		ParserFactory rpf = new ParserFactory(rfGen);
		OutputModelController rctrl = new OutputModelController(rpf);
		rpf.setController(rctrl);
		Rule startRule = rfG.getRule("start");
		ExposedRuleFunction rf = new ExposedRuleFunction(rpf, startRule);

		// Empty AltAST without ALT token type triggers UnsupportedAstShape -> LegacyElementFrequenciesFallback!
		AltAST realAltAst = startRule.alt[1].ast;
		PredAST fakeParent = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		org.antlr.runtime.tree.CommonTree savedParent = realAltAst.parent;
		try {
			realAltAst.parent = fakeParent;
			// Calls collectNonPredRefsBfs with PredAST ancestor (hits line 558!)
			RuleFunction rfWithPredParent = new RuleFunction(rpf, startRule);
			assertNotNull(rfWithPredParent.ruleCtx);
		}
		finally {
			realAltAst.parent = savedParent;
		}

		// DirectElementFrequencies fallback via plain GrammarAST(BLOCK) (not BlockAST) wrapping valid AltAST -> 0 stderr!
		AltAST badAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		GrammarAST plainBlk = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST innerAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		innerAlt.addChild(new org.antlr.v4.tool.ast.TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		plainBlk.addChild(innerAlt);
		badAlt.addChild(plainBlk);
		Tuple2<FrequencySet<String>, FrequencySet<String>> fallbackFreq = rf.callElementFreqs(badAlt);
		assertNotNull("LegacyElementFrequenciesFallback must return non-null tuple", fallbackFreq);
		assertEquals(1, fallbackFreq.getItem2().count("A"));
	}

	@Test
	public void testIter4SurgicalSupportEmitterAndModelBranches() throws Exception {
		// 1) StaticDfaCodeGenSupport L50 (lexer returning null segments) & L60 (parser returning non-null segments)
		Tool tool = quietTool("-static-lexer-dfa", "-static-parser-dfa");
		LexerGrammar predLex = (LexerGrammar) loadGrammar(tool, "lexer grammar PredNullLex;\nA : {true}? 'a' ;\n");
		CodeGenerator plGen = new CodeGenerator(predLex);
		LexerFactory plf = new LexerFactory(plGen);
		OutputModelController plCtrl = new OutputModelController(plf);
		plf.setController(plCtrl);
		LexerFile plFile = (LexerFile) plCtrl.buildLexerOutputModel(false);
		StaticDfaCodeGenSupport.populateStaticLexerDfa(predLex, plFile.lexer);
		assertNull("Predicate-only lexer must leave staticDfaSegments null", plFile.lexer.staticDfaSegments);

		Grammar ambParser = loadGrammar(tool,
			"grammar AmbStaticParser;\nstart : A B | A C ;\nA:'a'; B:'b'; C:'c';\n");
		CodeGenerator apGen = new CodeGenerator(ambParser);
		ParserFactory apf = new ParserFactory(apGen);
		OutputModelController apCtrl = new OutputModelController(apf);
		apf.setController(apCtrl);
		ParserFile apFile = (ParserFile) apCtrl.buildParserOutputModel(false);
		StaticDfaCodeGenSupport.populateStaticParserDfa(ambParser, apFile.parser);
		assertNotNull("Non-LL(1) parser must populate staticDfaSegments", apFile.parser.staticDfaSegments);

		// 2) DirectJavaCodeEmitter L141 & L154: wantsBaseListener/wantsBaseVisitor false AND IO error after listener/visitor
		MemoryToolFileSystem memFs = MemoryToolFileSystem.create();
		Tool noBaseTool = new Tool(new String[] { "-listener", "-visitor", "-o", "/out" }, memFs);
		noBaseTool.removeListeners();
		noBaseTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar nbG = loadGrammar(noBaseTool, "grammar DirectNoBase;\nstart : A ;\nA : 'a' ;\n");
		nbG.fileName = "/DirectNoBase.g4";
		CodeGenerator nbGen = new CodeGenerator(nbG) {
			private JavaTarget noBaseTarget;
			@Override
			public Target getTarget() {
				if (noBaseTarget == null) {
					noBaseTarget = new JavaTarget(this) {
						@Override public boolean wantsBaseListener() { return false; }
						@Override public boolean wantsBaseVisitor() { return false; }
					};
				}
				return noBaseTarget;
			}
		};
		ParserFactory nbPf = new ParserFactory(nbGen);
		OutputModelController nbCtrl = new OutputModelController(nbPf);
		nbPf.setController(nbCtrl);
		assertTrue(DirectJavaCodeEmitter.tryProcess(nbGen, noBaseTool.errMgr.getNumErrors(), nbCtrl));
		assertTrue(memFs.exists("/out/DirectNoBaseListener.java"));
		assertFalse(memFs.exists("/out/DirectNoBaseBaseListener.java"));
		assertTrue(memFs.exists("/out/DirectNoBaseVisitor.java"));
		assertFalse(memFs.exists("/out/DirectNoBaseBaseVisitor.java"));

		// Fail specifically on Listener.java write -> errorCount changes before L141; fail on Visitor.java -> before L154!
		for (final String failSuffix : new String[] { "Listener.java", "Visitor.java" }) {
			final MemoryToolFileSystem delegateFs = MemoryToolFileSystem.create();
			org.antlr.v4.tool.ToolFileSystem failFs = new org.antlr.v4.tool.ToolFileSystem() {
				@Override public boolean exists(String p) { return delegateFs.exists(p); }
				@Override public boolean isDirectory(String p) { return delegateFs.isDirectory(p); }
				@Override public String toAbsolutePath(String p) { return delegateFs.toAbsolutePath(p); }
				@Override public String resolve(String b, String c) { return delegateFs.resolve(b, c); }
				@Override public String parent(String p) { return delegateFs.parent(p); }
				@Override public String fileName(String p) { return delegateFs.fileName(p); }
				@Override public void createDirectories(String p) throws IOException { delegateFs.createDirectories(p); }
				@Override public java.io.InputStream openInputStream(String p) throws IOException { return delegateFs.openInputStream(p); }
				@Override public java.io.OutputStream openOutputStream(String p) throws IOException { return delegateFs.openOutputStream(p); }
				@Override public java.io.Writer openWriter(String p, String enc) throws IOException {
					if (p.endsWith(failSuffix)) {
						throw new IOException("Simulated write failure for " + failSuffix);
					}
					return delegateFs.openWriter(p, enc);
				}
			};
			Tool errTool = new Tool(new String[] { "-listener", "-visitor", "-o", "/out" }, failFs);
			errTool.removeListeners();
			errTool.addListener(new ANTLRToolListener() {
				@Override public void info(String msg) { }
				@Override public void error(ANTLRMessage msg) { }
				@Override public void warning(ANTLRMessage msg) { }
			});
			Grammar eg = loadGrammar(errTool, "grammar FailEmit;\nstart : A ;\nA : 'a' ;\n");
			eg.fileName = "/FailEmit.g4";
			assertTrue(DirectJavaCodeEmitter.tryProcess(new CodeGenerator(eg), errTool.errMgr.getNumErrors()));
			assertTrue(errTool.errMgr.getNumErrors() > 0);
		}

		// 3) JavaTargetSupport L108-109 (cmdLineOptions present without accessLevel + optionAST with null token)
		Tool otherCmdTool = quietTool("-DsuperClass=org.antlr.v4.runtime.Parser");
		Grammar otherCmdG = loadGrammar(otherCmdTool,
			"grammar BadAccOtherCmd;\noptions { accessLevel = bogus; }\nstart : A ;\nA : 'a' ;\n");
		assertNotNull(otherCmdG);
		GrammarAST accOpt = otherCmdG.ast.getOptionAST("accessLevel");
		assertNotNull(accOpt);
		org.antlr.runtime.Token savedTok = accOpt.token;
		try {
			accOpt.token = null;
			JavaTarget jtOther = new JavaTarget(new CodeGenerator(otherCmdG));
			assertEquals("public ", jtOther.normalizeAccessLevel(otherCmdG, "bogus"));
		}
		finally {
			accOpt.token = savedTok;
		}

		// 4) JavaTarget L183, L194, L197 (short hex escape u12, valid braced u{0041}, empty u{}, truncated u)
		JavaTarget jtEsc = new JavaTarget(apGen);
		assertEquals("\\\\u12", jtEsc.getTargetStringLiteralFromANTLRStringLiteral(apGen, "'\\u12'", false));
		assertEquals("A", jtEsc.getTargetStringLiteralFromANTLRStringLiteral(apGen, "'\\u{0041}'", false));
		assertEquals("\\\\u{}", jtEsc.getTargetStringLiteralFromANTLRStringLiteral(apGen, "'\\u{}'", false));
		assertNotNull(jtEsc.getTargetStringLiteralFromANTLRStringLiteral(apGen, "'\\u", false));

		// 5) SerializedATN L54 (non-exact-UTF8 target with -1 EOF transition in serialized ATN)
		Grammar eofG = loadGrammar(quietTool(), "grammar EofSer;\nstart : A EOF ;\nA : 'a' ;\n");
		CodeGenerator legacyGen = new CodeGenerator(eofG) {
			private Target legacyTarget;
			@Override
			public Target getTarget() {
				if (legacyTarget == null) {
					legacyTarget = new JavaTarget(this) {
						@Override public boolean supportsExactUtf8ATNSegments() { return false; }
					};
				}
				return legacyTarget;
			}
		};
		ParserFactory legacyPf = new ParserFactory(legacyGen);
		org.antlr.v4.codegen.model.SerializedATN legacySatn =
			new org.antlr.v4.codegen.model.SerializedATN(legacyPf, eofG.atn, java.util.Arrays.asList(eofG.getRuleNames()));
		assertNull(legacySatn.getCompactSegments());
		assertFalse(legacySatn.serialized.isEmpty());
	}

	@Test
	public void testIter4SurgicalMetadataActionAndModelEdgeBranches() throws Exception {
		// 1) DirectJavaMetadataEmitter L57 & L231 + DirectJavaActionEmitter L690
		LexerGrammar multiModeLex = (LexerGrammar) loadGrammar(quietTool(),
			"lexer grammar MultiModeMeta;\nA : 'a' -> pushMode(M1) ;\nmode M1;\nB : 'b' -> popMode ;\n");
		CodeGenerator mmGen = new CodeGenerator(multiModeLex);
		LexerFactory mmLf = new LexerFactory(mmGen);
		OutputModelController mmCtrl = new OutputModelController(mmLf);
		mmLf.setController(mmCtrl);
		LexerFile mmFile = (LexerFile) mmCtrl.buildLexerOutputModel(false);
		String mmSrc = DirectJavaCodeEmitter.renderToString(mmFile, SourceType.SOURCE, 80);
		assertTrue("Expected mode constant M1=1 in generated lexer: " + mmSrc, mmSrc.contains("M1=1"));

		java.util.Collection<String> savedModes = mmFile.lexer.modes;
		StringBuilder tmpSb = new StringBuilder();
		try {
			mmFile.lexer.modes = null;
			DirectJavaMetadataEmitter.emitLexerFile(new DirectJavaWriter(tmpSb, "\n", 80), mmFile);
			fail("Expected NullPointerException when lexer.modes is null during modeNames emission");
		}
		catch (NullPointerException expected) {
			assertTrue("Expected lexer header prefix emitted before modeNames NPE", tmpSb.length() > 0);
			assertFalse("Mode constant M1=1 must be skipped when modes is null",
				tmpSb.toString().contains("M1=1"));
		}
		finally {
			mmFile.lexer.modes = savedModes;
		}

		// DirectJavaActionEmitter L690: flatSempreds non-empty with sempredFuncs == null
		Grammar predP = loadGrammar(quietTool(), "grammar FlatPredEmit;\ns : {true}? A ;\nA : 'a' ;\n");
		CodeGenerator ppGen = new CodeGenerator(predP);
		ParserFactory ppPf = new ParserFactory(ppGen);
		OutputModelController ppCtrl = new OutputModelController(ppPf);
		ppPf.setController(ppCtrl);
		ParserFile ppFile = (ParserFile) ppCtrl.buildParserOutputModel(false);
		java.util.LinkedHashMap<Rule, org.antlr.v4.codegen.model.RuleSempredFunction> savedSpFuncs = ppFile.parser.sempredFuncs;
		try {
			ppFile.parser.sempredFuncs = null;
			StringBuilder predSb = new StringBuilder();
			DirectJavaActionEmitter.emitSempredDispatch(
				new DirectJavaWriter(predSb, "\n", 80), ppFile.parser, false, "");
			assertTrue(predSb.toString().contains("sempred("));
		}
		finally {
			ppFile.parser.sempredFuncs = savedSpFuncs;
		}

		// 7) Model edge branches: MatchToken (L66, L68), MatchSet (L70), LL1AltBlock (L118, L124),
		//    LL1OptionalBlockSingleAlt (L87, L90), LL1StarBlockSingleAlt (L92, L95, L97), Choice (L185)
		StringBuilder tok300 = new StringBuilder();
		for (int i = 1; i <= 270; i++) {
			tok300.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		StringBuilder range70 = new StringBuilder("T1 | T3");
		for (int i = 100; i <= 200; i++) {
			range70.append(" | T").append(i);
		}
		Grammar modelG = loadGrammar(quietTool(),
			"grammar ModelBranchG;\n" +
			"start : softOpt wideAlt sparseAlt rangeSet eofOpt ;\n" +
			"softOpt : T1<text='kw'>? T3? T4* ;\n" +
			"wideAlt : (T1 | T66 | T130 | T194 | T258) | T2 ;\n" +
			"sparseAlt : (T1 | T66 | T130) | (T2 | T67 | T131) | (T3 | T68) ;\n" +
			"rangeSet : (" + range70 + ") ;\n" +
			"eofOpt : EOF? ;\n" +
			tok300);
		CodeGenerator mGen = new CodeGenerator(modelG);
		ParserFactory mPf = new ParserFactory(mGen);
		OutputModelController mCtrl = new OutputModelController(mPf);
		mPf.setController(mCtrl);
		ParserFile mFile = (ParserFile) mCtrl.buildParserOutputModel(false);
		assertNotNull(mFile);

		// MatchToken with supportsSoftKeywords()==false and EOF<text="x">
		CodeGenerator noSoftGen = new CodeGenerator(modelG) {
			private Target noSoft;
			@Override public Target getTarget() {
				if (noSoft == null) {
					noSoft = new JavaTarget(this) {
						@Override public boolean supportsSoftKeywords() { return false; }
						@Override public boolean supportsFusedStateMatch() { return false; }
					};
				}
				return noSoft;
			}
		};
		ParserFactory nsPf = new ParserFactory(noSoftGen);
		OutputModelController nsCtrl = new OutputModelController(nsPf);
		nsPf.setController(nsCtrl);
		assertNotNull(nsCtrl.buildParserOutputModel(false));

		// MatchToken EOF with text option (L68 !isEOF false!) and empty text option (decodedSoft.isEmpty()!)
		org.antlr.v4.tool.ast.TerminalAST eofWithText = new org.antlr.v4.tool.ast.TerminalAST(
			new CommonToken(ANTLRParser.TOKEN_REF, "EOF"));
		eofWithText.setOption("text", new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'eof'")));
		org.antlr.v4.codegen.model.MatchToken eofSoftMt = new org.antlr.v4.codegen.model.MatchToken(mPf, eofWithText);
		assertTrue(eofSoftMt.isEOF);
		assertNull(eofSoftMt.softKeywordText);

		org.antlr.v4.tool.ast.TerminalAST emptySoftAst = new org.antlr.v4.tool.ast.TerminalAST(
			new CommonToken(ANTLRParser.TOKEN_REF, "T1"));
		emptySoftAst.setOption("text", new GrammarAST(new CommonToken(ANTLRParser.STRING_LITERAL, "''")));
		org.antlr.v4.codegen.model.MatchToken emptySoftMt = new org.antlr.v4.codegen.model.MatchToken(mPf, emptySoftAst);
		assertNull(emptySoftMt.softKeywordText);

		// LL1OptionalBlockSingleAlt L87, L90 & LL1StarBlockSingleAlt L92, L95, L97
		for (RuleFunction rf : mFile.parser.funcs) {
			if (!"softOpt".equals(rf.name)) continue;
			mCtrl.pushCurrentRule(rf);
			try {
				List<SrcOp> st = new ArrayList<SrcOp>(rf.code);
				while (!st.isEmpty()) {
					SrcOp op = st.remove(st.size() - 1);
					if (op instanceof org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt) {
						org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt opt =
							(org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt) op;
						if (opt.getSingleTokenMatch() != null) {
							opt.preamble = null;
							opt.ensureStandardExprIfNeeded(); // L87: preamble == null
							opt.preamble = Collections.<SrcOp>emptyList();
							opt.ensureStandardExprIfNeeded(); // L87: preamble empty
							opt.expr = new org.antlr.v4.codegen.model.CaptureNextTokenType(mPf, "_la"); // non-null expr -> L90 false
							opt.preamble = new ArrayList<SrcOp>();
							opt.addPreambleOp(new org.antlr.v4.codegen.model.CaptureNextTokenType(mPf, "_la"));
						}
					}
					else if (op instanceof org.antlr.v4.codegen.model.LL1StarBlockSingleAlt) {
						org.antlr.v4.codegen.model.LL1StarBlockSingleAlt star =
							(org.antlr.v4.codegen.model.LL1StarBlockSingleAlt) op;
						if (star.getSingleTokenMatch() != null) {
							star.preamble = null;
							star.iteration = null;
							star.ensureStandardLoopExprIfNeeded(); // L92/95: preamble & iteration null
							star.preamble = Collections.<SrcOp>emptyList();
							star.iteration = Collections.<SrcOp>emptyList();
							star.ensureStandardLoopExprIfNeeded(); // L92/95: preamble & iteration empty
							star.loopExpr = new org.antlr.v4.codegen.model.CaptureNextTokenType(mPf, "_la"); // L97 false
							star.iteration = new ArrayList<SrcOp>();
							star.addIterationOp(new org.antlr.v4.codegen.model.CaptureNextTokenType(mPf, "_la"));
						}
					}
					if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) {
						st.addAll(((CodeBlockForAlt) op).ops);
					}
				}
			}
			finally {
				mCtrl.popCurrentRule();
			}
		}

		// 8) ActionTranslator L171 (unclosed '{' -> lastCurly < 0), StarBlock.DirectPrecSwitch L159 (null ll2Arms),
		//    DirectLL2Switch.CollisionArm L279 (null innerCases), CodeBlockForOuterMostAlt L169 (null entryKind)
		CommonToken unclosedTok = new CommonToken(ANTLRParser.ACTION, "{unclosed");
		List<org.antlr.v4.codegen.model.chunk.ActionChunk> unclosedChunks = ActionTranslator.translateAction(
			mPf, mFile.parser.funcs.get(0), unclosedTok, new org.antlr.v4.tool.ast.ActionAST(unclosedTok));
		assertEquals(1, unclosedChunks.size());

		org.antlr.v4.codegen.model.StarBlock.DirectPrecSwitch nullLl2Dps =
			new org.antlr.v4.codegen.model.StarBlock.DirectPrecSwitch(
				1, 1, 2, 2, Collections.<org.antlr.v4.codegen.model.StarBlock.PrecCase>emptyList(),
				new short[] { 0 }, null);
		assertTrue(nullLl2Dps.ll2Arms.isEmpty());

		org.antlr.v4.codegen.model.DirectLL2Switch.CollisionArm nullInnerArm =
			new org.antlr.v4.codegen.model.DirectLL2Switch.CollisionArm("T1", null, null);
		assertTrue(nullInnerArm.innerCases.isEmpty());

		org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt nullKindAlt =
			new org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt(mPf, modelG.getRule("start").alt[1]);
		nullKindAlt.entryKind = null;
		assertEquals("outerAltStandard", nullKindAlt.getEntryTemplate());
		nullKindAlt.entryKind = org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind.STANDARD;
		assertEquals("outerAltStandard", nullKindAlt.getEntryTemplate());
	}
}
