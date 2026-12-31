/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.StarBlockAST;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Standard-library {@code @inline} grammar macro definitions and AST node
 * factories shared by {@link ParameterizedRuleExpander} and
 * {@link ParameterizedAstCloner}.
 *
 * @since 4.13.2.25
 */
final class ParameterizedStdMacros {
	static final Set<String> STDLIB_MACRO_NAMES;
	static {
		Set<String> s = new LinkedHashSet<String>();
		Collections.addAll(s,
			"separatedList", "separatedNonEmptyList",
			"optTrailingList", "optTrailingNonEmptyList", "delimited");
		STDLIB_MACRO_NAMES = Collections.unmodifiableSet(s);
	}

	private ParameterizedStdMacros() {
	}

	static void register(Grammar g,
						 Set<String> occupiedNames,
						 Map<String, ParameterizedRuleExpander.TemplateDef> templates)
	{
		if (!occupiedNames.contains("delimited")) {
			// delimited<OPEN, X, CLOSE> @inline : OPEN X CLOSE ;
			BlockAST blk = makeBlock(g, makeAlt(g, makeRuleRef(g, "OPEN"), makeRuleRef(g, "X"), makeRuleRef(g, "CLOSE")));
			templates.put("delimited",
				new ParameterizedRuleExpander.TemplateDef("delimited", listOf("OPEN", "X", "CLOSE"), null, blk, true));
		}
		if (!occupiedNames.contains("separatedNonEmptyList")) {
			// separatedNonEmptyList<SEP, X> @inline : X (SEP X)* ;
			BlockAST blk = makeBlock(g, makeAlt(g, makeRuleRef(g, "X"),
				makeClosure(g, makeBlock(g, makeAlt(g, makeRuleRef(g, "SEP"), makeRuleRef(g, "X"))))));
			templates.put("separatedNonEmptyList",
				new ParameterizedRuleExpander.TemplateDef("separatedNonEmptyList", listOf("SEP", "X"), null, blk, true));
		}
		if (!occupiedNames.contains("separatedList")) {
			// separatedList<SEP, X> @inline : (X (SEP X)*)? ;
			BlockAST inner = makeBlock(g, makeAlt(g, makeRuleRef(g, "X"),
				makeClosure(g, makeBlock(g, makeAlt(g, makeRuleRef(g, "SEP"), makeRuleRef(g, "X"))))));
			BlockAST blk = makeBlock(g, makeAlt(g, makeOptional(g, inner)));
			templates.put("separatedList",
				new ParameterizedRuleExpander.TemplateDef("separatedList", listOf("SEP", "X"), null, blk, true));
		}
		if (!occupiedNames.contains("optTrailingNonEmptyList")) {
			// optTrailingNonEmptyList<SEP, X> @inline : X (SEP X)* SEP? ;
			BlockAST blk = makeBlock(g, makeAlt(g,
				makeRuleRef(g, "X"),
				makeClosure(g, makeBlock(g, makeAlt(g, makeRuleRef(g, "SEP"), makeRuleRef(g, "X")))),
				makeOptional(g, makeBlock(g, makeAlt(g, makeRuleRef(g, "SEP"))))));
			templates.put("optTrailingNonEmptyList",
				new ParameterizedRuleExpander.TemplateDef("optTrailingNonEmptyList", listOf("SEP", "X"), null, blk, true));
		}
		if (!occupiedNames.contains("optTrailingList")) {
			// optTrailingList<SEP, X> @inline : (X (SEP X)* SEP?)? ;
			BlockAST inner = makeBlock(g, makeAlt(g,
				makeRuleRef(g, "X"),
				makeClosure(g, makeBlock(g, makeAlt(g, makeRuleRef(g, "SEP"), makeRuleRef(g, "X")))),
				makeOptional(g, makeBlock(g, makeAlt(g, makeRuleRef(g, "SEP"))))));
			BlockAST blk = makeBlock(g, makeAlt(g, makeOptional(g, inner)));
			templates.put("optTrailingList",
				new ParameterizedRuleExpander.TemplateDef("optTrailingList", listOf("SEP", "X"), null, blk, true));
		}
	}

	static CommonToken syntheticToken(Grammar g, int type, String text) {
		CommonToken t = new CommonToken(type, text);
		if (g != null && g.ast != null && g.ast.token != null) {
			t.setInputStream(g.ast.token.getInputStream());
		}
		return t;
	}

	static BlockAST makeBlock(Grammar g, AltAST alt) {
		BlockAST b = new BlockAST(syntheticToken(g, ANTLRParser.BLOCK, "BLOCK"));
		b.g = g;
		b.addChild(alt);
		return b;
	}

	static AltAST makeAlt(Grammar g, GrammarAST... elems) {
		AltAST a = new AltAST(syntheticToken(g, ANTLRParser.ALT, "ALT"));
		a.g = g;
		for (GrammarAST e : elems) {
			a.addChild(e);
		}
		return a;
	}

	static RuleRefAST makeRuleRef(Grammar g, String name) {
		RuleRefAST r = new RuleRefAST(syntheticToken(g, ANTLRParser.RULE_REF, name));
		r.g = g;
		return r;
	}

	static GrammarAST makeOptional(Grammar g, BlockAST body) {
		OptionalBlockAST opt = new OptionalBlockAST(
			ANTLRParser.OPTIONAL, syntheticToken(g, ANTLRParser.OPTIONAL, "?"), null);
		opt.g = g;
		opt.addChild(body);
		return opt;
	}

	static GrammarAST makeClosure(Grammar g, BlockAST body) {
		StarBlockAST star = new StarBlockAST(
			ANTLRParser.CLOSURE, syntheticToken(g, ANTLRParser.CLOSURE, "*"), null);
		star.g = g;
		star.addChild(body);
		return star;
	}

	static GrammarAST makeEpsilon(Grammar g) {
		GrammarAST eps = new GrammarAST(syntheticToken(g, ANTLRParser.EPSILON, "EPSILON"));
		eps.g = g;
		return eps;
	}

	private static List<String> listOf(String... items) {
		List<String> list = new ArrayList<String>(items.length);
		Collections.addAll(list, items);
		return list;
	}
}
