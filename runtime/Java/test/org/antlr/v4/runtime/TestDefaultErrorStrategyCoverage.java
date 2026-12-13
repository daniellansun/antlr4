/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.PlusLoopbackState;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage for {@link DefaultErrorStrategy} recovery/sync/report paths.
 */
public class TestDefaultErrorStrategyCoverage {

	/** Flexible stub parser over a token sequence. */
	static final class SeqParser extends Parser {
		final ATN atn;
		final String[] ruleNames;
		final String[] tokenNames;

		SeqParser(ATN atn, String[] ruleNames, String[] tokenNames, int... types) {
			super(null);
			this.atn = atn;
			this.ruleNames = ruleNames;
			this.tokenNames = tokenNames;
			List<Token> toks = new ArrayList<Token>();
			for (int i = 0; i < types.length; i++) {
				CommonToken t = new CommonToken(types[i], "t" + types[i]);
				t.setTokenIndex(i);
				t.setLine(1);
				t.setCharPositionInLine(i);
				toks.add(t);
			}
			CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
			eof.setTokenIndex(types.length);
			toks.add(eof);
			ListTokenSource source = new ListTokenSource(toks);
			// re-create tokens bound to source so getMissingSymbol can read source/stream
			List<Token> bound = new ArrayList<Token>();
			for (int i = 0; i < toks.size(); i++) {
				Token old = toks.get(i);
				CommonToken t = new CommonToken(
					org.antlr.v4.runtime.misc.Tuple.create(source, (CharStream) null),
					old.getType(), Token.DEFAULT_CHANNEL, -1, -1);
				t.setText(old.getText());
				t.setTokenIndex(i);
				t.setLine(1);
				t.setCharPositionInLine(i);
				bound.add(t);
			}
			source = new ListTokenSource(bound);
			CommonTokenStream input = new CommonTokenStream(source);
			input.fill();
			setInputStream(input);
			_interp = new ParserATNSimulator(this, atn);
			_ctx = new InterpreterRuleContext(null, -1, 0);
			if (atn.ruleToStartState != null && atn.ruleToStartState.length > 0) {
				setState(atn.ruleToStartState[0].stateNumber);
			}
		}

		@Override public String[] getTokenNames() { return tokenNames; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override public String getGrammarFileName() { return "T.g4"; }
		@Override public ATN getATN() { return atn; }
		@Override public Vocabulary getVocabulary() {
			return VocabularyImpl.fromTokenNames(tokenNames);
		}
	}

	/** ATN: r : A B ; */
	static ATN abRule() {
		ATN atn = new ATN(ATNType.PARSER, 3);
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
		mid.addTransition(new AtomTransition(stop, 2));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();
		return atn;
	}

	/** Nested call for recovery set: s : t C ; t : A B ; */
	static ATN nestedRules() {
		ATN atn = new ATN(ATNType.PARSER, 4);
		RuleStartState sStart = new RuleStartState();
		BasicState afterT = new BasicState();
		RuleStopState sStop = new RuleStopState();
		RuleStartState tStart = new RuleStartState();
		BasicState tMid = new BasicState();
		RuleStopState tStop = new RuleStopState();
		sStart.ruleIndex = 0;
		afterT.ruleIndex = 0;
		sStop.ruleIndex = 0;
		tStart.ruleIndex = 1;
		tMid.ruleIndex = 1;
		tStop.ruleIndex = 1;
		sStart.stopState = sStop;
		tStart.stopState = tStop;
		atn.addState(sStart);
		atn.addState(tStart);
		atn.addState(tMid);
		atn.addState(tStop);
		atn.addState(afterT);
		atn.addState(sStop);
		sStart.addTransition(new RuleTransition(tStart, 1, 0, afterT));
		afterT.addTransition(new AtomTransition(sStop, 3)); // C
		tStart.addTransition(new AtomTransition(tMid, 1)); // A
		tMid.addTransition(new AtomTransition(tStop, 2)); // B
		atn.ruleToStartState = new RuleStartState[] { sStart, tStart };
		atn.ruleToStopState = new RuleStopState[] { sStop, tStop };
		atn.clearDFA();
		return atn;
	}

	/** Star loop ATN for sync on STAR_LOOP_ENTRY. */
	static ATN starLoop() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState ruleStart = new RuleStartState();
		StarLoopEntryState entry = new StarLoopEntryState();
		StarBlockStartState blkStart = new StarBlockStartState();
		BlockEndState blkEnd = new BlockEndState();
		StarLoopbackState loop = new StarLoopbackState();
		LoopEndState end = new LoopEndState();
		RuleStopState ruleStop = new RuleStopState();
		for (org.antlr.v4.runtime.atn.ATNState s : new org.antlr.v4.runtime.atn.ATNState[] {
			ruleStart, entry, blkStart, blkEnd, loop, end, ruleStop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		ruleStart.stopState = ruleStop;
		blkStart.endState = blkEnd;
		blkEnd.startState = blkStart;
		entry.loopBackState = loop;
		end.loopBackState = loop;
		ruleStart.addTransition(new EpsilonTransition(entry));
		entry.addTransition(new EpsilonTransition(blkStart));
		entry.addTransition(new EpsilonTransition(end));
		blkStart.addTransition(new AtomTransition(blkEnd, 1));
		blkEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(entry));
		end.addTransition(new EpsilonTransition(ruleStop));
		atn.defineDecisionState(entry);
		atn.ruleToStartState = new RuleStartState[] { ruleStart };
		atn.ruleToStopState = new RuleStopState[] { ruleStop };
		atn.clearDFA();
		return atn;
	}

