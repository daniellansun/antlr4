/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.RangeTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.runtime.tree.flat.FlatCstBuilder;
import org.antlr.v4.runtime.tree.flat.FlatCstCursor;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Package-level verification that {@link FlatCstBuilder} paired with a standard
 * ATN-driven {@link Lexer} + {@link CommonTokenStream} consumes multi-page
 * (> 256 token) inputs directly through packed {@link TokenList} storage with
 * strictly zero eager {@link CommonToken} object materialization during parsing.
 */
public class TestFlatCstPackedZeroAlloc {
	private static final int T_ID = 1;
	private static final int T_PLUS = 2;
	private static final int T_WS = 3;

	/** Standard ATN-driven Lexer (does NOT override nextToken) eligible for packed TokenList. */
	private static final class PackedTestLexer extends Lexer {
		private static final ATN LEX_ATN = buildAtn();

		private static ATN buildAtn() {
			ATN atn = new ATN(ATNType.LEXER, T_WS);
			atn.lexerActions = new LexerAction[] { new LexerChannelAction(Lexer.HIDDEN) };
			TokensStartState start = new TokensStartState();
			atn.addState(start);
			atn.defineDecisionState(start);
			atn.modeToStartState.add(start);

			RuleStartState rId = new RuleStartState(); rId.ruleIndex = 0;
			RuleStopState sId = new RuleStopState(); sId.ruleIndex = 0; rId.stopState = sId;
			RuleStartState rPlus = new RuleStartState(); rPlus.ruleIndex = 1;
			RuleStopState sPlus = new RuleStopState(); sPlus.ruleIndex = 1; rPlus.stopState = sPlus;
			RuleStartState rWs = new RuleStartState(); rWs.ruleIndex = 2;
			RuleStopState sWs = new RuleStopState(); sWs.ruleIndex = 2; rWs.stopState = sWs;
			BasicState wsAct = new BasicState(); wsAct.ruleIndex = 2;
			atn.addState(rId); atn.addState(sId);
			atn.addState(rPlus); atn.addState(sPlus);
			atn.addState(rWs); atn.addState(wsAct); atn.addState(sWs);

			start.addTransition(new EpsilonTransition(rId));
			start.addTransition(new EpsilonTransition(rPlus));
			start.addTransition(new EpsilonTransition(rWs));
			rId.addTransition(new RangeTransition(sId, 'a', 'z'));
			rPlus.addTransition(new AtomTransition(sPlus, '+'));
			rWs.addTransition(new AtomTransition(wsAct, ' '));
			wsAct.addTransition(new org.antlr.v4.runtime.atn.ActionTransition(sWs, 2, 0, false));

			atn.ruleToStartState = new RuleStartState[] { rId, rPlus, rWs };
			atn.ruleToStopState = new RuleStopState[] { sId, sPlus, sWs };
			atn.ruleToTokenType = new int[] { T_ID, T_PLUS, T_WS };
			atn.clearDFA();
			return atn;
		}

		PackedTestLexer(CharStream input) {
			super(input);
			_interp = new LexerATNSimulator(this, LEX_ATN);
		}

		@Override public String[] getRuleNames() { return new String[] { "ID", "PLUS", "WS" }; }
		@Override public String getGrammarFileName() { return "Packed.g4"; }
		@Override public ATN getATN() { return LEX_ATN; }
	}

	private static final class DummyParser extends Parser {
		private static final ATN PARSER_ATN;
		static {
			ATN atn = new ATN(ATNType.PARSER, T_WS);
			RuleStartState rs = new RuleStartState(); rs.ruleIndex = 0;
			RuleStopState stop = new RuleStopState(); stop.ruleIndex = 0; rs.stopState = stop;
			atn.addState(rs); atn.addState(stop);
			rs.addTransition(new EpsilonTransition(stop));
			atn.ruleToStartState = new RuleStartState[] { rs };
			atn.ruleToStopState = new RuleStopState[] { stop };
			atn.clearDFA();
			PARSER_ATN = atn;
		}

		DummyParser(TokenStream input) {
			super(input);
			_interp = new ParserATNSimulator(this, PARSER_ATN);
		}

