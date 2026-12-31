/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared parser minterm alphabet compressor and concrete token-witness
 * synthesizer reused by static conflict diagnosis ({@code NG6}) and declarative
 * {@code .messages} witness generation ({@code NG8}).
 *
 * @since 4.13.2.25
 */
public final class WitnessSentenceBuilder {

	/** Hard upper bound on concrete witness token count. */
	public static final int MAX_WITNESS_TOKENS = 256;

	private WitnessSentenceBuilder() {
	}

	/**
	 * Compresses parser token types {@code 1..atn.maxTokenType} into equivalent
	 * transition minterm representatives (reducing BFS alphabet branching
	 * {@code 5-20x}).
	 *
	 * @param atn parser ATN
	 * @return sorted representative token types (one per minterm class)
	 * @since 4.13.2.25
	 */
	public static int[] computeParserTokenRepresentatives(ATN atn) {
		int maxTok = atn != null ? atn.maxTokenType : 0;
		if (maxTok <= 0) {
			return new int[0];
		}
		if (maxTok <= 16) {
			int[] all = new int[maxTok];
			for (int i = 0; i < maxTok; i++) {
				all[i] = i + 1;
			}
			return all;
		}
		// Partition tokens by identical membership across all ATN transition labels
		long[] sig1 = new long[maxTok + 1];
		long[] sig2 = new long[maxTok + 1];
		int labelId = 1;
		for (int i = 0, n = atn.states.size(); i < n; i++) {
			ATNState s = atn.states.get(i);
			if (s == null) {
				continue;
			}
			for (int ti = 0, nt = s.getNumberOfTransitions(); ti < nt; ti++) {
				Transition tr = s.transition(ti);
				if (tr.isEpsilon()) {
					continue;
				}
				IntervalSet label = tr.label();
				if (label == null) {
					continue;
				}
				long h1 = mix64(labelId * 0x9E3779B97F4A7C15L);
				long h2 = mix64((labelId + 17) * 0xBF58476D1CE4E5B9L);
				labelId++;
				boolean invert = tr instanceof NotSetTransition;
				for (int t = 1; t <= maxTok; t++) {
					if (label.contains(t) != invert) {
						sig1[t] ^= h1;
						sig2[t] ^= h2;
					}
				}
			}
		}
		Map<String, Integer> seen = new HashMap<String, Integer>(Math.min(maxTok, 64));
		int[] reps = new int[maxTok];
		int count = 0;
		for (int t = 1; t <= maxTok; t++) {
			String key = sig1[t] + ":" + sig2[t];
			if (!seen.containsKey(key)) {
				seen.put(key, Integer.valueOf(t));
				reps[count++] = t;
			}
		}
		return Arrays.copyOf(reps, count);
	}

