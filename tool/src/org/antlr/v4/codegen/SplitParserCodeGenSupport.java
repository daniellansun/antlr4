/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

/**
 * Coordinator and naming helpers for opt-in {@code -split-parser} code generation.
 *
 * <p>Builds the {@link ParserFile} output model once during pipeline execution
 * (running all Java codegen optimizers a single time) and walks three disjoint,
 * read-only template views ({@link SourceType#SOURCE_DFA},
 * {@link SourceType#SOURCE_CONTEXTS}, and {@link SourceType#SOURCE_LEAN}).</p>
 *
 * @since 4.13.2.25
 */
public final class SplitParserCodeGenSupport {
	private SplitParserCodeGenSupport() {
	}

	/**
	 * Returns {@code true} when {@code -split-parser} is active for {@code target}
	 * and {@code g}.
	 *
	 * @param target active codegen target
	 * @param g grammar being generated
	 * @return {@code true} if split-parser generation is enabled
	 * @since 4.13.2.25
	 */
	public static boolean isSplitParser(Target target, Grammar g) {
		return target != null
			&& g != null
			&& g.tool != null
			&& !g.isLexer()
			&& target.supportsSplitParser()
			&& g.tool.gen_split_parser;
	}

	/**
	 * Returns {@code true} when split-parser mode is active for {@code factory},
	 * either via {@code -split-parser} or via an explicit split {@link SourceType}
	 * request on its {@link OutputModelController}.
	 *
	 * @param factory output-model factory
	 * @return {@code true} if split-parser naming applies
	 * @since 4.13.2.25
	 */
	public static boolean isSplitParser(OutputModelFactory factory) {
		if (factory == null) {
			return false;
		}
		Target target = factory.getTarget();
		Grammar g = factory.getGrammar();
		if (target == null || g == null || g.isLexer() || !target.supportsSplitParser()) {
			return false;
		}
		if (g.tool != null && g.tool.gen_split_parser) {
			return true;
		}
		OutputModelController controller = factory.getController();
		return controller != null && controller.isSplitParserMode();
	}

	/**
	 * Returns the simple class name owning generated {@code *Context} nested
	 * classes ({@code <Parser>Contexts} when split, or {@code <Parser>} otherwise).
	 *
	 * @param target active codegen target
	 * @param g grammar being generated
	 * @return context-holder class name
	 * @since 4.13.2.25
	 */
	public static String getContextClassName(Target target, Grammar g) {
		String parserName = g.getRecognizerName();
		return isSplitParser(target, g)
			? parserName + SourceType.SOURCE_CONTEXTS.fileNameSuffix
			: parserName;
	}

	/**
	 * Returns the qualifier prefix for context types inside the lean parser
	 * ({@code "<Parser>Contexts."} when split, or {@code ""} otherwise).
	 *
	 * @param factory output-model factory
	 * @return context qualifier prefix
	 * @since 4.13.2.25
	 */
	public static String getContextPrefix(OutputModelFactory factory) {
		if (!isSplitParser(factory)) {
			return "";
		}
		return factory.getGrammar().getRecognizerName() + SourceType.SOURCE_CONTEXTS.fileNameSuffix + ".";
	}

	/**
	 * Returns the qualifier prefix for {@code RULE_*} constants referenced from
	 * generated context classes ({@code "<Parser>."} when split, or {@code ""}
	 * otherwise).
	 *
	 * @param factory output-model factory
	 * @return rule-index qualifier prefix
	 * @since 4.13.2.25
	 */
	public static String getRuleIndexPrefix(OutputModelFactory factory) {
		return isSplitParser(factory)
			? factory.getGrammar().getRecognizerName() + "."
			: "";
	}

	/**
	 * Qualifies a rule context type name with {@code <Parser>Contexts.} when
	 * split-parser mode is active (leaving {@code null} and {@code RuleContext}
	 * unqualified).
	 *
	 * @param factory output-model factory
	 * @param ctxType unqualified context type name
	 * @return qualified or original context type name
	 * @since 4.13.2.25
	 */
	public static String qualifyContextType(OutputModelFactory factory, String ctxType) {
		if (ctxType == null || "RuleContext".equals(ctxType) || !isSplitParser(factory)) {
			return ctxType;
		}
		return getContextPrefix(factory) + ctxType;
	}

