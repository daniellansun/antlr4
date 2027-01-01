/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.BaseListenerFile;
import org.antlr.v4.codegen.model.BaseVisitorFile;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.VisitorFile;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;

import java.io.IOException;
import java.io.Writer;

/**
 * Direct Java code emitter bypassing StringTemplate 4 template loading,
 * {@link OutputModelWalker} reflection, and {@code ST} tree construction for
 * unmodified {@link CodeGenerator} / {@link JavaTarget} invocations when ST4
 * debug/inspection modes are inactive.
 *
 * <p>Produces output byte-for-byte identical to {@code Java.stg} and
 * {@code JavaSplitParser.stg}. Renders each recognizer file (and all three
 * {@code -split-parser} views atomically) into memory before opening any output
 * writer so an {@link UnsupportedModelNode} signal falls back cleanly to the
 * standard ST4 pipeline with zero partial disk or {@code BuildContext}
 * writes.</p>
 */
final class DirectJavaCodeEmitter {
	/**
	 * Stackless signal thrown when an unrecognized custom model node requires
	 * fallback to the standard StringTemplate 4 pipeline.
	 */
	static final class UnsupportedModelNode extends RuntimeException {
		private static final long serialVersionUID = 1L;
		/**
		 * Shared signal that tells the caller to fall back to StringTemplate.
		 */
		static final UnsupportedModelNode INSTANCE = new UnsupportedModelNode();

		private UnsupportedModelNode() {
			super(null, null, false, false);
		}
	}

	private DirectJavaCodeEmitter() {
	}

	/**
	 * Returns {@code true} only when all strict direct-emission guards hold:
	 * exact {@link CodeGenerator} and {@link JavaTarget} classes, and
	 * {@link org.antlr.v4.Tool#isStGroupDebugActive()} is {@code false}.
	 *
	 * @param gen code generator to test
	 * @return {@code true} when direct emission may run
	 */
	static boolean isEligible(CodeGenerator gen) {
		if (gen == null || gen.getClass() != CodeGenerator.class) {
			return false;
		}
		Target target = gen.getTarget();
		if (target == null || target.getClass() != JavaTarget.class) {
			return false;
		}
		if (gen.tool == null) {
			return false;
		}
		return !gen.tool.isStGroupDebugActive();
	}

	/**
	 * Attempts to execute the entire Java code generation pipeline directly
	 * without loading ST4 templates. Returns {@code true} when completed
	 * directly, or {@code false} if caller should fall back to ST4.
	 *
	 * @param gen code generator
	 * @param errorCount error count captured before generation
	 * @return {@code true} when direct emission handled the grammar
	 */
	static boolean tryProcess(CodeGenerator gen, int errorCount) {
		if (!isEligible(gen)) {
			return false;
		}
		return tryProcess(gen, errorCount, createDirectController(gen));
	}

