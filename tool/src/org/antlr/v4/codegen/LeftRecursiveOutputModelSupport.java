/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Left-recursive rule output-model assembly helper extracted from
 * {@link OutputModelController} ({@code NG0}) to keep
 * {@link OutputModelController} well below 1,000 LOC.
 */
final class LeftRecursiveOutputModelSupport {

	private LeftRecursiveOutputModelSupport() {
	}

	static void buildLeftRecursiveRuleFunction(
		OutputModelController controller,
		LeftRecursiveRule r,
		LeftRecursiveRuleFunction function)
	{
		controller.buildNormalRuleFunction(r, function);

		StructDecl ruleCtx = function.getEffectiveRuleContext(controller);
		Map<String, AltLabelStructDecl> altLabelCtxs = function.getEffectiveAltLabelContexts(controller);

		OutputModelFactory delegate = controller.delegate;
		Target target = delegate.getTarget();
		boolean directJavaMode = controller.directJavaMode;
		STGroup codegenTemplates = directJavaMode ? null : target.getTemplates();
		String ctxPrefix = directJavaMode ? SplitParserCodeGenSupport.getContextPrefix(delegate) : "";

		CodeBlockForOuterMostAlt outerAlt = (CodeBlockForOuterMostAlt) function.code.get(0);
		List<CodeBlockForAlt> primaryAltsCode = new ArrayList<CodeBlockForAlt>();
		SrcOp primaryStuff = outerAlt.ops.get(0);
		if (primaryStuff instanceof Choice) {
			primaryAltsCode.addAll(((Choice) primaryStuff).alts);
		}
		else {
			primaryAltsCode.add((CodeBlockForAlt) primaryStuff);
		}

		StarBlock opAltStarBlock = (StarBlock) outerAlt.ops.get(1);
		CodeBlockForAlt altForOpAltBlock = opAltStarBlock.alts.get(0);
		List<CodeBlockForAlt> opAltsCode = new ArrayList<CodeBlockForAlt>();
		SrcOp opStuff = altForOpAltBlock.ops.get(0);
		if (opStuff instanceof AltBlock) {
			opAltsCode.addAll(((AltBlock) opStuff).alts);
		}
		else {
			opAltsCode.add((CodeBlockForAlt) opStuff);
		}

		for (int i = 0; i < primaryAltsCode.size(); i++) {
			primaryAltsCode.get(i).flatRecPrimaryAltNum = r.recPrimaryAlts.get(i).altNum;
		}
		for (int i = 0; i < opAltsCode.size(); i++) {
			opAltsCode.get(i).flatRecOpAltNum = r.recOpAlts.getElement(i).altNum;
		}

		boolean deferLeftRec = canDeferLeftRec(
			controller, target, r, primaryStuff, primaryAltsCode, altLabelCtxs);
		if (deferLeftRec) {
			injectDeferredPrimaryAlts(
				controller, delegate, codegenTemplates, ctxPrefix,
				r, function, outerAlt, (AltBlock) primaryStuff, primaryAltsCode, ruleCtx, altLabelCtxs);
		}
		else {
			injectStandardPrimaryAlts(
				delegate, directJavaMode, codegenTemplates, ctxPrefix, r, primaryAltsCode, altLabelCtxs);
		}

		injectStopAndPrevCtxActions(
			controller, delegate, codegenTemplates, r, function, outerAlt, opAltStarBlock, ruleCtx);

		injectOpAlts(
			delegate, directJavaMode, codegenTemplates, ctxPrefix, r, function, opAltsCode, altLabelCtxs);
	}