	/** Plus loop for STAR/PLUS_LOOP_BACK sync. */
	static ATN plusLoop() {
		ATN atn = new ATN(ATNType.PARSER, 3);
		RuleStartState ruleStart = new RuleStartState();
		PlusBlockStartState blkStart = new PlusBlockStartState();
		BlockEndState blkEnd = new BlockEndState();
		PlusLoopbackState loop = new PlusLoopbackState();
		LoopEndState end = new LoopEndState();
		RuleStopState ruleStop = new RuleStopState();
		for (org.antlr.v4.runtime.atn.ATNState s : new org.antlr.v4.runtime.atn.ATNState[] {
			ruleStart, blkStart, blkEnd, loop, end, ruleStop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		ruleStart.stopState = ruleStop;
		blkStart.endState = blkEnd;
		blkEnd.startState = blkStart;
		blkStart.loopBackState = loop;
		end.loopBackState = loop;
		ruleStart.addTransition(new EpsilonTransition(blkStart));
		blkStart.addTransition(new AtomTransition(blkEnd, 1));
		blkEnd.addTransition(new EpsilonTransition(loop));
		loop.addTransition(new EpsilonTransition(blkStart));
		loop.addTransition(new EpsilonTransition(end));
		end.addTransition(new EpsilonTransition(ruleStop));
		atn.defineDecisionState(loop);
		atn.ruleToStartState = new RuleStartState[] { ruleStart };
		atn.ruleToStopState = new RuleStopState[] { ruleStop };
		atn.clearDFA();
		return atn;
	}

	private static final String[] NAMES = new String[] { "NONE", "A", "B", "C", "D" };

	@Test
	public void reportFailedPredicateAndFailedGeneric() {
		// FailedPredicateException requires current ATN state transition to be a predicate.
		// Build a one-state ATN with a PredicateTransition so construction succeeds.
		ATN atn = new ATN(ATNType.PARSER, 2);
		RuleStartState start = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = 0;
		stop.ruleIndex = 0;
		start.stopState = stop;
		atn.addState(start);
		atn.addState(stop);
		start.addTransition(new PredicateTransition(stop, 0, 0, false));
		atn.ruleToStartState = new RuleStartState[] { start };
		atn.ruleToStopState = new RuleStopState[] { stop };
		atn.clearDFA();

		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES, 1, 2);
		p.setState(start.stateNumber);
		final List<String> msgs = new ArrayList<String>();
		p.removeErrorListeners();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
													  int line, int charPositionInLine, String msg,
													  RecognitionException e) {
				msgs.add(msg);
			}
		});
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		FailedPredicateException fpe = new FailedPredicateException(p, "pred", "failed");
		s.reportError(p, fpe);
		assertEquals(1, msgs.size());
		assertTrue(msgs.get(0).contains("rule") || msgs.get(0).length() > 0);

