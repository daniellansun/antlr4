/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.AstProjectionDefaultInferrer.RawElem;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validates and resolves Layer 1 (zero-spec convention) and Layer 2 (companion
 * {@code .ast} overrides) into a strongly-typed immutable {@link AstModel} for
 * pure Java 8 typed AST projection ({@code NG9}).
 *
 * <p>Performs iterative {@code inline} cycle detection, Java identifier/keyword
 * validation, reserved-member and case-folding collision checks, closed
 * rule-vs-token type checking, and deterministic positional/list child
 * binding (including left-recursive rules and optional-before-required same-type
 * siblings).</p>
 *
 * @since 4.13.2.25
 */
final class AstProjectionValidator {

	static final Set<String> JAVA_KEYWORDS = new HashSet<String>(Arrays.asList(
		"abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
		"continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
		"for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
		"new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
		"super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
		"volatile", "while", "true", "false", "null", "var", "record", "sealed", "permits", "yield"
	));

	static final Set<String> RESERVED_MEMBERS = new HashSet<String>(Arrays.asList(
		"getKind", "startTokenIndex", "stopTokenIndex", "equals", "hashCode", "toString",
		"getClass", "notify", "notifyAll", "wait", "clone", "finalize"
	));

	private static final Set<String> BUILTIN_VALUE_TYPES = new HashSet<String>(Arrays.asList(
		"String", "int", "long", "boolean", "Token"
	));

	private AstProjectionValidator() {
	}

	static final class AstModel {
		final String grammarName;
		final String astClassName;
		final String projectorClassName;
		final String parserClassName;
		final List<AstRuleType> ruleTypes = new ArrayList<AstRuleType>();
		final Map<Integer, AstRuleType> ruleByIndex = new LinkedHashMap<Integer, AstRuleType>();
		final Set<Integer> inlinedRuleIndices = new HashSet<Integer>();
		final Set<Integer> prunedTokenTypes = new HashSet<Integer>();
		int nextKindId = 1;

		AstModel(Grammar g) {
			this.grammarName = g.name;
			this.astClassName = g.name + "Ast";
			this.projectorClassName = g.name + "AstProjector";
			this.parserClassName = g.getRecognizerName();
		}
	}

	static final class AstRuleType {
		final int ruleIndex;
		final String ruleName;
		final String baseClassName;
		final String errorClassName;
		final int errorKindId;
		final boolean sealed;
		final List<AstVariant> variants = new ArrayList<AstVariant>();

		AstRuleType(int ruleIndex, String ruleName, String baseClassName, String errorClassName, int errorKindId, boolean sealed) {
			this.ruleIndex = ruleIndex;
			this.ruleName = ruleName;
			this.baseClassName = baseClassName;
			this.errorClassName = errorClassName;
			this.errorKindId = errorKindId;
			this.sealed = sealed;
		}
	}

	static final class AstVariant {
		final int altNumber;
		final String altLabel;
		final String className;
		final int kindId;
		final boolean passThrough;
		final int passThroughRuleIndex;
		final List<AstField> fields;

		AstVariant(int altNumber, String altLabel, String className, int kindId,
				   boolean passThrough, int passThroughRuleIndex, List<AstField> fields)
		{
			this.altNumber = altNumber;
			this.altLabel = altLabel;
			this.className = className;
			this.kindId = kindId;
			this.passThrough = passThrough;
			this.passThroughRuleIndex = passThroughRuleIndex;
			this.fields = fields;
		}
	}

	static final class AstField {
		final String name;
		final String javaType;
		final String elemJavaType;
		final boolean isList;
		final boolean nullable;
		final boolean isRule;
		final int targetRuleIndex;
		final int targetTokenType;
		final String tokenTextType; // "String", "int", "long", "boolean", "Token", or null for rule
		final int matchOccurrence; // 0-based among matching children of same rule/token
		final boolean bindFromEnd;
		final int minRequiredAfter;