	/**
	 * Builds a {@link CommonTokenStream} containing concrete tokens for
	 * {@code tokenTypes} (clamped at {@value #MAX_WITNESS_TOKENS}, excluding any
	 * embedded {@link Token#EOF}).
	 *
	 * @param g parser or combined grammar
	 * @param tokenTypes sequence of parser token type IDs
	 * @return filled {@link CommonTokenStream} ready for interpretation
	 * @since 4.13.2.25
	 */
	public static CommonTokenStream toTokenStream(Grammar g, int[] tokenTypes) {
		int limit = tokenTypes != null ? Math.min(tokenTypes.length, MAX_WITNESS_TOKENS) : 0;
		List<Token> list = new ArrayList<Token>(limit);
		for (int i = 0; i < limit; i++) {
			int t = tokenTypes[i];
			if (t <= 0) {
				continue;
			}
			String text = sampleTextForToken(g, t);
			CommonToken ct = new CommonToken(t, text);
			ct.setTokenIndex(list.size());
			list.add(ct);
		}
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(list));
		cts.fill();
		return cts;
	}

	/**
	 * Synthesizes a space-separated concrete source text string for
	 * {@code tokenTypes} suitable for combined-grammar lexer realizability
	 * verification.
	 *
	 * @param g parser or combined grammar
	 * @param tokenTypes token type sequence
	 * @return concrete text string
	 * @since 4.13.2.25
	 */
	public static String toConcreteSourceText(Grammar g, int[] tokenTypes) {
		if (tokenTypes == null || tokenTypes.length == 0) {
			return "";
		}
		StringBuilder sb = new StringBuilder(tokenTypes.length * 6);
		int limit = Math.min(tokenTypes.length, MAX_WITNESS_TOKENS);
		for (int i = 0; i < limit; i++) {
			int t = tokenTypes[i];
			if (t <= 0) {
				continue;
			}
			if (sb.length() > 0) {
				sb.append(' ');
			}
			sb.append(sampleTextForToken(g, t));
		}
		return sb.toString();
	}

	/**
	 * Formats {@code tokenTypes} as a compact human-readable token witness
	 * string using {@link Grammar#getVocabulary()} (e.g. {@code 'if' '(' ID ')'}).
	 *
	 * @param g parser or combined grammar
	 * @param tokenTypes token type sequence
	 * @return formatted token display string
	 * @since 4.13.2.25
	 */
	public static String formatTokenDisplay(Grammar g, int[] tokenTypes) {
		if (tokenTypes == null || tokenTypes.length == 0) {
			return "<empty>";
		}
		Vocabulary vocab = g.getVocabulary();
		StringBuilder sb = new StringBuilder(tokenTypes.length * 6);
		int limit = Math.min(tokenTypes.length, MAX_WITNESS_TOKENS);
		for (int i = 0; i < limit; i++) {
			int t = tokenTypes[i];
			if (t <= 0) {
				continue;
			}
			if (sb.length() > 0) {
				sb.append(' ');
			}
			String lit = vocab.getLiteralName(t);
			if (lit != null) {
				sb.append(lit);
			}
			else {
				String sym = vocab.getSymbolicName(t);
				sb.append(sym != null ? sym : ("T" + t));
			}
		}
		return sb.length() > 0 ? sb.toString() : "<empty>";
	}

	/**
	 * Returns a concrete lexable text sample for token type {@code tokenType},
	 * synthesizing from the implicit lexer ATN when available.
	 *
	 * @param g owning grammar
	 * @param tokenType positive token type ID
	 * @return sample lexeme text
	 * @since 4.13.2.25
	 */
	public static String sampleTextForToken(Grammar g, int tokenType) {
		Vocabulary vocab = g.getVocabulary();
		String lit = vocab.getLiteralName(tokenType);
		if (lit != null && lit.length() >= 2 && lit.charAt(0) == '\'' && lit.charAt(lit.length() - 1) == '\'') {
			return org.antlr.v4.misc.CharSupport.getStringFromGrammarStringLiteral(lit);
		}
		if (g.implicitLexer != null && g.implicitLexer.atn != null) {
			String lexed = synthesizeShortestLexeme(g.implicitLexer, tokenType);
			if (lexed != null && !lexed.isEmpty()) {
				return lexed;
			}
		}
		String sym = vocab.getSymbolicName(tokenType);
		if (sym == null) {
			return "t" + tokenType;
		}
		if (sym.contains("INT") || sym.contains("NUM") || sym.contains("DIGIT")) {
			return "1";
		}
		if (sym.contains("STR")) {
			return "\"s\"";
		}
		return sym.toLowerCase(java.util.Locale.ROOT);
	}

	private static String synthesizeShortestLexeme(LexerGrammar lg, int tokenType) {
		ATN atn = lg.atn;
		if (atn == null || atn.ruleToTokenType == null) {
			return null;
		}
		int ruleIdx = -1;
		for (int r = 0; r < atn.ruleToTokenType.length; r++) {
			if (atn.ruleToTokenType[r] == tokenType) {
				ruleIdx = r;
				break;
			}
		}
		if (ruleIdx < 0 || ruleIdx >= atn.ruleToStartState.length) {
			return null;
		}
		RuleStartState start = atn.ruleToStartState[ruleIdx];
		if (start == null) {
			return null;
		}
		// Shortest BFS in lexer ATN from start to RuleStopState (capped at 256 states)
		ArrayDeque<ATNState> q = new ArrayDeque<ATNState>(32);
		ArrayDeque<String> textQ = new ArrayDeque<String>(32);
		BitSet visited = new BitSet(atn.states.size());
		q.add(start);
		textQ.add("");
		visited.set(start.stateNumber);
		int steps = 0;
		while (!q.isEmpty() && steps++ < 256) {
			ATNState s = q.poll();
			String cur = textQ.poll();
			if (s instanceof RuleStopState) {
				return cur;
			}
			for (int i = 0, n = s.getNumberOfTransitions(); i < n; i++) {
				Transition tr = s.transition(i);
				ATNState tgt = tr.target;
				if (tgt == null || visited.get(tgt.stateNumber)) {
					continue;
				}
				if (tr.isEpsilon()) {
					visited.set(tgt.stateNumber);
					q.add(tgt);
					textQ.add(cur);
				}
				else {
					int cp = pickPrintableChar(tr);
					if (cp > 0 && cur.length() < 32) {
						visited.set(tgt.stateNumber);
						q.add(tgt);
						textQ.add(cur + (char) cp);
					}
				}
			}
		}
		return null;
	}

	private static int pickPrintableChar(Transition tr) {
		for (int c = 'a'; c <= 'z'; c++) {
			if (tr.matches(c, 0, Character.MAX_CODE_POINT)) return c;
		}
		for (int c = '0'; c <= '9'; c++) {
			if (tr.matches(c, 0, Character.MAX_CODE_POINT)) return c;
		}
		for (int c = 33; c <= 126; c++) {
			if (tr.matches(c, 0, Character.MAX_CODE_POINT)) return c;
		}
		return -1;
	}

	private static long mix64(long z) {
		z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
		z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
		return z ^ (z >>> 31);
	}
}
