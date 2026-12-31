/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.atn;

import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.dfa.DFA;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Lifecycle, slot-publication, and invalidation tests for the lazily created
 * {@link AtnOptRegistry} hosted on {@link ATN#optRegistry}.
 */
public class TestAtnOptRegistry {

	/** Lexer ATN with rules {@code AB : 'ab' ;} (type 1) and {@code X : 'x' ;} (type 2). */
	private static ATN buildLexerAbX() {
		ATN atn = new ATN(ATNType.LEXER, 2);
		TokensStartState tokensStart = new TokensStartState();
		tokensStart.ruleIndex = -1;
		atn.addState(tokensStart);

		RuleStartState abStart = new RuleStartState();
		BasicState abMid = new BasicState();
		BasicState abEnd = new BasicState();
		RuleStopState abStop = new RuleStopState();
		for (ATNState s : new ATNState[] { abStart, abMid, abEnd, abStop }) {
			s.ruleIndex = 0;
			atn.addState(s);
		}
		abStart.stopState = abStop;
		abStart.addTransition(new AtomTransition(abMid, 'a'));
		abMid.addTransition(new AtomTransition(abEnd, 'b'));
		abEnd.addTransition(new EpsilonTransition(abStop));

		RuleStartState xStart = new RuleStartState();
		BasicState xEnd = new BasicState();
		RuleStopState xStop = new RuleStopState();
		for (ATNState s : new ATNState[] { xStart, xEnd, xStop }) {
			s.ruleIndex = 1;
			atn.addState(s);
		}
		xStart.stopState = xStop;
		xStart.addTransition(new AtomTransition(xEnd, 'x'));
		xEnd.addTransition(new EpsilonTransition(xStop));

		tokensStart.addTransition(new EpsilonTransition(abStart));
		tokensStart.addTransition(new EpsilonTransition(xStart));
		atn.ruleToStartState = new RuleStartState[] { abStart, xStart };
		atn.ruleToStopState = new RuleStopState[] { abStop, xStop };
		atn.ruleToTokenType = new int[] { 1, 2 };
		atn.lexerActions = new LexerAction[0];
		atn.defineMode("DEFAULT_MODE", tokensStart);
		atn.clearDFA();
		return atn;
	}

	@Test
	public void registryIsLazyStableAndSurvivesClearDFA() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		assertNull(atn.optRegistry);
		AtnOptRegistry reg = atn.getOptRegistry();
		assertNotNull(reg);
		assertSame(reg, atn.optRegistry);
		assertSame(reg, atn.getOptRegistry());
		assertSame("double-checked slow path returns existing current registry",
			reg, AtnOptRegistry.getOrCreate(atn));
		assertNull("direct non-positive lookup on registry returns null", reg.getFixedLiteral(0));
		assertSame(atn, reg.atn);
		assertEquals(atn.structuralEpoch(), reg.structuralEpoch);
		assertTrue(reg.isCurrent());

		atn.clearDFA();
		assertSame("clearDFA must preserve ATN-static registry slots", reg, atn.getOptRegistry());
	}

	@Test
	public void invalidateDropsRegistryAndStaleRegistryNeverPublishes() {
		ATN atn = buildLexerAbX();
		AtnOptRegistry stale = atn.getOptRegistry();
		atn.addState(new BasicState());
		assertNull("structural mutation must drop the registry", atn.optRegistry);
		assertTrue(!stale.isCurrent());

		// A stale/dropped registry never publishes or returns a stale keyword table.
		assertEquals("ab", stale.getFixedLiteral(1));
		assertNull(stale.fixedLiterals);
		Object table = new Object();
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, stale.publishKeywordTable(0, table));
		assertNull(stale.getKeywordTableSlot(0));
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, stale.publishKeywordTable(0, null));

		// Even when a registry held a published table before invalidation, post-invalidation publish returns NO_KEYWORD_TABLE.
		AtnOptRegistry fresh = atn.getOptRegistry();
		assertNotSame(stale, fresh);
		assertTrue(fresh.isCurrent());
		assertSame(table, fresh.publishKeywordTable(0, table));
		atn.bumpStructuralEpoch();
		assertTrue(!fresh.isCurrent());
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, fresh.publishKeywordTable(0, new Object()));
	}

	@Test
	public void epochMismatchWithoutDropReplacesRegistryAndResetsKeywordDfas() {
		ATN atn = buildLexerAbX();
		lexAll(atn, "ab", 0);
		assertNotNull(atn.modeToDFA[0].s0.get());
		AtnOptRegistry stale = atn.getOptRegistry();
		stale.modeKeywordTables = new Object[] { new Object() };
		atn.bumpStructuralEpoch();
		assertSame(stale, atn.optRegistry);
		assertTrue(!stale.isCurrent());

		AtnOptRegistry fresh = atn.getOptRegistry();
		assertNotSame(stale, fresh);
		assertSame(fresh, atn.optRegistry);
		assertTrue(fresh.isCurrent());
		assertNull("stale keyword-backed mode DFA must be cleared on epoch replacement", atn.modeToDFA[0].s0.get());
	}

	@Test
	public void nonPositiveFixedLiteralSkipsRegistryAllocation() {
		ATN atn = buildLexerAbX();
		assertNull(atn.getFixedLiteral(0));
		assertNull(atn.getFixedLiteral(Token.EOF));
		assertNull(atn.optRegistry);
	}

	@Test
	public void invalidateWithoutRegistryIsNoOp() {
		ATN atn = ATNTestHelpers.buildParserAB();
		atn.invalidateClosureTables();
		assertNull(atn.optRegistry);
		AtnOptRegistry.drop(atn);
		assertNull(atn.optRegistry);
	}

	@Test
	public void resetKeywordModeDfasToleratesNullModeToDfa() {
		ATN atn = buildLexerAbX();
		AtnOptRegistry reg = atn.getOptRegistry();
		reg.publishKeywordTable(0, new Object());
		atn.modeToDFA = null;
		AtnOptRegistry.drop(atn);
		assertNull(atn.optRegistry);
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.publishKeywordTable(0, new Object()));
	}

	@Test
	public void fixedLiteralsBuildOnceAndBoundsCheck() {
		ATN atn = buildLexerAbX();
		assertEquals("ab", atn.getFixedLiteral(1));
		String[] built = atn.optRegistry.fixedLiterals;
		assertNotNull(built);
		assertSame("shared canonical instance", atn.getFixedLiteral(1), atn.getFixedLiteral(1));
		assertSame("table is built once", built, atn.optRegistry.fixedLiterals);
		assertNull("single-char literals are excluded", atn.getFixedLiteral(2));
		assertNull(atn.getFixedLiteral(0));
		assertNull(atn.getFixedLiteral(Token.EOF));
		assertNull(atn.getFixedLiteral(Integer.MIN_VALUE));
		assertNull(atn.getFixedLiteral(3));
		assertNull(atn.getFixedLiteral(Integer.MAX_VALUE));
	}

	@Test
	public void fixedLiteralsOnParserAtnAreAlwaysNull() {
		ATN atn = ATNTestHelpers.buildParserAB();
		assertNull(atn.getFixedLiteral(1));
		assertSame(FixedLiteralAnalyzer.EMPTY, atn.optRegistry.fixedLiterals);
		assertNull(atn.getFixedLiteral(2));
	}

	@Test
	public void fixedLiteralsRebuildAfterInvalidation() {
		ATN atn = buildLexerAbX();
		assertEquals("ab", atn.getFixedLiteral(1));
		String[] first = atn.optRegistry.fixedLiterals;
		atn.invalidateClosureTables();
		assertNull(atn.optRegistry);
		assertEquals("ab", atn.getFixedLiteral(1));
		assertNotSame(first, atn.optRegistry.fixedLiterals);
	}

	@Test
	public void keywordSlotsPublishWinnerTakesAll() {
		ATN atn = buildLexerAbX();
		AtnOptRegistry reg = atn.getOptRegistry();
		assertNull(reg.getKeywordTableSlot(0));
		assertNull(reg.getKeywordTableSlot(-1));
		assertNull(reg.getKeywordTableSlot(5));

		Object first = new Object();
		assertSame(first, reg.publishKeywordTable(0, first));
		assertSame(first, reg.mode0KeywordTable);
		assertSame(first, reg.modeKeywordTables[0]);
		assertSame(first, reg.getKeywordTableSlot(0));
		assertSame("first publication wins", first, reg.publishKeywordTable(0, new Object()));
		assertSame(first, reg.publishKeywordTable(0, null));

		// Also verify mode-0 NO_KEYWORD_TABLE publication mirrors into mode0KeywordTable
		ATN atnInelig = buildLexerAbX();
		AtnOptRegistry regInelig = atnInelig.getOptRegistry();
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, regInelig.publishKeywordTable(0, null));
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, regInelig.mode0KeywordTable);
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, regInelig.getKeywordTableSlot(0));
		atnInelig.invalidateClosureTables();
		assertNull(atnInelig.optRegistry);

		// Verify mode-0 published via publishKeywordTable clears dfas[0] exactly once on drop (epoch + 1, not + 2)
		ATN atnDrop0 = buildLexerAbX();
		AtnOptRegistry regDrop0 = atnDrop0.getOptRegistry();
		Object tbl0 = new Object();
		assertSame(tbl0, regDrop0.publishKeywordTable(0, tbl0));
		assertSame(tbl0, regDrop0.mode0KeywordTable);
		DFA dfaDrop0 = atnDrop0.modeToDFA[0];
		dfaDrop0.s0.set(new org.antlr.v4.runtime.dfa.DFAState(dfaDrop0, new ATNConfigSet()));
		int epBefore = dfaDrop0.getClearEpoch();
		atnDrop0.invalidateClosureTables();
		assertNull(dfaDrop0.s0.get());
		assertEquals("mode0KeywordTable + modeKeywordTables[0] mirror must clear dfas[0] exactly once",
			epBefore + 1, dfaDrop0.getClearEpoch());

		// Edge case: resetKeywordModeDfas when mode0KeywordTable is set but modeToDFA is empty or null slot
		ATN atnEmptyDfa = buildLexerAbX();
		AtnOptRegistry regEmptyDfa = atnEmptyDfa.getOptRegistry();
		regEmptyDfa.publishKeywordTable(0, new Object());
		DFA[] savedEmpty = atnEmptyDfa.modeToDFA;
		atnEmptyDfa.modeToDFA = new DFA[0];
		regEmptyDfa.resetKeywordModeDfas();
		atnEmptyDfa.modeToDFA = new DFA[] { null };
		regEmptyDfa.resetKeywordModeDfas();
		atnEmptyDfa.modeToDFA = savedEmpty;

		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.publishKeywordTable(3, null));
		assertSame(AtnOptRegistry.NO_KEYWORD_TABLE, reg.getKeywordTableSlot(3));
		assertEquals(4, reg.modeKeywordTables.length);
		assertNull(reg.getKeywordTableSlot(2));
		Object late = new Object();
		assertSame(late, reg.publishKeywordTable(2, late));
		assertSame(first, reg.getKeywordTableSlot(0));
		try {
			reg.publishKeywordTable(-1, first);
			fail("negative mode must be rejected");
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
	}

	@Test
	public void droppingRegistryClearsOnlyKeywordBackedModeDfas() {
		ATN atn = buildLexerAbX();
		// Second mode sharing the same rules.
		TokensStartState mode1 = new TokensStartState();
		mode1.ruleIndex = -1;
		atn.addState(mode1);
		mode1.addTransition(new EpsilonTransition(atn.ruleToStartState[1]));
		atn.defineMode("M1", mode1);
		atn.clearDFA();

		lexAll(atn, "abx", 0);
		lexAll(atn, "x", 1);
		DFA dfa0 = atn.modeToDFA[0];
		DFA dfa1 = atn.modeToDFA[1];
		assertNotNull(dfa0.s0.get());
		assertNotNull(dfa1.s0.get());
		int epoch0 = dfa0.getClearEpoch();
		int epoch1 = dfa1.getClearEpoch();

		AtnOptRegistry reg = atn.getOptRegistry();
		reg.modeKeywordTables = new Object[] { new Object(), AtnOptRegistry.NO_KEYWORD_TABLE };
		atn.invalidateClosureTables();

		assertNull(atn.optRegistry);
		assertSame("in-place clear keeps DFA identity", dfa0, atn.modeToDFA[0]);
		assertNull("keyword-backed mode DFA must be cleared", dfa0.s0.get());
		assertEquals(epoch0 + 1, dfa0.getClearEpoch());
		assertNotNull("ineligible mode DFA must be untouched", dfa1.s0.get());
		assertEquals(epoch1, dfa1.getClearEpoch());

		// Re-lexing after the reset rebuilds the mode DFA with identical tokens.
		assertEquals(lexTypes(buildLexerAbX(), "abxab"), lexTypes(atn, "abxab"));
	}

	@Test
	public void resetKeywordModeDfasToleratesShortOrNullDfaArrays() {
		ATN atn = buildLexerAbX();
		AtnOptRegistry reg = atn.getOptRegistry();
		reg.modeKeywordTables = new Object[] { null, new Object(), new Object() };
		DFA[] saved = atn.modeToDFA;
		atn.modeToDFA = new DFA[] { null };
		reg.resetKeywordModeDfas();
		atn.modeToDFA = saved;
		reg.modeKeywordTables = new Object[] { new Object(), null };
		reg.resetKeywordModeDfas();
		assertNull(atn.modeToDFA[0].s0.get());
	}

	@Test
	public void concurrentFirstAccessInstallsExactlyOneRegistry() throws Exception {
		final ATN atn = buildLexerAbX();
		final int threads = 8;
		final CountDownLatch start = new CountDownLatch(1);
		final List<AtomicReference<Object>> seen = new ArrayList<AtomicReference<Object>>();
		List<Thread> workers = new ArrayList<Thread>();
		for (int i = 0; i < threads; i++) {
			final AtomicReference<Object> slot = new AtomicReference<Object>();
			seen.add(slot);
			Thread t = new Thread(new Runnable() {
				@Override
				public void run() {
					try {
						start.await();
						slot.set(atn.getOptRegistry());
						atn.getFixedLiteral(1);
					}
					catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
			});
			workers.add(t);
			t.start();
		}
		start.countDown();
		for (Thread t : workers) {
			t.join();
		}
		Object first = seen.get(0).get();
		assertNotNull(first);
		for (AtomicReference<Object> slot : seen) {
			assertSame(first, slot.get());
		}
		assertArrayEquals(new String[] { null, "ab", null }, atn.optRegistry.fixedLiterals);
	}

	@Test
	public void expectedTokensAndOverflowDelegatesBehaveAsBefore() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		try {
			atn.getExpectedTokens(-1, null);
			fail();
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		try {
			atn.getExpectedTokens(atn.states.size(), null);
			fail();
		}
		catch (IllegalArgumentException expected) {
			// expected
		}
		assertTrue(atn.getExpectedTokens(atn.ruleToStartState[0].stateNumber, null).contains(1));
		atn.putLl1Overflow(0, 1, 0);
		assertEquals(ATN.INVALID_ALT_NUMBER, atn.getLl1Overflow(0, 1));
		atn.putLl1Overflow(0, 1, 2);
		atn.putLl1Overflow(0, 2, 1);
		assertEquals(2, atn.getLl1Overflow(0, 1));
		assertEquals(1, atn.getLl1Overflow(0, 2));
	}

	@Test
	public void aotStateSnapshotSurvivesConcurrentDropWithoutNpe() {
		ATN atn = ATNTestHelpers.buildParserAorB();
		AtnOptRegistry reg = atn.getOptRegistry();
		reg.registerAotParserSource("stub-source");
		Object snapshot = reg.aotState;
		assertNotNull(snapshot);

		// Simulate concurrent drop / resetKeywordModeDfas nulling reg.aotState after caller snapshotted it.
		AtnOptRegistry.drop(atn);
		assertNull(reg.aotState);

		assertNull(AtnAotRegistrySupport.getOrDecodeAotParserTable(reg, snapshot, 0));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(reg, snapshot, 0));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotParserTable(reg, null, 0));
		assertNull(AtnAotRegistrySupport.getOrDecodeAotPrecedenceEntry(reg, null, 0));
	}

	private static void lexAll(ATN atn, String input, int mode) {
		LexerInterpreter lexer = ATNTestHelpers.createLexer(atn, input);
		lexer.mode(mode);
		while (lexer.nextToken().getType() != Token.EOF) {
			// drain
		}
	}

	private static List<Integer> lexTypes(ATN atn, String input) {
		LexerInterpreter lexer = ATNTestHelpers.createLexer(atn, input);
		List<Integer> types = new ArrayList<Integer>();
		for (Token t = lexer.nextToken(); t.getType() != Token.EOF; t = lexer.nextToken()) {
			types.add(t.getType());
		}
		return types;
	}
}
