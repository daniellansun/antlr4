/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.DirectJavaCodeEmitter.UnsupportedModelNode;
import org.antlr.v4.codegen.model.DispatchMethod;
import org.antlr.v4.codegen.model.ListenerDispatchMethod;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.VisitorDispatchMethod;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.AttributeDecl;
import org.antlr.v4.codegen.model.decl.ContextRuleGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextRuleListGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextRuleListIndexedGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenListGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenListIndexedGetterDecl;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.RuleContextDecl;
import org.antlr.v4.codegen.model.decl.RuleContextListDecl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.model.decl.TokenListDecl;
import org.antlr.v4.codegen.model.decl.TokenTypeDecl;

import java.io.IOException;
import java.util.Collection;
import java.util.List;

/**
 * Direct Java emitter for generated rule context classes ({@link StructDecl},
 * {@link AltLabelStructDecl}), field/getter declarations ({@link Decl}), and
 * listener/visitor dispatch methods.
 */
final class DirectJavaStructEmitter {
	private DirectJavaStructEmitter() {
	}

	/**
	 * Writes a rule context class. Interfaces and extension members are rejected.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param contextSuperClass context superclass chunk, or {@code null}
	 * @param struct context structure
	 * @param tokenLabelType token type name
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitStructDecl(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
							   StructDecl struct, String tokenLabelType) throws IOException
	{
		if (isNonEmpty(struct.interfaces) || isNonEmpty(struct.extensionMembers)) {
			throw UnsupportedModelNode.INSTANCE;
		}
		String ctxPrefix = DirectJavaRuleEmitter.ctxPrefix(parser);
		w.s("public static class ").s(struct.name).s(" extends ");
		if (contextSuperClass != null) DirectJavaActionEmitter.emitChunk(w, contextSuperClass, ctxPrefix);
		else w.s("ParserRuleContext");
		w.s(" {");

		if (parser.compactContextClasses && parser.compactControlFlow) {
			emitCompactInlineStructBody(w, parser, struct, tokenLabelType);
		}
		else if (parser.compactContextClasses) {
			emitCompactStructBody(w, parser, struct, tokenLabelType);
		}
		else {
			emitLegacyStructDeclBody(w, parser, struct, tokenLabelType);
		}
	}

	private static void emitCompactInlineStructBody(DirectJavaWriter w, Parser parser, StructDecl struct,
													String tokenLabelType) throws IOException
	{
		boolean hasAttrs = isNonEmpty(struct.attrs);
		boolean hasGetters = isNonEmpty(struct.getters);
		boolean hasCtorAttrs = isNonEmpty(struct.ctorAttrs);
		boolean hasDispatch = isNonEmpty(struct.dispatchMethods);

		w.c(' ');
		if (hasAttrs) {
			emitPublicAttrs(w, struct.attrs, parser, tokenLabelType, true);
			w.c(' ');
		}
		emitSuperCtorInline(w, struct.name);
		w.c(' ');
		if (hasCtorAttrs) {
			emitCtorSignature(w, struct.name, struct.ctorAttrs, parser, tokenLabelType);
			w.s(") { super(parent, invokingState); ");
			emitFieldAssignments(w, struct.ctorAttrs, "", " ");
			w.s(" } ");
		}
		emitRuleIndexMethod(w, parser, struct.derivedFromName);
		if (struct.provideCopyFrom) {
			w.s(" public ").s(struct.name).s("() { } public void copyFrom(")
				.s(struct.name).s(" ctx) { super.copyFrom(ctx);");
			if (hasAttrs) {
				w.c(' ');
				emitFieldAssignments(w, struct.attrs, "ctx.", " ");
			}
			w.s(" }");
		}
		w.nl();
		if (hasGetters) {
			w.c('\t');
			emitGetters(w, struct.getters, parser, true);
			w.nl();
		}
		if (hasDispatch) {
			w.c('\t');
			emitDispatchMethods(w, struct.dispatchMethods, parser, struct, " ");
			w.nl();
		}
		w.c('}');
	}

	private static void emitCompactStructBody(DirectJavaWriter w, Parser parser, StructDecl struct,
											  String tokenLabelType) throws IOException
	{
		boolean hasAttrs = isNonEmpty(struct.attrs);
		boolean hasGetters = isNonEmpty(struct.getters);
		boolean hasCtorAttrs = isNonEmpty(struct.ctorAttrs);
		boolean hasDispatch = isNonEmpty(struct.dispatchMethods);

		w.nl();
		if (hasAttrs) {
			w.c('\t');
			emitPublicAttrs(w, struct.attrs, parser, tokenLabelType, true);
			w.nl();
		}
		if (hasGetters) {
			w.c('\t');
			emitGetters(w, struct.getters, parser, true);
			w.nl();
		}
		if (hasCtorAttrs) {
			w.c('\t');
			emitSuperCtorInline(w, struct.name);
			w.nl().c('\t');
			emitCtorSignature(w, struct.name, struct.ctorAttrs, parser, tokenLabelType);
			w.ln(") {").ln("\t\tsuper(parent, invokingState);").push("\t\t");
			emitFieldAssignments(w, struct.ctorAttrs, "", "\n");
			w.pop().nl().ln("\t}").c('\t');
			emitRuleIndexMethod(w, parser, struct.derivedFromName);
			w.nl();
		}
		else {
			w.c('\t');
			emitSuperCtorInline(w, struct.name);
			w.c(' ');
			emitRuleIndexMethod(w, parser, struct.derivedFromName);
			if (struct.provideCopyFrom && !hasAttrs) {
				w.s(" public ").s(struct.name).s("() { } public void copyFrom(")
					.s(struct.name).s(" ctx) { super.copyFrom(ctx); }");
			}
			w.nl();
		}
		if (struct.provideCopyFrom && (hasCtorAttrs || hasAttrs)) {
			w.s("\tpublic ").s(struct.name).ln("() { }");
			if (!hasAttrs) {
				w.s("\tpublic void copyFrom(").s(struct.name).ln(" ctx) { super.copyFrom(ctx); }");
			}
			else {
				w.s("\tpublic void copyFrom(").s(struct.name).ln(" ctx) {").ln("\t\tsuper.copyFrom(ctx);").push("\t\t");
				emitFieldAssignments(w, struct.attrs, "ctx.", "\n");
				w.pop().nl().ln("\t}");
			}
		}
		if (hasDispatch) {
			w.c('\t');
			emitDispatchMethods(w, struct.dispatchMethods, parser, struct, "\n");
			w.nl();
		}
		w.c('}');
	}

	private static void emitLegacyStructDeclBody(DirectJavaWriter w, Parser parser, StructDecl struct,
												 String tokenLabelType) throws IOException
	{
		boolean hasAttrs = isNonEmpty(struct.attrs);
		boolean hasGetters = isNonEmpty(struct.getters);
		boolean hasCtorAttrs = isNonEmpty(struct.ctorAttrs);
		boolean hasDispatch = isNonEmpty(struct.dispatchMethods);

		w.nl();
		emitLegacyAttrsAndGetters(w, parser, struct.attrs, struct.getters, tokenLabelType, hasAttrs, hasGetters);
		if (hasCtorAttrs) {
			w.c('\t');
			emitSuperCtorInline(w, struct.name);
			w.nl();
		}
		w.c('\t');
		emitCtorSignature(w, struct.name, hasCtorAttrs ? struct.ctorAttrs : null, parser, tokenLabelType);
		w.ln(") {").ln("\t\tsuper(parent, invokingState);");
		if (hasCtorAttrs) {
			w.push("\t\t");
			emitFieldAssignments(w, struct.ctorAttrs, "", "\n");
			w.pop().nl();
		}
		w.ln("\t}").c('\t');
		emitRuleIndexMethod(w, parser, struct.derivedFromName);
		w.nl();
		if (struct.provideCopyFrom) {
			w.s("\tpublic ").s(struct.name).ln("() { }").s("\tpublic void copyFrom(").s(struct.name).ln(" ctx) {")
				.ln("\t\tsuper.copyFrom(ctx);");
			if (hasAttrs) {
				w.push("\t\t");
				emitFieldAssignments(w, struct.attrs, "ctx.", "\n");
				w.pop().nl();
			}
			w.ln("\t}");
		}
		if (hasDispatch) {
			w.push("\t");
			emitDispatchMethods(w, struct.dispatchMethods, parser, struct, "\n");
			w.pop().nl();
		}
		w.c('}');
	}

	/**
	 * Writes an alternative-label context class.
	 *
	 * @param w destination writer
	 * @param parser parser being generated
	 * @param currentRule rule that owns the label
	 * @param struct alt-label structure
	 * @param tokenLabelType token type name
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitAltLabelStructDecl(DirectJavaWriter w, Parser parser, RuleFunction currentRule,
									   AltLabelStructDecl struct, String tokenLabelType) throws IOException
	{
		String parentCtx = DirectJavaWriter.capitalize(currentRule.name) + "Context";
		boolean hasAttrs = isNonEmpty(struct.attrs);
		boolean hasGetters = isNonEmpty(struct.getters);
		boolean hasDispatch = isNonEmpty(struct.dispatchMethods);

		w.s("public static class ").s(struct.name).s(" extends ").s(parentCtx).s(" {");

		if (parser.compactContextClasses && parser.compactControlFlow) {
			w.c(' ');
			if (hasAttrs) {
				emitPublicAttrs(w, struct.attrs, parser, tokenLabelType, true);
				w.c(' ');
			}
			emitSuperCtorInline(w, struct.name);
			w.s(" public ").s(struct.name).c('(').s(parentCtx).s(" ctx) { copyFrom(ctx); }");
			if (hasGetters) {
				w.nl().push("\t");
				emitGetters(w, struct.getters, parser, true);
				w.pop();
			}
			if (hasDispatch) {
				w.nl().push("\t");
				emitDispatchMethods(w, struct.dispatchMethods, parser, struct, " ");
				w.pop();
			}
			w.s(" }");
		}
		else if (parser.compactContextClasses) {
			w.nl();
			if (hasAttrs) {
				w.c('\t');
				emitPublicAttrs(w, struct.attrs, parser, tokenLabelType, true);
				w.nl();
			}
			if (hasGetters) {
				w.c('\t');
				emitGetters(w, struct.getters, parser, true);
				w.nl();
			}
			w.c('\t');
			emitSuperCtorInline(w, struct.name);
			w.s(" public ").s(struct.name).c('(').s(parentCtx).ln(" ctx) { copyFrom(ctx); }");
			if (hasDispatch) {
				w.c('\t');
				emitDispatchMethods(w, struct.dispatchMethods, parser, struct, "\n");
				w.nl();
			}
			w.c('}');
		}
		else {
			w.nl();
			emitLegacyAttrsAndGetters(w, parser, struct.attrs, struct.getters, tokenLabelType, hasAttrs, hasGetters);
			w.s("\tpublic ").s(struct.name).ln("(ParserRuleContext parent, int invokingState) {")
				.ln("\t\tsuper(parent, invokingState);").ln("\t}")
				.s("\tpublic ").s(struct.name).c('(').s(parentCtx).ln(" ctx) { copyFrom(ctx); }");
			if (hasDispatch) {
				w.push("\t");
				emitDispatchMethods(w, struct.dispatchMethods, parser, struct, "\n");
				w.pop().nl();
			}
			w.c('}');
		}
	}

	private static void emitLegacyAttrsAndGetters(DirectJavaWriter w, Parser parser, Collection<Decl> attrs,
												  Collection<Decl> getters, String tokenLabelType,
												  boolean hasAttrs, boolean hasGetters) throws IOException {
		if (hasAttrs) {
			w.push("\t");
			emitPublicAttrs(w, attrs, parser, tokenLabelType, false);
			w.pop().nl();
		}
		if (hasGetters) {
			w.push("\t");
			emitGetters(w, getters, parser, false);
			w.pop().nl();
		}
	}

	private static void emitSuperCtorInline(DirectJavaWriter w, String structName) throws IOException {
		w.s("public ").s(structName).s("(ParserRuleContext parent, int invokingState) { super(parent, invokingState); }");
	}

	private static void emitCtorSignature(DirectJavaWriter w, String structName, Collection<AttributeDecl> ctorAttrs,
										  Parser parser, String tokenLabelType) throws IOException {
		w.s("public ").s(structName).s("(ParserRuleContext parent, int invokingState");
		if (ctorAttrs != null) {
			for (AttributeDecl a : ctorAttrs) {
				w.s(", ");
				emitDecl(w, a, parser, tokenLabelType);
			}
		}
	}

	private static void emitRuleIndexMethod(DirectJavaWriter w, Parser parser, String derivedFromName)
			throws IOException {
		w.s("@Override public int getRuleIndex() { return ").s(parser.ruleIndexPrefix)
			.s("RULE_").s(derivedFromName).s("; }");
	}

	private static void emitPublicAttrs(DirectJavaWriter w, Collection<Decl> attrs, Parser parser,
										String tokenLabelType, boolean wrap) throws IOException {
		boolean first = true;
		for (Decl a : attrs) {
			if (!first) {
				if (wrap) w.s(" ").wrapNl();
				else w.nl();
			}
			first = false;
			w.s("public ");
			emitDecl(w, a, parser, tokenLabelType);
			w.c(';');
		}
	}

	private static void emitGetters(DirectJavaWriter w, Collection<Decl> getters, Parser parser, boolean wrap)
			throws IOException {
		boolean first = true;
		for (Decl g : getters) {
			if (!first) {
				if (wrap) w.s(" ").wrapNl();
				else w.nl();
			}
			first = false;
			emitDecl(w, g, parser, "Token");
		}
	}

	private static void emitFieldAssignments(DirectJavaWriter w, Collection<? extends Decl> fields,
											 String rhsPrefix, String sep) throws IOException {
		boolean first = true;
		for (Decl f : fields) {
			if (!first) w.w(sep);
			first = false;
			w.s("this.").s(f.name).s(" = ").s(rhsPrefix).s(f.name).c(';');
		}
	}

	private static void emitDispatchMethods(DirectJavaWriter w, List<? super DispatchMethod> methods,
											Parser parser, StructDecl struct, String sep) throws IOException
	{
		String capDerived = DirectJavaWriter.capitalize(struct.derivedFromName);
		boolean first = true;
		for (int i = 0, n = methods.size(); i < n; i++) {
			Object m = methods.get(i);
			if (!first) w.w(sep);
			first = false;
			if (m instanceof ListenerDispatchMethod) {
				String prefix = ((ListenerDispatchMethod) m).isEnter ? "enter" : "exit";
				if (parser.compactContextClasses) {
					w.s("@Override public void ").s(prefix)
						.s("Rule(ParseTreeListener listener) { if ( listener instanceof ")
						.s(parser.grammarName).s("Listener ) ((").s(parser.grammarName)
						.s("Listener)listener).").s(prefix).s(capDerived).s("(this); }");
				}
				else {
					w.ln("@Override").s("public void ").s(prefix).ln("Rule(ParseTreeListener listener) {")
						.s("\tif ( listener instanceof ").s(parser.grammarName).s("Listener ) ((")
						.s(parser.grammarName).s("Listener)listener).").s(prefix).s(capDerived).ln("(this);")
						.c('}');
				}
			}
			else if (m instanceof VisitorDispatchMethod) {
				if (parser.compactContextClasses) {
					w.s("@Override public <Result> Result accept(ParseTreeVisitor<? extends Result> visitor) { if ( visitor instanceof ")
						.s(parser.grammarName).s("Visitor<?> ) return ((").s(parser.grammarName)
						.s("Visitor<? extends Result>)visitor).visit").s(capDerived)
						.s("(this); else return visitor.visitChildren(this); }");
				}
				else {
					w.ln("@Override").ln("public <Result> Result accept(ParseTreeVisitor<? extends Result> visitor) {")
						.s("\tif ( visitor instanceof ").s(parser.grammarName).s("Visitor<?> ) return ((")
						.s(parser.grammarName).s("Visitor<? extends Result>)visitor).visit").s(capDerived).ln("(this);")
						.ln("\telse return visitor.visitChildren(this);").c('}');
				}
			}
			else {
				throw UnsupportedModelNode.INSTANCE;
			}
		}
	}

	/**
	 * Writes declarations separated by {@code sep}.
	 *
	 * @param w destination writer
	 * @param attrName model attribute name used by the child emitter
	 * @param decls declarations to write
	 * @param sep separator between declarations
	 * @param parser parser being generated
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitDeclList(DirectJavaWriter w, String attrName, Collection<? extends Decl> decls,
							 String sep, Parser parser, String tokenLabelType,
							 JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitDecls(w, attrName, decls, sep, false);
			return;
		}
		emitDirectDecls(w, decls, sep, false, parser, tokenLabelType);
	}

	/**
	 * Writes declarations with {@code sep} before each one.
	 *
	 * @param w destination writer
	 * @param attrName model attribute name used by the child emitter
	 * @param decls declarations to write
	 * @param sep separator written before each declaration
	 * @param parser parser being generated
	 * @param tokenLabelType token type name
	 * @param children child emitter, or {@code null}
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitLeadingSepDeclList(DirectJavaWriter w, String attrName, Collection<? extends Decl> decls,
									   String sep, Parser parser, String tokenLabelType,
									   JavaChildEmitter children) throws IOException {
		if (children != null) {
			children.emitDecls(w, attrName, decls, sep, true);
			return;
		}
		emitDirectDecls(w, decls, sep, true, parser, tokenLabelType);
	}

	private static void emitDirectDecls(DirectJavaWriter w, Collection<? extends Decl> decls,
										String sep, boolean leadingSep, Parser parser,
										String tokenLabelType) throws IOException {
		if (decls == null || decls.isEmpty()) {
			return;
		}
		boolean first = true;
		boolean newlineSep = "\n".equals(sep);
		for (Decl d : decls) {
			if (d == null) {
				continue;
			}
			if (!first || leadingSep) {
				if (newlineSep) w.nl();
				else w.s(sep);
			}
			first = false;
			emitDecl(w, d, parser, tokenLabelType);
		}
	}

	/**
	 * Writes one context or local declaration.
	 *
	 * @param w destination writer
	 * @param d declaration to write
	 * @param parser parser being generated
	 * @param tokenLabelType token type name
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitDecl(DirectJavaWriter w, Decl d, Parser parser, String tokenLabelType) throws IOException {
		String ctxPrefix = DirectJavaRuleEmitter.ctxPrefix(parser);
		if (d instanceof TokenListDecl) {
			w.s("List<Token> ").s(d.name).s(" = new ArrayList<Token>()");
		}
		else if (d instanceof TokenDecl) {
			w.s(tokenLabelType).c(' ').s(d.name);
		}
		else if (d instanceof TokenTypeDecl) {
			w.s("int ").s(d.name).c(';');
		}
		else if (d instanceof RuleContextListDecl) {
			RuleContextListDecl r = (RuleContextListDecl) d;
			w.s("List<").s(ctxPrefix).s(r.ctxName).s("> ").s(r.name)
				.s(" = new ArrayList<").s(ctxPrefix).s(r.ctxName).s(">()");
		}
		else if (d instanceof RuleContextDecl) {
			w.s(ctxPrefix).s(((RuleContextDecl) d).ctxName).c(' ').s(d.name);
		}
		else if (d instanceof AttributeDecl) {
			AttributeDecl a = (AttributeDecl) d;
			w.s(a.type).c(' ').s(a.name);
			if (a.initValue != null && !a.initValue.isEmpty()) w.s(" = ").w(a.initValue);
		}
		else if (d instanceof ContextTokenListIndexedGetterDecl) {
			emitSingleOrBlockGetter(w, parser.compactContextClasses, "TerminalNode", d.name + "(int i)",
				"getToken(" + parser.name + "." + d.name + ", i);");
		}
		else if (d instanceof ContextTokenListGetterDecl) {
			w.s("public List<? extends TerminalNode> ").s(d.name).s("() { return getTokens(")
				.s(parser.name).c('.').s(d.name).s("); }");
		}
		else if (d instanceof ContextTokenGetterDecl) {
			w.s("public TerminalNode ").s(d.name).s("() { return getToken(")
				.s(parser.name).c('.').s(d.name).s(", 0); }");
		}
		else if (d instanceof ContextRuleListIndexedGetterDecl) {
			ContextRuleListIndexedGetterDecl r = (ContextRuleListIndexedGetterDecl) d;
			emitSingleOrBlockGetter(w, parser.compactContextClasses, r.ctxName, r.name + "(int i)",
				"getRuleContext(" + r.ctxName + ".class,i);");
		}
		else if (d instanceof ContextRuleListGetterDecl) {
			ContextRuleListGetterDecl r = (ContextRuleListGetterDecl) d;
			emitSingleOrBlockGetter(w, parser.compactContextClasses, "List<? extends " + r.ctxName + ">",
				r.name + "()", "getRuleContexts(" + r.ctxName + ".class);");
		}
		else if (d instanceof ContextRuleGetterDecl) {
			ContextRuleGetterDecl r = (ContextRuleGetterDecl) d;
			emitSingleOrBlockGetter(w, parser.compactContextClasses, r.ctxName, r.name + "()",
				"getRuleContext(" + r.ctxName + ".class,0);");
		}
		else {
			throw UnsupportedModelNode.INSTANCE;
		}
	}

	private static void emitSingleOrBlockGetter(DirectJavaWriter w, boolean compact, String returnType,
												String signature, String returnExpr) throws IOException {
		w.s("public ").s(returnType).c(' ').s(signature);
		if (compact) {
			w.s(" { return ").s(returnExpr).s(" }");
		}
		else {
			w.ln(" {").s("\treturn ").ln(returnExpr).c('}');
		}
	}

	private static boolean isNonEmpty(Collection<?> c) {
		return c != null && !c.isEmpty();
	}
}
