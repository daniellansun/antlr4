/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.analysis;

import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.QuantifierAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.StarBlockAST;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Rewrites selected decisions into factored and unfactored rule variants before ATN construction.
 *
 * @author Sam Harwell
 */
public class LeftFactoringRuleTransformer {
	/**
	 * Marker used on rules created by left factoring.
	 */
	public static final String LEFTFACTOR = "leftfactor";
	/**
	 * Marker that suppresses a generated accessor on a factored rule.
	 */
	public static final String SUPPRESS_ACCESSOR = "suppressAccessor";

	private static final class LoggerHolder {
		/**
		 * Logger for left-factoring trace messages.
		 */
		static final Logger LOGGER = Logger.getLogger(LeftFactoringRuleTransformer.class.getName());
	}

	private static final String[] EMPTY_STRINGS = new String[0];

	/**
	 * Grammar root whose decisions are rewritten.
	 */
	public GrammarRootAST _ast;
	/**
	 * Rules defined by the grammar, keyed by name.
	 */
	public Map<String, Rule> _rules;
	/**
	 * Grammar being factored.
	 */
	public Grammar _g;
	/**
	 * Tool that receives diagnostics from this transform.
	 */
	public Tool _tool;

	private final GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
	private final Map<String, RuleVariants> variantCache = new HashMap<String, RuleVariants>();
	private final Set<String> inProgressVariants = new HashSet<String>();
	private String currentRuleName;
	private boolean sawCycleInVariant;

	/**
	 * Creates a left factoring rule transformer from {@code ast}, {@code rules}, {@code g}.
	 *
	 * @param ast grammar AST to convert or walk
	 * @param rules the rules
	 * @param g grammar being processed
	 */
	public LeftFactoringRuleTransformer(@NotNull GrammarRootAST ast, @NotNull Map<String, Rule> rules, @NotNull Grammar g) {
		this._ast = ast;
		this._rules = rules;
		this._g = g;
		this._tool = g.tool;
	}

	/**
	 * Rewrites left-factored rules.
	 */
	public void translateLeftFactoredRules() {
		// translate all rules marked for auto left factoring
		for (Rule r : _rules.values()) {
			if (Grammar.isTokenName(r.name)) {
				continue;
			}

			Object leftFactoredRules = r.namedActions.get(LEFTFACTOR);
			if (!(leftFactoredRules instanceof ActionAST)) {
				continue;
			}

			ActionAST leftFactorAction = (ActionAST)leftFactoredRules;
			String[] factoredRuleNames = parseFactoredRuleNames(leftFactorAction);
			if (factoredRuleNames.length == 0 || !validateFactoredRuleNames(leftFactorAction, factoredRuleNames)) {
				continue;
			}

			if (factoredRuleNames.length != 1) {
				throw new UnsupportedOperationException("Chained left factoring is not yet implemented.");
			}

			if (LoggerHolder.LOGGER.isLoggable(Level.FINE)) {
				LoggerHolder.LOGGER.log(Level.FINE, "Left factoring {0} out of alts in grammar rule {1}", new Object[] { Arrays.toString(factoredRuleNames), r.name });
			}
			translateBlocksInRule(r, factoredRuleNames[0]);
		}
	}

	private void translateBlocksInRule(Rule r, String factoredRule) {
		Set<GrammarAST> translatedBlocks = new HashSet<GrammarAST>();
		List<GrammarAST> blocks = r.ast.getNodesWithType(ANTLRParser.BLOCK);
		String prevRuleName = currentRuleName;
		currentRuleName = r.name;
		try {
			for (GrammarAST block : blocks) {
				if (isAncestorTranslated(block, translatedBlocks)) {
					// an enclosing decision was already factored
					continue;
				}
				if (translateLeftFactoredDecision(block, factoredRule, false, DecisionFactorMode.COMBINED_FACTOR, true)) {
					translatedBlocks.add(block);
				}
			}
		}
		finally {
			currentRuleName = prevRuleName;
		}
	}

	private String[] parseFactoredRuleNames(ActionAST action) {
		String text = action.getText();
		if (text == null) {
			return EMPTY_STRINGS;
		}
		if (text.length() >= 2 && text.charAt(0) == '{' && text.charAt(text.length() - 1) == '}') {
			text = text.substring(1, text.length() - 1);
		}
		text = text.trim();
		if (text.isEmpty()) {
			return EMPTY_STRINGS;
		}
		String[] rawParts = text.split(",");
		List<String> names = new ArrayList<String>(rawParts.length);
		for (String part : rawParts) {
			String trimmed = part.trim();
			if (!trimmed.isEmpty()) {
				names.add(trimmed);
			}
		}
		return names.isEmpty() ? EMPTY_STRINGS : names.toArray(new String[names.size()]);
	}

