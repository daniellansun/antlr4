/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.AstProjectionValidator.AstField;
import org.antlr.v4.codegen.AstProjectionValidator.AstModel;
import org.antlr.v4.codegen.AstProjectionValidator.AstRuleType;
import org.antlr.v4.codegen.AstProjectionValidator.AstVariant;
import org.antlr.v4.tool.Grammar;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure Java 8 ST4-free emitter for iterative, error-tolerant AST projectors
 * ({@code <Grammar>AstProjector.java}, {@code NG9}).
 *
 * <p>Emits both an iterative explicit-stack {@code FlatCst} fast path (walking
 * primitive {@code int[]} SoA columns with zero {@code ParserRuleContext},
 * {@code TerminalNodeImpl}, or {@code SmallChildList} allocation) and an
 * iterative explicit-stack {@code ParserRuleContext} fallback. Traverses
 * transparently through {@code inline}d rules in both paths, handles
 * optional-before-required same-type siblings, skips {@code FlatCst.KIND_ERROR}
 * / {@code ErrorNode} leaves, and synthesizes {@code Error<Rule>} nodes
 * whenever required children are missing.</p>
 *
 * @since 4.13.2.25
 */
final class DirectJavaAstProjectorEmitter {

	private DirectJavaAstProjectorEmitter() {
	}

	static String emit(Grammar g, AstModel model) {
		StringBuilder sb = new StringBuilder(6144);
		String ast = model.astClassName;
		boolean hasInlined = !model.inlinedRuleIndices.isEmpty();
		sb.append("// Generated from ")
			.append(g.fileName != null ? new File(g.fileName).getName() : g.name)
			.append(" by ANTLR ").append(Tool.VERSION).append("\n");
		if (g.tool.genPackage != null && !g.tool.genPackage.isEmpty()) {
			sb.append("package ").append(g.tool.genPackage).append(";\n\n");
		}
		sb.append("import org.antlr.v4.runtime.ParserRuleContext;\n");
		sb.append("import org.antlr.v4.runtime.Token;\n");
		sb.append("import org.antlr.v4.runtime.tree.ErrorNode;\n");
		sb.append("import org.antlr.v4.runtime.tree.ParseTree;\n");
		sb.append("import org.antlr.v4.runtime.tree.TerminalNode;\n");
		sb.append("import org.antlr.v4.runtime.tree.flat.FlatCst;\n");
		sb.append("import java.util.ArrayList;\n");
		sb.append("import java.util.Arrays;\n");
		sb.append("import java.util.IdentityHashMap;\n");
		sb.append("import java.util.List;\n\n");

		sb.append("public final class ").append(model.projectorClassName).append(" {\n");
		sb.append("\tprivate ").append(model.projectorClassName).append("() {\n\t}\n\n");

		if (!model.ruleTypes.isEmpty()) {
			AstRuleType start = model.ruleTypes.get(0);
			sb.append("\tpublic static ").append(ast).append('.').append(start.baseClassName)
				.append(" project(FlatCst cst) {\n");
			sb.append("\t\tif (cst == null || cst.getRootIndex() == FlatCst.NONE) {\n");
			sb.append("\t\t\treturn new ").append(ast).append('.').append(start.errorClassName).append("(0, -1);\n");
			sb.append("\t\t}\n");
			sb.append("\t\t").append(ast).append(".Node res = projectFlatNode(cst, cst.getRootIndex());\n");
			sb.append("\t\treturn res instanceof ").append(ast).append('.').append(start.baseClassName)
				.append(" ? (").append(ast).append('.').append(start.baseClassName).append(") res : new ")
				.append(ast).append('.').append(start.errorClassName).append("(0, -1);\n");
			sb.append("\t}\n\n");

			sb.append("\tpublic static ").append(ast).append('.').append(start.baseClassName)
				.append(" project(ParserRuleContext ctx) {\n");
			sb.append("\t\tif (ctx == null) {\n");
			sb.append("\t\t\treturn new ").append(ast).append('.').append(start.errorClassName).append("(0, -1);\n");
			sb.append("\t\t}\n");
			sb.append("\t\t").append(ast).append(".Node res = projectContextNode(ctx);\n");
			sb.append("\t\treturn res instanceof ").append(ast).append('.').append(start.baseClassName)
				.append(" ? (").append(ast).append('.').append(start.baseClassName).append(") res : new ")
				.append(ast).append('.').append(start.errorClassName).append("(0, -1);\n");
			sb.append("\t}\n\n");
		}

		for (AstRuleType rt : model.ruleTypes) {
			String cap = capitalize(rt.ruleName);
			sb.append("\tpublic static ").append(ast).append('.').append(rt.baseClassName)
				.append(" project").append(cap).append("(FlatCst cst, int nodeIndex) {\n");
			sb.append("\t\t").append(ast).append(".Node n = projectFlatNode(cst, nodeIndex);\n");
			sb.append("\t\treturn n instanceof ").append(ast).append('.').append(rt.baseClassName)
				.append(" ? (").append(ast).append('.').append(rt.baseClassName).append(") n : new ")
				.append(ast).append('.').append(rt.errorClassName).append("(0, -1);\n");
			sb.append("\t}\n\n");
		}

		if (hasInlined) {
			emitInlineHelpers(sb, model);
		}
		emitIterativeFlatDriver(sb, model);
		emitFlatBuilders(sb, model, hasInlined);
		DirectJavaAstCtxProjectorEmitter.emitIterativeContextDriver(sb, model);
		DirectJavaAstCtxProjectorEmitter.emitContextBuilders(sb, model, hasInlined);
		emitValueHelpers(sb);

		sb.append("}\n");
		return sb.toString();
	}

