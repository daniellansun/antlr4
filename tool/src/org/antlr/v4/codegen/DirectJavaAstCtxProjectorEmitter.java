/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.AstProjectionValidator.AstField;
import org.antlr.v4.codegen.AstProjectionValidator.AstModel;
import org.antlr.v4.codegen.AstProjectionValidator.AstRuleType;
import org.antlr.v4.codegen.AstProjectionValidator.AstVariant;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Package-private {@code ParserRuleContext} fallback projector emitter
 * companion to {@link DirectJavaAstProjectorEmitter} ({@code NG9}).
 *
 * @since 4.13.2.25
 */
final class DirectJavaAstCtxProjectorEmitter {

	private DirectJavaAstCtxProjectorEmitter() {
	}

	static void emitIterativeContextDriver(StringBuilder sb, AstModel model) {
		String ast = model.astClassName;
		sb.append("\tprivate static ").append(ast).append(".Node projectContextNode(ParserRuleContext root) {\n");
		sb.append("\t\tIdentityHashMap<ParserRuleContext, ").append(ast).append(".Node> built = new IdentityHashMap<ParserRuleContext, ")
			.append(ast).append(".Node>();\n");
		sb.append("\t\tParserRuleContext[] stack = new ParserRuleContext[64];\n");
		sb.append("\t\tbyte[] phase = new byte[64];\n");
		sb.append("\t\tint sp = 0;\n");
		sb.append("\t\tstack[sp] = root; phase[sp] = 0; sp++;\n");
		sb.append("\t\twhile (sp > 0) {\n");
		sb.append("\t\t\tParserRuleContext cur = stack[sp - 1];\n");
		sb.append("\t\t\tif (phase[sp - 1] == 0) {\n");
		sb.append("\t\t\t\tphase[sp - 1] = 1;\n");
		sb.append("\t\t\t\tint cc = cur.getChildCount();\n");
		sb.append("\t\t\t\tfor (int i = 0; i < cc; i++) {\n");
		sb.append("\t\t\t\t\tParseTree ch = cur.getChild(i);\n");
		sb.append("\t\t\t\t\tif (ch instanceof ParserRuleContext) {\n");
		sb.append("\t\t\t\t\t\tif (sp == stack.length) {\n");
		sb.append("\t\t\t\t\t\t\tstack = Arrays.copyOf(stack, sp << 1);\n");
		sb.append("\t\t\t\t\t\t\tphase = Arrays.copyOf(phase, sp << 1);\n");
		sb.append("\t\t\t\t\t\t}\n");
		sb.append("\t\t\t\t\t\tstack[sp] = (ParserRuleContext) ch; phase[sp] = 0; sp++;\n");
		sb.append("\t\t\t\t\t}\n");
		sb.append("\t\t\t\t}\n");
		sb.append("\t\t\t}\n");
		sb.append("\t\t\telse {\n");
		sb.append("\t\t\t\tsp--;\n");
		sb.append("\t\t\t\tbuilt.put(cur, buildCtxRule(cur, built));\n");
		sb.append("\t\t\t}\n");
		sb.append("\t\t}\n");
		sb.append("\t\treturn built.get(root);\n");
		sb.append("\t}\n\n");

		sb.append("\tprivate static ").append(ast).append(".Node buildCtxRule(ParserRuleContext ctx, IdentityHashMap<ParserRuleContext, ")
			.append(ast).append(".Node> built) {\n");
		sb.append("\t\tint startTok = ctx.start != null ? ctx.start.getTokenIndex() : 0;\n");
		sb.append("\t\tint stopTok = ctx.stop != null ? ctx.stop.getTokenIndex() : -1;\n");
		sb.append("\t\tif (ctx.start == null) { startTok = 0; stopTok = -1; }\n");
		sb.append("\t\tswitch (ctx.getRuleIndex()) {\n");
		for (AstRuleType rt : model.ruleTypes) {
			sb.append("\t\tcase ").append(rt.ruleIndex).append(": return buildCtx_")
				.append(rt.ruleName).append("(ctx, startTok, stopTok, built);\n");
		}
		sb.append("\t\tdefault: return null;\n");
		sb.append("\t\t}\n\t}\n\n");

		sb.append("\tprivate static boolean hasCtxErrorChild(ParserRuleContext ctx) {\n");
		sb.append("\t\tfor (int i = 0, cc = ctx.getChildCount(); i < cc; i++) {\n");
		sb.append("\t\t\tif (ctx.getChild(i) instanceof ErrorNode) return true;\n");
		sb.append("\t\t}\n\t\treturn false;\n\t}\n\n");
	}

