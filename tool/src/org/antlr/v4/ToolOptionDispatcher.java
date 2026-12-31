/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.v4.misc.Graph;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTErrorNode;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.stringtemplate.v4.STGroup;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Zero-reflection CLI option dispatcher and token-vocab grammar sorter
 * extracted from {@link Tool} ({@code NG0}) to eliminate build-time
 * {@link Class#getField(String)} reflection for GraalVM Native Image readiness
 * while keeping {@link Tool} well below 1,000 LOC and loading zero VFS classes
 * on default CLI invocations.
 */
final class ToolOptionDispatcher {

	private ToolOptionDispatcher() {
	}

	/**
	 * Parses {@link Tool#args}, populates grammar-file lists and option fields
	 * without reflection for all built-in {@link Tool#optionDefs}, and handles
	 * host-disk {@code -o} / {@code -lib} validation when {@code hasFileSystem}
	 * is {@code false}.
	 *
	 * @param tool active ANTLR tool instance
	 * @param hasFileSystem {@code true} when a virtual {@code ToolFileSystem} handles directory validation
	 */
	static void handleArgs(Tool tool, boolean hasFileSystem) {
		int i = 0;
		String[] args = tool.args;
		while (args != null && i < args.length) {
			String arg = args[i];
			i++;
			if (arg.startsWith("-D")) { // -Dlanguage=Java syntax
				tool.handleOptionSetArg(arg);
				continue;
			}
			if (arg.isEmpty()) {
				tool.errMgr.toolError(ErrorType.INVALID_CMDLINE_ARG, arg);
				continue;
			}
			if (arg.charAt(0) != '-') { // file name
				if (!tool.grammarFiles.contains(arg)) {
					tool.grammarFiles.add(arg);
				}
				continue;
			}
			boolean found = false;
			for (Tool.Option o : Tool.optionDefs) {
				if (arg.equals(o.name)) {
					found = true;
					String argValue = null;
					if (o.argType == Tool.OptionArgType.STRING) {
						if (i >= args.length) {
							tool.errMgr.toolError(ErrorType.INVALID_CMDLINE_ARG, arg);
							// Leave the field unset so the defaults below still run.
							continue;
						}
						argValue = args[i];
						i++;
					}
					applyOptionField(tool, o.fieldName, arg, argValue);
				}
			}
			if (!found) {
				tool.errMgr.toolError(ErrorType.INVALID_CMDLINE_ARG, arg);
			}
		}
		if (!hasFileSystem) {
			validateHostDirectories(tool);
		}
		if (tool.launch_ST_inspector) {
			STGroup.trackCreationEvents = true;
			tool.return_dont_exit = true;
		}
	}

	private static void applyOptionField(Tool tool, String fieldName, String arg, String argValue) {
		if (argValue == null) {
			boolean flag = !arg.startsWith("-no-");
			if (setBooleanFieldDirect(tool, fieldName, flag)) {
				return;
			}
		}
		else if (setStringFieldDirect(tool, fieldName, argValue)) {
			return;
		}
		applyOptionFieldReflective(tool, fieldName, arg, argValue);
	}

	private static boolean setBooleanFieldDirect(Tool tool, String fieldName, boolean value) {
		switch (fieldName) {
			case "generate_ATN_dot":
				tool.generate_ATN_dot = value;
				return true;
			case "longMessages":
				tool.longMessages = value;
				return true;
			case "gen_listener":
				tool.gen_listener = value;
				return true;
			case "gen_visitor":
				tool.gen_visitor = value;
				return true;
			case "gen_split_parser":
				tool.gen_split_parser = value;
				return true;
			case "gen_flat_cst":
				tool.gen_flat_cst = value;
				return true;
			case "gen_green_cst":
				tool.gen_green_cst = value;
				return true;
			case "gen_static_lexer_dfa":
				tool.gen_static_lexer_dfa = value;
				return true;
			case "gen_static_parser_dfa":
				tool.gen_static_parser_dfa = value;
				return true;
			case "gen_bounded_ll2":
				tool.gen_bounded_ll2 = value;
				return true;
			case "perf_lint":
				tool.perf_lint = value;
				return true;
			case "diag_ambiguity":
				tool.diag_ambiguity = value;
				return true;
			case "require_full_coverage":
				tool.require_full_coverage = value;
				return true;
			case "gen_ast":
				tool.gen_ast = value;
				return true;
			case "gen_dependencies":
				tool.gen_dependencies = value;
				return true;
			case "warnings_are_errors":
				tool.warnings_are_errors = value;
				return true;
			case "launch_ST_inspector":
				tool.launch_ST_inspector = value;
				return true;
			case "ST_inspector_wait_for_close":
				tool.ST_inspector_wait_for_close = value;
				return true;
			case "force_atn":
				tool.force_atn = value;
				return true;
			case "log":
				tool.log = value;
				return true;
			case "exact_output_dir":
				tool.exact_output_dir = value;
				return true;
			default:
				return false;
		}
	}

	private static boolean setStringFieldDirect(Tool tool, String fieldName, String value) {
		switch (fieldName) {
			case "outputDirectory":
				tool.outputDirectory = value;
				return true;
			case "libDirectory":
				tool.libDirectory = value;
				return true;
			case "grammarEncoding":
				tool.grammarEncoding = value;
				return true;
			case "msgFormat":
				tool.msgFormat = value;
				return true;
			case "genPackage":
				tool.genPackage = value;
				return true;
			case "gen_error_messages":
				tool.gen_error_messages = value;
				return true;
			case "check_error_messages":
				tool.check_error_messages = value;
				return true;
			case "compile_error_messages":
				tool.compile_error_messages = value;
				return true;
			case "ast_spec":
				tool.ast_spec = value;
				return true;
			default:
				return false;
		}
	}

	/**
	 * Cold JVM-only fallback for custom {@link Tool} subclasses that append
	 * custom entries to {@link Tool#optionDefs}.
	 */
	private static void applyOptionFieldReflective(Tool tool, String fieldName, String arg, String argValue) {
		Class<? extends Tool> c = tool.getClass();
		try {
			Field f = c.getField(fieldName);
			if (argValue == null) {
				f.setBoolean(tool, !arg.startsWith("-no-"));
			}
			else {
				f.set(tool, argValue);
			}
		}
		catch (Exception e) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "can't access field " + fieldName);
		}
	}

	private static void validateHostDirectories(Tool tool) {
		if (tool.outputDirectory != null) {
			tool.outputDirectory = Tool.stripTrailingSeparator(tool.outputDirectory);
			File outDir = new File(tool.outputDirectory);
			tool.haveOutputDir = true;
			if (outDir.exists() && !outDir.isDirectory()) {
				tool.errMgr.toolError(ErrorType.OUTPUT_DIR_IS_FILE, tool.outputDirectory);
				tool.outputDirectory = ".";
			}
		}
		else {
			tool.outputDirectory = ".";
		}
		if (tool.libDirectory != null) {
			tool.libDirectory = Tool.stripTrailingSeparator(tool.libDirectory);
			File outDir = new File(tool.libDirectory);
			if (!outDir.exists()) {
				tool.errMgr.toolError(ErrorType.DIR_NOT_FOUND, tool.libDirectory);
				tool.libDirectory = ".";
			}
		}
		else {
			tool.libDirectory = ".";
		}
	}

	/**
	 * Parses the named grammars and sorts them topologically so every grammar
	 * is processed after the grammar referenced by its {@code tokenVocab} option.
	 *
	 * @param tool active ANTLR tool
	 * @param fileNames grammar file paths
	 * @return parsed grammar roots sorted in dependency order
	 */
	static List<GrammarRootAST> sortGrammarByTokenVocab(Tool tool, List<String> fileNames) {
		Graph<String> g = new Graph<String>();
		List<GrammarRootAST> roots = new ArrayList<GrammarRootAST>();
		for (String fileName : fileNames) {
			int errorsBefore = tool.errMgr.getNumErrors();
			GrammarAST t = tool.parseGrammar(fileName);
			if (t == null || t instanceof GrammarASTErrorNode) {
				continue;
			}
			if (((GrammarRootAST) t).hasErrors) {
				continue;
			}
			if (tool.errMgr.getNumErrors() > errorsBefore) {
				continue;
			}
			GrammarRootAST root = (GrammarRootAST) t;
			roots.add(root);
			root.fileName = fileName;
			String grammarName = root.getChild(0).getText();

			GrammarAST tokenVocabNode = Tool.findOptionValueAST(root, "tokenVocab");
			if (tokenVocabNode != null) {
				String vocabName = tokenVocabNode.getText();
				int len = vocabName.length();
				int firstChar = vocabName.charAt(0);
				int lastChar = vocabName.charAt(len - 1);
				if (len >= 2 && firstChar == '\'' && lastChar == '\'') {
					vocabName = vocabName.substring(1, len - 1);
				}
				vocabName = Utils.extractFileName(vocabName);
				g.addEdge(grammarName, vocabName);
			}
			g.addEdge(grammarName, grammarName);
		}

		List<String> sortedGrammarNames = g.sort();

		List<GrammarRootAST> sortedRoots = new ArrayList<GrammarRootAST>();
		for (String grammarName : sortedGrammarNames) {
			for (GrammarRootAST root : roots) {
				if (root.getGrammarName().equals(grammarName)) {
					sortedRoots.add(root);
					break;
				}
			}
		}

		return sortedRoots;
	}

	/** Manually get option node from tree; return {@code null} if not defined. */
	static GrammarAST findOptionValueAST(GrammarRootAST root, String option) {
		GrammarAST options = (GrammarAST) root.getFirstChildWithType(ANTLRParser.OPTIONS);
		if (options != null && options.getChildCount() > 0) {
			for (Object o : options.getChildren()) {
				GrammarAST c = (GrammarAST) o;
				if (c.getType() == ANTLRParser.ASSIGN
						&& c.getChild(0).getText().equals(option)) {
					return (GrammarAST) c.getChild(1);
				}
			}
		}
		return null;
	}
}
