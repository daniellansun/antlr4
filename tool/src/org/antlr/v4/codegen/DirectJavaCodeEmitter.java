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
import org.stringtemplate.v4.STGroup;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;

/**
 * Direct Java code emitter bypassing StringTemplate 4 template loading,
 * {@link OutputModelWalker} reflection, and {@code ST} tree construction for
 * unmodified {@link CodeGenerator} / {@link JavaTarget} invocations when ST4
 * debug/inspection modes are inactive.
 *
 * <p>Produces output byte-for-byte identical to {@code Java.stg} and
 * {@code JavaSplitParser.stg}. Falls back cleanly to the standard ST4 pipeline
 * if any unrecognized custom model node or {@code ActionTemplate} is encountered.</p>
 */
final class DirectJavaCodeEmitter {
	/**
	 * Stackless signal thrown when an unrecognized custom model node requires
	 * fallback to the standard StringTemplate 4 pipeline.
	 */
	static final class UnsupportedModelNode extends RuntimeException {
		private static final long serialVersionUID = 1L;
		static final UnsupportedModelNode INSTANCE = new UnsupportedModelNode();

		private UnsupportedModelNode() {
			super(null, null, false, false);
		}
	}

	private DirectJavaCodeEmitter() {
	}

	/**
	 * Returns {@code true} only when all strict direct-emission guards hold:
	 * exact {@link CodeGenerator} and {@link JavaTarget} classes, no ST
	 * inspector, and neither {@link STGroup#trackCreationEvents} nor
	 * {@link STGroup#verbose} is enabled.
	 */
	static boolean isEligible(CodeGenerator gen) {
		if (gen == null || gen.getClass() != CodeGenerator.class) {
			return false;
		}
		Target target = gen.getTarget();
		if (target == null || target.getClass() != JavaTarget.class) {
			return false;
		}
		if (gen.tool == null || gen.tool.launch_ST_inspector) {
			return false;
		}
		return !STGroup.trackCreationEvents && !STGroup.verbose;
	}

	/**
	 * Attempts to execute the entire Java code generation pipeline directly
	 * without loading ST4 templates. Returns {@code true} when completed
	 * directly, or {@code false} if caller should fall back to ST4.
	 */
	static boolean tryProcess(CodeGenPipeline pipeline, CodeGenerator gen, int errorCount) {
		if (!isEligible(gen)) {
			return false;
		}
		Grammar g = gen.g;
		Target target = gen.getTarget();
		int effectiveWidth = (gen.lineWidth == 72) ? target.getCompactLineWidth() : gen.lineWidth;

		try {
			if (g.isLexer()) {
				OutputModelController controller = createDirectController(gen);
				if (!controller.extensions.isEmpty()) {
					return false;
				}
				LexerFile model = (LexerFile) controller.buildLexerOutputModel(false);
				if (g.tool.errMgr.getNumErrors() == errorCount) {
					writeDirect(gen, gen.getRecognizerFileName(SourceType.SOURCE), effectiveWidth, model, SourceType.SOURCE);
				}
			}
			else {
				boolean split = SplitParserCodeGenSupport.isSplitParser(target, g);
				OutputModelController controller = createDirectController(gen);
				if (!controller.extensions.isEmpty()) {
					return false;
				}
				ParserFile model = split
					? (ParserFile) controller.buildParserOutputModel(SourceType.SOURCE_LEAN)
					: (ParserFile) controller.buildParserOutputModel(false);

				if (split) {
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getRecognizerFileName(SourceType.SOURCE_DFA), effectiveWidth, model, SourceType.SOURCE_DFA);
					}
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getRecognizerFileName(SourceType.SOURCE_CONTEXTS), effectiveWidth, model, SourceType.SOURCE_CONTEXTS);
					}
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getRecognizerFileName(SourceType.SOURCE_LEAN), effectiveWidth, model, SourceType.SOURCE_LEAN);
					}
				}
				else {
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getRecognizerFileName(SourceType.SOURCE), effectiveWidth, model, SourceType.SOURCE);
					}
				}

				if (g.tool.gen_listener) {
					ListenerFile listener = (ListenerFile) createDirectController(gen).buildListenerOutputModel(false);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getListenerFileName(false), effectiveWidth, listener, SourceType.SOURCE);
					}
					if (target.wantsBaseListener()) {
						BaseListenerFile baseListener = (BaseListenerFile) createDirectController(gen).buildBaseListenerOutputModel(false);
						if (g.tool.errMgr.getNumErrors() == errorCount) {
							writeDirect(gen, gen.getBaseListenerFileName(false), effectiveWidth, baseListener, SourceType.SOURCE);
						}
					}
				}

				if (g.tool.gen_visitor) {
					VisitorFile visitor = (VisitorFile) createDirectController(gen).buildVisitorOutputModel(false);
					if (g.tool.errMgr.getNumErrors() == errorCount) {
						writeDirect(gen, gen.getVisitorFileName(false), effectiveWidth, visitor, SourceType.SOURCE);
					}
					if (target.wantsBaseVisitor()) {
						BaseVisitorFile baseVisitor = (BaseVisitorFile) createDirectController(gen).buildBaseVisitorOutputModel(false);
						if (g.tool.errMgr.getNumErrors() == errorCount) {
							writeDirect(gen, gen.getBaseVisitorFileName(false), effectiveWidth, baseVisitor, SourceType.SOURCE);
						}
					}
				}
			}

			if (g.tool.errMgr.getNumErrors() == errorCount) {
				gen.writeVocabFile();
			}
			return true;
		}
		catch (UnsupportedModelNode fallback) {
			return false;
		}
	}

	/** Package-private test helper rendering a model directly to a String. */
	static String renderToString(OutputModelObject model, SourceType sourceType, int lineWidth) throws IOException {
		StringWriter sw = new StringWriter(4096);
		emitModel(new DirectJavaWriter(sw, lineWidth), model, sourceType);
		return sw.toString();
	}

	private static OutputModelController createDirectController(CodeGenerator gen) {
		OutputModelController controller = gen.createControllerForSplit();
		controller.directJavaMode = true;
		return controller;
	}

	private static void writeDirect(CodeGenerator gen,
									String fileName,
									int effectiveWidth,
									OutputModelObject model,
									SourceType sourceType)
	{
		StringWriter sw = new StringWriter(4096);
		try {
			emitModel(new DirectJavaWriter(sw, effectiveWidth), model, sourceType);
		}
		catch (IOException ex) {
			gen.tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ex, fileName);
			return;
		}
		try (Writer w = gen.tool.getOutputFileWriter(gen.g, fileName)) {
			w.write(sw.toString());
		}
		catch (IOException ioe) {
			gen.tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe, fileName);
		}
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