		@Override public String[] getRuleNames() { return new String[] { "seq" }; }
		@Override public String getGrammarFileName() { return "Packed.g4"; }
		@Override public ATN getATN() { return PARSER_ATN; }
		@Override @Deprecated public String[] getTokenNames() { return null; }
	}

	@Test
	public void zeroCommonTokenMaterializationAcrossMultiPagePackedParse() {
		// > 600 tokens including hidden spaces (crosses multiple 256-token packed pages!)
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < 200; i++) {
			if (i > 0) sb.append(" + ");
			sb.append((char) ('a' + (i % 26)));
		}
		PackedTestLexer lex = new PackedTestLexer(CharStreams.fromString(sb.toString()));
		assertTrue("lexer must be direct-packed eligible", lex.isDirectPackedTokenEligible());
		CommonTokenStream cts = new CommonTokenStream(lex);
		DummyParser parser = new DummyParser(cts);

		FlatCst cst;
		FlatCstBuilder fc = FlatCstBuilder.begin(parser);
		try {
			fc.enterRule(0, 1, 0, -1);
			fc.match(0, T_ID);
			while (fc.la1() == T_PLUS) {
				fc.consume(0);
				fc.match(0, T_ID);
			}
			fc.matchEOF(0);
			fc.exitRule();
			cst = fc.finish();
		}
		finally {
			fc.end();
		}

		// Verify packed mode stayed active and ZERO CommonTokens were materialized during the entire parse!
		assertTrue("TokenList must stay in packedMode", cts.fastTokens.packedMode);
		assertTrue("must have > 700 total tokens across multiple 256-slot pages", cts.fastTokens.size > 700);
		int materializedCount = 0;
		for (int i = 0; i < cts.fastTokens.size; i++) {
			if (cts.fastTokens.getExistingObject(i) != null) {
				materializedCount++;
			}
		}
		assertEquals("ZERO CommonTokens should be materialized during a clean FlatCst parse!", 0, materializedCount);

		// Reading every leaf's tokenType via FlatCstCursor must ALSO materialize ZERO CommonTokens!
		FlatCstCursor cur = cst.newCursor();
		assertTrue(cur.moveToFirstChild());
		int leaves = 0;
		do {
			int tt = cur.getTokenType();
			assertTrue(tt == T_ID || tt == T_PLUS || tt == Token.EOF);
			leaves++;
		} while (cur.moveToNextSibling());
		assertEquals(400, leaves); // 200 ID + 199 PLUS + 1 EOF
		for (int i = 0; i < cts.fastTokens.size; i++) {
			assertNull("getTokenType() must not materialize CommonTokens", cts.fastTokens.getExistingObject(i));
		}

		// Lazy materialization on demand works cleanly and produces exact tree
		ParserRuleContext mat = cst.materializeParseTree();
		assertNotNull(mat);
		assertEquals(400, mat.getChildCount());
		assertEquals("a", mat.getStart().getText());
		assertEquals(Token.EOF, mat.getStop().getType());