	static void emitContextBuilders(StringBuilder sb, AstModel model, boolean hasInlined) {
		String ast = model.astClassName;
		for (AstRuleType rt : model.ruleTypes) {
			sb.append("\tprivate static ").append(ast).append('.').append(rt.baseClassName)
				.append(" buildCtx_").append(rt.ruleName)
				.append("(ParserRuleContext ctx, int startTok, int stopTok, IdentityHashMap<ParserRuleContext, ")
				.append(ast).append(".Node> built) {\n");
			if (hasInlined) {
				sb.append("\t\tList<ParseTree> children = collectCtxChildren(ctx);\n");
			}
			if (rt.variants.size() == 1) {
				emitCtxVariantBody(sb, ast, rt, rt.variants.get(0), hasInlined, "\t\t", false, false);
			}
			else {
				String baseType = ast + "." + rt.baseClassName;
				String argList = hasInlined
					? "(ctx, children, startTok, stopTok, built)"
					: "(ctx, startTok, stopTok, built)";
				boolean hasLabeled = false;
				for (AstVariant v : rt.variants) {
					if (v.altLabel != null) {
						hasLabeled = true;
						break;
					}
				}
				if (hasLabeled) {
					sb.append("\t\tString simple = ctx.getClass().getSimpleName();\n");
					for (AstVariant v : rt.variants) {
						if (v.altLabel != null) {
							sb.append("\t\tif (\"").append(DirectJavaAstProjectorEmitter.capitalize(v.altLabel))
								.append("Context\".equals(simple)) {\n");
							sb.append("\t\t\t").append(baseType).append(" r = tryBuildCtx_").append(rt.ruleName)
								.append("_alt").append(v.altNumber).append(argList).append(";\n");
							sb.append("\t\t\treturn r != null ? r : new ").append(ast).append('.').append(rt.errorClassName)
								.append("(startTok, stopTok);\n");
							sb.append("\t\t}\n");
						}
					}
				}
				sb.append("\t\tint alt = ctx.getAltNumber();\n");
				sb.append("\t\tswitch (alt) {\n");
				for (AstVariant v : rt.variants) {
					sb.append("\t\tcase ").append(v.altNumber).append(": {\n");
					sb.append("\t\t\t").append(baseType).append(" r = tryBuildCtx_").append(rt.ruleName)
						.append("_alt").append(v.altNumber).append(variantArgList(v, rt, hasInlined, false)).append(";\n");
					sb.append("\t\t\treturn r != null ? r : new ").append(ast).append('.').append(rt.errorClassName)
						.append("(startTok, stopTok);\n");
					sb.append("\t\t}\n");
				}
				sb.append("\t\tdefault: {\n");
				List<AstVariant> unlabeled = collectOrderedUnlabeledVariants(rt);
				if (!unlabeled.isEmpty()) {
					sb.append("\t\t\t").append(baseType).append(" r;\n");
					for (AstVariant v : unlabeled) {
						if (!v.passThrough && countRequiredFields(v) == 0) {
							sb.append("\t\t\tif (!hasCtxErrorChild(ctx) && (r = tryBuildCtx_").append(rt.ruleName)
								.append("_alt").append(v.altNumber).append(variantArgList(v, rt, hasInlined, true)).append(") != null) return r;\n");
						}
						else {
							sb.append("\t\t\tif ((r = tryBuildCtx_").append(rt.ruleName)
								.append("_alt").append(v.altNumber).append(variantArgList(v, rt, hasInlined, false)).append(") != null) return r;\n");
						}
					}
					for (AstVariant v : unlabeled) {
						if (needsRequireAnyParam(v, rt)) {
							sb.append("\t\t\tif (!hasCtxErrorChild(ctx) && (r = tryBuildCtx_").append(rt.ruleName)
								.append("_alt").append(v.altNumber).append(variantArgList(v, rt, hasInlined, false)).append(") != null) return r;\n");
							break;
						}
					}
				}
				sb.append("\t\t\treturn new ").append(ast).append('.').append(rt.errorClassName)
					.append("(startTok, stopTok);\n");
				sb.append("\t\t}\n\t\t}\n");
			}
			sb.append("\t}\n\n");

			if (rt.variants.size() > 1) {
				for (AstVariant v : rt.variants) {
					boolean hasReqAny = needsRequireAnyParam(v, rt);
					sb.append("\tprivate static ").append(ast).append('.').append(rt.baseClassName)
						.append(" tryBuildCtx_").append(rt.ruleName).append("_alt").append(v.altNumber)
						.append("(ParserRuleContext ctx");
					if (hasInlined) {
						sb.append(", List<ParseTree> children");
					}
					sb.append(", int startTok, int stopTok, IdentityHashMap<ParserRuleContext, ")
						.append(ast).append(".Node> built");
					if (hasReqAny) {
						sb.append(", boolean requireAny");
					}
					sb.append(") {\n");
					emitCtxVariantBody(sb, ast, rt, v, hasInlined, "\t\t", true, hasReqAny);
					sb.append("\t}\n\n");
				}
			}
		}
	}

