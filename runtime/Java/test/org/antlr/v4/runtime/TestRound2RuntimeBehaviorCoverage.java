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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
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

	@Test
	public void emptyRootRuleDoesNotInheritPriorParseLastConsumed() {
		List<Token> tokens = new ArrayList<Token>();
		CommonToken tokA = new CommonToken(1, "a");
		tokA.setTokenIndex(0);
		CommonToken tokB = new CommonToken(2, "b");
		tokB.setTokenIndex(1);
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(2);
		tokens.add(tokA);
		tokens.add(tokB);
		tokens.add(eof);

		CommonTokenStream stream = new CommonTokenStream(new ListTokenSource(tokens));
		final Parser parser = new Parser(stream) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "nonEmpty", "emptyRoot", "recRoot" }; }
			@Override public String getGrammarFileName() { return "RootHygiene.g4"; }
		};

		// 1. Normal non-empty root parse followed by empty root parse on the same parser (buildParseTrees=true)
		ParserRuleContext first = new ParserRuleContext(null, -1);
		parser.enterRule(first, 0, 0);
		Token consumed = parser.consume();
		assertSame(tokA, consumed);
		parser.exitRule();
		assertSame(tokA, first.stop);
		assertNull(parser.lastConsumed);

		// Simulate prior parse leaving lastConsumed populated (e.g. aborted before exitRule) and rewinding stream
		ParserRuleContext aborted = new ParserRuleContext(null, -1);
		parser.enterRule(aborted, 0, 0);
		parser.consume();
		assertSame(tokB, parser.lastConsumed);
		stream.seek(0);

		ParserRuleContext emptyTreeOn = new ParserRuleContext(null, -1);
		parser.enterRule(emptyTreeOn, 0, 1);
		assertSame(emptyTreeOn, parser.getContext());
		assertNull("enterRule root entry (buildParseTrees=true) must clear lastConsumed", parser.lastConsumed);
		parser.exitRule();
		assertNull("empty root stop must not inherit previous parse's lastConsumed", emptyTreeOn.stop);

		// 2. enterRule root entry with buildParseTrees=false
		parser.setBuildParseTree(false);
		ParserRuleContext nonEmptyNoTree = new ParserRuleContext(null, -1);
		parser.enterRule(nonEmptyNoTree, 0, 0);
		parser.consume();
		assertSame(tokA, parser.lastConsumed);
		stream.seek(0);

		ParserRuleContext emptyTreeOff = new ParserRuleContext(null, -1);
		parser.enterRule(emptyTreeOff, 0, 1);
		assertSame(emptyTreeOff, parser.getContext());
		assertNull("enterRule root entry (buildParseTrees=false) must clear lastConsumed", parser.lastConsumed);
		parser.exitRule();
		assertNull(emptyTreeOff.stop);

		// 3. enterRecursionRule empty root: listener must observe _ctx installed and lastConsumed already cleared
		parser.setBuildParseTree(true);
		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		assertSame(tokA, parser.lastConsumed);
		stream.seek(0);

		final ParserRuleContext recRoot = new ParserRuleContext(null, -1);
		final boolean[] listenerRan = new boolean[1];
		org.antlr.v4.runtime.tree.ParseTreeListener probe = new org.antlr.v4.runtime.tree.ParseTreeListener() {
			@Override public void visitTerminal(org.antlr.v4.runtime.tree.TerminalNode node) { }
			@Override public void visitErrorNode(org.antlr.v4.runtime.tree.ErrorNode node) { }
			@Override
			public void enterEveryRule(ParserRuleContext ctx) {
				listenerRan[0] = true;
				assertSame(recRoot, parser.getContext());
				assertNull("enterRecursionRule must clear lastConsumed after _ctx is installed", parser.lastConsumed);
			}
			@Override public void exitEveryRule(ParserRuleContext ctx) { }
		};
		parser.addParseListener(probe);
		parser.enterRecursionRule(recRoot, 0, 2, 0);
		assertTrue(listenerRan[0]);
		parser.removeParseListener(probe);
		parser.unrollRecursionContexts(null);
		assertNull("empty recursion root stop must not inherit previous parse's lastConsumed", recRoot.stop);

		// 4. _enterRecAlt / _initRecContext on empty root vs non-root child
		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		assertSame(tokA, parser.lastConsumed);
		stream.seek(0);

		ParserRuleContext recAltRoot = new ParserRuleContext(null, -1);
		parser._precedenceStack.push(0);
		parser._enterRecAlt(recAltRoot, 0);
		assertSame(recAltRoot, parser.getContext());
		assertNull("_initRecContext must clear lastConsumed on root", parser.lastConsumed);
		parser.unrollRecursionContexts(null);
		assertNull(recAltRoot.stop);

		// Non-root _initRecContext must NOT clear open parent's lastConsumed
		ParserRuleContext openRoot = new ParserRuleContext(null, -1);
		parser.enterRule(openRoot, 0, 0);
		parser.consume();
		assertSame(tokA, parser.lastConsumed);
		ParserRuleContext recChild = new ParserRuleContext(openRoot, 0);
		parser._enterRecDeferred(recChild, 0, 2);
		assertSame("non-root _initRecContext must preserve open root's lastConsumed", tokA, parser.lastConsumed);
		parser._restoreContext(openRoot);
		assertSame("_restoreContext to non-null open root must preserve lastConsumed", tokA, parser.lastConsumed);
		parser.exitRule();
		assertSame(tokA, openRoot.stop);
		assertNull(parser.lastConsumed);

		// 5. enterLeftFactoredRule with buildParseTrees=false on root clears lastConsumed
		parser.setBuildParseTree(false);
		parser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		parser.consume();
		assertSame(tokB, parser.lastConsumed);
		stream.seek(0);
		ParserRuleContext lfRoot = new ParserRuleContext(null, -1);
		parser.enterLeftFactoredRule(lfRoot, 0, 1);
		assertSame(lfRoot, parser.getContext());
		assertNull("enterLeftFactoredRule root entry (buildParseTrees=false) must clear lastConsumed", parser.lastConsumed);
		parser.exitRule();
		assertNull(lfRoot.stop);

		// 6. reset() when _ctx == null safely clears lastConsumed without throwing
		parser._ctx = null;
		parser.lastConsumed = tokA;
		parser.reset();
		assertNull(parser._ctx);
		assertNull(parser.lastConsumed);
	}

	@Test
	public void consumeVerifiedUsesFastConsumeByDefaultAndFallsBackToMatchWhenEnterOuterAltOverridden() {
		List<Token> tokens1 = new ArrayList<Token>();
		CommonToken tokB1 = new CommonToken(2, "b");
		tokB1.setTokenIndex(0);
		CommonToken eof1 = new CommonToken(Token.EOF, "<EOF>");
		eof1.setTokenIndex(1);
		tokens1.add(tokB1);
		tokens1.add(eof1);

		// 1. Default Parser subclass (inherits Parser.enterOuterAlt): _consumeVerified delegates to
		//    type-check-free _consume(state), so consuming a type-2 token when ttype=1 does not fail.
		Parser defaultParser = new Parser(new CommonTokenStream(new ListTokenSource(tokens1))) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "DefaultVer.g4"; }
		};
		defaultParser.setErrorHandler(new BailErrorStrategy());
		defaultParser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		Token fastConsumed = defaultParser._consumeVerified(0, 1);
		assertSame("Default enterOuterAlt must delegate _consumeVerified to _consume", tokB1, fastConsumed);
		assertEquals(Token.EOF, defaultParser.getInputStream().LA(1));

		// 2. Parser subclass overriding enterOuterAlt: _consumeVerified falls back to _match(state, ttype),
		//    accepting matching token type 1 and rejecting mismatching token type 2.
		List<Token> tokens2 = new ArrayList<Token>();
		CommonToken tokA2 = new CommonToken(1, "a");
		tokA2.setTokenIndex(0);
		CommonToken tokB2 = new CommonToken(2, "b");
		tokB2.setTokenIndex(1);
		CommonToken eof2 = new CommonToken(Token.EOF, "<EOF>");
		eof2.setTokenIndex(2);
		tokens2.add(tokA2);
		tokens2.add(tokB2);
		tokens2.add(eof2);

		Parser overriddenParser = new Parser(new CommonTokenStream(new ListTokenSource(tokens2))) {
			@Override public String[] getTokenNames() { return new String[] { "<INVALID>", "A", "B" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "OverriddenVer.g4"; }
			@Override
			public void enterOuterAlt(ParserRuleContext localctx, int altNum) {
				super.enterOuterAlt(localctx, altNum);
			}
		};
		overriddenParser.setErrorHandler(new BailErrorStrategy());
		overriddenParser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		Token matchedA = overriddenParser._consumeVerified(0, 1);
		assertSame("Overridden enterOuterAlt must accept matching token via _match", tokA2, matchedA);

		boolean threwCancel = false;
		try {
			overriddenParser._consumeVerified(0, 1);
		}
		catch (org.antlr.v4.runtime.misc.ParseCancellationException ex) {
			threwCancel = ex.getCause() instanceof InputMismatchException;
		}
		assertTrue("Overridden enterOuterAlt must reject mismatched token via _match", threwCancel);
	}
}
