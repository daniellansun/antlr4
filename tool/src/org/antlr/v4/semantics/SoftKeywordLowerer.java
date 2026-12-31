/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Semantic validator and inter-procedural ATN lowering pass for first-class
 * zero-allocation contextual/soft keywords ({@code TOKEN_REF<text='...'>}).
 *
 * <p>Loaded lazily strictly when a parser grammar declares at least one
 * {@code text} terminal option, ensuring zero Cold Tool classload overhead on
 * grammars that do not use soft keywords.</p>
 *
 * <p>For each soft-keyword site {@code ID<text='kw'>}:</p>
 * <ul>
 *   <li><b>Globally committed (non-competing):</b> emits only
 *       {@code _matchKw(state, ID, "kw")} with zero ATN predicate overhead.</li>
 *   <li><b>Competing at {@code k == 1}:</b> injects an allow-listed
 *       context-independent {@code PredicateTransition} ({@code _kw(1, "kw")})
 *       immediately ahead of the {@code AtomTransition} so {@code ALL(*)}
 *       prediction prunes non-matching branches without affecting sibling arms.</li>
 *   <li><b>Competing at {@code k >= 2}:</b> hoists {@code _kw(k, "kw")} to the
 *       competing decision arm entry strictly when the soft keyword
 *       post-dominates that arm at an exact constant token offset
 *       {@code k - 1} with zero intervening actions; otherwise emits a
 *       compile-time error recommending an explicit lexer keyword.</li>
 * </ul>
 *
 * @since 4.13.2.25
 */
public final class SoftKeywordLowerer {

	private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

	private SoftKeywordLowerer() {
	}

	/**
	 * Validates a {@code text=...} element option during basic semantic checks.
	 *
	 * @param g owning grammar
	 * @param currentRuleName enclosing rule name
	 * @param elem terminal AST carrying the option
	 * @param optionID option name AST ({@code text})
	 * @param valueAST option value AST (may be {@code null})
	 * @return {@code true} if the option is structurally valid
	 */
	public static boolean validateOption(Grammar g,
										 String currentRuleName,
										 GrammarASTWithOptions elem,
										 GrammarAST optionID,
										 GrammarAST valueAST)
	{
		org.antlr.runtime.Token errTok = optionID != null ? optionID.token : elem.token;
		String fileName = errTok != null && errTok.getInputStream() != null
			? errTok.getInputStream().getSourceName()
			: g.fileName;
		if (g.isLexer() || (currentRuleName != null && Grammar.isTokenName(currentRuleName))) {
			g.tool.errMgr.grammarError(ErrorType.SYNTAX_ERROR, fileName, errTok,
				"soft keyword option 'text' is only allowed on parser token references");
			return false;
		}
		if (elem.getType() != ANTLRParser.TOKEN_REF) {
			g.tool.errMgr.grammarError(ErrorType.SYNTAX_ERROR, fileName, errTok,
				"soft keyword option 'text' is only allowed on parser TOKEN_REF elements");
			return false;
		}
		if (isInsideNotOrSet(elem)) {
			g.tool.errMgr.grammarError(ErrorType.SYNTAX_ERROR, fileName, errTok,
				"soft keyword option 'text' is not allowed inside negated '~' or token set expressions");
			return false;
		}
		if (valueAST == null || valueAST.getType() != ANTLRParser.STRING_LITERAL) {
			g.tool.errMgr.grammarError(ErrorType.SYNTAX_ERROR, fileName,
				valueAST != null ? valueAST.token : errTok,
				"soft keyword option 'text' requires a non-empty single-quoted string literal");
			return false;
		}
		String decoded = CharSupport.getStringFromGrammarStringLiteral(valueAST.getText());
		if (decoded == null || decoded.isEmpty()) {
			g.tool.errMgr.grammarError(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED,
				fileName, valueAST.token, valueAST.getText());
			return false;
		}
		for (int i = 0, n = decoded.length(); i < n; i++) {
			char c = decoded.charAt(i);
			if (c < 0x20 || c == 0x7F) {
				g.tool.errMgr.grammarError(ErrorType.SYNTAX_ERROR, fileName, valueAST.token,
					"soft keyword option 'text' cannot contain ASCII control characters");
				return false;
			}
		}
		return true;
	}

