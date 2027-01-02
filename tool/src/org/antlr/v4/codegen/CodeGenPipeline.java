/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen;

import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.stringtemplate.v4.ST;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Generates recognizer, listener, visitor, and vocabulary files for one grammar.
 * Writes stop after the first new error. Direct Java emission is tried before templates.
 */
public class CodeGenPipeline {
	/**
	 * Grammar being generated.
	 */
	Grammar g;

	/**
	 * Stores the grammar this pipeline generates.
	 *
	 * @param g grammar to generate
	 */
	public CodeGenPipeline(Grammar g) {
		this.g = g;
	}

	/**
	 * Checks generated names, then writes the lexer or parser, optional
	 * listener and visitor files, and the {@code .tokens} file.
	 * Direct Java emission returns before any template walk.
	 */
	public void process() {
		CodeGenerator gen = new CodeGenerator(g);
		Target target = gen.getTarget();
		if (target == null) {
			return;
		}

		checkBadWords(g.ast, target);

		// all templates are generated in memory to report the most complete
		// error information possible, but actually writing output files stops
		// after the first error is reported
		int errorCount = g.tool.errMgr.getNumErrors();

		if (DirectJavaCodeEmitter.tryProcess(gen, errorCount)) {
			runOptInPostCodeGen(target, errorCount);
			return;
		}

		if ( g.isLexer() ) {
			if (target.needsHeader()) {
				ST lexer = gen.generateLexer(true); // Header file if needed.
				if (g.tool.errMgr.getNumErrors() == errorCount) {
					writeRecognizer(lexer, gen, true);
				}
			}
			ST lexer = gen.generateLexer(false);
			if (g.tool.errMgr.getNumErrors() == errorCount) {
				writeRecognizer(lexer, gen, false);
			}
		}
		else {
			if (SplitParserCodeGenSupport.isSplitParser(target, g)) {
				SplitParserCodeGenSupport.generateAndWriteSplitParser(this, gen, errorCount);
			}
			else {
				if (target.needsHeader()) {
					ST parser = gen.generateParser(true);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeRecognizer(parser, gen, true);
					}
				}
				ST parser = gen.generateParser(false);
				if (g.tool.errMgr.getNumErrors() == errorCount) {
					writeRecognizer(parser, gen, false);
				}
			}

			if ( g.tool.gen_listener ) {
				if (target.needsHeader()) {
					ST listener = gen.generateListener(true);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						gen.writeListener(listener, true);
					}
				}
				ST listener = gen.generateListener(false);
				if (g.tool.errMgr.getNumErrors() == errorCount) {
					gen.writeListener(listener, false);
				}

				if (target.needsHeader()) {
					ST baseListener = gen.generateBaseListener(true);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						gen.writeBaseListener(baseListener, true);
					}
				}
				if (target.wantsBaseListener()) {
					ST baseListener = gen.generateBaseListener(false);
					if ( g.tool.errMgr.getNumErrors()==errorCount ) {
						gen.writeBaseListener(baseListener, false);
					}
				}
			}
			if ( g.tool.gen_visitor ) {
				if (target.needsHeader()) {
					ST visitor = gen.generateVisitor(true);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						gen.writeVisitor(visitor, true);
					}
				}
				ST visitor = gen.generateVisitor(false);
				if (g.tool.errMgr.getNumErrors() == errorCount) {
					gen.writeVisitor(visitor, false);
				}

				if (target.needsHeader()) {
					ST baseVisitor = gen.generateBaseVisitor(true);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						gen.writeBaseVisitor(baseVisitor, true);
					}
				}
				if (target.wantsBaseVisitor()) {
					ST baseVisitor = gen.generateBaseVisitor(false);
					if ( g.tool.errMgr.getNumErrors()==errorCount ) {
						gen.writeBaseVisitor(baseVisitor, false);
					}
				}
			}
		}
		if (g.tool.errMgr.getNumErrors() == errorCount) {
			gen.writeVocabFile();
			runOptInPostCodeGen(target, errorCount);
		}
	}

	private void checkBadWords(GrammarAST root, Target target) {
		if (root == null) {
			return;
		}
		Deque<GrammarAST> work = new ArrayDeque<GrammarAST>(64);
		work.add(root);
		while (!work.isEmpty()) {
			GrammarAST node = work.poll();
			int t = node.getType();
			if ((t == ANTLRParser.ID || t == ANTLRParser.RULE_REF || t == ANTLRParser.TOKEN_REF)
					&& target.grammarSymbolCausesIssueInGeneratedCode(node)) {
				g.tool.errMgr.grammarError(ErrorType.USE_OF_BAD_WORD,
										   g.fileName, node.getToken(),
										   node.getText());
			}
			int childCount = node.getChildCount();
			for (int i = 0; i < childCount; i++) {
				GrammarAST child = (GrammarAST) node.getChild(i);
				if (child != null) {
					work.add(child);
				}
			}
		}
	}

	private void runOptInPostCodeGen(Target target, int errorCount) {
		if (g.isLexer() || g.tool.errMgr.getNumErrors() != errorCount) {
			return;
		}
		if (g.tool.compile_error_messages != null) {
			ErrorMessagesCompiler.compileMessagesIfRequested(g);
		}
		if ((g.tool.gen_ast || g.tool.ast_spec != null) && g.tool.errMgr.getNumErrors() == errorCount) {
			AstProjectionCodeGen.generateIfRequested(g, target, errorCount);
		}
	}

	/**
	 * Writes {@code template} as a header or monolithic recognizer source.
	 *
	 * @param template rendered recognizer template
	 * @param gen active code generator
	 * @param header {@code true} for a header file, {@code false} for source
	 */
	protected void writeRecognizer(ST template, CodeGenerator gen, boolean header) {
		writeRecognizer(template, gen, header ? SourceType.HEADER : SourceType.SOURCE);
	}

	/**
	 * Optionally inspects {@code template} with {@code STViz} (loaded lazily via
	 * {@code StVizBridge} so headless builds keep AWT/Swing unreachable) and
	 * writes it as the recognizer output for {@code sourceType}.
	 *
	 * @param template rendered recognizer template
	 * @param gen active code generator
	 * @param sourceType monolithic, header, or split-parser flavor
	 * @since 4.13.2.25
	 */
	protected void writeRecognizer(ST template, CodeGenerator gen, SourceType sourceType) {
		if (g.tool.launch_ST_inspector) {
			try {
				Class<?> bridge = Class.forName("org.antlr.v4.codegen.StVizBridge");
				java.lang.reflect.Method inspect = bridge.getMethod(
					"inspect", ST.class, boolean.class, org.antlr.v4.tool.ErrorManager.class);
				inspect.invoke(null, template, g.tool.ST_inspector_wait_for_close, g.tool.errMgr);
			}
			catch (java.lang.reflect.InvocationTargetException ex) {
				Throwable cause = ex.getCause();
				if (cause instanceof Error) {
					throw (Error) cause;
				}
				if (cause instanceof RuntimeException) {
					throw (RuntimeException) cause;
				}
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, cause != null ? cause : ex);
			}
			catch (Exception ex) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, ex);
			}
		}

		gen.writeRecognizer(template, sourceType);
	}
}
