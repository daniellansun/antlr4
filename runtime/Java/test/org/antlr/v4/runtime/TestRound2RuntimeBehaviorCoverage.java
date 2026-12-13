/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SemanticContext;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.PureSemanticSpec;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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

	private static CommonTokenStream tokensOf(int... types) {
		List<Token> list = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			CommonToken t = new CommonToken(types[i], "t" + types[i]);
			t.setTokenIndex(i);
			list.add(t);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		list.add(eof);
		return new CommonTokenStream(new ListTokenSource(list));
	}

	private static ATN buildSimpleChoiceAtn() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState start = new RuleStartState(); start.ruleIndex = 0;
		RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; start.stopState = stop;
		BasicBlockStartState dec = new BasicBlockStartState(); dec.ruleIndex = 0;
		BlockEndState end = new BlockEndState(); end.ruleIndex = 0; dec.endState = end;
		BasicState a1 = new BasicState(); a1.ruleIndex = 0;
		BasicState a2 = new BasicState(); a2.ruleIndex = 0;
		for (ATNState st : new ATNState[] { start, stop, dec, end, a1, a2 }) {
			atn.addState(st);
		}
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.defineDecisionState(dec);
		start.addTransition(new EpsilonTransition(dec));
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new AtomTransition(end, 1));
		a2.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(stop));
		atn.clearDFA();
		atn.getStaticSummary();
		return atn;
	}

	@Test
	public void parserGeneratedHooksDeferredEntryRollbackAndDispatchCacheCoverage() {
		final ATN atn = buildSimpleChoiceAtn();
		final int decState = atn.getDecisionState(0).stateNumber;
		final int a1State = 4;

		// 1. Custom getExpectedTokens & custom createTerminalNode flags + non-CommonTokenStream input
		BufferedTokenStream bts = new BufferedTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(1, "a"), new CommonToken(2, "b"))));
		Parser customFlagsParser = new Parser(bts) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A", "B", "C", "D" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "CF.g4"; }
			@Override public ATN getATN() { return atn; }
			@Override public IntervalSet getExpectedTokens() { return super.getExpectedTokens(); }
			@Override public TerminalNode createTerminalNode(ParserRuleContext parent, Token t) {
				return new TerminalNodeImpl(t, parent);
			}
		};
		customFlagsParser.setInterpreter(new ParserATNSimulator(customFlagsParser, atn));
		assertFalse(customFlagsParser.isDefaultExpectedTokens());
		customFlagsParser.setErrorHandler(new DefaultErrorStrategy());
		customFlagsParser.enterRule(new ParserRuleContext(null, -1), 0, 0);
		assertEquals(1, customFlagsParser.consume().getType()); // cts == null != _input (BufferedTokenStream)

		// 2. Sweep all generated match/set/opt/star/EOF hooks across 3 error-handler modes:
		//    mode 0: default handler not recovering (false || false)
		//    mode 1: handler with isReportMatchRequired() == true (true)
		//    mode 2: default handler in errorRecoveryMode == true (false || true)
		for (int mode = 0; mode < 3; mode++) {
			Parser p = new Parser(tokensOf(1, 2, 1, 2, 1, 1, 2, 1, 2, 2, 1)) {
				@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A", "B", "C", "D" }; }
				@Override public String[] getRuleNames() { return new String[] { "s" }; }
				@Override public String getGrammarFileName() { return "Hooks.g4"; }
				@Override public ATN getATN() { return atn; }
			};
			p.setInterpreter(new ParserATNSimulator(p, atn));
			p.removeErrorListeners();
			p.enterRule(new ParserRuleContext(null, -1), 0, 0);
			DefaultErrorStrategy handler;
			if (mode == 1) {
				handler = new DefaultErrorStrategy() {
					@Override public boolean isReportMatchRequired() { return true; }
				};
			}
			else {
				handler = new DefaultErrorStrategy();
			}
			p.setErrorHandler(handler);
			if (mode == 2) {
				handler.beginErrorCondition(p);
			}
			assertEquals(1, p.matchWildcard().getType());
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(2, p._match(a1State, 2).getType());
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(1, p._consume(a1State).getType());
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(2, p._matchSet(p.getInputStream().LT(1), true).getType());
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(1, p._matchSet2(a1State, 1, 2).getType()); // matches t1
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(1, p._matchSet2(a1State, 3, 1).getType()); // matches t2
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(2, p._matchSetMask(a1State, 1, 1L << 1).getType()); // d=1, bit 1 set
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(1, p._matchSetEOF(p.getInputStream().LT(1), true).getType()); // non-EOF
			if (mode == 2) handler.beginErrorCondition(p);
			p._matchOpt(a1State, a1State, 2); // matches 2
			if (mode == 2) handler.beginErrorCondition(p);
			p._matchOpt(a1State, a1State, 4); // non-matching opt
			if (mode == 2) handler.beginErrorCondition(p);
			p._matchStar(a1State, a1State, a1State, 4); // 0 iterations (L751 false)
			if (mode == 2) handler.beginErrorCondition(p);
			p._matchStar(a1State, a1State, a1State, 2); // 1+ iterations (_consumeMatchedAt)
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(1, p._match(a1State, 1).getType());
			if (mode == 2) handler.beginErrorCondition(p);
			assertEquals(Token.EOF, p._matchEOF().getType());
		}

		// Mismatch arms for _match(state, ttype), _matchSet2, _matchSetMask (out-of-range d & zero-bit d),
		// plus direct _errHandler reassignment hitting _reportMatchSlow(false||false) & ensureErrorHandlerSynced(null)
		Parser pMis = new Parser(tokensOf(4, 1, 3, 1)) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A", "B", "C", "D" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "Mis.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		pMis.setInterpreter(new ParserATNSimulator(pMis, atn));
		pMis.removeErrorListeners();
		pMis.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pMis.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return r.consume(); }
		});
		assertEquals(4, pMis._match(a1State, 1).getType());
		assertEquals(1, pMis._matchSet2(a1State, 2, 3).getType());
		assertEquals(3, pMis._matchSetMask(a1State, 10, 1L).getType());  // d = -7 -> (d & ~0x3f) != 0
		assertEquals(1, pMis._matchSetMask(a1State, 1, 1L << 2).getType()); // d = 0 -> bit 0 is 0
		// Direct reassignment to fresh DefaultErrorStrategy -> _reportMatchSlow runs with reportMatchRequired=false, recovery=false
		pMis.setInputStream(tokensOf(1, 2));
		pMis.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pMis._errHandler = new DefaultErrorStrategy();
		assertEquals(1, pMis._match(1).getType());
		// Direct reassignment to null -> ensureErrorHandlerSynced checks h != null false
		ANTLRErrorStrategy savedH = pMis._errHandler;
		pMis._errHandler = null;
		pMis.ensureErrorHandlerSynced();
		pMis._errHandler = savedH;

		// 3. _inMask (2-arg & 3-arg), _syncLa, _laAt, _laAtSync, _syncChoiceMiss, _syncPredictDeferred,
		//    and direct reassignment to BailErrorStrategy hitting !errorSyncEnabled in _syncSlow/_syncLaSlow/_tryFastSync
		assertFalse(Parser._inMask(-1, 1L));
		assertFalse(Parser._inMask(64, 1L));
		assertFalse(Parser._inMask(1, 1L << 2));
		assertTrue(Parser._inMask(2, 1L << 2));
		assertFalse(Parser._inMask(5, 10, 1L));
		assertFalse(Parser._inMask(11, 10, 1L << 2));
		assertTrue(Parser._inMask(12, 10, 1L << 2));

		Parser pSync = new Parser(tokensOf(4, 1, 2)) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A", "B", "C", "D" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "Sync.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		pSync.setInterpreter(new ParserATNSimulator(pSync, atn));
		pSync.removeErrorListeners();
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);

		// BailErrorStrategy fast paths (_errHandler == fastNoSyncHandler)
		pSync.setErrorHandler(new BailErrorStrategy());
		assertEquals(4, pSync._syncLa(decState));
		assertEquals(4, pSync._laAt(decState));
		assertFalse(pSync._syncChoiceMiss());
		pSync._syncPredictDeferred(decState, 0);

		// Direct assignment to BailErrorStrategy without setErrorHandler -> triggers !errorSyncEnabled in slow helpers
		pSync.setErrorHandler(new DefaultErrorStrategy());
		pSync._errHandler = new BailErrorStrategy();
		pSync._sync();
		pSync.setErrorHandler(new DefaultErrorStrategy());
		pSync._errHandler = new BailErrorStrategy();
		assertEquals(4, pSync._syncLa(decState));
		pSync.setErrorHandler(new DefaultErrorStrategy());
		pSync._errHandler = new BailErrorStrategy();
		pSync._syncPredictDeferred(decState, 0);

		// ResilientErrorStrategy (des != _errHandler) in _syncLaSlow, _laAtSync, _syncChoiceMiss, _syncPredictDeferred
		pSync.setInputStream(tokensOf(1, 2));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pSync.setErrorHandler(new ResilientErrorStrategy());
		assertEquals(1, pSync._syncLa(decState));
		assertEquals(1, pSync._laAt(decState));
		assertFalse(pSync._syncChoiceMiss());
		assertEquals(0, pSync._syncPredictDeferred(decState, 0));

		// DefaultErrorStrategy in errorRecoveryMode, with nextTokensContext != null, and normal _syncChoiceMiss (advance vs no-advance)
		DefaultErrorStrategy des = new DefaultErrorStrategy();
		pSync.setErrorHandler(des);
		des.beginErrorCondition(pSync);
		assertEquals(1, pSync._syncLa(decState)); // L715 errorRecoveryMode == true
		assertFalse(pSync._syncChoiceMiss());     // L627 errorRecoveryMode == true
		des.endErrorCondition(pSync);
		assertEquals(1, pSync._syncLa(decState)); // L715 errorRecoveryMode == false
		assertEquals(1, pSync._laAt(decState));   // L609 des == _errHandler && nextTokensContext == null
		des.nextTokensContext = pSync.getContext();
		assertEquals(1, pSync._laAt(decState));   // L609 nextTokensContext != null -> _syncLaSlow
		des.nextTokensContext = pSync.getContext();
		assertFalse(pSync._syncChoiceMiss());     // L627 nextTokensContext != null
		des.nextTokensContext = null;
		// _syncChoiceMiss when sync does not advance input (LA(1) == 1 accepted by decState) -> false
		pSync.setState(decState);
		assertFalse(pSync._syncChoiceMiss());
		// _syncChoiceMiss when sync deletes extraneous token 4 before 1 -> true
		pSync.setInputStream(tokensOf(4, 1));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pSync.setState(decState);
		assertTrue(pSync._syncChoiceMiss());
		assertEquals(1, pSync.getInputStream().LA(1));
		// _syncPredictDeferred when _tryFastSync succeeds vs fails
		pSync.setInputStream(tokensOf(1));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		pSync._syncPredictDeferred(decState, 0);
		pSync.setInputStream(tokensOf(4));
		pSync.enterRule(new ParserRuleContext(null, -1), 0, 0);
		assertEquals(0, pSync._syncPredictDeferred(decState, 0));

		// 4. Deferred alt entry (_enterDeferredAlt, _enterDeferredSyncAlt, _enterRecAlt) and _rollbackDeferredEnter
		Parser pDef = new Parser(tokensOf(1, 2, 4, 4)) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A", "B", "C", "D" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "Def.g4"; }
			@Override public ATN getATN() { return atn; }
		};
		pDef.setInterpreter(new ParserATNSimulator(pDef, atn));
		pDef.removeErrorListeners();

		ParserRuleContext defRoot = new ParserRuleContext(null, -1);
		pDef.enterRule(defRoot, 0, 0);
		ParserRuleContext c1 = pDef._enterDeferredAlt(null, new ParserRuleContext(defRoot, 0), 0, 0, decState, 1);
		ParserRuleContext c2 = pDef._enterDeferredAlt(c1, new ParserRuleContext(defRoot, 0), 0, 0, decState, 2);
		assertSame(c2, pDef.getContext());

		pDef._precedenceStack.push(0);
		ParserRuleContext r1 = pDef._enterRecAlt(null, new ParserRuleContext(defRoot, 0), decState);
		ParserRuleContext r2 = pDef._enterRecAlt(r1, new ParserRuleContext(defRoot, 0), decState);
		assertSame(r2, pDef.getContext());
		pDef._precedenceStack.pop();

		// _enterDeferredSyncAlt: current != null swap, current == null with Bail (no sync), current == null with Default (sync ok)
		pDef.setContext(defRoot);
		pDef.setErrorHandler(new BailErrorStrategy());
		ParserRuleContext s1 = pDef._enterDeferredSyncAlt(null, new ParserRuleContext(defRoot, 0), 0, 0, decState, 1);
		ParserRuleContext s2 = pDef._enterDeferredSyncAlt(s1, new ParserRuleContext(defRoot, 0), 0, 0, decState, 2);
		assertSame(s2, pDef.getContext());
		pDef.setContext(defRoot);
		pDef.setErrorHandler(new DefaultErrorStrategy());
		ParserRuleContext sOk = pDef._enterDeferredSyncAlt(null, new ParserRuleContext(defRoot, 0), 0, 0, decState, 1);
		assertSame(sOk, pDef.getContext());

		// _rollbackDeferredEnter case A: RecognitionException (restoreState=false), listeners!=null, _ctx==entered, buildTrees=true, lastChild==entered
		pDef.setInputStream(tokensOf(4, 4)); // sync at decState throws InputMismatchException
		ParserRuleContext rbParent = new ParserRuleContext(null, -1);
		pDef.enterRule(rbParent, 0, 0);
		final int[] exitEvents = new int[1];
		ParseTreeListener rbListener = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) {}
			@Override public void visitErrorNode(ErrorNode node) {}
			@Override public void enterEveryRule(ParserRuleContext ctx) {}
			@Override public void exitEveryRule(ParserRuleContext ctx) { exitEvents[0]++; }
		};
		pDef.addParseListener(rbListener);
		pDef.setErrorHandler(new DefaultErrorStrategy());
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 0), 0, 0, decState, 1);
			fail("Expected InputMismatchException from deferred sync");
		}
		catch (InputMismatchException expected) {
			assertEquals(1, exitEvents[0]);
			assertSame(rbParent, pDef.getContext());
			assertEquals(0, rbParent.getChildCount());
		}

		// _rollbackDeferredEnter cases B..F: non-RecognitionException RuntimeException (restoreState=true)
		// exercising all remaining branches of L935..L944
		// B: listeners == null, _buildParseTrees == false
		pDef.removeParseListeners();
		pDef.setBuildParseTree(false);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) { throw new IllegalStateException("boomB"); }
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 7), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException expected) {
			assertEquals(7, pDef.getState());
		}
		// C: listeners != null, _ctx != entered, parent == null
		pDef.setBuildParseTree(true);
		pDef.addParseListener(rbListener);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) {
				recognizer.setContext(null); // makes _ctx != entered
				throw new IllegalStateException("boomC");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(null, 5), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException expected) {
			assertEquals(5, pDef.getState());
		}
		// D: parent.children == null before throw
		pDef.setContext(rbParent);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) {
				((ParserRuleContext) recognizer.getContext().parent).children = null;
				throw new IllegalStateException("boomD");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 3), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException expected) {
			assertSame(rbParent, pDef.getContext());
		}
		// E: parent.children empty before throw
		pDef.setContext(rbParent);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) {
				((ParserRuleContext) recognizer.getContext().parent).removeLastChild();
				throw new IllegalStateException("boomE");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 3), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException expected) {
			assertSame(rbParent, pDef.getContext());
		}
		// F: parent.children last element != entered before throw
		pDef.setContext(rbParent);
		pDef.setErrorHandler(new DefaultErrorStrategy() {
			@Override public void sync(Parser recognizer) {
				ParserRuleContext par = (ParserRuleContext) recognizer.getContext().parent;
				par.addChild(new TerminalNodeImpl(new CommonToken(1, "other"), par));
				throw new IllegalStateException("boomF");
			}
		});
		try {
			pDef._enterDeferredSyncAlt(null, new ParserRuleContext(rbParent, 3), 0, 0, decState, 1);
			fail();
		}
		catch (IllegalStateException expected) {
			assertSame(rbParent, pDef.getContext());
		}

		// 5. ErrorDispatchCache lock-free snapshot mismatch (L1613): cached != null && cached.snapshot != snap
		final boolean[] suppressInvalidation = new boolean[1];
		Parser cacheRaceParser = new Parser(tokensOf(1)) {
			@Override @Deprecated public String[] getTokenNames() { return new String[] { null, "A" }; }
			@Override public String[] getRuleNames() { return new String[] { "s" }; }
			@Override public String getGrammarFileName() { return "Cache.g4"; }
			@Override
			void onErrorListenersChanged() {
				if (!suppressInvalidation[0]) {
					super.onErrorListenersChanged();
				}
			}
		};
		ParserErrorListener d1 = cacheRaceParser.getErrorListenerDispatch();
		suppressInvalidation[0] = true;
		cacheRaceParser.addErrorListener(new BaseErrorListener());
		ParserErrorListener d2 = cacheRaceParser.getErrorListenerDispatch();
		assertNotSame("Stale ErrorDispatchCache snapshot must be replaced", d1, d2);
	}

	private static class EmptyInterpSubA extends ParserInterpreter {
		EmptyInterpSubA(String g, Vocabulary v, List<String> rules, ATN atn, TokenStream in) {
			super(g, v, rules, atn, in);
		}
	}

	private static class EmptyInterpSubB extends EmptyInterpSubA {
		EmptyInterpSubB(String g, Vocabulary v, List<String> rules, ATN atn, TokenStream in) {
			super(g, v, rules, atn, in);
		}
	}

	@Test
	public void parserInterpreterHooksHighRuleSpineSetsOverridesAndRecoveryCoverage() {
		final Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'a'", "'b'", "'c'", "'+'", "'^'" },
			new String[] { null, "A", "B", "C", "PLUS", "POW" });

		// 1. Left-recursive right-associative precedence ATN: e[p] : A ( {2 >= p}? '^' e[2] )* ;
		//    Used for: >8 nested fastParentCtxs growth (L238), clearFastParents on abort (L250),
		//    and all 4 INTERP_HOOK_FLAGS overrides + 2-level non-overriding subclass
		ATN precAtn = new ATN(ATNType.PARSER, 5);
		RuleStartState pStart = new RuleStartState(); pStart.ruleIndex = 0; pStart.isPrecedenceRule = true;
		RuleStopState pStop = new RuleStopState(); pStop.ruleIndex = 0; pStart.stopState = pStop;
		BasicState pAfterA = new BasicState(); pAfterA.ruleIndex = 0;
		StarLoopEntryState pEntry = new StarLoopEntryState(); pEntry.ruleIndex = 0; pEntry.precedenceRuleDecision = true;
		StarBlockStartState pBlk = new StarBlockStartState(); pBlk.ruleIndex = 0;
		BlockEndState pBlkEnd = new BlockEndState(); pBlkEnd.ruleIndex = 0; pBlk.endState = pBlkEnd;
		StarLoopbackState pBack = new StarLoopbackState(); pBack.ruleIndex = 0;
		LoopEndState pLoopEnd = new LoopEndState(); pLoopEnd.ruleIndex = 0; pLoopEnd.loopBackState = pBack;
		pEntry.loopBackState = pBack;
		BasicState pPred = new BasicState(); pPred.ruleIndex = 0;
		BasicState pRhs = new BasicState(); pRhs.ruleIndex = 0;
		for (ATNState st : new ATNState[] { pStart, pStop, pAfterA, pEntry, pBlk, pBlkEnd, pBack, pLoopEnd, pPred, pRhs }) {
			precAtn.addState(st);
		}
		precAtn.ruleToStartState = new RuleStartState[] { pStart };
		precAtn.ruleToStopState = new RuleStopState[] { pStop };
		precAtn.defineDecisionState(pEntry);
		pStart.addTransition(new AtomTransition(pAfterA, 1));
		pAfterA.addTransition(new EpsilonTransition(pEntry));
		pEntry.addTransition(new EpsilonTransition(pBlk));
		pEntry.addTransition(new EpsilonTransition(pLoopEnd));
		pBlk.addTransition(new PrecedencePredicateTransition(pPred, 2));
		pPred.addTransition(new AtomTransition(pRhs, 5));
		pRhs.addTransition(new RuleTransition(pStart, 0, 2, pBlkEnd)); // right-assoc -> nests deeply!
		pBlkEnd.addTransition(new EpsilonTransition(pBack));
		pBack.addTransition(new EpsilonTransition(pEntry));
		pLoopEnd.addTransition(new EpsilonTransition(pStop));
		precAtn.clearDFA();
		precAtn.getStaticSummary();

		// 10 right-recursive levels: a ^ a ^ ... ^ a -> grows fastParentCtxs from 8 to 16 (L238)
		int[] deepToks = new int[21];
		for (int i = 0; i < 21; i++) {
			deepToks[i] = (i % 2 == 0) ? 1 : 5;
		}
		ParserInterpreter deepPi = new ParserInterpreter("Prec.g4", vocab, Collections.singletonList("e"), precAtn, tokensOf(deepToks));
		assertNotNull(deepPi.parse(0));

		// Multi-level non-overriding subclass walks superclass chain cleanly
		EmptyInterpSubB subB = new EmptyInterpSubB("Prec.g4", vocab, Collections.singletonList("e"), precAtn, tokensOf(1, 5, 1));
		assertNotNull(subB.parse(0));

		// Uncaught ParseCancellationException inside precedence rule runs finally { clearFastParents(); } with fastParentTop > 0 (L250)
		ParserInterpreter bailPi = new ParserInterpreter("Prec.g4", vocab, Collections.singletonList("e"), precAtn, tokensOf(1, 5, 2));
		bailPi.setErrorHandler(new BailErrorStrategy());
		try {
			bailPi.parse(0);
			fail();
		}
		catch (ParseCancellationException expected) {
			// expected
		}

		// Subclasses overriding visitState, visitRuleStopState, createInterpreterRuleContext, enterRecursionRule
		final int[] hookCounts = new int[4];
		ParserInterpreter visitStateSub = new ParserInterpreter("Prec.g4", vocab, Collections.singletonList("e"), precAtn, tokensOf(1, 5, 1)) {
			@Override protected void visitState(ATNState p) { hookCounts[0]++; super.visitState(p); }
		};
		assertNotNull(visitStateSub.parse(0));
		assertTrue(hookCounts[0] > 0);

		ParserInterpreter visitStopSub = new ParserInterpreter("Prec.g4", vocab, Collections.singletonList("e"), precAtn, tokensOf(1, 5, 1)) {
			@Override protected void visitRuleStopState(ATNState p) { hookCounts[1]++; super.visitRuleStopState(p); }
		};
		assertNotNull(visitStopSub.parse(0));
		assertTrue(hookCounts[1] > 0);

		ParserInterpreter createCtxSub = new ParserInterpreter("Prec.g4", vocab, Collections.singletonList("e"), precAtn, tokensOf(1, 5, 1)) {
			@Override protected InterpreterRuleContext createInterpreterRuleContext(ParserRuleContext parent, int inv, int r) {
				hookCounts[2]++;
				return super.createInterpreterRuleContext(parent, inv, r);
			}
		};
		assertNotNull(createCtxSub.parse(0));
		assertTrue(hookCounts[2] > 0);

		ParserInterpreter enterRecSub = new ParserInterpreter("Prec.g4", vocab, Collections.singletonList("e"), precAtn, tokensOf(1, 5, 1)) {
			@Override public void enterRecursionRule(ParserRuleContext l, int s, int r, int p) {
				hookCounts[3]++;
				super.enterRecursionRule(l, s, r, p);
			}
		};
		assertNotNull(enterRecSub.parse(0));
		assertTrue(hookCounts[3] > 0);

		// directLoop == false recovery + visitDecisionState tryFastLl1 == 0 + visitState SetTransition on maxTokenType == 0 & > 0
		ATN setAndConflictAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState scStart = new RuleStartState(); scStart.ruleIndex = 0;
		RuleStopState scStop = new RuleStopState(); scStop.ruleIndex = 0; scStart.stopState = scStop;
		BasicBlockStartState scDec = new BasicBlockStartState(); scDec.ruleIndex = 0;
		BlockEndState scEnd = new BlockEndState(); scEnd.ruleIndex = 0; scDec.endState = scEnd;
		BasicState scA1 = new BasicState(); scA1.ruleIndex = 0;
		BasicState scA1b = new BasicState(); scA1b.ruleIndex = 0;
		BasicState scA2 = new BasicState(); scA2.ruleIndex = 0;
		BasicState scA2c = new BasicState(); scA2c.ruleIndex = 0;
		for (ATNState st : new ATNState[] { scStart, scStop, scDec, scEnd, scA1, scA1b, scA2, scA2c }) {
			setAndConflictAtn.addState(st);
		}
		setAndConflictAtn.ruleToStartState = new RuleStartState[] { scStart };
		setAndConflictAtn.ruleToStopState = new RuleStopState[] { scStop };
		setAndConflictAtn.defineDecisionState(scDec);
		scStart.addTransition(new EpsilonTransition(scDec));
		scDec.addTransition(new EpsilonTransition(scA1));
		scDec.addTransition(new EpsilonTransition(scA2));
		scA1.addTransition(new SetTransition(scA1b, IntervalSet.of(1)));
		scA1b.addTransition(new AtomTransition(scEnd, 2));
		scA2.addTransition(new AtomTransition(scA2c, 1));
		scA2c.addTransition(new AtomTransition(scEnd, 3));
		scEnd.addTransition(new EpsilonTransition(scStop));
		setAndConflictAtn.clearDFA();
		setAndConflictAtn.getStaticSummary();

		ParserInterpreter slowSetOk = new ParserInterpreter("SC.g4", vocab, Collections.singletonList("s"), setAndConflictAtn, tokensOf(1, 2)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		slowSetOk.removeErrorListeners();
		assertNotNull(slowSetOk.parse(0)); // hits visitDecisionState tryFastLl1 == 0 & visitState SET with maxTokenType > 0

		ParserInterpreter slowRecover = new ParserInterpreter("SC.g4", vocab, Collections.singletonList("s"), setAndConflictAtn, tokensOf(4, 4)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		slowRecover.removeErrorListeners();
		assertNotNull(slowRecover.parse(0)); // hits catch(RecognitionException) with directLoop == false

		// maxTokenType == 0 ATN with SetTransition (hits L295 & L697 maxTokenType <= 0 fallback to 65535)
		ATN zeroMaxAtn = new ATN(ATNType.PARSER, 0);
		RuleStartState zmStart = new RuleStartState(); zmStart.ruleIndex = 0;
		RuleStopState zmStop = new RuleStopState(); zmStop.ruleIndex = 0; zmStart.stopState = zmStop;
		zeroMaxAtn.addState(zmStart);
		zeroMaxAtn.addState(zmStop);
		zeroMaxAtn.ruleToStartState = new RuleStartState[] { zmStart };
		zeroMaxAtn.ruleToStopState = new RuleStopState[] { zmStop };
		zmStart.addTransition(new SetTransition(zmStop, IntervalSet.of(1)));
		zeroMaxAtn.clearDFA();
		assertNotNull(new ParserInterpreter("ZM.g4", vocab, Collections.singletonList("s"), zeroMaxAtn, tokensOf(1)).parse(0));
		ParserInterpreter slowZm = new ParserInterpreter("ZM.g4", vocab, Collections.singletonList("s"), zeroMaxAtn, tokensOf(1)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		assertNotNull(slowZm.parse(0));

		// 2. Fast-forward single-edge StarLoopEntryState (precedenceRuleDecision == true) to BasicState and to LoopEndState (L334)
		ATN singlePrecLoopAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState splStart = new RuleStartState(); splStart.ruleIndex = 0; splStart.isPrecedenceRule = true;
		RuleStopState splStop = new RuleStopState(); splStop.ruleIndex = 0; splStart.stopState = splStop;
		BasicState splAfter1 = new BasicState(); splAfter1.ruleIndex = 0;
		StarLoopEntryState splEntryBody = new StarLoopEntryState(); splEntryBody.ruleIndex = 0; splEntryBody.precedenceRuleDecision = true;
		BasicState splBody = new BasicState(); splBody.ruleIndex = 0;
		StarLoopEntryState splEntryExit = new StarLoopEntryState(); splEntryExit.ruleIndex = 0; splEntryExit.precedenceRuleDecision = true;
		LoopEndState splEnd = new LoopEndState(); splEnd.ruleIndex = 0;
		for (ATNState st : new ATNState[] { splStart, splStop, splAfter1, splEntryBody, splBody, splEntryExit, splEnd }) {
			singlePrecLoopAtn.addState(st);
		}
		singlePrecLoopAtn.ruleToStartState = new RuleStartState[] { splStart };
		singlePrecLoopAtn.ruleToStopState = new RuleStopState[] { splStop };
		splStart.addTransition(new AtomTransition(splAfter1, 1));
		splAfter1.addTransition(new EpsilonTransition(splEntryBody));
		splEntryBody.addTransition(new EpsilonTransition(splBody));    // 1 edge, target != LoopEndState -> pushLeftRecursionContextDirect
		splBody.addTransition(new AtomTransition(splEntryExit, 2));
		splEntryExit.addTransition(new EpsilonTransition(splEnd));     // 1 edge, target instanceof LoopEndState -> no push
		splEnd.addTransition(new EpsilonTransition(splStop));
		singlePrecLoopAtn.clearDFA();
		assertNotNull(new ParserInterpreter("SPL.g4", vocab, Collections.singletonList("e"), singlePrecLoopAtn, tokensOf(1, 2)).parse(0));

		// 3. Direct-loop unknown transition type (L420 default) & failing PrecedencePredicateTransition (L514)
		ATN unkAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState uStart = new RuleStartState(); uStart.ruleIndex = 0;
		RuleStopState uStop = new RuleStopState(); uStop.ruleIndex = 0; uStart.stopState = uStop;
		unkAtn.addState(uStart);
		unkAtn.addState(uStop);
		unkAtn.ruleToStartState = new RuleStartState[] { uStart };
		unkAtn.ruleToStopState = new RuleStopState[] { uStop };
		uStart.addTransition(new Transition(uStop) {
			@Override public int getSerializationType() { return 99; }
			@Override public boolean matches(int s, int min, int max) { return false; }
		});
		unkAtn.clearDFA();
		try {
			new ParserInterpreter("Unk.g4", vocab, Collections.singletonList("s"), unkAtn, tokensOf(1)).parse(0);
			fail("Expected UnsupportedOperationException for unknown ATN transition type");
		}
		catch (UnsupportedOperationException expected) {
			// expected
		}

		ATN failPrecAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState fpStart = new RuleStartState(); fpStart.ruleIndex = 0; fpStart.isPrecedenceRule = true;
		RuleStopState fpStop = new RuleStopState(); fpStop.ruleIndex = 0; fpStart.stopState = fpStop;
		failPrecAtn.addState(fpStart);
		failPrecAtn.addState(fpStop);
		failPrecAtn.ruleToStartState = new RuleStartState[] { fpStart };
		failPrecAtn.ruleToStopState = new RuleStopState[] { fpStop };
		fpStart.addTransition(new PrecedencePredicateTransition(fpStop, -1)); // -1 < 0 -> throws FailedPredicateException
		failPrecAtn.clearDFA();
		ParserInterpreter fpPi = new ParserInterpreter("FP.g4", vocab, Collections.singletonList("e"), failPrecAtn, tokensOf(1));
		fpPi.removeErrorListeners();
		assertNotNull(fpPi.parse(0));

		// 4. 70-rule ATN exercising activeSpineLow + activeSpineHigh (>= 64), clear on consume & catch,
		//    direct cycles <64 and >=64, short ruleNames fallback ("rule#N"), and negative ruleIndex (-1)
		final int numRules = 70;
		ATN highAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState[] hStarts = new RuleStartState[numRules];
		RuleStopState[] hStops = new RuleStopState[numRules];
		List<String> hNames = new ArrayList<String>(numRules);
		for (int i = 0; i < numRules; i++) {
			hStarts[i] = new RuleStartState(); hStarts[i].ruleIndex = i;
			hStops[i] = new RuleStopState(); hStops[i].ruleIndex = i;
			hStarts[i].stopState = hStops[i];
			highAtn.addState(hStarts[i]);
			highAtn.addState(hStops[i]);
			hNames.add("r" + i);
		}
		highAtn.ruleToStartState = hStarts;
		highAtn.ruleToStopState = hStops;
		for (int i = 0; i < numRules; i++) {
			if (i == 0 || i == 1 || i == 2 || i == 64 || i == 65 || i == 66 || i == 67 || i == 68 || i == 69) continue;
			hStarts[i].addTransition(new EpsilonTransition(hStops[i]));
		}
		// r0 -> r65 -> r66 (allocates activeSpineHigh, sets 65 & 66), then r66 consumes A then calls r64 (clears activeSpineHigh!)
		BasicState after66A = new BasicState(); after66A.ruleIndex = 66;
		highAtn.addState(after66A);
		hStarts[0].addTransition(new RuleTransition(hStarts[65], 65, 0, hStops[0]));
		hStarts[65].addTransition(new RuleTransition(hStarts[66], 66, 0, hStops[65]));
		hStarts[66].addTransition(new AtomTransition(after66A, 1));
		after66A.addTransition(new RuleTransition(hStarts[64], 64, 0, hStops[66]));
		hStarts[64].addTransition(new AtomTransition(hStops[64], 2));
		// r1 -> r1 (cycle < 64)
		hStarts[1].addTransition(new RuleTransition(hStarts[1], 1, 0, hStops[1]));
		// r67 -> r67 (cycle >= 64)
		hStarts[67].addTransition(new RuleTransition(hStarts[67], 67, 0, hStops[67]));
		// r68 -> mismatch token (triggers catch(RecognitionException) with activeSpineHigh != null -> L532!)
		hStarts[68].addTransition(new AtomTransition(hStops[68], 3));
		// r69 -> r68 (sets activeSpineHigh then throws in r68)
		hStarts[69].addTransition(new RuleTransition(hStarts[68], 68, 0, hStops[69]));
		// r2 -> RuleStartState with ruleIndex == -1 (hits isRuleInSpine(ruleIndex < 0) L606 + L458/L461 false!)
		RuleStartState negRuleStart = new RuleStartState(); negRuleStart.ruleIndex = -1;
		RuleStopState negRuleStop = new RuleStopState(); negRuleStop.ruleIndex = -1;
		negRuleStart.stopState = negRuleStop;
		highAtn.addState(negRuleStart);
		highAtn.addState(negRuleStop);
		hStarts[2].addTransition(new RuleTransition(negRuleStart, -1, 0, hStops[2]));
		negRuleStart.addTransition(new AtomTransition(negRuleStop, 3));
		highAtn.clearDFA();
		highAtn.getStaticSummary();

		assertNotNull(new ParserInterpreter("High.g4", vocab, hNames, highAtn, tokensOf(1, 2)).parse(0));
		assertNotNull(new ParserInterpreter("High.g4", vocab, hNames, highAtn, tokensOf(2)).parse(64)); // startRuleIndex >= 64
		// Cycle < 64 with full ruleNames
		try {
			new ParserInterpreter("High.g4", vocab, hNames, highAtn, tokensOf(1)).parse(1);
			fail("Expected left-recursive cycle on r1");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("r1"));
		}
		// Cycle >= 64 with short ruleNames -> falls back to "rule#67" (L454 false)
		try {
			new ParserInterpreter("High.g4", vocab, Collections.singletonList("r0"), highAtn, tokensOf(1)).parse(67);
			fail("Expected left-recursive cycle on rule#67");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("rule#67"));
		}
		// Exception recovery while activeSpineHigh != null (L532)
		ParserInterpreter highErr = new ParserInterpreter("High.g4", vocab, hNames, highAtn, tokensOf(4, 4));
		highErr.removeErrorListeners();
		assertNotNull(highErr.parse(69));
		// Negative ruleIndex target aborted via BailErrorStrategy before RULE_STOP
		ParserInterpreter negRulePi = new ParserInterpreter("High.g4", vocab, hNames, highAtn, tokensOf(1));
		negRulePi.setErrorHandler(new BailErrorStrategy());
		try {
			negRulePi.parse(2);
			fail();
		}
		catch (ParseCancellationException expected) {
			// expected after crossing RuleTransition with ruleIndex == -1
		}

		// 5. parseAndEvaluate: empty rule (count == 0, tokens == null), 2-token rule (tokens non-null), validateAlt == false
		ATN evalAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState e0 = new RuleStartState(); e0.ruleIndex = 0;
		RuleStopState e0Stop = new RuleStopState(); e0Stop.ruleIndex = 0; e0.stopState = e0Stop;
		RuleStartState e1 = new RuleStartState(); e1.ruleIndex = 1;
		RuleStopState e1Stop = new RuleStopState(); e1Stop.ruleIndex = 1; e1.stopState = e1Stop;
		BasicState e1Mid = new BasicState(); e1Mid.ruleIndex = 1;
		for (ATNState st : new ATNState[] { e0, e0Stop, e1, e1Stop, e1Mid }) {
			evalAtn.addState(st);
		}
		evalAtn.ruleToStartState = new RuleStartState[] { e0, e1 };
		evalAtn.ruleToStopState = new RuleStopState[] { e0Stop, e1Stop };
		e0.addTransition(new EpsilonTransition(e0Stop));
		e1.addTransition(new AtomTransition(e1Mid, 1));
		e1Mid.addTransition(new AtomTransition(e1Stop, 2));
		evalAtn.clearDFA();

		ParserInterpreter evalPi = new ParserInterpreter("Eval.g4", vocab, Arrays.asList("empty", "pair"), evalAtn, tokensOf());
		String emptyVal = evalPi.parseAndEvaluate(0, new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token token) { return token.getText(); }
			@Override public String reduceAlt(int r, int alt, List<String> vals, List<Token> toks) {
				assertTrue(vals.isEmpty());
				assertTrue(toks.isEmpty());
				return "E";
			}
		});
		assertEquals("E", emptyVal);

		ParserInterpreter pairPi = new ParserInterpreter("Eval.g4", vocab, Arrays.asList("empty", "pair"), evalAtn, tokensOf(1, 2));
		String pairVal = pairPi.parseAndEvaluate(1, new PureSemanticSpec<String>() {
			@Override public String onTerminal(Token token) { return token.getText(); }
			@Override public String reduceAlt(int r, int alt, List<String> vals, List<Token> toks) {
				assertEquals(2, toks.size());
				return vals.get(0) + "+" + vals.get(1);
			}
		});
		assertEquals("t1+t2", pairVal);

		ParserInterpreter rejPi = new ParserInterpreter("Eval.g4", vocab, Arrays.asList("empty", "pair"), evalAtn, tokensOf(1, 2));
		try {
			rejPi.parseAndEvaluate(1, new PureSemanticSpec<String>() {
				@Override public String onTerminal(Token token) { return token.getText(); }
				@Override public boolean validateAlt(int r, int alt, List<String> vals, List<Token> toks) { return false; }
				@Override public String reduceAlt(int r, int alt, List<String> vals, List<Token> toks) { return ""; }
			});
			fail("Expected IllegalStateException when validateAlt rejects");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("PureSemanticSpec rejected"));
		}

		// 6. predictDecisionDirect addDecisionOverride across all 6 branches of L625:
		//    s : A* ; on input [1]:
		//    - index 0: decision 0 != wrong index (0 != 1) -> normal alt 1 consumes A (index -> 1)
		//    - index 1 (EOF): override(0, 1, 1) triggers & latches overrideDecisionReached = true,
		//      missing-A single-token insertion keeps index at 1, loop returns to ovEntry at index 1
		//    - index 1 (2nd time): overrideDecisionReached == true -> normal predict exits loop (alt 2)!
		ATN ovAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState ovStart = new RuleStartState(); ovStart.ruleIndex = 0;
		RuleStopState ovStop = new RuleStopState(); ovStop.ruleIndex = 0; ovStart.stopState = ovStop;
		StarLoopEntryState ovEntry = new StarLoopEntryState(); ovEntry.ruleIndex = 0;
		StarBlockStartState ovBlk = new StarBlockStartState(); ovBlk.ruleIndex = 0;
		BlockEndState ovBlkEnd = new BlockEndState(); ovBlkEnd.ruleIndex = 0; ovBlk.endState = ovBlkEnd;
		StarLoopbackState ovBack = new StarLoopbackState(); ovBack.ruleIndex = 0;
		LoopEndState ovLoopEnd = new LoopEndState(); ovLoopEnd.ruleIndex = 0; ovLoopEnd.loopBackState = ovBack;
		ovEntry.loopBackState = ovBack;
		for (ATNState st : new ATNState[] { ovStart, ovStop, ovEntry, ovBlk, ovBlkEnd, ovBack, ovLoopEnd }) {
			ovAtn.addState(st);
		}
		ovAtn.ruleToStartState = new RuleStartState[] { ovStart };
		ovAtn.ruleToStopState = new RuleStopState[] { ovStop };
		ovAtn.defineDecisionState(ovEntry); // decision 0
		ovStart.addTransition(new EpsilonTransition(ovEntry));
		ovEntry.addTransition(new EpsilonTransition(ovBlk));
		ovEntry.addTransition(new EpsilonTransition(ovLoopEnd));
		ovBlk.addTransition(new AtomTransition(ovBlkEnd, 1));
		ovBlkEnd.addTransition(new EpsilonTransition(ovBack));
		ovBack.addTransition(new EpsilonTransition(ovEntry));
		ovLoopEnd.addTransition(new EpsilonTransition(ovStop));
		ovAtn.clearDFA();
		ParserInterpreter ovPi = new ParserInterpreter("Ov.g4", vocab, Collections.singletonList("s"), ovAtn, tokensOf(1));
		ovPi.removeErrorListeners();
		ovPi.addDecisionOverride(0, 1, 1);
		assertNotNull(ovPi.parse(0));

		// 7. matchSetTransition EOF match (all 3 reportMatch/recovery modes, L647 & L649) and mismatch (L660 all 6 branches)
		ATN eofSetAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState esStart = new RuleStartState(); esStart.ruleIndex = 0;
		RuleStopState esStop = new RuleStopState(); esStop.ruleIndex = 0; esStart.stopState = esStop;
		eofSetAtn.addState(esStart);
		eofSetAtn.addState(esStop);
		eofSetAtn.ruleToStartState = new RuleStartState[] { esStart };
		eofSetAtn.ruleToStopState = new RuleStopState[] { esStop };
		esStart.addTransition(new SetTransition(esStop, IntervalSet.of(Token.EOF)));
		eofSetAtn.clearDFA();

		for (int mode = 0; mode < 3; mode++) {
			ParserInterpreter esPi = new ParserInterpreter("EofSet.g4", vocab, Collections.singletonList("s"), eofSetAtn, tokensOf());
			DefaultErrorStrategy h = mode == 1
				? new DefaultErrorStrategy() { @Override public boolean isReportMatchRequired() { return true; } }
				: new DefaultErrorStrategy();
			esPi.setErrorHandler(h);
			if (mode == 2) {
				h.beginErrorCondition(esPi);
			}
			assertNotNull(esPi.parse(0));
			assertTrue(esPi.isMatchedEOF());
		}

		// SetTransition mismatch with: buildParseTrees=false; buildParseTrees=true & recovered==null;
		// recovered.tokenIndex>=0; recovered.tokenIndex==-1
		ATN setOnlyAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState soStart = new RuleStartState(); soStart.ruleIndex = 0;
		RuleStopState soStop = new RuleStopState(); soStop.ruleIndex = 0; soStart.stopState = soStop;
		setOnlyAtn.addState(soStart);
		setOnlyAtn.addState(soStop);
		setOnlyAtn.ruleToStartState = new RuleStartState[] { soStart };
		setOnlyAtn.ruleToStopState = new RuleStopState[] { soStop };
		soStart.addTransition(new SetTransition(soStop, IntervalSet.of(1)));
		setOnlyAtn.clearDFA();

		ParserInterpreter setNoTree = new ParserInterpreter("SO.g4", vocab, Collections.singletonList("s"), setOnlyAtn, tokensOf(2));
		setNoTree.setBuildParseTree(false);
		setNoTree.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return new CommonToken(1, "syn"); }
		});
		assertNotNull(setNoTree.parse(0));

		ParserInterpreter setNullRec = new ParserInterpreter("SO.g4", vocab, Collections.singletonList("s"), setOnlyAtn, tokensOf(2));
		setNullRec.setBuildParseTree(true);
		setNullRec.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) { return null; }
		});
		assertEquals(0, setNullRec.parse(0).getChildCount());

		ParserInterpreter setRealRec = new ParserInterpreter("SO.g4", vocab, Collections.singletonList("s"), setOnlyAtn, tokensOf(2, 1));
		setRealRec.setBuildParseTree(true);
		setRealRec.removeErrorListeners();
		assertNotNull(setRealRec.parse(0)); // single-token deletion returns real token (tokenIndex >= 0)

		ParserInterpreter setSynthRec = new ParserInterpreter("SO.g4", vocab, Collections.singletonList("s"), setOnlyAtn, tokensOf(2));
		setSynthRec.setBuildParseTree(true);
		setSynthRec.setErrorHandler(new DefaultErrorStrategy() {
			@Override public Token recoverInline(Parser r) {
				CommonToken syn = new CommonToken(1, "<missing A>");
				syn.setTokenIndex(-1);
				return syn;
			}
		});
		ParserRuleContext synTree = setSynthRec.parse(0);
		assertEquals(1, synTree.getChildCount());
		assertTrue(synTree.getChild(0) instanceof ErrorNode);

		// 8. recover(RecognitionException) with null offendingToken and 0 tokens consumed (L873-877)
		ParserInterpreter nullTokRecPi = new ParserInterpreter("NullTok.g4", vocab, Collections.singletonList("s"), setOnlyAtn, tokensOf());
		nullTokRecPi.removeErrorListeners();
		nullTokRecPi.getInputStream().LA(1); // prime index to 0 so recover consumes 0 tokens
		ParserRuleContext recCtx = new InterpreterRuleContext(null, -1, 0);
		nullTokRecPi.setContext(recCtx);
		nullTokRecPi.recover(new RecognitionException(nullTokRecPi, nullTokRecPi.getInputStream(), recCtx) {});
		assertEquals(1, recCtx.getChildCount());
		assertTrue(recCtx.getChild(0) instanceof ErrorNode);

		// 9. directLoop == false on LL(1) choice (1st parse seeds atn.ll1Table, 2nd hits tryFastLl1 != 0 in visitDecisionState, L773)
		//    and high-rule non-precedence call (activeSpineHigh == null at RULE_STOP, L374/L738/L793)
		ATN simpleChoice = buildSimpleChoiceAtn();
		ParserInterpreter slowLl1 = new ParserInterpreter("LL1.g4", vocab, Collections.singletonList("s"), simpleChoice, tokensOf(1)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		assertNotNull(slowLl1.parse(0)); // seeds atn.ll1Table
		slowLl1.setInputStream(tokensOf(1));
		assertNotNull(slowLl1.parse(0)); // warm tryFastLl1 != 0 inside visitDecisionState (L773)

		ParserInterpreter slowOv = new ParserInterpreter("SlowOv.g4", vocab, Collections.singletonList("s"), ovAtn, tokensOf(1)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		slowOv.removeErrorListeners();
		slowOv.addDecisionOverride(0, 1, 1);
		assertNotNull(slowOv.parse(0));

		ParserInterpreter slowHigh = new ParserInterpreter("SlowHigh.g4", vocab, hNames, highAtn, tokensOf(1, 2)) {
			@Override protected void visitState(ATNState p) { super.visitState(p); }
		};
		assertNotNull(slowHigh.parse(0));
	}
}