	private static boolean isInsideNotOrSet(GrammarAST node) {
		for (org.antlr.runtime.tree.Tree p = node.getParent(); p != null; p = p.getParent()) {
			int t = p.getType();
			if (t == ANTLRParser.NOT || t == ANTLRParser.SET) {
				return true;
			}
			if (t == ANTLRParser.RULE) {
				return false;
			}
		}
		return false;
	}

	/**
	 * Performs inter-procedural competition analysis and lowers all soft
	 * keywords in {@code g.atn} before {@code AnalysisPipeline} runs.
	 *
	 * @param g parser grammar whose ATN has just been constructed
	 */
	public static void lower(Grammar g) {
		if (g == null || g.atn == null || g.isLexer()) {
			return;
		}
		List<SoftSite> sites = collectSoftSites(g);
		if (sites.isEmpty()) {
			return;
		}
		Target target = new CodeGenerator(g).getTarget();
		if (target != null && !target.supportsSoftKeywords()) {
			SoftSite first = sites.get(0);
			g.tool.errMgr.grammarError(ErrorType.INVALID_TARGET_OPTION_VALUE,
				g.fileName, first.ast.getToken(), "text", first.rawLiteral, target.getLanguage());
			return;
		}
		Map<ATNState, SoftSite> stateToSite = new IdentityHashMap<ATNState, SoftSite>(sites.size() * 2);
		for (SoftSite s : sites) {
			stateToSite.put(s.atnState, s);
		}
		ATN atn = g.atn;
		List<List<RuleTransition>> ruleCallers = SoftKeywordDecisionAnalyzer.buildRuleCallers(atn);
		List<HoistSite> hoists = new ArrayList<HoistSite>();
		int prevErrors = g.tool.errMgr.getNumErrors();

		for (DecisionState d : atn.decisionToState) {
			if (d == null || d.getNumberOfTransitions() <= 1) {
				continue;
			}
			analyzeDecision(g, atn, d, stateToSite, ruleCallers, hoists);
		}

		if (g.tool.errMgr.getNumErrors() > prevErrors) {
			return;
		}
		applyLowerings(g, atn, sites, hoists);
	}

	private static void analyzeDecision(Grammar g,
										ATN atn,
										DecisionState d,
										Map<ATNState, SoftSite> stateToSite,
										List<List<RuleTransition>> ruleCallers,
										List<HoistSite> hoists)
	{
		int nAlts = d.getNumberOfTransitions();
		SoftKeywordDecisionAnalyzer.ArmInfo[] arms = new SoftKeywordDecisionAnalyzer.ArmInfo[nAlts];
		for (int a = 0; a < nAlts; a++) {
			arms[a] = SoftKeywordDecisionAnalyzer.analyzeArmK1(atn, d.transition(a).target, stateToSite, ruleCallers);
		}
		for (int a = 0; a < nAlts; a++) {
			for (SoftSite site : arms[a].k1Sites) {
				if (!site.needsInPlaceK1
						&& SoftKeywordDecisionAnalyzer.otherArmMatchesToken(arms, a, site.tokenType)) {
					site.needsInPlaceK1 = true;
				}
			}
		}
		for (int a = 0; a < nAlts; a++) {
			if (!SoftKeywordDecisionAnalyzer.overlapsAnyOtherArm(arms, a)) {
				continue;
			}
			Set<SoftSite> deepSites = SoftKeywordPostDomAnalyzer.findDeepSoftSites(d, a, stateToSite);
			for (SoftSite site : deepSites) {
				if (!SoftKeywordDecisionAnalyzer.competesAtDepthGe2(atn, d, a, arms, site)) {
					continue;
				}
				int offset = SoftKeywordPostDomAnalyzer.computePostDominatedOffset(atn, d, a, site.atnState);
				if (offset >= 1) {
					hoists.add(new HoistSite(d, a, offset + 1, site));
				}
				else {
					String decRule = g.getRule(d.ruleIndex) != null ? g.getRule(d.ruleIndex).name : "?";
					g.tool.errMgr.grammarError(ErrorType.SYNTAX_ERROR, g.fileName, site.ast.getToken(),
						"soft keyword " + site.ast.getText() + "<text=" + site.rawLiteral + "> in rule '"
							+ site.rule.name + "' competes at unhoistable lookahead k >= 2 in rule '"
							+ decRule + "'; declare an explicit lexer keyword and an identifier rule instead");
				}
			}
		}
	}