	private static void emitInlineHelpers(StringBuilder sb, AstModel model) {
		List<Integer> sorted = new ArrayList<Integer>(model.inlinedRuleIndices);
		Collections.sort(sorted);
		sb.append("\tprivate static boolean isInlinedRule(int ruleIndex) {\n");
		sb.append("\t\tswitch (ruleIndex) {\n");
		for (Integer rIdx : sorted) {
			sb.append("\t\tcase ").append(rIdx.intValue()).append(":\n");
		}
		sb.append("\t\t\treturn true;\n\t\tdefault:\n\t\t\treturn false;\n\t\t}\n\t}\n\n");

		// Iterative left-to-right flattening of inlined FlatCst rule children.
		sb.append("\tprivate static int[] collectFlatChildren(FlatCst cst, int parentIdx) {\n");
		sb.append("\t\tint[] out = new int[8];\n\t\tint outLen = 0;\n");
		sb.append("\t\tint[] cur = new int[16];\n\t\tint sp = 0;\n");
		sb.append("\t\tint first = cst.getFirstChild(parentIdx);\n");
		sb.append("\t\tif (first != FlatCst.NONE) cur[sp++] = first;\n");
		sb.append("\t\twhile (sp > 0) {\n");
		sb.append("\t\t\tint c = cur[sp - 1];\n");
		sb.append("\t\t\tint next = cst.getNextSibling(c);\n");
		sb.append("\t\t\tif (next != FlatCst.NONE) cur[sp - 1] = next; else sp--;\n");
		sb.append("\t\t\tint k = cst.getKind(c);\n");
		sb.append("\t\t\tif (k == FlatCst.KIND_ERROR) continue;\n");
		sb.append("\t\t\tif (k == FlatCst.KIND_RULE && isInlinedRule(cst.getRuleIndex(c))) {\n");
		sb.append("\t\t\t\tint gc = cst.getFirstChild(c);\n");
		sb.append("\t\t\t\tif (gc != FlatCst.NONE) {\n");
		sb.append("\t\t\t\t\tif (sp == cur.length) cur = Arrays.copyOf(cur, sp << 1);\n");
		sb.append("\t\t\t\t\tcur[sp++] = gc;\n");
		sb.append("\t\t\t\t}\n\t\t\t\tcontinue;\n\t\t\t}\n");
		sb.append("\t\t\tif (outLen == out.length) out = Arrays.copyOf(out, outLen << 1);\n");
		sb.append("\t\t\tout[outLen++] = c;\n\t\t}\n");
		sb.append("\t\treturn Arrays.copyOf(out, outLen);\n\t}\n\n");

		// Iterative left-to-right flattening of inlined ParserRuleContext children.
		sb.append("\tprivate static List<ParseTree> collectCtxChildren(ParserRuleContext parent) {\n");
		sb.append("\t\tList<ParseTree> out = new ArrayList<ParseTree>(8);\n");
		sb.append("\t\tParserRuleContext[] stNode = new ParserRuleContext[16];\n");
		sb.append("\t\tint[] stIdx = new int[16];\n\t\tint sp = 0;\n");
		sb.append("\t\tstNode[sp] = parent; stIdx[sp] = 0; sp++;\n");
		sb.append("\t\twhile (sp > 0) {\n");
		sb.append("\t\t\tParserRuleContext p = stNode[sp - 1];\n");
		sb.append("\t\t\tint idx = stIdx[sp - 1];\n");
		sb.append("\t\t\tif (idx >= p.getChildCount()) { sp--; continue; }\n");
		sb.append("\t\t\tstIdx[sp - 1] = idx + 1;\n");
		sb.append("\t\t\tParseTree ch = p.getChild(idx);\n");
		sb.append("\t\t\tif (ch == null || ch instanceof ErrorNode) continue;\n");
		sb.append("\t\t\tif (ch instanceof ParserRuleContext && isInlinedRule(((ParserRuleContext) ch).getRuleIndex())) {\n");
		sb.append("\t\t\t\tif (sp == stNode.length) {\n");
		sb.append("\t\t\t\t\tstNode = Arrays.copyOf(stNode, sp << 1);\n");
		sb.append("\t\t\t\t\tstIdx = Arrays.copyOf(stIdx, sp << 1);\n");
		sb.append("\t\t\t\t}\n");
		sb.append("\t\t\t\tstNode[sp] = (ParserRuleContext) ch; stIdx[sp] = 0; sp++;\n");
		sb.append("\t\t\t\tcontinue;\n\t\t\t}\n");
		sb.append("\t\t\tout.add(ch);\n\t\t}\n");
		sb.append("\t\treturn out;\n\t}\n\n");
	}