	private static boolean needsRequireAnyParam(AstVariant v, AstRuleType rt) {
		if (v.altLabel != null || v.passThrough || countRequiredFields(v) != 0 || v.fields.isEmpty()) {
			return false;
		}
		int zeroReq = 0;
		for (AstVariant other : rt.variants) {
			if (other.altLabel == null && !other.passThrough && countRequiredFields(other) == 0) {
				if (++zeroReq > 1) {
					return true;
				}
			}
		}
		return false;
	}

	private static String variantArgList(AstVariant v, AstRuleType rt, boolean hasInlined, boolean requireAnyVal) {
		StringBuilder a = new StringBuilder(hasInlined
			? "(ctx, children, startTok, stopTok, built"
			: "(ctx, startTok, stopTok, built");
		if (needsRequireAnyParam(v, rt)) {
			a.append(", ").append(requireAnyVal);
		}
		return a.append(')').toString();
	}

	private static int countRequiredFields(AstVariant v) {
		int req = 0;
		for (int i = 0, n = v.fields.size(); i < n; i++) {
			AstField f = v.fields.get(i);
			if (!f.nullable && !f.isList) {
				req++;
			}
		}
		return req;
	}

	private static List<AstVariant> collectOrderedUnlabeledVariants(AstRuleType rt) {
		List<AstVariant> required = new ArrayList<AstVariant>();
		List<AstVariant> passThroughs = new ArrayList<AstVariant>();
		List<AstVariant> optOnly = new ArrayList<AstVariant>();
		List<AstVariant> empty = new ArrayList<AstVariant>();
		for (AstVariant v : rt.variants) {
			if (v.altLabel != null) {
				continue;
			}
			if (v.passThrough) {
				passThroughs.add(v);
			}
			else if (countRequiredFields(v) > 0) {
				required.add(v);
			}
			else if (!v.fields.isEmpty()) {
				optOnly.add(v);
			}
			else {
				empty.add(v);
			}
		}
		Collections.sort(required, new Comparator<AstVariant>() {
			@Override
			public int compare(AstVariant a, AstVariant b) {
				int cmp = Integer.compare(countRequiredFields(b), countRequiredFields(a));
				return cmp != 0 ? cmp : Integer.compare(a.altNumber, b.altNumber);
			}
		});
		List<AstVariant> ordered = new ArrayList<AstVariant>(
			required.size() + passThroughs.size() + optOnly.size() + empty.size());
		ordered.addAll(required);
		ordered.addAll(passThroughs);
		ordered.addAll(optOnly);
		ordered.addAll(empty);
		return ordered;
	}

