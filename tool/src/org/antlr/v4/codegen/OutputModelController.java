/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.BaseListenerFile;
import org.antlr.v4.codegen.model.BaseVisitorFile;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.RuleSempredFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.VisitorFile;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Stack;

/** This receives events from SourceGenTriggers.g and asks factory to do work.
 *  Then runs extensions in order on resulting SrcOps to get final list.
 **/
public class OutputModelController {
	/** Who does the work? Doesn't have to be CoreOutputModelFactory. */
	public OutputModelFactory delegate;

	/** Post-processing CodeGeneratorExtension objects; done in order given. */
	public List<CodeGeneratorExtension> extensions = new ArrayList<CodeGeneratorExtension>();

	/** While walking code in rules, this is set to the tree walker that
	 *  triggers actions.
	 */
	public SourceGenTriggers walker;

	/** Context set by the SourceGenTriggers.g */
	public int codeBlockLevel = -1;
	/**
	 * Reserved walk depth. No walker assigns this field, so it stays {@code -1}.
	 */
	public int treeLevel = -1;
	/**
	 * Root model being built, normally a parser file or a lexer file.
	 */
	public OutputModelObject root; // normally ParserFile, LexerFile, ...
	/**
	 * Stack of rule functions currently being built.
	 */
	public Stack<RuleFunction> currentRule = new Stack<RuleFunction>();
	/**
	 * Outermost alternative currently being built.
	 */
	public Alternative currentOuterMostAlt;
	/**
	 * Code block currently being filled.
	 */
	public CodeBlock currentBlock;
	/**
	 * Outermost alternative block currently being filled.
	 */
	public CodeBlockForOuterMostAlt currentOuterMostAlternativeBlock;
	final JavaOutputModelOptimizer optimizer = new JavaOutputModelOptimizer(this);
	private boolean splitParserMode;
	/**
	 * {@code true} on a direct-Java controller, including listener and visitor builds.
	 */
	boolean directJavaMode;

	/**
	 * Stores {@code factory} as the delegate that builds model objects.
	 *
	 * @param factory factory that performs the element builds
	 */
	public OutputModelController(OutputModelFactory factory) {
		this.delegate = factory;
	}

	/**
	 * Returns whether the current build is a split-parser view.
	 *
	 * @return {@code true} when split-parser mode is set
	 */
	boolean isSplitParserMode() {
		return splitParserMode;
	}

	/**
	 * Sets whether later parser builds use a split-parser view.
	 *
	 * @param splitParserMode {@code true} to build a split-parser view
	 */
	void setSplitParserMode(boolean splitParserMode) {
		this.splitParserMode = splitParserMode;
	}

	/**
	 * Appends an extension that filters model objects after the delegate builds them.
	 *
	 * @param ext extension to run
	 */
	public void addExtension(CodeGeneratorExtension ext) { extensions.add(ext); }

	/**
	 * Build a file with a parser containing rule functions. Use the
	 * controller as factory in SourceGenTriggers so it triggers codegen
	 * extensions too, not just the factory functions in this factory.
	 *
	 * @param header {@code true} to name the file as a header
	 * @return parser file model
	 */
	public OutputModelObject buildParserOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		ParserFile file = parserFile(gen.getRecognizerFileName(header));
		setRoot(file);
		file.parser = parser(file);

		Grammar g = delegate.getGrammar();
		for (Rule r : g.rules.values()) {
			buildRuleFunction(file.parser, r);
		}
		if ((g.sempreds != null && !g.sempreds.isEmpty())
				|| (file.parser.sempredFuncs != null && !file.parser.sempredFuncs.isEmpty())) {
			JavaFlatDispatchOptimizer.populateFlatSempreds(delegate, g, file.parser, false);
		}
		if (delegate.getTarget().supportsFlatCst()) {
			FlatCstCodeGenSupport.populateFlatCst(delegate, g, file.parser);
		}
		if (delegate.getTarget().supportsGreenCst()) {
			GreenCstCodeGenSupport.populateGreenCst(delegate, g, file.parser);
		}
		if (delegate.getTarget().supportsStaticParserDfa()) {
			StaticDfaCodeGenSupport.populateStaticParserDfa(g, file.parser);
		}

