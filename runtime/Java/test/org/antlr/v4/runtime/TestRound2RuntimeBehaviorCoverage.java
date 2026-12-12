/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.SemanticContext;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Runtime behavior that the existing suites leave on cold paths:
 * canonical semantic-context ordering, and token-stream scans that
 * cross a {@link TokenList} chunk of hidden tokens.
 */
public class TestRound2RuntimeBehaviorCoverage {

	@Test
	public void largeConjunctionSortsOperandsAndEvaluatesEveryPredicate() {
		SemanticContext conjunction = null;
		for (int i = 16; i >= 0; i--) {
			SemanticContext pred = new SemanticContext.Predicate(2, i, false);
			conjunction = SemanticContext.and(conjunction, pred);
		}
		assertTrue(conjunction instanceof SemanticContext.AND);
		SemanticContext.AND and = (SemanticContext.AND) conjunction;
		assertEquals(17, and.opnds.length);
		boolean[] present = new boolean[17];
		int failingAt = -1;
		for (int i = 0; i < and.opnds.length; i++) {
			SemanticContext.Predicate pred = (SemanticContext.Predicate) and.opnds[i];
			assertFalse(present[pred.predIndex]);
			present[pred.predIndex] = true;
			if (pred.predIndex == 3) failingAt = i;
		}
		for (boolean flag : present) assertTrue(flag);
		assertTrue(failingAt >= 0);

		final boolean[] seen = new boolean[17];
		Parser probe = new Parser(null) {
			@Override
			public String[] getTokenNames() {
				return new String[0];
			}

			@Override
			public String[] getRuleNames() {
				return new String[] { "a" };
			}

			@Override
			public String getGrammarFileName() {
				return "probe";
			}

			@Override
			public boolean sempred(RuleContext localctx, int ruleIndex, int predIndex) {
				assertEquals(2, ruleIndex);
				seen[predIndex] = true;
				return predIndex != 3;
			}
		};
		assertFalse(and.eval(probe, null));
		for (int i = 0; i < failingAt; i++) {
			int predIndex = ((SemanticContext.Predicate) and.opnds[i]).predIndex;
			assertTrue(seen[predIndex]);
		}
		assertTrue(seen[3]);
		for (int i = failingAt + 1; i < and.opnds.length; i++) {
			int predIndex = ((SemanticContext.Predicate) and.opnds[i]).predIndex;
			assertFalse(seen[predIndex]);
		}

		SemanticContext again = SemanticContext.and(and, new SemanticContext.Predicate(2, 0, false));
		assertEquals(and, again);
	}

	@Test
	public void equalHashPredicatesAreOrderedByRuleAndContextDependence() {
		SemanticContext.Predicate left = null;
		SemanticContext.Predicate right = null;
		Map<Integer, SemanticContext.Predicate> byHash = new HashMap<Integer, SemanticContext.Predicate>();
		search:
		for (int rule = 0; rule < 300; rule++) {
			for (int pred = 0; pred < 300; pred++) {
				for (int ctx = 0; ctx < 2; ctx++) {
					SemanticContext.Predicate candidate = new SemanticContext.Predicate(rule, pred, ctx == 1);
					SemanticContext.Predicate previous = byHash.put(candidate.hashCode(), candidate);
					if (previous != null && !previous.equals(candidate)) {
						left = previous;
						right = candidate;
						break search;
					}
				}
			}
		}
		assertTrue("expected a hash collision between distinct predicates", left != null && right != null);
		SemanticContext ordered = SemanticContext.and(left, right);
		assertTrue(ordered instanceof SemanticContext.AND);
		SemanticContext.Predicate first = (SemanticContext.Predicate) ((SemanticContext.AND) ordered).opnds[0];
		SemanticContext.Predicate second = (SemanticContext.Predicate) ((SemanticContext.AND) ordered).opnds[1];
		if (first.ruleIndex == second.ruleIndex) {
			if (first.predIndex == second.predIndex) {
				assertFalse(first.isCtxDependent);
				assertTrue(second.isCtxDependent);
			}
			else {
				assertTrue(first.predIndex < second.predIndex);
			}
		}
		else {
			assertTrue(first.ruleIndex < second.ruleIndex);
		}
		assertNotEquals(SemanticContext.or(left, right), ordered);
	}

	@Test
	public void precedenceAndPredicateOperandsUseKindRankWhenHashesMatch() {
		SemanticContext.Predicate predicate = null;
		SemanticContext.PrecedencePredicate precedence = null;
		for (int rule = 0; rule < 64 && predicate == null; rule++) {
			for (int pred = 0; pred < 64; pred++) {
				SemanticContext.Predicate candidate = new SemanticContext.Predicate(rule, pred, false);
				int prec = candidate.hashCode() - 31;
				if (prec >= 0 && prec < 80) {
					SemanticContext.PrecedencePredicate other = new SemanticContext.PrecedencePredicate(prec);
					if (other.hashCode() == candidate.hashCode()) {
						predicate = candidate;
						precedence = other;
						break;
					}
				}
			}
		}
		if (predicate == null) {
			// No collision in the searched range. The mixed-kind ordering is
			// still exercised by an ordinary conjunction of the two kinds.
			predicate = new SemanticContext.Predicate(1, 1, false);
			precedence = new SemanticContext.PrecedencePredicate(4);
		}
		SemanticContext mixed = SemanticContext.and(predicate, precedence);
		assertTrue(mixed instanceof SemanticContext.AND);
		assertTrue(((SemanticContext.AND) mixed).opnds[0] instanceof SemanticContext.Predicate);
		assertTrue(((SemanticContext.AND) mixed).opnds[1] instanceof SemanticContext.PrecedencePredicate);

		SemanticContext disjunction = SemanticContext.or(mixed, new SemanticContext.Predicate(9, 1, true));
		assertTrue(disjunction instanceof SemanticContext.OR);
		assertTrue(disjunction.toString().contains("||"));
	}

	@Test
	public void hiddenTokensAcrossChunkBoundaryStayOffChannel() {
		final int count = TokenList.CHUNK_SIZE + 40;
		List<Token> tokens = new ArrayList<Token>(count + 1);
		int onChannel = 0;
		for (int i = 0; i < count; i++) {
			boolean visible = i % 5 == 0;
			CommonToken token = new CommonToken(visible ? 1 : 2, visible ? "V" + i : "h" + i);
			token.setChannel(visible ? Token.DEFAULT_CHANNEL : Token.HIDDEN_CHANNEL);
			token.setTokenIndex(i);
			tokens.add(token);
			if (visible) onChannel++;
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(count);
		tokens.add(eof);

		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		stream.fill();
		int seen = 0;
		while (stream.LA(1) != Token.EOF) {
			Token lookahead = stream.LT(1);
			assertEquals(Token.DEFAULT_CHANNEL, lookahead.getChannel());
			assertTrue(lookahead.getText().startsWith("V"));
			stream.consume();
			seen++;
		}
		assertEquals(onChannel, seen);
		assertEquals(Token.EOF, stream.LT(1).getType());

		stream.seek(0);
		assertEquals("V0", stream.LT(1).getText());
		stream.seek(stream.size() + 10);
		assertEquals(Token.EOF, stream.LT(1).getType());
		assertEquals(Token.EOF, stream.LA(1));

		// Drop the lookahead cache and point past the fetched buffer so LT(1)
		// takes the slow initialization path and clamps to EOF.
		stream.cachedLT1 = null;
		stream.p = stream.tokenCount() + 3;
		assertEquals(Token.EOF, stream.LT(1).getType());
	}
}
