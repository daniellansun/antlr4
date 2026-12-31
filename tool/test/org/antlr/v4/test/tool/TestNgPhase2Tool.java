/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.BoundedRepairErrorStrategy;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ErrorMessageCatalog;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.ResilientErrorStrategy;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.tool.BuildDependencyGenerator;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.junit.Test;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end tool &amp; generated-code tests for Phase P2 ({@code NG7},
 * {@code NG8}, {@code NG9}): bounded repair on generated parsers, declarative
 * {@code .messages} generation/check/compile/injection-defense, and declarative
 * Java 8 typed AST projection ({@code -gen-ast} / {@code -ast-spec}) with
 * {@code FlatCst} &amp; {@code ParserRuleContext} parity.
 */
public class TestNgPhase2Tool {

	private static final String EXPR_GRAMMAR =
		"grammar CalcAst;\n"
		+ "prog : stmts+=stmt+ EOF ;\n"
		+ "stmt : name=ID '=' value=expr ';' # Assign\n"
		+ "     | 'print' value=expr ';'     # Print\n"
		+ "     ;\n"
		+ "expr : left=expr '+' right=term   # Add\n"
		+ "     | term                       # PassTerm\n"
		+ "     ;\n"
		+ "term : INT                        # IntLit\n"
		+ "     | '(' expr ')'               # Paren\n"
		+ "     ;\n"
		+ "ID  : [a-zA-Z]+ ;\n"
		+ "INT : [0-9]+ ;\n"
		+ "WS  : [ \\t\\r\\n]+ -> skip ;\n"
		+ "BAD : . ;\n";