	private static boolean canDeferLeftRec(
		OutputModelController controller,
		Target target,
		LeftRecursiveRule r,
		SrcOp primaryStuff,
		List<CodeBlockForAlt> primaryAltsCode,
		Map<String, AltLabelStructDecl> altLabelCtxs)
	{
		boolean deferLeftRec = target.supportsDeferredAltBlockContext()
			&& !controller.getGrammar().tool.force_atn
			&& !controller.optimizer.hasGrammarRawCtxPredicates()
			&& r.args == null && r.locals == null && r.retvals == null
			&& r.namedActions.get("init") == null
			&& (r.exceptions == null || r.exceptions.isEmpty()) && r.finallyAction == null
			&& r.name.equals(r.getBaseContext())
			&& primaryStuff.getClass() == AltBlock.class
			&& ((AltBlock) primaryStuff).label == null
			&& (((AltBlock) primaryStuff).preamble == null || ((AltBlock) primaryStuff).preamble.isEmpty())
			&& altLabelCtxs != null && !altLabelCtxs.isEmpty();
		if (!deferLeftRec) {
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

	private static void injectDeferredPrimaryAlts(
		OutputModelController controller,
		OutputModelFactory delegate,
		STGroup codegenTemplates,
		String ctxPrefix,
		LeftRecursiveRule r,
		LeftRecursiveRuleFunction function,
		CodeBlockForOuterMostAlt outerAlt,
		AltBlock primaryAltBlock,
		List<CodeBlockForAlt> primaryAltsCode,
		StructDecl ruleCtx,
		Map<String, AltLabelStructDecl> altLabelCtxs)
	{
		function.deferredLeftRec = true;
		outerAlt.deferredLeftRec = true;
		primaryAltBlock.deferredLeftRecRule = function;
		boolean useFusedRecAlt = controller.optimizer.canFuseDeferredSwap(ruleCtx);
		for (int i = 0; i < primaryAltsCode.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recPrimaryAlts.get(i);
			boolean hasLabel = altInfo.altLabel != null;
			String ctxName = hasLabel ? Utils.capitalize(altInfo.altLabel) + "Context" : function.ctxType;
			StructDecl targetCtx = hasLabel ? altLabelCtxs.get(altInfo.altLabel) : ruleCtx;
			Action altAction;
			if (controller.directJavaMode) {
				altAction = DirectJavaActionEmitter.buildRecRuleDeferredAltInit(
					delegate, targetCtx, ctxPrefix, ctxName, primaryAltBlock.stateNumber, hasLabel, useFusedRecAlt);
			}
			else {
				ST altActionST = codegenTemplates.getInstanceOf("recRuleDeferredAltInit");
				altActionST.add("ctxName", ctxName);
				altActionST.add("decState", primaryAltBlock.stateNumber);
				altActionST.add("hasLabel", hasLabel);
				if (altActionST.impl.formalArguments != null
						&& altActionST.impl.formalArguments.containsKey("useFusedRecAlt")) {
					altActionST.add("useFusedRecAlt", useFusedRecAlt);
				}
				altAction = new Action(delegate, targetCtx, altActionST);
			}
			primaryAltsCode.get(i).insertOp(0, altAction);
		}
	}

	private static void injectStandardPrimaryAlts(
		OutputModelFactory delegate,
		boolean directJavaMode,
		STGroup codegenTemplates,
		String ctxPrefix,
		LeftRecursiveRule r,
		List<CodeBlockForAlt> primaryAltsCode,
		Map<String, AltLabelStructDecl> altLabelCtxs)
	{
		for (int i = 0; i < primaryAltsCode.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recPrimaryAlts.get(i);
			if (altInfo.altLabel == null) {
				continue;
			}
			String capLabel = Utils.capitalize(altInfo.altLabel);
			StructDecl targetCtx = altLabelCtxs.get(altInfo.altLabel);
			Action altAction;
			if (directJavaMode) {
				altAction = DirectJavaActionEmitter.buildRecRuleReplaceContext(
					delegate, targetCtx, ctxPrefix, capLabel);
			}
			else {
				ST altActionST = codegenTemplates.getInstanceOf("recRuleReplaceContext");
				altActionST.add("ctxName", capLabel);
				altAction = new Action(delegate, targetCtx, altActionST);
			}
			primaryAltsCode.get(i).insertOp(0, altAction);
		}
	}

	private static void injectStopAndPrevCtxActions(
		OutputModelController controller,
		OutputModelFactory delegate,
		STGroup codegenTemplates,
		LeftRecursiveRule r,
		LeftRecursiveRuleFunction function,
		CodeBlockForOuterMostAlt outerAlt,
		StarBlock opAltStarBlock,
		StructDecl ruleCtx)
	{
		boolean fastRecStop = controller.optimizer.canUseFastRecStop(r);
		Action setStopTokenAction;
		if (controller.directJavaMode) {
			setStopTokenAction = DirectJavaActionEmitter.buildRecRuleSetStopToken(delegate, ruleCtx, fastRecStop);
		}
		else {
			ST setStopTokenAST = codegenTemplates.getInstanceOf("recRuleSetStopToken");
			if (fastRecStop && setStopTokenAST.impl.formalArguments != null
					&& setStopTokenAST.impl.formalArguments.containsKey("fastRecStop")) {
				setStopTokenAST.add("fastRecStop", true);
			}
			setStopTokenAction = new Action(delegate, ruleCtx, setStopTokenAST);
		}
		outerAlt.insertOp(1, setStopTokenAction);

		Action setPrevCtxAction;
		if (controller.directJavaMode) {
			boolean omitPrevCtx = controller.optimizer.canOmitPrevCtx(r, function);
			function.omitPrevCtx = omitPrevCtx;
			setPrevCtxAction = DirectJavaActionEmitter.buildRecRuleSetPrevCtx(delegate, ruleCtx, omitPrevCtx);
		}
		else {
			ST setPrevCtx = codegenTemplates.getInstanceOf("recRuleSetPrevCtx");
			boolean omitPrevCtx = controller.optimizer.canOmitPrevCtx(r, function)
				&& setPrevCtx.impl.formalArguments != null
				&& setPrevCtx.impl.formalArguments.containsKey("omitPrevCtx");
			function.omitPrevCtx = omitPrevCtx;
			if (omitPrevCtx) {
				setPrevCtx.add("omitPrevCtx", true);
			}
			setPrevCtxAction = new Action(delegate, ruleCtx, setPrevCtx);
		}
		opAltStarBlock.addIterationOp(setPrevCtxAction);
	}

	private static void injectOpAlts(
		OutputModelFactory delegate,
		boolean directJavaMode,
		STGroup codegenTemplates,
		String ctxPrefix,
		LeftRecursiveRule r,
		LeftRecursiveRuleFunction function,
		List<CodeBlockForAlt> opAltsCode,
		Map<String, AltLabelStructDecl> altLabelCtxs)
	{
		for (int i = 0; i < opAltsCode.size(); i++) {
			LeftRecursiveRuleAltInfo altInfo = r.recOpAlts.getElement(i);
			StructDecl targetCtx = altLabelCtxs.get(altInfo.altLabel);
			Action altAction;
			if (directJavaMode) {
				if (altInfo.altLabel != null) {
					altAction = DirectJavaActionEmitter.buildRecRuleLabeledAltStartAction(
						delegate, targetCtx, ctxPrefix, r.name, altInfo.altLabel,
						altInfo.leftRecursiveRuleRefLabel, altInfo.isListLabel);
				}
				else {
					altAction = DirectJavaActionEmitter.buildRecRuleAltStartAction(
						delegate, targetCtx, ctxPrefix, r.name,
						delegate.getTarget().getRuleFunctionContextStructName(function),
						altInfo.leftRecursiveRuleRefLabel, altInfo.isListLabel);
				}
			}
			else {
				ST altActionST;
				String templateName;
				if (altInfo.altLabel != null) {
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
				altActionST.add("label", altInfo.leftRecursiveRuleRefLabel);
				if (altActionST.impl.formalArguments.containsKey("isListLabel")) {
					altActionST.add("isListLabel", altInfo.isListLabel);
				}
				else if (altInfo.isListLabel) {
					delegate.getGenerator().tool.errMgr.toolError(ErrorType.CODE_TEMPLATE_ARG_ISSUE, templateName, "isListLabel");
				}
				altAction = new Action(delegate, targetCtx, altActionST);
			}
			opAltsCode.get(i).insertOp(0, altAction);
		}
	}
}
