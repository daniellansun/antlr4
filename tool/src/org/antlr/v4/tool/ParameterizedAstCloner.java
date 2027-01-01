/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Package-private AST cloning, parameter substitution, legacy element-option
 * restoration, and rule-bytecode estimation helper for
 * {@link ParameterizedRuleExpander}.
 *
 * @since 4.13.2.25
 */
final class ParameterizedAstCloner {
	private final ParameterizedRuleExpander owner;
	private final Grammar g;
	private final ParamRuleMangler mangler;

	ParameterizedAstCloner(ParameterizedRuleExpander owner, Grammar g, ParamRuleMangler mangler) {
		this.owner = owner;
		this.g = g;
		this.mangler = mangler;
	}

	RuleAST cloneRuleForInstantiation(RuleAST templateRule,
									  String mangledName,
									  Map<String, GrammarAST> bindings)
	{
		RuleAST copy = new RuleAST(new CommonToken(templateRule.token));
		copy.g = g;
		Map<String, String> altLabelMap = new HashMap<String, String>();
		for (int i = 0, n = templateRule.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) templateRule.getChild(i);
			if (c == null || c.getType() == ANTLRParser.RULE_PARAMS) {
				continue;
			}
			if (i == 0 && c.getType() == ANTLRParser.RULE_REF) {
				CommonToken nameTok = c.token != null
					? new CommonToken(c.token)
					: new CommonToken(ANTLRParser.RULE_REF, mangledName);
				nameTok.setType(ANTLRParser.RULE_REF);
				nameTok.setText(mangledName);
				GrammarAST nameAst = new GrammarAST(nameTok);
				nameAst.g = g;
				copy.addChild(nameAst);
			}
			else {
				copy.addChild(cloneAndSubstitute(c, bindings, mangledName, altLabelMap));
			}
		}
		copy.setTokenStartIndex(-1);
		copy.setTokenStopIndex(-1);
		clearTokenSpanDeep(copy);
		return copy;
	}

	GrammarAST cloneAndSubstitute(GrammarAST node,
								  Map<String, GrammarAST> bindings,
								  String mangledRuleForAltLabels,
								  Map<String, String> altLabelMap)
	{
		owner.accountWorkAndNode();
		int t = node.getType();

		// Guard raw target actions against referencing formal template parameter names ($P).
		if (t == ANTLRParser.ACTION || t == ANTLRParser.SEMPRED || t == ANTLRParser.ARG_ACTION) {
			checkNoParamRefInAction(node.getText(), bindings.keySet());
		}

		// Substitute formal parameter references, including references carrying [args] or <elementOptions>.
		if (t == ANTLRParser.RULE_REF || t == ANTLRParser.TOKEN_REF) {
			GrammarAST bound = bindings.get(node.getText());
			if (bound != null) {
				return substituteParameterRef(node, bound);
			}
		}

		// Preserve option blocks verbatim without treating key=value ASSIGN nodes as rule labels.
		if (t == ANTLRParser.ELEMENT_OPTIONS || t == ANTLRParser.OPTIONS) {
			return deepCloneAst(node);
		}

		// Validate ~P and x=P substitution targets before recursing.
		if (t == ANTLRParser.NOT && node.getChildCount() == 1) {
			GrammarAST inner = (GrammarAST) node.getChild(0);
			GrammarAST sub = cloneAndSubstitute(inner, bindings, mangledRuleForAltLabels, altLabelMap);
			if (!isValidNotOperand(sub)) {
				owner.abortError("invalid '~" + inner.getText()
					+ "': negated template parameter must resolve to a token or token set");
			}
			NotAST notCopy = new NotAST(ANTLRParser.NOT, new CommonToken(node.token));
			notCopy.g = g;
			notCopy.addChild(sub);
			return notCopy;
		}
		if ((t == ANTLRParser.ASSIGN || t == ANTLRParser.PLUS_ASSIGN) && node.getChildCount() == 2) {
			GrammarAST rhs = (GrammarAST) node.getChild(1);
			GrammarAST rhsSub = cloneAndSubstitute(rhs, bindings, mangledRuleForAltLabels, altLabelMap);
			if (!isLabelableSingleElement(rhsSub)) {
				owner.abortError("invalid label '" + node.getChild(0).getText() + "=" + rhs.getText()
					+ "': labeled template parameter must resolve to a single token, rule, or set");
			}
			GrammarAST assignCopy = cloneShallowNode(node);
			assignCopy.addChild(deepCloneAst((GrammarAST) node.getChild(0)));
			assignCopy.addChild(rhsSub);
			return assignCopy;
		}

		GrammarAST copy = cloneShallowNode(node);
		if (copy instanceof AltAST && ((AltAST) node).altLabel != null && mangledRuleForAltLabels != null) {
			mangleSharedAltLabel((AltAST) node, (AltAST) copy, mangledRuleForAltLabels, altLabelMap);
		}

		boolean underQuantifier = (t == ANTLRParser.OPTIONAL || t == ANTLRParser.CLOSURE
			|| t == ANTLRParser.POSITIVE_CLOSURE);
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null) {
				continue;
			}
			GrammarAST sub = cloneAndSubstitute(c, bindings, mangledRuleForAltLabels, altLabelMap);
			if (underQuantifier && sub.getType() != ANTLRParser.BLOCK) {
				// Wrap substituted argument under ?, *, + in ^(BLOCK ^(ALT sub)) so quantifiers remain valid.
				sub = ParameterizedStdMacros.makeBlock(g, ParameterizedStdMacros.makeAlt(g, sub));
			}
			copy.addChild(sub);
		}
		return copy;
	}

	private GrammarAST substituteParameterRef(GrammarAST node, GrammarAST bound) {
		int boundSize = countAstNodes(bound, ParameterizedRuleExpander.MAX_ARG_AST_NODES + 1);
		if (boundSize > ParameterizedRuleExpander.MAX_ARG_AST_NODES) {
			owner.abortError("substituted argument for '" + node.getText()
				+ "' exceeds node cap " + ParameterizedRuleExpander.MAX_ARG_AST_NODES);
		}
		GrammarAST sub = deepCloneAst(bound);
		if (node.getChildCount() == 0) {
			return sub;
		}
		GrammarAST argAction = null;
		GrammarAST elemOpts = null;
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST child = (GrammarAST) node.getChild(i);
			if (child == null) {
				continue;
			}
			int ct = child.getType();
			if (ct == ANTLRParser.TEMPLATE_ARGS) {
				owner.abortError("template parameter '" + node.getText()
					+ "' cannot itself be invoked with template arguments");
			}
			else if (ct == ANTLRParser.ARG_ACTION) {
				argAction = child;
			}
			else if (ct == ANTLRParser.ELEMENT_OPTIONS) {
				elemOpts = child;
			}
		}
		if (argAction != null) {
			if (sub.getType() != ANTLRParser.RULE_REF) {
				owner.abortError("template parameter '" + node.getText()
					+ "' with [args] must resolve to a parser rule reference");
			}
			if (ParameterizedRuleExpander.hasChildOfType(sub, ANTLRParser.ARG_ACTION)) {
				owner.abortError("template parameter '" + node.getText()
					+ "' cannot carry duplicate [args]");
			}
			// Canonical RULE_REF child order: ARG_ACTION precedes ELEMENT_OPTIONS.
			sub.insertChild(0, deepCloneAst(argAction));
		}
		if (elemOpts != null) {
			if (!(sub instanceof GrammarASTWithOptions)) {
				owner.abortError("template parameter '" + node.getText()
					+ "' with <elementOptions> must resolve to an option-bearing element");
			}
			GrammarAST clonedOpts = deepCloneAst(elemOpts);
			GrammarAST existingOpts = (GrammarAST) sub.getFirstChildWithType(ANTLRParser.ELEMENT_OPTIONS);
			if (existingOpts != null) {
				for (int i = 0, n = clonedOpts.getChildCount(); i < n; i++) {
					existingOpts.addChild(clonedOpts.getChild(i));
				}
				Grammar.setNodeOptions(sub, existingOpts);
			}
			else {
				sub.addChild(clonedOpts);
				Grammar.setNodeOptions(sub, clonedOpts);
			}
		}
		return sub;
	}

	private void mangleSharedAltLabel(AltAST origAlt,
									  AltAST copyAlt,
									  String mangledRuleName,
									  Map<String, String> altLabelMap)
	{
		GrammarAST origLbl = origAlt.altLabel;
		String origName = origLbl.getText();
		String mangledLbl = altLabelMap != null ? altLabelMap.get(origName) : null;
		if (mangledLbl == null) {
			mangledLbl = mangler.mangleAltLabel(mangledRuleName, origName);
			if (altLabelMap != null) {
				altLabelMap.put(origName, mangledLbl);
			}
		}
		CommonToken lblTok = new CommonToken(origLbl.token);
		lblTok.setText(mangledLbl);
		GrammarAST lblAst = new GrammarAST(lblTok);
		lblAst.g = g;
		copyAlt.altLabel = lblAst;
	}

	GrammarAST deepCloneAst(GrammarAST node) {
		owner.accountWorkAndNode();
		GrammarAST copy = cloneShallowNode(node);
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c != null) {
				copy.addChild(deepCloneAst(c));
			}
		}
		return copy;
	}

	GrammarAST cloneShallowNode(GrammarAST node) {
		GrammarAST copy = node.dupNode();
		if (node.token != null) {
			copy.token = new CommonToken(node.token);
		}
		copy.g = g;
		if (node instanceof AltAST && copy instanceof AltAST) {
			((AltAST) copy).altLabel = ((AltAST) node).altLabel;
		}
		if (node instanceof GrammarASTWithOptions && copy instanceof GrammarASTWithOptions) {
			Map<String, GrammarAST> opts = ((GrammarASTWithOptions) node).getOptions();
			if (opts != null && !opts.isEmpty()) {
				for (Map.Entry<String, GrammarAST> e : opts.entrySet()) {
					((GrammarASTWithOptions) copy).setOption(e.getKey(),
						e.getValue() != null ? e.getValue().dupNode() : null);
				}
			}
		}
		return copy;
	}

	void restoreAsElementOptions(GrammarAST callNode, GrammarAST tArgsNode) {
		CommonToken optsTok = tArgsNode.token != null
			? new CommonToken(tArgsNode.token)
			: ParameterizedStdMacros.syntheticToken(g, ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		optsTok.setType(ANTLRParser.ELEMENT_OPTIONS);
		optsTok.setText("ELEMENT_OPTIONS");
		GrammarAST elemOpts = new GrammarAST(optsTok);
		elemOpts.g = g;
		for (int i = 0, n = tArgsNode.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) tArgsNode.getChild(i);
			CommonToken idTok = c.token != null
				? new CommonToken(c.token)
				: ParameterizedStdMacros.syntheticToken(g, ANTLRParser.ID, c.getText());
			idTok.setType(ANTLRParser.ID);
			idTok.setText(c.getText());
			GrammarAST idAst = new GrammarAST(idTok);
			idAst.g = g;
			elemOpts.addChild(idAst);
		}
		// Remove TEMPLATE_ARGS at index 0 and place ELEMENT_OPTIONS AFTER ARG_ACTION
		// to match canonical ^(RULE_REF ARG_ACTION? ELEMENT_OPTIONS?) child ordering.
		int idx = ParameterizedRuleExpander.indexOfChild(callNode, tArgsNode);
		if (idx >= 0) {
			callNode.deleteChild(idx);
		}
		GrammarAST existingOpts = (GrammarAST) callNode.getFirstChildWithType(ANTLRParser.ELEMENT_OPTIONS);
		if (existingOpts != null) {
			for (int i = 0, n = elemOpts.getChildCount(); i < n; i++) {
				existingOpts.addChild(elemOpts.getChild(i));
			}
			Grammar.setNodeOptions(callNode, existingOpts);
		}
		else {
			callNode.addChild(elemOpts);
			Grammar.setNodeOptions(callNode, elemOpts);
		}
	}

	private void checkNoParamRefInAction(String actionText, Set<String> paramNames) {
		if (actionText == null || paramNames.isEmpty() || actionText.indexOf('$') < 0) {
			return;
		}
		int n = actionText.length();
		for (int i = 0; i < n; i++) {
			if (actionText.charAt(i) == '$' && i + 1 < n) {
				int start = i + 1;
				int end = start;
				while (end < n && Character.isJavaIdentifierPart(actionText.charAt(end))) {
					end++;
				}
				if (end > start) {
					String ident = actionText.substring(start, end);
					if (paramNames.contains(ident)) {
						owner.abortError("template parameter '$" + ident
							+ "' cannot be referenced inside raw target actions");
					}
				}
			}
		}
	}

	static void clearTokenSpanDeep(GrammarAST node) {
		if (node == null) {
			return;
		}
		node.setTokenStartIndex(-1);
		node.setTokenStopIndex(-1);
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			clearTokenSpanDeep((GrammarAST) node.getChild(i));
		}
	}

	static boolean canRestoreAsElementOptions(GrammarAST tArgsNode) {
		for (int i = 0, n = tArgsNode.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) tArgsNode.getChild(i);
			if (c == null || c.getChildCount() != 0) {
				return false;
			}
			int t = c.getType();
			if (t != ANTLRParser.RULE_REF && t != ANTLRParser.TOKEN_REF) {
				return false;
			}
		}
		return true;
	}

	static boolean isValidNotOperand(GrammarAST ast) {
		if (ast == null) {
			return false;
		}
		int t = ast.getType();
		if (t == ANTLRParser.TOKEN_REF || t == ANTLRParser.STRING_LITERAL || t == ANTLRParser.SET) {
			return true;
		}
		if (t == ANTLRParser.BLOCK) {
			for (int i = 0, n = ast.getChildCount(); i < n; i++) {
				GrammarAST alt = (GrammarAST) ast.getChild(i);
				if (!(alt instanceof AltAST) || alt.getChildCount() != 1) {
					return false;
				}
				int et = alt.getChild(0).getType();
				if (et != ANTLRParser.TOKEN_REF && et != ANTLRParser.STRING_LITERAL && et != ANTLRParser.SET) {
					return false;
				}
			}
			return ast.getChildCount() > 0;
		}
		return false;
	}

	static boolean isLabelableSingleElement(GrammarAST ast) {
		if (ast == null) {
			return false;
		}
		int t = ast.getType();
		return t == ANTLRParser.TOKEN_REF || t == ANTLRParser.STRING_LITERAL
			|| t == ANTLRParser.RULE_REF || t == ANTLRParser.SET || t == ANTLRParser.WILDCARD;
	}

	static int countAstNodes(GrammarAST node, int limit) {
		if (node == null) {
			return 0;
		}
		int count = 1;
		for (int i = 0, n = node.getChildCount(); i < n && count < limit; i++) {
			count += countAstNodes((GrammarAST) node.getChild(i), limit - count);
		}
		return count;
	}

	/**
	 * Calibrated pre-ATN rule bytecode estimator aligned with
	 * {@code RuleBytecodeEstimator} weights.
	 */
	static int estimateRuleBytecode(GrammarAST ruleAst) {
		return 54 + estimateSubtreeBytecode(ruleAst);
	}

	private static int estimateSubtreeBytecode(GrammarAST node) {
		if (node == null) {
			return 0;
		}
		int cost = 0;
		switch (node.getType()) {
			case ANTLRParser.TOKEN_REF:
			case ANTLRParser.STRING_LITERAL:
			case ANTLRParser.WILDCARD:
				cost += 12;
				break;
			case ANTLRParser.SET:
			case ANTLRParser.NOT:
				cost += 14;
				break;
			case ANTLRParser.RULE_REF:
				cost += 20;
				break;
			case ANTLRParser.BLOCK:
				if (node.getChildCount() >= 2) {
					cost += 18 + (node.getChildCount() * 6);
				}
				break;
			case ANTLRParser.OPTIONAL:
			case ANTLRParser.CLOSURE:
			case ANTLRParser.POSITIVE_CLOSURE:
				cost += 22;
				break;
			case ANTLRParser.ACTION:
			case ANTLRParser.SEMPRED:
				cost += 40;
				break;
			default:
				break;
		}
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			cost += estimateSubtreeBytecode((GrammarAST) node.getChild(i));
		}
		return cost;
	}
}