	private boolean validateFactoredRuleNames(ActionAST action, String[] factoredRuleNames) {
		boolean valid = true;
		for (String factoredRule : factoredRuleNames) {
			Rule def = lookupRule(factoredRule);
			if (def == null) {
				_tool.errMgr.grammarError(ErrorType.UNDEFINED_RULE_REF, _g.fileName, action.getToken(), factoredRule);
				valid = false;
			}
			else if (def.args != null && def.args.size() > 0) {
				throw new UnsupportedOperationException("Cannot left-factor rules with arguments yet.");
			}
		}
		return valid;
	}

	private Rule lookupRule(String ruleName) {
		Rule r = _rules.get(ruleName);
		return r != null ? r : _g.getRule(ruleName);
	}

	private static boolean isAncestorTranslated(GrammarAST block, Set<GrammarAST> translatedBlocks) {
		for (GrammarAST current = (GrammarAST)block.getParent(); current != null; current = (GrammarAST)current.getAncestor(ANTLRParser.BLOCK)) {
			if (translatedBlocks.contains(current)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Expands optional quantifiers in each alternative of {@code block}.
	 *
	 * @param block block being built or rewritten
	 * @param variant whether this rewrite is the factored variant rather than the original rule
	 * @return {@code true} when every alternative could be expanded
	 */
	protected boolean expandOptionalQuantifiersForBlock(GrammarAST block, boolean variant) {
		List<GrammarAST> children = new ArrayList<GrammarAST>();
		for (int i = 0; i < block.getChildCount(); i++) {
			GrammarAST child = (GrammarAST)block.getChild(i);
			if (child.getType() != ANTLRParser.ALT) {
				children.add(child);
				continue;
			}

			GrammarAST expandedAlt = expandOptionalQuantifiersForAlt(child);
			if (expandedAlt == null) {
				return false;
			}

			children.add(expandedAlt);
		}

		GrammarAST newChildren = adaptor.nil();
		newChildren.addChildren(children);
		block.replaceChildren(0, block.getChildCount() - 1, newChildren);
		block.freshenParentAndChildIndexesDeeply();
		syncRuleAltsIfTopLevel(block, variant);
		return true;
	}

	private void syncRuleAltsIfTopLevel(GrammarAST block, boolean variant) {
		if (!variant && block.getParent() instanceof RuleAST) {
			RuleAST ruleAST = (RuleAST)block.getParent();
			String ruleName = ruleAST.getChild(0).getText();
			Rule r = _rules.get(ruleName);
			if (r == null) {
				return;
			}
			List<GrammarAST> blockAlts = block.getAllChildrenWithType(ANTLRParser.ALT);
			r.numberOfAlts = blockAlts.size();
			r.alt = new Alternative[blockAlts.size() + 1];
			for (int i = 0; i < blockAlts.size(); i++) {
				r.alt[i + 1] = new Alternative(r, i + 1);
				r.alt[i + 1].ast = (AltAST)blockAlts.get(i);
			}
		}
	}

	/**
	 * Expands optional quantifiers for alt.
	 *
	 * @param alt alternative being built
	 * @return the resulting {@code GrammarAST}
	 */
	protected GrammarAST expandOptionalQuantifiersForAlt(GrammarAST alt) {
		if (alt.getChildCount() == 0) {
			return null;
		}

		if (alt.getChild(0).getType() == ANTLRParser.OPTIONAL) {
			GrammarAST root = adaptor.nil();

			GrammarAST alt2 = alt.dupTree();
			alt2.deleteChild(0);
			if (alt2.getChildCount() == 0) {
				adaptor.addChild(alt2, adaptor.create(ANTLRParser.EPSILON, "EPSILON"));
			}

			alt.setChild(0, alt.getChild(0).getChild(0));
			if (alt.getChild(0).getType() == ANTLRParser.BLOCK && alt.getChild(0).getChildCount() == 1 && alt.getChild(0).getChild(0).getType() == ANTLRParser.ALT) {
				GrammarAST list = adaptor.nil();
				for (Object tree : ((GrammarAST)alt.getChild(0).getChild(0)).getChildren()) {
					adaptor.addChild(list, tree);
				}

				adaptor.replaceChildren(alt, 0, 0, list);
			}

			adaptor.addChild(root, alt);
			adaptor.addChild(root, alt2);
			return root;
		}
		else if (alt.getChild(0).getType() == ANTLRParser.CLOSURE) {
			GrammarAST root = adaptor.nil();

			GrammarAST alt2 = alt.dupTree();
			alt2.deleteChild(0);
			if (alt2.getChildCount() == 0) {
				adaptor.addChild(alt2, adaptor.create(ANTLRParser.EPSILON, "EPSILON"));
			}

			PlusBlockAST plusBlockAST = new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, adaptor.createToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null);
			for (int i = 0; i < alt.getChild(0).getChildCount(); i++) {
				plusBlockAST.addChild(alt.getChild(0).getChild(i));
			}

			alt.setChild(0, plusBlockAST);

			adaptor.addChild(root, alt);
			adaptor.addChild(root, alt2);
			return root;
		}

		return alt;
	}

	/**
	 * Rewrites one decision into the alternatives selected by {@code mode}.
	 *
	 * @param block block being built or rewritten
	 * @param factoredRule name of the rule that holds the factored prefix
	 * @param variant whether this rewrite is the factored variant rather than the original rule
	 * @param mode which alternatives the factoring keeps
	 * @param includeFactoredElement whether the factored element itself is copied into the result
	 * @return {@code true} when the decision was factored
	 */
	protected boolean translateLeftFactoredDecision(GrammarAST block, String factoredRule, boolean variant, DecisionFactorMode mode, boolean includeFactoredElement) {
		if (mode == DecisionFactorMode.PARTIAL_UNFACTORED && includeFactoredElement) {
			throw new IllegalArgumentException("Cannot include the factored element in unfactored alternatives.");
		}
		else if (mode == DecisionFactorMode.COMBINED_FACTOR && !includeFactoredElement) {
			throw new IllegalArgumentException("Cannot return a combined answer without the factored element.");
		}

		if (!expandOptionalQuantifiersForBlock(block, variant)) {
			return false;
		}

		List<GrammarAST> alternatives = block.getAllChildrenWithType(ANTLRParser.ALT);
		GrammarAST[] factoredAlternatives = new GrammarAST[alternatives.size()];
		GrammarAST[] unfactoredAlternatives = new GrammarAST[alternatives.size()];
		IntervalSet factoredIntervals = new IntervalSet();
		IntervalSet unfactoredIntervals = new IntervalSet();
		partitionAlternatives(alternatives, factoredRule, variant, mode, includeFactoredElement,
			factoredAlternatives, unfactoredAlternatives, factoredIntervals, unfactoredIntervals);

		if (isEmptyDecisionPartition(factoredIntervals, unfactoredIntervals, mode)) {
			return false;
		}
		if (tryReplaceSingleModeDecision(block, alternatives, factoredAlternatives, unfactoredAlternatives,
				factoredIntervals, unfactoredIntervals, mode, includeFactoredElement)) {
			return true;
		}
		if (mode == DecisionFactorMode.FULL_FACTOR) {
			return false;
		}

		rebuildCombinedDecisionBlock(block, alternatives, factoredAlternatives, unfactoredAlternatives,
			factoredIntervals, unfactoredIntervals, mode, includeFactoredElement);
		syncRuleAltsIfTopLevel(block, variant);
		return true;
	}

	private void partitionAlternatives(
		List<GrammarAST> alternatives,
		String factoredRule,
		boolean variant,
		DecisionFactorMode mode,
		boolean includeFactoredElement,
		GrammarAST[] factoredAlternatives,
		GrammarAST[] unfactoredAlternatives,
		IntervalSet factoredIntervals,
		IntervalSet unfactoredIntervals)
	{
		DecisionFactorMode altFactorMode = (mode == DecisionFactorMode.COMBINED_FACTOR)
			? DecisionFactorMode.PARTIAL_FACTORED
			: mode;
		for (int i = 0; i < alternatives.size(); i++) {
			GrammarAST alternative = alternatives.get(i);
			if (mode.includeUnfactoredAlts()) {
				GrammarAST unfactoredAlt = translateLeftFactoredAlternative(
					alternative.dupTree(), factoredRule, variant, DecisionFactorMode.PARTIAL_UNFACTORED, false);
				unfactoredAlternatives[i] = unfactoredAlt;
				if (unfactoredAlt != null) {
					unfactoredIntervals.add(i);
				}
			}

			if (mode.includeFactoredAlts()) {
				GrammarAST factoredAlt = translateLeftFactoredAlternative(
					alternative.dupTree(), factoredRule, variant, altFactorMode, includeFactoredElement);
				factoredAlternatives[i] = factoredAlt;
				if (factoredAlt != null) {
					// Ordinal in the ALT list. getChildIndex() counts a leading
					// options or action child and then drops the first alt.
					factoredIntervals.add(i);
				}
				else if (mode == DecisionFactorMode.COMBINED_FACTOR) {
					// No-silent-drop invariant: if factoring could not hoist the
					// prefix out of this alternative, retain the original untouched.
					unfactoredAlternatives[i] = alternative.dupTree();
					unfactoredIntervals.add(i);
				}
			}
		}
	}

	private static boolean isEmptyDecisionPartition(
		IntervalSet factoredIntervals,
		IntervalSet unfactoredIntervals,
		DecisionFactorMode mode)
	{
		if (factoredIntervals.isNil() && (!mode.includeUnfactoredAlts() || mode == DecisionFactorMode.COMBINED_FACTOR)) {
			return true;
		}
		return unfactoredIntervals.isNil() && !mode.includeFactoredAlts();
	}

	private boolean tryReplaceSingleModeDecision(
		GrammarAST block,
		List<GrammarAST> alternatives,
		GrammarAST[] factoredAlternatives,
		GrammarAST[] unfactoredAlternatives,
		IntervalSet factoredIntervals,
		IntervalSet unfactoredIntervals,
		DecisionFactorMode mode,
		boolean includeFactoredElement)
	{
		if (unfactoredIntervals.isNil() && factoredIntervals.size() == alternatives.size()
				&& mode.includeFactoredAlts() && !includeFactoredElement) {
			replaceBlockAltsInPlace(block, alternatives, factoredAlternatives);
			return true;
		}
		if (factoredIntervals.isNil() && unfactoredIntervals.size() == alternatives.size()
				&& mode.includeUnfactoredAlts()) {
			replaceBlockAltsInPlace(block, alternatives, unfactoredAlternatives);
			return true;
		}
		return false;
	}

	private void replaceBlockAltsInPlace(GrammarAST block, List<GrammarAST> alternatives, GrammarAST[] replacements) {
		for (int i = 0; i < replacements.length; i++) {
			GrammarAST translatedAlt = ensureNonEmptyAlt(replacements[i]);
			adaptor.setChild(block, alternatives.get(i).getChildIndex(), translatedAlt);
		}
		block.freshenParentAndChildIndexesDeeply();
	}

	/**
	 * Rebuilds {@code block} from factored and unfactored alternatives, preserving
	 * leading non-ALT children (such as {@code OPTIONS} / {@code AT}) and safely
	 * combining factored suffixes only when {@code includeFactoredElement} is true
	 * and neither alternative carries an outer {@code #altLabel}.
	 *
	 * @param block block being built or rewritten
	 * @param alternatives original alternatives of the decision
	 * @param factoredAlternatives rewritten alternatives that include the factored prefix
	 * @param unfactoredAlternatives rewritten alternatives that exclude the factored prefix
	 * @param factoredIntervals source intervals of alternatives that were factored
	 * @param unfactoredIntervals source intervals of alternatives that were not factored
	 * @param mode which alternatives the factoring keeps
	 * @param includeFactoredElement whether the factored element itself is copied into the result
	 */
	private void rebuildCombinedDecisionBlock(
		GrammarAST block,
		List<GrammarAST> alternatives,
		GrammarAST[] factoredAlternatives,
		GrammarAST[] unfactoredAlternatives,
		IntervalSet factoredIntervals,
		IntervalSet unfactoredIntervals,
		DecisionFactorMode mode,
		boolean includeFactoredElement)
	{
		GrammarAST newChildren = adaptor.nil();
		copyNonAltChildren(block, newChildren);

		AltAST lastFactoredAlt = null;
		GrammarAST combinedBlock = null;
		for (int i = 0; i < alternatives.size(); i++) {
			if (mode.includeFactoredAlts() && factoredIntervals.contains(i)) {
				AltAST translatedAlt = (AltAST)ensureNonEmptyAlt(factoredAlternatives[i]);
				if (canCombineFactoredAlts(includeFactoredElement, lastFactoredAlt, translatedAlt)) {
					combinedBlock = appendCombinedFactoredAlt(lastFactoredAlt, combinedBlock, translatedAlt);
				}
				else {
					adaptor.addChild(newChildren, translatedAlt);
					lastFactoredAlt = translatedAlt;
					combinedBlock = null;
				}
			}

			if (mode.includeUnfactoredAlts() && unfactoredIntervals.contains(i)) {
				adaptor.addChild(newChildren, ensureNonEmptyAlt(unfactoredAlternatives[i]));
				lastFactoredAlt = null;
				combinedBlock = null;
			}
		}

		adaptor.replaceChildren(block, 0, block.getChildCount() - 1, newChildren);
		block.freshenParentAndChildIndexesDeeply();
	}

	private void copyNonAltChildren(GrammarAST block, GrammarAST targetNil) {
		for (int i = 0; i < block.getChildCount(); i++) {
			GrammarAST child = (GrammarAST)block.getChild(i);
			if (child.getType() != ANTLRParser.ALT) {
				adaptor.addChild(targetNil, child);
			}
		}
	}

	private static boolean canCombineFactoredAlts(boolean includeFactoredElement, AltAST previous, AltAST current) {
		return includeFactoredElement
			&& previous != null
			&& previous.altLabel == null
			&& current.altLabel == null;
	}

	private GrammarAST appendCombinedFactoredAlt(AltAST previous, GrammarAST combinedBlock, AltAST current) {
		if (LoggerHolder.LOGGER.isLoggable(Level.FINE)) {
			LoggerHolder.LOGGER.log(Level.FINE, previous.toStringTree());
			LoggerHolder.LOGGER.log(Level.FINE, current.toStringTree());
		}
		GrammarAST block = combinedBlock != null ? combinedBlock : wrapTailIntoCombinedBlock(previous);
		adaptor.addChild(block, extractTailAsAlt(current));
		if (LoggerHolder.LOGGER.isLoggable(Level.FINE)) {
			LoggerHolder.LOGGER.log(Level.FINE, previous.toStringTree());
		}
		return block;
	}

	private GrammarAST ensureNonEmptyAlt(GrammarAST alt) {
		if (alt.getChildCount() == 0) {
			adaptor.addChild(alt, adaptor.create(ANTLRParser.EPSILON, "EPSILON"));
		}
		return alt;
	}

	private GrammarAST wrapTailIntoCombinedBlock(GrammarAST previousFactoredAlt) {
		GrammarAST newBlock = new BlockAST(adaptor.createToken(ANTLRParser.BLOCK, "BLOCK"));
		adaptor.addChild(newBlock, extractTailAsAlt(previousFactoredAlt));
		adaptor.addChild(previousFactoredAlt, newBlock);
		return newBlock;
	}

	private GrammarAST extractTailAsAlt(GrammarAST factoredAlt) {
		GrammarAST tailAlt = new AltAST(adaptor.createToken(ANTLRParser.ALT, "ALT"));
		while (factoredAlt.getChildCount() > 1) {
			adaptor.addChild(tailAlt, factoredAlt.deleteChild(1));
		}
		return ensureNonEmptyAlt(tailAlt);
	}

	/**
	 * Rewrites left-factored alternative.
	 *
	 * @param alternative the alternative
	 * @param factoredRule name of the rule that holds the factored prefix
	 * @param variant whether this rewrite is the factored variant rather than the original rule
	 * @param mode which alternatives the factoring keeps
	 * @param includeFactoredElement whether the factored element itself is copied into the result
	 * @return the resulting {@code GrammarAST}
	 */
	protected GrammarAST translateLeftFactoredAlternative(GrammarAST alternative, String factoredRule, boolean variant, DecisionFactorMode mode, boolean includeFactoredElement) {
		if (mode == DecisionFactorMode.PARTIAL_UNFACTORED && includeFactoredElement) {
			throw new IllegalArgumentException("Cannot include the factored element in unfactored alternatives.");
		}
		else if (mode == DecisionFactorMode.COMBINED_FACTOR && !includeFactoredElement) {
			throw new IllegalArgumentException("Cannot return a combined answer without the factored element.");
		}

		assert alternative.getChildCount() > 0;

		if (alternative.getChild(0).getType() == ANTLRParser.EPSILON) {
			if (mode == DecisionFactorMode.PARTIAL_UNFACTORED) {
				return alternative;
			}

			return null;
		}

		GrammarAST translatedElement = translateLeftFactoredElement((GrammarAST)alternative.getChild(0), factoredRule, variant, mode, includeFactoredElement);
		if (translatedElement == null) {
			return null;
		}

		alternative.replaceChildren(0, 0, translatedElement);
		if (alternative.getChildCount() == 0) {
			adaptor.addChild(alternative, adaptor.create(ANTLRParser.EPSILON, "EPSILON"));
		}

		assert alternative.getChildCount() > 0;
		return alternative;
	}

	/**
	 * Rewrites left-factored element.
	 *
	 * @param element element the label names
	 * @param factoredRule name of the rule that holds the factored prefix
	 * @param variant whether this rewrite is the factored variant rather than the original rule
	 * @param mode which alternatives the factoring keeps
	 * @param includeFactoredElement whether the factored element itself is copied into the result
	 * @return the resulting {@code GrammarAST}
	 */
	protected GrammarAST translateLeftFactoredElement(GrammarAST element, String factoredRule, boolean variant, DecisionFactorMode mode, boolean includeFactoredElement) {
		if (mode == DecisionFactorMode.PARTIAL_UNFACTORED && includeFactoredElement) {
			throw new IllegalArgumentException("Cannot include the factored element in unfactored alternatives.");
		}

		if (mode == DecisionFactorMode.COMBINED_FACTOR) {
			throw new UnsupportedOperationException("Cannot return a combined answer.");
		}

		assert !mode.includeFactoredAlts() || !mode.includeUnfactoredAlts();

		switch (element.getType()) {
		case ANTLRParser.ASSIGN:
		case ANTLRParser.PLUS_ASSIGN:
			return translateLabeledElement(element, factoredRule, variant, mode, includeFactoredElement);

		case ANTLRParser.RULE_REF:
			return translateRuleRefElement(element, factoredRule, mode, includeFactoredElement);

		case ANTLRParser.BLOCK:
			return translateNestedBlockElement(element, factoredRule, variant, mode, includeFactoredElement);

		case ANTLRParser.POSITIVE_CLOSURE:
			return translatePositiveClosureElement(element, factoredRule, variant, mode, includeFactoredElement);

		default:
			// Terminals, sets, ranges, quantifiers, actions, predicates, element options,
			// or any other non-factorable element are preserved strictly as unfactored.
			return mode.includeUnfactoredAlts() ? element : null;
		}
	}

	private GrammarAST translateLabeledElement(
		GrammarAST element,
		String factoredRule,
		boolean variant,
		DecisionFactorMode mode,
		boolean includeFactoredElement)
	{
		if (mode.includeUnfactoredAlts()) {
			return element;
		}
		GrammarAST translatedChildElement = translateLeftFactoredElement(
			((GrammarAST)element.getChild(1)).dupTree(), factoredRule, variant, mode, includeFactoredElement);
		if (translatedChildElement != null) {
			RuleAST ruleAST = (RuleAST)element.getAncestor(ANTLRParser.RULE);
			String ruleName = ruleAST != null
				? ruleAST.getChild(0).getText()
				: (currentRuleName != null ? currentRuleName : "<unknown>");
			LoggerHolder.LOGGER.log(Level.WARNING, "Could not left factor ''{0}'' out of decision in rule ''{1}'': labeled rule references are not yet supported.",
				new Object[] { factoredRule, ruleName });
		}
		return null;
	}

	private GrammarAST translateRuleRefElement(
		GrammarAST element,
		String factoredRule,
		DecisionFactorMode mode,
		boolean includeFactoredElement)
	{
		Rule factoredRuleDef = lookupRule(factoredRule);
		if (factoredRuleDef != null && factoredRuleDef.args != null && factoredRuleDef.args.size() > 0) {
			throw new UnsupportedOperationException("Cannot left-factor rules with arguments yet.");
		}
		if (factoredRule.equals(element.getToken().getText())) {
			return translateDirectFactoredRef(element, mode, includeFactoredElement);
		}

		Rule targetRule = lookupRule(element.getToken().getText());
		if (targetRule == null) {
			return mode.includeUnfactoredAlts() ? element : null;
		}

		RuleVariants ruleVariants = createLeftFactoredRuleVariant(targetRule, factoredRule);
		if (ruleVariants == RuleVariants.NONE) {
			return mode.includeUnfactoredAlts() ? element : null;
		}
		if (ruleVariants == RuleVariants.FULLY_FACTORED && !mode.includeFactoredAlts()) {
			return null;
		}
		if (ruleVariants == RuleVariants.PARTIALLY_FACTORED && mode == DecisionFactorMode.FULL_FACTOR) {
			return null;
		}

		String marker = mode.includeFactoredAlts() ? ATNSimulator.RULE_LF_VARIANT_MARKER : ATNSimulator.RULE_NOLF_VARIANT_MARKER;
		element.setText(element.getText() + marker + factoredRule);

		GrammarAST root = adaptor.nil();
		if (includeFactoredElement) {
			assert mode.includeFactoredAlts();
			adaptor.addChild(root, createFactoredRuleRef(factoredRule, factoredRuleDef));
		}
		adaptor.addChild(root, element);
		return root;
	}

	private GrammarAST translateDirectFactoredRef(
		GrammarAST element,
		DecisionFactorMode mode,
		boolean includeFactoredElement)
	{
		if (!mode.includeFactoredAlts()) {
			return null;
		}
		return includeFactoredElement ? element : createEmptyNil();
	}

	private RuleRefAST createFactoredRuleRef(String factoredRule, Rule factoredRuleDef) {
		RuleRefAST factoredRuleRef = new RuleRefAST(adaptor.createToken(ANTLRParser.RULE_REF, factoredRule));
		factoredRuleRef.setOption(SUPPRESS_ACCESSOR, adaptor.create(ANTLRParser.ID, "true"));
		if (factoredRuleDef instanceof LeftRecursiveRule) {
			factoredRuleRef.setOption(LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME, adaptor.create(ANTLRParser.INT, "0"));
		}
		return factoredRuleRef;
	}

	/**
	 * Creates an empty nil list whose internal {@code children} list is initialized
	 * so {@code CommonTree.replaceChildren} deletes the replaced slot cleanly.
	 *
	 * @return the resulting {@code GrammarAST}
	 */
	private GrammarAST createEmptyNil() {
		GrammarAST root = adaptor.nil();
		root.addChild(adaptor.create(Token.EPSILON, "EPSILON"));
		root.deleteChild(0);
		return root;
	}

	private static boolean hasNonAltChild(GrammarAST block) {
		for (int i = 0; i < block.getChildCount(); i++) {
			if (block.getChild(i).getType() != ANTLRParser.ALT) {
				return true;
			}
		}
		return false;
	}

	private GrammarAST translateNestedBlockElement(
		GrammarAST element,
		String factoredRule,
		boolean variant,
		DecisionFactorMode mode,
		boolean includeFactoredElement)
	{
		if (!variant && hasNonAltChild(element)) {
			// Cannot hoist a factored prefix past block OPTIONS/AT in a top-level
			// decision, so both passes must treat this block atomically to preserve
			// L(factored) U L(unfactored) == L(original) at every nesting depth.
			return mode.includeUnfactoredAlts() ? element : null;
		}

		GrammarAST cloned = element.dupTree();
		if (!translateLeftFactoredDecision(cloned, factoredRule, variant, mode, includeFactoredElement)) {
			return null;
		}

		GrammarAST unwrapped = unwrapSingleAltBlock(cloned);
		if (unwrapped != null) {
			return unwrapped;
		}
		return includeFactoredElement ? null : cloned;
	}

	private GrammarAST unwrapSingleAltBlock(GrammarAST block) {
		if (block.getChildCount() != 1 || block.getChild(0).getType() != ANTLRParser.ALT) {
			return null;
		}
		GrammarAST soleAlt = (GrammarAST)block.getChild(0);
		if (soleAlt.getChildCount() > 0 && soleAlt.getChild(0).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			return null;
		}
		if (soleAlt.getChildCount() == 1 && soleAlt.getChild(0).getType() == ANTLRParser.EPSILON) {
			return createEmptyNil();
		}
		GrammarAST root = adaptor.nil();
		for (int i = 0; i < soleAlt.getChildCount(); i++) {
			adaptor.addChild(root, soleAlt.getChild(i));
		}
		return root;
	}

	private GrammarAST translatePositiveClosureElement(
		GrammarAST element,
		String factoredRule,
		boolean variant,
		DecisionFactorMode mode,
		boolean includeFactoredElement)
	{
		/* a+
		 *
		 * =>
		 *
		 * factoredElement a_factored a*
		 */
		GrammarAST originalChildElement = (GrammarAST)element.getChild(0);
		GrammarAST translatedElement = translateLeftFactoredElement(
			originalChildElement.dupTree(), factoredRule, variant, mode, includeFactoredElement);
		if (translatedElement == null) {
			return null;
		}

		org.antlr.runtime.Token nongreedy = (element instanceof QuantifierAST && !((QuantifierAST)element).isGreedy())
			? adaptor.createToken(ANTLRParser.QUESTION, "?")
			: null;
		GrammarAST closure = new StarBlockAST(ANTLRParser.CLOSURE, adaptor.createToken(ANTLRParser.CLOSURE, "CLOSURE"), nongreedy);
		adaptor.addChild(closure, originalChildElement);

		GrammarAST root = adaptor.nil();
		if (mode.includeFactoredAlts() && includeFactoredElement && translatedElement.isNil() && translatedElement.getChildCount() > 0) {
			Object factoredElement = adaptor.deleteChild(translatedElement, 0);
			adaptor.addChild(root, factoredElement);
		}
		adaptor.addChild(root, translatedElement);
		adaptor.addChild(root, closure);
		return root;
	}

	/**
	 * Creates left-factored rule variant.
	 *
	 * @param rule rule being transformed or checked
	 * @param factoredElement text of the element that was factored out
	 * @return the resulting {@code RuleVariants}
	 */
	protected RuleVariants createLeftFactoredRuleVariant(Rule rule, String factoredElement) {
		String cacheKey = rule.name + '\0' + factoredElement;
		RuleVariants cached = variantCache.get(cacheKey);
		if (cached != null) {
			return cached;
		}
		if (!inProgressVariants.add(cacheKey)) {
			// Break left-edge cycles so LeftRecursionDetector can report error(119) cleanly.
			sawCycleInVariant = true;
			return RuleVariants.NONE;
		}
		boolean prevSawCycle = sawCycleInVariant;
		sawCycleInVariant = false;
		try {
			RuleVariants result = computeAndRegisterRuleVariants(rule, factoredElement);
			if (!sawCycleInVariant) {
				variantCache.put(cacheKey, result);
			}
			return result;
		}
		finally {
			inProgressVariants.remove(cacheKey);
			sawCycleInVariant = sawCycleInVariant || prevSawCycle;
		}
	}

	private RuleVariants computeAndRegisterRuleVariants(Rule rule, String factoredElement) {
		RuleAST ast = (RuleAST)rule.ast.dupTree();
		BlockAST block = (BlockAST)ast.getFirstChildWithType(ANTLRParser.BLOCK);

		RuleAST unfactoredAst = null;
		BlockAST unfactoredBlock = null;

		if (!translateLeftFactoredDecision(block, factoredElement, true, DecisionFactorMode.FULL_FACTOR, false)) {
			ast = (RuleAST)rule.ast.dupTree();
			block = (BlockAST)ast.getFirstChildWithType(ANTLRParser.BLOCK);
			if (!translateLeftFactoredDecision(block, factoredElement, true, DecisionFactorMode.PARTIAL_FACTORED, false)) {
				// no left factored alts
				return RuleVariants.NONE;
			}

			unfactoredAst = (RuleAST)rule.ast.dupTree();
			unfactoredBlock = (BlockAST)unfactoredAst.getFirstChildWithType(ANTLRParser.BLOCK);
			if (!translateLeftFactoredDecision(unfactoredBlock, factoredElement, true, DecisionFactorMode.PARTIAL_UNFACTORED, false)) {
				throw new IllegalStateException("expected unfactored alts for partial factorization");
			}
		}

		registerRuleVariant(rule, ast, block, ATNSimulator.RULE_LF_VARIANT_MARKER, factoredElement);
		if (unfactoredAst != null) {
			registerRuleVariant(rule, unfactoredAst, unfactoredBlock, ATNSimulator.RULE_NOLF_VARIANT_MARKER, factoredElement);
			return RuleVariants.PARTIALLY_FACTORED;
		}
		return RuleVariants.FULLY_FACTORED;
	}

	private void registerRuleVariant(Rule rule, RuleAST variantAst, BlockAST variantBlock, String marker, String factoredElement) {
		String variantName = variantAst.getChild(0).getText() + marker + factoredElement;
		if (_g.getRule(variantName) != null) {
			return;
		}
		((GrammarAST)variantAst.getChild(0)).token = adaptor.createToken(variantAst.getChild(0).getType(), variantName);
		GrammarAST ruleParent = (GrammarAST)rule.ast.getParent();
		ruleParent.insertChild(rule.ast.getChildIndex() + 1, variantAst);
		ruleParent.freshenParentAndChildIndexes(rule.ast.getChildIndex());

		List<GrammarAST> alts = variantBlock.getAllChildrenWithType(ANTLRParser.ALT);
		Rule variant = new Rule(_g, variantName, variantAst, alts.size());
		_g.defineRule(variant);
		for (int i = 0; i < alts.size(); i++) {
			variant.alt[i + 1].ast = (AltAST)alts.get(i);
		}
	}

	/**
	 * How much of a decision is left in the factored result versus the unfactored result.
	 */
	protected enum DecisionFactorMode {

		/**
		 * Alternatives are factored where possible; results are combined, and
		 * both factored and unfactored alternatives are included in the result.
		 */
		COMBINED_FACTOR(true, true),
		/**
		 * Factors all alternatives of the decision. The factoring fails if the
		 * decision contains one or more alternatives which cannot be factored.
		 */
		FULL_FACTOR(true, false),
		/**
		 * Attempts to factor all alternatives of the decision. Alternatives
		 * which could not be factored are not included in the result.
		 */
		PARTIAL_FACTORED(true, false),
		/**
		 * Attempts to factor all alternatives of the decision, and returns the
		 * remaining unfactored alternatives. Alternatives which could be
		 * factored are not included in the result.
		 */
		PARTIAL_UNFACTORED(false, true),
		;

		private final boolean includeFactoredAlts;
		private final boolean includeUnfactoredAlts;

		private DecisionFactorMode(boolean includeFactoredAlts, boolean includeUnfactoredAlts) {
			this.includeFactoredAlts = includeFactoredAlts;
			this.includeUnfactoredAlts = includeUnfactoredAlts;
		}

		/**
		 * Returns {@code includeFactoredAlts}.
		 *
		 * @return {@code includeFactoredAlts}
		 */
		public boolean includeFactoredAlts() {
			return includeFactoredAlts;
		}

		/**
		 * Returns {@code includeUnfactoredAlts}.
		 *
		 * @return {@code includeUnfactoredAlts}
		 */
		public boolean includeUnfactoredAlts() {
			return includeUnfactoredAlts;
		}
	}

	/**
	 * How completely a rule was split into left-factored variants.
	 */
	protected enum RuleVariants {
		/**
		 * The rule was not split.
		 */
		NONE,
		/**
		 * Some alternatives were split into a factored variant.
		 */
		PARTIALLY_FACTORED,
		/**
		 * Every alternative was split into a factored variant.
		 */
		FULLY_FACTORED,
	}
}