	private static void applyLowerings(Grammar g, ATN atn, List<SoftSite> sites, List<HoistSite> hoists) {
		Map<String, Integer> predCache = new HashMap<String, Integer>();
		Set<ATNState> k1PredStates = new HashSet<ATNState>();
		for (SoftSite site : sites) {
			if (site.needsInPlaceK1) {
				int predIdx = registerSoftPred(g, site.rule, 1, site.decodedText, predCache);
				ATNState left = site.atnState;
				BasicState mid = new BasicState();
				mid.ruleIndex = left.ruleIndex;
				atn.addState(mid);
				mid.addTransition(site.atomTransition);
				left.setTransition(0, new PredicateTransition(mid, site.rule.index, predIdx, false));
				site.ast.atnState = mid;
				k1PredStates.add(left);
			}
		}
		if (!k1PredStates.isEmpty()) {
			clearShadowingLeftRecPreambleActions(atn, k1PredStates);
		}
		for (HoistSite h : hoists) {
			Rule decRule = g.getRule(h.decision.ruleIndex);
			int predIdx = registerSoftPred(g, decRule, h.k, h.site.decodedText, predCache);
			Transition oldT = h.decision.transition(h.armIdx);
			BasicState predState = new BasicState();
			predState.ruleIndex = h.decision.ruleIndex;
			atn.addState(predState);
			predState.addTransition(new PredicateTransition(oldT.target, h.decision.ruleIndex, predIdx, false));
			int precRet = oldT instanceof EpsilonTransition
				? ((EpsilonTransition) oldT).outermostPrecedenceReturn()
				: -1;
			h.decision.setTransition(h.armIdx, new EpsilonTransition(predState, precRet));
		}
	}

