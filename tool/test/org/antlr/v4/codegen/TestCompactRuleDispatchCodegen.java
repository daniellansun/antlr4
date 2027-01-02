/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.STGroup;

import java.io.File;
import java.io.StringWriter;
import java.io.Writer;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verification suite for opt-in {@link Target#supportsCompactRuleDispatch()}
 * ({@code CG-1}): unlabeled left-recursive {@code pushNewRecursionContext}
 * hoisting and unlabeled non-LL(1) {@code AltBlock}
 * {@code enterOuterAlt(_localctx, _alt)} hoisting, DirectJava vs. ST4 0-byte
 * parity, multi-mode ({@code -split-parser}, {@code -flat-cst},
 * {@code -green-cst}, {@code -bounded-ll2}) compatibility, and negative guards.
 */
public class TestCompactRuleDispatchCodegen {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	private static final String MIXED_GRAMMAR =
		"grammar DispatchMix;\n"
		+ "prog : stmt+ EOF ;\n"
		// 3-alt non-LL(1) unlabeled rule -> hoists enterOuterAlt(_localctx, _alt)
		+ "stmt : ID '=' expr ';'\n"
		+ "     | ID '(' expr ')' ';'\n"
		+ "     | ID '[' expr ']' ';'\n"
		+ "     ;\n"
		// Unlabeled left-rec rule (directPrecSwitch eligible) -> hoists pushNewRecursionContext
		+ "expr : expr '*' expr\n"
		+ "     | expr '+' expr\n"
		+ "     | expr '-' expr\n"
		+ "     | ID\n"
		+ "     | NUM\n"
		+ "     ;\n"
		// Unlabeled left-rec rule with overlapping prefix (AltBlock inside StarBlock) -> hoists pushNewRecursionContext
		+ "chain : chain '.' ID '(' ')'\n"
		+ "      | chain '.' ID '[' NUM ']'\n"
		+ "      | chain '.' ID\n"
		+ "      | ID\n"
		+ "      ;\n"
		// Negative guards: MUST NOT hoist!
		+ "labeledLr : labeledLr '+' labeledLr # Add\n"
		+ "          | labeledLr '*' labeledLr # Mul\n"
		+ "          | NUM                     # Num\n"
		+ "          ;\n"
		+ "refLabelLr : a=refLabelLr '+' b=refLabelLr\n"
		+ "           | refLabelLr '*' refLabelLr\n"
		+ "           | NUM\n"
		+ "           ;\n"
		+ "twoAlt : ID '=' NUM | ID ':' NUM ;\n"
		+ "labeledAlt : ID '=' NUM # Eq | ID ':' NUM # Col | ID '?' NUM # Q ;\n"
		+ "singleLr : singleLr '+' NUM | NUM ;\n"
		+ "ID : [a-z]+ ;\n"
		+ "NUM : [0-9]+ ;\n"
		+ "WS : [ \\t\\r\\n]+ -> skip ;\n";

	@Test
	public void testTargetDefaultFalseJavaTargetTrueAndDirectVsSt4ByteIdentity() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool baseTool = ToolTestSupport.newQuietTool(eq);
		Grammar g = baseTool.createGrammar(baseTool.parse("DispatchMix.g4", new ANTLRStringStream(MIXED_GRAMMAR)));
		g.fileName = "DispatchMix.g4";
		baseTool.process(g, false);
		assertEquals("unexpected errors: " + eq.errors, 0, eq.errors.size());

		// 1. Base Target defaults to false; JavaTarget overrides to true
		CodeGenerator cg = new CodeGenerator(g);
		Target baseStub = new Target(cg, "Stub") {
			@Override public int getInlineTestSetWordSize() { return 64; }
			@Override protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {}
			@Override public String encodeIntAsCharEscape(int v) { return ""; }
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator gen, String literal, boolean addQuotes) { return literal; }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(org.antlr.v4.tool.ast.GrammarAST idNode) { return false; }
		};
		assertFalse("base Target.supportsCompactRuleDispatch must default to false", baseStub.supportsCompactRuleDispatch());
		assertTrue("JavaTarget.supportsCompactRuleDispatch must return true", new JavaTarget(cg).supportsCompactRuleDispatch());

		// 2. DirectJava output MUST match ST4 fallback output byte-for-byte with CG-1 active!
		Map<String, String> directFiles = generateInMemory(MIXED_GRAMMAR, false);
		Map<String, String> st4Files = generateInMemory(MIXED_GRAMMAR, true);
		String directParser = directFiles.get("DispatchMixParser.java");
		String st4Parser = st4Files.get("DispatchMixParser.java");
		assertNotNull(directParser);
		assertEquals("DirectJava and ST4 must produce byte-identical parser with CG-1", st4Parser, directParser);

		// 3. Verify positive hoisting & negative non-hoisting on generated source
		assertTrue("stmt should hoist enterOuterAlt(_localctx, _alt)",
			directParser.contains("enterOuterAlt(_localctx, _alt);"));
		assertTrue("expr directPrecSwitch should guard if (_alt < 0) before hoisted push",
			directParser.contains("if (_alt < 0) _alt = _syncPredict("));
		// expr has 3 op alts -> exactly 1 pushNewRecursionContext for RULE_expr!
		assertEquals(1, countOccurrences(directParser, "pushNewRecursionContext(_localctx, _startState, RULE_expr);"));
		// chain has 3 op alts (AltBlock inside StarBlock) -> exactly 1 pushNewRecursionContext for RULE_chain!
		assertEquals(1, countOccurrences(directParser, "pushNewRecursionContext(_localctx, _startState, RULE_chain);"));
		// refLabelLr has a=refLabelLr -> MUST NOT hoist (2 op alts -> 2 pushNewRecursionContext calls)
		assertEquals(2, countOccurrences(directParser, "pushNewRecursionContext(_localctx, _startState, RULE_refLabelLr);"));
		// labeledLr has # Add / # Mul -> MUST NOT hoist (2 op alts -> 2 pushNewRecursionContext calls)
		assertEquals(2, countOccurrences(directParser, "pushNewRecursionContext(_localctx, _startState, RULE_labeledLr);"));
		// twoAlt has only 2 alts -> compactTwoAlt, not hoisted
		assertFalse(directParser.contains("enterOuterAlt(_localctx, _alt);\n\t\t\t// twoAlt"));

		// 4. Verify disabling supportsCompactRuleDispatch() restores unhoisted output cleanly
		Map<String, String> disabledFiles = generateWithCustomTarget(MIXED_GRAMMAR, false);
		String disabledParser = disabledFiles.get("DispatchMixParser.java");
		assertNotNull(disabledParser);
		assertFalse("disabled CG-1 must not emit hoisted enterOuterAlt(_localctx, _alt)",
			disabledParser.contains("enterOuterAlt(_localctx, _alt);"));
		assertEquals("disabled CG-1 must emit 3 pushNewRecursionContext for RULE_expr",
			3, countOccurrences(disabledParser, "pushNewRecursionContext(_localctx, _startState, RULE_expr);"));
		assertEquals("disabled CG-1 must emit 3 pushNewRecursionContext for RULE_chain",
			3, countOccurrences(disabledParser, "pushNewRecursionContext(_localctx, _startState, RULE_chain);"));
	}

	@Test
	public void testMultiModeSplitFlatGreenBoundedLl2AndOutlinerEstimatorParity() throws Exception {
		// 1. Combined -split-parser -flat-cst -green-cst -bounded-ll2 DirectJava vs ST4 parity
		Map<String, String> directMulti = generateInMemory(MIXED_GRAMMAR, false,
			"-split-parser", "-flat-cst", "-green-cst", "-bounded-ll2");
		Map<String, String> st4Multi = generateInMemory(MIXED_GRAMMAR, true,
			"-split-parser", "-flat-cst", "-green-cst", "-bounded-ll2");
		assertEquals("split+flat+green+ll2 file sets must match", st4Multi.keySet(), directMulti.keySet());
		for (String name : st4Multi.keySet()) {
			assertEquals("DirectJava vs ST4 mismatch on " + name, st4Multi.get(name), directMulti.get(name));
		}
		String lean = directMulti.get("DispatchMixParser.java");
		assertNotNull(lean);
		assertTrue("split-parser hoisted push must qualify context prefix",
			lean.contains("_localctx = new DispatchMixParserContexts.ExprContext(_parentctx, _parentState);"));
		assertTrue(lean.contains("enterOuterAlt(_localctx, _alt);"));

		// 2. Direct HugeRuleArmScanner & RuleBytecodeEstimator coverage on hoisted AltBlock & StarBlock
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar g = tool.createGrammar(tool.parse("Est.g4", new ANTLRStringStream(MIXED_GRAMMAR)));
		g.fileName = "Est.g4";
		tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = new OutputModelController(new ParserFactory(gen));
		((ParserFactory) ctrl.delegate).setController(ctrl);
		ParserFile pf = (ParserFile) ctrl.buildParserOutputModel(false);
		assertNotNull(pf);
		AltBlock hoistedOuterBlock = null;
		StarBlock hoistedStarBlock = null;
		AltBlock hoistedAltRecBlock = null;
		for (RuleFunction rf : pf.parser.funcs) {
			int est = RuleBytecodeEstimator.estimate(rf, g);
			assertTrue("positive bytecode estimate expected for " + rf.name, est > 0);
			for (org.antlr.v4.codegen.model.SrcOp op : rf.code) {
				if (op instanceof AltBlock && ((AltBlock) op).hoistedOuterAlt) {
					hoistedOuterBlock = (AltBlock) op;
					assertTrue(JavaCompactLayoutOptimizer.mightReachHugeLimit(rf) || est > 0);
				}
				if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) {
					for (org.antlr.v4.codegen.model.SrcOp inner : ((CodeBlockForAlt) op).ops) {
						if (inner instanceof StarBlock) {
							StarBlock sb = (StarBlock) inner;
							if (sb.hoistedRecRuleName != null) {
								hoistedStarBlock = sb;
							}
							else if (sb.alts != null && !sb.alts.isEmpty() && sb.alts.get(0).ops != null) {
								for (org.antlr.v4.codegen.model.SrcOp nested : sb.alts.get(0).ops) {
									if (nested instanceof AltBlock && ((AltBlock) nested).hoistedRecRuleName != null) {
										hoistedAltRecBlock = (AltBlock) nested;
									}
								}
							}
						}
					}
				}
			}
		}
		assertNotNull("expected hoistedOuterAlt on stmt", hoistedOuterBlock);
		assertNotNull("expected hoistedRecRuleName on expr StarBlock", hoistedStarBlock);
		assertNotNull("expected hoistedRecRuleName on chain AltBlock", hoistedAltRecBlock);
		// Exercise HugeRuleArmScanner.scanChoiceHeader for all 3 hoisted shapes via wrapper AltBlock arms
		java.util.List<CodeBlockForAlt> wrapperAlts = new java.util.ArrayList<CodeBlockForAlt>();
		for (org.antlr.v4.codegen.model.SrcOp hoisted : new org.antlr.v4.codegen.model.SrcOp[] {
				hoistedOuterBlock, hoistedStarBlock, hoistedAltRecBlock }) {
			CodeBlockForAlt arm = new CodeBlockForAlt(ctrl.delegate);
			arm.ops = new java.util.ArrayList<org.antlr.v4.codegen.model.SrcOp>(Collections.singletonList(hoisted));
			wrapperAlts.add(arm);
		}
		AltBlock wrapper = new AltBlock(ctrl.delegate, hoistedOuterBlock.ast, wrapperAlts);
		java.util.List<HugeRuleArmScanner.ArmCandidate> cands =
			new java.util.ArrayList<HugeRuleArmScanner.ArmCandidate>();
		HugeRuleArmScanner.collectCandidates(Collections.<org.antlr.v4.codegen.model.SrcOp>singletonList(wrapper), g, cands);
		// hoistedOuterBlock arm is outline-safe (needsAltLocal=true); hoisted left-rec wrapper arms are rejected
		boolean sawOuterCand = false;
		for (HugeRuleArmScanner.ArmCandidate cand : cands) {
			if (cand.arm == wrapperAlts.get(0)) {
				sawOuterCand = true;
				assertTrue("hoistedOuterAlt arm must require _alt local", cand.info.needsAltLocal);
			}
			assertFalse("hoisted StarBlock wrapper arm must not be outlined", cand.arm == wrapperAlts.get(1));
			assertFalse("hoisted AltBlock wrapper arm must not be outlined", cand.arm == wrapperAlts.get(2));
		}
		assertTrue("expected hoistedOuterAlt wrapper arm to be outline-safe", sawOuterCand);
	}

	@Test
	public void testGeneratedParserCompilesAndProducesIdenticalParseTreesOnValidAndErrorInputs() throws Exception {
		Map<String, String> onFiles = generateWithCustomTarget(MIXED_GRAMMAR, true);
		Map<String, String> offFiles = generateWithCustomTarget(MIXED_GRAMMAR, false);
		File onDir = compileParserSet("cg1_on", onFiles);
		File offDir = compileParserSet("cg1_off", offFiles);

		String[] inputs = {
			"x = a + b * c - d; y(a * b + c); z[a - b];",
			"x = a + ; y(b); z[1];",
			"a = 1 + 2 * 3 - 4;"
		};
		for (String input : inputs) {
			assertEquals("prog parse tree + altNumber parity mismatch for: " + input,
				runCompiledRule(offDir, "prog", input), runCompiledRule(onDir, "prog", input));
		}
		for (String chainInput : new String[] { "a.b().c[1].d", "a.b[2].c()", "a.b(" }) {
			assertEquals("chain parse tree + altNumber parity mismatch for: " + chainInput,
				runCompiledRule(offDir, "chain", chainInput), runCompiledRule(onDir, "chain", chainInput));
		}
	}

	private File compileParserSet(String name, Map<String, String> files) throws Exception {
		File dir = tmp.newFolder(name);
		java.util.List<String> args = new java.util.ArrayList<String>();
		args.add("-cp");
		args.add(System.getProperty("java.class.path"));
		args.add("-d");
		args.add(dir.getAbsolutePath());
		for (Map.Entry<String, String> e : files.entrySet()) {
			if (e.getKey().endsWith(".java")) {
				File f = new File(dir, e.getKey());
				Files.write(f.toPath(), e.getValue().getBytes(StandardCharsets.UTF_8));
				args.add(f.getAbsolutePath());
			}
		}
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK JavaCompiler required", compiler);
		assertEquals("generated parser compilation failed for " + name,
			0, compiler.run(null, null, null, args.toArray(new String[0])));
		return dir;
	}

	private static String runCompiledRule(File classesDir, String ruleName, String input) throws Exception {
		try (URLClassLoader cl = new URLClassLoader(
				new URL[] { classesDir.toURI().toURL() }, TestCompactRuleDispatchCodegen.class.getClassLoader())) {
			Class<?> lexCls = cl.loadClass("DispatchMixLexer");
			Class<?> parCls = cl.loadClass("DispatchMixParser");
			org.antlr.v4.runtime.CharStream cs = org.antlr.v4.runtime.CharStreams.fromString(input);
			org.antlr.v4.runtime.Lexer lex = (org.antlr.v4.runtime.Lexer) lexCls
				.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(cs);
			lex.removeErrorListeners();
			org.antlr.v4.runtime.CommonTokenStream cts = new org.antlr.v4.runtime.CommonTokenStream(lex);
			org.antlr.v4.runtime.Parser par = (org.antlr.v4.runtime.Parser) parCls
				.getConstructor(org.antlr.v4.runtime.TokenStream.class).newInstance(cts);
			par.removeErrorListeners();
			org.antlr.v4.runtime.ParserRuleContext tree =
				(org.antlr.v4.runtime.ParserRuleContext) parCls.getMethod(ruleName).invoke(par);
			StringBuilder alts = new StringBuilder();
			collectAltNumbers(tree, alts);
			return tree.toStringTree(par) + "|" + alts;
		}
	}

	private static void collectAltNumbers(org.antlr.v4.runtime.tree.ParseTree node, StringBuilder out) {
		if (node instanceof org.antlr.v4.runtime.ParserRuleContext) {
			org.antlr.v4.runtime.ParserRuleContext ctx = (org.antlr.v4.runtime.ParserRuleContext) node;
			out.append(ctx.getRuleIndex()).append(':').append(ctx.getAltNumber()).append(',');
		}
		for (int i = 0; i < node.getChildCount(); i++) {
			collectAltNumbers(node.getChild(i), out);
		}
	}

	private static Map<String, String> generateInMemory(String grammarText, boolean forceSt4, String... extraArgs) {
		final Map<String, StringWriter> writers = new LinkedHashMap<String, StringWriter>();
		ErrorQueue eq = new ErrorQueue();
		Tool tool = new Tool(extraArgs) {
			@Override
			public Writer getOutputFileWriter(Grammar g, String fileName) {
				StringWriter sw = new StringWriter();
				writers.put(fileName, sw);
				return sw;
			}
		};
		tool.removeListeners();
		tool.addListener(eq);
		boolean prevTrack = STGroup.trackCreationEvents;
		try {
			if (forceSt4) {
				STGroup.trackCreationEvents = true;
			}
			Grammar g = tool.createGrammar(tool.parse("DispatchMix.g4", new ANTLRStringStream(grammarText)));
			g.fileName = "DispatchMix.g4";
			tool.process(g, true);
			assertEquals("unexpected errors: " + eq.errors, 0, eq.errors.size());
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
		}
		Map<String, String> out = new LinkedHashMap<String, String>();
		for (Map.Entry<String, StringWriter> e : writers.entrySet()) {
			out.put(e.getKey(), e.getValue().toString());
		}
		return out;
	}

	private static Map<String, String> generateWithCustomTarget(String grammarText, final boolean enableCompactDispatch) {
		final Map<String, StringWriter> writers = new LinkedHashMap<String, StringWriter>();
		ErrorQueue eq = new ErrorQueue();
		Tool tool = new Tool(new String[] { "-no-listener" }) {
			@Override
			public Writer getOutputFileWriter(Grammar g, String fileName) {
				StringWriter sw = new StringWriter();
				writers.put(fileName, sw);
				return sw;
			}
		};
		tool.removeListeners();
		tool.addListener(eq);
		Grammar g = tool.createGrammar(tool.parse("DispatchMix.g4", new ANTLRStringStream(grammarText)));
		g.fileName = "DispatchMix.g4";
		tool.process(g, false);
		assertEquals("unexpected errors: " + eq.errors, 0, eq.errors.size());
		if (g.implicitLexer != null) {
			CodeGenerator lexGen = new CodeGenerator(tool, g.implicitLexer, "Java");
			lexGen.writeRecognizer(lexGen.generateLexer(), false);
		}
		CodeGenerator gen = new CodeGenerator(tool, g, "Java") {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override
					public boolean supportsCompactRuleDispatch() {
						return enableCompactDispatch;
					}
				};
			}
		};
		gen.writeRecognizer(gen.generateParser(), false);
		Map<String, String> out = new LinkedHashMap<String, String>();
		for (Map.Entry<String, StringWriter> e : writers.entrySet()) {
			out.put(e.getKey(), e.getValue().toString());
		}
		return out;
	}

	private static int countOccurrences(String text, String needle) {
		int count = 0;
		int idx = 0;
		while ((idx = text.indexOf(needle, idx)) >= 0) {
			count++;
			idx += needle.length();
		}
		return count;
	}
}
