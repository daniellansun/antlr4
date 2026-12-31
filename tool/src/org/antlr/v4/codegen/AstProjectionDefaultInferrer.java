/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.AstProjectionValidator.AstField;
import org.antlr.v4.codegen.AstProjectionValidator.AstModel;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Package-private Layer-1 element extractor and default field inferrer for
 * {@link AstProjectionValidator} ({@code NG9}).
 *
 * <p>Enforces hard per-alternative ({@value #MAX_RAW_ELEMS_PER_ALT}) and
 * cumulative grammar-wide ({@value #MAX_TOTAL_RAW_ELEMS}) expansion caps while
 * flattening {@code inline}d rules so exponential acyclic DAGs cannot exhaust
 * tool memory, and computes disambiguated occurrence/tail-binding metadata for
 * optional-before-required same-type siblings.</p>
 *
 * @since 4.13.2.25
 */
final class AstProjectionDefaultInferrer {

	static final int MAX_RAW_ELEMS_PER_ALT = 256;
	static final int MAX_TOTAL_RAW_ELEMS = 8_192;
	static final int MAX_AST_EXPANSION_VISITS = 65_536;

	private AstProjectionDefaultInferrer() {
	}

	static final class RawElem {
		final String label;
		final String symbolName;
		final boolean isRule;
		final int ruleIndex;
		final int tokenType;
		final boolean repeated;
		final boolean optional;

		RawElem(String label,
				String symbolName,
				boolean isRule,
				int ruleIndex,
				int tokenType,
				boolean repeated,
				boolean optional)
		{
			this.label = label;
			this.symbolName = symbolName;
			this.isRule = isRule;
			this.ruleIndex = ruleIndex;
			this.tokenType = tokenType;
			this.repeated = repeated;
			this.optional = optional;
		}

		boolean sameTarget(RawElem other) {
			return this.isRule == other.isRule
				&& this.ruleIndex == other.ruleIndex
				&& this.tokenType == other.tokenType;
		}
	}

	static List<RawElem> extractRawElements(Grammar g,
											AltAST altAst,
											AstProjectionSpecParser.AstSpec spec,
											AstModel model,
											int[] totalRawElems)
	{
		List<RawElem> out = new ArrayList<RawElem>();
		if (altAst == null) {
			return out;
		}
		if (!collectElementsFromAst(g, altAst, false, false, null, spec, model, out, totalRawElems)) {
			return null;
		}
		return out;
	}

	private static boolean collectElementsFromAst(Grammar g,
												  GrammarAST node,
												  boolean inRepeat,
												  boolean inOptional,
												  String pendingLabel,
												  AstProjectionSpecParser.AstSpec spec,
												  AstModel model,
												  List<RawElem> out,
												  int[] totalRawElems)
	{
		if (node == null) {
			return true;
		}
		if (totalRawElems.length > 1 && ++totalRawElems[1] > MAX_AST_EXPANSION_VISITS) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"AST projection expansion exceeded cap of " + MAX_AST_EXPANSION_VISITS + " AST node visits");
			return false;
		}
		int t = node.getType();
		if (t == ANTLRParser.CLOSURE || t == ANTLRParser.POSITIVE_CLOSURE) {
			for (int i = 0; i < node.getChildCount(); i++) {
				if (!collectElementsFromAst(g, (GrammarAST) node.getChild(i), true, inOptional, pendingLabel,
						spec, model, out, totalRawElems)) {
					return false;
				}
			}
			return true;
		}
		if (t == ANTLRParser.OPTIONAL) {
			for (int i = 0; i < node.getChildCount(); i++) {
				if (!collectElementsFromAst(g, (GrammarAST) node.getChild(i), inRepeat, true, pendingLabel,
						spec, model, out, totalRawElems)) {
					return false;
				}
			}
			return true;
		}
		if (t == ANTLRParser.NOT) {
			return true;
		}
		if (t == ANTLRParser.SET) {
			boolean setOpt = inOptional || node.getChildCount() > 1;
			for (int i = 0; i < node.getChildCount(); i++) {
				if (!collectElementsFromAst(g, (GrammarAST) node.getChild(i), inRepeat, setOpt, pendingLabel,
						spec, model, out, totalRawElems)) {
					return false;
				}
			}
			return true;
		}
		if (t == ANTLRParser.BLOCK && hasMultipleAlts(node)) {
			for (int i = 0; i < node.getChildCount(); i++) {
				if (!collectElementsFromAst(g, (GrammarAST) node.getChild(i), inRepeat, true, pendingLabel,
						spec, model, out, totalRawElems)) {
					return false;
				}
			}
			return true;
		}
		if (t == ANTLRParser.ASSIGN || t == ANTLRParser.PLUS_ASSIGN) {
			if (node.getChildCount() >= 2) {
				String lbl = node.getChild(0).getText();
				boolean plus = t == ANTLRParser.PLUS_ASSIGN;
				return collectElementsFromAst(g, (GrammarAST) node.getChild(1), inRepeat || plus, inOptional, lbl,
					spec, model, out, totalRawElems);
			}
			return true;
		}
		if (t == ANTLRParser.RULE_REF) {
			String rName = node.getText();
			Rule target = g.getRule(rName);
			if (target == null || spec.prunedSymbols.contains(rName)) {
				return true;
			}
			if (model.inlinedRuleIndices.contains(Integer.valueOf(target.index))) {
				List<AltAST> subAlts = collectOuterAltAsts(target);
				boolean subOpt = inOptional || subAlts.size() > 1;
				for (int i = 0, n = subAlts.size(); i < n; i++) {
					if (!collectElementsFromAst(g, subAlts.get(i), inRepeat, subOpt, pendingLabel,
							spec, model, out, totalRawElems)) {
						return false;
					}
				}
				return true;
			}
			return addRawElem(g, out, totalRawElems,
				new RawElem(pendingLabel, rName, true, target.index, Token.INVALID_TYPE, inRepeat, inOptional));
		}
		if (t == ANTLRParser.TOKEN_REF || t == ANTLRParser.STRING_LITERAL) {
			String txt = node.getText();
			if ("EOF".equals(txt)) {
				return true;
			}
			int tokType = g.getTokenType(txt);
			if (tokType < Token.MIN_USER_TOKEN_TYPE || model.prunedTokenTypes.contains(Integer.valueOf(tokType))) {
				return true;
			}
			boolean isLit = t == ANTLRParser.STRING_LITERAL;
			boolean keepLit = pendingLabel != null || spec.keptAsString.contains(txt);
			if (isLit && !keepLit) {
				return true;
			}
			return addRawElem(g, out, totalRawElems,
				new RawElem(pendingLabel, txt, false, -1, tokType, inRepeat, inOptional));
		}
		for (int i = 0; i < node.getChildCount(); i++) {
			if (!collectElementsFromAst(g, (GrammarAST) node.getChild(i), inRepeat, inOptional, pendingLabel,
					spec, model, out, totalRawElems)) {
				return false;
			}
		}
		return true;
	}

	private static boolean hasMultipleAlts(GrammarAST blockNode) {
		int alts = 0;
		for (int i = 0, n = blockNode.getChildCount(); i < n; i++) {
			if (blockNode.getChild(i).getType() == ANTLRParser.ALT && ++alts > 1) {
				return true;
			}
		}
		return false;
	}

	private static boolean addRawElem(Grammar g, List<RawElem> out, int[] totalRawElems, RawElem elem) {
		if (out.size() >= MAX_RAW_ELEMS_PER_ALT) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"AST projection alternative expansion exceeded cap of " + MAX_RAW_ELEMS_PER_ALT + " elements");
			return false;
		}
		if (++totalRawElems[0] > MAX_TOTAL_RAW_ELEMS) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"AST projection cumulative element expansion exceeded cap of " + MAX_TOTAL_RAW_ELEMS + " elements");
			return false;
		}
		out.add(elem);
		return true;
	}

	static List<AstField> resolveDefaultFields(Grammar g,
											   List<RawElem> rawElems,
											   Map<String, String> ruleToAstClass)
	{
		Map<String, Integer> totalByBase = new HashMap<String, Integer>();
		for (RawElem e : rawElems) {
			String base = baseFieldName(e);
			Integer prev = totalByBase.get(base);
			totalByBase.put(base, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
		}
		Map<String, Integer> seenByBase = new HashMap<String, Integer>();
		List<AstField> fields = new ArrayList<AstField>();
		Set<String> usedFieldNames = new HashSet<String>();

		for (int i = 0, n = rawElems.size(); i < n; i++) {
			RawElem e = rawElems.get(i);
			String base = baseFieldName(e);
			int count = totalByBase.get(base).intValue();
			Integer prev = seenByBase.get(base);
			int idx = prev == null ? 0 : prev.intValue();
			seenByBase.put(base, Integer.valueOf(idx + 1));

			String fname = (e.label == null && count > 1 && !e.repeated) ? (base + idx) : base;
			if (!AstProjectionValidator.isValidJavaFieldIdentifier(fname)) {
				fname = "f_" + sanitizeIdent(fname) + "_" + fields.size();
			}
			while (usedFieldNames.contains(fname)
					|| AstProjectionValidator.RESERVED_MEMBERS.contains(fname)
					|| AstProjectionValidator.JAVA_KEYWORDS.contains(fname)) {
				fname = fname + "_" + fields.size();
			}
			usedFieldNames.add(fname);

			String elemType = e.isRule
				? ruleToAstClass.get(g.getRule(e.ruleIndex).name)
				: "String";
			if (elemType == null) {
				elemType = "Node";
			}
			String javaType = e.repeated ? ("List<" + elemType + ">") : elemType;
			fields.add(buildBoundField(
				rawElems, e, fname, javaType, elemType, e.repeated, e.optional && !e.repeated,
				e.isRule ? null : "String"));
		}
		return fields;
	}

	/**
	 * Computes exact positional / optional-aware sibling binding metadata for
	 * {@code target} within {@code rawElems}.
	 */
	static AstField buildBoundField(List<RawElem> rawElems,
									RawElem target,
									String fieldName,
									String javaType,
									String elemJavaType,
									boolean isList,
									boolean nullable,
									String tokenTextType)
	{
		int occ = 0;
		int optBefore = 0;
		int reqAfter = 0;
		boolean passed = false;
		for (int i = 0, n = rawElems.size(); i < n; i++) {
			RawElem e = rawElems.get(i);
			if (e == target) {
				passed = true;
				continue;
			}
			if (!e.sameTarget(target)) {
				continue;
			}
			if (!passed) {
				occ++;
				if (e.optional || e.repeated) {
					optBefore++;
				}
			}
			else if (!e.optional && !e.repeated) {
				reqAfter++;
			}
		}
		boolean bindFromEnd = !isList && !nullable && optBefore > 0;
		int minRequiredAfter = (!isList && (nullable || bindFromEnd)) ? reqAfter : 0;
		return new AstField(
			fieldName, javaType, elemJavaType, isList, nullable,
			target.isRule, target.ruleIndex, target.tokenType, tokenTextType,
			occ, bindFromEnd, minRequiredAfter);
	}

	static List<AltAST> collectOuterAltAsts(Rule r) {
		List<AltAST> list = new ArrayList<AltAST>();
		if (r instanceof LeftRecursiveRule) {
			LeftRecursiveRule lr = (LeftRecursiveRule) r;
			if (lr.getOriginalAST() != null) {
				GrammarAST block = (GrammarAST) lr.getOriginalAST().getFirstChildWithType(ANTLRParser.BLOCK);
				if (block != null) {
					for (int i = 0; i < block.getChildCount(); i++) {
						if (block.getChild(i) instanceof AltAST) {
							list.add((AltAST) block.getChild(i));
						}
					}
					if (!list.isEmpty()) {
						return list;
					}
				}
			}
		}
		if (r.alt != null) {
			for (int a = 1; a <= r.numberOfAlts && a < r.alt.length; a++) {
				if (r.alt[a] != null && r.alt[a].ast != null) {
					list.add(r.alt[a].ast);
				}
			}
		}
		return list;
	}

	static RawElem findMatchingRawElem(List<RawElem> rawElems, String src) {
		for (RawElem e : rawElems) {
			if (src.equals(e.label)) {
				return e;
			}
		}
		// Check ASCII positional suffix e.g. expr0, expr1
		int digitStart = src.length();
		while (digitStart > 0 && isAsciiDigit(src.charAt(digitStart - 1))) {
			digitStart--;
		}
		if (digitStart > 0 && digitStart < src.length()) {
			String prefix = src.substring(0, digitStart);
			try {
				int wantIdx = Integer.parseInt(src.substring(digitStart));
				int seen = 0;
				for (RawElem e : rawElems) {
					if (prefix.equals(e.symbolName) || prefix.equalsIgnoreCase(baseFieldName(e))) {
						if (seen == wantIdx) {
							return e;
						}
						seen++;
					}
				}
			}
			catch (NumberFormatException ignored) {
				// Overflowed numeric suffix does not match any positional index.
			}
		}
		for (RawElem e : rawElems) {
			if (src.equals(e.symbolName)) {
				return e;
			}
		}
		return null;
	}

	private static boolean isAsciiDigit(char c) {
		return c >= '0' && c <= '9';
	}

	static String baseFieldName(RawElem e) {
		if (e.label != null && !e.label.isEmpty()) {
			return e.label;
		}
		if (e.isRule) {
			return e.symbolName;
		}
		String clean = sanitizeIdent(e.symbolName);
		return clean.isEmpty() ? "tok" : clean.toLowerCase(Locale.ROOT);
	}

	static String sanitizeIdent(String raw) {
		StringBuilder sb = new StringBuilder(raw.length());
		for (int i = 0; i < raw.length(); i++) {
			char c = raw.charAt(i);
			if (Character.isJavaIdentifierPart(c)) {
				sb.append(c);
			}
		}
		return sb.toString();
	}
}
