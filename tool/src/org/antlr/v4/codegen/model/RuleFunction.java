/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTree;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.AttributeDecl;
import org.antlr.v4.codegen.model.decl.ContextRuleGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextRuleListGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextRuleListIndexedGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenListGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenListIndexedGetterDecl;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.antlr.v4.parse.ANTLRParser.BLOCK;
import static org.antlr.v4.parse.ANTLRParser.RULE_REF;
import static org.antlr.v4.parse.ANTLRParser.STRING_LITERAL;
import static org.antlr.v4.parse.ANTLRParser.TOKEN_REF;

/** Output model representing a generated parser rule method and its local declarations. */
public class RuleFunction extends OutputModelObject {
	/**
	 * Rule name, including any left-factoring variant marker.
	 */
	public String name;
	/**
	 * Rule modifiers copied from the grammar, such as {@code public}.
	 */
	public List<String> modifiers;
	/**
	 * Context type name. Not assigned by this constructor; callers or templates may set it.
	 */
	public String ctxType;
	/**
	 * Element label names declared on the rule.
	 */
	public Collection<String> ruleLabels;
	/**
	 * Token references collected from the rule.
	 */
	public Collection<String> tokenLabels;
	/**
	 * ATN start state of this rule.
	 */
	public ATNState startState;
	/**
	 * Index of the rule in the grammar.
	 */
	public int index;
	/**
	 * Grammar rule this function implements.
	 */
	public Rule rule;
	/**
	 * {@code true} for a {@code +} or {@code *} block, or one compact two-alternative shape. Compact layout may clear it.
	 */
	public boolean hasLookaheadBlock;
	/**
	 * Base rule name when {@link #name} is a left-factoring variant, otherwise {@code null}.
	 */
	public String variantOf;

	/**
	 * Classification of normal parser rule entry strategy computed once by
	 * {@code JavaOutputModelOptimizer}.
	 *
	 * @since 4.13.2.25
	 */
	public enum EntryKind {
		/**
		 * Default rule entry. No compact or deferred context allocation.
		 *
		 * @since 4.13.2.25
		 */
		STANDARD,
		/**
		 * Compact {@code _enter} entry.
		 *
		 * @since 4.13.2.25
		 */
		COMPACT_RULE_ENTRY,
		/**
		 * Entry that merges {@code enterRule} and {@code enterOuterAlt} into {@code _enter1}.
		 *
		 * @since 4.13.2.25
		 */
		COMPACT_SINGLE_ALT_ENTRY,
		/**
		 * Single-alternative labeled rule that builds its alt-label context at entry.
		 *
		 * @since 4.13.2.25
		 */
		DIRECT_ALT_LABEL,
		/**
		 * LL(1) multi-alternative labeled rule that defers context allocation into each arm.
		 *
		 * @since 4.13.2.25
		 */
		DEFERRED_LL1_BLOCK,
		/**
		 * LL(*) alt-block rule that defers context allocation.
		 *
		 * @since 4.13.2.25
		 */
		DEFERRED_ALT_BLOCK;

		/**
		 * Returns {@code true} if this entry strategy defers rule context
		 * allocation into alternative arms.
		 *
		 * @return {@code true} for deferred LL(1) or LL(*) alt-block rules
		 * @since 4.13.2.25
		 */
		public boolean isDeferred() {
			return this == DEFERRED_LL1_BLOCK || this == DEFERRED_ALT_BLOCK;
		}
	}

	/**
	 * Entry codegen strategy for normal parser rules, computed by
	 * {@code JavaOutputModelOptimizer}.
	 *
	 * @since 4.13.2.25
	 */
	public EntryKind entryKind = EntryKind.STANDARD;

	/**
	 * Tier 2a: non-null when a single-alternative labeled rule constructs its
	 * concrete alt-label context directly at rule entry.
	 */
	public String directAltLabel;

	/**
	 * Whether listener generation is enabled for this grammar (so streaming
	 * {@code _parseListeners} must preserve base-context {@code enterRule}
	 * dispatch semantics).
	 */
	public boolean directAltHasListener;

	/**
	 * Tier 2b: non-null when an LL(1) multi-alternative labeled rule defers
	 * context allocation into each arm to avoid double context allocation.
	 */
	public LL1AltBlock deferredLL1Block;

