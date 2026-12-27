/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.MutableInt;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.util.Map;

/**
 * Legacy {@link GrammarTreeVisitor} adapter computing per-alternative minimum
 * and maximum element frequencies by delegating to
 * {@link DirectElementFrequencies}.
 */
public class ElementFrequenciesVisitor extends GrammarTreeVisitor {
	/**
	 * This special value means "no set", and is used by {@link #combineMin}
	 * to ensure that an empty set (all zeros) is not merged with the results
	 * of the first alternative.
	 */
	private static final FrequencySet<String> SENTINEL = new FrequencySet<String>();

	final Grammar grammar;
	private final DirectElementFrequencies delegate;

	public ElementFrequenciesVisitor(Grammar grammar, TreeNodeStream input) {
		super(input);
		this.grammar = grammar;
		this.delegate = new DirectElementFrequencies(grammar);
	}

	int getFrequencyStackSize() {
		return delegate.getFrequencyStackSize();
	}

	FrequencySet<String> peekFrequencies() {
		return delegate.peekFrequencies();
	}

	FrequencySet<String> getMinFrequencies() {
		return delegate.getMinFrequencies();
	}

	/*
	 * Common
	 */

	/**
	 * Generate a frequency set as the union of two input sets. If an
	 * element is contained in both sets, the value for the output will be
	 * the maximum of the two input values.
	 *
	 * @param a The first set.
	 * @param b The second set.
	 * @return The union of the two sets, with the maximum value chosen
	 * whenever both sets contain the same key.
	 */
	protected static FrequencySet<String> combineMax(FrequencySet<String> a, FrequencySet<String> b) {
		FrequencySet<String> result = new FrequencySet<String>();
		for (Map.Entry<String, MutableInt> entry : a.entrySet()) {
			result.put(entry.getKey(), new MutableInt(entry.getValue().v));
		}

		for (Map.Entry<String, MutableInt> entry : b.entrySet()) {
			MutableInt slot = result.get(entry.getKey());
			if (slot == null) {
				result.put(entry.getKey(), new MutableInt(entry.getValue().v));
			}
			else if (entry.getValue().v > slot.v) {
				slot.v = entry.getValue().v;
			}
		}

		return result;
	}

	/**
	 * Generate a frequency set as the union of two input sets. If an
	 * element is contained in both sets, the value for the output will be
	 * the minimum of the two input values.
	 *
	 * @param a The first set.
	 * @param b The second set. If this set is {@link #SENTINEL}, it is treated
	 * as though no second set were provided.
	 * @return The union of the two sets, with the minimum value chosen
	 * whenever both sets contain the same key.
	 */
	protected static FrequencySet<String> combineMin(FrequencySet<String> a, FrequencySet<String> b) {
		if (b == SENTINEL) {
			return a;
		}

		assert a != SENTINEL;
		FrequencySet<String> result = new FrequencySet<String>();
		for (Map.Entry<String, MutableInt> entry : a.entrySet()) {
			int countA = entry.getValue().v;
			if (countA > 0) {
				String key = entry.getKey();
				result.put(key, new MutableInt(Math.min(countA, b.count(key))));
			}
		}
		for (Map.Entry<String, MutableInt> entry : b.entrySet()) {
			int countB = entry.getValue().v;
			if (countB > 0) {
				String key = entry.getKey();
				if (!result.containsKey(key)) {
					result.put(key, new MutableInt(Math.min(a.count(key), countB)));
				}
			}
		}

		return result;
	}

	/**
	 * Generate a frequency set as the union of two input sets, with the
	 * values clipped to a specified maximum value. If an element is
	 * contained in both sets, the value for the output, prior to clipping,
	 * will be the sum of the two input values.
	 *
	 * @param a The first set.
	 * @param b The second set.
	 * @param clip The maximum value to allow for any output.
	 * @return The sum of the two sets, with the individual elements clipped
	 * to the maximum value given by {@code clip}.
	 */
	protected static FrequencySet<String> combineAndClip(FrequencySet<String> a, FrequencySet<String> b, int clip) {
		FrequencySet<String> result = new FrequencySet<String>();
		for (Map.Entry<String, MutableInt> entry : a.entrySet()) {
			int count = entry.getValue().v;
			if (count > 0) {
				result.put(entry.getKey(), new MutableInt(Math.min(count, clip)));
			}
		}

		for (Map.Entry<String, MutableInt> entry : b.entrySet()) {
			int count = entry.getValue().v;
			if (count <= 0) {
				continue;
			}
			String key = entry.getKey();
			MutableInt slot = result.get(key);
			if (slot == null) {
				result.put(key, new MutableInt(Math.min(count, clip)));
			}
			else {
				slot.v = (int) Math.min((long) slot.v + (long) count, (long) clip);
			}
		}

		return result;
	}

	@Override
	public void tokenRef(TerminalAST ref) {
		delegate.tokenRef(ref);
	}

	@Override
	public void ruleRef(GrammarAST ref, ActionAST arg) {
		delegate.ruleRef(ref, arg);
	}

	@Override
	public void stringRef(TerminalAST ref) {
		delegate.stringRef(ref);
	}

	/*
	 * Parser rules
	 */

	@Override
	protected void enterAlternative(AltAST tree) {
		delegate.enterAlternative(tree);
	}

	@Override
	protected void exitAlternative(AltAST tree) {
		delegate.exitAlternative(tree);
	}

	@Override
	protected void enterElement(GrammarAST tree) {
		delegate.enterElement(tree);
	}

	@Override
	protected void exitElement(GrammarAST tree) {
		delegate.exitElement(tree);
	}

	@Override
	protected void enterBlockSet(GrammarAST tree) {
		delegate.enterBlockSet(tree);
	}

	@Override
	protected void exitBlockSet(GrammarAST tree) {
		delegate.exitBlockSet(tree);
	}

	@Override
	protected void exitSubrule(GrammarAST tree) {
		delegate.exitSubrule(tree);
	}

	/*
	 * Lexer rules
	 */

	@Override
	protected void enterLexerAlternative(GrammarAST tree) {
		delegate.enterLexerAlternative(tree);
	}

	@Override
	protected void exitLexerAlternative(GrammarAST tree) {
		delegate.exitLexerAlternative(tree);
	}

	@Override
	protected void enterLexerElement(GrammarAST tree) {
		delegate.enterLexerElement(tree);
	}

	@Override
	protected void exitLexerElement(GrammarAST tree) {
		delegate.exitLexerElement(tree);
	}

	@Override
	protected void exitLexerSubrule(GrammarAST tree) {
		delegate.exitLexerSubrule(tree);
	}
}
