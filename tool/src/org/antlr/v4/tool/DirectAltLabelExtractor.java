/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.misc.Utils;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Direct O(alts) / O(nodes) grammar AST extractors replacing ANTLR 3
 * {@link GrammarTreeVisitor}-based queries ({@link Grammar.AltLabelVisitor}
 * and {@link Grammar#getStringLiterals()}) without classloading
 * {@code GrammarTreeVisitor}.
 */
final class DirectAltLabelExtractor {
	private DirectAltLabelExtractor() {
	}

	/**
	 * Returns the unlabeled alternatives.
	 *
	 * @param ast grammar AST to convert or walk
	 * @return the unlabeled alternatives
	 */
	static List<AltAST> getUnlabeledAlternatives(RuleAST ast) {
		List<AltAST> unlabeled = new ArrayList<AltAST>();
		GrammarAST block = findRuleBlock(ast);
		if (block == null) {
			return unlabeled;
		}
		int n = block.getChildCount();
		for (int i = 0; i < n; i++) {
			GrammarAST child = (GrammarAST) block.getChild(i);
			if (child instanceof AltAST) {
				AltAST alt = (AltAST) child;
				if (alt.altLabel == null) {
					unlabeled.add(alt);
				}
			}
		}
		return unlabeled;
	}

	/**
	 * Returns the labeled alternatives.
	 *
	 * @param ast grammar AST to convert or walk
	 * @return the labeled alternatives
	 */
	static Map<String, List<Tuple2<Integer, AltAST>>> getLabeledAlternatives(RuleAST ast) {
		Map<String, List<Tuple2<Integer, AltAST>>> labeled =
			new LinkedHashMap<String, List<Tuple2<Integer, AltAST>>>();
		GrammarAST block = findRuleBlock(ast);
		if (block == null) {
			return labeled;
		}
		int n = block.getChildCount();
		int altNum = 1;
		for (int i = 0; i < n; i++) {
			GrammarAST child = (GrammarAST) block.getChild(i);
			if (child instanceof AltAST) {
				AltAST alt = (AltAST) child;
				if (alt.altLabel != null) {
					List<Tuple2<Integer, AltAST>> list = Utils.getOrCreateList(labeled, alt.altLabel.getText());
					list.add(Tuple.create(altNum, alt));
				}
				altNum++;
			}
		}
		return labeled;
	}

	/**
	 * Collects string literals.
	 *
	 * @param ast grammar AST to convert or walk
	 * @param errMgr error manager that receives diagnostics
	 * @return the resulting {@code Set}
	 */
	static Set<String> collectStringLiterals(GrammarRootAST ast, ErrorManager errMgr) {
		final Set<String> strings = new LinkedHashSet<String>();
		if (ast == null) {
			return strings;
		}
		DirectGrammarAstHandler collector = new DirectGrammarAstHandler() {
			@Override
			public void stringRef(TerminalAST ref) {
				strings.add(ref.getText());
			}
		};
		try {
			DirectGrammarAstWalker.visitGrammar(ast, collector);
			return strings;
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape fallback) {
			return LegacyStringLiteralFallback.collect(ast, errMgr);
		}
	}

	private static GrammarAST findRuleBlock(RuleAST ast) {
		if (ast == null) {
			return null;
		}
		return (GrammarAST) ast.getFirstChildWithType(ANTLRParser.BLOCK);
	}

	private static final class LegacyStringLiteralFallback {
		/**
		 * Collect.
		 *
		 * @param ast grammar AST to convert or walk
		 * @param errMgr error manager that receives diagnostics
		 * @return the resulting {@code Set}
		 */
		static Set<String> collect(GrammarRootAST ast, final ErrorManager errMgr) {
			final Set<String> strings = new LinkedHashSet<String>();
			GrammarTreeVisitor collector = new GrammarTreeVisitor() {
				@Override
				public void stringRef(TerminalAST ref) {
					strings.add(ref.getText());
				}

				@Override
				public ErrorManager getErrorManager() {
					return errMgr;
				}
			};
			collector.visitGrammar(ast);
			return strings;
		}
	}
}