		// Also cover >256 consecutive hidden whitespace tokens crossing an entire packed refill batch
		// plus cachedLT1 clearing in consumePacked!
		StringBuilder bigWs = new StringBuilder("a");
		for (int i = 0; i < 300; i++) {
			bigWs.append(' ');
		}
		bigWs.append("b");
		CommonTokenStream wsCts = new CommonTokenStream(new PackedTestLexer(CharStreams.fromString(bigWs.toString())));
		wsCts.LT(1); // prime cachedLT1 to test clearing path
		DummyParser wsParser = new DummyParser(wsCts);
		FlatCstBuilder wsFc = FlatCstBuilder.begin(wsParser);
		try {
			wsFc.enterRule(0, 1, 0, -1);
			wsFc.match(0, T_ID);
			wsFc.match(0, T_ID);
			wsFc.matchEOF(0);
			wsFc.exitRule();
			FlatCst wsCst = wsFc.finish();
			assertEquals("ab<EOF>", wsCst.getText(0));
		}
		finally {
			wsFc.end();
		}
	}

	@Test
	public void packedCompactLookaheadConsumeAndBoundaryCoverage() throws Exception {
		// 1. Consecutive on-channel packed tokens (no spaces) exercise compact tryMatchPacked,
		//    tryConsumePacked, nextOnChannelIndexAndTypeCold compact fast path, and page boundary!
		StringBuilder tight = new StringBuilder();
		for (int i = 0; i < 160; i++) {
			if (i > 0) tight.append('+');
			tight.append((char) ('a' + (i % 26)));
		}
		CommonTokenStream cts = new CommonTokenStream(new PackedTestLexer(CharStreams.fromString(tight.toString())));
		DummyParser p = new DummyParser(cts);
		p.removeErrorListeners();

		// Calling la1() while cts.p == -1 covers fastLa1 -> la1Slow setup path
		FlatCstBuilder fc = FlatCstBuilder.begin(p);
		try {
			assertEquals(T_ID, fc.la1());
			// Pure-packed compact nextOnChannelIndexAndType (0 -> 1 '+', and EOF at end)
			long packedNext = cts.nextOnChannelIndexAndType(0);
			assertEquals(1, (int) (packedNext >>> 32));
			assertEquals(T_PLUS, (int) packedNext);

			fc.enterRule(0, 1, 0, -1);
			// Compact mismatch check on tryMatchPacked (returns -1 -> slow recovery)
			assertEquals(-1, FlatCstParserSupport.tryMatchPacked(p, cts, T_PLUS));
			fc.consume(0); // tryConsumePacked compact fast hit!
			for (int i = 1; i < 160; i++) {
				fc.match(0, T_PLUS);
				if ((i & 1) == 0) {
					fc.consume(0);
				}
				else {
					fc.match(0, T_ID);
				}
			}
			fc.matchEOF(0);
			fc.exitRule();
			assertEquals(321, fc.finish().getNodeCount());
		}
		finally {
			fc.end();
		}

		// 2. Trailing >256 hidden spaces before EOF covers advancePackedSlow multi-batch loop & fetchedEOF
		StringBuilder trailWs = new StringBuilder("a");
		for (int i = 0; i < 300; i++) {
			trailWs.append(' ');
		}
		CommonTokenStream trailCts = new CommonTokenStream(new PackedTestLexer(CharStreams.fromString(trailWs.toString())));
		DummyParser trailP = new DummyParser(trailCts);
		FlatCstBuilder tfc = FlatCstBuilder.begin(trailP);
		try {
			tfc.enterRule(0, 1, 0, -1);
			tfc.match(0, T_ID);
			assertEquals(Token.EOF, tfc.la1());
			// Consuming at already-fetched EOF exercises fetchedEOF branch
			assertTrue(FlatCstParserSupport.consumePacked(trailCts) >= 0);
			tfc.exitRule();
			tfc.finish();
		}
		finally {
			tfc.end();
		}

		// 3. Direct FlatCstParserSupport guard branches (p == -1, errorRecoveryMode, cachedLT1/LTMinus1)
		CommonTokenStream uninit = new CommonTokenStream(new PackedTestLexer(CharStreams.fromString("a+b")));
		DummyParser up = new DummyParser(uninit);
		assertEquals(-1, FlatCstParserSupport.tryMatchPacked(up, uninit, T_ID));
		assertEquals(-1, FlatCstParserSupport.tryConsumePacked(up, uninit));
		assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(up, uninit, T_ID, T_PLUS));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(up, uninit, 0, 1L << T_ID));
		assertEquals(0, FlatCstParserSupport.consumePacked(uninit)); // sets up p == -1 and consumes 0 -> 1
		uninit.LT(1);
		uninit.LT(-1);
		assertEquals(1, FlatCstParserSupport.consumePacked(uninit)); // buffered next < sz clearing cachedLT1 & cachedLTMinus1

		((DefaultErrorStrategy) up.getErrorHandler()).beginErrorCondition(up);
		assertEquals(-1, FlatCstParserSupport.tryConsumePacked(up, uninit));
		assertEquals(-1, FlatCstParserSupport.tryMatchSet2Packed(up, uninit, T_ID, T_PLUS));
		assertEquals(-1, FlatCstParserSupport.tryMatchSetMaskPacked(up, uninit, 0, 1L << T_ID));
		assertEquals(2, FlatCstParserSupport.fastSyncProbe(up, 0, T_ID));
	}
}
