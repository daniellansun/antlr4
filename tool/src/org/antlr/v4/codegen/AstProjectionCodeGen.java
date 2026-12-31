/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.AstProjectionSpecParser.AstSpec;
import org.antlr.v4.codegen.AstProjectionValidator.AstModel;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;

import java.io.IOException;
import java.io.Writer;

/**
 * Coordinator for opt-in declarative typed AST projection code generation
 * ({@code -gen-ast} / {@code -ast-spec}, {@code NG9}).
 *
 * <p>Emits {@code <Grammar>Ast.java} and {@code <Grammar>AstProjector.java}
 * exclusively when the active {@link Target#supportsAstProjection()} returns
 * {@code true}; leaves default {@code <Grammar>Parser.java} byte-identical.</p>
 *
 * @since 4.13.2.25
 */
final class AstProjectionCodeGen {

	private AstProjectionCodeGen() {
	}

	static void generateIfRequested(Grammar g, Target target, int errorCount) {
		if (g == null || g.isLexer() || g.tool == null) {
			return;
		}
		Tool tool = g.tool;
		if (!tool.gen_ast && tool.ast_spec == null) {
			return;
		}
		if (target == null || !target.supportsAstProjection()) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"Target '" + (target != null ? target.getLanguage() : "unknown")
					+ "' does not support -gen-ast / -ast-spec AST projection");
			return;
		}
		AstSpec spec = null;
		if (tool.ast_spec != null) {
			spec = AstProjectionSpecParser.parseFile(tool, tool.ast_spec);
			if (spec == null || tool.errMgr.getNumErrors() > errorCount) {
				return;
			}
		}
		AstModel model = AstProjectionValidator.buildAndValidate(g, spec);
		if (model == null || tool.errMgr.getNumErrors() > errorCount) {
			return;
		}
		String astSource = DirectJavaAstTypeEmitter.emit(g, model);
		String projSource = DirectJavaAstProjectorEmitter.emit(g, model);
		writeSource(tool, g, model.astClassName + ".java", astSource);
		if (tool.errMgr.getNumErrors() == errorCount) {
			writeSource(tool, g, model.projectorClassName + ".java", projSource);
		}
	}

	private static void writeSource(Tool tool, Grammar g, String fileName, String content) {
		if (!ErrorMessagesCompiler.isSafeOutputFileName(fileName)) {
			tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, "Invalid AST projection output filename: " + fileName);
			return;
		}
		try (Writer w = tool.getOutputFileWriter(g, fileName)) {
			w.write(content);
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe, fileName);
		}
	}
}
