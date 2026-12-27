/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.BaseListenerFile;
import org.antlr.v4.codegen.model.BaseVisitorFile;
import org.antlr.v4.codegen.model.ListenerFile;
import org.antlr.v4.codegen.model.VisitorFile;

import java.io.IOException;

/**
 * Direct Java emitter for generated {@link ListenerFile},
 * {@link BaseListenerFile}, {@link VisitorFile}, and {@link BaseVisitorFile}
 * sources without ST4.
 */
final class DirectJavaListenerEmitter {
	private DirectJavaListenerEmitter() {
	}

	/**
	 * Writes a listener interface.
	 *
	 * @param w destination writer
	 * @param file listener file model
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitListenerFile(DirectJavaWriter w, ListenerFile file) throws IOException {
		DirectJavaMetadataEmitter.emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
		if (file.header != null) { DirectJavaActionEmitter.emitAction(w, file.header, ""); w.nl(); }
		if (!file.compactListenerAndVisitor) w.ln("import org.antlr.v4.runtime.Token;");
		w.ln("import org.antlr.v4.runtime.misc.NotNull;").ln("import org.antlr.v4.runtime.tree.ParseTreeListener;").nl()
			.ln("/**").ln(" * This interface defines a complete listener for a parse tree produced by")
			.s(" * {@link ").s(file.parserName).ln("}.").ln(" */")
			.s(file.accessLevel).s("interface ").s(file.grammarName).ln("Listener extends ParseTreeListener {").push("\t");
		boolean first = true;
		for (String lname : file.listenerNames) {
			if (!first) w.nl();
			first = false;
			String cap = DirectJavaWriter.capitalize(lname);
			String ctxRef = "(@NotNull " + file.contextClassName + "." + cap + "Context ctx);";
			if (file.compactListenerAndVisitor) {
				w.s("void enter").s(cap).ln(ctxRef).s("void exit").s(cap).s(ctxRef);
			}
			else {
				String rn = file.listenerLabelRuleNames.get(lname);
				emitListenerJavadoc(w, "Enter", lname, rn, file.parserName);
				w.s("void enter").s(cap).ln(ctxRef);
				emitListenerJavadoc(w, "Exit", lname, rn, file.parserName);
				w.s("void exit").s(cap).s(ctxRef);
			}
		}
		w.pop().nl().c('}');
	}

	/**
	 * Writes an empty base listener.
	 *
	 * @param w destination writer
	 * @param file base-listener file model
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitBaseListenerFile(DirectJavaWriter w, BaseListenerFile file) throws IOException {
		DirectJavaMetadataEmitter.emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
		if (file.header != null) { DirectJavaActionEmitter.emitAction(w, file.header, ""); w.nl(); }
		if (!file.compactListenerAndVisitor) w.nl();
		w.ln("import org.antlr.v4.runtime.ParserRuleContext;");
		if (!file.compactListenerAndVisitor) w.ln("import org.antlr.v4.runtime.Token;");
		w.ln("import org.antlr.v4.runtime.misc.NotNull;").ln("import org.antlr.v4.runtime.tree.ErrorNode;")
			.ln("import org.antlr.v4.runtime.tree.TerminalNode;").nl()
			.ln("/**").s(" * This class provides an empty implementation of {@link ").s(file.grammarName).ln("Listener},")
			.ln(" * which can be extended to create a listener which only needs to handle a subset")
			.ln(" * of the available methods.").ln(" */")
			.s(file.accessLevel).s("class ").s(file.grammarName).s("BaseListener implements ")
			.s(file.grammarName).ln("Listener {").push("\t");
		boolean first = true;
		for (String lname : file.listenerNames) {
			if (!first) w.nl();
			first = false;
			String cap = DirectJavaWriter.capitalize(lname);
			String ctxRef = "(@NotNull " + file.contextClassName + "." + cap + "Context ctx) { }";
			if (!file.compactListenerAndVisitor) emitDefaultImplJavadoc(w);
			w.s("@Override public void enter").s(cap).ln(ctxRef);
			if (!file.compactListenerAndVisitor) emitDefaultImplJavadoc(w);
			w.s("@Override public void exit").s(cap).s(ctxRef);
		}
		w.pop().nl();
		if (file.compactListenerAndVisitor) {
			w.ln("\t@Override public void enterEveryRule(@NotNull ParserRuleContext ctx) { }")
				.ln("\t@Override public void exitEveryRule(@NotNull ParserRuleContext ctx) { }")
				.ln("\t@Override public void visitTerminal(@NotNull TerminalNode node) { }")
				.ln("\t@Override public void visitErrorNode(@NotNull ErrorNode node) { }");
		}
		else {
			w.nl().push("\t");
			emitDefaultImplJavadoc(w); w.ln("@Override public void enterEveryRule(@NotNull ParserRuleContext ctx) { }");
			emitDefaultImplJavadoc(w); w.ln("@Override public void exitEveryRule(@NotNull ParserRuleContext ctx) { }");
			emitDefaultImplJavadoc(w); w.ln("@Override public void visitTerminal(@NotNull TerminalNode node) { }");
			emitDefaultImplJavadoc(w); w.ln("@Override public void visitErrorNode(@NotNull ErrorNode node) { }");
			w.pop();
		}
		w.c('}');
	}

	/**
	 * Writes a visitor interface.
	 *
	 * @param w destination writer
	 * @param file visitor file model
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitVisitorFile(DirectJavaWriter w, VisitorFile file) throws IOException {
		DirectJavaMetadataEmitter.emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
		if (file.header != null) { DirectJavaActionEmitter.emitAction(w, file.header, ""); w.nl(); }
		if (!file.compactListenerAndVisitor) w.ln("import org.antlr.v4.runtime.Token;");
		w.ln("import org.antlr.v4.runtime.misc.NotNull;").ln("import org.antlr.v4.runtime.tree.ParseTreeVisitor;").nl()
			.ln("/**").ln(" * This interface defines a complete generic visitor for a parse tree produced")
			.s(" * by {@link ").s(file.parserName).ln("}.").ln(" *")
			.ln(" * @param <Result> The return type of the visit operation. Use {@link Void} for")
			.ln(" * operations with no return type.").ln(" */")
			.s(file.accessLevel).s("interface ").s(file.grammarName).ln("Visitor<Result> extends ParseTreeVisitor<Result> {").push("\t");
		boolean first = true;
		for (String lname : file.visitorNames) {
			if (!first) w.nl();
			first = false;
			String cap = DirectJavaWriter.capitalize(lname);
			if (!file.compactListenerAndVisitor) {
				String rn = file.visitorLabelRuleNames.get(lname);
				w.ln("/**");
				if (rn != null) {
					w.s(" * Visit a parse tree produced by the {@code ").s(lname).ln("}")
						.s(" * labeled alternative in {@link ").s(file.parserName).c('#').s(rn).ln("}.");
				}
				else {
					w.s(" * Visit a parse tree produced by {@link ").s(file.parserName).c('#').s(lname).ln("}.");
				}
				w.ln(" * @param ctx the parse tree").ln(" * @return the visitor result").ln(" */");
			}
			w.s("Result visit").s(cap).s("(@NotNull ").s(file.contextClassName).c('.').s(cap).s("Context ctx);");
		}
		w.pop().nl().c('}');
	}

	/**
	 * Writes an empty base visitor.
	 *
	 * @param w destination writer
	 * @param file base-visitor file model
	 *
	 * @throws java.io.IOException when the writer cannot append
	 */
	static void emitBaseVisitorFile(DirectJavaWriter w, BaseVisitorFile file) throws IOException {
		DirectJavaMetadataEmitter.emitFileHeaderAndPkg(w, file.grammarFileName, file.ANTLRVersion, file.genPackage);
		if (file.header != null) { DirectJavaActionEmitter.emitAction(w, file.header, ""); w.nl(); }
		if (!file.compactListenerAndVisitor) w.ln("import org.antlr.v4.runtime.Token;");
		w.ln("import org.antlr.v4.runtime.misc.NotNull;").ln("import org.antlr.v4.runtime.tree.AbstractParseTreeVisitor;").nl()
			.ln("/**").s(" * This class provides an empty implementation of {@link ").s(file.grammarName).ln("Visitor},")
			.ln(" * which can be extended to create a visitor which only needs to handle a subset")
			.ln(" * of the available methods.").ln(" *")
			.ln(" * @param <Result> The return type of the visit operation. Use {@link Void} for")
			.ln(" * operations with no return type.").ln(" */")
			.s(file.accessLevel).s("class ").s(file.grammarName)
			.s("BaseVisitor<Result> extends AbstractParseTreeVisitor<Result> implements ").s(file.grammarName).ln("Visitor<Result> {").push("\t");
		boolean first = true;
		for (String lname : file.visitorNames) {
			if (!first) w.nl();
			first = false;
			String cap = DirectJavaWriter.capitalize(lname);
			if (!file.compactListenerAndVisitor) {
				w.ln("/**").ln(" * {@inheritDoc}").ln(" *")
					.ln(" * <p>The default implementation returns the result of calling")
					.ln(" * {@link #visitChildren} on {@code ctx}.</p>").ln(" */");
			}
			w.s("@Override public Result visit").s(cap).s("(@NotNull ").s(file.contextClassName).c('.').s(cap)
				.s("Context ctx) { return visitChildren(ctx); }");
		}
		w.pop().nl().c('}');
	}

	private static void emitListenerJavadoc(DirectJavaWriter w, String verb, String lname, String ruleName, String parserName)
			throws IOException {
		w.ln("/**");
		if (ruleName != null) {
			w.s(" * ").s(verb).s(" a parse tree produced by the {@code ").s(lname).ln("}")
				.s(" * labeled alternative in {@link ").s(parserName).c('#').s(ruleName).ln("}.");
		}
		else {
			w.s(" * ").s(verb).s(" a parse tree produced by {@link ").s(parserName).c('#').s(lname).ln("}.");
		}
		w.ln(" * @param ctx the parse tree").ln(" */");
	}

	private static void emitDefaultImplJavadoc(DirectJavaWriter w) throws IOException {
		w.ln("/**").ln(" * {@inheritDoc}").ln(" *").ln(" * <p>The default implementation does nothing.</p>").ln(" */");
	}
}