	/**
	 * Replaces strictly {@code LeftRecursiveRules.stg}'s synthetic empty {@code {}}
	 * preamble {@code ActionTransition} ({@code actionIndex == -1}) with an
	 * {@link EpsilonTransition} whenever a lowered {@code k=1} soft-keyword
	 * predicate is zero-token reachable through it, preventing ATN closure from
	 * discarding {@code _kw(1, ...)} during intra-rule or cross-rule prediction.
	 */
	private static void clearShadowingLeftRecPreambleActions(ATN atn, Set<ATNState> k1PredStates) {
		if (atn.ruleToStartState == null) {
			return;
		}
		for (int r = 0; r < atn.ruleToStartState.length; r++) {
			RuleStartState rs = atn.ruleToStartState[r];
			if (rs == null || !rs.isPrecedenceRule || rs.getNumberOfTransitions() == 0) {
				continue;
			}
			ATNState entry = rs.transition(0).target;
			if (entry == null) {
				continue;
			}
			ATNState preambleState;
			if (entry instanceof BlockStartState) {
				if (entry.getNumberOfTransitions() == 0) {
					continue;
				}
				preambleState = entry.transition(0).target;
			}
			else {
				preambleState = entry;
			}
			if (preambleState == null || preambleState.getNumberOfTransitions() != 1) {
				continue;
			}
			Transition tr = preambleState.transition(0);
			if (SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, preambleState, tr)
					&& reachesAnyAtZeroTokens(atn, tr.target, k1PredStates)) {
				preambleState.setTransition(0, new EpsilonTransition(tr.target));
			}
		}
	}

	private static boolean reachesAnyAtZeroTokens(ATN atn, ATNState start, Set<ATNState> targets) {
		Set<ATNState> visited = new HashSet<ATNState>();
		ArrayDeque<ATNState> work = new ArrayDeque<ATNState>();
		visited.add(start);
		work.add(start);
		while (!work.isEmpty()) {
			ATNState s = work.poll();
			if (targets.contains(s)) {
				return true;
			}
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition t = s.transition(i);
				if (t instanceof ActionTransition
						&& !SoftKeywordPostDomAnalyzer.isSyntheticLeftRecPreambleAction(atn, s, t)) {
					continue;
				}
				if (t.isEpsilon() && visited.add(t.target)) {
					work.add(t.target);
				}
			}
		}
		return false;
	}

	private static List<SoftSite> collectSoftSites(Grammar g) {
		List<SoftSite> sites = new ArrayList<SoftSite>();
		for (Rule r : g.rules.values()) {
			if (r == null || r.ast == null) {
				continue;
			}
			ArrayDeque<GrammarAST> stack = new ArrayDeque<GrammarAST>();
			stack.push(r.ast);
			while (!stack.isEmpty()) {
				GrammarAST cur = stack.pop();
				if (cur instanceof TerminalAST && cur.getType() == ANTLRParser.TOKEN_REF) {
					TerminalAST t = (TerminalAST) cur;
					GrammarAST optAst = t.getOptionAST("text");
					if (optAst != null && t.atnState != null && t.atnState.getNumberOfTransitions() == 1
						&& t.atnState.transition(0) instanceof AtomTransition) {
						String decoded = t.getOptionString("text");
						if (decoded != null && !decoded.isEmpty()) {
							sites.add(new SoftSite(t, r, t.atnState,
								(AtomTransition) t.atnState.transition(0), optAst.getText(), decoded));
						}
					}
				}
				int n = cur.getChildCount();
				for (int i = n - 1; i >= 0; i--) {
					Object ch = cur.getChild(i);
					if (ch instanceof GrammarAST) {
						stack.push((GrammarAST) ch);
					}
				}
			}
		}
		return sites;
	}

	private static int registerSoftPred(Grammar g, Rule rule, int k, String decodedText, Map<String, Integer> cache) {
		String javaLit = formatJavaStringLiteral(decodedText);
		String predText = "{_kw(" + k + ", " + javaLit + ")}?";
		String key = rule.index + ":" + predText;
		Integer existing = cache.get(key);
		if (existing != null) {
			return existing.intValue();
		}
		PredAST predAST = new PredAST(new CommonToken(ANTLRParser.SEMPRED, predText));
		predAST.g = g;
		predAST.resolver = rule;
		int predIdx = g.sempreds.size();
		rule.actions.add(predAST);
		g.sempreds.put(predAST, Integer.valueOf(predIdx));
		g.indexToPredMap = null;
		cache.put(key, Integer.valueOf(predIdx));
		return predIdx;
	}

	/**
	 * Formats {@code decoded} as an ASCII-safe Java double-quoted string
	 * literal compatible with both {@code javac} under any source encoding and
	 * {@code PredicateAllowListParser} (which only permits {@code \u0080+}).
	 */
	static String formatJavaStringLiteral(String decoded) {
		StringBuilder sb = new StringBuilder(decoded.length() + 8);
		sb.append('"');
		for (int i = 0, n = decoded.length(); i < n; i++) {
			char c = decoded.charAt(i);
			switch (c) {
			case '\\': sb.append("\\\\"); break;
			case '"': sb.append("\\\""); break;
			case '\n': sb.append("\\n"); break;
			case '\r': sb.append("\\r"); break;
			case '\t': sb.append("\\t"); break;
			case '\b': sb.append("\\b"); break;
			case '\f': sb.append("\\f"); break;
			default:
				if (c >= 0x80) {
					sb.append("\\u")
						.append(HEX_DIGITS[(c >>> 12) & 0xF])
						.append(HEX_DIGITS[(c >>> 8) & 0xF])
						.append(HEX_DIGITS[(c >>> 4) & 0xF])
						.append(HEX_DIGITS[c & 0xF]);
				}
				else {
					sb.append(c);
				}
				break;
			}
		}
		sb.append('"');
		return sb.toString();
	}

	static final class SoftSite {
		final TerminalAST ast;
		final Rule rule;
		final ATNState atnState;
		final AtomTransition atomTransition;
		final int tokenType;
		final String rawLiteral;
		final String decodedText;
		boolean needsInPlaceK1;

		SoftSite(TerminalAST ast, Rule rule, ATNState atnState, AtomTransition atomTransition,
				 String rawLiteral, String decodedText)
		{
			this.ast = ast;
			this.rule = rule;
			this.atnState = atnState;
			this.atomTransition = atomTransition;
			this.tokenType = atomTransition.label;
			this.rawLiteral = rawLiteral;
			this.decodedText = decodedText;
		}
	}

	private static final class HoistSite {
		final DecisionState decision;
		final int armIdx;
		final int k;
		final SoftSite site;

		HoistSite(DecisionState decision, int armIdx, int k, SoftSite site) {
			this.decision = decision;
			this.armIdx = armIdx;
			this.k = k;
			this.site = site;
		}
	}
}