	private static void emitCtxLoopHeader(StringBuilder sb, boolean hasInlined, String ind, String idxVar) {
		if (hasInlined) {
			sb.append(ind).append("for (int ").append(idxVar).append(" = 0, cc = children.size(); ")
				.append(idxVar).append(" < cc; ").append(idxVar).append("++) {\n");
			sb.append(ind).append("\tParseTree ch = children.get(").append(idxVar).append(");\n");
		}
		else {
			sb.append(ind).append("for (int ").append(idxVar).append(" = 0, cc = ctx.getChildCount(); ")
				.append(idxVar).append(" < cc; ").append(idxVar).append("++) {\n");
			sb.append(ind).append("\tParseTree ch = ctx.getChild(").append(idxVar).append(");\n");
		}
	}

	private static void emitCtxVariantBody(StringBuilder sb,
										   String ast,
										   AstRuleType rt,
										   AstVariant v,
										   boolean hasInlined,
										   String ind,
										   boolean returnNullOnMiss,
										   boolean requireAnyMatch)
	{
		String missReturn = returnNullOnMiss
			? "return null;\n"
			: ("return new " + ast + "." + rt.errorClassName + "(startTok, stopTok);\n");
		if (v.passThrough) {
			emitCtxLoopHeader(sb, hasInlined, ind, "ci");
			sb.append(ind).append("\tif (ch instanceof ParserRuleContext && ((ParserRuleContext) ch).getRuleIndex() == ")
				.append(v.passThroughRuleIndex).append(" && built.get(ch) instanceof ").append(ast).append('.').append(rt.baseClassName).append(") {\n");
			sb.append(ind).append("\t\treturn (").append(ast).append('.').append(rt.baseClassName).append(") built.get(ch);\n");
			sb.append(ind).append("\t}\n").append(ind).append("}\n");
			sb.append(ind).append(missReturn);
			return;
		}
		if (requireAnyMatch) {
			sb.append(ind).append("boolean anyMatched = false;\n");
		}
		for (int fi = 0; fi < v.fields.size(); fi++) {
			AstField f = v.fields.get(fi);
			String var = "f" + fi;
			if (f.isList) {
				String qElem = DirectJavaAstProjectorEmitter.qualifiedType(ast, f.elemJavaType);
				sb.append(ind).append("List<").append(qElem).append("> ")
					.append(var).append(" = new ArrayList<").append(qElem).append(">();\n");
				emitCtxLoopHeader(sb, hasInlined, ind, "ci" + fi);
				sb.append(ind).append("\tif (ch instanceof ErrorNode) continue;\n");
				if (f.isRule) {
					sb.append(ind).append("\tif (ch instanceof ParserRuleContext && ((ParserRuleContext) ch).getRuleIndex() == ")
						.append(f.targetRuleIndex).append(" && built.get(ch) instanceof ")
						.append(qElem).append(") {\n");
					sb.append(ind).append("\t\t").append(var).append(".add((")
						.append(qElem).append(") built.get(ch));\n\t}\n");
				}
				else {
					sb.append(ind).append("\tif (ch instanceof TerminalNode && ((TerminalNode) ch).getSymbol() != null && ((TerminalNode) ch).getSymbol().getType() == ")
						.append(f.targetTokenType).append(") {\n");
					sb.append(ind).append("\t\t").append(var).append(".add(")
						.append(ctxTokenExtractExpr(f.tokenTextType, "((TerminalNode) ch).getSymbol()")).append(");\n\t}\n");
				}
				sb.append(ind).append("}\n");
				if (requireAnyMatch) {
					sb.append(ind).append("if (!").append(var).append(".isEmpty()) anyMatched = true;\n");
				}
			}
			else {
				emitCtxScalarField(sb, ast, rt, f, fi, var, hasInlined, ind, returnNullOnMiss, requireAnyMatch);
			}
		}
		if (requireAnyMatch) {
			sb.append(ind).append("if (requireAny && !anyMatched) ").append(missReturn);
		}
		sb.append(ind).append("return new ").append(ast).append('.').append(v.className).append("(startTok, stopTok");
		for (int fi = 0; fi < v.fields.size(); fi++) {
			sb.append(", f").append(fi);
		}
		sb.append(");\n");
	}

