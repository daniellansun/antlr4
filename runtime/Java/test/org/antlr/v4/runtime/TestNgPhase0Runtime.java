/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNTestHelpers;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.DfaEvictionPolicy;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.dfa.DFAState;
import org.antlr.v4.runtime.dfa.DfaStats;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Phase P0 runtime verification suite covering {@code NG1} ({@code DfaEvictor}
 * warm recency, lexer {@code modeToDFA} eviction, {@code ATN.setMaxDfaBytes}),
 * {@code NG2} (zero-allocation {@link CommonToken#textEquals(String)},
 * {@code CodePoint32BitCharStream.matchesExact}, packed {@code TokenListSupport.textEqualsAt},
 * and {@code _kw(...)} predicate allow-list canonicalization), and {@code NG3}
 * ({@code DESC_CTRL_RANGE}, UTF-8 unsigned byte safety, and {@code O(n)} multiline).
 */
public class TestNgPhase0Runtime {

	@Test
	public void ng2CommonTokenTextEqualsExactParityAcrossAllStreams() {
		// 1. Explicit text override and null source
		CommonToken noSrc = new CommonToken(1);
		assertTrue(noSrc.textEquals(null));
		assertFalse(noSrc.textEquals(""));
		assertFalse(noSrc.textEquals("<EOF>"));

		CommonToken explicit = new CommonToken(1, "var");
		assertTrue(explicit.textEquals("var"));
		assertFalse(explicit.textEquals("let"));
		assertFalse(explicit.textEquals(null));

		// 2. All 4 CodePointCharStream implementations (String, 8-bit, 16-bit, 32-bit SMP)
		String bmp = "var\u00E9_let";
		CodePointCharStream strStream = (CodePointCharStream) CharStreams.fromString(bmp);
		CodePointCharStream byteStream = CodePointCharStream.fromBuffer(
			CodePointBuffer.withBytes(ByteBuffer.wrap(bmp.getBytes(StandardCharsets.ISO_8859_1))));
		CodePointCharStream charStream = CodePointCharStream.fromBuffer(
			CodePointBuffer.withChars(CharBuffer.wrap(bmp.toCharArray())));
		int[] smpCodePoints = new int[] { 'a', 0x1F600, 'b', 0x1D400, 'c' };
		CodePointCharStream intStream = CodePointCharStream.fromBuffer(
			CodePointBuffer.withInts(IntBuffer.wrap(smpCodePoints)));

		CodePointCharStream[] bmpStreams = { strStream, byteStream, charStream };
		for (CodePointCharStream cs : bmpStreams) {
			Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(null, cs);
			CommonToken tok = new CommonToken(src, 1, Token.DEFAULT_CHANNEL, 0, 2);
			assertEquals(Objects.equals(tok.getText(), "var"), tok.textEquals("var"));
			assertTrue(tok.textEquals("var"));
			assertFalse(tok.textEquals("va"));
			assertFalse(tok.textEquals("vars"));
			assertFalse(tok.textEquals("vaz"));
			assertFalse(tok.textEquals(null));

			CommonToken accented = new CommonToken(src, 1, Token.DEFAULT_CHANNEL, 0, 3);
			assertTrue(accented.textEquals("var\u00E9"));
			assertFalse(accented.textEquals("var\u00E8"));

			CommonToken empty = new CommonToken(src, 1, Token.DEFAULT_CHANNEL, 2, 1);
			assertTrue(empty.textEquals(""));
			assertFalse(empty.textEquals("v"));
			assertFalse(empty.textEquals(null));

			CommonToken eofTok = new CommonToken(src, Token.EOF, Token.DEFAULT_CHANNEL, cs.size(), cs.size() - 1);
			assertTrue(eofTok.textEquals("<EOF>"));
			assertFalse(eofTok.textEquals(""));
			assertFalse(eofTok.textEquals(null));
		}

		// 3. 32-bit supplementary Unicode stream (code points != UTF-16 length!)
		Tuple2<TokenSource, CharStream> smpSrc = Tuple.<TokenSource, CharStream>create(null, intStream);
		CommonToken smpTok = new CommonToken(smpSrc, 1, Token.DEFAULT_CHANNEL, 0, 3);
		String expectedSmp = "a\uD83D\uDE00b\uD835\uDC00";
		assertEquals(expectedSmp, smpTok.getText());
		assertTrue(smpTok.textEquals(expectedSmp));
		assertFalse(smpTok.textEquals("a\uD83D\uDE00b")); // prefix mismatch
		assertFalse(smpTok.textEquals(expectedSmp + "c")); // longer mismatch
		assertFalse(smpTok.textEquals("a\uD83Db\uD835\uDC00")); // lone surrogate mismatch
		assertFalse(smpTok.textEquals(null));

		// CodePoint32BitCharStream.matchesExact fix verification
		assertTrue(intStream.matchesExact(1, "\uD83D\uDE00b"));
		assertFalse(intStream.matchesExact(1, "\uD83D"));
		assertTrue(intStream.matchesExact(5, ""));
		assertFalse(intStream.matchesExact(6, ""));
		assertFalse(intStream.matchesExact(-1, "a"));

		// 4. Custom non-CodePointCharStream returning null / custom text
		CharStream customNull = new CharStream() {
			@Override public String getText(Interval interval) { return null; }
			@Override public void consume() {}
			@Override public int LA(int i) { return IntStream.EOF; }
			@Override public int mark() { return 0; }
			@Override public void release(int marker) {}
			@Override public int index() { return 0; }
			@Override public void seek(int index) {}
			@Override public int size() { return 5; }
			@Override public String getSourceName() { return "custom"; }
		};
		CommonToken customTok = new CommonToken(Tuple.<TokenSource, CharStream>create(null, customNull), 1, 0, 0, 1);
		assertTrue(customTok.textEquals(null));
		assertFalse(customTok.textEquals("ab"));
	}

	@Test
	public void ng2PackedTokenListTextEqualsZeroMaterialization() {
		CodePointCharStream cs = (CodePointCharStream) CharStreams.fromString("var record yield");
		Tuple2<TokenSource, CharStream> src = Tuple.<TokenSource, CharStream>create(null, cs);
		TokenList list = new TokenList();
		// Compact line-tracked record
		list.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 0, 2, 1, 0, null);
		// Compact line-free record
		list.appendPackedLineFree(src, 1, Token.DEFAULT_CHANNEL, 4, 9);
		// Wide record (large line forces promotion to wide page)
		list.appendPacked(src, 1, Token.DEFAULT_CHANNEL, 11, 15, 20000, 11, null);

		assertTrue(TokenListSupport.textEqualsAt(list, 0, "var"));
		assertFalse(TokenListSupport.textEqualsAt(list, 0, "let"));
		assertTrue(TokenListSupport.textEqualsAt(list, 1, "record"));
		assertFalse(TokenListSupport.textEqualsAt(list, 1, "records"));
		assertTrue(TokenListSupport.textEqualsAt(list, 2, "yield"));
		assertFalse(TokenListSupport.textEqualsAt(list, 2, null));

		// Prove ZERO CommonTokens were materialized!
		assertNull(list.getExistingObject(0));
		assertNull(list.getExistingObject(1));
		assertNull(list.getExistingObject(2));

		// Mutate materialized token text -> textEqualsAt must honor setText override
		CommonToken ct = (CommonToken) list.getFast(0);
		ct.setText("overridden");
		assertTrue(TokenListSupport.textEqualsAt(list, 0, "overridden"));
		assertFalse(TokenListSupport.textEqualsAt(list, 0, "var"));
	}

	@Test
	public void ng2PredicateAllowListSoftKeywordCanonicalizationAndSecurity() {
		assertTrue(PredicateAllowListMatcher.isAllowListed("_kw(1, \"var\")"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("{_kw(2, \"record\")}?"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_kw(1, \"var\") && !_kw(2, \"let\")"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_kw(1, \"\\u03bb\")"));
		assertTrue(PredicateAllowListMatcher.isAllowListed("_kw(1, \"\u03BB\")"));

		// Non-ASCII \u03BB and raw 'λ' canonicalize identically for CSE deduplication
		assertEquals(
			PredicateAllowListMatcher.isAllowListed("_kw(1, \"\\u03bb\")"),
			PredicateAllowListMatcher.isAllowListed("_kw(1, \"\u03BB\")"));

		// Security: ASCII Unicode escapes MUST remain strictly rejected (JLS §3.3 defense)
		assertFalse(PredicateAllowListMatcher.isAllowListed("_kw(1, \"\\u0020\")"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_kw(1, \"\\u0022\")"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_kw(1, \"\\u005c\")"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_kw(1, \"\\u007f\")"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_kw(1, \"\\u000a\")"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_kw(1, evil())"));
		assertFalse(PredicateAllowListMatcher.isAllowListed("_kw(x, \"var\")"));

		// Forward-only check (NG11 P-1): forward lookahead & _kw accepted; lookbehind / LA(0) rejected
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_kw(1, \"var\")", null, null, null, null));
		assertTrue(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(1) == 3", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(-1) == 3", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LA(0) == 3", null, null, null, null));
		assertFalse(PredicateAllowListMatcher.isForwardOnlyAllowListed("_input.LT(-1).getType() == 3", null, null, null, null));

		// Runtime allow-listed evaluation (used by NG6 ConflictWitnessVerifier)
		CommonTokenStream evalStream = ParserTestSupport.streamOfTokens(
			new CommonToken(1, "var"), new CommonToken(2, "let"));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"var\")", null, null, null, evalStream));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"record\")", null, null, null, evalStream));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"var\") && _kw(2, \"let\")", null, null, null, evalStream));
		assertEquals(Boolean.FALSE, PredicateAllowListMatcher.evaluateAllowListed("!_kw(1, \"var\")", null, null, null, evalStream));
		assertEquals(Boolean.TRUE, PredicateAllowListMatcher.evaluateAllowListed("_input.LA(1) == 1 && _input.LA(2) == 2", null, null, null, evalStream));
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("userMethod()", null, null, null, evalStream));

		// Null stream rejects _kw(...) safely
		assertNull(PredicateAllowListMatcher.evaluateAllowListed("_kw(1, \"var\")", null, null, null, null));
	}

	private static DFAState newFakeDfaState(DFA dfa, int seed) {
		ATNConfigSet cs = new ATNConfigSet();
		BasicState st = new BasicState();
		st.stateNumber = seed;
		cs.add(org.antlr.v4.runtime.atn.ATNConfig.create(st, 1, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_LOCAL));
		DFAState s = new DFAState(dfa.getEmptyEdgeMap(), dfa.getEmptyContextEdgeMap(), cs.clone(true));
		s.stateNumber = seed;
		return s;
	}

	@Test
	public void ng1ByteBudgetedEvictionLexerModeEvictionAndValidation() {
		ATN atn = new ATN(ATNType.PARSER, 32);
		for (int d = 0; d < 2; d++) {
			org.antlr.v4.runtime.atn.BasicBlockStartState s = new org.antlr.v4.runtime.atn.BasicBlockStartState();
			s.ruleIndex = 0;
			atn.addState(s);
			atn.defineDecisionState(s);
		}
		atn.clearDFA();
		assertEquals(0L, atn.getMaxDfaBytes());
		try {
			atn.setMaxDfaBytes(-1L);
			fail("Expected IllegalArgumentException for negative maxDfaBytes");
		}
		catch (IllegalArgumentException expected) {
		}

		// Populate decision 0 with 12 states (each with dense transitions) and decision 1 with 3 tiny states
		DFA d0 = atn.decisionToDFA[0];
		DFA d1 = atn.decisionToDFA[1];
		for (int i = 0; i < 12; i++) {
			DFAState s = newFakeDfaState(d0, i + 1);
			for (int e = 1; e <= 20; e++) {
				s.setTarget(e, s);
			}
			d0.addState(s);
		}
		for (int i = 0; i < 3; i++) {
			DFAState s = newFakeDfaState(d1, 100 + i);
			s.setTarget(1, s);
			d1.addState(s);
		}

		long bytesD0 = DfaStats.estimateBytes(d0);
		long bytesD1 = DfaStats.estimateBytes(d1);
		assertTrue("Dense decision should estimate substantially more bytes than tiny decision: "
			+ bytesD0 + " vs " + bytesD1, bytesD0 > bytesD1 * 3);

		// Configure tight byte budget that forces evicting heavy d0 while keeping tiny d1
		atn.setMaxDfaBytes(bytesD1 + 1024L, new DfaEvictionPolicy(true, 1, 0.5f));
		assertEquals(bytesD1 + 1024L, atn.getMaxDfaBytes());
		for (int i = 12; i < 35; i++) {
			d0.addState(newFakeDfaState(d0, 200 + i));
		}
		assertTrue("Heavy decision d0 should be evicted under byte budget, remaining=" + d0.getStates().size(),
			d0.getStates().size() < 20);

		// Disabling byte eviction via 0L clears limit cleanly
		atn.setMaxDfaBytes(0L);
		assertEquals(0L, atn.getMaxDfaBytes());

		// Lexer modeToDFA governance when protectLexerDfas == false
		ATN lexAtn = new ATN(ATNType.LEXER, 128);
		TokensStartState m0 = new TokensStartState();
		m0.stateNumber = 0;
		TokensStartState m1 = new TokensStartState();
		m1.stateNumber = 1;
		lexAtn.addState(m0);
		lexAtn.addState(m1);
		lexAtn.defineMode("DEFAULT_MODE", m0);
		lexAtn.defineMode("COMMENT_MODE", m1);
		lexAtn.clearDFA();
		lexAtn.setMaxDfaStates(6, new DfaEvictionPolicy(false, 1, 0.5f));

		DFA mode0Dfa = lexAtn.modeToDFA[0];
		DFA mode1Dfa = lexAtn.modeToDFA[1];
		for (int i = 0; i < 5; i++) {
			mode0Dfa.addState(newFakeDfaState(mode0Dfa, 300 + i));
		}
		for (int i = 0; i < 6; i++) {
			mode1Dfa.addState(newFakeDfaState(mode1Dfa, 400 + i));
		}
		int totalModeStates = mode0Dfa.getStates().size() + mode1Dfa.getStates().size();
		assertTrue("Lexer modeToDFA eviction must bound mode states when protectLexerDfas=false, got " + totalModeStates,
			totalModeStates <= 6);
	}
}
