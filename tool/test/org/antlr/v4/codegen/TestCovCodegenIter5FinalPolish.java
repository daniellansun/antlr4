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
}