	private static void emitIterativeFlatDriver(StringBuilder sb, AstModel model) {
		String ast = model.astClassName;
		sb.append("\tprivate static ").append(ast).append(".Node projectFlatNode(FlatCst cst, int rootIdx) {\n");
		sb.append("\t\tint nNodes = cst.getNodeCount();\n");
		sb.append("\t\tif (rootIdx < 0 || rootIdx >= nNodes || !cst.isRule(rootIdx)) return null;\n");
		sb.append("\t\t").append(ast).append(".Node[] built = new ").append(ast).append(".Node[nNodes];\n");
		sb.append("\t\tint[] stack = new int[64];\n");
		sb.append("\t\tbyte[] phase = new byte[64];\n");
		sb.append("\t\tint sp = 0;\n");
		sb.append("\t\tstack[sp] = rootIdx; phase[sp] = 0; sp++;\n");
		sb.append("\t\twhile (sp > 0) {\n");
		sb.append("\t\t\tint idx = stack[sp - 1];\n");
		sb.append("\t\t\tif (phase[sp - 1] == 0) {\n");
		sb.append("\t\t\t\tphase[sp - 1] = 1;\n");
		sb.append("\t\t\t\tfor (int c = cst.getFirstChild(idx); c != FlatCst.NONE; c = cst.getNextSibling(c)) {\n");
		sb.append("\t\t\t\t\tif (cst.isRule(c)) {\n");
		sb.append("\t\t\t\t\t\tif (sp == stack.length) {\n");
		sb.append("\t\t\t\t\t\t\tstack = Arrays.copyOf(stack, sp << 1);\n");
		sb.append("\t\t\t\t\t\t\tphase = Arrays.copyOf(phase, sp << 1);\n");
		sb.append("\t\t\t\t\t\t}\n");
		sb.append("\t\t\t\t\t\tstack[sp] = c; phase[sp] = 0; sp++;\n");
		sb.append("\t\t\t\t\t}\n");
		sb.append("\t\t\t\t}\n");
		sb.append("\t\t\t}\n");
		sb.append("\t\t\telse {\n");
		sb.append("\t\t\t\tsp--;\n");
		sb.append("\t\t\t\tbuilt[idx] = buildFlatRule(cst, idx, built);\n");
		sb.append("\t\t\t}\n");
		sb.append("\t\t}\n");
		sb.append("\t\treturn built[rootIdx];\n");
		sb.append("\t}\n\n");

		sb.append("\tprivate static ").append(ast).append(".Node buildFlatRule(FlatCst cst, int idx, ")
			.append(ast).append(".Node[] built) {\n");
		sb.append("\t\tint startTok = cst.getRuleStartTokenIndex(idx);\n");
		sb.append("\t\tint stopTok = cst.getRuleStopTokenIndex(idx);\n");
		sb.append("\t\tif (startTok < 0) { startTok = 0; stopTok = -1; }\n");
		sb.append("\t\tswitch (cst.getRuleIndex(idx)) {\n");
		for (AstRuleType rt : model.ruleTypes) {
			sb.append("\t\tcase ").append(rt.ruleIndex).append(": return buildFlat_")
				.append(rt.ruleName).append("(cst, idx, startTok, stopTok, built);\n");
		}
		sb.append("\t\tdefault: return null;\n");
		sb.append("\t\t}\n\t}\n\n");
	}