	/**
	 * Tier 2b: non-null when an LL(*) {@link AltBlock} multi-alternative
	 * labeled rule defers context allocation via {@code _syncPredictDeferred}.
	 */
	public AltBlock deferredAltBlock;

	/**
	 * Tier 2b: {@code true} when a left-recursive rule defers base-context
	 * allocation across its primary {@link AltBlock} decision.
	 */
	public boolean deferredLeftRec;

	/**
	 * {@code true} when this rule uses compact {@code _enter(...)} entry.
	 */
	public boolean compactRuleEntry;

	/**
	 * {@code true} when this rule merges {@code enterRule} and
	 * {@code enterOuterAlt(_localctx, 1)} into {@code _enter1(...)}.
	 */
	public boolean compactSingleAltEntry;

	/**
	 * Operations that make up the rule body.
	 */
	@ModelElement public List<SrcOp> code;
	/**
	 * Local declarations of the rule method.
	 */
	@ModelElement public OrderedHashSet<Decl> locals; // TODO: move into ctx?
	/**
	 * Rule arguments, also stored as context constructor attributes.
	 */
	@ModelElement public Collection<AttributeDecl> args = null;
	/**
	 * Context structure for this rule, or {@code null} for a variant that reuses the base context.
	 */
	@ModelElement public StructDecl ruleCtx;
	/**
	 * Alternative-label context structures, keyed by label.
	 */
	@ModelElement public Map<String,AltLabelStructDecl> altLabelCtxs;
	/**
	 * Named actions declared on the rule.
	 */
	@ModelElement public Map<String,Action> namedActions;
	/**
	 * Rule {@code finally} action, or {@code null}.
	 */
	@ModelElement public Action finallyAction;
	/**
	 * Rule {@code catch} clauses, or {@code null} when the rule declares none.
	 */
	@ModelElement public List<ExceptionClause> exceptions;
	/**
	 * Operations emitted after the rule body.
	 */
	@ModelElement public List<SrcOp> postamble;
	/**
	 * Deduplicated {@code private static boolean _inSet_*(int _la)} helpers
	 * extracted by {@code HugeRuleOutliner}, or {@code null} when unused.
	 *
	 * @since 4.13.2.25
	 */
	@ModelElement public List<InSetHelper> outlinedInSetHelpers;
	/**
	 * Outlined {@code private final void} switch-arm helpers extracted by
	 * {@code HugeRuleOutliner}, or {@code null} when unused.
	 *
	 * @since 4.13.2.25
	 */
	@ModelElement public List<OutlinedAltHelper> outlinedAltHelpers;
	/**
	 * Bounded strong-{@code SLL(2)} dispatch helpers extracted by
	 * {@code BoundedLL2Optimizer}, or {@code null} when unused.
	 *
	 * @since 4.13.2.25
	 */
	@ModelElement public List<DirectLL2Switch> directLl2Switches;

	/**
	 * Stores the rule name, index, modifiers, labels, and start state, and
	 * builds the context structure unless this rule is a context variant.
	 *
	 * @param factory output-model factory building this function
	 * @param r grammar rule
	 * @throws UnsupportedOperationException when a context variant declares
	 * arguments, return values, or locals
	 */
	public RuleFunction(OutputModelFactory factory, Rule r) {
		super(factory);
		this.name = r.name;
		this.rule = r;
		this.modifiers = Utils.nodesToStrings(r.modifiers);

		index = r.index;
		int lfIndex = name.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER);
		if (lfIndex >= 0) {
			variantOf = name.substring(0, lfIndex);
		}

		if (r.name.equals(r.getBaseContext())) {
			ruleCtx = new StructDecl(factory, r);
			addContextGetters(factory, r.g.contextASTs.get(r.name));

			if ( r.args!=null ) {
				Collection<Attribute> decls = r.args.attributes.values();
				if ( decls.size()>0 ) {
					args = new ArrayList<AttributeDecl>();
					ruleCtx.addDecls(decls);
					for (Attribute a : decls) {
						args.add(new AttributeDecl(factory, a));
					}
					ruleCtx.ctorAttrs = args;
				}
			}
			if ( r.retvals!=null ) {
				ruleCtx.addDecls(r.retvals.attributes.values());
			}
			if ( r.locals!=null ) {
				ruleCtx.addDecls(r.locals.attributes.values());
			}
		}
		else {
			if (r.args != null || r.retvals != null || r.locals != null) {
				throw new UnsupportedOperationException("customized fields are not yet supported for customized context objects");
			}
		}

