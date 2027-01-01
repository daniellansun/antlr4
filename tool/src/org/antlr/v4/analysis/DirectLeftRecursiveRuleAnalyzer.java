/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.QuantifierAST;
import org.antlr.v4.tool.ast.RuleRefAST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Direct pure-Java AST analyzer and artificial precedence-rule renderer for
 * directly left-recursive parser rules.
 *
 * <p>Replaces ANTLR 3's backtracking {@link org.antlr.v4.parse.LeftRecursiveRuleWalker}
 * tree grammar on the default Java path without loading {@code TreeParser},
 * {@code CommonTreeNodeStream}, {@code PrecompiledSTGroup}, or
 * {@code java.util.regex.Pattern}. Shared as the single source of truth by
 * {@link LeftRecursiveRuleTransformer} and legacy
 * {@link LeftRecursiveRuleAnalyzer}.</p>
 *
 * @since 4.13.2.25
 */
public final class DirectLeftRecursiveRuleAnalyzer {
	final Tool tool;
	final String ruleName;
	final TokenStream tokenStream;
	final LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> binaryAlts;
	final LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> ternaryAlts;
	final LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> suffixAlts;
	final List<LeftRecursiveRuleAltInfo> prefixAndOtherAlts;
	final List<Tuple2<GrammarAST, String>> leftRecursiveRuleRefLabels;
	final Map<Integer, Boolean> rightAssocByAlt;

	int numAlts;
	GrammarAST retvals;

	/**
	 * Creates a standalone direct analyzer for {@code ruleAST}.
	 *
	 * @param ruleAST left-recursive rule AST
	 * @param tool owning tool instance
	 * @param ruleName rule name being analyzed
	 */
	DirectLeftRecursiveRuleAnalyzer(GrammarAST ruleAST, Tool tool, String ruleName) {
		this(ruleAST, tool, ruleName,
			new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>(),
			new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>(),
			new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>(),
			new ArrayList<LeftRecursiveRuleAltInfo>(),
			new ArrayList<Tuple2<GrammarAST, String>>());
	}

	/**
	 * Creates a direct analyzer sharing mutable result collections with
	 * {@link LeftRecursiveRuleAnalyzer} to avoid any duplicated logic or copies.
	 */
	DirectLeftRecursiveRuleAnalyzer(GrammarAST ruleAST,
									Tool tool,
									String ruleName,
									LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> binaryAlts,
									LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> ternaryAlts,
									LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> suffixAlts,
									List<LeftRecursiveRuleAltInfo> prefixAndOtherAlts,
									List<Tuple2<GrammarAST, String>> leftRecursiveRuleRefLabels)
	{
		this.tool = tool;
		this.ruleName = ruleName;
		this.tokenStream = ruleAST.g.tokenStream;
		if (this.tokenStream == null) {
			throw new NullPointerException("grammar must have a token stream");
		}
		this.binaryAlts = binaryAlts;
		this.ternaryAlts = ternaryAlts;
		this.suffixAlts = suffixAlts;
		this.prefixAndOtherAlts = prefixAndOtherAlts;
		this.leftRecursiveRuleRefLabels = leftRecursiveRuleRefLabels;
		this.rightAssocByAlt = new HashMap<Integer, Boolean>();
	}

