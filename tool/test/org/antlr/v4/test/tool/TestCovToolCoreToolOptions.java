/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link Tool} CLI option dispatch, host
 * directory validation, and {@code tokenVocab} topological sorting.
 */
public class TestCovToolCoreToolOptions {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final class ExposedTool extends Tool {
		ExposedTool(String[] args) {
			super(args);
		}

		boolean hasOutputDir() {
			return haveOutputDir;
		}

		boolean isReturnDontExit() {
			return return_dont_exit;
		}

		List<String> getGrammarFiles() {
			return grammarFiles;
		}
	}

	@Test
	public void testAllCliBooleanAndStringFlagsAndValidationErrors() throws Exception {
		File outDir = tmp.newFolder("out");
		File libDir = tmp.newFolder("lib");
		File regularFile = tmp.newFile("not_a_dir.txt");
		File missingDir = new File(tmp.getRoot(), "does_not_exist");

		// 1. Exercise all built-in boolean & string flags with STFlagGuard protecting -XdbgST
		ToolTestSupport.STFlagGuard stGuard = ToolTestSupport.guardSTFlags();
		try {
			ExposedTool t = new ExposedTool(new String[] {
				"-o", outDir.getAbsolutePath() + File.separator,
				"-lib", libDir.getAbsolutePath() + File.separator,
				"-atn",
				"-encoding", "UTF-8",
				"-message-format", "gnu",
				"-long-messages",
				"-listener",
				"-no-listener",
				"-visitor",
				"-no-visitor",
				"-split-parser",
				"-flat-cst",
				"-green-cst",
				"-static-lexer-dfa",
				"-static-parser-dfa",
				"-bounded-ll2",
				"-perf-lint",
				"-diag-ambiguity",
				"-require-full-coverage",
				"-gen-ast",
				"-package", "com.example.gen",
				"-depend",
				"-Werror",
				"-XdbgST",
				"-XdbgSTWait",
				"-Xforce-atn",
				"-Xlog",
				"-Xexact-output-dir",
				"-gen-error-messages", "out.messages",
				"-check-error-messages", "in.messages",
				"-compile-error-messages", "in.messages",
				"-ast-spec", "spec.ast",
				"-Dlanguage=Java",
				"A.g4",
				"A.g4" // duplicate deduplicated
			});
			assertEquals(outDir.getAbsolutePath(), t.outputDirectory);
			assertEquals(libDir.getAbsolutePath(), t.libDirectory);
			assertTrue(t.hasOutputDir());
			assertTrue(t.generate_ATN_dot);
			assertEquals("UTF-8", t.grammarEncoding);
			assertEquals("gnu", t.msgFormat);
			assertTrue(t.longMessages);
			assertFalse(t.gen_listener);
			assertFalse(t.gen_visitor);
			assertTrue(t.gen_split_parser);
			assertTrue(t.gen_flat_cst);
			assertTrue(t.gen_green_cst);
			assertTrue(t.gen_static_lexer_dfa);
			assertTrue(t.gen_static_parser_dfa);
			assertTrue(t.gen_bounded_ll2);
			assertTrue(t.perf_lint);
			assertTrue(t.diag_ambiguity);
			assertTrue(t.require_full_coverage);
			assertTrue(t.gen_ast);
			assertEquals("com.example.gen", t.genPackage);
			assertTrue(t.gen_dependencies);
			assertTrue(t.warnings_are_errors);
			assertTrue(t.launch_ST_inspector);
			assertTrue(t.ST_inspector_wait_for_close);
			assertTrue(t.isReturnDontExit());
			assertTrue(t.force_atn);
			assertTrue(t.log);
			assertTrue(t.exact_output_dir);
			assertEquals("out.messages", t.gen_error_messages);
			assertEquals("in.messages", t.check_error_messages);
			assertEquals("in.messages", t.compile_error_messages);
			assertEquals("spec.ast", t.ast_spec);
			assertEquals(1, t.getGrammarFiles().size());
			assertEquals("A.g4", t.getGrammarFiles().get(0));
		}
		finally {
			stGuard.close();
		}

		// 2. CLI errors: empty arg, unknown flag, missing string value, -o pointing to file, -lib missing
		ToolTestSupport.StdCapture cap = new ToolTestSupport.StdCapture();
		try {
			Tool bad = new Tool(new String[] {
				"",
				"-no-such-flag",
				"-o", regularFile.getAbsolutePath(),
				"-lib", missingDir.getAbsolutePath(),
				"-package"
			});
			assertTrue(bad.errMgr.errorTypes.contains(ErrorType.INVALID_CMDLINE_ARG));
			assertTrue(bad.errMgr.errorTypes.contains(ErrorType.OUTPUT_DIR_IS_FILE));
			assertTrue(bad.errMgr.errorTypes.contains(ErrorType.DIR_NOT_FOUND));
			assertEquals(".", bad.outputDirectory);
			assertEquals(".", bad.libDirectory);
		}
		finally {
			cap.close();
		}
	}

	@Test
	public void testSortGrammarByTokenVocabAndFindOptionValueAst() throws Exception {
		File dir = tmp.newFolder("vocab");
		File lexFile = new File(dir, "MyLex.g4");
		File parserFile = new File(dir, "MyParser.g4");
		File brokenFile = new File(dir, "Broken.g4");
		File missingFile = new File(dir, "Missing.g4");
		Files.write(lexFile.toPath(), "lexer grammar MyLex; ID : [a-z]+ ;".getBytes(StandardCharsets.UTF_8));
		Files.write(parserFile.toPath(),
			"parser grammar MyParser; options { tokenVocab = 'sub/MyLex'; superClass = Object; } s : ID ;"
				.getBytes(StandardCharsets.UTF_8));
		Files.write(brokenFile.toPath(), "grammar Broken; s : ;;; @@@".getBytes(StandardCharsets.UTF_8));

		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		List<GrammarRootAST> sorted = tool.sortGrammarByTokenVocab(Arrays.asList(
			parserFile.getAbsolutePath(),
			brokenFile.getAbsolutePath(),
			missingFile.getAbsolutePath(),
			lexFile.getAbsolutePath()));
		assertEquals(2, sorted.size());
		assertEquals("MyLex", sorted.get(0).getGrammarName());
		assertEquals("MyParser", sorted.get(1).getGrammarName());

		GrammarAST tv = Tool.findOptionValueAST(sorted.get(1), "tokenVocab");
		assertNotNull(tv);
		assertEquals("'sub/MyLex'", tv.getText());
		assertNull(Tool.findOptionValueAST(sorted.get(1), "nonExistentOpt"));
		assertNull(Tool.findOptionValueAST(sorted.get(0), "tokenVocab"));
	}
}