		return file;
	}

	/**
	 * Builds the parser output model tailored for {@code sourceType}.
	 *
	 * @param sourceType monolithic, header, or split-parser output flavor
	 * @return root {@link ParserFile} output model
	 * @since 4.13.2.25
	 */
	public OutputModelObject buildParserOutputModel(SourceType sourceType) {
		if (sourceType == SourceType.HEADER) {
			return buildParserOutputModel(true);
		}
		if (sourceType == null || sourceType == SourceType.SOURCE) {
			return buildParserOutputModel(false);
		}
		return SplitParserCodeGenSupport.buildParserOutputModel(this, sourceType);
	}

	/**
	 * Builds a lexer file and records each rule's actions and predicates.
	 *
	 * @param header {@code true} to name the file as a header
	 * @return lexer file model
	 */
	public OutputModelObject buildLexerOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		LexerFile file = lexerFile(gen.getRecognizerFileName(header));
		setRoot(file);
		file.lexer = lexer(file);

		Grammar g = delegate.getGrammar();
		for (Rule r : g.rules.values()) {
			buildLexerRuleActions(file.lexer, r);
		}
		if (file.lexer.actionFuncs != null && !file.lexer.actionFuncs.isEmpty()) {
			JavaFlatDispatchOptimizer.populateFlatActions(delegate, file.lexer);
		}
		if (file.lexer.sempredFuncs != null && !file.lexer.sempredFuncs.isEmpty()) {
			JavaFlatDispatchOptimizer.populateFlatSempreds(delegate, g, file.lexer, true);
		}
		if (delegate.getTarget().supportsStaticLexerDfa()) {
			StaticDfaCodeGenSupport.populateStaticLexerDfa(g, file.lexer);
		}

		return file;
	}

	/**
	 * Builds the listener file model.
	 *
	 * @param header {@code true} to name the file as a header
	 * @return listener file model
	 */
	public OutputModelObject buildListenerOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new ListenerFile(delegate, gen.getListenerFileName(header));
	}

	/**
	 * Builds the base-listener file model.
	 *
	 * @param header {@code true} to name the file as a header
	 * @return base-listener file model
	 */
	public OutputModelObject buildBaseListenerOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new BaseListenerFile(delegate, gen.getBaseListenerFileName(header));
	}

	/**
	 * Builds the visitor file model.
	 *
	 * @param header {@code true} to name the file as a header
	 * @return visitor file model
	 */
	public OutputModelObject buildVisitorOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new VisitorFile(delegate, gen.getVisitorFileName(header));
	}

	/**
	 * Builds the base-visitor file model.
	 *
	 * @param header {@code true} to name the file as a header
	 * @return base-visitor file model
	 */
	public OutputModelObject buildBaseVisitorOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new BaseVisitorFile(delegate, gen.getBaseVisitorFileName(header));
	}

	/**
	 * Builds a parser file and passes it through each extension.
	 *
	 * @param fileName target file name
	 * @return parser file model
	 */
	public ParserFile parserFile(String fileName) {
		ParserFile f = delegate.parserFile(fileName);
		for (CodeGeneratorExtension ext : extensions) f = ext.parserFile(f);
		return f;
	}

	/**
	 * Builds a parser model and passes it through each extension.
	 *
	 * @param file enclosing parser file
	 * @return parser model
	 */
	public Parser parser(ParserFile file) {
		Parser p = delegate.parser(file);
		for (CodeGeneratorExtension ext : extensions) p = ext.parser(p);
		return p;
	}

	/**
	 * Builds a lexer file model. Extensions are not applied.
	 *
	 * @param fileName target file name
	 * @return lexer file model
	 */
	public LexerFile lexerFile(String fileName) {
		return new LexerFile(delegate, fileName);
	}

	/**
	 * Builds a lexer model nested in {@code file}. Extensions are not applied.
	 *
	 * @param file enclosing lexer file
	 * @return lexer model
	 */
	public Lexer lexer(LexerFile file) {
		return new Lexer(delegate, file);
	}

	/**
	 * Create RuleFunction per rule and update sempreds,actions of parser
	 * output object with stuff found in r.
	 *
	 * @param parser parser that receives the function
	 * @param r rule to build
	 */
	public void buildRuleFunction(Parser parser, Rule r) {
		RuleFunction function = rule(r);
		parser.funcs.add(function);
		pushCurrentRule(function);
		function.fillNamedActions(delegate, r);

		if ( r instanceof LeftRecursiveRule ) {
			buildLeftRecursiveRuleFunction((LeftRecursiveRule)r,
										   (LeftRecursiveRuleFunction)function);
		}
		else {
			buildNormalRuleFunction(r, function);
			optimizer.optimizeNormalRuleEntry(r, function);
		}
		optimizer.optimizeRuleBody(function);

		Grammar g = getGrammar();
		boolean prunePrecPreds = optimizer.canUseDirectPrecedence(r);
		for (ActionAST a : r.actions) {
			if ( a instanceof PredAST ) {
				PredAST p = (PredAST)a;
				if (prunePrecPreds && JavaOutputModelOptimizer.isSyntheticPrecedencePred(p)) {
					continue;
				}
				RuleSempredFunction rsf = parser.sempredFuncs.get(r);
				if ( rsf==null ) {
					rsf = new RuleSempredFunction(delegate, r, function.ctxType);
					parser.sempredFuncs.put(r, rsf);
				}
				rsf.actions.put(g.sempreds.get(p), new Action(delegate, p));
			}
		}

		popCurrentRule();
	}

	/**
	 * Builds {@code function} as a normal rule, then injects the start action
	 * of each recursive alternative.
	 *
	 * @param r left-recursive rule
	 * @param function function model for {@code r}
	 */
	public void buildLeftRecursiveRuleFunction(LeftRecursiveRule r, LeftRecursiveRuleFunction function) {
		if (!directJavaMode) {
			LeftRecursiveOutputModelSupport.buildLeftRecursiveRuleFunction(this, r, function);
			return;
		}
		buildNormalRuleFunction(r, function);
		StructDecl ruleCtx = function.getEffectiveRuleContext(this);
		Map<String, AltLabelStructDecl> altLabelCtxs = function.getEffectiveAltLabelContexts(this);
		Target target = delegate.getTarget();
		String ctxPrefix = SplitParserCodeGenSupport.getContextPrefix(delegate);

		CodeBlockForOuterMostAlt outerAlt = (CodeBlockForOuterMostAlt) function.code.get(0);
		SrcOp primaryStuff = outerAlt.ops.get(0);
		List<CodeBlockForAlt> primaryAltsCode = collectPrimaryAlts(primaryStuff, r);

		StarBlock opAltStarBlock = (StarBlock) outerAlt.ops.get(1);
		List<CodeBlockForAlt> opAltsCode = collectOpAlts(opAltStarBlock, r);

		if (canDeferDirectLeftRec(target, r, primaryStuff, primaryAltsCode, altLabelCtxs)) {
			outerAlt.deferredLeftRec = true;
			injectDirectDeferredPrimaryAlts(
				r, function, (AltBlock) primaryStuff, primaryAltsCode, ruleCtx, altLabelCtxs, ctxPrefix);
		}
		else {
			injectDirectStandardPrimaryAlts(r, primaryAltsCode, altLabelCtxs, ctxPrefix);
		}

		outerAlt.insertOp(1, DirectJavaActionEmitter.buildRecRuleSetStopToken(
			delegate, ruleCtx, optimizer.canUseFastRecStop(r)));
		boolean omitPrevCtx = optimizer.canOmitPrevCtx(r, function);
		function.omitPrevCtx = omitPrevCtx;
		opAltStarBlock.addIterationOp(DirectJavaActionEmitter.buildRecRuleSetPrevCtx(delegate, ruleCtx, omitPrevCtx));

		injectDirectOpAlts(target, r, function, opAltsCode, altLabelCtxs, ctxPrefix);
	}

	private static List<CodeBlockForAlt> collectPrimaryAlts(SrcOp primaryStuff, LeftRecursiveRule r) {
		List<CodeBlockForAlt> primaryAltsCode = new ArrayList<CodeBlockForAlt>();
		if (primaryStuff instanceof Choice) {
			primaryAltsCode.addAll(((Choice) primaryStuff).alts);
		}
		else {
			primaryAltsCode.add((CodeBlockForAlt) primaryStuff);
		}
		for (int i = 0; i < primaryAltsCode.size(); i++) {
			primaryAltsCode.get(i).flatRecPrimaryAltNum = r.recPrimaryAlts.get(i).altNum;
		}
		return primaryAltsCode;
	}

	private static List<CodeBlockForAlt> collectOpAlts(StarBlock opAltStarBlock, LeftRecursiveRule r) {
		List<CodeBlockForAlt> opAltsCode = new ArrayList<CodeBlockForAlt>();
		SrcOp opStuff = opAltStarBlock.alts.get(0).ops.get(0);
		if (opStuff instanceof AltBlock) {
			opAltsCode.addAll(((AltBlock) opStuff).alts);
		}
		else {
			opAltsCode.add((CodeBlockForAlt) opStuff);
		}
		for (int i = 0; i < opAltsCode.size(); i++) {
			opAltsCode.get(i).flatRecOpAltNum = r.recOpAlts.getElement(i).altNum;
		}
		return opAltsCode;
	}

	private void injectDirectDeferredPrimaryAlts(LeftRecursiveRule r, LeftRecursiveRuleFunction function,
												 AltBlock primaryAltBlock, List<CodeBlockForAlt> primaryAltsCode,
												 StructDecl ruleCtx, Map<String, AltLabelStructDecl> altLabelCtxs,
												 String ctxPrefix) {
		function.deferredLeftRec = true;
		primaryAltBlock.deferredLeftRecRule = function;
		boolean useFusedRecAlt = optimizer.canFuseDeferredSwap(ruleCtx);
		for (int i = 0; i < primaryAltsCode.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recPrimaryAlts.get(i);
			boolean hasLabel = altInfo.altLabel != null;
			String ctxName = hasLabel ? Utils.capitalize(altInfo.altLabel) + "Context" : function.ctxType;
			StructDecl targetCtx = hasLabel ? altLabelCtxs.get(altInfo.altLabel) : ruleCtx;
			primaryAltsCode.get(i).insertOp(0, DirectJavaActionEmitter.buildRecRuleDeferredAltInit(
				delegate, targetCtx, ctxPrefix, ctxName, primaryAltBlock.stateNumber, hasLabel, useFusedRecAlt));
		}
	}

	private void injectDirectStandardPrimaryAlts(LeftRecursiveRule r, List<CodeBlockForAlt> primaryAltsCode,
												 Map<String, AltLabelStructDecl> altLabelCtxs, String ctxPrefix) {
		for (int i = 0; i < primaryAltsCode.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recPrimaryAlts.get(i);
			if (altInfo.altLabel != null) {
				primaryAltsCode.get(i).insertOp(0, DirectJavaActionEmitter.buildRecRuleReplaceContext(
					delegate, altLabelCtxs.get(altInfo.altLabel), ctxPrefix, Utils.capitalize(altInfo.altLabel)));
			}
		}
	}

	private void injectDirectOpAlts(Target target, LeftRecursiveRule r, LeftRecursiveRuleFunction function,
									List<CodeBlockForAlt> opAltsCode, Map<String, AltLabelStructDecl> altLabelCtxs,
									String ctxPrefix) {
		for (int i = 0; i < opAltsCode.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recOpAlts.getElement(i);
			StructDecl targetCtx = altLabelCtxs.get(altInfo.altLabel);
			Action altAction = (altInfo.altLabel != null)
				? DirectJavaActionEmitter.buildRecRuleLabeledAltStartAction(
					delegate, targetCtx, ctxPrefix, r.name, altInfo.altLabel,
					altInfo.leftRecursiveRuleRefLabel, altInfo.isListLabel)
				: DirectJavaActionEmitter.buildRecRuleAltStartAction(
					delegate, targetCtx, ctxPrefix, r.name,
					target.getRuleFunctionContextStructName(function),
					altInfo.leftRecursiveRuleRefLabel, altInfo.isListLabel);
			opAltsCode.get(i).insertOp(0, altAction);
		}
	}

	private boolean canDeferDirectLeftRec(Target target, LeftRecursiveRule r, SrcOp primaryStuff,
										  List<CodeBlockForAlt> primaryAltsCode,
										  Map<String, AltLabelStructDecl> altLabelCtxs) {
		if (!isDeferrableDirectLeftRecRule(target, r, primaryStuff, altLabelCtxs)) {
			return false;
		}
		boolean anyLabeled = false;
		for (int i = 0; i < primaryAltsCode.size(); i++) {
			String lbl = r.recPrimaryAlts.get(i).altLabel;
			if (lbl != null) {
				if (!altLabelCtxs.containsKey(lbl)) {
					return false;
				}
				anyLabeled = true;
			}
		}
		return anyLabeled;
	}

	private boolean isDeferrableDirectLeftRecRule(Target target, LeftRecursiveRule r, SrcOp primaryStuff,
												  Map<String, AltLabelStructDecl> altLabelCtxs) {
		if (!target.supportsDeferredAltBlockContext() || getGrammar().tool.force_atn
				|| optimizer.hasGrammarRawCtxPredicates() || !r.name.equals(r.getBaseContext())
				|| altLabelCtxs == null || altLabelCtxs.isEmpty()) {
			return false;
		}
		if (r.args != null || r.locals != null || r.retvals != null
				|| r.namedActions.get("init") != null || r.finallyAction != null
				|| (r.exceptions != null && !r.exceptions.isEmpty())) {
			return false;
		}
		if (primaryStuff.getClass() != AltBlock.class) {
			return false;
		}
		AltBlock primaryAltBlock = (AltBlock) primaryStuff;
		return primaryAltBlock.label == null
			&& (primaryAltBlock.preamble == null || primaryAltBlock.preamble.isEmpty());
	}

	/**
	 * Walks the block of {@code r} into {@code function}, using the direct
	 * walker and falling back to the legacy tree walker, then sets the context
	 * type and postamble.
	 *
	 * @param r rule whose block is walked
	 * @param function function that receives the operations
	 */
	public void buildNormalRuleFunction(Rule r, RuleFunction function) {
		// TRIGGER factory functions for rule alts, elements
		GrammarAST blk = (GrammarAST)r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		boolean walkedDirect = false;
		try {
			DirectSourceGenTriggers direct = new DirectSourceGenTriggers(this);
			function.code = DefaultOutputModelFactory.list(direct.walkRuleBlock(blk));
			function.hasLookaheadBlock = direct.hasLookaheadBlock;
			walkedDirect = true;
		}
		catch (DirectSourceGenTriggers.UnsupportedAstShape fallback) {
			// Fall back to legacy ANTLR 3 tree parser for malformed ASTs.
		}
		if (!walkedDirect) {
			GrammarASTAdaptor adaptor = new GrammarASTAdaptor(r.ast.token.getInputStream());
			CommonTreeNodeStream nodes = new CommonTreeNodeStream(adaptor, blk);
			walker = new SourceGenTriggers(nodes, this);
			try {
				// walk AST of rule alts/elements
				function.code = DefaultOutputModelFactory.list(walker.block(null, null));
				function.hasLookaheadBlock = walker.hasLookaheadBlock;
			}
			catch (org.antlr.runtime.RecognitionException e){
				e.printStackTrace(System.err);
			}
		}

		function.ctxType = delegate.getTarget().getRuleFunctionContextStructName(function);

		function.postamble = rulePostamble(function, r);
	}

	/**
	 * Records lexer actions and semantic predicates of {@code r} on {@code lexer}.
	 *
	 * @param lexer lexer that receives the actions
	 * @param r lexer rule
	 */
	public void buildLexerRuleActions(Lexer lexer, final Rule r) {
		if (r.actions.isEmpty()) {
			return;
		}

		CodeGenerator gen = delegate.getGenerator();
		Grammar g = delegate.getGrammar();
		String ctxType = delegate.getTarget().getRuleFunctionContextStructName(r);
		RuleActionFunction raf = lexer.actionFuncs.get(r);
		if ( raf==null ) {
			raf = new RuleActionFunction(delegate, r, ctxType);
		}

		for (ActionAST a : r.actions) {
			if ( a instanceof PredAST ) {
				PredAST p = (PredAST)a;
				RuleSempredFunction rsf = lexer.sempredFuncs.get(r);
				if ( rsf==null ) {
					rsf = new RuleSempredFunction(delegate, r, ctxType);
					lexer.sempredFuncs.put(r, rsf);
				}
				rsf.actions.put(g.sempreds.get(p), new Action(delegate, p));
			}
			else if ( a.getType()== ANTLRParser.ACTION ) {
				raf.actions.put(g.lexerActions.get(a), new Action(delegate, a));
			}
		}

		if (!raf.actions.isEmpty() && !lexer.actionFuncs.containsKey(r)) {
			// only add to lexer if the function actually contains actions
			lexer.actionFuncs.put(r, raf);
		}
	}

	/**
	 * Flags set while classifying action chunks for flat predicate dispatch.
	 */
	static final class ActionRefs {
		/**
		 * {@code true} when a chunk refers to the local rule context.
		 */
		boolean referencesLocalCtx;
		/**
		 * {@code true} when a chunk refers to the predicate index.
		 */
		boolean referencesPredIndex;

		/**
		 * Clears both reference flags.
		 */
		void reset() {
			referencesLocalCtx = false;
			referencesPredIndex = false;
		}
	}

	/**
	 * Classifies {@code chunks} into {@code refs}.
	 *
	 * @param chunks action chunks to inspect
	 * @param refs flags updated by the classification
	 */
	static void analyzeActionChunks(List<ActionChunk> chunks, ActionRefs refs) {
		JavaFlatDispatchOptimizer.analyzeActionChunks(chunks, refs);
	}

	/**
	 * Builds the rule function and passes it through each extension.
	 *
	 * @param r grammar rule
	 * @return rule function
	 */
	public RuleFunction rule(Rule r) {
		RuleFunction rf = delegate.rule(r);
		for (CodeGeneratorExtension ext : extensions) rf = ext.rule(rf);
		return rf;
	}

	/**
	 * Builds the rule postamble and passes it through each extension.
	 *
	 * @param function rule function being finished
	 * @param r grammar rule
	 * @return postamble operations
	 */
	public List<SrcOp> rulePostamble(RuleFunction function, Rule r) {
		List<SrcOp> ops = delegate.rulePostamble(function, r);
		for (CodeGeneratorExtension ext : extensions) ops = ext.rulePostamble(ops);
		return ops;
	}

	/**
	 * Returns the delegate grammar.
	 *
	 * @return grammar being generated
	 */
	public Grammar getGrammar() { return delegate.getGrammar(); }

	/**
	 * Returns the delegate generator.
	 *
	 * @return owning code generator
	 */
	public CodeGenerator getGenerator() { return delegate.getGenerator(); }

	/**
	 * Starts an alternative and, when it is outermost, records that block.
	 *
	 * @param alt grammar alternative
	 * @param outerMost {@code true} for an outermost alternative
	 * @return alternative block after extensions
	 */
	public CodeBlockForAlt alternative(Alternative alt, boolean outerMost) {
		CodeBlockForAlt blk = delegate.alternative(alt, outerMost);
		if ( outerMost ) {
			currentOuterMostAlternativeBlock = (CodeBlockForOuterMostAlt)blk;
		}
		for (CodeGeneratorExtension ext : extensions) blk = ext.alternative(blk, outerMost);
		return blk;
	}

	/**
	 * Stores {@code ops} in {@code blk} and passes the block through each extension.
	 *
	 * @param blk alternative block
	 * @param ops operations collected for the alternative
	 * @param outerMost {@code true} when the block is outermost
	 * @return finished block
	 */
	public CodeBlockForAlt finishAlternative(CodeBlockForAlt blk, List<SrcOp> ops,
											 boolean outerMost)
	{
		blk = delegate.finishAlternative(blk, ops);
		for (CodeGeneratorExtension ext : extensions) blk = ext.finishAlternative(blk, outerMost);
		return blk;
	}

	/**
	 * Builds a rule reference and passes it through each extension.
	 *
	 * @param ID rule-reference node
	 * @param label label, or {@code null}
	 * @param args argument action, or {@code null}
	 * @return rule-reference operations
	 */
	public List<SrcOp> ruleRef(GrammarAST ID, GrammarAST label, GrammarAST args) {
		List<SrcOp> ops = delegate.ruleRef(ID, label, args);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.ruleRef(ops);
		}
		return ops;
	}

	/**
	 * Builds a token reference and passes it through each extension.
	 *
	 * @param ID token-reference node
	 * @param label label, or {@code null}
	 * @param args argument action, or {@code null}
	 * @return token-reference operations
	 */
	public List<SrcOp> tokenRef(GrammarAST ID, GrammarAST label, GrammarAST args)
	{
		List<SrcOp> ops = delegate.tokenRef(ID, label, args);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.tokenRef(ops);
		}
		return ops;
	}

	/**
	 * Builds a string-literal reference and passes it through each extension.
	 *
	 * @param ID string-literal node
	 * @param label label, or {@code null}
	 * @return string-reference operations
	 */
	public List<SrcOp> stringRef(GrammarAST ID, GrammarAST label) {
		List<SrcOp> ops = delegate.stringRef(ID, label);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.stringRef(ops);
		}
		return ops;
	}

	/**
	 * Builds a set match, optionally complemented, and passes it through each extension.
	 *
	 * @param setAST set element
	 * @param labelAST label, or {@code null}
	 * @param invert {@code true} for a complemented set
	 * @return set-match operations
	 */
	public List<SrcOp> set(GrammarAST setAST, GrammarAST labelAST, boolean invert) {
		List<SrcOp> ops = delegate.set(setAST, labelAST, invert);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.set(ops);
		}
		return ops;
	}

	/**
	 * Builds an empty alternative and passes it through each extension.
	 *
	 * @param alt empty alternative
	 * @param outerMost {@code true} when the alternative is outermost
	 * @return alternative block
	 */
	public CodeBlockForAlt epsilon(Alternative alt, boolean outerMost) {
		CodeBlockForAlt blk = delegate.epsilon(alt, outerMost);
		for (CodeGeneratorExtension ext : extensions) blk = ext.epsilon(blk);
		return blk;
	}

	/**
	 * Builds a wildcard match and passes it through each extension.
	 *
	 * @param ast wildcard node
	 * @param labelAST label, or {@code null}
	 * @return wildcard operations
	 */
	public List<SrcOp> wildcard(GrammarAST ast, GrammarAST labelAST) {
		List<SrcOp> ops = delegate.wildcard(ast, labelAST);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.wildcard(ops);
		}
		return ops;
	}

	/**
	 * Builds an embedded action and passes it through each extension.
	 *
	 * @param ast action node
	 * @return action operations
	 */
	public List<SrcOp> action(ActionAST ast) {
		List<SrcOp> ops = delegate.action(ast);
		for (CodeGeneratorExtension ext : extensions) ops = ext.action(ops);
		return ops;
	}

	/**
	 * Builds a semantic predicate and passes it through each extension.
	 *
	 * @param ast predicate action
	 * @return predicate operations
	 */
	public List<SrcOp> sempred(ActionAST ast) {
		List<SrcOp> ops = delegate.sempred(ast);
		for (CodeGeneratorExtension ext : extensions) ops = ext.sempred(ops);
		return ops;
	}

	/**
	 * Builds an alternative-block choice and passes it through each extension.
	 *
	 * @param blkAST block node
	 * @param alts alternative bodies
	 * @param label label, or {@code null}
	 * @return choice model
	 */
	public Choice getChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts, GrammarAST label) {
		Choice c = delegate.getChoiceBlock(blkAST, alts, label);
		for (CodeGeneratorExtension ext : extensions) c = ext.getChoiceBlock(c);
		return c;
	}

	/**
	 * Builds a subrule choice, passes it through each extension, and restores
	 * a standard lookahead expression when a compact single-token form no longer applies.
	 *
	 * @param ebnfRoot subrule root
	 * @param alts alternative bodies
	 * @return subrule choice
	 */
	public Choice getEBNFBlock(GrammarAST ebnfRoot, List<CodeBlockForAlt> alts) {
		Choice c = delegate.getEBNFBlock(ebnfRoot, alts);
		for (CodeGeneratorExtension ext : extensions) c = ext.getEBNFBlock(c);
		if (c instanceof LL1OptionalBlockSingleAlt) {
			((LL1OptionalBlockSingleAlt) c).ensureStandardExprIfNeeded();
		}
		else if (c instanceof LL1StarBlockSingleAlt) {
			((LL1StarBlockSingleAlt) c).ensureStandardLoopExprIfNeeded();
		}
		return c;
	}

	/**
	 * Returns whether the delegate or any extension needs an implicit label.
	 *
	 * @param ID referenced element
	 * @param op element operation
	 * @return {@code true} when an implicit label is required
	 */
	public boolean needsImplicitLabel(GrammarAST ID, LabeledOp op) {
		boolean needs = delegate.needsImplicitLabel(ID, op);
		for (CodeGeneratorExtension ext : extensions) needs |= ext.needsImplicitLabel(ID, op);
		return needs;
	}

	/**
	 * Returns the root model.
	 *
	 * @return {@link #root}
	 */
	public OutputModelObject getRoot() { return root; }

	/**
	 * Stores the root model.
	 *
	 * @param root root output model
	 */
	public void setRoot(OutputModelObject root) { this.root = root; }

	/**
	 * Returns the rule function on top of {@link #currentRule}.
	 *
	 * @return current rule function, or {@code null} when the stack is empty
	 */
	public RuleFunction getCurrentRuleFunction() {
		if ( !currentRule.isEmpty() )	return currentRule.peek();
		return null;
	}

	/**
	 * Pushes {@code r} as the rule function being built.
	 *
	 * @param r rule function
	 */
	public void pushCurrentRule(RuleFunction r) { currentRule.push(r); }

	/**
	 * Pops the current rule function.
	 *
	 * @return popped function, or {@code null} when the stack is empty
	 */
	public RuleFunction popCurrentRule() {
		if ( !currentRule.isEmpty() ) return currentRule.pop();
		return null;
	}

	/**
	 * Returns the outermost alternative currently being built.
	 *
	 * @return {@link #currentOuterMostAlt}
	 */
	public Alternative getCurrentOuterMostAlt() { return currentOuterMostAlt; }

	/**
	 * Stores the outermost alternative currently being built.
	 *
	 * @param currentOuterMostAlt alternative, or {@code null}
	 */
	public void setCurrentOuterMostAlt(Alternative currentOuterMostAlt) { this.currentOuterMostAlt = currentOuterMostAlt; }

	/**
	 * Stores the code block currently being filled.
	 * @param blk current block
	 */
	public void setCurrentBlock(CodeBlock blk) {
		currentBlock = blk;
	}

	/**
	 * Returns the code block currently being filled.
	 * @return {@link #currentBlock}
	 */
	public CodeBlock getCurrentBlock() {
		return currentBlock;
	}

	/**
	 * Stores the outermost alternative block currently being filled.
	 * @param currentOuterMostAlternativeBlock outermost block
	 */
	public void setCurrentOuterMostAlternativeBlock(CodeBlockForOuterMostAlt currentOuterMostAlternativeBlock) {
		this.currentOuterMostAlternativeBlock = currentOuterMostAlternativeBlock;
	}

	/**
	 * Returns the outermost alternative block currently being filled.
	 * @return {@link #currentOuterMostAlternativeBlock}
	 */
	public CodeBlockForOuterMostAlt getCurrentOuterMostAlternativeBlock() {
		return currentOuterMostAlternativeBlock;
	}

	/**
	 * Returns the code-block nesting level.
	 * @return {@link #codeBlockLevel}
	 */
	public int getCodeBlockLevel() { return codeBlockLevel; }
}