	/**
	 * Returns whether {@code t} contains at least one immediately left-recursive
	 * outer alternative referencing {@code ruleName}.
	 *
	 * @param t rule AST node, or {@code null}
	 * @param ruleName name of the rule being checked
	 * @return {@code true} if an immediate left-recursive rule reference exists
	 * @since 4.13.2.25
	 */
	public static boolean hasImmediateRecursiveRuleRefs(GrammarAST t, String ruleName) {
		if (t == null) {
			return false;
		}
		GrammarAST blk = (GrammarAST) t.getFirstChildWithType(ANTLRParser.BLOCK);
		if (blk == null) {
			return false;
		}
		int n = blk.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST alt = (GrammarAST) blk.getChild(i);
			Tree first = alt.getChild(0);
			if (first == null) {
				continue;
			}
			if (first.getType() == ANTLRParser.ELEMENT_OPTIONS) {
				first = alt.getChild(1);
				if (first == null) {
					continue;
				}
			}
			if (first.getType() == ANTLRParser.RULE_REF && first.getText().equals(ruleName)) {
				return true;
			}
			Tree rref = first.getChild(1);
			if (rref != null && rref.getType() == ANTLRParser.RULE_REF && rref.getText().equals(ruleName)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Walks {@code ruleAST} using the exact structural grammar of
	 * {@code LeftRecursiveRuleWalker.rec_rule}, populating alternative tables.
	 *
	 * @param ruleAST rule root AST to analyze
	 * @return {@code true} when {@code ruleAST} conforms and contains at least one
	 *         binary or suffix left-recursive alternative
	 */
	boolean analyzeRule(GrammarAST ruleAST) {
		if (ruleAST == null || ruleAST.getType() != ANTLRParser.RULE || ruleAST.getChildCount() < 2) {
			return false;
		}
		GrammarAST id = (GrammarAST) ruleAST.getChild(0);
		if (id == null || id.getType() != ANTLRParser.RULE_REF || id.getChildCount() != 0) {
			return false;
		}
		String activeRuleName = id.getText();
		int n = ruleAST.getChildCount();
		int idx = 1;

		if (idx < n && DirectLeftRecursiveAstMatcher.isRuleModifier((GrammarAST) ruleAST.getChild(idx))) {
			idx++;
		}
		if (idx < n && ruleAST.getChild(idx).getType() == ANTLRParser.RETURNS) {
			GrammarAST retNode = (GrammarAST) ruleAST.getChild(idx++);
			if (retNode.getChildCount() != 1 || !DirectLeftRecursiveAstMatcher.isLeafOfType(retNode.getChild(0), ANTLRParser.ARG_ACTION)) {
				return false;
			}
			this.retvals = (GrammarAST) retNode.getChild(0);
		}
		if (idx < n && ruleAST.getChild(idx).getType() == ANTLRParser.LOCALS) {
			GrammarAST locNode = (GrammarAST) ruleAST.getChild(idx++);
			if (locNode.getChildCount() != 1 || !DirectLeftRecursiveAstMatcher.isLeafOfType(locNode.getChild(0), ANTLRParser.ARG_ACTION)) {
				return false;
			}
		}
		while (idx < n) {
			GrammarAST child = (GrammarAST) ruleAST.getChild(idx);
			int t = child.getType();
			if (t == ANTLRParser.OPTIONS) {
				if (child.getChildCount() == 0) {
					return false;
				}
				idx++;
			}
			else if (t == ANTLRParser.AT) {
				if (child.getChildCount() != 2
						|| !DirectLeftRecursiveAstMatcher.isLeafOfType(child.getChild(0), ANTLRParser.ID)
						|| !DirectLeftRecursiveAstMatcher.isLeafOfType(child.getChild(1), ANTLRParser.ACTION)) {
					return false;
				}
				idx++;
			}
			else {
				break;
			}
		}
		if (idx >= n || ruleAST.getChild(idx).getType() != ANTLRParser.BLOCK) {
			return false;
		}
		GrammarAST block = (GrammarAST) ruleAST.getChild(idx++);
		int altCount = block.getChildCount();
		if (altCount == 0) {
			return false;
		}
		this.numAlts = altCount;
		boolean isLeftRec = false;
		for (int i = 0; i < altCount; i++) {
			GrammarAST altNode = (GrammarAST) block.getChild(i);
			if (!(altNode instanceof AltAST)) {
				return false;
			}
			int res = analyzeOuterAlternative((AltAST) altNode, i + 1, activeRuleName);
			if (res < 0) {
				return false;
			}
			if (res > 0) {
				isLeftRec = true;
			}
		}
		return DirectLeftRecursiveAstMatcher.matchExceptionGroup(ruleAST, idx, n) && isLeftRec;
	}

	/**
	 * Classifies one outer alternative: {@code -1} on non-conforming AST shape,
	 * {@code 1} for binary/suffix left-recursive alts, {@code 0} for prefix/other alts.
	 */
	private int analyzeOuterAlternative(AltAST alt, int altNum, String activeRuleName) {
		if (alt.getType() != ANTLRParser.ALT) {
			return -1;
		}
		int n = alt.getChildCount();
		int start = 0;
		if (start < n && alt.getChild(start).getType() == ANTLRParser.ELEMENT_OPTIONS) {
			if (!DirectLeftRecursiveAstMatcher.isElementOptions((GrammarAST) alt.getChild(start))) {
				return -1;
			}
			start++;
		}
		if (start >= n) {
			return -1;
		}
		int lastNonEps = -1;
		for (int i = start; i < n; i++) {
			GrammarAST child = (GrammarAST) alt.getChild(i);
			if (!DirectLeftRecursiveAstMatcher.isElement(child)) {
				return -1;
			}
			if (!DirectLeftRecursiveAstMatcher.isEpsilonElement(child)) {
				lastNonEps = i;
			}
		}
		boolean startsWithRec = DirectLeftRecursiveAstMatcher.isRecurse((GrammarAST) alt.getChild(start), activeRuleName);
		boolean endsWithRec = lastNonEps > start && DirectLeftRecursiveAstMatcher.isRecurse((GrammarAST) alt.getChild(lastNonEps), activeRuleName);
		if (startsWithRec && endsWithRec) {
			setAltAssoc(alt, altNum);
			binaryAlt(alt, altNum);
			return 1;
		}
		if (endsWithRec) {
			setAltAssoc(alt, altNum);
			prefixAlt(alt, altNum);
			return 0;
		}
		if (startsWithRec && n - start >= 2) {
			setAltAssoc(alt, altNum);
			suffixAlt(alt, altNum);
			return 1;
		}
		otherAlt(alt, altNum);
		return 0;
	}

	boolean setAltAssoc(AltAST t, int alt) {
		boolean right = false;
		if (t.getOptions() != null) {
			String a = t.getOptionString("assoc");
			if (a != null) {
				if ("right".equals(a)) {
					right = true;
				}
				else if (!"left".equals(a)) {
					tool.errMgr.grammarError(
						ErrorType.ILLEGAL_OPTION_VALUE, t.g.fileName,
						t.getOptionAST("assoc").getToken(), "assoc", "left");
				}
			}
		}
		Boolean prev = rightAssocByAlt.get(Integer.valueOf(alt));
		if (prev != null && prev.booleanValue() != right) {
			tool.errMgr.toolError(
				ErrorType.INTERNAL_ERROR,
				"all operators of alt " + alt + " of left-recursive rule must have same associativity");
		}
		rightAssocByAlt.put(Integer.valueOf(alt), Boolean.valueOf(right));
		return right;
	}

	void binaryAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST) originalAltTree.dupTree();
		String altLabel = altTree.altLabel != null ? altTree.altLabel.getText() : null;

		String label = null;
		boolean isListLabel = false;
		GrammarAST lrlabel = stripLeftRecursion(altTree);
		if (lrlabel != null) {
			label = lrlabel.getText();
			isListLabel = lrlabel.getParent().getType() == ANTLRParser.PLUS_ASSIGN;
			leftRecursiveRuleRefLabels.add(Tuple.create(lrlabel, altLabel));
		}

		stripAltLabel(altTree);
		int nextPrec = nextPrecedence(alt);
		altTree = addPrecedenceArgToRules(altTree, nextPrec);
		stripAltLabel(altTree);
		String altText = text(altTree).trim();
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, label, altLabel, isListLabel, originalAltTree);
		a.nextPrec = nextPrec;
		binaryAlts.put(Integer.valueOf(alt), a);
	}

	void prefixAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST) originalAltTree.dupTree();
		stripAltLabel(altTree);

		int nextPrec = precedence(alt);
		altTree = addPrecedenceArgToRules(altTree, nextPrec);
		String altText = text(altTree).trim();
		String altLabel = altTree.altLabel != null ? altTree.altLabel.getText() : null;
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, null, altLabel, false, originalAltTree);
		a.nextPrec = nextPrec;
		prefixAndOtherAlts.add(a);
	}

	void suffixAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST) originalAltTree.dupTree();
		String altLabel = altTree.altLabel != null ? altTree.altLabel.getText() : null;

		String label = null;
		boolean isListLabel = false;
		GrammarAST lrlabel = stripLeftRecursion(altTree);
		if (lrlabel != null) {
			label = lrlabel.getText();
			isListLabel = lrlabel.getParent().getType() == ANTLRParser.PLUS_ASSIGN;
			leftRecursiveRuleRefLabels.add(Tuple.create(lrlabel, altLabel));
		}
		stripAltLabel(altTree);
		String altText = text(altTree).trim();
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, label, altLabel, isListLabel, originalAltTree);
		suffixAlts.put(Integer.valueOf(alt), a);
	}

	void otherAlt(AltAST originalAltTree, int alt) {
		AltAST altTree = (AltAST) originalAltTree.dupTree();
		stripAltLabel(altTree);
		String altText = text(altTree);
		String altLabel = altTree.altLabel != null ? altTree.altLabel.getText() : null;
		LeftRecursiveRuleAltInfo a =
			new LeftRecursiveRuleAltInfo(alt, altText, null, altLabel, false, originalAltTree);
		prefixAndOtherAlts.add(a);
	}

	String renderJavaArtificialOpPrecRule() {
		StringBuilder sb = new StringBuilder(256);
		sb.append(ruleName);
		if (retvals != null) {
			sb.append(" returns [").append(retvals).append(']');
		}
		sb.append("\n    :   ( {} ");
		for (int i = 0, n = prefixAndOtherAlts.size(); i < n; i++) {
			if (i > 0) {
				sb.append("\n        | ");
			}
			sb.append(prefixAndOtherAlts.get(i).altText).append(' ');
		}
		sb.append("\n        )\n        (\n          ");
		LinkedHashMap<Integer, LeftRecursiveRuleAltInfo> opPrecRuleAlts =
			new LinkedHashMap<Integer, LeftRecursiveRuleAltInfo>(
				binaryAlts.size() + ternaryAlts.size() + suffixAlts.size() + 4);
		opPrecRuleAlts.putAll(binaryAlts);
		opPrecRuleAlts.putAll(ternaryAlts);
		opPrecRuleAlts.putAll(suffixAlts);
		boolean first = true;
		for (Map.Entry<Integer, LeftRecursiveRuleAltInfo> entry : opPrecRuleAlts.entrySet()) {
			if (!first) {
				sb.append("\n        | ");
			}
			first = false;
			int opPrec = precedence(entry.getKey().intValue());
			sb.append("{_prec(").append(opPrec).append(")}?<")
				.append(LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME).append('=').append(opPrec)
				.append("> ").append(entry.getValue().altText);
		}
		sb.append("\n        )*\n    ;");
		String rendered = sb.toString();
		if (tool.log) {
			tool.log("left-recursion", rendered);
		}
		return rendered;
	}

	AltAST addPrecedenceArgToRules(AltAST t, int prec) {
		if (t == null) {
			return null;
		}
		List<GrammarAST> outerAltRuleRefs = t.getNodesWithTypePreorderDFS(IntervalSet.of(ANTLRParser.RULE_REF));
		if (outerAltRuleRefs.isEmpty()) {
			return t;
		}
		GrammarAST rightmostRef = outerAltRuleRefs.get(outerAltRuleRefs.size() - 1);
		if (rightmostRef.getText().equals(ruleName)) {
			GrammarAST dummyValueNode = new GrammarAST(new CommonToken(ANTLRParser.INT, Integer.toString(prec)));
			((RuleRefAST) rightmostRef).setOption(LeftRecursiveRuleTransformer.PRECEDENCE_OPTION_NAME, dummyValueNode);
		}
		return t;
	}

	GrammarAST stripLeftRecursion(GrammarAST altAST) {
		GrammarAST lrlabel = null;
		GrammarAST first = (GrammarAST) altAST.getChild(0);
		int leftRecurRuleIndex = 0;
		if (first.getType() == ANTLRParser.ELEMENT_OPTIONS) {
			first = (GrammarAST) altAST.getChild(1);
			leftRecurRuleIndex = 1;
		}
		Tree rref = first.getChild(1);
		if ((first.getType() == ANTLRParser.RULE_REF && first.getText().equals(ruleName))
				|| (rref != null && rref.getType() == ANTLRParser.RULE_REF && rref.getText().equals(ruleName))) {
			if (first.getType() == ANTLRParser.ASSIGN || first.getType() == ANTLRParser.PLUS_ASSIGN) {
				lrlabel = (GrammarAST) first.getChild(0);
			}
			altAST.deleteChild(leftRecurRuleIndex);
			GrammarAST newFirstChild = (GrammarAST) altAST.getChild(leftRecurRuleIndex);
			altAST.setTokenStartIndex(newFirstChild.getTokenStartIndex());
		}
		return lrlabel;
	}

	void stripAltLabel(GrammarAST altAST) {
		int start = altAST.getTokenStartIndex();
		int stop = altAST.getTokenStopIndex();
		if (start < 0 || stop < start) {
			return;
		}
		for (int i = stop; i >= start; i--) {
			if (tokenStream.get(i).getType() == ANTLRParser.POUND) {
				altAST.setTokenStopIndex(i - 1);
				return;
			}
		}
	}

	String text(GrammarAST t) {
		if (t == null) {
			return "";
		}
		int tokenStartIndex = t.getTokenStartIndex();
		int tokenStopIndex = t.getTokenStopIndex();
		if (tokenStartIndex < 0 || tokenStopIndex < tokenStartIndex) {
			StringBuilder sb = new StringBuilder(64);
			renderSynthesizedAst(t, sb);
			return sb.toString();
		}

		IntervalSet ignore = new IntervalSet();
		IntervalSet noOptions = new IntervalSet();
		int span = tokenStopIndex - tokenStartIndex + 1;
		GrammarAST[] byTokenIdx = (span > 0 && span <= 4096) ? new GrammarAST[span] : null;
		Map<Integer, GrammarAST> byTokenMap = byTokenIdx == null ? new HashMap<Integer, GrammarAST>() : null;
		indexAltSubtree(t, tokenStartIndex, span, byTokenIdx, byTokenMap, ignore, noOptions);

		StringBuilder buf = new StringBuilder();
		StringBuilder elementOptions = new StringBuilder();
		int i = tokenStartIndex;
		while (i <= tokenStopIndex) {
			if (ignore.contains(i)) {
				i++;
				continue;
			}
			Token tok = tokenStream.get(i);
			elementOptions.setLength(0);
			if (!noOptions.contains(i)) {
				int tokIdx = tok.getTokenIndex();
				GrammarAST node;
				if (byTokenIdx != null) {
					int rel = tokIdx - tokenStartIndex;
					node = (rel >= 0 && rel < span) ? byTokenIdx[rel] : t.getNodeWithTokenIndex(tokIdx);
				}
				else {
					node = byTokenMap.get(Integer.valueOf(tokIdx));
				}
				int tokType = tok.getType();
				if (node != null && (tokType == ANTLRParser.TOKEN_REF
						|| tokType == ANTLRParser.STRING_LITERAL
						|| tokType == ANTLRParser.RULE_REF)) {
					elementOptions.append("tokenIndex=").append(tokIdx);
				}
				if (node instanceof GrammarASTWithOptions) {
					for (Map.Entry<String, GrammarAST> entry : ((GrammarASTWithOptions) node).getOptions().entrySet()) {
						if (elementOptions.length() > 0) {
							elementOptions.append(',');
						}
						elementOptions.append(entry.getKey()).append('=').append(entry.getValue().getText());
					}
				}
			}

			buf.append(tok.getText());
			i++;

			if (tok.getType() == ANTLRParser.RULE_REF && i <= tokenStopIndex
					&& tokenStream.get(i).getType() == ANTLRParser.ARG_ACTION) {
				buf.append('[').append(tokenStream.get(i).getText()).append(']');
				i++;
			}
			if (elementOptions.length() > 0) {
				buf.append('<').append(elementOptions).append('>');
			}
		}
		return buf.toString();
	}

	int precedence(int alt) {
		return numAlts - alt + 1;
	}

	int nextPrecedence(int alt) {
		int p = precedence(alt);
		Boolean right = rightAssocByAlt.get(Integer.valueOf(alt));
		return (right != null && right.booleanValue()) ? p : (p + 1);
	}

	private static void indexAltSubtree(GrammarAST node,
										int baseIndex,
										int span,
										GrammarAST[] byTokenIdx,
										Map<Integer, GrammarAST> byTokenMap,
										IntervalSet ignore,
										IntervalSet noOptions)
	{
		Token tok = node.getToken();
		if (tok != null) {
			int idx = tok.getTokenIndex();
			if (byTokenIdx != null) {
				int rel = idx - baseIndex;
				if (rel >= 0 && rel < span && byTokenIdx[rel] == null) {
					byTokenIdx[rel] = node;
				}
			}
			else {
				Integer key = Integer.valueOf(idx);
				if (!byTokenMap.containsKey(key)) {
					byTokenMap.put(key, node);
				}
			}
		}
		int type = node.getType();
		if (type == ANTLRParser.ELEMENT_OPTIONS) {
			ignore.add(node.getTokenStartIndex(), node.getTokenStopIndex());
		}
		else if ((type == ANTLRParser.ASSIGN || type == ANTLRParser.PLUS_ASSIGN) && node.getChildCount() > 0) {
			noOptions.add(node.getChild(0).getTokenStartIndex());
		}
		int n = node.getChildCount();
		for (int c = 0; c < n; c++) {
			indexAltSubtree((GrammarAST) node.getChild(c), baseIndex, span, byTokenIdx, byTokenMap, ignore, noOptions);
		}
	}

	private static void renderSynthesizedAst(GrammarAST node, StringBuilder sb) {
		if (node == null) {
			return;
		}
		int t = node.getType();
		switch (t) {
			case ANTLRParser.EPSILON:
				return;
			case ANTLRParser.ALT:
				renderSynthesizedAlt(node, sb);
				return;
			case ANTLRParser.BLOCK:
				renderSynthesizedBlock(node, sb);
				return;
			case ANTLRParser.OPTIONAL:
			case ANTLRParser.CLOSURE:
			case ANTLRParser.POSITIVE_CLOSURE:
				if (node.getChildCount() > 0) {
					renderSynthesizedAst((GrammarAST) node.getChild(0), sb);
				}
				sb.append(t == ANTLRParser.OPTIONAL ? '?' : (t == ANTLRParser.CLOSURE ? '*' : '+'));
				if (node instanceof QuantifierAST && !((QuantifierAST) node).isGreedy()) {
					sb.append('?');
				}
				return;
			case ANTLRParser.NOT:
				sb.append('~');
				if (node.getChildCount() > 0) {
					renderSynthesizedAst((GrammarAST) node.getChild(0), sb);
				}
				return;
			case ANTLRParser.ASSIGN:
			case ANTLRParser.PLUS_ASSIGN:
				if (node.getChildCount() == 2) {
					sb.append(node.getChild(0).getText()).append(t == ANTLRParser.ASSIGN ? '=' : "+=");
					renderSynthesizedAst((GrammarAST) node.getChild(1), sb);
				}
				return;
			case ANTLRParser.SET:
				renderSynthesizedSet(node, sb);
				return;
			case ANTLRParser.RULE_REF:
			case ANTLRParser.TOKEN_REF:
			case ANTLRParser.STRING_LITERAL:
			case ANTLRParser.WILDCARD:
				renderSynthesizedAtom(node, t, sb);
				return;
			case ANTLRParser.ACTION:
			case ANTLRParser.SEMPRED:
				sb.append(node.getText());
				if (t == ANTLRParser.SEMPRED) {
					sb.append('?');
				}
				return;
			default:
				if (node.getText() != null) {
					sb.append(node.getText());
				}
				return;
		}
	}

	private static void renderSynthesizedAlt(GrammarAST node, StringBuilder sb) {
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null || c.getType() == ANTLRParser.ELEMENT_OPTIONS || c.getType() == ANTLRParser.EPSILON) {
				continue;
			}
			if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ' && sb.charAt(sb.length() - 1) != '(') {
				sb.append(' ');
			}
			renderSynthesizedAst(c, sb);
		}
	}

	private static void renderSynthesizedBlock(GrammarAST node, StringBuilder sb) {
		sb.append('(');
		boolean firstAlt = true;
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			GrammarAST c = (GrammarAST) node.getChild(i);
			if (c == null || c.getType() == ANTLRParser.OPTIONS) {
				continue;
			}
			if (!firstAlt) {
				sb.append(" | ");
			}
			firstAlt = false;
			renderSynthesizedAst(c, sb);
		}
		sb.append(')');
	}

	private static void renderSynthesizedSet(GrammarAST node, StringBuilder sb) {
		sb.append('(');
		for (int i = 0, n = node.getChildCount(); i < n; i++) {
			if (i > 0) {
				sb.append(" | ");
			}
			renderSynthesizedAst((GrammarAST) node.getChild(i), sb);
		}
		sb.append(')');
	}

	private static void renderSynthesizedAtom(GrammarAST node, int t, StringBuilder sb) {
		sb.append(node.getText());
		if (t == ANTLRParser.RULE_REF) {
			GrammarAST arg = (GrammarAST) node.getFirstChildWithType(ANTLRParser.ARG_ACTION);
			if (arg != null) {
				sb.append('[').append(arg.getText()).append(']');
			}
		}
		if (node instanceof GrammarASTWithOptions) {
			Map<String, GrammarAST> opts = ((GrammarASTWithOptions) node).getOptions();
			if (opts != null && !opts.isEmpty()) {
				sb.append('<');
				boolean first = true;
				for (Map.Entry<String, GrammarAST> e : opts.entrySet()) {
					if (!first) {
						sb.append(',');
					}
					first = false;
					sb.append(e.getKey());
					if (e.getValue() != null) {
						sb.append('=').append(e.getValue().getText());
					}
				}
				sb.append('>');
			}
		}
	}
}