	private static void emitCtxScalarField(StringBuilder sb,
										   String ast,
										   AstRuleType rt,
										   AstField f,
										   int fi,
										   String var,
										   boolean hasInlined,
										   String ind,
										   boolean returnNullOnMiss,
										   boolean requireAnyMatch)
	{
		String qType = DirectJavaAstProjectorEmitter.qualifiedType(ast, f.javaType);
		String cond = f.isRule
			? ("ch instanceof ParserRuleContext && ((ParserRuleContext) ch).getRuleIndex() == "
				+ f.targetRuleIndex + " && built.get(ch) instanceof " + qType)
			: ("ch instanceof TerminalNode && ((TerminalNode) ch).getSymbol() != null && ((TerminalNode) ch).getSymbol().getType() == "
				+ f.targetTokenType);
		sb.append(ind).append(qType).append(' ').append(var).append(" = ")
			.append(DirectJavaAstProjectorEmitter.defaultValue(f.javaType)).append(";\n");
		sb.append(ind).append("boolean has").append(fi).append(" = false;\n");

		String targetIdxExpr = String.valueOf(f.matchOccurrence);
		if (f.bindFromEnd || f.minRequiredAfter > 0) {
			sb.append(ind).append("int total").append(fi).append(" = 0;\n");
			emitCtxLoopHeader(sb, hasInlined, ind, "ct" + fi);
			sb.append(ind).append("\tif (!(ch instanceof ErrorNode) && ").append(cond).append(") total").append(fi).append("++;\n");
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
		emitCtxLoopHeader(sb, hasInlined, ind, "ci" + fi);
		sb.append(ind).append("\tif (ch instanceof ErrorNode) continue;\n");
		sb.append(ind).append("\tif (").append(cond).append(") {\n");
		sb.append(ind).append("\t\tif (seen").append(fi).append("++ == ").append(targetIdxExpr).append(") {\n");
		if (f.isRule) {
			sb.append(ind).append("\t\t\t").append(var).append(" = (").append(qType).append(") built.get(ch);\n");
		}
		else {
			sb.append(ind).append("\t\t\t").append(var).append(" = ")
				.append(ctxTokenExtractExpr(f.tokenTextType, "((TerminalNode) ch).getSymbol()")).append(";\n");
		}
		sb.append(ind).append("\t\t\thas").append(fi).append(" = true; break;\n\t\t}\n\t}\n");
		sb.append(ind).append("}\n");
		if (requireAnyMatch) {
			sb.append(ind).append("if (has").append(fi).append(") anyMatched = true;\n");
		}
		if (!f.nullable) {
			if (returnNullOnMiss) {
				sb.append(ind).append("if (!has").append(fi).append(") return null;\n");
			}
			else {
				sb.append(ind).append("if (!has").append(fi).append(") return new ")
					.append(ast).append('.').append(rt.errorClassName).append("(startTok, stopTok);\n");
			}
		}
	}

	private static String ctxTokenExtractExpr(String tokType, String tokExpr) {
		if ("Token".equals(tokType)) {
			return tokExpr;
		}
		if ("int".equals(tokType) || "Integer".equals(tokType)) {
			return "parseIntSafe(" + tokExpr + ".getText())";
		}
		if ("long".equals(tokType) || "Long".equals(tokType)) {
			return "parseLongSafe(" + tokExpr + ".getText())";
		}
		if ("boolean".equals(tokType) || "Boolean".equals(tokType)) {
			return "parseBoolSafe(" + tokExpr + ".getText())";
		}
		return "nonNullText(" + tokExpr + ".getText())";
	}
}
