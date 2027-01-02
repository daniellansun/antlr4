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
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredicateTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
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
 * High-signal behavioral coverage tests for {@link ResilientErrorStrategy},
 * {@link ErrorMessageContext}, and {@link DelimiterRecoveryTable}.
 */
public class TestCovRuntimeCoreResilientAndDelimiters {

	private static final int T_ID = 1;
	private static final int T_COMMA = 2;
	private static final int T_SEMI = 3;
	private static final int T_LP = 4;
	private static final int T_RP = 5;
	private static final int T_BAD = 6;

	private static final Vocabulary VOCAB = new VocabularyImpl(
		new String[] { null, "ID", "','", "';'", "'('", "')'", "'?'" },
		new String[] { null, "ID", "COMMA", "SEMI", "LP", "RP", "BAD" });

	/**
	 * Builds a parser ATN for: r0: ID (COMMA ID)* SEMI EOF
	 * Returns state numbers: [starEntry, starLoopback, semiState].
	 */
	private static ATN buildCommaListAtn(int[] outStates) {
		ATN atn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState r0 = new RuleStartState();
		RuleStopState stop = new RuleStopState();
		r0.stopState = stop;
		BasicState sFirstId = new BasicState();
		StarLoopEntryState loopEntry = new StarLoopEntryState();
		StarBlockStartState blkStart = new StarBlockStartState();
		BasicState sAfterComma = new BasicState();
		BlockEndState blkEnd = new BlockEndState();
		StarLoopbackState loopback = new StarLoopbackState();
		BasicState sSemi = new BasicState();
		BasicState sEof = new BasicState();
		BasicState sPred = new BasicState();

		loopEntry.loopBackState = loopback;
		loopEntry.decision = 0;
		blkStart.endState = blkEnd;
		blkEnd.startState = blkStart;

		for (ATNState st : new ATNState[] { r0, sFirstId, loopEntry, blkStart, sAfterComma, blkEnd, loopback, sSemi, sEof, stop, sPred }) {
			st.stateNumber = atn.states.size();
			st.ruleIndex = 0;
			atn.addState(st);
		}
		atn.decisionToState.add(loopEntry);
		atn.ruleToStartState = new RuleStartState[] { r0 };
		atn.ruleToStopState = new RuleStopState[] { stop };

		r0.addTransition(new EpsilonTransition(sFirstId));
		sFirstId.addTransition(new AtomTransition(loopEntry, T_ID));
		loopEntry.addTransition(new EpsilonTransition(blkStart));
		loopEntry.addTransition(new EpsilonTransition(sSemi));
		blkStart.addTransition(new AtomTransition(sAfterComma, T_COMMA));
		sAfterComma.addTransition(new AtomTransition(blkEnd, T_ID));
		blkEnd.addTransition(new EpsilonTransition(loopback));
		loopback.addTransition(new EpsilonTransition(loopEntry));
		sSemi.addTransition(new AtomTransition(sEof, T_SEMI));
		sEof.addTransition(new AtomTransition(stop, Token.EOF));
		sPred.addTransition(new PredicateTransition(sSemi, 0, 0, false));

		outStates[0] = loopEntry.stateNumber;
		outStates[1] = loopback.stateNumber;
		outStates[2] = sSemi.stateNumber;
		outStates[3] = sPred.stateNumber;
		return atn;
	}

