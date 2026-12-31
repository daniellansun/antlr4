/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compile-time expander for parameterized grammar rules ({@code rule<P1, P2>})
 * and opt-in {@code @inline} standard grammar macros ({@code options { stdMacros = true; }},
 * {@code NG12}).
 *
 * <p>Executes inside {@link GrammarTransformPipeline#process()} strictly after
 * {@code integrateImportedGrammars} and before {@code reduceBlocksToSets},
 * {@code extractImplicitLexer}, and {@code LeftRecursiveRuleTransformer}.
 * Enforces incremental pre-clone DoS caps, invariant {@code @inline} bytecode
 * bounds ({@value #MAX_INLINE_CALLER_BYTECODE} B, never silently demoting),
 * {@code '$'}-free mangling via {@link ParamRuleMangler}, and 100% backward
 * compatibility with legacy {@code r<>}/{@code r<foo>}/{@code r<foo, p=1>}
 * element options.</p>
 *
 * @since 4.13.2.25
 */
final class ParameterizedRuleExpander {
	static final int MAX_EXPANSION_DEPTH = 16;
	static final int MAX_ARG_AST_NODES = 64;
	static final int MAX_SYNTHESIZED_RULES = 256;
	static final int MAX_SYNTHESIZED_AST_NODES = 16_384;
	static final int MAX_EXPANSION_WORK = 32_768;
	static final int MAX_INLINE_CALLER_BYTECODE = 4_500;

	static final class TemplateDef {
		final String name;
		final List<String> params;
		final RuleAST ruleAst;
		final BlockAST bodyBlock;
		final boolean inline;

		TemplateDef(String name, List<String> params, RuleAST ruleAst, BlockAST bodyBlock, boolean inline) {
			this.name = name;
			this.params = params;
			this.ruleAst = ruleAst;
			this.bodyBlock = bodyBlock;
			this.inline = inline;
		}
	}

	private static final class ExpansionAborted extends RuntimeException {
		private static final long serialVersionUID = 1L;
		static final ExpansionAborted INSTANCE = new ExpansionAborted();

		private ExpansionAborted() {
			super(null, null, false, false);
		}
	}

	private final Grammar g;
	private final GrammarAST rulesNode;
	private final boolean stdMacrosEnabled;
	private final Map<String, TemplateDef> templates = new LinkedHashMap<String, TemplateDef>();
	private final Set<RuleAST> templateRuleAsts = new LinkedHashSet<RuleAST>();
	private final Set<String> occupiedNames = new HashSet<String>();
	private final Map<String, String> memo = new HashMap<String, String>();
	private final Set<RuleAST> inlineModifiedRules = new LinkedHashSet<RuleAST>();
	private final Set<String> activeInlineStack = new HashSet<String>();
	private final ParamRuleMangler mangler;
	private final ParameterizedAstCloner cloner;

	private int synthesizedRuleCount;
	private int synthesizedAstNodes;
	private int expansionWork;

	private ParameterizedRuleExpander(Grammar g, GrammarAST rulesNode, boolean stdMacrosEnabled) {
		this.g = g;
		this.rulesNode = rulesNode;
		this.stdMacrosEnabled = stdMacrosEnabled;
		this.mangler = new ParamRuleMangler(occupiedNames);
		this.cloner = new ParameterizedAstCloner(this, g, mangler);
	}

	/**
	 * Expands parameterized parser rules and active stdlib macros in {@code g},
	 * returning immediately with zero allocations on standard grammars.
	 */
	static void expand(Grammar g) {
		if (g == null || g.ast == null || g.isLexer()) {
			return;
		}
		GrammarAST rulesNode = (GrammarAST) g.ast.getFirstChildWithType(ANTLRParser.RULES);
		if (rulesNode == null || rulesNode.getChildCount() == 0) {
			return;
		}
		if (!containsParameterizedConstruct(rulesNode)) {
			return;
		}
		boolean stdMacros = isStdMacrosEnabled(g);
		ParameterizedRuleExpander expander = new ParameterizedRuleExpander(g, rulesNode, stdMacros);
		expander.run();
	}

	private static boolean isStdMacrosEnabled(Grammar g) {
		if ("true".equals(g.getOptionString("stdMacros"))) {
			return true;
		}
		return g.tool != null && g.tool.grammarOptions != null
			&& "true".equals(g.tool.grammarOptions.get("stdMacros"));
	}

	private static boolean containsParameterizedConstruct(GrammarAST node) {
		int t = node.getType();
		if (t == ANTLRParser.RULE_PARAMS || t == ANTLRParser.TEMPLATE_ARGS) {
			return true;
		}
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c != null && containsParameterizedConstruct(c)) {
				return true;
			}
		}
		return false;
	}

	private void run() {
		try {
			collectDeclarations();
			if (stdMacrosEnabled) {
				ParameterizedStdMacros.register(g, occupiedNames, templates);
			}
			// Snapshot initial non-template rules before synthesized rules are appended.
			List<RuleAST> initialRules = new ArrayList<RuleAST>();
			for (int i = 0, n = rulesNode.getChildCount(); i < n; i++) {
				GrammarAST c = (GrammarAST) rulesNode.getChild(i);
				if (c instanceof RuleAST && !templateRuleAsts.contains(c)) {
					initialRules.add((RuleAST) c);
				}
			}
			for (RuleAST r : initialRules) {
				expandNodeChildren(r, r, 0);
			}
			removeTemplateDeclarations();
			checkInlineBytecodeBudgets();
			g.ast.freshenParentAndChildIndexesDeeply();
			GrammarTransformPipeline.setGrammarPtr(g, g.ast);
		}
		catch (ExpansionAborted ignored) {
			// Tool error already reported; remove unexpanded template declarations cleanly.
			removeTemplateDeclarations();
			g.ast.freshenParentAndChildIndexesDeeply();
		}
	}

	private void collectDeclarations() {
		for (int i = 0, n = rulesNode.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) rulesNode.getChild(i);
			if (!(c instanceof RuleAST) || c.getChildCount() < 2) {
				continue;
			}
			RuleAST ruleAst = (RuleAST) c;
			GrammarAST nameNode = (GrammarAST) ruleAst.getChild(0);
			String ruleName = nameNode.getText();
			occupiedNames.add(ruleName);
			seedExistingAltLabels(ruleAst);

			GrammarAST paramsNode = (GrammarAST) ruleAst.getFirstChildWithType(ANTLRParser.RULE_PARAMS);
			if (paramsNode == null) {
				continue;
			}
			if (nameNode.getType() != ANTLRParser.RULE_REF) {
				reportError("lexer rule '" + ruleName + "' cannot declare template parameters");
				continue;
			}
			List<String> params = new ArrayList<String>(paramsNode.getChildCount());
			Set<String> seen = new HashSet<String>();
			for (int p = 0, pn = paramsNode.getChildCount(); p < pn; p++) {
				String pName = paramsNode.getChild(p).getText();
				if (!seen.add(pName)) {
					reportError("duplicate template parameter '" + pName + "' in rule '" + ruleName + "'");
				}
				params.add(pName);
			}
			BlockAST body = (BlockAST) ruleAst.getFirstChildWithType(ANTLRParser.BLOCK);
			if (body == null) {
				continue;
			}
			boolean inline = isMarkedInline(ruleAst);
			if (inline) {
				validateInlineTemplate(ruleName, ruleAst, body);
			}
			templates.put(ruleName, new TemplateDef(ruleName, params, ruleAst, body, inline));
			templateRuleAsts.add(ruleAst);
		}
	}

	private void seedExistingAltLabels(RuleAST ruleAst) {
		BlockAST body = (BlockAST) ruleAst.getFirstChildWithType(ANTLRParser.BLOCK);
		if (body == null) {
			return;
		}
		for (int i = 0, n = body.getChildCount(); i < n; i++) {
			GrammarAST alt = (GrammarAST) body.getChild(i);
			if (alt instanceof AltAST && ((AltAST) alt).altLabel != null) {
				String lbl = ((AltAST) alt).altLabel.getText();
				if (lbl != null && !lbl.isEmpty()) {
					occupiedNames.add(lbl);
					occupiedNames.add(Utils.decapitalize(lbl));
					occupiedNames.add(Utils.capitalize(lbl));
				}
			}
		}
	}

	private static boolean isMarkedInline(RuleAST ruleAst) {
		if ("true".equals(ruleAst.getOptionString("inline"))) {
			return true;
		}
		for (int i = 0, n = ruleAst.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) ruleAst.getChild(i);
			if (c != null && c.getType() == ANTLRParser.AT && c.getChildCount() == 1
					&& "inline".equals(c.getChild(0).getText())) {
				return true;
			}
		}
		return false;
	}

	private void validateInlineTemplate(String ruleName, RuleAST ruleAst, BlockAST body) {
		for (int i = 0, n = ruleAst.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) ruleAst.getChild(i);
			int t = c.getType();
			if (t == ANTLRParser.ARG_ACTION || t == ANTLRParser.RETURNS || t == ANTLRParser.LOCALS
					|| t == ANTLRParser.THROWS || t == ANTLRParser.CATCH || t == ANTLRParser.FINALLY) {
				reportError("@inline parameterized rule '" + ruleName
					+ "' cannot declare args, returns, locals, throws, or exception handlers");
			}
			else if (t == ANTLRParser.AT && c.getChildCount() != 1) {
				reportError("@inline parameterized rule '" + ruleName + "' cannot declare rule actions");
			}
		}
		for (int i = 0, n = body.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) body.getChild(i);
			if (c instanceof AltAST && ((AltAST) c).altLabel != null) {
				reportError("@inline parameterized rule '" + ruleName + "' cannot declare #altLabel");
			}
		}
	}

	private void expandNodeChildren(GrammarAST parent, RuleAST enclosingRule, int depth) {
		if (parent == null) {
			return;
		}
		int i = 0;
		while (i < parent.getChildCount()) {
			GrammarAST child = (GrammarAST) parent.getChild(i);
			if (child == null) {
				i++;
				continue;
			}
			if (child.getType() == ANTLRParser.RULE_REF && hasChildOfType(child, ANTLRParser.TEMPLATE_ARGS)) {
				int delta = expandCallSite(parent, i, child, enclosingRule, depth);
				i += delta;
			}
			else {
				expandNodeChildren(child, enclosingRule, depth);
				i++;
			}
		}
	}

	/**
	 * Expands a {@code RULE_REF} call carrying {@code TEMPLATE_ARGS}, returning
	 * the child-index advance in {@code parent}.
	 */
	private int expandCallSite(GrammarAST parent, int childIdx, GrammarAST callNode, RuleAST enclosingRule, int depth) {
		GrammarAST tArgsNode = (GrammarAST) callNode.getFirstChildWithType(ANTLRParser.TEMPLATE_ARGS);
		if (tArgsNode == null) {
			return 1;
		}
		String calleeName = callNode.getText();
		TemplateDef def = templates.get(calleeName);
		if (def == null) {
			// 100% backward compatibility with legacy elementOptions r<foo> / r<foo, bar>.
			if (ParameterizedAstCloner.canRestoreAsElementOptions(tArgsNode)) {
				cloner.restoreAsElementOptions(callNode, tArgsNode);
				return 1;
			}
			String hint = ParameterizedStdMacros.STDLIB_MACRO_NAMES.contains(calleeName)
				? " (enable 'options { stdMacros = true; }' or -DstdMacros=true for built-in stdlib macros)"
				: "";
			reportError("rule '" + calleeName + "' does not declare template parameters" + hint);
			return 1;
		}
		if (depth >= MAX_EXPANSION_DEPTH) {
			abortError("parameterized rule expansion exceeded maximum depth " + MAX_EXPANSION_DEPTH
				+ " at '" + calleeName + "'");
		}

		// Expand any nested template calls inside argument expressions first.
		expandNodeChildren(tArgsNode, enclosingRule, depth + 1);

		List<GrammarAST> args = new ArrayList<GrammarAST>(tArgsNode.getChildCount());
		for (int k = 0, kn = tArgsNode.getChildCount(); k < kn; k++) {
			GrammarAST arg = (GrammarAST) tArgsNode.getChild(k);
			int argNodes = ParameterizedAstCloner.countAstNodes(arg, MAX_ARG_AST_NODES + 1);
			if (argNodes > MAX_ARG_AST_NODES) {
				abortError("template argument for '" + calleeName + "' exceeds maximum AST node cap " + MAX_ARG_AST_NODES);
			}
			args.add(arg);
		}
		if (args.size() != def.params.size()) {
			reportError("parameterized rule '" + calleeName + "' expects " + def.params.size()
				+ " argument(s) but got " + args.size());
			return 1;
		}

		Map<String, GrammarAST> bindings = new LinkedHashMap<String, GrammarAST>(args.size() * 2);
		for (int k = 0; k < args.size(); k++) {
			bindings.put(def.params.get(k), args.get(k));
		}

		if (def.inline) {
			return expandInlineCall(parent, childIdx, callNode, def, bindings, enclosingRule, depth);
		}
		expandMonomorphizedCall(callNode, tArgsNode, def, args, bindings, depth);
		return 1;
	}

	private int expandInlineCall(GrammarAST parent,
								 int childIdx,
								 GrammarAST callNode,
								 TemplateDef def,
								 Map<String, GrammarAST> bindings,
								 RuleAST enclosingRule,
								 int depth)
	{
		if (!activeInlineStack.add(def.name)) {
			abortError("@inline parameterized rule '" + def.name + "' cannot be recursive");
		}
		try {
			if (hasChildOfType(callNode, ANTLRParser.ARG_ACTION) || hasChildOfType(callNode, ANTLRParser.ELEMENT_OPTIONS)) {
				reportError("@inline macro call '" + def.name + "' cannot carry [args] or <elementOptions>");
			}
			BlockAST substituted = (BlockAST) cloner.cloneAndSubstitute(def.bodyBlock, bindings, null, null);
			expandNodeChildren(substituted, enclosingRule, depth + 1);
			inlineModifiedRules.add(enclosingRule);

			int altCount = substituted.getChildCount();
			boolean singleAlt = altCount == 1 && substituted.getChild(0) instanceof AltAST;
			AltAST onlyAlt = singleAlt ? (AltAST) substituted.getChild(0) : null;
			boolean altHasOptions = onlyAlt != null && hasAltElementOptions(onlyAlt);
			int singleElemCount = (onlyAlt != null && !altHasOptions) ? onlyAlt.getChildCount() : 2;
			int parentType = parent.getType();

			if (parentType == ANTLRParser.ASSIGN || parentType == ANTLRParser.PLUS_ASSIGN) {
				if (!singleAlt || altHasOptions || singleElemCount != 1
						|| !ParameterizedAstCloner.isLabelableSingleElement((GrammarAST) onlyAlt.getChild(0))) {
					abortError("cannot label multi-element @inline expansion of '" + def.name + "'");
				}
				parent.setChild(childIdx, onlyAlt.getChild(0));
				return 1;
			}
			if (parentType == ANTLRParser.NOT) {
				if (!singleAlt || altHasOptions || singleElemCount != 1
						|| !ParameterizedAstCloner.isValidNotOperand((GrammarAST) onlyAlt.getChild(0))) {
					abortError("cannot negate multi-element or rule-ref @inline expansion of '" + def.name + "'");
				}
				parent.setChild(childIdx, onlyAlt.getChild(0));
				return 1;
			}
			// Under quantifiers (?, *, +), always preserve ^(BLOCK ^(ALT ...)) wrapping to avoid * -> *? corruption.
			if (parentType == ANTLRParser.OPTIONAL || parentType == ANTLRParser.CLOSURE
					|| parentType == ANTLRParser.POSITIVE_CLOSURE) {
				parent.setChild(childIdx, substituted);
				return 1;
			}
			// Direct child of ALT: splice single-alt elements flatly unless alt carries ELEMENT_OPTIONS.
			if (parentType == ANTLRParser.ALT && singleAlt && !altHasOptions) {
				return spliceFlatAlt(parent, childIdx, onlyAlt);
			}
			parent.setChild(childIdx, substituted);
			return 1;
		}
		finally {
			activeInlineStack.remove(def.name);
		}
	}

	private int spliceFlatAlt(GrammarAST parent, int childIdx, AltAST alt) {
		int spliceCount = alt.getChildCount();
		boolean emptyOrEpsilon = spliceCount == 0
			|| (spliceCount == 1 && alt.getChild(0).getType() == ANTLRParser.EPSILON);
		if (emptyOrEpsilon) {
			if (hasOtherSemanticElements(parent, childIdx)) {
				parent.deleteChild(childIdx);
				return 0;
			}
			parent.setChild(childIdx, ParameterizedStdMacros.makeEpsilon(g));
			return 1;
		}
		parent.setChild(childIdx, alt.getChild(0));
		for (int k = 1; k < spliceCount; k++) {
			parent.insertChild(childIdx + k, alt.getChild(k));
		}
		return spliceCount;
	}

	private static boolean hasAltElementOptions(AltAST alt) {
		if (alt.getOptions() != null && !alt.getOptions().isEmpty()) {
			return true;
		}
		return hasChildOfType(alt, ANTLRParser.ELEMENT_OPTIONS);
	}

	private static boolean hasOtherSemanticElements(GrammarAST altParent, int excludedIdx) {
		for (int i = 0, n = altParent.getChildCount(); i < n; i++) {
			if (i == excludedIdx) {
				continue;
			}
			GrammarAST c = (GrammarAST) altParent.getChild(i);
			if (c != null && c.getType() != ANTLRParser.ELEMENT_OPTIONS) {
				return true;
			}
		}
		return false;
	}

	private void expandMonomorphizedCall(GrammarAST callNode,
										 GrammarAST tArgsNode,
										 TemplateDef def,
										 List<GrammarAST> args,
										 Map<String, GrammarAST> bindings,
										 int depth)
	{
		String sig = ParamRuleMangler.canonicalSignature(args);
		String memoKey = def.name + "\0" + sig;
		String mangled = memo.get(memoKey);
		if (mangled == null) {
			if (synthesizedRuleCount >= MAX_SYNTHESIZED_RULES) {
				abortError("parameterized rule expansion exceeded maximum synthesized rules cap " + MAX_SYNTHESIZED_RULES);
			}
			mangled = mangler.mangleRuleName(def.name, args, sig);
			synthesizedRuleCount++;
			// Memoize BEFORE recursing so recursive parameterized rules terminate.
			memo.put(memoKey, mangled);

			RuleAST synth = cloner.cloneRuleForInstantiation(def.ruleAst, mangled, bindings);
			rulesNode.addChild(synth);
			expandNodeChildren(synth, synth, depth + 1);
		}
		// Rewrite call site in-place to mangled rule name, stripping TEMPLATE_ARGS.
		CommonToken tok = callNode.token != null
			? new CommonToken(callNode.token)
			: new CommonToken(ANTLRParser.RULE_REF, mangled);
		tok.setType(ANTLRParser.RULE_REF);
		tok.setText(mangled);
		callNode.token = tok;
		int tIdx = indexOfChild(callNode, tArgsNode);
		if (tIdx >= 0) {
			callNode.deleteChild(tIdx);
		}
	}

	private void removeTemplateDeclarations() {
		if (templateRuleAsts.isEmpty()) {
			return;
		}
		for (int i = rulesNode.getChildCount() - 1; i >= 0; i--) {
			if (templateRuleAsts.contains(rulesNode.getChild(i))) {
				rulesNode.deleteChild(i);
			}
		}
	}

	private void checkInlineBytecodeBudgets() {
		for (RuleAST r : inlineModifiedRules) {
			if (templateRuleAsts.contains(r)) {
				continue;
			}
			ParameterizedAstCloner.clearTokenSpanDeep(r);
			int est = ParameterizedAstCloner.estimateRuleBytecode(r);
			if (est > MAX_INLINE_CALLER_BYTECODE) {
				String ruleName = r.getChildCount() > 0 ? r.getChild(0).getText() : "<rule>";
				reportError("rule '" + ruleName + "' expanded via @inline macro has estimated bytecode size "
					+ est + " B exceeding limit " + MAX_INLINE_CALLER_BYTECODE
					+ " B; switch the macro to a non-@inline parameterized rule");
			}
		}
	}

	void accountWorkAndNode() {
		if (++expansionWork > MAX_EXPANSION_WORK) {
			abortError("parameterized rule expansion exceeded maximum work cap " + MAX_EXPANSION_WORK);
		}
		if (++synthesizedAstNodes > MAX_SYNTHESIZED_AST_NODES) {
			abortError("parameterized rule expansion exceeded maximum AST node cap " + MAX_SYNTHESIZED_AST_NODES);
		}
	}

	static boolean hasChildOfType(GrammarAST parent, int tokenType) {
		for (int i = 0, n = parent.getChildCount(); i < n; i++) {
			if (parent.getChild(i).getType() == tokenType) {
				return true;
			}
		}
		return false;
	}

	static int indexOfChild(GrammarAST parent, GrammarAST target) {
		for (int i = 0, n = parent.getChildCount(); i < n; i++) {
			if (parent.getChild(i) == target) {
				return i;
			}
		}
		return -1;
	}

	void reportError(String msg) {
		if (g.tool != null && g.tool.errMgr != null) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, msg);
		}
	}

	void abortError(String msg) {
		reportError(msg);
		throw ExpansionAborted.INSTANCE;
	}
}
