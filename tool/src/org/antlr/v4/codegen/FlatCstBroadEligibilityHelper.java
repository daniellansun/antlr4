/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.ExceptionClause;
import org.antlr.v4.codegen.model.LabeledOp;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LabelElementPair;
import org.antlr.v4.tool.LabelType;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Expanded per-entry eligibility analyzer and hybrid-island planner for opt-in
 * {@code -flat-cst} code generation ({@code NG5}).
 *
 * <p>Supports non-escaping JVM-local {@code locals}, parameter-passed
 * {@code args}, context-free {@code @init}/{@code @after}/{@code catch}/{@code finally}
 * hooks, read-only single-token label properties ({@code $lbl.type},
 * {@code $lbl.text}, {@code $lbl.index}), {@code @leftfactor} variant name
 * sanitization, and iterative transitively parent-safe hybrid island bridges to
 * isolated ineligible callee rules.</p>
 *
 * @since 4.13.2.25
 */
final class FlatCstBroadEligibilityHelper {

	private FlatCstBroadEligibilityHelper() {
	}

	static final class Plan {
		final Set<String> directEligible;
		final Set<String> bridgeableIslands;
		final Set<String> entryEligible;
		final Set<String> reachableWorkers;
		final Map<String, String> workerNames;
		final Map<String, Set<String>> readOnlyTokenLabels;

		Plan(Set<String> directEligible,
			 Set<String> bridgeableIslands,
			 Set<String> entryEligible,
			 Set<String> reachableWorkers,
			 Map<String, String> workerNames,
			 Map<String, Set<String>> readOnlyTokenLabels)
		{
			this.directEligible = directEligible;
			this.bridgeableIslands = bridgeableIslands;
			this.entryEligible = entryEligible;
			this.reachableWorkers = reachableWorkers;
			this.workerNames = workerNames;
			this.readOnlyTokenLabels = readOnlyTokenLabels;
		}

		boolean hasAnyEntry() {
			return !entryEligible.isEmpty();
		}

		String workerName(String ruleName) {
			String mapped = workerNames.get(ruleName);
			return mapped != null ? mapped : ruleName;
		}
	}

	static Plan analyze(Grammar g, List<RuleFunction> funcs) {
		if (g == null || g.isLexer() || g.atn == null || g.rules == null || g.rules.isEmpty() || funcs == null) {
			return emptyPlan();
		}
		if (g.getOptionString("contextSuperClass") != null || g.rules.size() > FlatCstEligibilityAnalyzer.MAX_FLAT_RULES) {
			return emptyPlan();
		}
		boolean[] ruleHasCtxDepPred = scanCtxDepPreds(g.atn, g.rules.size());
		Map<String, RuleFunction> rfByName = new HashMap<String, RuleFunction>(funcs.size() * 2);
		for (int i = 0, n = funcs.size(); i < n; i++) {
			RuleFunction rf = funcs.get(i);
			if (rf != null) {
				rfByName.put(rf.name, rf);
			}
		}
		Map<String, Set<String>> callGraph = buildRuleCallGraph(g);

		Set<String> direct = new LinkedHashSet<String>();
		Set<String> candidateIslands = new LinkedHashSet<String>();
		Map<String, Set<String>> roLabels = new HashMap<String, Set<String>>();
		for (Rule r : g.rules.values()) {
			if (r == null) {
				continue;
			}
			RuleFunction rf = rfByName.get(r.name);
			Set<String> usedRo = new LinkedHashSet<String>();
			if (rf != null && isBroadDirectEligible(r, rf, ruleHasCtxDepPred, usedRo)) {
				direct.add(r.name);
				if (!usedRo.isEmpty()) {
					roLabels.put(r.name, usedRo);
				}
			}
			else if (isLocalParentSafeIsland(r)) {
				candidateIslands.add(r.name);
			}
		}
		if (direct.isEmpty()) {
			return emptyPlan();
		}

		// Filter islands to those whose transitive callees also never inspect parent/invoking context.
		Set<String> islands = new LinkedHashSet<String>();
		for (String name : candidateIslands) {
			if (isTransitivelyParentSafe(g, name, callGraph)) {
				islands.add(name);
			}
		}

		Set<String> entries = new LinkedHashSet<String>();
		Set<String> reachableWorkers = new LinkedHashSet<String>();
		for (String name : direct) {
			Rule entryRule = g.getRule(name);
			if (entryRule == null || entryRule.args != null || entryRule.retvals != null
					|| name.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0
					|| g.rules.containsKey(name + "Flat")) {
				continue;
			}
			Set<String> visited = new HashSet<String>();
			if (collectReachableFromEntry(name, direct, islands, callGraph, visited)) {
				entries.add(name);
				for (String v : visited) {
					if (direct.contains(v)) {
						reachableWorkers.add(v);
					}
				}
			}
		}
		if (entries.isEmpty()) {
			return emptyPlan();
		}

		Map<String, String> workerNames = allocateWorkerNames(reachableWorkers);
		return new Plan(direct, islands, entries, reachableWorkers, workerNames, roLabels);
	}