	private static void emitFlatBuilders(StringBuilder sb, AstModel model, boolean hasInlined) {
		String ast = model.astClassName;
		for (AstRuleType rt : model.ruleTypes) {
			sb.append("\tprivate static ").append(ast).append('.').append(rt.baseClassName)
				.append(" buildFlat_").append(rt.ruleName)
				.append("(FlatCst cst, int idx, int startTok, int stopTok, ").append(ast).append(".Node[] built) {\n");
			if (hasInlined) {
				sb.append("\t\tint[] children = collectFlatChildren(cst, idx);\n");
			}
			if (rt.variants.size() == 1) {
				emitFlatVariantBody(sb, ast, rt, rt.variants.get(0), hasInlined, "\t\t");
			}
			else {
				sb.append("\t\tint alt = cst.getAltNumber(idx);\n");
				sb.append("\t\tswitch (alt) {\n");
				for (AstVariant v : rt.variants) {
					sb.append("\t\tcase ").append(v.altNumber).append(": {\n");
					emitFlatVariantBody(sb, ast, rt, v, hasInlined, "\t\t\t");
					sb.append("\t\t}\n");
				}
				sb.append("\t\tdefault:\n");
				if (!rt.variants.isEmpty()) {
					sb.append("\t\t\treturn buildFlatFallback_").append(rt.ruleName)
						.append("(cst, idx, startTok, stopTok, built);\n");
				}
				else {
					sb.append("\t\t\treturn new ").append(ast).append('.').append(rt.errorClassName)
						.append("(startTok, stopTok);\n");
				}
				sb.append("\t\t}\n");
			}
			sb.append("\t}\n\n");

			if (rt.variants.size() > 1) {
				sb.append("\tprivate static ").append(ast).append('.').append(rt.baseClassName)
					.append(" buildFlatFallback_").append(rt.ruleName)
					.append("(FlatCst cst, int idx, int startTok, int stopTok, ").append(ast).append(".Node[] built) {\n");
				if (hasInlined) {
					sb.append("\t\tfor (int c : collectFlatChildren(cst, idx)) {\n");
				}
				else {
					sb.append("\t\tfor (int c = cst.getFirstChild(idx); c != FlatCst.NONE; c = cst.getNextSibling(c)) {\n");
				}
				sb.append("\t\t\tif (cst.isRule(c) && built[c] instanceof ").append(ast).append('.').append(rt.baseClassName).append(") {\n");
				sb.append("\t\t\t\treturn (").append(ast).append('.').append(rt.baseClassName).append(") built[c];\n");
				sb.append("\t\t\t}\n\t\t}\n");
				sb.append("\t\treturn new ").append(ast).append('.').append(rt.errorClassName).append("(startTok, stopTok);\n");
				sb.append("\t}\n\n");
			}
		}
	}

	private static void emitFlatLoopHeader(StringBuilder sb, boolean hasInlined, String ind, String idxVar) {
		if (hasInlined) {
			sb.append(ind).append("for (int ").append(idxVar).append(" = 0; ")
				.append(idxVar).append(" < children.length; ").append(idxVar).append("++) {\n");
			sb.append(ind).append("\tint c = children[").append(idxVar).append("];\n");
		}
		else {
			sb.append(ind).append("for (int c = cst.getFirstChild(idx); c != FlatCst.NONE; c = cst.getNextSibling(c)) {\n");
		}
	}