	/**
	 * Renders and writes Java output from {@code controller} when no extension is installed.
	 *
	 * @param gen code generator
	 * @param errorCount error count captured before generation
	 * @param controller model already built for this grammar
	 * @return {@code true} when direct emission finished or reported its own failure
	 */
	static boolean tryProcess(CodeGenerator gen, int errorCount, OutputModelController controller) {
		if (!controller.extensions.isEmpty()) {
			return false;
		}
		Grammar g = gen.g;
		Target target = gen.getTarget();
		int effectiveWidth = (gen.lineWidth == 72) ? target.getCompactLineWidth() : gen.lineWidth;
		char[] writeBuf = new char[8192];

		try {
			if (g.isLexer()) {
				LexerFile model = (LexerFile) controller.buildLexerOutputModel(false);
				if (g.tool.errMgr.getNumErrors() == errorCount) {
					writeDirect(gen, gen.getRecognizerFileName(SourceType.SOURCE), effectiveWidth, model, SourceType.SOURCE, 8192, writeBuf);
				}
			}
			else {
				boolean split = SplitParserCodeGenSupport.isSplitParser(target, g);
				ParserFile model = split
					? (ParserFile) controller.buildParserOutputModel(SourceType.SOURCE_LEAN)
					: (ParserFile) controller.buildParserOutputModel(false);

				if (g.tool.errMgr.getNumErrors() == errorCount) {
					if (split) {
						if (!renderSplitParserAndWrite(gen, errorCount, effectiveWidth, model, writeBuf)) {
							return false;
						}
					}
					else {
						int parserCap = Math.max(32768, g.rules.size() * 1536);
						writeDirect(gen, gen.getRecognizerFileName(SourceType.SOURCE), effectiveWidth, model, SourceType.SOURCE, parserCap, writeBuf);
					}
				}

				if (g.tool.gen_listener && g.tool.errMgr.getNumErrors() == errorCount) {
					ListenerFile listener = (ListenerFile) controller.buildListenerOutputModel(false);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getListenerFileName(false), effectiveWidth, listener, SourceType.SOURCE, 8192, writeBuf);
					}
					if (target.wantsBaseListener() && g.tool.errMgr.getNumErrors() == errorCount) {
						BaseListenerFile baseListener = (BaseListenerFile) controller.buildBaseListenerOutputModel(false);
						if (g.tool.errMgr.getNumErrors() == errorCount) {
							writeDirect(gen, gen.getBaseListenerFileName(false), effectiveWidth, baseListener, SourceType.SOURCE, 8192, writeBuf);
						}
					}
				}

				if (g.tool.gen_visitor && g.tool.errMgr.getNumErrors() == errorCount) {
					VisitorFile visitor = (VisitorFile) controller.buildVisitorOutputModel(false);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getVisitorFileName(false), effectiveWidth, visitor, SourceType.SOURCE, 8192, writeBuf);
					}
					if (target.wantsBaseVisitor() && g.tool.errMgr.getNumErrors() == errorCount) {
						BaseVisitorFile baseVisitor = (BaseVisitorFile) controller.buildBaseVisitorOutputModel(false);
						if (g.tool.errMgr.getNumErrors() == errorCount) {
							writeDirect(gen, gen.getBaseVisitorFileName(false), effectiveWidth, baseVisitor, SourceType.SOURCE, 8192, writeBuf);
						}
					}
				}
			}
		}
		catch (UnsupportedModelNode fallback) {
			return false;
		}

		if (g.tool.errMgr.getNumErrors() == errorCount) {
			gen.writeVocabFile();
		}
		return true;
	}

	/**
	 * Renders all three {@code -split-parser} views ({@code DFA},
	 * {@code Contexts}, {@code Lean}) into memory before opening any output
	 * writer so an {@link UnsupportedModelNode} in any view falls back cleanly
	 * with zero partial writes.
	 *
	 * @param gen code generator
	 * @param errorCount error count captured before generation
	 * @param effectiveWidth wrap width
	 * @param model parser file model
	 * @return {@code true} when the views were written or a write error was reported
	 */
	static boolean renderSplitParserAndWrite(CodeGenerator gen, int errorCount, int effectiveWidth, ParserFile model) {
		return renderSplitParserAndWrite(gen, errorCount, effectiveWidth, model, new char[8192]);
	}

	private static boolean renderSplitParserAndWrite(CodeGenerator gen, int errorCount, int effectiveWidth,
													 ParserFile model, char[] writeBuf) {
		final StringBuilder dfaText;
		final StringBuilder ctxText;
		final StringBuilder leanText;
		try {
			dfaText = renderToBuffer(model, SourceType.SOURCE_DFA, effectiveWidth, 4096);
			ctxText = renderToBuffer(model, SourceType.SOURCE_CONTEXTS, effectiveWidth, 16384);
			leanText = renderToBuffer(model, SourceType.SOURCE_LEAN, effectiveWidth, 32768);
		}
		catch (UnsupportedModelNode fallback) {
			return false;
		}
		catch (IOException ex) {
			gen.tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ex, gen.getRecognizerFileName(SourceType.SOURCE_LEAN));
			return true;
		}
		Grammar g = gen.g;
		writeRendered(gen, gen.getRecognizerFileName(SourceType.SOURCE_DFA), dfaText, writeBuf);
		if (g.tool.errMgr.getNumErrors() == errorCount) {
			writeRendered(gen, gen.getRecognizerFileName(SourceType.SOURCE_CONTEXTS), ctxText, writeBuf);
		}
		if (g.tool.errMgr.getNumErrors() == errorCount) {
			writeRendered(gen, gen.getRecognizerFileName(SourceType.SOURCE_LEAN), leanText, writeBuf);
		}
		return true;
	}

	/**
	 * Package-private test helper rendering a model directly to a String.
	 *
	 * @param model output-model root
	 * @param sourceType template view to render
	 * @param lineWidth wrap width
	 * @return rendered source
	 * @throws java.io.IOException when the in-memory writer fails
	 */
	static String renderToString(OutputModelObject model, SourceType sourceType, int lineWidth) throws IOException {
		return renderToBuffer(model, sourceType, lineWidth, 4096).toString();
	}

	private static StringBuilder renderToBuffer(OutputModelObject model, SourceType sourceType, int lineWidth, int initialCap)
			throws IOException {
		StringBuilder sb = new StringBuilder(initialCap);
		emitModel(new DirectJavaWriter(sb, lineWidth), model, sourceType);
		return sb;
	}

	private static void writeDirect(CodeGenerator gen, String fileName, int effectiveWidth,
									OutputModelObject model, SourceType sourceType, int initialCap,
									char[] writeBuf) {
		StringBuilder content;
		try {
			content = renderToBuffer(model, sourceType, effectiveWidth, initialCap);
		}
		catch (IOException ex) {
			gen.tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ex, fileName);
			return;
		}
		writeRendered(gen, fileName, content, writeBuf);
	}

	private static void writeRendered(CodeGenerator gen, String fileName, StringBuilder content, char[] buf) {
		try (Writer w = gen.tool.getOutputFileWriter(gen.g, fileName)) {
			int len = content.length();
			if (len == 0) {
				return;
			}
			int chunkSize = buf.length;
			for (int off = 0; off < len; off += chunkSize) {
				int chunk = Math.min(chunkSize, len - off);
				content.getChars(off, off + chunk, buf, 0);
				w.write(buf, 0, chunk);
			}
		}
		catch (IOException ioe) {
			gen.tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe, fileName);
		}
	}

	private static OutputModelController createDirectController(CodeGenerator gen) {
		OutputModelController controller = gen.createControllerForSplit();
		controller.directJavaMode = true;
		return controller;
	}

	private static void emitModel(DirectJavaWriter w, OutputModelObject model, SourceType sourceType)
			throws IOException {
		if (model instanceof ParserFile) {
			DirectJavaMetadataEmitter.emitParserFile(w, (ParserFile) model, sourceType);
		}
		else if (model instanceof LexerFile) {
			DirectJavaMetadataEmitter.emitLexerFile(w, (LexerFile) model);
		}
		else if (model instanceof BaseListenerFile) {
			DirectJavaListenerEmitter.emitBaseListenerFile(w, (BaseListenerFile) model);
		}
		else if (model instanceof ListenerFile) {
			DirectJavaListenerEmitter.emitListenerFile(w, (ListenerFile) model);
		}
		else if (model instanceof BaseVisitorFile) {
			DirectJavaListenerEmitter.emitBaseVisitorFile(w, (BaseVisitorFile) model);
		}
		else if (model instanceof VisitorFile) {
			DirectJavaListenerEmitter.emitVisitorFile(w, (VisitorFile) model);
		}
		else {
			throw UnsupportedModelNode.INSTANCE;
		}
	}
}