	@Test
	public void ng8ErrorMessagesGenCheckCompileAndInjectionDefense() throws Exception {
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		vfs.putText("/src/CalcAst.g4", EXPR_GRAMMAR);

		// 1. -gen-error-messages via ToolFileSystem VFS
		Tool genTool = new Tool(new String[] {
			"-o", "/out", "-gen-error-messages", "/spec/CalcAst.messages", "/src/CalcAst.g4"
		}, vfs);
		genTool.processGrammarsOnCommandLine();
		assertEquals(0, genTool.getNumErrors());
		assertTrue(vfs.exists("/spec/CalcAst.messages"));
		String generatedTemplate = vfs.readText("/spec/CalcAst.messages");
		assertTrue(generatedTemplate.contains("# witness:"));
		assertTrue(generatedTemplate.contains("stmt#Assign @ match('=')"));

		// 2. -check-error-messages -require-full-coverage succeeds on generated template
		Tool checkTool = new Tool(new String[] {
			"-o", "/out", "-check-error-messages", "/spec/CalcAst.messages",
			"-require-full-coverage", "/src/CalcAst.g4"
		}, vfs);
		checkTool.processGrammarsOnCommandLine();
		assertEquals(0, checkTool.getNumErrors());

		// 3. Reject #altLabel on no_viable_alt and unknown placeholder
		vfs.putText("/spec/bad_alt.messages",
			"stmt#Assign @ no_viable_alt on *\n\"bad\"\n");
		Tool badAltTool = new Tool(new String[] {
			"-o", "/out", "-check-error-messages", "/spec/bad_alt.messages", "/src/CalcAst.g4"
		}, vfs);
		badAltTool.processGrammarsOnCommandLine();
		assertTrue("Expected Tool error for #altLabel on no_viable_alt", badAltTool.getNumErrors() > 0);

		vfs.putText("/spec/bad_ph.messages",
			"stmt#Assign @ match('=') on *\n\"unknown {bogus} placeholder\"\n");
		Tool badPhTool = new Tool(new String[] {
			"-o", "/out", "-check-error-messages", "/spec/bad_ph.messages", "/src/CalcAst.g4"
		}, vfs);
		badPhTool.processGrammarsOnCommandLine();
		assertTrue("Expected Tool error for unknown placeholder", badPhTool.getNumErrors() > 0);

		// 4. Compile catalog containing adversarial JLS §3.3 \u0022 payload & run with ResilientErrorStrategy
		File tmpDir = Files.createTempDirectory("antlr-ng8-test").toFile();
		try {
			File gFile = new File(tmpDir, "CalcAst.g4");
			Files.write(gFile.toPath(), EXPR_GRAMMAR.getBytes(StandardCharsets.UTF_8));
			File msgFile = new File(tmpDir, "CalcAst.messages");
			String catalog =
				"stmt#Assign @ match('=') on *\n"
				+ "\"Missing '=' after {prev}, found {found} (literal \\u0022 safe)\"\n";
			Files.write(msgFile.toPath(), catalog.getBytes(StandardCharsets.UTF_8));

			Tool compTool = new Tool(new String[] {
				"-o", tmpDir.getAbsolutePath(),
				"-compile-error-messages", msgFile.getAbsolutePath(),
				gFile.getAbsolutePath()
			});
			compTool.processGrammarsOnCommandLine();
			assertEquals(0, compTool.getNumErrors());

			// Verify -depend includes CalcAstErrorMessages.java
			Grammar loaded = compTool.loadGrammar(gFile.getAbsolutePath());
			List<File> deps = new BuildDependencyGenerator(compTool, loaded).getGeneratedFileList();
			boolean foundMsgDep = false;
			for (File f : deps) {
				if (f.getName().equals("CalcAstErrorMessages.java")) {
					foundMsgDep = true;
				}
			}
			assertTrue("-depend must include CalcAstErrorMessages.java", foundMsgDep);

			File msgJava = new File(tmpDir, "CalcAstErrorMessages.java");
			assertTrue(msgJava.isFile());
			compileJavaFiles(tmpDir,
				new File(tmpDir, "CalcAstLexer.java"),
				new File(tmpDir, "CalcAstParser.java"),
				new File(tmpDir, "CalcAstListener.java"),
				new File(tmpDir, "CalcAstBaseListener.java"),
				msgJava);

			try (URLClassLoader cl = new URLClassLoader(new URL[] { tmpDir.toURI().toURL() }, getClass().getClassLoader())) {
				ErrorMessageCatalog compiled = (ErrorMessageCatalog)
					cl.loadClass("CalcAstErrorMessages").getField("INSTANCE").get(null);
				Lexer lexer = (Lexer) cl.loadClass("CalcAstLexer")
					.getConstructor(org.antlr.v4.runtime.CharStream.class)
					.newInstance(CharStreams.fromString("x 42;"));
				CommonTokenStream tokens = new CommonTokenStream(lexer);
				Parser parser = (Parser) cl.loadClass("CalcAstParser")
					.getConstructor(TokenStream.class)
					.newInstance(tokens);
				final List<String> errors = new ArrayList<String>();
				parser.removeErrorListeners();
				parser.addErrorListener(new BaseErrorListener() {
					@Override
					public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int pos, String msg, RecognitionException e) {
						errors.add(msg);
					}
				});
				parser.setErrorHandler(new ResilientErrorStrategy(false, null, compiled));
				cl.loadClass("CalcAstParser").getMethod("prog").invoke(parser);
				assertFalse("Expected compiled error message", errors.isEmpty());
				assertTrue("Got: " + errors.get(0),
					errors.get(0).contains("Missing '=' after 'x', found '42'"));
				assertTrue("Escaped unicode literal must survive safely: " + errors.get(0),
					errors.get(0).contains("\\u0022"));
			}
		}
		finally {
			deleteRecursively(tmpDir);
		}
	}

	@Test
	public void ng9AstProjectionFlatCstContextParityAndValidation() throws Exception {
		// 1. Validate spec security rejections (arbitrary Java type, inline cycle, Java keyword)
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		vfs.putText("/src/CalcAst.g4", EXPR_GRAMMAR);

		vfs.putText("/spec/inject.ast",
			"node Evil from term#IntLit { x : java.lang.Runtime <- INT; }\n");
		Tool injTool = new Tool(new String[] {
			"-o", "/out", "-ast-spec", "/spec/inject.ast", "/src/CalcAst.g4"
		}, vfs);
		injTool.processGrammarsOnCommandLine();
		assertTrue("Must reject arbitrary Java type injection", injTool.getNumErrors() > 0);

		vfs.putText("/spec/cycle.ast", "inline expr;\n");
		Tool cycTool = new Tool(new String[] {
			"-o", "/out", "-ast-spec", "/spec/cycle.ast", "/src/CalcAst.g4"
		}, vfs);
		cycTool.processGrammarsOnCommandLine();
		assertTrue("Must reject recursive inline cycle", cycTool.getNumErrors() > 0);

		// 2. Verify 0-byte diff on default CalcAstParser.java with vs without -gen-ast
		MemoryToolFileSystem vfsDefault = MemoryToolFileSystem.create();
		vfsDefault.putText("/src/CalcAst.g4", EXPR_GRAMMAR);
		Tool defTool = new Tool(new String[] { "-o", "/out", "/src/CalcAst.g4" }, vfsDefault);
		defTool.processGrammarsOnCommandLine();
		assertEquals(0, defTool.getNumErrors());

		MemoryToolFileSystem vfsAst = MemoryToolFileSystem.create();
		vfsAst.putText("/src/CalcAst.g4", EXPR_GRAMMAR);
		Tool astOnlyTool = new Tool(new String[] { "-o", "/out", "-gen-ast", "/src/CalcAst.g4" }, vfsAst);
		astOnlyTool.processGrammarsOnCommandLine();
		assertEquals(0, astOnlyTool.getNumErrors());
		assertEquals("Default Parser.java must be 0-byte diff with -gen-ast",
			vfsDefault.readText("/out/CalcAstParser.java"),
			vfsAst.readText("/out/CalcAstParser.java"));

		// 3. End-to-end compile & execute with -flat-cst and companion .ast spec
		File tmpDir = Files.createTempDirectory("antlr-ng9-test").toFile();
		try {
			File gFile = new File(tmpDir, "CalcAst.g4");
			Files.write(gFile.toPath(), EXPR_GRAMMAR.getBytes(StandardCharsets.UTF_8));
			File specFile = new File(tmpDir, "CalcAst.ast");
			String spec =
				"sealed stmt;\n"
				+ "node IntVal from term#IntLit { value : int <- INT; }\n";
			Files.write(specFile.toPath(), spec.getBytes(StandardCharsets.UTF_8));

			Tool tool = new Tool(new String[] {
				"-o", tmpDir.getAbsolutePath(),
				"-flat-cst", "-ast-spec", specFile.getAbsolutePath(),
				gFile.getAbsolutePath()
			});
			tool.processGrammarsOnCommandLine();
			assertEquals(0, tool.getNumErrors());

			Grammar loaded = tool.loadGrammar(gFile.getAbsolutePath());
			List<File> deps = new BuildDependencyGenerator(tool, loaded).getGeneratedFileList();
			boolean hasAst = false;
			boolean hasProj = false;
			for (File f : deps) {
				if (f.getName().equals("CalcAstAst.java")) hasAst = true;
				if (f.getName().equals("CalcAstAstProjector.java")) hasProj = true;
			}
			assertTrue("-depend must include CalcAstAst.java", hasAst);
			assertTrue("-depend must include CalcAstAstProjector.java", hasProj);

			compileJavaFiles(tmpDir,
				new File(tmpDir, "CalcAstLexer.java"),
				new File(tmpDir, "CalcAstParser.java"),
				new File(tmpDir, "CalcAstListener.java"),
				new File(tmpDir, "CalcAstBaseListener.java"),
				new File(tmpDir, "CalcAstAst.java"),
				new File(tmpDir, "CalcAstAstProjector.java"));

			try (URLClassLoader cl = new URLClassLoader(new URL[] { tmpDir.toURI().toURL() }, getClass().getClassLoader())) {
				Class<?> lexerCls = cl.loadClass("CalcAstLexer");
				Class<?> parserCls = cl.loadClass("CalcAstParser");
				Class<?> projCls = cl.loadClass("CalcAstAstProjector");

				String input = "x = 10 + 32; print (7);";
				// Parse via FlatCst
				Lexer l1 = (Lexer) lexerCls.getConstructor(org.antlr.v4.runtime.CharStream.class)
					.newInstance(CharStreams.fromString(input));
				Parser p1 = (Parser) parserCls.getConstructor(TokenStream.class)
					.newInstance(new CommonTokenStream(l1));
				FlatCst flat = (FlatCst) parserCls.getMethod("progFlat").invoke(p1);
				Object astFromFlat = projCls.getMethod("project", FlatCst.class).invoke(null, flat);

				// Parse via standard ParserRuleContext
				Lexer l2 = (Lexer) lexerCls.getConstructor(org.antlr.v4.runtime.CharStream.class)
					.newInstance(CharStreams.fromString(input));
				Parser p2 = (Parser) parserCls.getConstructor(TokenStream.class)
					.newInstance(new CommonTokenStream(l2));
				ParserRuleContext ctx = (ParserRuleContext) parserCls.getMethod("prog").invoke(p2);
				Object astFromCtx = projCls.getMethod("project", ParserRuleContext.class).invoke(null, ctx);

				assertNotNull(astFromFlat);
				assertNotNull(astFromCtx);
				assertEquals(astFromFlat.getClass(), astFromCtx.getClass());
				Field stmtsField = astFromFlat.getClass().getField("stmts");
				List<?> stmtsFlat = (List<?>) stmtsField.get(astFromFlat);
				List<?> stmtsCtx = (List<?>) stmtsField.get(astFromCtx);
				assertEquals(2, stmtsFlat.size());
				assertEquals(2, stmtsCtx.size());
				assertEquals(stmtsFlat.get(0).getClass().getSimpleName(), "Assign");
				assertEquals(stmtsFlat.get(1).getClass().getSimpleName(), "Print");
				assertEquals("x", stmtsFlat.get(0).getClass().getField("name").get(stmtsFlat.get(0)));
				assertEquals("x", stmtsCtx.get(0).getClass().getField("name").get(stmtsCtx.get(0)));

				// Verify IntVal int conversion (10 + 32)
				Object addExpr = stmtsFlat.get(0).getClass().getField("value").get(stmtsFlat.get(0));
				assertEquals("Add", addExpr.getClass().getSimpleName());
				Object rightTerm = addExpr.getClass().getField("right").get(addExpr);
				assertEquals("IntVal", rightTerm.getClass().getSimpleName());
				assertEquals(Integer.valueOf(32), rightTerm.getClass().getField("value").get(rightTerm));

				// Verify error-recovered FlatCst with BoundedRepairErrorStrategy projects cleanly without NPE/AIOOBE
				Lexer lErr = (Lexer) lexerCls.getConstructor(org.antlr.v4.runtime.CharStream.class)
					.newInstance(CharStreams.fromString("x @@ = 5;"));
				Parser pErr = (Parser) parserCls.getConstructor(TokenStream.class)
					.newInstance(new CommonTokenStream(lErr));
				pErr.removeErrorListeners();
				pErr.setErrorHandler(new BoundedRepairErrorStrategy());
				FlatCst errFlat = (FlatCst) parserCls.getMethod("progFlat").invoke(pErr);
				Object errAst = projCls.getMethod("project", FlatCst.class).invoke(null, errFlat);
				assertNotNull("Error-recovered FlatCst must project cleanly", errAst);
				List<?> errStmts = (List<?>) stmtsField.get(errAst);
				assertEquals(1, errStmts.size());
				assertEquals("Assign", errStmts.get(0).getClass().getSimpleName());
				assertEquals("x", errStmts.get(0).getClass().getField("name").get(errStmts.get(0)));
			}
		}
		finally {
			deleteRecursively(tmpDir);
		}
	}

	@Test
	public void ng8ng9RegressionWitnessStateBidiDependInlineOptBeforeReqAndDagCap() throws Exception {
		// 1. NG8: wrong-state witness & trailing escaped quote rejected; -depend lists spec inputs
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		vfs.putText("/src/CalcAst.g4", EXPR_GRAMMAR);
		vfs.putText("/spec/wrong_witness.messages",
			"stmt#Assign @ match('=') on *\n# witness: 'print' ';'\n\"wrong state witness\"\n");
		Tool badWit = new Tool(new String[] {
			"-o", "/out", "-check-error-messages", "/spec/wrong_witness.messages", "/src/CalcAst.g4"
		}, vfs);
		badWit.processGrammarsOnCommandLine();
		assertTrue("Witness hitting wrong ATN state must fail -check-error-messages", badWit.getNumErrors() > 0);

		vfs.putText("/spec/bad_quote.messages",
			"stmt#Assign @ match('=') on *\n\"unterminated\\\"\n");
		Tool badQuote = new Tool(new String[] {
			"-o", "/out", "-check-error-messages", "/spec/bad_quote.messages", "/src/CalcAst.g4"
		}, vfs);
		badQuote.processGrammarsOnCommandLine();
		assertTrue("Trailing escaped quote must be rejected", badQuote.getNumErrors() > 0);

		// BuildDependencyGenerator tracks -compile-error-messages and -ast-spec as non-import input dependencies
		File depTmp = Files.createTempDirectory("antlr-ng89-dep").toFile();
		try {
			File gFile = new File(depTmp, "CalcAst.g4");
			File msgFile = new File(depTmp, "CalcAst.messages");
			File astFile = new File(depTmp, "CalcAst.ast");
			Files.write(gFile.toPath(), EXPR_GRAMMAR.getBytes(StandardCharsets.UTF_8));
			Files.write(msgFile.toPath(), "stmt#Assign @ match('=') on *\n\"ok \\u202E safe\"\n".getBytes(StandardCharsets.UTF_8));
			Files.write(astFile.toPath(), "sealed stmt;\n".getBytes(StandardCharsets.UTF_8));
			Tool depTool = new Tool(new String[] {
				"-o", depTmp.getAbsolutePath(),
				"-compile-error-messages", msgFile.getAbsolutePath(),
				"-ast-spec", astFile.getAbsolutePath(),
				gFile.getAbsolutePath()
			});
			depTool.processGrammarsOnCommandLine();
			assertEquals(0, depTool.getNumErrors());
			Grammar gLoaded = depTool.loadGrammar(gFile.getAbsolutePath());
			List<File> inputs = new BuildDependencyGenerator(depTool, gLoaded).getNonImportDependenciesFileList();
			boolean hasMsgIn = false;
			boolean hasAstIn = false;
			for (File f : inputs) {
				if (f.getName().equals("CalcAst.messages")) hasMsgIn = true;
				if (f.getName().equals("CalcAst.ast")) hasAstIn = true;
			}
			assertTrue("-depend non-import inputs must include -compile-error-messages file", hasMsgIn);
			assertTrue("-depend non-import inputs must include -ast-spec file", hasAstIn);
		}
		finally {
			deleteRecursively(depTmp);
		}

		// 2. NG9: Reject Java keyword AST node name, rule-vs-token mismatch, and exponential 2^N DAG grammar
		vfs.putText("/spec/kw.ast", "node class from term#IntLit { value : int <- INT; }\n");
		Tool kwTool = new Tool(new String[] { "-o", "/out", "-ast-spec", "/spec/kw.ast", "/src/CalcAst.g4" }, vfs);
		kwTool.processGrammarsOnCommandLine();
		assertTrue("Java keyword node name 'class' must be rejected", kwTool.getNumErrors() > 0);

		vfs.putText("/spec/mismatch.ast", "node BadBind from stmt#Assign { name : int <- expr; }\n");
		Tool mmTool = new Tool(new String[] { "-o", "/out", "-ast-spec", "/spec/mismatch.ast", "/src/CalcAst.g4" }, vfs);
		mmTool.processGrammarsOnCommandLine();
		assertTrue("Binding rule ref to primitive int must be rejected", mmTool.getNumErrors() > 0);

		StringBuilder dagG = new StringBuilder("grammar ExpDag;\n");
		StringBuilder dagSpec = new StringBuilder("inline ");
		for (int i = 0; i < 16; i++) {
			dagG.append("r").append(i).append(" : r").append(i + 1).append(" r").append(i + 1).append(" ;\n");
			if (i > 0) {
				if (i > 1) dagSpec.append(", ");
				dagSpec.append("r").append(i);
			}
		}
		dagSpec.append(";\n");
		dagG.append("r16 : ID ;\nID : [a-z]+ ;\n");
		vfs.putText("/src/ExpDag.g4", dagG.toString());
		vfs.putText("/spec/expdag.ast", dagSpec.toString());
		Tool dagTool = new Tool(new String[] { "-o", "/out", "-ast-spec", "/spec/expdag.ast", "/src/ExpDag.g4" }, vfs);
		dagTool.processGrammarsOnCommandLine();
		assertTrue("Exponential 2^N DAG inline rule expansion must be capped cleanly", dagTool.getNumErrors() > 0);

		// 2b. Pruned-literal 2^30 DAG inline expansion (0 raw elements emitted) must also be capped cleanly
		StringBuilder prunedDagG = new StringBuilder("grammar PrunedExpDag;\n");
		StringBuilder prunedDagSpec = new StringBuilder("inline ");
		for (int i = 0; i < 30; i++) {
			prunedDagG.append("r").append(i).append(" : r").append(i + 1).append(" r").append(i + 1).append(" ;\n");
			if (i > 0) {
				if (i > 1) prunedDagSpec.append(", ");
				prunedDagSpec.append("r").append(i);
			}
		}
		prunedDagSpec.append(", r30;\n");
		prunedDagG.append("r30 : ';' ;\n");
		vfs.putText("/src/PrunedExpDag.g4", prunedDagG.toString());
		vfs.putText("/spec/pruneddag.ast", prunedDagSpec.toString());
		Tool prunedDagTool = new Tool(new String[] { "-o", "/out", "-ast-spec", "/spec/pruneddag.ast", "/src/PrunedExpDag.g4" }, vfs);
		prunedDagTool.processGrammarsOnCommandLine();
		assertTrue("Pruned-leaf 2^30 DAG inline traversal must be capped cleanly", prunedDagTool.getNumErrors() > 0);

		// 3. NG9: End-to-end compile & run for inline rule flattening, optional-before-required same-type sibling (ID? ID),
		//    multi-alt subrule (a=ID | b=INT), multi-alt inlined rule, and 3-alt LeftRecursiveRule across BOTH FlatCst and ParserRuleContext!
		String complexG =
			"grammar ComplexAst;\n"
			+ "prog : items+=item+ EOF ;\n"
			+ "item : optTag=ID? mainName=ID '=' val=expr ch=choiceItem wr=wrapItem ';' ;\n"
			+ "choiceItem : (subId=ID | subInt=INT) ;\n"
			+ "wrapItem : multiWrap ;\n"
			+ "expr : left=expr '*' right=expr # Mul\n"
			+ "     | left=expr '+' right=expr # Add\n"
			+ "     | wrapLit                  # Lit\n"
			+ "     ;\n"
			+ "wrapLit : INT ;\n"
			+ "multiWrap : mwId=ID | mwInt=INT ;\n"
			+ "ID  : [a-zA-Z]+ ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "WS  : [ \\t\\r\\n]+ -> skip ;\n";
		String complexSpec =
			"inline wrapLit, multiWrap;\n"
			+ "node LitNode from expr#Lit { num : int <- INT; }\n";
		File runDir = Files.createTempDirectory("antlr-ng9-complex").toFile();
		try {
			File gFile = new File(runDir, "ComplexAst.g4");
			File specFile = new File(runDir, "ComplexAst.ast");
			Files.write(gFile.toPath(), complexG.getBytes(StandardCharsets.UTF_8));
			Files.write(specFile.toPath(), complexSpec.getBytes(StandardCharsets.UTF_8));
			Tool runTool = new Tool(new String[] {
				"-o", runDir.getAbsolutePath(), "-flat-cst",
				"-ast-spec", specFile.getAbsolutePath(),
				gFile.getAbsolutePath()
			});
			runTool.processGrammarsOnCommandLine();
			assertEquals(0, runTool.getNumErrors());

			// Verify non-sealed base class constructor is protected (extensible)
			String astSrc = new String(Files.readAllBytes(new File(runDir, "ComplexAstAst.java").toPath()), StandardCharsets.UTF_8);
			assertTrue("Non-sealed rule base class must expose protected constructor",
				astSrc.contains("protected ExprAst(int startTokenIndex, int stopTokenIndex)"));

			compileJavaFiles(runDir,
				new File(runDir, "ComplexAstLexer.java"),
				new File(runDir, "ComplexAstParser.java"),
				new File(runDir, "ComplexAstListener.java"),
				new File(runDir, "ComplexAstBaseListener.java"),
				new File(runDir, "ComplexAstAst.java"),
				new File(runDir, "ComplexAstAstProjector.java"));

			try (URLClassLoader cl = new URLClassLoader(new URL[] { runDir.toURI().toURL() }, getClass().getClassLoader())) {
				Class<?> lexCls = cl.loadClass("ComplexAstLexer");
				Class<?> parCls = cl.loadClass("ComplexAstParser");
				Class<?> projCls = cl.loadClass("ComplexAstAstProjector");
				String input = "x = 2 + 3 * 4 alpha 7; pub y = 9 88 beta;";

				Lexer l1 = (Lexer) lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class)
					.newInstance(CharStreams.fromString(input));
				Parser p1 = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(l1));
				Object astFlat = projCls.getMethod("project", FlatCst.class).invoke(null, parCls.getMethod("progFlat").invoke(p1));

				Lexer l2 = (Lexer) lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class)
					.newInstance(CharStreams.fromString(input));
				Parser p2 = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(l2));
				Object astCtx = projCls.getMethod("project", ParserRuleContext.class).invoke(null, parCls.getMethod("prog").invoke(p2));

				for (Object rootAst : new Object[] { astFlat, astCtx }) {
					List<?> items = (List<?>) rootAst.getClass().getField("items").get(rootAst);
					assertEquals(2, items.size());
					// First item: optTag omitted -> optTag==null, mainName=="x", choiceItem(subId=="alpha"), wrapItem(mwInt=="7")
					Object item0 = items.get(0);
					assertEquals("ItemNode", item0.getClass().getSimpleName());
					assertEquals(null, item0.getClass().getField("optTag").get(item0));
					assertEquals("x", item0.getClass().getField("mainName").get(item0));
					Object ch0 = item0.getClass().getField("ch").get(item0);
					assertEquals("ChoiceItemNode", ch0.getClass().getSimpleName());
					assertEquals("alpha", ch0.getClass().getField("subId").get(ch0));
					assertEquals(null, ch0.getClass().getField("subInt").get(ch0));
					Object wr0 = item0.getClass().getField("wr").get(item0);
					assertEquals("WrapItemNode", wr0.getClass().getSimpleName());
					assertEquals(null, wr0.getClass().getField("mwId").get(wr0));
					assertEquals("7", wr0.getClass().getField("mwInt").get(wr0));
					// 3-alt left-recursive Add(LitNode(2), Mul(LitNode(3), LitNode(4))) through inlined wrapLit!
					Object add0 = item0.getClass().getField("val").get(item0);
					assertEquals("Add", add0.getClass().getSimpleName());
					Object left0 = add0.getClass().getField("left").get(add0);
					assertEquals("LitNode", left0.getClass().getSimpleName());
					assertEquals(Integer.valueOf(2), left0.getClass().getField("num").get(left0));
					Object mul0 = add0.getClass().getField("right").get(add0);
					assertEquals("Mul", mul0.getClass().getSimpleName());
					Object mulR = mul0.getClass().getField("right").get(mul0);
					assertEquals("LitNode", mulR.getClass().getSimpleName());
					assertEquals(Integer.valueOf(4), mulR.getClass().getField("num").get(mulR));
					// Second item: optTag=="pub", mainName=="y", choiceItem(subInt=="88"), wrapItem(mwId=="beta")
					Object item1 = items.get(1);
					assertEquals("ItemNode", item1.getClass().getSimpleName());
					assertEquals("pub", item1.getClass().getField("optTag").get(item1));
					assertEquals("y", item1.getClass().getField("mainName").get(item1));
					Object ch1 = item1.getClass().getField("ch").get(item1);
					assertEquals("ChoiceItemNode", ch1.getClass().getSimpleName());
					assertEquals(null, ch1.getClass().getField("subId").get(ch1));
					assertEquals("88", ch1.getClass().getField("subInt").get(ch1));
					Object wr1 = item1.getClass().getField("wr").get(item1);
					assertEquals("WrapItemNode", wr1.getClass().getSimpleName());
					assertEquals("beta", wr1.getClass().getField("mwId").get(wr1));
					assertEquals(null, wr1.getClass().getField("mwInt").get(wr1));
				}
			}
		}
		finally {
			deleteRecursively(runDir);
		}
	}

	@Test
	public void ng9SetNotUnlabeledMultiAltAndJavaG4Parity() throws Exception {
		// 1. Token SET (ID | INT), negated NOT (~SEMI), and unlabeled multi-alt rules across FlatCst & ParserRuleContext
		String miniG =
			"grammar MiniSetNot;\n"
			+ "prog : setRule notRule multiRule EOF ;\n"
			+ "setRule : (ID | INT) ;\n"
			+ "notRule : ~SEMI ;\n"
			+ "multiRule : ID ';' | INT ';' ;\n"
			+ "SEMI : ';' ;\n"
			+ "ID   : [a-zA-Z]+ ;\n"
			+ "INT  : [0-9]+ ;\n"
			+ "WS   : [ \\t\\r\\n]+ -> skip ;\n";
		File miniDir = Files.createTempDirectory("antlr-ng9-setnot").toFile();
		try {
			File gFile = new File(miniDir, "MiniSetNot.g4");
			Files.write(gFile.toPath(), miniG.getBytes(StandardCharsets.UTF_8));
			Tool t = new Tool(new String[] { "-o", miniDir.getAbsolutePath(), "-flat-cst", "-gen-ast", gFile.getAbsolutePath() });
			t.processGrammarsOnCommandLine();
			assertEquals(0, t.getNumErrors());
			compileJavaFiles(miniDir,
				new File(miniDir, "MiniSetNotLexer.java"),
				new File(miniDir, "MiniSetNotParser.java"),
				new File(miniDir, "MiniSetNotListener.java"),
				new File(miniDir, "MiniSetNotBaseListener.java"),
				new File(miniDir, "MiniSetNotAst.java"),
				new File(miniDir, "MiniSetNotAstProjector.java"));
			try (URLClassLoader cl = new URLClassLoader(new URL[] { miniDir.toURI().toURL() }, getClass().getClassLoader())) {
				Class<?> lexCls = cl.loadClass("MiniSetNotLexer");
				Class<?> parCls = cl.loadClass("MiniSetNotParser");
				Class<?> projCls = cl.loadClass("MiniSetNotAstProjector");
				for (String[] pair : new String[][] {
					{ "abc xyz def;", "MultiRuleAlt1" },
					{ "42 abc 99;", "MultiRuleAlt2" }
				}) {
					Lexer l1 = (Lexer) lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString(pair[0]));
					Parser p1 = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(l1));
					Object astFlat = projCls.getMethod("project", FlatCst.class).invoke(null, parCls.getMethod("progFlat").invoke(p1));
					Lexer l2 = (Lexer) lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString(pair[0]));
					Parser p2 = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(l2));
					Object astCtx = projCls.getMethod("project", ParserRuleContext.class).invoke(null, parCls.getMethod("prog").invoke(p2));
					for (Object root : new Object[] { astFlat, astCtx }) {
						assertEquals("ProgNode", root.getClass().getSimpleName());
						assertEquals("SetRuleNode", root.getClass().getField("setRule").get(root).getClass().getSimpleName());
						assertEquals("NotRuleNode", root.getClass().getField("notRule").get(root).getClass().getSimpleName());
						assertEquals(pair[1], root.getClass().getField("multiRule").get(root).getClass().getSimpleName());
					}
				}
			}
		}
		finally {
			deleteRecursively(miniDir);
		}

		// 2. End-to-end real Java.g4 AST projection parity across FlatCst & ParserRuleContext (0 Error nodes!)
		File javaG4 = new File("perf-testsuite/src/org/antlr/v4/test/runtime/java/api/Java.g4");
		if (!javaG4.exists()) {
			javaG4 = new File("../perf-testsuite/src/org/antlr/v4/test/runtime/java/api/Java.g4");
		}
		assertTrue("Java.g4 fixture must exist", javaG4.exists());
		File javaDir = Files.createTempDirectory("antlr-ng9-javag4").toFile();
		try {
			File copyG4 = new File(javaDir, "Java.g4");
			Files.copy(javaG4.toPath(), copyG4.toPath());
			Tool jt = new Tool(new String[] { "-o", javaDir.getAbsolutePath(), "-flat-cst", "-gen-ast", copyG4.getAbsolutePath() });
			jt.processGrammarsOnCommandLine();
			assertEquals(0, jt.getNumErrors());
			compileJavaFiles(javaDir,
				new File(javaDir, "JavaLexer.java"),
				new File(javaDir, "JavaParser.java"),
				new File(javaDir, "JavaListener.java"),
				new File(javaDir, "JavaBaseListener.java"),
				new File(javaDir, "JavaAst.java"),
				new File(javaDir, "JavaAstProjector.java"));
			try (URLClassLoader cl = new URLClassLoader(new URL[] { javaDir.toURI().toURL() }, getClass().getClassLoader())) {
				Class<?> lexCls = cl.loadClass("JavaLexer");
				Class<?> parCls = cl.loadClass("JavaParser");
				Class<?> projCls = cl.loadClass("JavaAstProjector");
				String sample = "abstract class Foo { void m() { Object a = new Foo(); int[] b = new int[10]; } abstract int bar(); }";
				Lexer l1 = (Lexer) lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString(sample));
				Parser p1 = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(l1));
				Object astFlat = projCls.getMethod("project", FlatCst.class).invoke(null, parCls.getMethod("compilationUnitFlat").invoke(p1));
				Lexer l2 = (Lexer) lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString(sample));
				Parser p2 = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(l2));
				Object astCtx = projCls.getMethod("project", ParserRuleContext.class).invoke(null, parCls.getMethod("compilationUnit").invoke(p2));

				int[] flatCounts = countAstNodesAndErrors(astFlat);
				int[] ctxCounts = countAstNodesAndErrors(astCtx);
				assertTrue("Java.g4 FlatCst->AST must produce rich AST (> 30 nodes)", flatCounts[0] > 30);
				assertEquals("Java.g4 FlatCst->AST must have 0 error nodes", 0, flatCounts[1]);
				assertEquals("Java.g4 Ctx->AST must have 0 error nodes", 0, ctxCounts[1]);
				assertEquals("Java.g4 FlatCst->AST and Ctx->AST must produce identical node count", flatCounts[0], ctxCounts[0]);
			}
		}
		finally {
			deleteRecursively(javaDir);
		}
	}

	private static int[] countAstNodesAndErrors(Object root) throws Exception {
		int[] counts = new int[2];
		List<Object> work = new ArrayList<Object>();
		work.add(root);
		while (!work.isEmpty()) {
			Object cur = work.remove(work.size() - 1);
			if (cur == null) continue;
			counts[0]++;
			if (cur.getClass().getSimpleName().startsWith("Error")) {
				counts[1]++;
			}
			for (java.lang.reflect.Field f : cur.getClass().getFields()) {
				Object v = f.get(cur);
				if (v instanceof List) {
					for (Object item : (List<?>) v) {
						if (item != null && item.getClass().getName().contains("Ast$")) {
							work.add(item);
						}
					}
				}
				else if (v != null && v.getClass().getName().contains("Ast$")) {
					work.add(v);
				}
			}
		}
		return counts;
	}

	private static void compileJavaFiles(File outDir, File... files) throws Exception {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK javac required", compiler);
		List<String> args = new ArrayList<String>();
		args.add("-cp");
		args.add(System.getProperty("java.class.path") + File.pathSeparator + outDir.getAbsolutePath());
		args.add("-d");
		args.add(outDir.getAbsolutePath());
		for (File f : files) {
			args.add(f.getAbsolutePath());
		}
		int rc = compiler.run(null, null, null, args.toArray(new String[args.size()]));
		assertEquals("javac failed for generated NG8/NG9 classes", 0, rc);
	}

	private static void deleteRecursively(File f) {
		if (f == null || !f.exists()) return;
		if (f.isDirectory()) {
			File[] children = f.listFiles();
			if (children != null) {
				for (File c : children) deleteRecursively(c);
			}
		}
		f.delete();
	}
}