		ruleLabels = r.getElementLabelNames();
		tokenLabels = r.getTokenRefs();

		startState = factory.getGrammar().atn.ruleToStartState[r.index];
	}

	/**
	 * Resolves the effective {@link EntryKind} for this rule function.
	 * Returns {@link #entryKind} when explicitly set to a non-default
	 * strategy, or derives it from the legacy {@code 4.13.2.24} public
	 * fields in canonical precedence order.
	 *
	 * @return resolved non-null {@link EntryKind}
	 * @since 4.13.2.25
	 */
	public EntryKind resolveEntryKind() {
		if (entryKind != null && entryKind != EntryKind.STANDARD) {
			return entryKind;
		}
		if (deferredLL1Block != null) {
			return EntryKind.DEFERRED_LL1_BLOCK;
		}
		if (deferredAltBlock != null) {
			return EntryKind.DEFERRED_ALT_BLOCK;
		}
		if (directAltLabel != null) {
			return EntryKind.DIRECT_ALT_LABEL;
		}
		if (compactSingleAltEntry) {
			return EntryKind.COMPACT_SINGLE_ALT_ENTRY;
		}
		if (compactRuleEntry) {
			return EntryKind.COMPACT_RULE_ENTRY;
		}
		return EntryKind.STANDARD;
	}

	/**
	 * Returns {@link #ruleCtx}, or the context of {@code rule.getBaseContext()}
	 * when {@link #ruleCtx} is null.
	 *
	 * @param controller controller used to resolve the base rule function
	 * @return context structure that should receive declarations
	 * @throws IllegalStateException when this function is its own base and has no context
	 */
	public StructDecl getEffectiveRuleContext(OutputModelController controller) {
		if (ruleCtx != null) {
			return ruleCtx;
		}

		RuleFunction effectiveRuleFunction = controller.rule(controller.getGrammar().getRule(rule.getBaseContext()));
		if (effectiveRuleFunction == this) {
			throw new IllegalStateException("Rule function does not have an effective context");
		}

		assert effectiveRuleFunction.ruleCtx != null;
		return effectiveRuleFunction.ruleCtx;
	}

	/**
	 * Returns {@link #altLabelCtxs}, or the base rule's map when this
	 * function's map is null.
	 *
	 * @param controller controller used to resolve the base rule function
	 * @return alt-label context map
	 * @throws IllegalStateException when this function is its own base and has no map
	 */
	public Map<String, AltLabelStructDecl> getEffectiveAltLabelContexts(OutputModelController controller) {
		if (altLabelCtxs != null) {
			return altLabelCtxs;
		}

		RuleFunction effectiveRuleFunction = controller.rule(controller.getGrammar().getRule(rule.getBaseContext()));
		if (effectiveRuleFunction == this) {
			throw new IllegalStateException("Rule function does not have an effective context");
		}

		assert effectiveRuleFunction.altLabelCtxs != null;
		return effectiveRuleFunction.altLabelCtxs;
	}

	/**
	 * Adds context getters for unlabeled alternatives and builds an
	 * alt-label structure for each labeled alternative.
	 *
	 * @param factory output-model factory
	 * @param contextASTs rule ASTs that contribute contexts for this rule name
	 */
	public void addContextGetters(OutputModelFactory factory, Collection<RuleAST> contextASTs) {
		List<AltAST> unlabeledAlternatives = new ArrayList<AltAST>();
		Map<String, List<AltAST>> labeledAlternatives = new LinkedHashMap<String, List<AltAST>>();

		boolean directAltExtract = rule.g.getClass() == Grammar.class;
		for (RuleAST ast : contextASTs) {
			if (directAltExtract) {
				extractRuleAlternativesSinglePass(ast, unlabeledAlternatives, labeledAlternatives);
				continue;
			}
			try {
				unlabeledAlternatives.addAll(rule.g.getUnlabeledAlternatives(ast));
				for (Map.Entry<String, List<Tuple2<Integer, AltAST>>> entry : rule.g.getLabeledAlternatives(ast).entrySet()) {
					List<AltAST> list = Utils.getOrCreateList(labeledAlternatives, entry.getKey());
					for (Tuple2<Integer, AltAST> tuple : entry.getValue()) {
						list.add(tuple.getItem2());
					}
				}
			}
			catch (RecognitionException ex) {
			}
		}

		// Add ctx labels for elements in alts with no '#' label
		if (!unlabeledAlternatives.isEmpty()) {
			Set<Decl> decls = getDeclsForAllElements(unlabeledAlternatives);

			// put directly in base context
			for (Decl decl : decls) {
				ruleCtx.addDecl(decl);
			}
		}

		// make structs for '#' labeled alts, define ctx labels for elements
		altLabelCtxs = new LinkedHashMap<String, AltLabelStructDecl>();
		if (!labeledAlternatives.isEmpty()) {
			for (Map.Entry<String, List<AltAST>> entry : labeledAlternatives.entrySet()) {
				AltLabelStructDecl labelDecl = new AltLabelStructDecl(factory, rule, entry.getKey());
				altLabelCtxs.put(entry.getKey(), labelDecl);
				Set<Decl> decls = getDeclsForAllElements(entry.getValue());
				for (Decl decl : decls) {
					labelDecl.addDecl(decl);
				}
			}
		}
	}

	private static void extractRuleAlternativesSinglePass(RuleAST ast,
														  List<AltAST> unlabeledOut,
														  Map<String, List<AltAST>> labeledOut)
	{
		if (ast == null) {
			return;
		}
		GrammarAST block = (GrammarAST) ast.getFirstChildWithType(BLOCK);
		if (block == null) {
			return;
		}
		int n = block.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST child = (GrammarAST) block.getChild(i);
			if (child instanceof AltAST) {
				AltAST alt = (AltAST) child;
				if (alt.altLabel == null) {
					unlabeledOut.add(alt);
				}
				else {
					Utils.getOrCreateList(labeledOut, alt.altLabel.getText()).add(alt);
				}
			}
		}
	}

	/**
	 * Stores catch clauses, the finally action, and named actions from {@code r}.
	 *
	 * @param factory output-model factory
	 * @param r rule whose actions are copied
	 */
	public void fillNamedActions(OutputModelFactory factory, Rule r) {
		if ( r.exceptions!=null ) {
			exceptions = new ArrayList<ExceptionClause>();
			for (GrammarAST e : r.exceptions) {
				ActionAST catchArg = (ActionAST)e.getChild(0);
				ActionAST catchAction = (ActionAST)e.getChild(1);
				exceptions.add(new ExceptionClause(factory, catchArg, catchAction));
			}
		}

		if ( r.finallyAction!=null ) {
			finallyAction = new Action(factory, r.finallyAction);
		}

		namedActions = new HashMap<String, Action>();
		for (String name : r.namedActions.keySet()) {
			ActionAST ast = r.namedActions.get(name);
			namedActions.put(name, new Action(factory, ast));
		}
	}

	/**
	 * For all alts, find which ref X or r needs List.
	 * Must see across alts. If any alt needs X or r as list, then define as list.
	 *
	 * @param altASTs alternatives to scan
	 * @return context getter declarations required by those alternatives
	 */
	public Set<Decl> getDeclsForAllElements(List<AltAST> altASTs) {
		Set<String> needsList = new HashSet<String>();
		Set<String> nonOptional = new HashSet<String>();
		Set<String> suppress = new HashSet<String>();
		List<GrammarAST> allRefs = new ArrayList<GrammarAST>();
		List<String> allLabels = new ArrayList<String>();
		Deque<GrammarAST> bfsQueue = new ArrayDeque<GrammarAST>();
		boolean firstAlt = true;
		for (AltAST ast : altASTs) {
			int startIdx = allRefs.size();
			collectNonPredRefsBfs(ast, bfsQueue, allRefs);
			Tuple2<FrequencySet<String>, FrequencySet<String>> minAndAltFreq = getElementFrequenciesForAlt(ast);
			FrequencySet<String> minFreq = minAndAltFreq.getItem1();
			FrequencySet<String> altFreq = minAndAltFreq.getItem2();
			for (int i = startIdx, n = allRefs.size(); i < n; i++) {
				GrammarAST t = allRefs.get(i);
				String refLabelName = getLabelName(rule.g, t);
				allLabels.add(refLabelName);
				if (refLabelName != null) {
					int altCount = altFreq.count(refLabelName);
					if (altCount == 0) {
						suppress.add(refLabelName);
					}
					else if (altCount > 1) {
						needsList.add(refLabelName);
					}

					if (firstAlt && minFreq.count(refLabelName) != 0) {
						nonOptional.add(refLabelName);
					}
				}
			}

			for (Iterator<String> it = nonOptional.iterator(); it.hasNext(); ) {
				if (minFreq.count(it.next()) == 0) {
					it.remove();
				}
			}

			firstAlt = false;
		}
		Set<Decl> decls = new LinkedHashSet<Decl>();
		boolean canDedup = getClass() == RuleFunction.class || getClass() == LeftRecursiveRuleFunction.class;
		Set<String> seenRuleRefs = canDedup ? new HashSet<String>() : null;
		Set<String> seenTokenLabels = canDedup ? new HashSet<String>() : null;
		for (int i = 0, n = allRefs.size(); i < n; i++) {
			String refLabelName = allLabels.get(i);
			if (refLabelName == null || suppress.contains(refLabelName)) {
				continue;
			}
			GrammarAST t = allRefs.get(i);
			if (canDedup) {
				if (t.getType() == RULE_REF) {
					if (!seenRuleRefs.add(t.getText())) {
						continue;
					}
				}
				else if (!seenTokenLabels.add(refLabelName)) {
					continue;
				}
			}

			List<Decl> d = getDeclForAltElement(t,
												refLabelName,
												needsList.contains(refLabelName),
												!nonOptional.contains(refLabelName));
			decls.addAll(d);
		}
		return decls;
	}

	/**
	 * Collects {@code RULE_REF}, {@code TOKEN_REF}, and {@code STRING_LITERAL}
	 * descendants in exact {@link GrammarAST#getNodesWithType} BFS order while
	 * pruning {@link PredAST} subtrees in a single pass.
	 */
	private static void collectNonPredRefsBfs(AltAST ast, Deque<GrammarAST> work, List<GrammarAST> out) {
		for (CommonTree p = ast; p != null; p = p.parent) {
			if (p instanceof PredAST) {
				return;
			}
		}
		work.clear();
		work.add(ast);
		while (!work.isEmpty()) {
			GrammarAST t = work.poll();
			if (t instanceof PredAST) {
				continue;
			}
			int tt = t.getType();
			if (tt == RULE_REF || tt == TOKEN_REF || tt == STRING_LITERAL) {
				out.add(t);
			}
			int childCount = t.getChildCount();
			for (int i = 0; i < childCount; i++) {
				GrammarAST child = (GrammarAST) t.getChild(i);
				if (child != null && !(child instanceof PredAST)) {
					work.add(child);
				}
			}
		}
	}

	/**
	 * Returns the context label name for a token, rule, or string reference.
	 * Auto-generated token names are ignored.
	 *
	 * @param g grammar that owns {@code t}
	 * @param t token, rule, or string reference
	 * @return label name, or {@code null} for an auto-generated token
	 */
	public static String getLabelName(Grammar g, GrammarAST t) {
		String tokenText = t.getText();
		String tokenName = t.getType() != STRING_LITERAL ? tokenText : g.getTokenName(tokenText);
		if (tokenName == null || tokenName.startsWith("T__")) {
			// Do not include tokens with auto generated names
			return null;
		}

		String labelName = tokenName;
		Rule referencedRule = g.rules.get(labelName);
		if (referencedRule != null) {
			labelName = referencedRule.getBaseContext();
		}

		return labelName;
	}

	/**
	 * Given list of X and r refs in alt, compute how many of each there are.
	 *
	 * @param ast alternative to measure
	 * @return minimum and alternative frequency sets
	 */
	protected Tuple2<FrequencySet<String>, FrequencySet<String>> getElementFrequenciesForAlt(AltAST ast) {
		try {
			Tuple2<FrequencySet<String>, FrequencySet<String>> direct =
				DirectElementFrequencies.computeForAlt(rule.g, ast);
			if (direct != null) {
				return direct;
			}
			factory.getGrammar().tool.errMgr.toolError(ErrorType.INTERNAL_ERROR);
			return Tuple.create(new FrequencySet<String>(), new FrequencySet<String>());
		}
		catch (org.antlr.v4.parse.DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			return LegacyElementFrequenciesFallback.compute(factory, rule.g, ast);
		}
	}

	private static final class LegacyElementFrequenciesFallback {
		/**
		 * Runs the legacy tree visitor when the direct frequency walk cannot
		 * handle {@code ast}.
		 *
		 * @param factory output-model factory used to report internal errors
		 * @param g grammar that owns {@code ast}
		 * @param ast alternative to measure
		 * @return minimum and alternative frequency sets
		 */
		static Tuple2<FrequencySet<String>, FrequencySet<String>> compute(
				OutputModelFactory factory, Grammar g, AltAST ast)
		{
			try {
				ElementFrequenciesVisitor visitor = new ElementFrequenciesVisitor(
					g, new CommonTreeNodeStream(new GrammarASTAdaptor(), ast));
				visitor.outerAlternative();
				if (visitor.getFrequencyStackSize() != 1) {
					factory.getGrammar().tool.errMgr.toolError(ErrorType.INTERNAL_ERROR);
					return Tuple.create(new FrequencySet<String>(), new FrequencySet<String>());
				}
				return Tuple.create(visitor.getMinFrequencies(), visitor.peekFrequencies());
			}
			catch (RecognitionException ex) {
				factory.getGrammar().tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, ex);
				return Tuple.create(new FrequencySet<String>(), new FrequencySet<String>());
			}
		}
	}

	/**
	 * Builds the context getter or list getter for one referenced element.
	 *
	 * @param t token or rule reference
	 * @param refLabelName label name, without a left-factoring variant suffix
	 * @param needList {@code true} when any alternative references the element more than once
	 * @param optional {@code true} when some alternative can skip the element
	 * @return getter declarations for the element
	 */
	public List<Decl> getDeclForAltElement(GrammarAST t, String refLabelName, boolean needList, boolean optional) {
		int lfIndex = refLabelName.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER);
		if (lfIndex >= 0) {
			refLabelName = refLabelName.substring(0, lfIndex);
		}

		List<Decl> decls = new ArrayList<Decl>();
		if ( t.getType()==RULE_REF ) {
			Rule rref = factory.getGrammar().getRule(t.getText());
			String ctxName = factory.getTarget()
							 .getRuleFunctionContextStructName(rref);
			if ( needList) {
				if(factory.getTarget().supportsOverloadedMethods())
					decls.add( new ContextRuleListGetterDecl(factory, refLabelName, ctxName) );
				decls.add( new ContextRuleListIndexedGetterDecl(factory, refLabelName, ctxName) );
			}
			else {
				decls.add( new ContextRuleGetterDecl(factory, refLabelName, ctxName, optional) );
			}
		}
		else {
			if ( needList ) {
				if(factory.getTarget().supportsOverloadedMethods())
					decls.add( new ContextTokenListGetterDecl(factory, refLabelName) );
				decls.add( new ContextTokenListIndexedGetterDecl(factory, refLabelName) );
			}
			else {
				decls.add( new ContextTokenGetterDecl(factory, refLabelName, optional) );
			}
		}
		return decls;
	}

	/**
	 * Add local var decl.
	 *
	 * @param d declaration to add to {@link #locals}
	 */
	public void addLocalDecl(Decl d) {
		if ( locals ==null ) locals = new OrderedHashSet<Decl>();
		locals.add(d);
		d.isLocal = true;
	}

	/**
	 * Add decl to struct ctx for rule or alt if labeled.
	 *
	 * @param altLabel alternative label that should own {@code d}, or {@code null}
	 * @param d declaration to add
	 */
	public void addContextDecl(String altLabel, Decl d) {
		CodeBlockForOuterMostAlt alt = d.getOuterMostAltCodeBlock();
		// if we found code blk and might be alt label, try to add to that label ctx
		if ( alt!=null ) {
//			System.out.println(d.name+" lives in alt "+alt.alt.altNum);
			AltLabelStructDecl altCtx = getEffectiveAltLabelContexts(factory.getController()).get(altLabel);
			if ( altCtx!=null ) { // we have an alt ctx
//				System.out.println("ctx is "+ altCtx.name);
				altCtx.addDecl(d);
				return;
			}
		}
		getEffectiveRuleContext(factory.getController()).addDecl(d); // stick in overall rule's ctx
	}
}