	private static boolean collectReachableFromEntry(String start,
													 Set<String> direct,
													 Set<String> islands,
													 Map<String, Set<String>> callGraph,
													 Set<String> visited)
	{
		ArrayDeque<String> work = new ArrayDeque<String>();
		work.add(start);
		visited.add(start);
		while (!work.isEmpty()) {
			String cur = work.poll();
			if (islands.contains(cur)) {
				continue; // island runs standard parser and splices subtree
			}
			if (!direct.contains(cur)) {
				return false;
			}
			Set<String> callees = callGraph.get(cur);
			if (callees != null) {
				for (String callee : callees) {
					if (visited.add(callee)) {
						work.add(callee);
					}
				}
			}
		}
		return true;
	}

	private static Plan emptyPlan() {
		return new Plan(Collections.<String>emptySet(), Collections.<String>emptySet(),
			Collections.<String>emptySet(), Collections.<String>emptySet(),
			Collections.<String, String>emptyMap(), Collections.<String, Set<String>>emptyMap());
	}

	private static Map<String, String> allocateWorkerNames(Set<String> workers) {
		Map<String, String> map = new HashMap<String, String>(workers.size() * 2);
		Set<String> used = new HashSet<String>(workers.size() * 2);
		for (String name : workers) {
			if (name.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) < 0) {
				map.put(name, name);
				used.add(name);
			}
		}
		for (String name : workers) {
			if (map.containsKey(name)) {
				continue;
			}
			String base = name.replace(ATNSimulator.RULE_VARIANT_DELIMITER, '_');
			String cand = base;
			int suffix = 1;
			while (!used.add(cand)) {
				cand = base + "_" + (suffix++);
			}
			map.put(name, cand);
		}
		return map;
	}

	private static boolean isBroadDirectEligible(Rule r,
												 RuleFunction rf,
												 boolean[] ruleHasCtxDepPred,
												 Set<String> usedRoTokenLabelsOut)
	{
		if (r.index >= FlatCstEligibilityAnalyzer.MAX_FLAT_RULES) {
			return false;
		}
		int maxAlt = Math.max(r.numberOfAlts, r.getOriginalNumberOfAlts());
		if (maxAlt > FlatCstEligibilityAnalyzer.MAX_FLAT_ALTS || r.retvals != null) {
			return false;
		}
		if (r.ast != null && r.ast.getFirstChildWithType(ANTLRParser.THROWS) != null) {
			return false;
		}
		if (r.index >= 0 && r.index < ruleHasCtxDepPred.length && ruleHasCtxDepPred[r.index]) {
			return false;
		}
		Set<String> localAndArgNames = new HashSet<String>();
		if (!collectSafeAttrs(r.args, localAndArgNames) || !collectSafeAttrs(r.locals, localAndArgNames)) {
			return false;
		}
		Set<String> singleTokenLabels = new HashSet<String>();
		Set<String> forbiddenLabels = new HashSet<String>();
		if (!collectRuleLabelSets(r, localAndArgNames, singleTokenLabels, forbiddenLabels)) {
			return false;
		}
		if (!validateRuleHooksAndPreds(r, rf, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoTokenLabelsOut)) {
			return false;
		}
		GrammarAST ast = (r instanceof LeftRecursiveRule && ((LeftRecursiveRule) r).getOriginalAST() != null)
			? ((LeftRecursiveRule) r).getOriginalAST() : r.ast;
		if (ast != null && FlatCstActionLoweringHelper.hasUnsafeElementOption(ast, forbiddenLabels)) {
			return false;
		}
		if (!FlatCstActionLoweringHelper.validateModelOps(
				rf.code, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoTokenLabelsOut)) {
			return false;
		}
		return rf.outlinedAltHelpers == null || rf.outlinedAltHelpers.isEmpty()
			|| (localAndArgNames.isEmpty() && usedRoTokenLabelsOut.isEmpty());
	}

	private static boolean collectRuleLabelSets(Rule r,
												Set<String> localAndArgNames,
												Set<String> singleTokenLabels,
												Set<String> forbiddenLabels)
	{
		if (r.alt != null) {
			for (int i = 1; i < r.alt.length; i++) {
				Alternative alt = r.alt[i];
				if (alt == null) {
					continue;
				}
				if (alt.ruleRefsInActions != null && !alt.ruleRefsInActions.isEmpty()) {
					return false;
				}
				if (alt.labelDefs != null) {
					for (Map.Entry<String, List<LabelElementPair>> e : alt.labelDefs.entrySet()) {
						String lbl = e.getKey();
						boolean allSingleTok = true;
						for (LabelElementPair p : e.getValue()) {
							if (p.type != LabelType.TOKEN_LABEL) {
								allSingleTok = false;
								break;
							}
						}
						if (allSingleTok && !FlatCstActionLoweringHelper.isReservedLocal(lbl)
								&& !localAndArgNames.contains(lbl)) {
							singleTokenLabels.add(lbl);
						}
						else {
							forbiddenLabels.add(lbl);
						}
					}
				}
			}
		}
		if (r instanceof LeftRecursiveRule) {
			LeftRecursiveRule lr = (LeftRecursiveRule) r;
			if (lr.leftRecursiveRuleRefLabels != null) {
				for (int i = 0, n = lr.leftRecursiveRuleRefLabels.size(); i < n; i++) {
					String name = lr.leftRecursiveRuleRefLabels.get(i).getItem1().getText();
					if (name != null) {
						forbiddenLabels.add(name);
					}
				}
			}
		}
		return true;
	}

	private static boolean validateRuleHooksAndPreds(Rule r,
													 RuleFunction rf,
													 Set<String> localAndArgNames,
													 Set<String> singleTokenLabels,
													 Set<String> forbiddenLabels,
													 Set<String> usedRoTokenLabelsOut)
	{
		if (rf.namedActions != null) {
			for (Action a : rf.namedActions.values()) {
				if (!FlatCstActionLoweringHelper.validateAction(
						a, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoTokenLabelsOut)) {
					return false;
				}
			}
		}
		if (rf.finallyAction != null
				&& !FlatCstActionLoweringHelper.validateAction(
					rf.finallyAction, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoTokenLabelsOut)) {
			return false;
		}
		if (rf.exceptions != null) {
			for (int i = 0, n = rf.exceptions.size(); i < n; i++) {
				ExceptionClause ec = rf.exceptions.get(i);
				if (ec != null
						&& (!FlatCstActionLoweringHelper.validateAction(
								ec.catchArg, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoTokenLabelsOut)
							|| !FlatCstActionLoweringHelper.validateAction(
								ec.catchAction, localAndArgNames, singleTokenLabels, forbiddenLabels, usedRoTokenLabelsOut))) {
					return false;
				}
			}
		}
		if (r.actions != null) {
			for (int i = 0, n = r.actions.size(); i < n; i++) {
				ActionAST act = r.actions.get(i);
				if (act == null || JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(act)) {
					continue;
				}
				String text = act.getText();
				if (act instanceof PredAST && text != null
						&& (text.indexOf('$') >= 0
							|| JavaIdentifierScanner.referencesParserContext(text, true)
							|| FlatCstActionLoweringHelper.containsAnyReserved(text))) {
					return false;
				}
			}
		}
		return true;
	}

	static void emitFlatChunks(DirectJavaWriter w, List<ActionChunk> chunks) throws IOException {
		FlatCstActionLoweringHelper.emitFlatChunks(w, chunks);
	}

	static void emitHybridIslandCall(DirectJavaWriter w, String calleeName, int stateNumber) throws IOException {
		FlatCstActionLoweringHelper.emitHybridIslandCall(w, calleeName, stateNumber);
	}

	static void emitLabelCaptureIfNeeded(DirectJavaWriter w,
										 FlatCstRuleEmitter.EmitContext ctx,
										 LabeledOp op) throws IOException {
		FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(w, ctx, op);
	}

	private static boolean isLocalParentSafeIsland(Rule r) {
		if (r.args != null || r instanceof LeftRecursiveRule
				|| r.name.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0) {
			return false;
		}
		return !ruleInspectsParent(r);
	}

	private static boolean isTransitivelyParentSafe(Grammar g, String startRule, Map<String, Set<String>> callGraph) {
		Set<String> visited = new HashSet<String>();
		ArrayDeque<String> work = new ArrayDeque<String>();
		visited.add(startRule);
		work.add(startRule);
		while (!work.isEmpty()) {
			String cur = work.poll();
			Rule r = g.getRule(cur);
			if (r != null && ruleInspectsParent(r)) {
				return false;
			}
			Set<String> callees = callGraph.get(cur);
			if (callees != null) {
				for (String callee : callees) {
					if (visited.add(callee)) {
						work.add(callee);
					}
				}
			}
		}
		return true;
	}

	private static boolean ruleInspectsParent(Rule r) {
		if (r.actions != null) {
			for (int i = 0, n = r.actions.size(); i < n; i++) {
				ActionAST a = r.actions.get(i);
				if (a != null && inspectsParent(a.getText())) {
					return true;
				}
			}
		}
		if (r.namedActions != null) {
			for (ActionAST a : r.namedActions.values()) {
				if (a != null && inspectsParent(a.getText())) {
					return true;
				}
			}
		}
		if (r.finallyAction != null && inspectsParent(r.finallyAction.getText())) {
			return true;
		}
		if (r.exceptions != null) {
			for (int i = 0, n = r.exceptions.size(); i < n; i++) {
				GrammarAST ex = r.exceptions.get(i);
				if (ex != null && astSubtreeInspectsParent(ex)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean astSubtreeInspectsParent(GrammarAST node) {
		if (inspectsParent(node.getText())) {
			return true;
		}
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			Object ch = node.getChild(i);
			if (ch instanceof GrammarAST && astSubtreeInspectsParent((GrammarAST) ch)) {
				return true;
			}
		}
		return false;
	}

	private static boolean inspectsParent(String text) {
		if (text == null || text.isEmpty()) {
			return false;
		}
		return JavaIdentifierScanner.containsIdentifier(text, "getParent")
			|| JavaIdentifierScanner.containsIdentifier(text, "parent")
			|| JavaIdentifierScanner.containsIdentifier(text, "_parentctx")
			|| JavaIdentifierScanner.containsIdentifier(text, "_prevctx")
			|| JavaIdentifierScanner.containsIdentifier(text, "getInvokingContext")
			|| text.contains("Context)");
	}

	private static boolean collectSafeAttrs(AttributeDict dict, Set<String> out) {
		if (dict == null || dict.attributes == null) {
			return true;
		}
		for (Attribute a : dict.attributes.values()) {
			if (a == null || a.name == null || a.type == null
					|| FlatCstActionLoweringHelper.isReservedLocal(a.name)) {
				return false;
			}
			out.add(a.name);
		}
		return true;
	}

	private static boolean[] scanCtxDepPreds(ATN atn, int ruleCount) {
		boolean[] flags = new boolean[Math.max(ruleCount, atn.ruleToStartState.length)];
		for (ATNState s : atn.states) {
			if (s == null || s.ruleIndex < 0 || s.ruleIndex >= flags.length || flags[s.ruleIndex]) {
				continue;
			}
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof PredicateTransition && ((PredicateTransition) t).isCtxDependent) {
					flags[s.ruleIndex] = true;
					break;
				}
			}
		}
		return flags;
	}

	private static Map<String, Set<String>> buildRuleCallGraph(Grammar g) {
		Map<String, Set<String>> graph = new HashMap<String, Set<String>>();
		ATN atn = g.atn;
		String[] names = g.getRuleNames();
		for (ATNState s : atn.states) {
			if (s == null || s.ruleIndex < 0 || s.ruleIndex >= names.length) {
				continue;
			}
			String caller = names[s.ruleIndex];
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof RuleTransition) {
					RuleStartState target = (RuleStartState) t.target;
					if (target != null && target.ruleIndex >= 0 && target.ruleIndex < names.length) {
						Set<String> set = graph.get(caller);
						if (set == null) {
							set = new HashSet<String>();
							graph.put(caller, set);
						}
						set.add(names[target.ruleIndex]);
					}
				}
			}
		}
		return graph;
	}
}
