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

/**
 * Pure Java 8 ST4-free emitter for immutable typed AST node hierarchies
 * ({@code <Grammar>Ast.java}, {@code NG9}).
 *
 * <p>Emits sealed-style Java 8 hierarchies (package-private base constructors),
 * integer {@code getKind()} constants for monomorphic {@code tableswitch}
 * dispatch, compact {@code int startTokenIndex, stopTokenIndex} spans that let
 * the CST be garbage-collected immediately after projection, and per-rule
 * {@code Error<Rule>} variants for error-recovered IDE trees.</p>
 *
 * @since 4.13.2.25
 */
final class DirectJavaAstTypeEmitter {

	private DirectJavaAstTypeEmitter() {
	}

	static String emit(Grammar g, AstModel model) {
		StringBuilder sb = new StringBuilder(4096);
		sb.append("// Generated from ")
			.append(g.fileName != null ? new File(g.fileName).getName() : g.name)
			.append(" by ANTLR ").append(Tool.VERSION).append("\n");
		if (g.tool.genPackage != null && !g.tool.genPackage.isEmpty()) {
			sb.append("package ").append(g.tool.genPackage).append(";\n\n");
		}
		sb.append("import org.antlr.v4.runtime.Token;\n");
		sb.append("import org.antlr.v4.runtime.misc.NotNull;\n");
		sb.append("import org.antlr.v4.runtime.misc.Nullable;\n");
		sb.append("import java.util.Collections;\n");
		sb.append("import java.util.List;\n\n");

		sb.append("public final class ").append(model.astClassName).append(" {\n");
		sb.append("\tprivate ").append(model.astClassName).append("() {\n\t}\n\n");

		// Emit KIND_* constants for monomorphic tableswitch dispatch.
		for (AstRuleType rt : model.ruleTypes) {
			sb.append("\tpublic static final int KIND_").append(rt.errorClassName).append(" = ")
				.append(rt.errorKindId).append(";\n");
			for (AstVariant v : rt.variants) {
				if (!v.passThrough) {
					sb.append("\tpublic static final int KIND_").append(v.className).append(" = ")
						.append(v.kindId).append(";\n");
				}
			}
		}
		sb.append('\n');

		// Base Node class.
		sb.append("\tpublic static abstract class Node {\n");
		sb.append("\t\tpublic final int startTokenIndex;\n");
		sb.append("\t\tpublic final int stopTokenIndex;\n\n");
		sb.append("\t\tNode(int startTokenIndex, int stopTokenIndex) {\n");
		sb.append("\t\t\tthis.startTokenIndex = startTokenIndex;\n");
		sb.append("\t\t\tthis.stopTokenIndex = stopTokenIndex;\n");
		sb.append("\t\t}\n\n");
		sb.append("\t\tpublic abstract int getKind();\n");
		sb.append("\t}\n\n");

		// Per-rule sealed-style base classes + Error<Rule> + concrete variant classes.
		for (AstRuleType rt : model.ruleTypes) {
			emitRuleHierarchy(sb, rt);
		}

		sb.append("}\n");
		return sb.toString();
	}

	private static void emitRuleHierarchy(StringBuilder sb, AstRuleType rt) {
		sb.append("\tpublic static abstract class ").append(rt.baseClassName).append(" extends Node {\n");
		sb.append("\t\t").append(rt.sealed ? "" : "protected ")
			.append(rt.baseClassName).append("(int startTokenIndex, int stopTokenIndex) {\n");
		sb.append("\t\t\tsuper(startTokenIndex, stopTokenIndex);\n");
		sb.append("\t\t}\n");
		sb.append("\t}\n\n");

		sb.append("\tpublic static final class ").append(rt.errorClassName)
			.append(" extends ").append(rt.baseClassName).append(" {\n");
		sb.append("\t\tpublic ").append(rt.errorClassName).append("(int startTokenIndex, int stopTokenIndex) {\n");
		sb.append("\t\t\tsuper(startTokenIndex, stopTokenIndex);\n");
		sb.append("\t\t}\n\n");
		sb.append("\t\t@Override\n\t\tpublic int getKind() {\n\t\t\treturn KIND_")
			.append(rt.errorClassName).append(";\n\t\t}\n");
		sb.append("\t}\n\n");

		for (AstVariant v : rt.variants) {
			if (v.passThrough) {
				continue;
			}
			emitVariantClass(sb, rt, v);
		}
	}

	private static void emitVariantClass(StringBuilder sb, AstRuleType rt, AstVariant v) {
		sb.append("\tpublic static final class ").append(v.className)
			.append(" extends ").append(rt.baseClassName).append(" {\n");
		for (AstField f : v.fields) {
			if (!isPrimitive(f.javaType)) {
				sb.append("\t\t").append(f.nullable ? "@Nullable" : "@NotNull").append('\n');
			}
			sb.append("\t\tpublic final ").append(f.javaType).append(' ').append(f.name).append(";\n");
		}
		sb.append("\n\t\tpublic ").append(v.className).append("(int startTokenIndex, int stopTokenIndex");
		for (AstField f : v.fields) {
			sb.append(", ");
			sb.append(f.javaType).append(' ').append(f.name);
		}
		sb.append(") {\n");
		sb.append("\t\t\tsuper(startTokenIndex, stopTokenIndex);\n");
		for (AstField f : v.fields) {
			if (f.isList) {
				sb.append("\t\t\tthis.").append(f.name).append(" = ").append(f.name)
					.append(" == null ? Collections.<").append(f.elemJavaType)
					.append(">emptyList() : Collections.unmodifiableList(").append(f.name).append(");\n");
			}
			else {
				sb.append("\t\t\tthis.").append(f.name).append(" = ").append(f.name).append(";\n");
			}
		}
		sb.append("\t\t}\n\n");
		sb.append("\t\t@Override\n\t\tpublic int getKind() {\n\t\t\treturn KIND_")
			.append(v.className).append(";\n\t\t}\n");
		sb.append("\t}\n\n");
	}

	private static boolean isPrimitive(String javaType) {
		return "int".equals(javaType) || "long".equals(javaType) || "boolean".equals(javaType);
	}
}