	@SuppressWarnings("deprecation")
	private static Parser makeParser(final ATN atn, final Vocabulary vocab, final String[] ruleNames,
									 List<Token> tokens, final List<String> errors)
	{
		CommonTokenStream cts = new CommonTokenStream(new ListTokenSource(tokens));
		return new Parser(cts) {
			{
				setInterpreter(new ParserATNSimulator(this, atn));
				removeErrorListeners();
				if (errors != null) {
					addErrorListener(new BaseErrorListener() {
						@Override
						public <T extends Token> void syntaxError(Recognizer<T, ?> r, T sym, int line, int col, String msg, RecognitionException e) {
							errors.add(msg);
						}
					});
				}
				_ctx = new ParserRuleContext() {
					@Override public int getRuleIndex() { return 0; }
				};
			}
			@Override public String[] getTokenNames() { return new String[0]; }
			@Override public String[] getRuleNames() { return ruleNames; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String getGrammarFileName() { return "Res.g4"; }
			@Override public ATN getATN() { return atn; }
		};
	}

	private static List<Token> toks(int... types) {
		List<Token> out = new ArrayList<Token>(types.length + 1);
		for (int i = 0; i < types.length; i++) {
			int t = types[i];
			String lit = VOCAB.getLiteralName(t);
			CommonToken ct = new CommonToken(t, lit != null ? lit.replace("'", "") : ("id" + i));
			ct.setLine(1);
			ct.setCharPositionInLine(i * 2);
			out.add(ct);
		}
		out.add(new CommonToken(Token.EOF, "<EOF>"));
		return out;
	}

	@Test
	public void testErrorMessageContextAccessorsFormattingAndSanitization() {
		int[] states = new int[4];
		ATN atn = buildCommaListAtn(states);
		Parser p = makeParser(atn, VOCAB, new String[] { "listRule", "callerRule" }, toks(T_ID), null);

		CommonToken prev = new CommonToken(T_ID, "prevTok");
		prev.setLine(2);
		prev.setCharPositionInLine(4);
		CommonToken off = new CommonToken(T_BAD, "bad\n\r\t\u001B\u007F\u0085\u061C\u200E\u202E\u2066\uD83D\uDE00\uD800\uDC00x\uD800\uDC01");
		off.setLine(3);
		off.setCharPositionInLine(7);

		ErrorMessageContext ctx = new ErrorMessageContext(
			p, 0, 2, 1, states[0], ErrorMessageContext.SiteKind.NO_VIABLE_ALT,
			T_COMMA, T_BAD, IntervalSet.of(T_COMMA, T_SEMI), prev, off);
		assertEquals(p, ctx.getRecognizer());
		assertEquals(0, ctx.getRuleIndex());
		assertEquals(2, ctx.getAltNumber());
		assertEquals(1, ctx.getCallerRuleIndex());
		assertEquals(states[0], ctx.getStateNumber());
		assertEquals(ErrorMessageContext.SiteKind.NO_VIABLE_ALT, ctx.getSiteKind());
		assertEquals(T_COMMA, ctx.getExpectedTokenType());
		assertEquals(T_BAD, ctx.getOffendingTokenType());
		assertEquals(IntervalSet.of(T_COMMA, T_SEMI), ctx.getExpectedTokens());
		assertEquals(prev, ctx.getPrevToken());
		assertEquals(off, ctx.getOffendingToken());
		assertEquals(3, ctx.getLine());
		assertEquals(7, ctx.getCharPositionInLine());
		assertEquals("listRule", ctx.formatRule());
		assertEquals("callerRule", ctx.formatCaller());
		assertEquals("'prevTok'", ctx.formatPrev());
		assertEquals("'?'", ctx.formatFoundType());
		assertTrue(ctx.formatExpected().contains("','"));
		assertFalse(ctx.formatExpectedCondensed().isEmpty());

		String found = ctx.formatFound();
		assertTrue(found.contains("\\n"));
		assertTrue(found.contains("\\r"));
		assertTrue(found.contains("\\t"));
		assertTrue(found.contains("\\u001b"));
		assertTrue(found.contains("\\u007f"));
		assertTrue(found.contains("\\u0085"));
		assertTrue(found.contains("\\u061c"));
		assertTrue(found.contains("\\u200e"));
		assertTrue(found.contains("\\u202e"));
		assertTrue(found.contains("\\u2066"));

		// Null tokens, lone surrogates, truncation before surrogate pair, empty expected set, null vocab
		assertEquals("", ErrorMessageContext.sanitize(null, 16));
		assertEquals("", ErrorMessageContext.sanitize("", 16));
		assertEquals("\\ud83d\\udc00", ErrorMessageContext.sanitize("\uD83D", 16) + ErrorMessageContext.sanitize("\uDC00", 16));
		// Truncation at cap where next char is a supplementary surrogate pair (must not split pair!)
		assertEquals("abc...", ErrorMessageContext.sanitize("abc\uD83D\uDE00z", 4));
		assertEquals("abcd...", ErrorMessageContext.sanitize("abcdefgh", 4));

		CommonToken nullTextEof = new CommonToken(Token.EOF, null);
		CommonToken nullTextUser = new CommonToken(T_ID, null);
		Parser nullVocabParser = makeParser(atn, null, null, toks(T_ID), null);
		ErrorMessageContext emptyCtx = new ErrorMessageContext(
			nullVocabParser, -1, 0, 99, 0, ErrorMessageContext.SiteKind.PREDICATE,
			T_SEMI, Token.EOF, null, nullTextUser, nullTextEof);
		assertEquals("'<EOF>'", emptyCtx.formatFound());
		assertEquals("'<1>'", emptyCtx.formatPrev());
		assertEquals("-1", emptyCtx.formatFoundType());
		assertEquals("3", emptyCtx.formatExpected());
		assertEquals("3", emptyCtx.formatExpectedCondensed());
		assertEquals("", emptyCtx.formatRule());
		assertEquals("", emptyCtx.formatCaller());

		ErrorMessageContext noTokCtx = new ErrorMessageContext(
			p, 0, 0, -1, 0, ErrorMessageContext.SiteKind.MATCH,
			Token.INVALID_TYPE, Token.INVALID_TYPE, new IntervalSet(), null, null);
		assertEquals(0, noTokCtx.getLine());
		assertEquals(-1, noTokCtx.getCharPositionInLine());
		assertEquals("<no token>", noTokCtx.formatFound());
		assertEquals("", noTokCtx.formatExpected());
	}

	@Test
	public void testDelimiterRecoveryTableBuilderGrowthValidationAndLookups() {
		DelimiterRecoveryTable.Builder b = DelimiterRecoveryTable.builder();
		// Add > 8 pairs, anchors, panicStopAnchors, editCosts to exercise dynamic array doubling
		for (int i = 0; i < 10; i++) {
			int open = 10 + i * 2;
			int close = 11 + i * 2;
			b.pair(open, close);
			b.anchor(40 + i);
			b.panicStopAnchor(60 + i);
			b.editCost(open, 2 + i, 3 + i);
		}
		b.defaultInsertCost(4).defaultDeleteCost(5);
		DelimiterRecoveryTable dt = b.build();

		assertTrue(dt.isOpener(10));
		assertTrue(dt.isCloser(11));
		assertEquals(11, dt.matchingCloser(10));
		assertEquals(10, dt.matchingOpener(11));
		assertEquals(Token.INVALID_TYPE, dt.matchingCloser(0));
		assertEquals(Token.INVALID_TYPE, dt.matchingCloser(999));
		assertEquals(Token.INVALID_TYPE, dt.matchingOpener(0));
		assertEquals(Token.INVALID_TYPE, dt.matchingOpener(999));
		assertTrue(dt.isAnchor(40));
		assertTrue(dt.isAnchor(60));
		assertTrue(dt.isPanicStopAnchor(60));
		assertFalse(dt.isPanicStopAnchor(40));
		assertEquals(2, dt.insertCost(10));
		assertEquals(3, dt.deleteCost(10));
		assertEquals(4, dt.insertCost(999));
		assertEquals(5, dt.deleteCost(999));
		assertEquals(Integer.MAX_VALUE, dt.insertCost(-1));
		assertEquals(Integer.MAX_VALUE, dt.deleteCost(-1));

		// Builder validation errors
		try { DelimiterRecoveryTable.builder().pair(5, 5); fail(); } catch (IllegalArgumentException expected) {}
		try { DelimiterRecoveryTable.builder().pair(0, 2); fail(); } catch (IllegalArgumentException expected) {}
		try { DelimiterRecoveryTable.builder().pair(1, 0x10000); fail(); } catch (IllegalArgumentException expected) {}
		try { DelimiterRecoveryTable.builder().editCost(1, 0, 1); fail(); } catch (IllegalArgumentException expected) {}
		try { DelimiterRecoveryTable.builder().editCost(1, 1, DelimiterRecoveryTable.MAX_EDIT_COST + 1); fail(); } catch (IllegalArgumentException expected) {}
		try { DelimiterRecoveryTable.builder().defaultInsertCost(0); fail(); } catch (IllegalArgumentException expected) {}
		try { DelimiterRecoveryTable.builder().defaultDeleteCost(0); fail(); } catch (IllegalArgumentException expected) {}

		// Cached table lookup with null vocab & valid vocab
		DelimiterRecoveryTable nullVocabTbl = DelimiterRecoveryTable.getCached(null, 5);
		assertNotNull(nullVocabTbl);
		DelimiterRecoveryTable cached1 = DelimiterRecoveryTable.getCached(VOCAB, T_BAD);
		DelimiterRecoveryTable cached2 = DelimiterRecoveryTable.getCached(VOCAB, T_BAD);
		assertEquals(cached1, cached2);
		assertTrue(cached1.isOpener(T_LP));
		assertTrue(cached1.isCloser(T_RP));
	}

	@Test
	public void testResilientErrorStrategyReportsDistanceSyncSubrulesAndClosers() {
		int[] states = new int[4];
		ATN atn = buildCommaListAtn(states);
		List<String> errors = new ArrayList<String>();

		// 1. Accessors, minErrorDistance validation, catalog setter
		ResilientErrorStrategy strat = new ResilientErrorStrategy(true, null, null);
		assertTrue(strat.isCondenseExpectedRules());
		assertNull(strat.getDelimiterRecoveryTable());
		assertNull(strat.getMessageCatalog());
		assertEquals(0, strat.getMinErrorDistance());
		strat.setMinErrorDistance(3);
		assertEquals(3, strat.getMinErrorDistance());
		try { strat.setMinErrorDistance(-1); fail(); } catch (IllegalArgumentException expected) {}

		ErrorMessageCatalog cat = new ErrorMessageCatalog() {
			@Override
			public String format(ErrorMessageContext ctx) {
				return "CAT:" + ctx.getSiteKind() + ":" + ctx.getStateNumber();
			}
		};
		strat.setMessageCatalog(cat);
		assertEquals(cat, strat.getMessageCatalog());

		// 2. reportNoViableAlternative (catalog + default + EOF start token + null stream + distance suppression)
		Parser p = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_ID, T_BAD, T_SEMI), errors);
		p.setErrorHandler(strat);
		p.setState(states[0]);
		Token t0 = p.getInputStream().LT(1);
		NoViableAltException nva = new NoViableAltException(p, p.getInputStream(), t0, t0, null, p._ctx);
		strat.reportNoViableAlternative(p, nva);
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).startsWith("CAT:NO_VIABLE_ALT:"));
		// Second report at same index suppressed by minErrorDistance == 3
		strat.reportNoViableAlternative(p, nva);
		assertEquals(1, errors.size());

		// Default formatting (no catalog, minErrorDistance == 0) + EOF start token + null input stream
		strat.setMessageCatalog(null);
		strat.setMinErrorDistance(0);
		strat.reportNoViableAlternative(p, nva);
		assertEquals(2, errors.size());
		assertTrue(errors.get(1).contains("no viable alternative"));
		Token eofTok = new CommonToken(Token.EOF, "<EOF>");
		NoViableAltException nvaEof = new NoViableAltException(p, p.getInputStream(), eofTok, eofTok, null, p._ctx);
		strat.reportNoViableAlternative(p, nvaEof);
		assertTrue(errors.get(2).contains("<EOF>"));
		TokenStream savedIn = p._input;
		p._input = null;
		strat.reportNoViableAlternative(p, nva);
		assertTrue(errors.get(3).contains("<unknown input>"));
		p._input = savedIn;

		// 3. reportInputMismatch: MISSING_SEP at STAR_LOOP_ENTRY (catalog + default) & MATCH at sSemi (catalog + default)
		errors.clear();
		strat.setMessageCatalog(cat);
		InputMismatchException imeSep = new InputMismatchException(p);
		strat.reportInputMismatch(p, imeSep);
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).startsWith("CAT:MISSING_SEP:"));
		strat.setMessageCatalog(null);
		strat.reportInputMismatch(p, imeSep);
		assertEquals(2, errors.size());
		assertTrue(errors.get(1).contains("missing ','"));

		errors.clear();
		p.setState(states[2]); // sSemi -> normal MATCH mismatch
		strat.setMessageCatalog(cat);
		InputMismatchException ime = new InputMismatchException(p);
		strat.reportInputMismatch(p, ime);
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).startsWith("CAT:MATCH:"));
		strat.setMessageCatalog(null);
		strat.reportInputMismatch(p, ime);
		assertEquals(2, errors.size());

		errors.clear();
		p.setState(states[3]); // sPred (PredicateTransition)
		FailedPredicateException fpe = new FailedPredicateException(p, "x > 0");
		strat.setMessageCatalog(cat);
		strat.reportFailedPredicate(p, fpe);
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).startsWith("CAT:PREDICATE:"));
		strat.setMessageCatalog(null);
		strat.reportFailedPredicate(p, fpe);
		assertEquals(2, errors.size());

		// 4. sync() missing separator on STAR_LOOP_BACK & tryStarLoopEntryStay on STAR_LOOP_ENTRY
		errors.clear();
		Parser pSep = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_ID, T_SEMI), errors);
		pSep.setErrorHandler(strat);
		pSep.setState(states[1]); // STAR_LOOP_BACK seeing ID instead of COMMA
		strat.sync(pSep);
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).contains("missing ','"));
		strat.reset(pSep);

		errors.clear();
		Parser pStay = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_BAD, T_BAD, T_COMMA, T_ID, T_SEMI), errors);
		pStay.setErrorHandler(strat);
		pStay.setState(states[0]); // STAR_LOOP_ENTRY seeing 2 BADs -> tryStarLoopEntryStay consumes until COMMA
		strat.sync(pStay);
		assertEquals(T_COMMA, pStay.getInputStream().LA(1));
		assertEquals(1, errors.size());

		// 5. collectUnclosedCloserBits & hasUnclosedOpenerOnStack across nested subrules + >8 openers growth + >64-child subrule guard
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();
		ParserRuleContext parent = new ParserRuleContext();
		ParserRuleContext subSmall = new ParserRuleContext(parent, 0);
		for (int i = 0; i < 10; i++) {
			subSmall.addChild(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		}
		subSmall.addChild(new TerminalNodeImpl(new CommonToken(T_RP, ")"))); // closes 1 of 10 -> 9 still unclosed!
		parent.addChild(subSmall);

		// Subrule with 70 children (> 64 cap) is skipped cleanly by scanSubruleFull / scanSubrulePairBalance
		ParserRuleContext subBig = new ParserRuleContext(parent, 0);
		for (int i = 0; i < 70; i++) {
			subBig.addChild(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		}
		parent.addChild(subBig);

		assertTrue(ResilientErrorStrategy.hasUnclosedOpenerOnStack(parent, T_LP, T_RP));
		long[] bits = ResilientErrorStrategy.collectUnclosedCloserBits(parent, dt);
		assertNotNull(bits);
		assertTrue(AtnRepairSearchTable.isBitSet(bits, T_RP));

		// Single-token deletion refuses to delete unclosed closer ')' or anchor ';'
		Parser pClose = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_RP, T_SEMI), errors);
		pClose._ctx = parent;
		pClose.setState(states[2]);
		assertNull(strat.singleTokenDeletion(pClose));
		Parser pAnchor = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_SEMI, T_ID), errors);
		pAnchor.setState(1);
		assertNull(strat.singleTokenDeletion(pAnchor));

		// CloserStack matching & empty ctx returns null
		assertNull(ResilientErrorStrategy.collectUnclosedCloserBits(null, dt));
		ParserRuleContext balanced = new ParserRuleContext();
		balanced.addChild(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		balanced.addChild(new TerminalNodeImpl(new CommonToken(T_RP, ")")));
		assertFalse(ResilientErrorStrategy.hasUnclosedOpenerOnStack(balanced, T_LP, T_RP));
		assertNull(ResilientErrorStrategy.collectUnclosedCloserBits(balanced, dt));
	}

	@Test
	public void testResilientDeepBranchesAndDelimiterTableFromVocabulary() {
		// 1. DelimiterRecoveryTable: getDefaultInsertCost/getDefaultDeleteCost + Builder.addFromVocabulary
		Vocabulary richVocab = new VocabularyImpl(
			new String[] { null, "'('", "')'", "'{'", "'}'", "';'", "','", "'id'" },
			new String[] { null, "LP", "RP", "LC", "RC", "SEMI", "COMMA", "ID" });
		DelimiterRecoveryTable fromVoc = DelimiterRecoveryTable.builder()
			.addFromVocabulary(richVocab, 7)
			.defaultInsertCost(2).defaultDeleteCost(3)
			.build();
		assertEquals(2, fromVoc.getDefaultInsertCost());
		assertEquals(3, fromVoc.getDefaultDeleteCost());
		assertTrue(fromVoc.isOpener(1));
		assertEquals(2, fromVoc.matchingCloser(1));
		assertTrue(fromVoc.isOpener(3));
		assertEquals(4, fromVoc.matchingCloser(3));
		assertTrue(fromVoc.isAnchor(5));
		// Also test addFromVocabulary with null vocab / 0 maxTokenType
		DelimiterRecoveryTable emptyVoc = DelimiterRecoveryTable.builder().addFromVocabulary(null, 0).build();
		assertEquals(1, emptyVoc.getDefaultInsertCost());

		// 2. ResilientErrorStrategy deep branches:
		//    - reportUnwantedToken & reportMissingToken (already in recovery, distance suppressed, catalog vs default)
		//    - findRecoveryStopToken (non-ParserRuleContext, empty ctx, ctx with unclosed '(' -> returns ')')
		//    - onLatchNextTokens / onClearNextTokens / clearResilientNextTokensContext
		//    - sync() when inErrorRecoveryMode, probe > 0 clearing nextTokensContext, probe == 0 latching nextTokensContext,
		//      tryStarLoopEntryStay singleTokenDeletion success vs consumeUntil vs precedence loop false,
		//      findMissingSeparatorOnSync guards, formatWithCatalog fallback ruleIdx & throwing LT(-1),
		//      shouldSuppressByDistance with minErrorDistance==0 & null stream
		int[] states = new int[4];
		ATN atn = buildCommaListAtn(states);
		List<String> errs = new ArrayList<String>();
		ErrorMessageCatalog cat = new ErrorMessageCatalog() {
			@Override public String format(ErrorMessageContext ctx) { return "CAT:" + ctx.getSiteKind() + ":r=" + ctx.getRuleIndex(); }
		};
		ResilientErrorStrategy strat = new ResilientErrorStrategy(true, DelimiterRecoveryTable.builder().pair(T_LP, T_RP).panicStopAnchor(T_SEMI).build(), cat);
		strat.setMinErrorDistance(5);

		// reportUnwantedToken & reportMissingToken: catalog hit, already-in-recovery early return, distance suppression, default format
		Parser p = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_BAD, T_ID, T_SEMI), errs);
		p.setErrorHandler(strat);
		p.setState(states[2]); // sId
		strat.reportUnwantedToken(p);
		assertEquals(1, errs.size());
		assertTrue(errs.get(0).startsWith("CAT:UNWANTED:"));
		strat.reportUnwantedToken(p); // already in error recovery -> no-op
		strat.reportMissingToken(p);  // already in error recovery -> no-op
		assertEquals(1, errs.size());
		strat.endErrorCondition(p);
		// Same token index -> suppressed by minErrorDistance=5!
		strat.reportUnwantedToken(p);
		strat.endErrorCondition(p);
		strat.reportMissingToken(p);
		assertEquals(1, errs.size());
		// Reset distance & test default (no catalog) formatting + condenseExpectedRules=false
		strat.setMessageCatalog(null);
		strat.setMinErrorDistance(0);
		strat.reset(p);
		strat.reportUnwantedToken(p);
		strat.endErrorCondition(p);
		strat.reportMissingToken(p);
		assertEquals(3, errs.size());
		assertTrue(errs.get(1).contains("extraneous input"));
		assertTrue(errs.get(2).contains("missing "));

		// formatWithCatalog with ctx == null (falls back to atn.states.get(stateNumber).ruleIndex) & throwing LT(-1)
		errs.clear();
		strat.setMessageCatalog(cat);
		strat.reset(p);
		CommonTokenStream throwLt = new CommonTokenStream(new ListTokenSource(toks(T_BAD, T_ID))) {
			@Override public Token LT(int k) {
				if (k < 0) throw new UnsupportedOperationException("no lookback");
				return super.LT(k);
			}
		};
		p.setInputStream(throwLt);
		p._ctx = null;
		p.setState(states[2]);
		strat.reportMissingToken(p);
		assertEquals(1, errs.size());
		assertTrue(errs.get(0).contains("r=0"));

		// findRecoveryStopToken: non-ParserRuleContext (RuleContext.EMPTY) -> INVALID_TYPE; open '(' -> T_RP
		assertEquals(Token.INVALID_TYPE, strat.findRecoveryStopToken(p, new RuleContext()));
		ParserRuleContext openCtx = new ParserRuleContext();
		openCtx.addChild(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		assertEquals(T_RP, strat.findRecoveryStopToken(p, openCtx));
		assertEquals(Token.INVALID_TYPE, strat.findRecoveryStopToken(p, new ParserRuleContext()));

		// onLatchNextTokens / onClearNextTokens / clearResilientNextTokensContext / shouldSuppressByDistance(null stream)
		strat.onLatchNextTokens(p);
		strat.onClearNextTokens();
		strat.nextTokensContext = openCtx;
		strat.clearResilientNextTokensContext();
		assertNull(strat.nextTokensContext);
		strat.setMinErrorDistance(3);
		p._input = null;
		assertFalse(strat.shouldSuppressByDistance(p));

		// sync() paths: inErrorRecoveryMode early return, probe > 0 clearing nextTokensContext,
		// probe == 0 latching nextTokensContext (and already latched), tryStarLoopEntryStay singleTokenDeletion!
		Parser pSync = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_BAD, T_COMMA, T_ID, T_SEMI), errs);
		pSync.setErrorHandler(strat);
		strat.reset(pSync);
		strat.setMinErrorDistance(0);
		strat.setMessageCatalog(null);
		// inErrorRecoveryMode -> immediate return
		strat.beginErrorCondition(pSync);
		strat.sync(pSync);
		strat.endErrorCondition(pSync);
		// state = states[0] (STAR_LOOP_ENTRY), LA(1)=T_BAD, LA(2)=T_COMMA -> singleTokenDeletion inside tryStarLoopEntryStay!
		pSync.setState(states[0]);
		strat.sync(pSync);
		assertEquals(T_COMMA, pSync.getInputStream().LA(1));
		// Now LA(1) == T_COMMA is expected -> probe > 0 clears nextTokensContext!
		strat.nextTokensContext = pSync.getContext();
		strat.sync(pSync);
		assertNull(strat.nextTokensContext);

		// consumeUntil skips nested balanced '(' ... ')' before stopping at panicStopAnchor ';'
		Parser pBal = makeParser(atn, VOCAB, new String[] { "listRule" }, toks(T_LP, T_SEMI, T_RP, T_SEMI, T_ID), errs);
		pBal.setErrorHandler(strat);
		strat.consumeUntil(pBal, IntervalSet.of(T_ID));
		assertEquals(T_SEMI, pBal.getInputStream().LA(1)); // stopped at outer ';', skipped inner ';' inside '()'
	}

	private static void addStates(ATN atn, int ruleIndex, ATNState... states) {
		for (ATNState st : states) {
			st.ruleIndex = ruleIndex;
			atn.addState(st);
		}
	}

	private static ATN buildEofAtomAtn() throws Exception {
		ATN eofAtomAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState eaStart = new RuleStartState();
		BasicState ea0 = new BasicState();
		BasicState ea1 = new BasicState();
		BasicState ea2 = new BasicState();
		RuleStopState eaStop = new RuleStopState();
		eaStart.stopState = eaStop;
		addStates(eofAtomAtn, 0, eaStart, ea0, ea1, ea2, eaStop);
		eaStart.addTransition(new EpsilonTransition(ea0));
		ea0.addTransition(new AtomTransition(ea1, T_ID));
		RuntimeCoreTestSupport.captureErr(new RuntimeCoreTestSupport.ThrowingAction() {
			@Override public void run() {
				ea1.addTransition(new EpsilonTransition(ea2));
				ea1.addTransition(new AtomTransition(ea2, T_COMMA));
			}
		});
		ea2.addTransition(new AtomTransition(eaStop, Token.EOF));
		eofAtomAtn.ruleToStartState = new RuleStartState[] { eaStart };
		eofAtomAtn.ruleToStopState = new RuleStopState[] { eaStop };
		return eofAtomAtn;
	}

	@Test
	public void testAtnRepairSimulatorRootStopChainedCloserAndFanOutBranches() throws Exception {
		List<String> errs = new ArrayList<String>();
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();

		// 1. startState == RuleStopState (count==0 && reachedRootStop==true, L167)
		ATN rootStopAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState rs0 = new RuleStartState();
		RuleStopState st0 = new RuleStopState();
		rs0.stopState = st0;
		addStates(rootStopAtn, 0, rs0, st0);
		rs0.addTransition(new EpsilonTransition(st0));
		rootStopAtn.ruleToStartState = new RuleStartState[] { rs0 };
		rootStopAtn.ruleToStopState = new RuleStopState[] { st0 };
		Parser pStop = makeParser(rootStopAtn, VOCAB, new String[] { "r0" }, toks(T_ID), errs);
		pStop.setState(st0.stateNumber);
		assertNotNull(AtnRepairSimulator.findRepair(pStop, dt, false, 1, 2, 32, 64, new int[1]));

		// 2. Chained insert & shift with unclosed closer T_RP (L226, L287)
		ATN chainAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState cStart = new RuleStartState();
		BasicState cs0 = new BasicState();
		BasicState cs1 = new BasicState();
		BasicState cs2 = new BasicState();
		BasicState cs3 = new BasicState();
		BasicState cs4 = new BasicState();
		RuleStopState cStop = new RuleStopState();
		cStart.stopState = cStop;
		addStates(chainAtn, 0, cStart, cs0, cs1, cs2, cs3, cs4, cStop);
		cStart.addTransition(new EpsilonTransition(cs0));
		cs0.addTransition(new AtomTransition(cs1, T_RP));
		cs1.addTransition(new AtomTransition(cs2, T_ID));
		cs2.addTransition(new AtomTransition(cs3, T_COMMA));
		cs3.addTransition(new AtomTransition(cs4, T_SEMI));
		cs4.addTransition(new AtomTransition(cStop, Token.EOF));
		chainAtn.ruleToStartState = new RuleStartState[] { cStart };
		chainAtn.ruleToStopState = new RuleStopState[] { cStop };
		Parser pChain = makeParser(chainAtn, VOCAB, new String[] { "r0" }, toks(T_COMMA, T_SEMI), errs);
		ParserRuleContext openLpCtx = new ParserRuleContext();
		openLpCtx.addChild(new TerminalNodeImpl(new CommonToken(T_LP, "(")));
		pChain._ctx = openLpCtx;
		pChain.setState(cs0.stateNumber);
		AtnRepairSimulator.RepairPlan chainPlan = AtnRepairSimulator.findRepair(pChain, dt, false, 2, 2, 128, 256, new int[1]);
		assertNotNull(chainPlan);
		assertEquals(2, chainPlan.insertCount);
		assertEquals(T_RP, chainPlan.insertTypes[0]);
		assertEquals(T_ID, chainPlan.insertTypes[1]);

		// 3. canAcceptEof with AtomTransition(EOF) and epsilon+non-EOF state (L307, L341)
		ATN eofAtomAtn = buildEofAtomAtn();
		Parser pEofAtom = makeParser(eofAtomAtn, VOCAB, new String[] { "r0" }, toks(), errs);
		pEofAtom.setState(1);
		AtnRepairSimulator.RepairPlan eofPlan = AtnRepairSimulator.findRepair(pEofAtom, dt, false, 2, 2, 64, 128, new int[1]);
		assertNotNull(eofPlan);
		assertEquals(1, eofPlan.insertCount);
		assertEquals(T_ID, eofPlan.insertTypes[0]);

		// 4. Fan-out ATN with 36 matching T_ID transitions + >130 epsilon states (MAX_CONFIGS_PER_NODE & ClosureWork cap)
		ATN fanAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState fStart = new RuleStartState();
		org.antlr.v4.runtime.atn.BasicBlockStartState fDec = new org.antlr.v4.runtime.atn.BasicBlockStartState();
		BlockEndState fEnd = new BlockEndState();
		fDec.endState = fEnd;
		fEnd.startState = fDec;
		RuleStopState fStop = new RuleStopState();
		fStart.stopState = fStop;
		addStates(fanAtn, 0, fStart, fDec, fEnd, fStop);
		fanAtn.defineDecisionState(fDec);
		fStart.addTransition(new EpsilonTransition(fDec));
		for (int i = 0; i < 36; i++) {
			BasicState branch = new BasicState();
			addStates(fanAtn, 0, branch);
			fDec.addTransition(new EpsilonTransition(branch));
			branch.addTransition(new AtomTransition(fEnd, T_ID));
			branch.addTransition(new AtomTransition(fEnd, T_COMMA));
		}
		for (int i = 0; i < 135; i++) {
			BasicState epsLeaf = new BasicState();
			addStates(fanAtn, 0, epsLeaf);
			fEnd.addTransition(new EpsilonTransition(epsLeaf));
			epsLeaf.addTransition(new AtomTransition(fStop, T_SEMI));
		}
		fanAtn.ruleToStartState = new RuleStartState[] { fStart };
		fanAtn.ruleToStopState = new RuleStopState[] { fStop };
		Parser pFan = makeParser(fanAtn, VOCAB, new String[] { "r0" }, toks(T_BAD, T_ID, T_SEMI), errs);
		pFan.setState(fStart.stateNumber);
		int[] fanExpanded = new int[1];
		AtnRepairSimulator.RepairPlan fanPlan = AtnRepairSimulator.findRepair(pFan, dt, false, 1, 2, 16, 32, fanExpanded);
		assertNotNull(fanPlan);
		assertEquals(1, fanPlan.deleteCount);
		assertEquals(0, fanPlan.insertCount);
		assertTrue(fanExpanded[0] > 0);
	}

	@Test
	public void testAtnRepairSimulatorRecursionCloseRuleStopAndSearchTableBranches() throws Exception {
		List<String> errs = new ArrayList<String>();
		DelimiterRecoveryTable dt = DelimiterRecoveryTable.builder().pair(T_LP, T_RP).build();

		// 1. Precedence rule, empty _precedenceStack (L458), deep recursion >=16 (L481),
		//    RuleTransition followState==null (L481), closeRuleStop OOB & null ruleToStartState[1] (L417/431/485)
		ATN recAtn = new ATN(ATNType.PARSER, T_BAD);
		RuleStartState r0 = new RuleStartState();
		r0.isPrecedenceRule = true;
		RuleStopState r0Stop = new RuleStopState();
		r0.stopState = r0Stop;
		BasicState r0CallSelf = new BasicState();
		BasicState r0NullFollow = new BasicState();
		BasicState r0PrecPred = new BasicState();
		BasicState r0After = new BasicState();
		RuleStartState r1 = new RuleStartState();
		RuleStopState r1Stop = new RuleStopState();
		r1.stopState = r1Stop;
		addStates(recAtn, 0, r0, r0CallSelf, r0NullFollow, r0PrecPred, r0After, r0Stop);
		addStates(recAtn, 1, r1);
		addStates(recAtn, 5, r1Stop); // ruleIndex >= ruleToStartState.length -> L417!
		r0.addTransition(new EpsilonTransition(r0CallSelf));
		r0.addTransition(new EpsilonTransition(r0NullFollow));
		r0.addTransition(new EpsilonTransition(r0PrecPred));
		r0CallSelf.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(r0, 0, 1, r0After));
		r0NullFollow.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(r1, 1, 0, null));
		r0PrecPred.addTransition(new org.antlr.v4.runtime.atn.PrecedencePredicateTransition(r0After, 0));
		r0After.addTransition(new AtomTransition(r0Stop, T_ID));
		r1.addTransition(new EpsilonTransition(r1Stop));
		recAtn.ruleToStartState = new RuleStartState[] { r0, null };
		recAtn.ruleToStopState = new RuleStopState[] { r0Stop, r1Stop };
		Parser pRec = makeParser(recAtn, VOCAB, new String[] { "r0", "r1" }, toks(T_BAD, T_ID, T_ID), errs);
		pRec._precedenceStack.clear();
		pRec.setState(r0.stateNumber);
		int[] recExpanded = new int[1];
		assertNull(AtnRepairSimulator.findRepair(pRec, dt, false, 1, 2, 16, 32, recExpanded));
		assertTrue(recExpanded[0] > 0);

		BasicState callR1 = new BasicState();
		BasicState afterR1 = new BasicState();
		addStates(recAtn, 0, callR1, afterR1);
		callR1.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(r1, 1, 0, afterR1));
		afterR1.addTransition(new AtomTransition(r0Stop, T_ID));
		ParserRuleContext outerR0 = new ParserRuleContext(null, -1);
		ParserRuleContext innerR1 = new ParserRuleContext(outerR0, callR1.stateNumber);
		pRec._ctx = innerR1;
		pRec.setState(r1Stop.stateNumber);
		int[] oobExpanded = new int[1];
		assertNull(AtnRepairSimulator.findRepair(pRec, dt, false, 1, 2, 16, 32, oobExpanded));
		assertTrue(oobExpanded[0] > 0);

		int nullFollowIdx = afterR1.stateNumber;
		recAtn.states.set(nullFollowIdx, null);
		assertNull(AtnRepairSimulator.findRepair(pRec, dt, false, 1, 2, 16, 32, new int[1]));
		recAtn.states.set(nullFollowIdx, afterR1);

		r1Stop.ruleIndex = -1;
		int[] negExpanded = new int[1];
		assertNull(AtnRepairSimulator.findRepair(pRec, dt, false, 1, 2, 16, 32, negExpanded));
		assertTrue(negExpanded[0] > 0);

		r1Stop.ruleIndex = 1; // ruleToStartState[1] == null -> L417!
		int[] nullStartExpanded = new int[1];
		assertNull(AtnRepairSimulator.findRepair(pRec, dt, false, 1, 2, 16, 32, nullStartExpanded));
		assertTrue(nullStartExpanded[0] > 0);

		org.antlr.v4.runtime.atn.RuleTransition nullTargetRt = new org.antlr.v4.runtime.atn.RuleTransition(r1, 1, 0, r0After);
		nullTargetRt.target = null;
		BasicState nullRtState = new BasicState();
		addStates(recAtn, 0, nullRtState);
		nullRtState.addTransition(nullTargetRt);
		pRec._ctx = new ParserRuleContext();
		pRec.setState(nullRtState.stateNumber);
		assertNull(AtnRepairSimulator.findRepair(pRec, dt, false, 1, 2, 16, 32, new int[1]));

		// 2. AtnRepairSearchTable remaining branches (L193, L278, L338, L395, L396, L417)
		ATN eofAtomAtn = buildEofAtomAtn();
		AtnRepairSearchTable.ClosureResult emptyCl = new AtnRepairSearchTable.ClosureResult(
			new AtnRepairSearchTable.SimConfig[0], 0, false, false, false);
		AtnRepairSearchTable.SearchNode nEdit1 = new AtnRepairSearchTable.SearchNode(
			emptyCl, 0, 2, 0, 1, 0, 0, 0, null, 0, false, false, false, 1);
		AtnRepairSearchTable.SearchNode nEdit2 = new AtnRepairSearchTable.SearchNode(
			emptyCl, 0, 2, 0, 2, 0, 0, 0, null, 0, false, false, false, 2);
		assertTrue(AtnRepairSearchTable.isBetter(nEdit1, nEdit2));
		assertFalse(AtnRepairSearchTable.isBetter(nEdit2, nEdit1));

		final BasicState wcState = new BasicState();
		wcState.stateNumber = 0;
		RuntimeCoreTestSupport.captureErr(new RuntimeCoreTestSupport.ThrowingAction() {
			@Override public void run() {
				wcState.addTransition(new EpsilonTransition(wcState));
				wcState.addTransition(new AtomTransition(wcState, Token.EOF));
				wcState.addTransition(new org.antlr.v4.runtime.atn.WildcardTransition(wcState));
			}
		});
		AtnRepairSearchTable.ClosureResult wcCl = new AtnRepairSearchTable.ClosureResult(
			new AtnRepairSearchTable.SimConfig[] {
				new AtnRepairSearchTable.SimConfig(wcState, org.antlr.v4.runtime.atn.PredictionContext.EMPTY_FULL, null, 0, false)
			}, 1, false, false, false);
		long[] unclosedBits = new long[] { (1L << T_RP) | (1L << T_BAD) };
		int[] tinyDst = new int[1];
		assertEquals(1, AtnRepairSearchTable.collectInsertCandidates(wcCl, eofAtomAtn, null, unclosedBits, dt, tinyDst));
		assertEquals(T_RP, tinyDst[0]);
	}

	@Test
	public void testBoundedRepairSyncBudgetResilientAndErrorMessageContextBranches() throws Exception {
		List<String> errs = new ArrayList<String>();
		ATN eofAtomAtn = buildEofAtomAtn();

		// 1. BoundedRepairErrorStrategy: sync() with atn == null & input == null (L271, L300)
		BoundedRepairErrorStrategy br = new BoundedRepairErrorStrategy();
		br.setMaxEdits(2);
		br.setShiftHorizon(2);
		Parser pNullAtn = new Parser(new CommonTokenStream(new ListTokenSource(toks(T_ID)))) {
			@Override public ATN getATN() { return null; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return VOCAB; }
			@Override public String getGrammarFileName() { return "N.g4"; }
		};
		pNullAtn.setErrorHandler(br);
		pNullAtn.removeErrorListeners();
		pNullAtn.setState(0);
		pNullAtn._input = null;
		try {
			br.sync(pNullAtn);
			fail("expected NullPointerException from super.sync when ATN and input are null");
		}
		catch (NullPointerException expected) {
			assertNull(pNullAtn.getInputStream());
		}
		Parser pNullIn = makeParser(eofAtomAtn, VOCAB, new String[] { "r0" }, toks(T_ID), errs);
		pNullIn.setErrorHandler(br);
		pNullIn._input = null;
		try {
			br.sync(pNullIn);
			fail("expected NullPointerException from super.sync when input is null");
		}
		catch (NullPointerException expected) {
			assertNull(pNullIn.getInputStream());
		}

		// Exhaust remainingBudget & repairsAtCurrentIndex on BoundedRepairErrorStrategy.sync() (L300)
		int[] listStates = new int[4];
		ATN listAtn = buildCommaListAtn(listStates);
		int[] badTypes = new int[64];
		Arrays.fill(badTypes, 0, 61, T_BAD);
		badTypes[61] = T_COMMA;
		badTypes[62] = T_ID;
		badTypes[63] = T_SEMI;
		Parser pBud = makeParser(listAtn, VOCAB, new String[] { "r0" }, toks(badTypes), errs);
		BoundedRepairErrorStrategy brBud = new BoundedRepairErrorStrategy();
		brBud.setMaxEdits(1);
		brBud.setMaxExpandedNodes(256);
		brBud.setMaxTotalRepairNodesPerParse(256);
		pBud.setErrorHandler(brBud);
		pBud.setState(listStates[0]);
		brBud.sync(pBud);
		int nodesAfterFirst = brBud.getTotalNodesExpandedThisParse();
		assertTrue("expected bounded sync search to expand nodes", nodesAfterFirst > 0);
		brBud.endErrorCondition(pBud);
		// Retry at index 0 > maxEdits (1) -> canAttemptRepairAt(curIdx) == false (L300)!
		pBud.getInputStream().seek(0);
		brBud.sync(pBud);
		assertEquals("same-index retry past maxEdits must not expand search nodes",
			nodesAfterFirst, brBud.getTotalNodesExpandedThisParse());
		brBud.endErrorCondition(pBud);
		// Burn through the 256-node per-parse budget over distinct indices so remainingBudget <= 0 -> L300!
		brBud.setMaxEdits(4);
		for (int i = 0; i < 58; i++) {
			pBud.getInputStream().seek(i);
			brBud.sync(pBud);
			brBud.endErrorCondition(pBud);
		}
		int nodesAtCap = brBud.getTotalNodesExpandedThisParse();
		assertTrue("expected per-parse repair node budget to be exhausted (got " + nodesAtCap + ")", nodesAtCap >= 256);
		pBud.getInputStream().seek(58);
		brBud.sync(pBud);
		assertEquals("no further nodes may expand after budget exhaustion",
			nodesAtCap, brBud.getTotalNodesExpandedThisParse());
		brBud.endErrorCondition(pBud);

		// Multi-token delete (deleteCount=2) on custom stream where LT(2) returns null -> reportExtraneousRange L457
		TokenStream nullLt2 = new CommonTokenStream(new ListTokenSource(Arrays.<Token>asList(
			new CommonToken(T_BAD, "?"), new CommonToken(T_BAD, "?"),
			new CommonToken(T_ID, "x"), new CommonToken(T_COMMA, ","), new CommonToken(Token.EOF, "<EOF>")
		))) {
			@Override public int LA(int i) { return super.LT(i).getType(); }
			@Override public Token LT(int k) { return k == 2 ? null : super.LT(k); }
		};
		((CommonTokenStream) nullLt2).fill();
		Parser pLt2 = makeParser(eofAtomAtn, VOCAB, new String[] { "r0" }, toks(T_ID), errs);
		pLt2.setInputStream(nullLt2);
		pLt2._ctx = new ParserRuleContext();
		BoundedRepairErrorStrategy br2 = new BoundedRepairErrorStrategy();
		br2.setMaxEdits(2);
		br2.setShiftHorizon(2);
		pLt2.setErrorHandler(br2);
		pLt2.setState(1);
		assertEquals(T_ID, br2.recoverInline(pLt2).getType());

		// Case C at EOF with index == 0 (lookback == null) & Case A deleting 1 bad token right before EOF (L414)
		Parser pCaseCEof0 = makeParser(eofAtomAtn, VOCAB, new String[] { "r0" }, toks(), errs);
		BoundedRepairErrorStrategy brEof = new BoundedRepairErrorStrategy();
		pCaseCEof0.setErrorHandler(brEof);
		pCaseCEof0.setState(1);
		assertEquals(T_ID, brEof.recoverInline(pCaseCEof0).getType());
		Parser pDelToEof = makeParser(eofAtomAtn, VOCAB, new String[] { "r0" }, toks(T_BAD), errs);
		BoundedRepairErrorStrategy brDelEof = new BoundedRepairErrorStrategy();
		pDelToEof.setErrorHandler(brDelEof);
		pDelToEof.setState(3);
		assertEquals(Token.EOF, brDelEof.recoverInline(pDelToEof).getType());

		// 2. ResilientErrorStrategy remaining branches (L204, L408, L436, L567, L768)
		ResilientErrorStrategy res = new ResilientErrorStrategy();
		res.setMessageCatalog(new ErrorMessageCatalog() {
			@Override public String format(ErrorMessageContext ctx) { return "R:" + ctx.getRuleIndex(); }
		});
		int[] lexStates = new int[4];
		ATN noSumLoopAtn = buildCommaListAtn(lexStates);
		ATN nullSlotAtn = new ATN(ATNType.LEXER, T_BAD);
		for (ATNState st : noSumLoopAtn.states) {
			nullSlotAtn.addState(st);
		}
		nullSlotAtn.states.set(lexStates[2], null);
		Parser pNullSlot = makeParser(nullSlotAtn, VOCAB, new String[] { "r0" }, toks(T_COMMA, T_ID), errs);
		pNullSlot._ctx = null;
		assertEquals("R:-1", res.formatWithCatalog(pNullSlot, lexStates[2], ErrorMessageContext.SiteKind.MATCH, T_ID, null, null));
		pNullSlot.setErrorHandler(res);
		pNullSlot.setState(lexStates[0]);
		res.sync(pNullSlot);
		assertEquals(T_COMMA, pNullSlot.getInputStream().LA(1));
		pNullSlot.setState(lexStates[1]);
		assertEquals(Token.INVALID_TYPE, res.findMissingSeparatorOnSync(pNullSlot));
		ParserRuleContext emptyListCtx = new ParserRuleContext();
		emptyListCtx.children = java.util.Collections.<org.antlr.v4.runtime.tree.ParseTree>emptyList();
		assertFalse(ResilientErrorStrategy.hasUnclosedOpenerOnStack(emptyListCtx, T_LP, T_RP));

		// 3. ErrorMessageContext remaining branches (L279, L321, L379)
		Parser pNullVocab = new Parser(new CommonTokenStream(new ListTokenSource(toks(T_ID)))) {
			@Override public ATN getATN() { return eofAtomAtn; }
			@Override public String[] getRuleNames() { return new String[] { null }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return null; }
			@Override public String getGrammarFileName() { return "NV.g4"; }
		};
		ErrorMessageContext emc = new ErrorMessageContext(
			pNullVocab, 0, 0, -1, 0, ErrorMessageContext.SiteKind.MATCH, T_ID, T_BAD, null, null, null);
		assertEquals(String.valueOf(T_ID), emc.formatExpected());
		assertEquals("", emc.formatRule());
		assertEquals("abc\\ud83d", ErrorMessageContext.sanitize("abc\uD83D", 32));
	}
}
