/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.BaseListenerFile;
import org.antlr.v4.codegen.model.BaseVisitorFile;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.FlatActionCase;
import org.antlr.v4.codegen.model.FlatSempredCase;
import org.antlr.v4.codegen.model.FlatSempredHelper;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.LexerFile;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.RuleSempredFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.VisitorFile;
import org.antlr.v4.codegen.model.Wildcard;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LabelRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.NonLocalAttrRef;
import org.antlr.v4.codegen.model.chunk.RetValueRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.SetNonLocalAttr;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef;
import org.antlr.v4.codegen.model.chunk.TokenRef;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Stack;
import java.util.TreeMap;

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
	public int treeLevel = -1;
	public OutputModelObject root; // normally ParserFile, LexerFile, ...
	public Stack<RuleFunction> currentRule = new Stack<RuleFunction>();
	public Alternative currentOuterMostAlt;
	public CodeBlock currentBlock;
	public CodeBlockForOuterMostAlt currentOuterMostAlternativeBlock;
	private Boolean grammarHasRawCtxPredicates;

	public OutputModelController(OutputModelFactory factory) {
		this.delegate = factory;
	}

	public void addExtension(CodeGeneratorExtension ext) { extensions.add(ext); }

	/** Build a file with a parser containing rule functions. Use the
	 *  controller as factory in SourceGenTriggers so it triggers codegen
	 *  extensions too, not just the factory functions in this factory.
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
		populateFlatSempreds(file.parser, false);

		return file;
	}

	public OutputModelObject buildLexerOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		LexerFile file = lexerFile(gen.getRecognizerFileName(header));
		setRoot(file);
		file.lexer = lexer(file);

		Grammar g = delegate.getGrammar();
		for (Rule r : g.rules.values()) {
			buildLexerRuleActions(file.lexer, r);
		}
		populateFlatActions(file.lexer);
		populateFlatSempreds(file.lexer, true);

		return file;
	}

	public OutputModelObject buildListenerOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new ListenerFile(delegate, gen.getListenerFileName(header));
	}

	public OutputModelObject buildBaseListenerOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new BaseListenerFile(delegate, gen.getBaseListenerFileName(header));
	}

	public OutputModelObject buildVisitorOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new VisitorFile(delegate, gen.getVisitorFileName(header));
	}

	public OutputModelObject buildBaseVisitorOutputModel(boolean header) {
		CodeGenerator gen = delegate.getGenerator();
		return new BaseVisitorFile(delegate, gen.getBaseVisitorFileName(header));
	}

	public ParserFile parserFile(String fileName) {
		ParserFile f = delegate.parserFile(fileName);
		for (CodeGeneratorExtension ext : extensions) f = ext.parserFile(f);
		return f;
	}

	public Parser parser(ParserFile file) {
		Parser p = delegate.parser(file);
		for (CodeGeneratorExtension ext : extensions) p = ext.parser(p);
		return p;
	}

	public LexerFile lexerFile(String fileName) {
		return new LexerFile(delegate, fileName);
	}

	public Lexer lexer(LexerFile file) {
		return new Lexer(delegate, file);
	}

	/** Create RuleFunction per rule and update sempreds,actions of parser
	 *  output object with stuff found in r.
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
			optimizeLabeledAltRule(r, function);
			if (delegate.getTarget().supportsCompactRuleEntry()
					&& function.getClass() == RuleFunction.class
					&& function.deferredLL1Block == null
					&& function.deferredAltBlock == null
					&& function.directAltLabel == null) {
				function.compactRuleEntry = true;
				if ((function.namedActions == null || !function.namedActions.containsKey("init"))
						&& function.code != null && function.code.size() == 1
						&& function.code.get(0) instanceof CodeBlockForOuterMostAlt) {
					CodeBlockForOuterMostAlt outer = (CodeBlockForOuterMostAlt) function.code.get(0);
					if (outer.altLabel == null
							&& outer.alt != null && outer.alt.altNum == 1
							&& outer.deferredRule == null
							&& !outer.deferredAltBlock
							&& !outer.deferredLeftRec
							&& !outer.directInit) {
						function.compactSingleAltEntry = true;
						outer.mergedOuterAlt1 = true;
					}
				}
			}
		}
		if (delegate.getTarget().supportsCompactAltBlocks()) {
			markCompactAltBlocks(function);
		}

		Grammar g = getGrammar();
		for (ActionAST a : r.actions) {
			if ( a instanceof PredAST ) {
				PredAST p = (PredAST)a;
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

	public void buildLeftRecursiveRuleFunction(LeftRecursiveRule r, LeftRecursiveRuleFunction function) {
		buildNormalRuleFunction(r, function);

		StructDecl ruleCtx = function.getEffectiveRuleContext(this);
		Map<String, AltLabelStructDecl> altLabelCtxs = function.getEffectiveAltLabelContexts(this);

		// now inject code to start alts
		Target target = delegate.getTarget();
		STGroup codegenTemplates = target.getTemplates();

		// pick out alt(s) for primaries
		CodeBlockForOuterMostAlt outerAlt = (CodeBlockForOuterMostAlt)function.code.get(0);
		List<CodeBlockForAlt> primaryAltsCode = new ArrayList<CodeBlockForAlt>();
		SrcOp primaryStuff = outerAlt.ops.get(0);
		if ( primaryStuff instanceof Choice ) {
			Choice primaryAltBlock = (Choice) primaryStuff;
			primaryAltsCode.addAll(primaryAltBlock.alts);
		}
		else { // just a single alt I guess; no block
			primaryAltsCode.add((CodeBlockForAlt)primaryStuff);
		}

		// pick out alt(s) for op alts
		StarBlock opAltStarBlock = (StarBlock)outerAlt.ops.get(1);
		CodeBlockForAlt altForOpAltBlock = opAltStarBlock.alts.get(0);
		List<CodeBlockForAlt> opAltsCode = new ArrayList<CodeBlockForAlt>();
		SrcOp opStuff = altForOpAltBlock.ops.get(0);
		if ( opStuff instanceof AltBlock ) {
			AltBlock opAltBlock = (AltBlock)opStuff;
			opAltsCode.addAll(opAltBlock.alts);
		}
		else { // just a single alt I guess; no block
			opAltsCode.add((CodeBlockForAlt)opStuff);
		}

		// Insert code in front of each primary alt to create specialized ctx if there was a label
		boolean deferLeftRec = target.supportsDeferredAltBlockContext()
			&& !getGrammar().tool.force_atn
			&& !hasGrammarRawCtxPredicates()
			&& r.args == null && r.locals == null && r.retvals == null
			&& r.namedActions.get("init") == null
			&& (r.exceptions == null || r.exceptions.isEmpty()) && r.finallyAction == null
			&& r.name.equals(r.getBaseContext())
			&& primaryStuff.getClass() == AltBlock.class
			&& ((AltBlock) primaryStuff).label == null
			&& (((AltBlock) primaryStuff).preamble == null || ((AltBlock) primaryStuff).preamble.isEmpty())
			&& altLabelCtxs != null && !altLabelCtxs.isEmpty();
		if (deferLeftRec) {
			boolean anyLabeled = false;
			for (int i = 0; i < primaryAltsCode.size(); i++) {
				String lbl = r.recPrimaryAlts.get(i).altLabel;
				if (lbl != null) {
					if (!altLabelCtxs.containsKey(lbl)) {
						deferLeftRec = false;
						break;
					}
					anyLabeled = true;
				}
			}
			if (!anyLabeled) {
				deferLeftRec = false;
			}
		}

		if (deferLeftRec) {
			AltBlock primaryAltBlock = (AltBlock) primaryStuff;
			function.deferredLeftRec = true;
			outerAlt.deferredLeftRec = true;
			primaryAltBlock.deferredLeftRecRule = function;
			for (int i = 0; i < primaryAltsCode.size(); i++) {
				LeftRecursiveRuleAltInfo altInfo = r.recPrimaryAlts.get(i);
				boolean hasLabel = altInfo.altLabel != null;
				ST altActionST = codegenTemplates.getInstanceOf("recRuleDeferredAltInit");
				altActionST.add("ctxName", hasLabel ? Utils.capitalize(altInfo.altLabel) + "Context" : function.ctxType);
				altActionST.add("decState", primaryAltBlock.stateNumber);
				altActionST.add("hasLabel", hasLabel);
				Action altAction =
					new Action(delegate, hasLabel ? altLabelCtxs.get(altInfo.altLabel) : ruleCtx, altActionST);
				primaryAltsCode.get(i).insertOp(0, altAction);
			}
		}
		else {
			for (int i = 0; i < primaryAltsCode.size(); i++) {
				LeftRecursiveRuleAltInfo altInfo = r.recPrimaryAlts.get(i);
				if ( altInfo.altLabel==null ) continue;
				ST altActionST = codegenTemplates.getInstanceOf("recRuleReplaceContext");
				altActionST.add("ctxName", Utils.capitalize(altInfo.altLabel));
				Action altAction =
					new Action(delegate, altLabelCtxs.get(altInfo.altLabel), altActionST);
				CodeBlockForAlt alt = primaryAltsCode.get(i);
				alt.insertOp(0, altAction);
			}
		}

		// Insert code to set ctx.stop after primary block and before op * loop
		ST setStopTokenAST = codegenTemplates.getInstanceOf("recRuleSetStopToken");
		Action setStopTokenAction = new Action(delegate, ruleCtx, setStopTokenAST);
		outerAlt.insertOp(1, setStopTokenAction);

		// Insert code to set _prevctx at start of * loop
		ST setPrevCtx = codegenTemplates.getInstanceOf("recRuleSetPrevCtx");
		Action setPrevCtxAction = new Action(delegate, ruleCtx, setPrevCtx);
		opAltStarBlock.addIterationOp(setPrevCtxAction);

		// Insert code in front of each op alt to create specialized ctx if there was an alt label
		for (int i = 0; i < opAltsCode.size(); i++) {
			ST altActionST;
			LeftRecursiveRuleAltInfo altInfo = r.recOpAlts.getElement(i);
			String templateName;
			if ( altInfo.altLabel!=null ) {
				templateName = "recRuleLabeledAltStartAction";
				altActionST = codegenTemplates.getInstanceOf(templateName);
				altActionST.add("currentAltLabel", altInfo.altLabel);
				altActionST.add("ctxName", delegate.getTarget().getRuleFunctionContextStructName(function));
			}
			else {
				templateName = "recRuleAltStartAction";
				altActionST = codegenTemplates.getInstanceOf(templateName);
				altActionST.add("ctxName", delegate.getTarget().getRuleFunctionContextStructName(function));
			}
			altActionST.add("ruleName", r.name);
			// add label of any lr ref we deleted
			altActionST.add("label", altInfo.leftRecursiveRuleRefLabel);
			if (altActionST.impl.formalArguments.containsKey("isListLabel")) {
				altActionST.add("isListLabel", altInfo.isListLabel);
			}
			else if (altInfo.isListLabel) {
				delegate.getGenerator().tool.errMgr.toolError(ErrorType.CODE_TEMPLATE_ARG_ISSUE, templateName, "isListLabel");
			}
			Action altAction =
				new Action(delegate, altLabelCtxs.get(altInfo.altLabel), altActionST);
			CodeBlockForAlt alt = opAltsCode.get(i);
			alt.insertOp(0, altAction);
		}
	}

	public void buildNormalRuleFunction(Rule r, RuleFunction function) {
		CodeGenerator gen = delegate.getGenerator();
		// TRIGGER factory functions for rule alts, elements
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor(r.ast.token.getInputStream());
		GrammarAST blk = (GrammarAST)r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		CommonTreeNodeStream nodes = new CommonTreeNodeStream(adaptor,blk);
		walker = new SourceGenTriggers(nodes, this);
		try {
			// walk AST of rule alts/elements
			function.code = DefaultOutputModelFactory.list(walker.block(null, null));
			function.hasLookaheadBlock = walker.hasLookaheadBlock;
		}
		catch (org.antlr.runtime.RecognitionException e){
			e.printStackTrace(System.err);
		}

		function.ctxType = delegate.getTarget().getRuleFunctionContextStructName(function);

		function.postamble = rulePostamble(function, r);
	}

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

	private void optimizeLabeledAltRule(Rule r, RuleFunction function) {
		Grammar g = getGrammar();
		if (g.tool.force_atn
				|| function.getClass() != RuleFunction.class
				|| r.args != null || r.locals != null || r.retvals != null
				|| r.namedActions.get("init") != null
				|| function.code == null || function.code.size() != 1) {
			return;
		}
		String baseName = r.getBaseContext();
		Rule baseRule = r.name.equals(baseName) ? r : g.getRule(baseName);
		if (baseRule == null
				|| !baseRule.name.equals(baseRule.getBaseContext())
				|| baseRule.args != null || baseRule.locals != null || baseRule.retvals != null) {
			return;
		}
		Map<String, AltLabelStructDecl> altLabelCtxs = function.getEffectiveAltLabelContexts(this);
		if (altLabelCtxs == null || altLabelCtxs.isEmpty()) {
			return;
		}
		boolean hasListener = g.tool.gen_listener;
		SrcOp rootOp = function.code.get(0);
		if (rootOp instanceof CodeBlockForOuterMostAlt) {
			CodeBlockForOuterMostAlt alt = (CodeBlockForOuterMostAlt) rootOp;
			if (alt.altLabel != null && altLabelCtxs.containsKey(alt.altLabel)) {
				function.directAltLabel = alt.altLabel;
				function.directAltHasListener = hasListener;
				alt.directInit = true;
				alt.directInitHasListener = hasListener;
			}
		}
		else if (rootOp.getClass() == LL1AltBlock.class
				&& (r.exceptions == null || r.exceptions.isEmpty()) && r.finallyAction == null) {
			LL1AltBlock blk = (LL1AltBlock) rootOp;
			if (blk.label == null
					&& (blk.preamble == null || blk.preamble.isEmpty())
					&& blk.alts != null && !blk.alts.isEmpty()) {
				boolean anyLabeled = false;
				for (CodeBlockForAlt a : blk.alts) {
					if (!(a instanceof CodeBlockForOuterMostAlt)) {
						return;
					}
					String lbl = ((CodeBlockForOuterMostAlt) a).altLabel;
					if (lbl != null) {
						if (!altLabelCtxs.containsKey(lbl)) {
							return;
						}
						anyLabeled = true;
					}
				}
				if (anyLabeled) {
					function.deferredLL1Block = blk;
					function.directAltHasListener = hasListener;
					blk.deferredRule = function;
					for (CodeBlockForAlt a : blk.alts) {
						CodeBlockForOuterMostAlt oa = (CodeBlockForOuterMostAlt) a;
						oa.deferredRule = function;
						oa.deferredStateNumber = blk.stateNumber;
					}
				}
			}
		}
		else if (delegate.getTarget().supportsDeferredAltBlockContext()
				&& !hasGrammarRawCtxPredicates()
				&& rootOp.getClass() == AltBlock.class
				&& (r.exceptions == null || r.exceptions.isEmpty()) && r.finallyAction == null) {
			AltBlock blk = (AltBlock) rootOp;
			if (blk.label == null
					&& (blk.preamble == null || blk.preamble.isEmpty())
					&& blk.alts != null && !blk.alts.isEmpty()) {
				boolean anyLabeled = false;
				for (CodeBlockForAlt a : blk.alts) {
					if (!(a instanceof CodeBlockForOuterMostAlt)) {
						return;
					}
					String lbl = ((CodeBlockForOuterMostAlt) a).altLabel;
					if (lbl != null) {
						if (!altLabelCtxs.containsKey(lbl)) {
							return;
						}
						anyLabeled = true;
					}
				}
				if (anyLabeled) {
					function.deferredAltBlock = blk;
					blk.deferredRule = function;
					for (CodeBlockForAlt a : blk.alts) {
						CodeBlockForOuterMostAlt oa = (CodeBlockForOuterMostAlt) a;
						oa.deferredRule = function;
						oa.deferredAltBlock = true;
						oa.deferredStateNumber = blk.stateNumber;
					}
				}
			}
		}
	}

	/**
	 * Returns {@code true} if any semantic predicate in the grammar directly
	 * references raw parser context identifiers ({@code _ctx}, {@code _localctx},
	 * {@code getContext}, {@code getRuleContext}, {@code getInvokingContext})
	 * without ANTLR {@code $}-attribute translation (which sets
	 * {@code SemanticContext.Predicate.isCtxDependent}). When present, deferred
	 * {@link AltBlock} prediction is disabled so {@code enterRule} always
	 * installs the authentic rule context before any predicate executes.
	 */
	private boolean hasGrammarRawCtxPredicates() {
		if (grammarHasRawCtxPredicates != null) {
			return grammarHasRawCtxPredicates;
		}
		Grammar g = getGrammar();
		boolean found = false;
		if (g != null && g.sempreds != null && !g.sempreds.isEmpty()) {
			for (PredAST pred : g.sempreds.keySet()) {
				String text = pred != null ? pred.getText() : null;
				if (text != null && (JavaIdentifierScanner.containsIdentifier(text, "_ctx")
						|| JavaIdentifierScanner.containsIdentifier(text, "_localctx")
						|| JavaIdentifierScanner.containsIdentifier(text, "getContext")
						|| JavaIdentifierScanner.containsIdentifier(text, "getRuleContext")
						|| JavaIdentifierScanner.containsIdentifier(text, "getInvokingContext"))) {
					found = true;
					break;
				}
			}
		}
		grammarHasRawCtxPredicates = found;
		return found;
	}

	/**
	 * Marks {@link CodeBlockForAlt} nodes whose outer {@code { ... }} braces
	 * are redundant because either the enclosing Java construct already
	 * provides a dedicated block scope or the block is provably free of local
	 * variable declarations.
	 */
	private void markCompactAltBlocks(RuleFunction function) {
		if (function.code == null || function.code.isEmpty()) {
			return;
		}
		boolean hasAfter = function.namedActions != null && function.namedActions.containsKey("after");
		boolean hasPostamble = function.postamble != null && !function.postamble.isEmpty();
		if (function.code.size() == 1) {
			SrcOp root = function.code.get(0);
			if (root instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) root, !hasAfter && !hasPostamble);
			}
			else if (root instanceof Choice) {
				markCompactChoice((Choice) root);
			}
			return;
		}
		for (SrcOp op : function.code) {
			if (op instanceof Choice) {
				markCompactChoice((Choice) op);
			}
			else if (op instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) op, false);
			}
		}
	}

	private void markCompactChoice(Choice choice) {
		if (choice.alts == null || choice.alts.isEmpty()) {
			return;
		}
		boolean altsBraced;
		if (choice instanceof LL1OptionalBlockSingleAlt
				|| choice instanceof LL1StarBlockSingleAlt
				|| choice instanceof LL1PlusBlockSingleAlt
				|| choice instanceof StarBlock) {
			altsBraced = true;
		}
		else if (choice instanceof OptionalBlock || choice instanceof PlusBlock) {
			altsBraced = choice.alts.size() == 1;
		}
		else if (choice instanceof LL1AltBlock) {
			LL1AltBlock ll1 = (LL1AltBlock) choice;
			altsBraced = ll1.altTests != null && !ll1.altTests.isEmpty();
		}
		else {
			altsBraced = false;
		}
		for (CodeBlockForAlt alt : choice.alts) {
			if (alt != null) {
				markCompactCodeBlock(alt, altsBraced);
			}
		}
	}

	private void markCompactCodeBlock(CodeBlockForAlt blk, boolean alreadyBraced) {
		boolean noLocals = blk.locals == null || blk.locals.isEmpty();
		boolean noPreamble = blk.preamble == null || blk.preamble.isEmpty();
		if (noLocals && (alreadyBraced || (noPreamble && isLocalDeclFree(blk)))) {
			blk.omitBraces = true;
		}
		if (blk.ops == null || blk.ops.isEmpty()) {
			return;
		}
		if (noLocals && noPreamble) {
			SrcOp sole = null;
			int nonNullCount = 0;
			for (int i = 0, n = blk.ops.size(); i < n; i++) {
				SrcOp op = blk.ops.get(i);
				if (op != null) {
					sole = op;
					nonNullCount++;
					if (nonNullCount > 1) {
						break;
					}
				}
			}
			if (nonNullCount == 1 && sole instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) sole, alreadyBraced || !blk.omitBraces);
				return;
			}
		}
		for (int i = 0, n = blk.ops.size(); i < n; i++) {
			SrcOp op = blk.ops.get(i);
			if (op instanceof Choice) {
				markCompactChoice((Choice) op);
			}
			else if (op instanceof CodeBlockForAlt) {
				markCompactCodeBlock((CodeBlockForAlt) op, false);
			}
		}
	}

	private static boolean isLocalDeclFree(CodeBlockForAlt blk) {
		if (blk.ops == null || blk.ops.isEmpty()) {
			return true;
		}
		for (int i = 0, n = blk.ops.size(); i < n; i++) {
			SrcOp op = blk.ops.get(i);
			if (op == null) {
				continue;
			}
			if (op instanceof CodeBlockForAlt) {
				CodeBlockForAlt nested = (CodeBlockForAlt) op;
				if ((nested.locals != null && !nested.locals.isEmpty())
						|| (nested.preamble != null && !nested.preamble.isEmpty())
						|| !isLocalDeclFree(nested)) {
					return false;
				}
			}
			else if (op instanceof AltBlock) {
				AltBlock ab = (AltBlock) op;
				if (ab.deferredRule != null || ab.deferredLeftRecRule != null) {
					return false;
				}
			}
			else if (!(op instanceof Choice
					|| op instanceof InvokeRule
					|| op instanceof MatchToken
					|| op instanceof MatchSet
					|| op instanceof Wildcard
					|| op instanceof SemPred
					|| op instanceof AddToLabelList
					|| op instanceof CaptureNextToken
					|| op instanceof CaptureNextTokenType
					|| op instanceof Sync
					|| op instanceof ThrowNoViableAlt)) {
				return false;
			}
		}
		return true;
	}

	private void populateFlatActions(Lexer lexer) {
		if (!delegate.getTarget().supportsFlatActionAndSempredDispatch()
				|| lexer.actionFuncs == null || lexer.actionFuncs.isEmpty()) {
			return;
		}
		TreeMap<Integer, FlatActionCase> byIndex = new TreeMap<Integer, FlatActionCase>();
		for (RuleActionFunction raf : lexer.actionFuncs.values()) {
			for (Map.Entry<Integer, Action> entry : raf.actions.entrySet()) {
				Integer idx = entry.getKey();
				if (idx == null || byIndex.containsKey(idx)) {
					return;
				}
				byIndex.put(idx, new FlatActionCase(delegate, idx, entry.getValue()));
			}
		}
		if (!byIndex.isEmpty()) {
			lexer.flatActions = new ArrayList<FlatActionCase>(byIndex.values());
		}
	}

	private void populateFlatSempreds(Recognizer recog, boolean isLexer) {
		if (!delegate.getTarget().supportsFlatActionAndSempredDispatch()
				|| recog.sempredFuncs == null || recog.sempredFuncs.isEmpty()) {
			return;
		}
		TreeMap<Integer, FlatSempredCase> byIndex = new TreeMap<Integer, FlatSempredCase>();
		TreeMap<Integer, FlatSempredHelper> helpersByIndex = new TreeMap<Integer, FlatSempredHelper>();
		ActionRefs refs = new ActionRefs();
		for (RuleSempredFunction rsf : recog.sempredFuncs.values()) {
			for (Map.Entry<Integer, Action> entry : rsf.actions.entrySet()) {
				Integer idx = entry.getKey();
				if (idx == null || byIndex.containsKey(idx)) {
					return;
				}
				Action act = entry.getValue();
				refs.reset();
				if (!isLexer && act != null) {
					analyzeActionChunks(act.chunks, refs);
				}
				boolean needsTypedCtx = refs.referencesLocalCtx;
				if (needsTypedCtx && refs.referencesPredIndex) {
					return;
				}
				String helperCtxType = needsTypedCtx ? rsf.ctxType : "RuleContext";
				byIndex.put(idx, new FlatSempredCase(delegate, idx, helperCtxType, needsTypedCtx, needsTypedCtx, needsTypedCtx ? null : act));
				if (needsTypedCtx) {
					helpersByIndex.put(idx, new FlatSempredHelper(delegate, idx, helperCtxType, act));
				}
			}
		}
		if (!byIndex.isEmpty()) {
			recog.flatSempreds = new ArrayList<FlatSempredCase>(byIndex.values());
			if (!helpersByIndex.isEmpty()) {
				recog.flatSempredHelpers = new ArrayList<FlatSempredHelper>(helpersByIndex.values());
			}
		}
	}

	static final class ActionRefs {
		boolean referencesLocalCtx;
		boolean referencesPredIndex;

		void reset() {
			referencesLocalCtx = false;
			referencesPredIndex = false;
		}
	}

	/**
	 * Exhaustively classifies all 31 {@link ActionChunk} subclasses to
	 * determine whether a semantic predicate references {@code _localctx}
	 * (requiring a typed context helper) or {@code predIndex} (prohibiting
	 * outlining without a {@code predIndex} parameter).
	 */
	static void analyzeActionChunks(List<ActionChunk> chunks, ActionRefs refs) {
		if (chunks == null) {
			return;
		}
		for (ActionChunk chunk : chunks) {
			if (chunk == null) {
				continue;
			}
			if (chunk instanceof ActionText) {
				String text = ((ActionText) chunk).text;
				if (!refs.referencesLocalCtx && JavaIdentifierScanner.containsIdentifier(text, "_localctx")) {
					refs.referencesLocalCtx = true;
				}
				if (!refs.referencesPredIndex && JavaIdentifierScanner.containsIdentifier(text, "predIndex")) {
					refs.referencesPredIndex = true;
				}
			}
			else if (chunk instanceof ThisRulePropertyRef_parser
					|| chunk instanceof RulePropertyRef_parser
					|| chunk instanceof NonLocalAttrRef) {
				// Generates `this` or `getInvokingContext(...)`: never touches _localctx or predIndex.
			}
			else if (chunk instanceof SetNonLocalAttr) {
				// Must be checked BEFORE SetAttr (SetNonLocalAttr extends SetAttr).
				// LHS uses getInvokingContext(...); only RHS chunks may reference _localctx or predIndex.
				analyzeActionChunks(((SetNonLocalAttr) chunk).rhsChunks, refs);
			}
			else if (chunk instanceof SetAttr) {
				// LHS writes `<ctx(s)>.name = ...` (requires _localctx); RHS may also reference predIndex.
				refs.referencesLocalCtx = true;
				analyzeActionChunks(((SetAttr) chunk).rhsChunks, refs);
			}
			else if (chunk instanceof ArgRef
					|| chunk instanceof LocalRef
					|| chunk instanceof RetValueRef
					|| chunk instanceof TokenRef
					|| chunk instanceof LabelRef
					|| chunk instanceof TokenPropertyRef
					|| chunk instanceof RulePropertyRef) {
				// Covers QRetValueRef (extends RetValueRef), ListLabelRef (extends LabelRef),
				// all TokenPropertyRef_* subclasses, and all RulePropertyRef_* /
				// ThisRulePropertyRef_{ctx,start,stop,text} subclasses (extend RulePropertyRef).
				refs.referencesLocalCtx = true;
			}
			else if (chunk instanceof ActionTemplate) {
				refs.referencesLocalCtx = true;
				refs.referencesPredIndex = true;
			}
			else {
				// Conservative fallback for any unknown future ActionChunk subclass.
				refs.referencesLocalCtx = true;
				refs.referencesPredIndex = true;
			}
		}
	}

	public RuleFunction rule(Rule r) {
		RuleFunction rf = delegate.rule(r);
		for (CodeGeneratorExtension ext : extensions) rf = ext.rule(rf);
		return rf;
	}

	public List<SrcOp> rulePostamble(RuleFunction function, Rule r) {
		List<SrcOp> ops = delegate.rulePostamble(function, r);
		for (CodeGeneratorExtension ext : extensions) ops = ext.rulePostamble(ops);
		return ops;
	}

	public Grammar getGrammar() { return delegate.getGrammar(); }

	public CodeGenerator getGenerator() { return delegate.getGenerator(); }

	public CodeBlockForAlt alternative(Alternative alt, boolean outerMost) {
		CodeBlockForAlt blk = delegate.alternative(alt, outerMost);
		if ( outerMost ) {
			currentOuterMostAlternativeBlock = (CodeBlockForOuterMostAlt)blk;
		}
		for (CodeGeneratorExtension ext : extensions) blk = ext.alternative(blk, outerMost);
		return blk;
	}

	public CodeBlockForAlt finishAlternative(CodeBlockForAlt blk, List<SrcOp> ops,
											 boolean outerMost)
	{
		blk = delegate.finishAlternative(blk, ops);
		for (CodeGeneratorExtension ext : extensions) blk = ext.finishAlternative(blk, outerMost);
		return blk;
	}

	public List<SrcOp> ruleRef(GrammarAST ID, GrammarAST label, GrammarAST args) {
		List<SrcOp> ops = delegate.ruleRef(ID, label, args);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.ruleRef(ops);
		}
		return ops;
	}

	public List<SrcOp> tokenRef(GrammarAST ID, GrammarAST label, GrammarAST args)
	{
		List<SrcOp> ops = delegate.tokenRef(ID, label, args);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.tokenRef(ops);
		}
		return ops;
	}

	public List<SrcOp> stringRef(GrammarAST ID, GrammarAST label) {
		List<SrcOp> ops = delegate.stringRef(ID, label);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.stringRef(ops);
		}
		return ops;
	}

	/** (A|B|C) possibly with ebnfRoot and label */
	public List<SrcOp> set(GrammarAST setAST, GrammarAST labelAST, boolean invert) {
		List<SrcOp> ops = delegate.set(setAST, labelAST, invert);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.set(ops);
		}
		return ops;
	}

	public CodeBlockForAlt epsilon(Alternative alt, boolean outerMost) {
		CodeBlockForAlt blk = delegate.epsilon(alt, outerMost);
		for (CodeGeneratorExtension ext : extensions) blk = ext.epsilon(blk);
		return blk;
	}

	public List<SrcOp> wildcard(GrammarAST ast, GrammarAST labelAST) {
		List<SrcOp> ops = delegate.wildcard(ast, labelAST);
		for (CodeGeneratorExtension ext : extensions) {
			ops = ext.wildcard(ops);
		}
		return ops;
	}

	public List<SrcOp> action(ActionAST ast) {
		List<SrcOp> ops = delegate.action(ast);
		for (CodeGeneratorExtension ext : extensions) ops = ext.action(ops);
		return ops;
	}

	public List<SrcOp> sempred(ActionAST ast) {
		List<SrcOp> ops = delegate.sempred(ast);
		for (CodeGeneratorExtension ext : extensions) ops = ext.sempred(ops);
		return ops;
	}

	public Choice getChoiceBlock(BlockAST blkAST, List<CodeBlockForAlt> alts, GrammarAST label) {
		Choice c = delegate.getChoiceBlock(blkAST, alts, label);
		for (CodeGeneratorExtension ext : extensions) c = ext.getChoiceBlock(c);
		return c;
	}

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

	public boolean needsImplicitLabel(GrammarAST ID, LabeledOp op) {
		boolean needs = delegate.needsImplicitLabel(ID, op);
		for (CodeGeneratorExtension ext : extensions) needs |= ext.needsImplicitLabel(ID, op);
		return needs;
	}

	public OutputModelObject getRoot() { return root; }

	public void setRoot(OutputModelObject root) { this.root = root; }

	public RuleFunction getCurrentRuleFunction() {
		if ( !currentRule.isEmpty() )	return currentRule.peek();
		return null;
	}

	public void pushCurrentRule(RuleFunction r) { currentRule.push(r); }

	public RuleFunction popCurrentRule() {
		if ( !currentRule.isEmpty() ) return currentRule.pop();
		return null;
	}

	public Alternative getCurrentOuterMostAlt() { return currentOuterMostAlt; }

	public void setCurrentOuterMostAlt(Alternative currentOuterMostAlt) { this.currentOuterMostAlt = currentOuterMostAlt; }

	public void setCurrentBlock(CodeBlock blk) {
		currentBlock = blk;
	}

	public CodeBlock getCurrentBlock() {
		return currentBlock;
	}

	public void setCurrentOuterMostAlternativeBlock(CodeBlockForOuterMostAlt currentOuterMostAlternativeBlock) {
		this.currentOuterMostAlternativeBlock = currentOuterMostAlternativeBlock;
	}

	public CodeBlockForOuterMostAlt getCurrentOuterMostAlternativeBlock() {
		return currentOuterMostAlternativeBlock;
	}

	public int getCodeBlockLevel() { return codeBlockLevel; }
}
