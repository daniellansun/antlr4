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
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.ProfilingATNSimulator;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.ParseTreeListener;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage for Parser match/consume hot-path optimizations:
 * reuse of LT(1) in {@link Parser#consume(Token)}.
 */
public class TestParserHotPath {

	private static ATN simpleATN() {
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState();
		BasicState mid = new BasicState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = 0;
		mid.ruleIndex = 0;
		stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(mid);
		atn.addState(stop);
		start.addTransition(new AtomTransition(mid, 1));
		mid.addTransition(new EpsilonTransition(stop));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	private static ParserInterpreter parser(int... types) {
		ATN atn = simpleATN();
		List<Token> list = new ArrayList<Token>();
		for (int i = 0; i < types.length; i++) {
			CommonToken t = new CommonToken(types[i], String.valueOf(types[i]));
			t.setTokenIndex(i);
			list.add(t);
		}
		CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
		eof.setTokenIndex(types.length);
		list.add(eof);
		Vocabulary vocab = new VocabularyImpl(
			new String[] { null, "'A'", "'B'" },
			new String[] { null, "A", "B" });
		ParserInterpreter p = new ParserInterpreter("P.g4", vocab,
			Collections.singletonList("s"), atn,
			new CommonTokenStream(new ListTokenSource(list)));
		p.removeErrorListeners();
		return p;
	}

	@Test
	public void consumeReusesProvidedToken() {
		ParserInterpreter p = parser(1, 2);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		Token first = p.getInputStream().LT(1);
		assertEquals(1, first.getType());
		assertSame(first, p.consume(first));
		assertEquals(2, p.getInputStream().LA(1));
	}

	@Test
	public void matchSuccessReusesLt1WithoutSecondLookup() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(true);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		Token matched = p.match(1);
		assertEquals(1, matched.getType());
		assertEquals(1, ctx.getChildCount());
		assertTrue(ctx.getChild(0) instanceof TerminalNode);
		assertSame(matched, ((TerminalNode) ctx.getChild(0)).getSymbol());
	}

	@Test
	public void matchEofSetsFlagAndDoesNotAdvancePastEof() {
		ParserInterpreter p = parser();
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		assertEquals(Token.EOF, p.getInputStream().LA(1));
		Token eof = p.match(Token.EOF);
		assertEquals(Token.EOF, eof.getType());
		assertTrue(p.isMatchedEOF());
		assertEquals(Token.EOF, p.getInputStream().LA(1));
	}

	@Test
	public void matchWildcardReusesToken() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		Token w = p.matchWildcard();
		assertEquals(1, w.getType());
		assertEquals(Token.EOF, p.getInputStream().LA(1));
	}

	@Test
	public void matchWildcardCallsReportMatchWhileRecovering() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		final int[] reports = new int[1];
		class ArmingStrategy extends DefaultErrorStrategy {
			void arm(Parser rec) {
				beginErrorCondition(rec);
			}

			@Override
			public void reportMatch(Parser recognizer) {
				reports[0]++;
				super.reportMatch(recognizer);
			}
		}
		ArmingStrategy strategy = new ArmingStrategy();
		p.setErrorHandler(strategy);
		strategy.arm(p);
		assertTrue(p.errorRecoveryMode);
		Token w = p.matchWildcard();
		assertEquals(1, w.getType());
		assertEquals(1, reports[0]);
		assertFalse(p.errorRecoveryMode);
	}

	@Test
	public void matchWildcardDoesNotCallReportMatchWhenNotRecovering() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		final int[] reports = new int[1];
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override
			public void reportMatch(Parser recognizer) {
				reports[0]++;
				super.reportMatch(recognizer);
			}
		});
		assertFalse(p.errorRecoveryMode);
		assertFalse(p.reportMatchRequired);
		Token w = p.matchWildcard();
		assertEquals(1, w.getType());
		assertEquals("success path must skip reportMatch", 0, reports[0]);
	}

	@Test
	public void matchWildcardRecoversOnNonPositiveType() {
		ParserInterpreter p = parser();
		p.setBuildParseTree(true);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override
			public Token recoverInline(Parser recognizer) {
				CommonToken conjured = new CommonToken(1, "inserted");
				conjured.setTokenIndex(-1);
				return conjured;
			}
		});
		Token recovered = p.matchWildcard();
		assertEquals(1, recovered.getType());
		assertEquals(-1, recovered.getTokenIndex());
		assertTrue(ctx.getChildCount() >= 1);
		assertTrue(ctx.getChild(0) instanceof ErrorNode);
	}

	@Test
	public void consumeInRecoveryNotifiesErrorListeners() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(true);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		final List<String> events = new ArrayList<String>();
		p.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { events.add("t"); }
			@Override public void visitErrorNode(ErrorNode node) { events.add("e:" + node.getText()); }
			@Override public void enterEveryRule(ParserRuleContext c) { }
			@Override public void exitEveryRule(ParserRuleContext c) { }
		});
		class ArmingStrategy extends DefaultErrorStrategy {
			void arm(Parser rec) {
				beginErrorCondition(rec);
			}
		}
		ArmingStrategy armed = new ArmingStrategy();
		p.setErrorHandler(armed);
		armed.arm(p);
		p.consume();
		assertEquals(Collections.singletonList("e:1"), events);
		assertTrue(ctx.getChild(0) instanceof ErrorNode);
	}

	@Test
	public void exitRuleFallsBackToLtMinusOneWhenNothingConsumed() {
		ParserInterpreter p = parser(1, 2);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		p.getInputStream().consume();
		assertNull(p.lastConsumed);
		p.exitRule();
		assertEquals(1, ctx.stop.getType());
	}

	@Test
	public void consumeInRecoveryAddsErrorNode() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(true);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		class ArmingStrategy extends DefaultErrorStrategy {
			void arm(Parser rec) {
				beginErrorCondition(rec);
			}
		}
		ArmingStrategy armed = new ArmingStrategy();
		p.setErrorHandler(armed);
		armed.arm(p);
		Token t = p.getInputStream().LT(1);
		assertSame(t, p.consume(t));
		assertEquals(1, ctx.getChildCount());
		assertTrue(ctx.getChild(0) instanceof ErrorNode);
		assertSame(t, ((ErrorNode) ctx.getChild(0)).getSymbol());
	}

	@Test
	public void consumeBuildsTreeAndNotifiesListeners() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(true);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		final List<String> events = new ArrayList<String>();
		p.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { events.add("t:" + node.getText()); }
			@Override public void visitErrorNode(ErrorNode node) { events.add("e"); }
			@Override public void enterEveryRule(ParserRuleContext c) { }
			@Override public void exitEveryRule(ParserRuleContext c) { }
		});
		p.consume();
		assertEquals(Collections.singletonList("t:1"), events);
		assertEquals(1, ctx.getChildCount());
	}

	@Test
	public void enterRuleUsesSetState() {
		ParserInterpreter p = parser(1);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		int start = p.getATN().ruleToStartState[0].stateNumber;
		p.enterRule(ctx, start, 0);
		assertEquals(start, p.getState());
		assertSame(ctx, p.getContext());
		assertNotNull(ctx.start);
		assertEquals(1, ctx.start.getType());
	}

	@Test
	public void profilingReplacesInterpreter() {
		ParserInterpreter p = parser(1);
		p.setProfile(true);
		assertTrue(p.getInterpreter() instanceof ProfilingATNSimulator);
	}

	@Test
	public void bailErrorStrategyDisablesGeneratedSync() {
		ParserInterpreter p = parser(1);
		assertTrue(p.errorSyncEnabled());
		p.setErrorHandler(new BailErrorStrategy());
		assertFalse(p.errorSyncEnabled());
		p.setErrorHandler(new DefaultErrorStrategy());
		assertTrue(p.errorSyncEnabled());
	}

	@Test
	public void bailSubclassThatOverridesSyncMustReenable() {
		ParserInterpreter p = parser(1);
		p.setErrorHandler(new BailErrorStrategy() {
			@Override
			public void sync(Parser recognizer) {
				// custom work
			}

			@Override
			public boolean isSyncRequired() {
				return true;
			}
		});
		assertTrue(p.errorSyncEnabled());
	}

	@Test
	public void noConsumePredictPreservesLt1Cache() {
		ParserInterpreter p = parser(1);
		CommonTokenStream tokens = (CommonTokenStream) p.getInputStream();
		Token first = tokens.LT(1);
		assertSame(first, tokens.cachedLT1());
		// Rewind to the current index (adaptivePredict no-consume case).
		tokens.seek(tokens.index());
		assertSame(first, tokens.cachedLT1());
		assertSame(first, tokens.LT(1));
	}

	@Test
	public void consumeRecordsLastConsumedForExitRule() {
		ParserInterpreter p = parser(1, 2);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		Token first = p.getInputStream().LT(1);
		p.consume(first);
		assertSame(first, p.lastConsumed);
		p.exitRule();
		assertSame(first, ctx.stop);
	}

	@Test
	public void matchDoesNotCallReportMatchWhenNotRecovering() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		final int[] reports = new int[1];
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override
			public void reportMatch(Parser recognizer) {
				reports[0]++;
				super.reportMatch(recognizer);
			}
		});
		assertFalse(p.errorRecoveryMode);
		p.match(1);
		assertEquals("success path must skip reportMatch", 0, reports[0]);
	}

	@Test
	public void matchCallsReportMatchWhileRecovering() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		final int[] reports = new int[1];
		class ArmingStrategy extends DefaultErrorStrategy {
			void arm(Parser rec) {
				beginErrorCondition(rec);
			}

			@Override
			public void reportMatch(Parser recognizer) {
				reports[0]++;
				super.reportMatch(recognizer);
			}
		}
		ArmingStrategy strategy = new ArmingStrategy();
		p.setErrorHandler(strategy);
		strategy.arm(p);
		assertTrue(p.errorRecoveryMode);
		p.match(1);
		assertEquals(1, reports[0]);
		assertFalse("reportMatch must leave recovery", p.errorRecoveryMode);
	}

	@Test
	public void customStrategyIsNotifiedOnEverySuccessfulMatch() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(true);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		InterpreterRuleContext ctx = new InterpreterRuleContext(null, -1, 0);
		p.setContext(ctx);
		final int[] reports = new int[1];
		p.setErrorHandler(new DefaultErrorStrategy() {
			@Override
			public boolean isReportMatchRequired() {
				return true;
			}

			@Override
			public boolean inErrorRecoveryMode(Parser recognizer) {
				return true;
			}

			@Override
			public void reportMatch(Parser recognizer) {
				reports[0]++;
			}
		});
		assertFalse(p.errorRecoveryMode);
		assertTrue(p.reportMatchRequired);
		Token matched = p.match(1);
		assertEquals(1, reports[0]);
		assertTrue(ctx.getChild(0) instanceof ErrorNode);
		assertSame(matched, ((ErrorNode) ctx.getChild(0)).getSymbol());
	}

	/**
	 * A strategy that does not override {@link ANTLRErrorStrategy#isReportMatchRequired}
	 * keeps the interface default, which is to report every successful match.
	 */
	@Test
	public void interfaceDefaultReportsEverySuccessfulMatch() {
		ParserInterpreter p = parser(1);
		p.setBuildParseTree(false);
		p.setState(p.getATN().ruleToStartState[0].stateNumber);
		p.setContext(new InterpreterRuleContext(null, -1, 0));
		final int[] reports = new int[1];
		final DefaultErrorStrategy delegate = new DefaultErrorStrategy();
		p.setErrorHandler(new ANTLRErrorStrategy() {
			@Override
			public void reset(Parser recognizer) {
				delegate.reset(recognizer);
			}

			@Override
			public Token recoverInline(Parser recognizer) throws RecognitionException {
				return delegate.recoverInline(recognizer);
			}

			@Override
			public void recover(Parser recognizer, RecognitionException e) {
				delegate.recover(recognizer, e);
			}

			@Override
			public void sync(Parser recognizer) {
				delegate.sync(recognizer);
			}

			@Override
			public boolean inErrorRecoveryMode(Parser recognizer) {
				return false;
			}

			@Override
			public void reportMatch(Parser recognizer) {
				reports[0]++;
			}

			@Override
			public void reportError(Parser recognizer, RecognitionException e) {
			}
		});
		assertTrue(p.reportMatchRequired);
		p.match(1);
		assertEquals(1, reports[0]);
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
		ParseTreeListener probe = new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode node) { }
			@Override public void visitErrorNode(ErrorNode node) { }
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
		assertEquals(1, pSync._syncLa(decState));
		assertFalse(pSync._syncChoiceMiss());
		des.endErrorCondition(pSync);
		assertEquals(1, pSync._syncLa(decState));
		assertEquals(1, pSync._laAt(decState));
		des.nextTokensContext = pSync.getContext();
		assertEquals(1, pSync._laAt(decState));
		des.nextTokensContext = pSync.getContext();
		assertFalse(pSync._syncChoiceMiss());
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

		// 5. ErrorDispatchCache lock-free snapshot mismatch: cached != null && cached.snapshot != snap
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

}
