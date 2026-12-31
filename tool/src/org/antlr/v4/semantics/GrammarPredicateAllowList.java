/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.semantics;

import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.tool.Grammar;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Immutable per-grammar symbol, channel, and qualifier lookup context for
 * evaluating {@link PredicateAllowListMatcher} allow-list predicates
 * across code generation and {@code -perf-lint} passes without rebuilding
 * lookup tables per predicate.
 *
 * @since 4.13.2.25
 */
public final class GrammarPredicateAllowList {
	private final Map<String, Integer> symbolicTokens;
	private final Map<String, Integer> channels;
	private final Set<String> qualifiers;
	private final String tokenVocab;

	private GrammarPredicateAllowList(Map<String, Integer> symbolicTokens,
									  Map<String, Integer> channels,
									  Set<String> qualifiers,
									  String tokenVocab)
	{
		this.symbolicTokens = symbolicTokens;
		this.channels = channels;
		this.qualifiers = qualifiers;
		this.tokenVocab = tokenVocab;
	}

	/**
	 * Builds a reusable predicate allow-list context bound to {@code g}.
	 *
	 * @param g the grammar whose token symbols, channels, and recognizer
	 *          names define the allowed predicate scope, or {@code null}
	 * @return an immutable allow-list evaluator for {@code g}
	 */
	public static GrammarPredicateAllowList forGrammar(Grammar g) {
		String tokenVocab = g != null ? g.getOptionString("tokenVocab") : null;
		return new GrammarPredicateAllowList(
			buildSymbolicTokenMap(g),
			buildChannelMap(g),
			buildAllowedQualifiers(g, tokenVocab),
			tokenVocab);
	}

	/**
	 * Returns {@code true} if {@code predicateText} matches the runtime's
	 * closed allow-list within this grammar's symbol and qualifier scope.
	 *
	 * @param predicateText semantic predicate source text, or {@code null}
	 * @return {@code true} if {@code predicateText} is allow-listed
	 */
	public boolean isAllowListed(String predicateText) {
		return predicateText != null
			&& PredicateAllowListMatcher.isAllowListed(
				predicateText, symbolicTokens, channels, qualifiers, tokenVocab);
	}

	/**
	 * Returns {@code true} if {@code predicateText} matches the runtime's
	 * closed allow-list and exclusively inspects strictly forward lookahead
	 * ({@code k >= 1}) with zero lookbehind ({@code k <= 0}).
	 *
	 * @param predicateText semantic predicate source text, or {@code null}
	 * @return {@code true} if {@code predicateText} is allow-listed and strictly forward-only
	 * @since 4.13.2.25
	 */
	public boolean isForwardOnlyAllowListed(String predicateText) {
		return predicateText != null
			&& PredicateAllowListMatcher.isForwardOnlyAllowListed(
				predicateText, symbolicTokens, channels, qualifiers, tokenVocab);
	}

	/**
	 * Evaluates an allow-listed semantic predicate read-only against
	 * {@code stream} within this grammar's resolved symbol and channel scope.
	 *
	 * @param predicateText semantic predicate source text, or {@code null}
	 * @param stream token stream positioned at the current lookahead point
	 * @return {@link Boolean#TRUE} or {@link Boolean#FALSE} when allow-listed
	 *         and statically evaluable, or {@code null} when un-allow-listed
	 *         or unevaluable
	 * @since 4.13.2.25
	 */
	public Boolean evaluate(String predicateText, TokenStream stream) {
		if (predicateText == null || stream == null) {
			return null;
		}
		return PredicateAllowListMatcher.evaluateAllowListed(
			predicateText, symbolicTokens, channels, qualifiers, stream);
	}

	private static Map<String, Integer> buildSymbolicTokenMap(Grammar g) {
		Map<String, Integer> map = new HashMap<String, Integer>();
		if (g != null) {
			for (Map.Entry<String, Integer> e : g.tokenNameToTypeMap.entrySet()) {
				String key = e.getKey();
				Integer val = e.getValue();
				if (key != null && !key.isEmpty() && val != null && isValidJavaIdentifier(key)) {
					map.put(key, val);
				}
			}
		}
		return map;
	}

	private static Map<String, Integer> buildChannelMap(Grammar g) {
		Map<String, Integer> map = new HashMap<String, Integer>();
		if (g == null) {
			return map;
		}
		map.putAll(g.channelNameToValueMap);
		if (g.implicitLexer != null) {
			map.putAll(g.implicitLexer.channelNameToValueMap);
		}
		return map;
	}

	private static Set<String> buildAllowedQualifiers(Grammar g, String tokenVocab) {
		Set<String> qualifiers = new HashSet<String>();
		if (g == null) {
			return qualifiers;
		}
		if (g.name != null && !g.name.isEmpty()) {
			qualifiers.add(g.name);
		}
		String recogName = g.getRecognizerName();
		if (recogName != null && !recogName.isEmpty()) {
			qualifiers.add(recogName);
		}
		if (tokenVocab != null && !tokenVocab.isEmpty()) {
			qualifiers.add(tokenVocab);
		}
		if (g.implicitLexer != null) {
			String lexName = g.implicitLexer.getRecognizerName();
			if (lexName != null && !lexName.isEmpty()) {
				qualifiers.add(lexName);
			}
		}
		return qualifiers;
	}

	private static boolean isValidJavaIdentifier(String name) {
		if (!Character.isJavaIdentifierStart(name.charAt(0))) {
			return false;
		}
		for (int i = 1, n = name.length(); i < n; i++) {
			if (!Character.isJavaIdentifierPart(name.charAt(i))) {
				return false;
			}
		}
		return true;
	}
}
