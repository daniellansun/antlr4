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

	static void emitStructDecl(DirectJavaWriter w, Parser parser, ActionChunk contextSuperClass,
							   StructDecl struct, String tokenLabelType) throws IOException
	{
		if ((struct.interfaces != null && !struct.interfaces.isEmpty())
				|| (struct.extensionMembers != null && !struct.extensionMembers.isEmpty())) {
			throw UnsupportedModelNode.INSTANCE;
		}
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
		boolean hasAttrs = struct.attrs != null && !struct.attrs.isEmpty();
		boolean hasGetters = struct.getters != null && !struct.getters.isEmpty();
		boolean hasCtorAttrs = struct.ctorAttrs != null && !struct.ctorAttrs.isEmpty();
		boolean hasDispatch = struct.dispatchMethods != null && !struct.dispatchMethods.isEmpty();

		w.s("public static class ").s(struct.name).s(" extends ");
		if (contextSuperClass != null) DirectJavaActionEmitter.emitChunk(w, contextSuperClass, ctxPrefix);
		else w.s("ParserRuleContext");
		w.s(" {");

		if (parser.compactContextClasses && parser.compactControlFlow) {
			w.c(' ');
			if (hasAttrs) {
				emitPublicAttrsWrapped(w, struct.attrs, parser, tokenLabelType);
				w.c(' ');
			}
			w.s("public ").s(struct.name).s("(ParserRuleContext parent, int invokingState) { super(parent, invokingState); } ");
			if (hasCtorAttrs) {
				w.s("public ").s(struct.name).s("(ParserRuleContext parent, int invokingState");
				emitCtorParams(w, struct.ctorAttrs, parser, tokenLabelType);
				w.s(") { super(parent, invokingState); ");
				emitCtorAssignments(w, struct.ctorAttrs, " ");
				w.s(" } ");
			}
			w.s("@Override public int getRuleIndex() { return ").s(parser.ruleIndexPrefix)
				.s("RULE_").s(struct.derivedFromName).s("; }");
			if (struct.provideCopyFrom && !hasCtorAttrs && !hasAttrs) {
				w.s(" public ").s(struct.name).s("() { } public void copyFrom(")
					.s(struct.name).s(" ctx) { super.copyFrom(ctx); }");
			}
			if (struct.provideCopyFrom && (hasCtorAttrs || hasAttrs)) {
				w.s(" public ").s(struct.name).s("() { } public void copyFrom(")
					.s(struct.name).s(" ctx) { super.copyFrom(ctx); ");
				emitCopyFromAssignments(w, struct.attrs, " ");
				w.s(" }");
			}
			w.nl();
			// Java.stg:1228-1229: literal "\t" after <if(...)>, NOT pushIndent, so wrapped lines use enclosing indent.
			if (hasGetters) {
				w.c('\t');
				emitGettersWrapped(w, struct.getters, parser);
				w.nl();
			}
			if (hasDispatch) {
				w.c('\t');
				emitDispatchMethods(w, struct.dispatchMethods, parser, struct, " ");
				w.nl();
			}
			w.c('}');
		}
		else if (parser.compactContextClasses) {
			w.nl();
			if (hasAttrs) {
				w.c('\t');
				emitPublicAttrsWrapped(w, struct.attrs, parser, tokenLabelType);
				w.nl();
			}
			if (hasGetters) {
				w.c('\t');
				emitGettersWrapped(w, struct.getters, parser);
				w.nl();
			}
			if (hasCtorAttrs) {
				w.s("\tpublic ").s(struct.name).ln("(ParserRuleContext parent, int invokingState) { super(parent, invokingState); }");
				w.s("\tpublic ").s(struct.name).s("(ParserRuleContext parent, int invokingState");
				emitCtorParams(w, struct.ctorAttrs, parser, tokenLabelType);
				w.ln(") {").ln("\t\tsuper(parent, invokingState);").push("\t\t");
				emitCtorAssignments(w, struct.ctorAttrs, "\n");
				w.pop().nl().ln("\t}");
				w.s("\t@Override public int getRuleIndex() { return ").s(parser.ruleIndexPrefix)
					.s("RULE_").s(struct.derivedFromName).ln("; }");
			}
			else {
				w.s("\tpublic ").s(struct.name).s("(ParserRuleContext parent, int invokingState) { super(parent, invokingState); } @Override public int getRuleIndex() { return ")
					.s(parser.ruleIndexPrefix).s("RULE_").s(struct.derivedFromName).s("; }");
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
					emitCopyFromAssignments(w, struct.attrs, "\n");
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
		else {
			emitLegacyStructDeclBody(w, parser, struct, tokenLabelType, hasAttrs, hasGetters, hasCtorAttrs, hasDispatch);
		}
	}

	private static void emitLegacyStructDeclBody(DirectJavaWriter w, Parser parser, StructDecl struct,
												 String tokenLabelType, boolean hasAttrs, boolean hasGetters,
												 boolean hasCtorAttrs, boolean hasDispatch) throws IOException
	{
		w.nl();
		if (hasAttrs) {
			w.push("\t");
			boolean first = true;
			for (Decl a : struct.attrs) {
				if (!first) w.nl();
				first = false;
				w.s("public ");
				emitDecl(w, a, parser, tokenLabelType);
				w.c(';');
			}
			w.pop().nl();
		}
		if (hasGetters) {
			w.push("\t");
			boolean first = true;
			for (Decl g : struct.getters) {
				if (!first) w.nl();
				first = false;
				emitDecl(w, g, parser, tokenLabelType);
			}
			w.pop().nl();
		}
		if (hasCtorAttrs) {
			w.s("\tpublic ").s(struct.name).ln("(ParserRuleContext parent, int invokingState) { super(parent, invokingState); }");
		}
		w.s("\tpublic ").s(struct.name).s("(ParserRuleContext parent, int invokingState");
		if (hasCtorAttrs) emitCtorParams(w, struct.ctorAttrs, parser, tokenLabelType);
		w.ln(") {").ln("\t\tsuper(parent, invokingState);");
		if (hasCtorAttrs) {
			w.push("\t\t");
			emitCtorAssignments(w, struct.ctorAttrs, "\n");
			w.pop().nl();
		}
		w.ln("\t}").s("\t@Override public int getRuleIndex() { return ").s(parser.ruleIndexPrefix)
			.s("RULE_").s(struct.derivedFromName).ln("; }");
		if (struct.provideCopyFrom) {
			w.s("\tpublic ").s(struct.name).ln("() { }").s("\tpublic void copyFrom(").s(struct.name).ln(" ctx) {")
				.ln("\t\tsuper.copyFrom(ctx);");
			if (hasAttrs) {
				w.push("\t\t");
				emitCopyFromAssignments(w, struct.attrs, "\n");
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

	static void emitAltLabelStructDecl(DirectJavaWriter w, Parser parser, RuleFunction currentRule,
									   AltLabelStructDecl struct, String tokenLabelType) throws IOException
	{
		String parentCtx = DirectJavaWriter.capitalize(currentRule.name) + "Context";
		boolean hasAttrs = struct.attrs != null && !struct.attrs.isEmpty();
		boolean hasGetters = struct.getters != null && !struct.getters.isEmpty();
		boolean hasDispatch = struct.dispatchMethods != null && !struct.dispatchMethods.isEmpty();

		w.s("public static class ").s(struct.name).s(" extends ").s(parentCtx).s(" {");

		if (parser.compactContextClasses && parser.compactControlFlow) {
			w.c(' ');
			if (hasAttrs) {
				emitPublicAttrsWrapped(w, struct.attrs, parser, tokenLabelType);
				w.c(' ');
			}
			w.s("public ").s(struct.name).s("(ParserRuleContext parent, int invokingState) { super(parent, invokingState); } public ")
				.s(struct.name).c('(').s(parentCtx).s(" ctx) { copyFrom(ctx); }");
			if (hasGetters) {
				w.nl().push("\t");
				emitGettersWrapped(w, struct.getters, parser);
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
				emitPublicAttrsWrapped(w, struct.attrs, parser, tokenLabelType);
				w.nl();
			}
			if (hasGetters) {
				w.c('\t');
				emitGettersWrapped(w, struct.getters, parser);
				w.nl();
			}
			w.s("\tpublic ").s(struct.name).s("(ParserRuleContext parent, int invokingState) { super(parent, invokingState); } public ")
				.s(struct.name).c('(').s(parentCtx).ln(" ctx) { copyFrom(ctx); }");
			if (hasDispatch) {
				w.c('\t');
				emitDispatchMethods(w, struct.dispatchMethods, parser, struct, "\n");
				w.nl();
			}
			w.c('}');
		}
		else {
			w.nl();
			if (hasAttrs) {
				w.push("\t");
				boolean first = true;
				for (Decl a : struct.attrs) {
					if (!first) w.nl();
					first = false;
					w.s("public ");
					emitDecl(w, a, parser, tokenLabelType);
					w.c(';');
				}
				w.pop().nl();
			}
			if (hasGetters) {
				w.push("\t");
				boolean first = true;
				for (Decl g : struct.getters) {
					if (!first) w.nl();
					first = false;
					emitDecl(w, g, parser, tokenLabelType);
				}
				w.pop().nl();
			}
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

	private static void emitPublicAttrsWrapped(DirectJavaWriter w, Collection<Decl> attrs,
											   Parser parser, String tokenLabelType) throws IOException {
		boolean first = true;
		for (Decl a : attrs) {
			if (!first) w.s(" ").wrapNl();
			first = false;
			w.s("public ");
			emitDecl(w, a, parser, tokenLabelType);
			w.c(';');
		}
	}

	private static void emitGettersWrapped(DirectJavaWriter w, Collection<Decl> getters, Parser parser) throws IOException {
		boolean first = true;
		for (Decl g : getters) {
			if (!first) w.s(" ").wrapNl();
			first = false;
			emitDecl(w, g, parser, "Token");
		}
	}

	private static void emitCtorParams(DirectJavaWriter w, Collection<AttributeDecl> ctorAttrs,
									   Parser parser, String tokenLabelType) throws IOException {
		for (AttributeDecl a : ctorAttrs) {
			w.s(", ");
			emitDecl(w, a, parser, tokenLabelType);
		}
	}

	private static void emitCtorAssignments(DirectJavaWriter w, Collection<AttributeDecl> ctorAttrs, String sep)
			throws IOException {
		boolean first = true;
		for (AttributeDecl a : ctorAttrs) {
			if (!first) w.w(sep);
			first = false;
			w.s("this.").s(a.name).s(" = ").s(a.name).c(';');
		}
	}

	private static void emitCopyFromAssignments(DirectJavaWriter w, Collection<Decl> attrs, String sep)
			throws IOException {
		boolean first = true;
		for (Decl a : attrs) {
			if (!first) w.w(sep);
			first = false;
			w.s("this.").s(a.name).s(" = ctx.").s(a.name).c(';');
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

	static void emitDecl(DirectJavaWriter w, Decl d, Parser parser, String tokenLabelType) throws IOException {
		String ctxPrefix = parser.ctxPrefix != null ? parser.ctxPrefix : "";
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
			if (parser.compactContextClasses) {
				w.s("public TerminalNode ").s(d.name).s("(int i) { return getToken(")
					.s(parser.name).c('.').s(d.name).s(", i); }");
			}
			else {
				w.s("public TerminalNode ").s(d.name).ln("(int i) {").s("\treturn getToken(")
					.s(parser.name).c('.').s(d.name).ln(", i);").c('}');
			}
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
			if (parser.compactContextClasses) {
				w.s("public ").s(r.ctxName).c(' ').s(r.name).s("(int i) { return getRuleContext(").s(r.ctxName).s(".class,i); }");
			}
			else {
				w.s("public ").s(r.ctxName).c(' ').s(r.name).ln("(int i) {")
					.s("\treturn getRuleContext(").s(r.ctxName).ln(".class,i);").c('}');
			}
		}
		else if (d instanceof ContextRuleListGetterDecl) {
			ContextRuleListGetterDecl r = (ContextRuleListGetterDecl) d;
			if (parser.compactContextClasses) {
				w.s("public List<? extends ").s(r.ctxName).s("> ").s(r.name)
					.s("() { return getRuleContexts(").s(r.ctxName).s(".class); }");
			}
			else {
				w.s("public List<? extends ").s(r.ctxName).s("> ").s(r.name).ln("() {")
					.s("\treturn getRuleContexts(").s(r.ctxName).ln(".class);").c('}');
			}
		}
		else if (d instanceof ContextRuleGetterDecl) {
			ContextRuleGetterDecl r = (ContextRuleGetterDecl) d;
			if (parser.compactContextClasses) {
				w.s("public ").s(r.ctxName).c(' ').s(r.name)
					.s("() { return getRuleContext(").s(r.ctxName).s(".class,0); }");
			}
			else {
				w.s("public ").s(r.ctxName).c(' ').s(r.name).ln("() {")
					.s("\treturn getRuleContext(").s(r.ctxName).ln(".class,0);").c('}');
			}
		}
		else {
			throw UnsupportedModelNode.INSTANCE;
		}
	}
}