	private static void emitFlatVariantBody(StringBuilder sb,
											String ast,
											AstRuleType rt,
											AstVariant v,
											boolean hasInlined,
											String ind)
	{
		if (v.passThrough) {
			emitFlatLoopHeader(sb, hasInlined, ind, "ci");
			sb.append(ind).append("\tif (cst.isRule(c) && cst.getRuleIndex(c) == ").append(v.passThroughRuleIndex)
				.append(" && built[c] instanceof ").append(ast).append('.').append(rt.baseClassName).append(") {\n");
			sb.append(ind).append("\t\treturn (").append(ast).append('.').append(rt.baseClassName).append(") built[c];\n");
			sb.append(ind).append("\t}\n").append(ind).append("}\n");
			sb.append(ind).append("return new ").append(ast).append('.').append(rt.errorClassName)
				.append("(startTok, stopTok);\n");
			return;
		}
		for (int fi = 0; fi < v.fields.size(); fi++) {
			AstField f = v.fields.get(fi);
			String var = "f" + fi;
			if (f.isList) {
				sb.append(ind).append("List<").append(qualifiedType(ast, f.elemJavaType)).append("> ")
					.append(var).append(" = new ArrayList<").append(qualifiedType(ast, f.elemJavaType)).append(">();\n");
				emitFlatLoopHeader(sb, hasInlined, ind, "ci" + fi);
				sb.append(ind).append("\tint k = cst.getKind(c);\n");
				sb.append(ind).append("\tif (k == FlatCst.KIND_ERROR) continue;\n");
				if (f.isRule) {
					sb.append(ind).append("\tif (k == FlatCst.KIND_RULE && cst.getRuleIndex(c) == ").append(f.targetRuleIndex)
						.append(" && built[c] instanceof ").append(qualifiedType(ast, f.elemJavaType)).append(") {\n");
					sb.append(ind).append("\t\t").append(var).append(".add((").append(qualifiedType(ast, f.elemJavaType))
						.append(") built[c]);\n\t}\n");
				}
				else {
					sb.append(ind).append("\tif ((k == FlatCst.KIND_TERMINAL || k == FlatCst.KIND_SYNTHETIC) && cst.getTokenType(c) == ")
						.append(f.targetTokenType).append(") {\n");
					sb.append(ind).append("\t\t").append(var).append(".add(")
						.append(flatTokenExtractExpr(f.tokenTextType, "cst", "c")).append(");\n\t}\n");
				}
				sb.append(ind).append("}\n");
			}
			else {
				emitFlatScalarField(sb, ast, rt, f, fi, var, hasInlined, ind);
			}
		}
		sb.append(ind).append("return new ").append(ast).append('.').append(v.className).append("(startTok, stopTok");
		for (int fi = 0; fi < v.fields.size(); fi++) {
			sb.append(", f").append(fi);
		}
		sb.append(");\n");
	}