		AstField(String name, String javaType, String elemJavaType, boolean isList, boolean nullable,
				 boolean isRule, int targetRuleIndex, int targetTokenType, String tokenTextType,
				 int matchOccurrence, boolean bindFromEnd, int minRequiredAfter)
		{
			this.name = name;
			this.javaType = javaType;
			this.elemJavaType = elemJavaType;
			this.isList = isList;
			this.nullable = nullable;
			this.isRule = isRule;
			this.targetRuleIndex = targetRuleIndex;
			this.targetTokenType = targetTokenType;
			this.tokenTextType = tokenTextType;
			this.matchOccurrence = matchOccurrence;
			this.bindFromEnd = bindFromEnd;
			this.minRequiredAfter = minRequiredAfter;
		}
	}

	static AstModel buildAndValidate(Grammar g, AstProjectionSpecParser.AstSpec spec) {
		AstModel model = new AstModel(g);
		AstProjectionSpecParser.AstSpec effective = spec != null ? spec : new AstProjectionSpecParser.AstSpec();

		if (!validateDirectives(g, effective, model)) {
			return null;
		}

		// Index explicit node declarations by (ruleName, altLabel), rejecting duplicates & inlined targets.
		Map<String, AstProjectionSpecParser.NodeDecl> explicitNodes =
			new LinkedHashMap<String, AstProjectionSpecParser.NodeDecl>();
		Map<String, Set<String>> ruleToDeclaredVariants = new HashMap<String, Set<String>>();
		for (AstProjectionSpecParser.NodeDecl nd : effective.nodeDecls) {
			Rule r = g.getRule(nd.ruleName);
			if (r == null) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec node '" + nd.astName + "' references unknown rule '" + nd.ruleName + "'");
				return null;
			}
			if (model.inlinedRuleIndices.contains(Integer.valueOf(r.index))) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec node '" + nd.astName + "' cannot target inlined rule '" + nd.ruleName + "'");
				return null;
			}
			if (nd.altLabel != null && resolveAltNumber(r, nd.altLabel) <= 0) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec node '" + nd.astName + "' references unknown alt label '#" + nd.altLabel
						+ "' in rule '" + nd.ruleName + "'");
				return null;
			}
			String key = nd.ruleName + "#" + (nd.altLabel != null ? nd.altLabel : "");
			if (explicitNodes.containsKey(key)) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"Duplicate AST spec node declaration for '" + key + "'");
				return null;
			}
			explicitNodes.put(key, nd);
		}

		// Allocate base types for all non-inlined rules and validate all explicit node names up front.
		Set<String> usedLowerClassNames = new HashSet<String>();
		usedLowerClassNames.add("node");
		Map<String, String> ruleToAstClass = new HashMap<String, String>();
		for (Rule r : g.rules.values()) {
			if (model.inlinedRuleIndices.contains(Integer.valueOf(r.index))) {
				continue;
			}
			String baseName = capitalize(r.name) + "Ast";
			String errName = "Error" + capitalize(r.name);
			if (!validateClassName(g, baseName, usedLowerClassNames)
				|| !validateClassName(g, errName, usedLowerClassNames)) {
				return null;
			}
			boolean sealed = effective.sealedRules.contains(r.name);
			AstRuleType rt = new AstRuleType(r.index, r.name, baseName, errName, model.nextKindId++, sealed);
			model.ruleTypes.add(rt);
			model.ruleByIndex.put(Integer.valueOf(r.index), rt);
			ruleToAstClass.put(r.name, baseName);
		}

		Set<String> validDeclaredTypes = new HashSet<String>(ruleToAstClass.values());
		validDeclaredTypes.add("Node");
		for (AstProjectionSpecParser.NodeDecl nd : effective.nodeDecls) {
			if (!validateClassName(g, nd.astName, usedLowerClassNames)) {
				return null;
			}
			validDeclaredTypes.add(nd.astName);
			Set<String> rVars = ruleToDeclaredVariants.get(nd.ruleName);
			if (rVars == null) {
				rVars = new HashSet<String>();
				ruleToDeclaredVariants.put(nd.ruleName, rVars);
			}
			rVars.add(nd.astName);
		}

		int[] totalRawElems = new int[2];
		for (AstRuleType rt : model.ruleTypes) {
			if (!buildRuleVariants(
					g, rt, effective, model, explicitNodes, usedLowerClassNames,
					ruleToAstClass, ruleToDeclaredVariants, validDeclaredTypes, totalRawElems)) {
				return null;
			}
		}

		return model;
	}

	private static boolean validateDirectives(Grammar g,
											  AstProjectionSpecParser.AstSpec effective,
											  AstModel model)
	{
		for (String sym : effective.prunedSymbols) {
			int tt = g.getTokenType(sym);
			if (tt != Token.INVALID_TYPE) {
				model.prunedTokenTypes.add(Integer.valueOf(tt));
			}
			else if (g.getRule(sym) == null) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec prune references unknown symbol '" + sym + "'");
				return false;
			}
		}
		for (String rName : effective.inlinedRules) {
			Rule r = g.getRule(rName);
			if (r == null) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec inline references unknown rule '" + rName + "'");
				return false;
			}
			model.inlinedRuleIndices.add(Integer.valueOf(r.index));
		}
		if (!validateNoInlineCycles(g, effective.inlinedRules)) {
			return false;
		}
		for (String sealedRule : effective.sealedRules) {
			if (g.getRule(sealedRule) == null) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec sealed references unknown rule '" + sealedRule + "'");
				return false;
			}
		}
		return true;
	}

	private static boolean buildRuleVariants(Grammar g,
											 AstRuleType rt,
											 AstProjectionSpecParser.AstSpec effective,
											 AstModel model,
											 Map<String, AstProjectionSpecParser.NodeDecl> explicitNodes,
											 Set<String> usedLowerClassNames,
											 Map<String, String> ruleToAstClass,
											 Map<String, Set<String>> ruleToDeclaredVariants,
											 Set<String> validDeclaredTypes,
											 int[] totalRawElems)
	{
		Rule r = g.getRule(rt.ruleIndex);
		Map<Integer, String> altNumToLabel = buildAltNumToLabel(r);
		int numAlts = r instanceof LeftRecursiveRule
			? ((LeftRecursiveRule) r).getOriginalNumberOfAlts()
			: r.numberOfAlts;
		List<AltAST> altAsts = AstProjectionDefaultInferrer.collectOuterAltAsts(r);

		for (int alt = 1; alt <= numAlts; alt++) {
			String altLabel = altNumToLabel.get(Integer.valueOf(alt));
			AstProjectionSpecParser.NodeDecl decl = explicitNodes.get(r.name + "#" + (altLabel != null ? altLabel : ""));
			if (decl == null && numAlts == 1 && altLabel == null) {
				decl = explicitNodes.get(r.name + "#");
			}
			AltAST altAst = alt - 1 < altAsts.size() ? altAsts.get(alt - 1) : null;
			List<RawElem> rawElems = AstProjectionDefaultInferrer.extractRawElements(
				g, altAst, effective, model, totalRawElems);
			if (rawElems == null) {
				return false;
			}

			// Unlabeled pass-through lifting: single surviving same-rule ref with no custom decl.
			if (decl == null && altLabel == null && numAlts > 1 && rawElems.size() == 1
				&& rawElems.get(0).isRule && !rawElems.get(0).repeated && !rawElems.get(0).optional
				&& rawElems.get(0).ruleIndex == r.index) {
				rt.variants.add(new AstVariant(alt, null, null, 0, true, r.index, Collections.<AstField>emptyList()));
				continue;
			}

			String varName;
			if (decl != null) {
				varName = decl.astName;
			}
			else {
				varName = altLabel != null
					? capitalize(altLabel)
					: (numAlts == 1 ? capitalize(r.name) + "Node" : capitalize(r.name) + "Alt" + alt);
				if (!validateClassName(g, varName, usedLowerClassNames)) {
					return false;
				}
			}

			List<AstField> fields = decl != null
				? resolveExplicitFields(g, decl, rawElems, ruleToAstClass, ruleToDeclaredVariants, validDeclaredTypes)
				: AstProjectionDefaultInferrer.resolveDefaultFields(g, rawElems, ruleToAstClass);
			if (fields == null) {
				return false;
			}
			rt.variants.add(new AstVariant(alt, altLabel, varName, model.nextKindId++, false, -1, fields));
		}
		if (rt.sealed && rt.variants.isEmpty()) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"AST spec sealed rule '" + rt.ruleName + "' has no variants");
			return false;
		}
		return true;
	}

	private static boolean validateNoInlineCycles(Grammar g, Set<String> inlined) {
		if (inlined.isEmpty()) {
			return true;
		}
		Map<String, Integer> color = new HashMap<String, Integer>();
		for (String start : inlined) {
			if (color.containsKey(start)) {
				continue;
			}
			List<String> stackNodes = new ArrayList<String>();
			List<Integer> stackIdx = new ArrayList<Integer>();
			List<List<String>> stackEdges = new ArrayList<List<String>>();
			stackNodes.add(start);
			stackIdx.add(Integer.valueOf(0));
			stackEdges.add(collectInlinedCallees(g, start, inlined));
			color.put(start, Integer.valueOf(1));
			while (!stackNodes.isEmpty()) {
				int top = stackNodes.size() - 1;
				List<String> edges = stackEdges.get(top);
				int idx = stackIdx.get(top).intValue();
				if (idx < edges.size()) {
					stackIdx.set(top, Integer.valueOf(idx + 1));
					String next = edges.get(idx);
					Integer c = color.get(next);
					if (c != null && c.intValue() == 1) {
						g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
							"AST spec inline cycle detected involving rule '" + next + "'");
						return false;
					}
					if (c == null) {
						color.put(next, Integer.valueOf(1));
						stackNodes.add(next);
						stackIdx.add(Integer.valueOf(0));
						stackEdges.add(collectInlinedCallees(g, next, inlined));
					}
				}
				else {
					color.put(stackNodes.get(top), Integer.valueOf(2));
					stackNodes.remove(top);
					stackIdx.remove(top);
					stackEdges.remove(top);
				}
			}
		}
		return true;
	}

	private static List<String> collectInlinedCallees(Grammar g, String ruleName, Set<String> inlined) {
		List<String> out = new ArrayList<String>();
		Rule r = g.getRule(ruleName);
		if (r == null) {
			return out;
		}
		for (AltAST altAst : AstProjectionDefaultInferrer.collectOuterAltAsts(r)) {
			collectRuleRefsFromAst(altAst, inlined, out);
		}
		return out;
	}

	private static void collectRuleRefsFromAst(GrammarAST node, Set<String> inlined, List<String> out) {
		if (node == null) {
			return;
		}
		if (node.getType() == ANTLRParser.RULE_REF) {
			String callee = node.getText();
			if (inlined.contains(callee) && !out.contains(callee)) {
				out.add(callee);
			}
			return;
		}
		for (int i = 0; i < node.getChildCount(); i++) {
			collectRuleRefsFromAst((GrammarAST) node.getChild(i), inlined, out);
		}
	}

	private static List<AstField> resolveExplicitFields(Grammar g,
														AstProjectionSpecParser.NodeDecl decl,
														List<RawElem> rawElems,
														Map<String, String> ruleToAstClass,
														Map<String, Set<String>> ruleToDeclaredVariants,
														Set<String> validDeclaredTypes)
	{
		List<AstField> fields = new ArrayList<AstField>();
		Set<String> usedFieldNames = new HashSet<String>();
		for (AstProjectionSpecParser.FieldBinding fb : decl.fields) {
			if (!validateFieldName(g, fb.fieldName, usedFieldNames)) {
				return null;
			}
			String base = fb.typeRef.baseName;
			boolean isBuiltin = BUILTIN_VALUE_TYPES.contains(base);
			if (!isBuiltin && !validDeclaredTypes.contains(base)) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec node '" + decl.astName + "' field '" + fb.fieldName + "' uses unknown type '" + base + "'");
				return null;
			}
			RawElem matched = AstProjectionDefaultInferrer.findMatchingRawElem(rawElems, fb.sourceName);
			if (matched == null) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec node '" + decl.astName + "' field '" + fb.fieldName
						+ "' references unknown label/element '" + fb.sourceName + "'");
				return null;
			}
			if (!validateBindingTypeCompatibility(g, decl, fb, matched, base, isBuiltin, ruleToAstClass, ruleToDeclaredVariants)) {
				return null;
			}
			String javaType = fb.typeRef.isList ? ("List<" + boxIfNeeded(base) + ">") : base;
			String tokKind = matched.isRule ? null : base;
			fields.add(AstProjectionDefaultInferrer.buildBoundField(
				rawElems, matched, fb.fieldName, javaType, boxIfNeeded(base),
				fb.typeRef.isList, matched.optional && !fb.typeRef.isList, tokKind));
		}
		return fields;
	}

	private static boolean validateBindingTypeCompatibility(Grammar g,
															AstProjectionSpecParser.NodeDecl decl,
															AstProjectionSpecParser.FieldBinding fb,
															RawElem matched,
															String base,
															boolean isBuiltin,
															Map<String, String> ruleToAstClass,
															Map<String, Set<String>> ruleToDeclaredVariants)
	{
		if (matched.isRule) {
			if (isBuiltin) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec node '" + decl.astName + "' field '" + fb.fieldName
						+ "' binds parser rule '" + matched.symbolName + "' to non-AST token type '" + base + "'");
				return false;
			}
			Rule targetRule = g.getRule(matched.ruleIndex);
			String targetBase = targetRule != null ? ruleToAstClass.get(targetRule.name) : null;
			Set<String> targetVars = targetRule != null ? ruleToDeclaredVariants.get(targetRule.name) : null;
			if (!"Node".equals(base)
					&& (targetBase == null || !targetBase.equals(base))
					&& (targetVars == null || !targetVars.contains(base))) {
				g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
					"AST spec node '" + decl.astName + "' field '" + fb.fieldName
						+ "' binds rule '" + matched.symbolName + "' to incompatible AST type '" + base + "'");
				return false;
			}
			return true;
		}
		if (!isBuiltin) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"AST spec node '" + decl.astName + "' field '" + fb.fieldName
					+ "' binds token '" + matched.symbolName + "' to AST node type '" + base + "'");
			return false;
		}
		return true;
	}

	private static Map<Integer, String> buildAltNumToLabel(Rule r) {
		Map<Integer, String> map = new HashMap<Integer, String>();
		Map<String, List<Tuple2<Integer, AltAST>>> labels = r.getAltLabels();
		if (labels != null) {
			for (Map.Entry<String, List<Tuple2<Integer, AltAST>>> e : labels.entrySet()) {
				for (Tuple2<Integer, AltAST> t : e.getValue()) {
					map.put(t.getItem1(), e.getKey());
				}
			}
		}
		return map;
	}

	private static int resolveAltNumber(Rule r, String altLabel) {
		Map<String, List<Tuple2<Integer, AltAST>>> labels = r.getAltLabels();
		if (labels == null) {
			return 0;
		}
		List<Tuple2<Integer, AltAST>> list = labels.get(altLabel);
		return (list != null && !list.isEmpty()) ? list.get(0).getItem1().intValue() : 0;
	}

	private static boolean validateClassName(Grammar g, String name, Set<String> usedLower) {
		if (!isValidJavaFieldIdentifier(name)) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"Invalid or reserved Java AST class identifier: '" + name + "'");
			return false;
		}
		String lower = name.toLowerCase(Locale.ROOT);
		if (!usedLower.add(lower)) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"Case-folding Java AST class name collision for '" + name + "'");
			return false;
		}
		return true;
	}

	private static boolean validateFieldName(Grammar g, String name, Set<String> usedFields) {
		if (!isValidJavaFieldIdentifier(name) || RESERVED_MEMBERS.contains(name)) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"Invalid or reserved Java AST field identifier: '" + name + "'");
			return false;
		}
		if (!usedFields.add(name)) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR,
				"Duplicate AST field identifier: '" + name + "'");
			return false;
		}
		return true;
	}

	static boolean isValidJavaFieldIdentifier(String name) {
		if (name == null || name.isEmpty() || JAVA_KEYWORDS.contains(name)) {
			return false;
		}
		if (!Character.isJavaIdentifierStart(name.charAt(0))) {
			return false;
		}
		for (int i = 1; i < name.length(); i++) {
			if (!Character.isJavaIdentifierPart(name.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	private static String capitalize(String s) {
		if (s == null || s.isEmpty()) {
			return "Rule";
		}
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}

	private static String boxIfNeeded(String type) {
		if ("int".equals(type)) {
			return "Integer";
		}
		if ("long".equals(type)) {
			return "Long";
		}
		if ("boolean".equals(type)) {
			return "Boolean";
		}
		return type;
	}
}