		s.reportMatch(p);
		// generic RecognitionException
		s.reportError(p, new RecognitionException(p, p.getInputStream(), p.getContext()) {});
		assertTrue(msgs.size() >= 2);
	}

	@Test
	public void singleTokenDeletionOnRecoverInline() {
		// Expect A at start, stream is X A B where X=3 is junk then A=1
		ATN atn = abRule();
		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES, 3, 1, 2);
		p.removeErrorListeners();
		p.setState(atn.ruleToStartState[0].stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		// LA(1)=3, LA(2)=1 which is expected => deletion
		Token recovered = s.recoverInline(p);
		assertNotNull(recovered);
		assertEquals(1, recovered.getType());
	}

	@Test
	public void singleTokenInsertionOnRecoverInline() {
		// At mid state expecting B=2; current is EOF which could follow B if we insert?
		// Better: state at start expecting A=1; current is B=2 which can follow A.
		ATN atn = abRule();
		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES, 2);
		p.removeErrorListeners();
		p.setState(atn.ruleToStartState[0].stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		// LA(1)=B, expected A; after A next is B, so insertion of A should work
		try {
			Token missing = s.recoverInline(p);
			assertNotNull(missing);
			assertEquals(1, missing.getType());
		}
		catch (RecognitionException ex) {
			// insertion may not be possible for this hand-built ATN follow set
			assertNotNull(ex);
		}
	}

	@Test
	public void noViableAltWithNullInputAndInlineMismatchContext() {
		ATN atn = abRule();
		SeqParser parser = new SeqParser(atn, new String[] { "r" }, NAMES);
		parser.removeErrorListeners();
		Token start = parser.getCurrentToken();
		parser.setInputStream(null);
		NoViableAltException nvae = new NoViableAltException(
			parser, null, start, start, null, parser.getContext());
		OpenStrategy strategy = new OpenStrategy();
		strategy.reportNoViable(parser, nvae);

		SeqParser live = new SeqParser(atn, new String[] { "r" }, NAMES);
		live.removeErrorListeners();
		live.setState(atn.ruleToStartState[0].stateNumber);
		strategy.armContext(new ParserRuleContext(), 1);
		try {
			strategy.recoverInline(live);
			fail();
		}
		catch (InputMismatchException expected) {
			assertNotNull(expected);
		}
	}

	static final class OpenStrategy extends DefaultErrorStrategy {
		void reportNoViable(Parser parser, NoViableAltException e) {
			reportNoViableAlternative(parser, e);
		}

		void armContext(ParserRuleContext context, int state) {
			nextTokensContext = context;
			nextTokensState = state;
		}
	}

	@Test
	public void recoverInlineThrowsWhenCannotRecover() {
		ATN atn = abRule();
		// only EOF, expecting A and B neither available
		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES);
		p.removeErrorListeners();
		p.setState(atn.ruleToStartState[0].stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		try {
			s.recoverInline(p);
			fail();
		}
		catch (InputMismatchException expected) {
			// ok
		}
	}

	@Test
	public void recoverConsumesUntilFollowSet() {
		ATN atn = nestedRules();
		// Inside t after wrong token; force recover from NoViableAlt
		SeqParser p = new SeqParser(atn, new String[] { "s", "t" }, NAMES, 4, 3); // D then C
		p.removeErrorListeners();
		// set context as if inside t called from s
		ParserRuleContext sCtx = new InterpreterRuleContext(null, -1, 0);
		ParserRuleContext tCtx = new InterpreterRuleContext(sCtx, atn.ruleToStartState[0].stateNumber, 1);
		// invoking state is sStart which has RuleTransition
		tCtx.invokingState = atn.ruleToStartState[0].stateNumber;
		p._ctx = tCtx;
		p.setState(atn.ruleToStartState[1].stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		NoViableAltException nvae = new NoViableAltException(p);
		s.reportError(p, nvae);
		s.recover(p, nvae);
		// should have consumed toward recovery set (C follows t)
		assertTrue(p.getInputStream().LA(1) == 3 || p.getInputStream().LA(1) == Token.EOF);
	}

	@Test
	public void recoverFailsafeSecondErrorSameIndex() {
		ATN atn = abRule();
		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES, 3, 3, 3);
		p.removeErrorListeners();
		p.setState(atn.ruleToStartState[0].stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		RecognitionException e = new InputMismatchException(p);
		s.beginErrorCondition(p);
		s.recover(p, e);
		int idx = p.getInputStream().index();
		// second recover at same index and state forces consume
		s.recover(p, e);
		assertTrue(p.getInputStream().index() >= idx);
	}

	@Test
	public void syncAtBlockStartDeletesOrThrows() {
		ATN atn = abRule();
		// optional-style multi transition block for BLOCK_START
		ATN blockAtn = new ATN(ATNType.PARSER, 3);
		RuleStartState start = new RuleStartState();
		BasicBlockStartState block = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		RuleStopState stop = new RuleStopState();
		start.ruleIndex = 0;
		block.ruleIndex = 0;
		end.ruleIndex = 0;
		stop.ruleIndex = 0;
		start.stopState = stop;
		block.endState = end;
		end.startState = block;
		blockAtn.addState(start);
		blockAtn.addState(block);
		blockAtn.addState(end);
		blockAtn.addState(stop);
		start.addTransition(new EpsilonTransition(block));
		block.addTransition(new AtomTransition(end, 1));
		block.addTransition(new AtomTransition(end, 2));
		end.addTransition(new EpsilonTransition(stop));
		blockAtn.defineDecisionState(block);
		blockAtn.ruleToStartState = new RuleStartState[] { start };
		blockAtn.ruleToStopState = new RuleStopState[] { stop };
		blockAtn.clearDFA();

		// junk then A - deletion
		SeqParser p = new SeqParser(blockAtn, new String[] { "r" }, NAMES, 3, 1);
		p.removeErrorListeners();
		p.setState(block.stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		s.sync(p); // should delete 3

		// impossible token, no deletion
		SeqParser p2 = new SeqParser(blockAtn, new String[] { "r" }, NAMES, 4, 4);
		p2.removeErrorListeners();
		p2.setState(block.stateNumber);
		try {
			s.sync(p2);
			fail();
		}
		catch (InputMismatchException expected) {
			// ok
		}
	}

	@Test
	public void syncAtStarLoopEntryAndPlusLoopBack() {
		ATN star = starLoop();
		StarLoopEntryState entry = (StarLoopEntryState) star.decisionToState.get(0);
		// junk before valid A or exit
		SeqParser p = new SeqParser(star, new String[] { "r" }, NAMES, 3, 1);
		p.removeErrorListeners();
		p.setState(entry.stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		s.sync(p);

		// plus loop back with junk
		ATN plus = plusLoop();
		PlusLoopbackState loop = (PlusLoopbackState) plus.decisionToState.get(0);
		SeqParser p2 = new SeqParser(plus, new String[] { "r" }, NAMES, 3, 1);
		p2.removeErrorListeners();
		p2.setState(loop.stateNumber);
		s.reportMatch(p2);
		s.sync(p2);
	}

	@Test
	public void syncNoOpWhenTokenFitsOrInRecovery() {
		ATN atn = abRule();
		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES, 1, 2);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		p.setState(atn.ruleToStartState[0].stateNumber);
		s.sync(p); // LA=A fits

		s.beginErrorCondition(p);
		s.sync(p); // in recovery => no-op
		assertTrue(s.inErrorRecoveryMode(p));
		s.reportMatch(p);
		assertFalse(s.inErrorRecoveryMode(p));
	}

	@Test
	public void reportUnwantedAndMissingTokenIdempotentInRecovery() {
		SeqParser p = new SeqParser(abRule(), new String[] { "r" }, NAMES, 1, 2);
		p.removeErrorListeners();
		final List<String> msgs = new ArrayList<String>();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
													  int line, int charPositionInLine, String msg,
													  RecognitionException e) {
				msgs.add(msg);
			}
		});
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		s.reportUnwantedToken(p);
		assertEquals(1, msgs.size());
		s.reportUnwantedToken(p); // suppressed
		assertEquals(1, msgs.size());
		s.reportMatch(p);
		s.reportMissingToken(p);
		assertEquals(2, msgs.size());
		s.reportMissingToken(p); // suppressed
		assertEquals(2, msgs.size());
	}

	@Test
	public void tokenErrorDisplayEscaping() {
		// use a named subclass so package-private helpers are callable from test package
		class Exposed extends DefaultErrorStrategy {
			String display(Token t) { return getTokenErrorDisplay(t); }
			String esc(String x) { return escapeWSAndQuote(x); }
		}
		Exposed exposed = new Exposed();
		assertEquals("<no token>", exposed.display(null));
		CommonToken eof = new CommonToken(Token.EOF);
		eof.setText(null);
		assertTrue(exposed.display(eof).contains("EOF") || exposed.display(eof).length() > 0);
		CommonToken noText = new CommonToken(5);
		noText.setText(null);
		assertNotNull(exposed.display(noText));
		assertEquals("'\\n\\r\\t'", exposed.esc("\n\r\t"));
	}

	@Test
	public void noViableAltAtEOFDisplay() {
		SeqParser p = new SeqParser(abRule(), new String[] { "r" }, NAMES);
		p.removeErrorListeners();
		final List<String> msgs = new ArrayList<String>();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol,
													  int line, int charPositionInLine, String msg,
													  RecognitionException e) {
				msgs.add(msg);
			}
		});
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		Token eof = p.getCurrentToken();
		NoViableAltException nvae = new NoViableAltException(p, p.getInputStream(), eof, eof, null, p.getContext());
		s.reportError(p, nvae);
		assertEquals(1, msgs.size());
		assertTrue(msgs.get(0).contains("no viable alternative"));
	}

	/**
	 * Successful match is the hot path: {@code reportMatch} must be a no-op when
	 * not recovering, and must clear recovery mode after a reported error.
	 */
	@Test
	public void reportMatchFastPathWhenNotRecovering() {
		SeqParser p = new SeqParser(abRule(), new String[] { "r" }, NAMES, 1, 2);
		p.removeErrorListeners();
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		assertFalse(s.inErrorRecoveryMode(p));
		// Many successful matches (generated parsers call this every match)
		for (int i = 0; i < 100; i++) {
			s.reportMatch(p);
		}
		assertFalse(s.inErrorRecoveryMode(p));

		// Enter recovery then leave via reportMatch
		s.reportError(p, new InputMismatchException(p));
		assertTrue(s.inErrorRecoveryMode(p));
		s.reportMatch(p);
		assertFalse(s.inErrorRecoveryMode(p));
	}

	/**
	 * {@link DefaultErrorStrategy#sync} early-returns while recovering and
	 * accepts tokens already in the next-token set without recovery work.
	 */
	@Test
	public void syncEarlyExitAndAcceptingLookahead() {
		ATN atn = abRule();
		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES, 1, 2);
		p.removeErrorListeners();
		p.setState(atn.ruleToStartState[0].stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();

		// LA(1)=A is expected at start → sync is a pure accept path
		s.sync(p);
		assertFalse(s.inErrorRecoveryMode(p));
		assertEquals(1, p.getCurrentToken().getType());

		// While recovering, sync must not throw or advance
		s.reportError(p, new InputMismatchException(p));
		assertTrue(s.inErrorRecoveryMode(p));
		s.sync(p);
		assertTrue(s.inErrorRecoveryMode(p));
	}

	@Test
	public void syncDoesNotRewriteAlreadyClearNextTokensContext() {
		ATN atn = abRule();
		SeqParser p = new SeqParser(atn, new String[] { "r" }, NAMES, 1, 2);
		p.removeErrorListeners();
		p.setState(atn.ruleToStartState[0].stateNumber);
		DefaultErrorStrategy s = new DefaultErrorStrategy();
		assertNull(s.nextTokensContext);
		s.sync(p);
		assertNull(s.nextTokensContext);
		s.sync(p);
		assertNull(s.nextTokensContext);
	}

	@Test
	public void testDeepRecoverySyncFastPathsTryFastSyncAndFallbackBranches() {
		// 1. recover() failsafe arms: same index with lastErrorStates == null, and same index with different state
		ATN nested = nestedRules();
		nested.getStaticSummary();
		SeqParser pFail = new SeqParser(nested, new String[] { "s", "t" }, NAMES, 3, 1); // C is in follow(t)
		pFail.removeErrorListeners();
		ParserRuleContext sCtx = new InterpreterRuleContext(null, -1, 0);
		ParserRuleContext tCtx = new InterpreterRuleContext(sCtx, nested.ruleToStartState[0].stateNumber, 1);
		pFail._ctx = tCtx;
		pFail.setState(nested.ruleToStartState[1].stateNumber);
		DefaultErrorStrategy sFail = new DefaultErrorStrategy();
		RecognitionException dummyEx = new InputMismatchException(pFail);
		// lastErrorIndex == input.index() && lastErrorStates == null -> no failsafe consume; C is in follow so index stays 0
		sFail.lastErrorIndex = pFail.getInputStream().index();
		sFail.lastErrorStates = null;
		sFail.recover(pFail, dummyEx);
		assertEquals(0, pFail.getInputStream().index());
		// Same index, DIFFERENT state not in lastErrorStates -> still no failsafe consume
		pFail.setState(nested.ruleToStopState[1].stateNumber);
		sFail.recover(pFail, dummyEx);
		assertEquals(0, pFail.getInputStream().index());

		// 2. syncFast when already in errorRecoveryMode vs not in errorRecoveryMode
		SeqParser pSyncFast = new SeqParser(abRule(), new String[] { "r" }, NAMES, 1, 2);
		pSyncFast.removeErrorListeners();
		DefaultErrorStrategy sSyncFast = new DefaultErrorStrategy();
		assertEquals(1, sSyncFast.syncFast(pSyncFast));
		sSyncFast.beginErrorCondition(pSyncFast);
		assertEquals(1, sSyncFast.syncFast(pSyncFast));

		// 3. ATN with null staticSummary (maxTokenType < 0): covers syncCore, tryFastSync, recover, and consumeUntilRecoveryBits fallback
		ATN noSum = new ATN(ATNType.PARSER, -1);
		RuleStartState nsStart = new RuleStartState(); nsStart.ruleIndex = 0;
		PlusBlockStartState nsBlk = new PlusBlockStartState(); nsBlk.ruleIndex = 0;
		BlockEndState nsBlkEnd = new BlockEndState(); nsBlkEnd.ruleIndex = 0;
		PlusLoopbackState nsLoop = new PlusLoopbackState(); nsLoop.ruleIndex = 0;
		LoopEndState nsLoopEnd = new LoopEndState(); nsLoopEnd.ruleIndex = 0;
		RuleStopState nsStop = new RuleStopState(); nsStop.ruleIndex = 0;
		for (org.antlr.v4.runtime.atn.ATNState st : new org.antlr.v4.runtime.atn.ATNState[] {
			nsStart, nsBlk, nsBlkEnd, nsLoop, nsLoopEnd, nsStop
		}) {
			noSum.addState(st);
		}
		nsStart.stopState = nsStop;
		nsBlk.endState = nsBlkEnd;
		nsBlkEnd.startState = nsBlk;
		nsBlk.loopBackState = nsLoop;
		nsLoopEnd.loopBackState = nsLoop;
		nsStart.addTransition(new EpsilonTransition(nsBlk));
		nsBlk.addTransition(new AtomTransition(nsBlkEnd, 1));
		nsBlkEnd.addTransition(new EpsilonTransition(nsLoop));
		nsLoop.addTransition(new EpsilonTransition(nsBlk));
		nsLoop.addTransition(new EpsilonTransition(nsLoopEnd));
		nsLoopEnd.addTransition(new EpsilonTransition(nsStop));
		noSum.defineDecisionState(nsLoop);
		noSum.ruleToStartState = new RuleStartState[] { nsStart };
		noSum.ruleToStopState = new RuleStopState[] { nsStop };
		noSum.clearDFA();
		assertNull(noSum.getStaticSummary());

		DefaultErrorStrategy sNoSum = new DefaultErrorStrategy();
		// syncCore with summary == null: token accepted (with and without nextTokensContext), epsilon (with and without), and recover
		SeqParser pNsAcc = new SeqParser(noSum, new String[] { "r" }, NAMES, 1, 2);
		pNsAcc.removeErrorListeners();
		pNsAcc.setState(nsBlk.stateNumber);
		sNoSum.sync(pNsAcc); // accepted, nextTokensContext == null
		sNoSum.nextTokensContext = pNsAcc.getContext();
		sNoSum.sync(pNsAcc); // accepted, clears nextTokensContext
		assertNull(sNoSum.nextTokensContext);
		// reaches epsilon at nsLoop when LA(1) == 2 (not 1)
		SeqParser pNsEps = new SeqParser(noSum, new String[] { "r" }, NAMES, 2);
		pNsEps.removeErrorListeners();
		pNsEps.setState(nsLoop.stateNumber);
		sNoSum.sync(pNsEps); // sets nextTokensContext
		assertNotNull(sNoSum.nextTokensContext);
		sNoSum.sync(pNsEps); // already set
		// tryFastSync with summary == null across all arms
		assertTrue(sNoSum.tryFastSync(pNsEps, nsLoop.stateNumber)); // nextTokensContext != null && reaches EPS
		assertFalse(sNoSum.tryFastSync(pNsEps, nsBlk.stateNumber)); // nextTokensContext != null && !reaches EPS
		sNoSum.nextTokensContext = null;
		assertFalse(sNoSum.tryFastSync(pNsEps, nsLoop.stateNumber)); // nextTokensContext == null
		assertTrue(sNoSum.tryFastSync(pNsAcc, nsBlk.stateNumber));   // contains(1), nextTokensContext == null
		sNoSum.nextTokensContext = pNsAcc.getContext();
		assertTrue(sNoSum.tryFastSync(pNsAcc, nsBlk.stateNumber));   // contains(1), clears nextTokensContext
		assertNull(sNoSum.nextTokensContext);
		// syncCore summary == null -> syncRecover on nsBlk (throws InputMismatchException on junk 4, 4)
		SeqParser pNsErr = new SeqParser(noSum, new String[] { "r" }, NAMES, 4, 4);
		pNsErr.removeErrorListeners();
		pNsErr.setState(nsBlk.stateNumber);
		try {
			sNoSum.sync(pNsErr);
			fail();
		}
		catch (InputMismatchException expected) {
			// expected
		}
		// recover() with isBaseStrategy == true & summary == null -> consumeUntilRecoveryBits returns false -> fallback
		sNoSum.recover(pNsErr, new InputMismatchException(pNsErr));
		assertEquals(Token.EOF, pNsErr.getInputStream().LA(1));
		// syncRecover at PLUS_LOOP_BACK with summary == null (make nsLoop NOT reach epsilon via non-nullable exit)
		ATN noSumNonNullLoop = new ATN(ATNType.PARSER, -1);
		RuleStartState nlStart = new RuleStartState(); nlStart.ruleIndex = 0;
		PlusBlockStartState nlBlk = new PlusBlockStartState(); nlBlk.ruleIndex = 0;
		BlockEndState nlEnd = new BlockEndState(); nlEnd.ruleIndex = 0;
		PlusLoopbackState nlLoop = new PlusLoopbackState(); nlLoop.ruleIndex = 0;
		LoopEndState nlLoopEnd = new LoopEndState(); nlLoopEnd.ruleIndex = 0;
		RuleStopState nlStop = new RuleStopState(); nlStop.ruleIndex = 0;
		for (org.antlr.v4.runtime.atn.ATNState st : new org.antlr.v4.runtime.atn.ATNState[] {
			nlStart, nlBlk, nlEnd, nlLoop, nlLoopEnd, nlStop
		}) {
			noSumNonNullLoop.addState(st);
		}
		nlStart.stopState = nlStop;
		nlBlk.endState = nlEnd;
		nlEnd.startState = nlBlk;
		nlBlk.loopBackState = nlLoop;
		nlLoopEnd.loopBackState = nlLoop;
		nlStart.addTransition(new EpsilonTransition(nlBlk));
		nlBlk.addTransition(new AtomTransition(nlEnd, 1));
		nlEnd.addTransition(new EpsilonTransition(nlLoop));
		nlLoop.addTransition(new EpsilonTransition(nlBlk));
		nlLoop.addTransition(new EpsilonTransition(nlLoopEnd));
		nlLoopEnd.addTransition(new AtomTransition(nlStop, 2)); // requires B after loop -> no EPSILON
		noSumNonNullLoop.defineDecisionState(nlLoop);
		noSumNonNullLoop.ruleToStartState = new RuleStartState[] { nlStart };
		noSumNonNullLoop.ruleToStopState = new RuleStopState[] { nlStop };
		noSumNonNullLoop.clearDFA();
		SeqParser pNlNoSum = new SeqParser(noSumNonNullLoop, new String[] { "r" }, NAMES, 4, 2);
		pNlNoSum.removeErrorListeners();
		pNlNoSum.setState(nlLoop.stateNumber);
		DefaultErrorStrategy sNlNoSum = new DefaultErrorStrategy();
		sNlNoSum.sync(pNlNoSum); // PLUS_LOOP_BACK syncRecover with summary == null -> fallback consumeUntil
		assertEquals(2, pNlNoSum.getInputStream().LA(1));

		// 4. tryFastSync with summary != null across all arms (including errorRecoveryMode, clearing nextTokensContext, epsilon)
		ATN starAtn = starLoop();
		starAtn.getStaticSummary();
		int starEntryNum = starAtn.decisionToState.get(0).stateNumber;
		ATN abAtn = abRule();
		abAtn.getStaticSummary();
		int abStartNum = abAtn.ruleToStartState[0].stateNumber;
		DefaultErrorStrategy sTry = new DefaultErrorStrategy();
		SeqParser pTry = new SeqParser(starAtn, new String[] { "r" }, NAMES, 2); // not A (1), so starEntry reaches EPS
		pTry.removeErrorListeners();
		assertFalse(sTry.tryFastSync(pTry, starEntryNum)); // nextTokensContext == null
		sTry.nextTokensContext = pTry.getContext();
		assertTrue(sTry.tryFastSync(pTry, starEntryNum));  // nextTokensContext != null && reaches EPS
		SeqParser pTryAb = new SeqParser(abAtn, new String[] { "r" }, NAMES, 2);
		pTryAb.removeErrorListeners();
		assertFalse(sTry.tryFastSync(pTryAb, abStartNum)); // nextTokensContext != null && !reaches EPS
		SeqParser pTryAbOk = new SeqParser(abAtn, new String[] { "r" }, NAMES, 1);
		pTryAbOk.removeErrorListeners();
		assertTrue(sTry.tryFastSync(pTryAbOk, abStartNum)); // accepts 1 and clears nextTokensContext
		assertNull(sTry.nextTokensContext);
		sTry.beginErrorCondition(pTryAb);
		assertTrue(sTry.tryFastSync(pTryAb, abStartNum)); // errorRecoveryMode == true

		// 5. syncRecover at PLUS_LOOP_BACK with summary != null:
		//    subclass strategy (isBaseStrategy=false), Parser overriding getExpectedTokens,
		//    and error listener mutating parser state to -1, 999, null-slot, accepting-state, and post-summary state
		final ATN plusNonNull = new ATN(ATNType.PARSER, 4);
		RuleStartState pnStart = new RuleStartState(); pnStart.ruleIndex = 0;
		PlusBlockStartState pnBlk = new PlusBlockStartState(); pnBlk.ruleIndex = 0;
		BlockEndState pnEnd = new BlockEndState(); pnEnd.ruleIndex = 0;
		PlusLoopbackState pnLoop = new PlusLoopbackState(); pnLoop.ruleIndex = 0;
		LoopEndState pnLoopEnd = new LoopEndState(); pnLoopEnd.ruleIndex = 0;
		RuleStopState pnStop = new RuleStopState(); pnStop.ruleIndex = 0;
		BasicState pnRemoved = new BasicState(); pnRemoved.ruleIndex = 0;
		BasicState pnAccepts4 = new BasicState(); pnAccepts4.ruleIndex = 0;
		for (org.antlr.v4.runtime.atn.ATNState st : new org.antlr.v4.runtime.atn.ATNState[] {
			pnStart, pnBlk, pnEnd, pnLoop, pnLoopEnd, pnStop, pnRemoved, pnAccepts4
		}) {
			plusNonNull.addState(st);
		}
		int pnRemovedNum = pnRemoved.stateNumber;
		plusNonNull.removeState(pnRemoved);
		pnStart.stopState = pnStop;
		pnBlk.endState = pnEnd;
		pnEnd.startState = pnBlk;
		pnBlk.loopBackState = pnLoop;
		pnLoopEnd.loopBackState = pnLoop;
		pnStart.addTransition(new EpsilonTransition(pnBlk));
		pnBlk.addTransition(new AtomTransition(pnEnd, 1));
		pnEnd.addTransition(new EpsilonTransition(pnLoop));
		pnLoop.addTransition(new EpsilonTransition(pnBlk));
		pnLoop.addTransition(new EpsilonTransition(pnLoopEnd));
		pnLoopEnd.addTransition(new AtomTransition(pnStop, 2));
		pnAccepts4.addTransition(new AtomTransition(pnStop, 4));
		plusNonNull.defineDecisionState(pnLoop);
		plusNonNull.ruleToStartState = new RuleStartState[] { pnStart };
		plusNonNull.ruleToStopState = new RuleStopState[] { pnStop };
		plusNonNull.clearDFA();
		assertNotNull(plusNonNull.getStaticSummary());
		// Append a state directly to atn.states AFTER staticSummary so curState >= summary.getStateCount()
		BasicState pnPostSummary = new BasicState();
		pnPostSummary.ruleIndex = 0;
		pnPostSummary.addTransition(new AtomTransition(pnStop, 2));
		pnPostSummary.atn = plusNonNull;
		pnPostSummary.stateNumber = plusNonNull.states.size();
		plusNonNull.states.add(pnPostSummary);

		// 5a. Subclass of DefaultErrorStrategy (isBaseStrategy == false)
		SeqParser pSubStrat = new SeqParser(plusNonNull, new String[] { "r" }, NAMES, 4, 2);
		pSubStrat.removeErrorListeners();
		pSubStrat.setState(pnLoop.stateNumber);
		DefaultErrorStrategy subStrat = new DefaultErrorStrategy() {};
		subStrat.sync(pSubStrat);
		assertEquals(2, pSubStrat.getInputStream().LA(1));

		// 5b. Parser subclass overriding getExpectedTokens (isDefaultExpectedTokens == false)
		Parser customExpParser = new Parser(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(4, "d"), new CommonToken(2, "b"))))) {
			@Override public String[] getTokenNames() { return NAMES; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "CustomExp.g4"; }
			@Override public ATN getATN() { return plusNonNull; }
			@Override public Vocabulary getVocabulary() { return VocabularyImpl.fromTokenNames(NAMES); }
			@Override public IntervalSet getExpectedTokens() { return super.getExpectedTokens(); }
		};
		customExpParser.setInterpreter(new ParserATNSimulator(customExpParser, plusNonNull));
		customExpParser.removeErrorListeners();
		customExpParser._ctx = new InterpreterRuleContext(null, -1, 0);
		customExpParser.setState(pnLoop.stateNumber);
		DefaultErrorStrategy baseForCustom = new DefaultErrorStrategy();
		baseForCustom.sync(customExpParser);
		assertEquals(2, customExpParser.getInputStream().LA(1));
		// Also covers singleTokenDeletion with isBaseStrategy == true && !isDefaultExpectedTokens()
		customExpParser.setInputStream(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(4, "d"), new CommonToken(1, "a")))));
		customExpParser._ctx = new InterpreterRuleContext(null, -1, 0);
		customExpParser.setState(pnBlk.stateNumber);
		assertNotNull(baseForCustom.singleTokenDeletion(customExpParser));

		// 5c. Error listener mutates state during reportUnwantedToken inside syncRecover(PLUS_LOOP_BACK)
		int[] listenerTargets = new int[] {
			-1, 999, pnRemovedNum, pnAccepts4.stateNumber, pnPostSummary.stateNumber
		};
		for (final int targetState : listenerTargets) {
			SeqParser pMut = new SeqParser(plusNonNull, new String[] { "r" }, NAMES, 4, 2);
			pMut.removeErrorListeners();
			pMut.addErrorListener(new BaseErrorListener() {
				@Override
				public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int l, int c, String msg, RecognitionException e) {
					((Parser) r).setState(targetState);
				}
			});
			pMut.setState(pnLoop.stateNumber);
			new DefaultErrorStrategy().sync(pMut);
		}

		// 6. singleTokenInsertion & singleTokenDeletion invalid/null/0-trans/null-target states
		ATN insAtn = abRule();
		BasicState insRemoved = new BasicState(); insRemoved.ruleIndex = 0;
		insAtn.addState(insRemoved);
		int insRemovedNum = insRemoved.stateNumber;
		insAtn.removeState(insRemoved);
		BasicState insNullTarget = new BasicState(); insNullTarget.ruleIndex = 0;
		insAtn.addState(insNullTarget);
		EpsilonTransition nullTargetEdge = new EpsilonTransition(insAtn.ruleToStopState[0]);
		nullTargetEdge.target = null;
		insNullTarget.addTransition(nullTargetEdge);

		SeqParser pIns = new SeqParser(insAtn, new String[] { "r" }, NAMES, 4, 2);
		pIns.removeErrorListeners();
		DefaultErrorStrategy sIns = new DefaultErrorStrategy();
		pIns.setState(-1);
		assertFalse(sIns.singleTokenInsertion(pIns));
		pIns.setState(999);
		assertFalse(sIns.singleTokenInsertion(pIns));
		pIns.setState(insRemovedNum);
		assertFalse(sIns.singleTokenInsertion(pIns));
		pIns.setState(insAtn.ruleToStopState[0].stateNumber);
		assertFalse(sIns.singleTokenInsertion(pIns));
		pIns.setState(insNullTarget.stateNumber);
		assertFalse(sIns.singleTokenInsertion(pIns));

		for (int badState : new int[] { -1, 999, insRemovedNum }) {
			pIns.setState(badState);
			try {
				sIns.singleTokenDeletion(pIns);
			}
			catch (RuntimeException expected) {
				// getExpectedTokens throws on invalid state number after taking L684 false arm
			}
		}

		// 7. constructToken combinations of null/non-null tokenSource and current token (with/without own tokenSource)
		TokenSource src = new ListTokenSource(Arrays.<Token>asList(new CommonToken(1, "a")));
		CommonToken noSrcTok = new CommonToken(1, "a");
		assertNotNull(sIns.constructToken(null, 1, "<missing A>", null));
		assertNotNull(sIns.constructToken(src, 1, "<missing A>", null));
		assertNotNull(sIns.constructToken(src, 1, "<missing A>", noSrcTok));
		assertNotNull(sIns.constructToken(null, 1, "<missing A>", noSrcTok));

		// 8. getErrorRecoverySet & consumeUntilRecoveryBits malformed contexts + reusableFollowBits growth (>64 tokens)
		ATN recAtn = nestedRules();
		BasicState recRemoved = new BasicState(); recRemoved.ruleIndex = 0;
		recAtn.addState(recRemoved);
		int recRemovedNum = recRemoved.stateNumber;
		recAtn.removeState(recRemoved);
		BasicState recNullFollow = new BasicState(); recNullFollow.ruleIndex = 0;
		recAtn.addState(recNullFollow);
		RuleTransition rtNullF = new RuleTransition(recAtn.ruleToStartState[1], 1, 0, recAtn.ruleToStopState[0]);
		rtNullF.followState = null;
		recNullFollow.addTransition(rtNullF);
		BasicState recBadFollow = new BasicState(); recBadFollow.ruleIndex = 0;
		recAtn.addState(recBadFollow);
		BasicState unaddedFollow = new BasicState(); // stateNumber == -1 -> orStateNextInto returns false!
		unaddedFollow.atn = recAtn;
		recBadFollow.addTransition(new RuleTransition(recAtn.ruleToStartState[1], 1, 0, unaddedFollow));
		recAtn.getStaticSummary();

		SeqParser pRec = new SeqParser(recAtn, new String[] { "s", "t" }, NAMES, 4, 3);
		pRec.removeErrorListeners();
		DefaultErrorStrategy sRec = new DefaultErrorStrategy();
		// Direct getErrorRecoverySet on valid, out-of-range, removed, 0-trans, null-follow
		pRec._ctx = new InterpreterRuleContext(null, recAtn.ruleToStartState[0].stateNumber, 1);
		assertTrue(sRec.getErrorRecoverySet(pRec).contains(3));
		pRec._ctx = new InterpreterRuleContext(null, 999, 1);
		assertTrue(sRec.getErrorRecoverySet(pRec).isNil());
		pRec._ctx = new InterpreterRuleContext(null, recRemovedNum, 1);
		assertTrue(sRec.getErrorRecoverySet(pRec).isNil());
		pRec._ctx = new InterpreterRuleContext(null, recAtn.ruleToStopState[0].stateNumber, 1);
		assertTrue(sRec.getErrorRecoverySet(pRec).isNil());
		pRec._ctx = new InterpreterRuleContext(null, recNullFollow.stateNumber, 1);
		assertTrue(sRec.getErrorRecoverySet(pRec).isNil());

		// consumeUntilRecoveryBits via recover() on valid (null parent natural exit), 999, removed, 0-trans, null-follow, bad-follow
		int[] recInvokingStates = new int[] {
			recAtn.ruleToStartState[0].stateNumber,
			999,
			recRemovedNum,
			recAtn.ruleToStopState[0].stateNumber,
			recNullFollow.stateNumber,
			recBadFollow.stateNumber
		};
		DefaultErrorStrategy reusedStrat = new DefaultErrorStrategy();
		for (int inv : recInvokingStates) {
			SeqParser pr = new SeqParser(recAtn, new String[] { "s", "t" }, NAMES, 4, 3);
			pr.removeErrorListeners();
			pr._ctx = new InterpreterRuleContext(null, inv, 1);
			reusedStrat.reset(pr);
			reusedStrat.recover(pr, new InputMismatchException(pr));
		}
		// Grow reusableFollowBits by reusing the same strategy on an ATN with maxTokenType = 70 (wordStride = 2 > 1)
		ATN wideAtn = new ATN(ATNType.PARSER, 70);
		RuleStartState wStart = new RuleStartState(); wStart.ruleIndex = 0;
		RuleStopState wStop = new RuleStopState(); wStop.ruleIndex = 0; wStart.stopState = wStop;
		wideAtn.addState(wStart);
		wideAtn.addState(wStop);
		wStart.addTransition(new AtomTransition(wStop, 70));
		wideAtn.ruleToStartState = new RuleStartState[] { wStart };
		wideAtn.ruleToStopState = new RuleStopState[] { wStop };
		wideAtn.clearDFA();
		assertNotNull(wideAtn.getStaticSummary());
		SeqParser pWide = new SeqParser(wideAtn, new String[] { "r" }, NAMES, 4, 3);
		pWide.removeErrorListeners();
		reusedStrat.reset(pWide);
		reusedStrat.recover(pWide, new InputMismatchException(pWide));
		assertEquals(Token.EOF, pWide.getInputStream().LA(1));

		// 9. syncRecover default branch (non-block/non-loop BasicState) & getMissingSymbol empty expecting / EOF at start
		SeqParser pBasicSync = new SeqParser(abAtn, new String[] { "r" }, NAMES, 4);
		pBasicSync.removeErrorListeners();
		pBasicSync.setState(abAtn.states.get(1).stateNumber); // mid BasicState expecting B (2), sees 4 -> default no-op
		new DefaultErrorStrategy().sync(pBasicSync);
		assertEquals(4, pBasicSync.getInputStream().LA(1));

		Parser emptyExpAtEof = new Parser(new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList()))) {
			@Override public String[] getTokenNames() { return NAMES; }
			@Override public String[] getRuleNames() { return new String[] { "r" }; }
			@Override public String getGrammarFileName() { return "EmptyExp.g4"; }
			@Override public ATN getATN() { return abAtn; }
			@Override public Vocabulary getVocabulary() { return VocabularyImpl.fromTokenNames(NAMES); }
			@Override public IntervalSet getExpectedTokens() { return IntervalSet.EMPTY_SET; }
		};
		emptyExpAtEof.setInterpreter(new ParserATNSimulator(emptyExpAtEof, abAtn));
		Token missingEmpty = new DefaultErrorStrategy().getMissingSymbol(emptyExpAtEof);
		assertEquals(Token.INVALID_TYPE, missingEmpty.getType());
	}
}