	private static void emitFlatScalarField(StringBuilder sb,
											String ast,
											AstRuleType rt,
											AstField f,
											int fi,
											String var,
											boolean hasInlined,
											String ind)
	{
		String qType = qualifiedType(ast, f.javaType);
		String cond = f.isRule
			? ("k == FlatCst.KIND_RULE && cst.getRuleIndex(c) == " + f.targetRuleIndex + " && built[c] instanceof " + qType)
			: ("(k == FlatCst.KIND_TERMINAL || k == FlatCst.KIND_SYNTHETIC) && cst.getTokenType(c) == " + f.targetTokenType);
		sb.append(ind).append(qType).append(' ').append(var).append(" = ").append(defaultValue(f.javaType)).append(";\n");
		sb.append(ind).append("boolean has").append(fi).append(" = false;\n");

		String targetIdxExpr = String.valueOf(f.matchOccurrence);
		if (f.bindFromEnd || f.minRequiredAfter > 0) {
			sb.append(ind).append("int total").append(fi).append(" = 0;\n");
			emitFlatLoopHeader(sb, hasInlined, ind, "ct" + fi);
			sb.append(ind).append("\tint k = cst.getKind(c);\n");
			sb.append(ind).append("\tif (k != FlatCst.KIND_ERROR && ").append(cond).append(") total").append(fi).append("++;\n");
			sb.append(ind).append("}\n");
			if (f.bindFromEnd) {
				sb.append(ind).append("int want").append(fi).append(" = total").append(fi)
					.append(" - 1 - ").append(f.minRequiredAfter).append(";\n");
			}
			else {
				sb.append(ind).append("int want").append(fi).append(" = total").append(fi)
					.append(" > ").append(f.matchOccurrence + f.minRequiredAfter)
					.append(" ? ").append(f.matchOccurrence).append(" : -1;\n");
			}
			targetIdxExpr = "want" + fi;
		}

		sb.append(ind).append("int seen").append(fi).append(" = 0;\n");
		emitFlatLoopHeader(sb, hasInlined, ind, "ci" + fi);
		sb.append(ind).append("\tint k = cst.getKind(c);\n");
		sb.append(ind).append("\tif (k == FlatCst.KIND_ERROR) continue;\n");
		sb.append(ind).append("\tif (").append(cond).append(") {\n");
		sb.append(ind).append("\t\tif (seen").append(fi).append("++ == ").append(targetIdxExpr).append(") {\n");
		if (f.isRule) {
			sb.append(ind).append("\t\t\t").append(var).append(" = (").append(qType).append(") built[c];\n");
		}
		else {
			sb.append(ind).append("\t\t\t").append(var).append(" = ")
				.append(flatTokenExtractExpr(f.tokenTextType, "cst", "c")).append(";\n");
		}
		sb.append(ind).append("\t\t\thas").append(fi).append(" = true; break;\n\t\t}\n\t}\n");
		sb.append(ind).append("}\n");
		if (!f.nullable) {
			sb.append(ind).append("if (!has").append(fi).append(") return new ")
				.append(ast).append('.').append(rt.errorClassName).append("(startTok, stopTok);\n");
		}
	}

	private static void emitValueHelpers(StringBuilder sb) {
		sb.append("\tprivate static String nonNullText(String s) { return s != null ? s : \"\"; }\n");
		sb.append("\tprivate static int parseIntSafe(String s) {\n");
		sb.append("\t\tif (s == null) return 0;\n");
		sb.append("\t\ttry { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }\n\t}\n");
		sb.append("\tprivate static long parseLongSafe(String s) {\n");
		sb.append("\t\tif (s == null) return 0L;\n");
		sb.append("\t\ttry { return Long.parseLong(s); } catch (NumberFormatException e) { return 0L; }\n\t}\n");
		sb.append("\tprivate static boolean parseBoolSafe(String s) { return \"true\".equalsIgnoreCase(s); }\n");
	}

	private static String flatTokenExtractExpr(String tokType, String cstVar, String nodeVar) {
		if ("Token".equals(tokType)) {
			return cstVar + ".getToken(" + nodeVar + ")";
		}
		if ("int".equals(tokType) || "Integer".equals(tokType)) {
			return "parseIntSafe(" + cstVar + ".getText(" + nodeVar + "))";
		}
		if ("long".equals(tokType) || "Long".equals(tokType)) {
			return "parseLongSafe(" + cstVar + ".getText(" + nodeVar + "))";
		}
		if ("boolean".equals(tokType) || "Boolean".equals(tokType)) {
			return "parseBoolSafe(" + cstVar + ".getText(" + nodeVar + "))";
		}
		return "nonNullText(" + cstVar + ".getText(" + nodeVar + "))";
	}

	static String qualifiedType(String astClass, String raw) {
		if ("String".equals(raw) || "int".equals(raw) || "long".equals(raw) || "boolean".equals(raw)
			|| "Integer".equals(raw) || "Long".equals(raw) || "Boolean".equals(raw) || "Token".equals(raw)) {
			return raw;
		}
		if (raw.startsWith("List<") && raw.endsWith(">")) {
			String inner = raw.substring(5, raw.length() - 1);
			return "List<" + qualifiedType(astClass, inner) + ">";
		}
		return astClass + "." + raw;
	}

	static String defaultValue(String type) {
		if ("int".equals(type)) {
			return "0";
		}
		if ("long".equals(type)) {
			return "0L";
		}
		if ("boolean".equals(type)) {
			return "false";
		}
		return "null";
	}

	static String capitalize(String s) {
		if (s == null || s.isEmpty()) {
			return "Rule";
		}
		return Character.toUpperCase(s.charAt(0)) + s.substring(1);
	}
}