	/**
	 * Resolves the target source file name for {@code sourceType}.
	 *
	 * @param target active codegen target
	 * @param g grammar being generated
	 * @param sourceType source flavor
	 * @return target file name
	 * @since 4.13.2.25
	 */
	public static String getFileName(Target target, Grammar g, SourceType sourceType) {
		if (sourceType == SourceType.HEADER) {
			return target.getRecognizerFileName(true);
		}
		String baseName = target.getRecognizerFileName(false);
		if (sourceType == null || sourceType.fileNameSuffix.isEmpty()) {
			return baseName;
		}
		int dot = baseName.lastIndexOf('.');
		if (dot < 0) {
			return baseName + sourceType.fileNameSuffix;
		}
		return baseName.substring(0, dot) + sourceType.fileNameSuffix + baseName.substring(dot);
	}

	static OutputModelObject buildParserOutputModel(OutputModelController controller, SourceType sourceType) {
		CodeGenerator gen = controller.delegate.getGenerator();
		Target target = gen.getTarget();
		if (sourceType.isSplitParserType() && (target == null || !target.supportsSplitParser())) {
			throw new UnsupportedOperationException(
				"Target " + (target != null ? target.getLanguage() : "<none>") + " does not support -split-parser.");
		}
		boolean prevSplit = controller.isSplitParserMode();
		if (sourceType.isSplitParserType()) {
			controller.setSplitParserMode(true);
		}
		try {
			if (sourceType == SourceType.SOURCE_DFA) {
				String fileName = getFileName(target, gen.g, sourceType);
				ParserFile file = controller.parserFile(fileName);
				controller.setRoot(file);
				file.parser = controller.parser(file);
				if (target.supportsStaticParserDfa()) {
					StaticDfaCodeGenSupport.populateStaticParserDfa(gen.g, file.parser);
				}
				return file;
			}
			if (sourceType == SourceType.SOURCE_CONTEXTS) {
				String fileName = getFileName(target, gen.g, sourceType);
				return buildContextsOnlyModel(controller, fileName);
			}
			return controller.buildParserOutputModel(false);
		}
		finally {
			controller.setSplitParserMode(prevSplit);
		}
	}

	private static OutputModelObject buildContextsOnlyModel(OutputModelController controller, String fileName) {
		ParserFile file = controller.parserFile(fileName);
		controller.setRoot(file);
		file.parser = new Parser(controller.delegate, file, false);
		for (CodeGeneratorExtension ext : controller.extensions) {
			file.parser = ext.parser(file.parser);
		}
		Grammar g = controller.delegate.getGrammar();
		for (Rule r : g.rules.values()) {
			RuleFunction function = controller.rule(r);
			file.parser.funcs.add(function);
			controller.pushCurrentRule(function);
			function.fillNamedActions(controller.delegate, r);
			controller.buildNormalRuleFunction(r, function);
			controller.popCurrentRule();
		}
		return file;
	}

	static ST walk(CodeGenerator gen, OutputModelObject model, SourceType sourceType) {
		Target target = gen.getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}
		STGroup templates = sourceType.isSplitParserType()
			? target.getSplitTemplates()
			: target.getTemplates();
		OutputModelWalker walker = new OutputModelWalker(gen.tool, templates);
		return walker.walk(model, sourceType);
	}

	static void generateAndWriteSplitParser(CodeGenPipeline pipeline, CodeGenerator gen, int errorCount) {
		OutputModelObject model = gen.createControllerForSplit().buildParserOutputModel(SourceType.SOURCE_LEAN);
		Grammar g = gen.g;

		ST dfaST = walk(gen, model, SourceType.SOURCE_DFA);
		if (g.tool.errMgr.getNumErrors() == errorCount) {
			pipeline.writeRecognizer(dfaST, gen, SourceType.SOURCE_DFA);
		}

		ST contextsST = walk(gen, model, SourceType.SOURCE_CONTEXTS);
		if (g.tool.errMgr.getNumErrors() == errorCount) {
			pipeline.writeRecognizer(contextsST, gen, SourceType.SOURCE_CONTEXTS);
		}

		ST leanST = walk(gen, model, SourceType.SOURCE_LEAN);
		if (g.tool.errMgr.getNumErrors() == errorCount) {
			pipeline.writeRecognizer(leanST, gen, SourceType.SOURCE_LEAN);
		}
	}
}
