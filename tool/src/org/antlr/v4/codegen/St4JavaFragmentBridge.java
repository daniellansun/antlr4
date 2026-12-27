/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.ExceptionClause;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftFactoredRuleFunction;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.LeftUnfactoredRuleFunction;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.decl.Decl;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Cold StringTemplate 4 bridge connecting {@link OutputModelWalker} to the
 * single-author Java codegen emitters ({@link DirectJavaRuleEmitter},
 * {@link DirectJavaOuterAltEmitter}, {@link DirectJavaChoiceEmitter}, and
 * {@link DirectJavaOpEmitter#emitDirectLl2Switch}).
 *
 * <p>Loaded strictly when a template declares the {@code _java} formal
 * parameter (never loaded on the direct Cold Tool path or for non-Java
 * targets). Splices already-walked child {@link ST} instances directly into
 * the fragment list (wrapping indented children with {@code _ind1}/{@code _ind2}
 * / {@code _ind3} and compact switch labels with {@code _casesCompact}) so
 * custom {@link Target} template overrides, {@link CodeGeneratorExtension}s,
 * and {@code -XdbgST} ({@code STViz}) work verbatim.</p>
 */
final class St4JavaFragmentBridge extends JavaChildEmitter {
	private final STGroup templates;
	private final ST st;
	final StringBuilder sb = new StringBuilder(256);
	final List<Object> parts = new ArrayList<Object>(16);

	St4JavaFragmentBridge(STGroup templates, ST st) {
		this.templates = templates;
		this.st = st;
	}

	static void populate(STGroup templates, Parser currentParser, OutputModelObject omo, ST st) {
		Parser parser = resolveParser(currentParser, omo);
		St4JavaFragmentBridge bridge = new St4JavaFragmentBridge(templates, st);
		DirectJavaWriter w = new DirectJavaWriter(bridge.sb, "\n", -1);
		try {
			if (!emitNode(w, parser, omo, bridge)) {
				return;
			}
		}
		catch (IOException ex) {
			// StringBuilder never throws IOException.
			throw new IllegalStateException(ex);
		}
		bridge.flushText();
		st.add("_java", bridge.parts);
	}

	private static boolean emitNode(DirectJavaWriter w, Parser parser, OutputModelObject omo,
									St4JavaFragmentBridge bridge) throws IOException {
		if (omo instanceof LeftRecursiveRuleFunction) {
			DirectJavaRuleEmitter.emitLeftRecursiveRuleBody(w, parser, (LeftRecursiveRuleFunction) omo, null, bridge);
		}
		else if (omo instanceof LeftFactoredRuleFunction) {
			DirectJavaRuleEmitter.emitLeftFactoredOrUnfactoredRuleBody(w, parser, (RuleFunction) omo, null, bridge, true);
		}
		else if (omo instanceof LeftUnfactoredRuleFunction) {
			DirectJavaRuleEmitter.emitLeftFactoredOrUnfactoredRuleBody(w, parser, (RuleFunction) omo, null, bridge, false);
		}
		else if (omo instanceof RuleFunction) {
			DirectJavaRuleEmitter.emitNormalRuleBody(w, parser, (RuleFunction) omo, null, bridge);
		}
		else if (omo instanceof DirectLL2Switch) {
			DirectJavaOpEmitter.emitDirectLl2Switch(w, (DirectLL2Switch) omo);
		}
		else if (omo instanceof CodeBlockForOuterMostAlt) {
			DirectJavaOuterAltEmitter.emitCodeBlockForOuterMostAlt(w, parser, (CodeBlockForOuterMostAlt) omo, null, bridge);
		}
		else if (omo instanceof CodeBlockForAlt) {
			DirectJavaOuterAltEmitter.emitCodeBlockForAlt(w, parser, (CodeBlockForAlt) omo, null, bridge);
		}
		else if (omo instanceof LL1OptionalBlock) {
			DirectJavaChoiceEmitter.emitLL1OptionalBlock(w, parser, (LL1OptionalBlock) omo, null, bridge);
		}
		else if (omo instanceof LL1AltBlock) {
			DirectJavaChoiceEmitter.emitLL1AltBlock(w, parser, (LL1AltBlock) omo, null, bridge);
		}
		else if (omo instanceof LL1OptionalBlockSingleAlt) {
			DirectJavaChoiceEmitter.emitLL1OptionalBlockSingleAlt(w, parser, (LL1OptionalBlockSingleAlt) omo, null, bridge);
		}
		else if (omo instanceof LL1StarBlockSingleAlt) {
			DirectJavaChoiceEmitter.emitLL1StarBlockSingleAlt(w, parser, (LL1StarBlockSingleAlt) omo, null, bridge);
		}
		else if (omo instanceof LL1PlusBlockSingleAlt) {
			DirectJavaChoiceEmitter.emitLL1PlusBlockSingleAlt(w, parser, (LL1PlusBlockSingleAlt) omo, null, bridge);
		}
		else if (omo instanceof OptionalBlock) {
			DirectJavaChoiceEmitter.emitOptionalBlock(w, parser, (OptionalBlock) omo, null, bridge);
		}
		else if (omo instanceof AltBlock) {
			DirectJavaChoiceEmitter.emitAltBlock(w, parser, (AltBlock) omo, null, bridge);
		}
		else if (omo instanceof StarBlock) {
			DirectJavaChoiceEmitter.emitStarBlock(w, parser, (StarBlock) omo, null, bridge);
		}
		else if (omo instanceof PlusBlock) {
			DirectJavaChoiceEmitter.emitPlusBlock(w, parser, (PlusBlock) omo, null, bridge);
		}
		else {
			return false;
		}
		return true;
	}

	private static Parser resolveParser(Parser currentParser, OutputModelObject omo) {
		if (currentParser != null) {
			return currentParser;
		}
		if (omo != null && omo.factory != null && omo.factory.getController() != null) {
			OutputModelObject root = omo.factory.getController().root;
			if (root instanceof ParserFile && ((ParserFile) root).parser != null) {
				return ((ParserFile) root).parser;
			}
			if (root instanceof Parser) {
				return (Parser) root;
			}
		}
		return null;
	}

	@Override
	void emitNamedAction(DirectJavaWriter w, Map<String, Action> namedActions, String key) {
		ST child = getStMap(st, "namedActions").get(key);
		if (child != null) {
			appendSt(w, child);
		}
	}

	@Override
	void emitDecls(DirectJavaWriter w, String attrName, Collection<? extends Decl> decls,
				   String sep, boolean leadingSep) throws IOException {
		List<ST> list = getStList(st, attrName);
		boolean newlineSep = "\n".equals(sep);
		for (int i = 0, n = list.size(); i < n; i++) {
			if (i > 0 || leadingSep) {
				if (newlineSep) w.nl();
				else w.s(sep);
			}
			appendSt(w, list.get(i));
		}
	}

	@Override
	void emitOpList(DirectJavaWriter w, String attrName, List<? extends SrcOp> ops,
					boolean separateWithNewline) throws IOException {
		if (ops == null) {
			return;
		}
		List<ST> list = getStList(st, attrName);
		String indent = w.currentIndent();
		if (!separateWithNewline && w.isAtStartOfLine() && !indent.isEmpty()) {
			emitIndentedOpBatch(w, ops, list, indent);
			return;
		}
		int stIdx = 0;
		boolean emitted = false;
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op == null) {
				continue;
			}
			ST child = stIdx < list.size() ? list.get(stIdx++) : null;
			boolean empty = DirectJavaOpEmitter.isEmptyOp(op);
			if (!emitted && empty) {
				continue;
			}
			if (emitted && separateWithNewline) {
				w.nl();
			}
			if (!empty && child != null) {
				appendSt(w, child);
				emitted = true;
			}
		}
	}

	private void emitIndentedOpBatch(DirectJavaWriter w, List<? extends SrcOp> ops,
									 List<ST> list, String indent) {
		int stIdx = 0;
		List<ST> batch = null;
		for (int i = 0, n = ops.size(); i < n; i++) {
			SrcOp op = ops.get(i);
			if (op == null) {
				continue;
			}
			ST child = stIdx < list.size() ? list.get(stIdx++) : null;
			if (DirectJavaOpEmitter.isEmptyOp(op) || child == null) {
				continue;
			}
			if (batch == null) {
				batch = new ArrayList<ST>(ops.size() - i);
			}
			batch.add(child);
		}
		if (batch != null) {
			flushText();
			parts.add(wrapIndented(batch, indent));
			w.markMidLine();
		}
	}

	@Override
	void emitOpAt(DirectJavaWriter w, String attrName, List<? extends SrcOp> ops, int index) {
		if (ops == null || index < 0 || index >= ops.size() || ops.get(index) == null) {
			return;
		}
		int stIdx = 0;
		for (int i = 0; i < index; i++) {
			if (ops.get(i) != null) {
				stIdx++;
			}
		}
		List<ST> list = getStList(st, attrName);
		if (stIdx < list.size()) {
			appendSt(w, list.get(stIdx));
		}
	}

	@Override
	void emitSingleOp(DirectJavaWriter w, String attrName, SrcOp op) {
		ST child = getSt(st, attrName);
		if (child != null) {
			appendSt(w, child);
		}
	}

	@Override
	void emitExceptions(DirectJavaWriter w, List<ExceptionClause> exceptions) throws IOException {
		List<ST> list = getStList(st, "exceptions");
		for (int i = 0, n = list.size(); i < n; i++) {
			if (i > 0) w.nl();
			appendSt(w, list.get(i));
		}
	}

	@Override
	void emitFinallyAction(DirectJavaWriter w, Action finallyAction) {
		ST child = getSt(st, "finallyAction");
		if (child != null) {
			appendSt(w, child);
		}
	}

	@Override
	void emitOutlinedHelpers(DirectJavaWriter w, RuleFunction rf, boolean trailingNewline) throws IOException {
		emitHelperGroup(w, getStList(st, "outlinedInSetHelpers"), trailingNewline);
		emitHelperGroup(w, getStList(st, "outlinedAltHelpers"), trailingNewline);
		emitHelperGroup(w, getStList(st, "directLl2Switches"), trailingNewline);
	}

	@Override
	void emitCompactCases(DirectJavaWriter w, String[] ttypes) throws IOException {
		ST casesSt = templates.getInstanceOf("_casesCompact");
		if (casesSt != null) {
			casesSt.add("ttypes", ttypes);
			appendSt(w, casesSt);
			return;
		}
		for (int i = 0; i < ttypes.length; i++) {
			if (i > 0) {
				w.c(' ');
			}
			w.s("case ").s(ttypes[i]).c(':');
		}
	}

	private void emitHelperGroup(DirectJavaWriter w, List<ST> list, boolean trailingNewline) throws IOException {
		for (int i = 0, n = list.size(); i < n; i++) {
			if (!trailingNewline) w.nl();
			appendSt(w, list.get(i));
			if (trailingNewline) w.nl();
		}
	}

	private void appendSt(DirectJavaWriter w, ST child) {
		flushText();
		String indent = w.currentIndent();
		if (w.isAtStartOfLine() && !indent.isEmpty()) {
			parts.add(wrapIndented(child, indent));
		}
		else {
			parts.add(child);
		}
		w.markMidLine();
	}

	/**
	 * Wraps {@code child} (a single {@link ST} or a {@code List<ST>} batch) in
	 * {@code _ind1}/{@code _ind2}/{@code _ind3} templates matching the tab-only
	 * {@code indent} pushed by {@code DirectJava*Emitter} callers.
	 */
	private Object wrapIndented(Object child, String indent) {
		assert isTabsOnly(indent) : "St4JavaFragmentBridge requires tab-only indent: " + indent;
		int len = indent.length();
		if (len == 1) {
			return wrapOne("_ind1", child);
		}
		if (len == 2) {
			return wrapOne("_ind2", child);
		}
		if (len == 3) {
			return wrapOne("_ind3", child);
		}
		return wrapIndented(wrapOne("_ind3", child), indent.substring(3));
	}

	private Object wrapOne(String wrapperName, Object child) {
		ST wrapper = templates.getInstanceOf(wrapperName);
		if (wrapper == null) {
			return child;
		}
		wrapper.add("x", child);
		return wrapper;
	}

	static boolean isTabsOnly(String indent) {
		for (int i = 0, n = indent.length(); i < n; i++) {
			if (indent.charAt(i) != '\t') {
				return false;
			}
		}
		return true;
	}

	void flushText() {
		int len = sb.length();
		if (len == 0) {
			return;
		}
		// Split a trailing '\n' into its own part so FastAutoIndentWriter resets
		// charPosition to 0 at every line boundary before wrapped child templates.
		if (len > 1 && sb.charAt(len - 1) == '\n') {
			parts.add(sb.substring(0, len - 1));
			parts.add("\n");
		}
		else {
			parts.add(sb.toString());
		}
		sb.setLength(0);
	}

	private static ST getSt(ST st, String attrName) {
		Object attr = st.getAttribute(attrName);
		return attr instanceof ST ? (ST) attr : null;
	}

	@SuppressWarnings("unchecked")
	private static List<ST> getStList(ST st, String attrName) {
		Object attr = st.getAttribute(attrName);
		if (attr == null) {
			return Collections.emptyList();
		}
		if (attr instanceof ST) {
			return Collections.singletonList((ST) attr);
		}
		if (attr instanceof List<?>) {
			return (List<ST>) attr;
		}
		return Collections.emptyList();
	}

	@SuppressWarnings("unchecked")
	private static Map<Object, ST> getStMap(ST st, String attrName) {
		Object attr = st.getAttribute(attrName);
		return attr instanceof Map<?, ?> ? (Map<Object, ST>) attr : Collections.<Object, ST>emptyMap();
	}
}
