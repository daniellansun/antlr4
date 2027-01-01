/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link ErrorSiteEnumerator} and
 * {@link ErrorSiteWitnessReplay}.
 */
public class TestCovToolCoreErrorSites {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("ErrSite.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "ErrSite.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testEnumerateAllSiteKindsFormattingAndOccurrences() {
		// Null, lexer, and null-ATN guards
		assertTrue(ErrorSiteEnumerator.enumerate(null).isEmpty());
		ErrorQueue eq = new ErrorQueue();
		Grammar lex = process("lexer grammar ELex; A : 'a';", eq);
		assertTrue(ErrorSiteEnumerator.enumerate(lex).isEmpty());
		Grammar noAtn = process("grammar ENoAtn; s : 'a';", eq);
		noAtn.atn = null;
		assertTrue(ErrorSiteEnumerator.enumerate(noAtn).isEmpty());
		assertNull(ErrorSiteEnumerator.deserializeIsolated(null));
		assertNull(ErrorSiteEnumerator.deserializeIsolated(noAtn));

		// Parser grammar with:
		// - no_viable_alt (multi-alt non-nullable decision)
		// - missing_sep (greedy non-precedence (',' ID)* loop)
		// - match (AtomTransition, SetTransition ('+' | '-'), repeated token for occurrence > 1, labeled alts)
		// - left-recursive rule (synthetic precedence star must be skipped)
		// - semantic predicate reachable from start rule (triggers [predicated] in template)
		String grammar =
			"grammar Sites;\n" +
			"prog\n" +
			"  : 'list' ID (',' ID)* ';' # ListStmt\n" +
			"  | 'op' ID ('+' | '-') ID ';' # OpStmt\n" +
			"  | 'pred' {ok()}? ID ';' # PredStmt\n" +
			"  | expr ';' # ExprStmt\n" +
			"  ;\n" +
			"expr : expr '*' expr | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		Grammar g = process(grammar, eq);
		assertEquals("expected zero grammar errors: " + eq.errors, 0, eq.errors.size());

		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(g);
		assertFalse(sites.isEmpty());

		boolean sawNoViable = false;
		boolean sawMissingSep = false;
		boolean sawMatch = false;
		boolean sawMultiOcc = false;
		boolean sawPredicated = false;
		for (ErrorSiteEnumerator.ErrorSite site : sites) {
			assertNotNull(site.getWitnessTokens());
			String hdr = site.toSymbolicHeader();
			assertTrue(hdr.endsWith(" on *"));
			if ("no_viable_alt".equals(site.siteKind)) {
				sawNoViable = true;
			}
			else if ("missing_sep".equals(site.siteKind)) {
				sawMissingSep = true;
				assertTrue("missing_sep header should carry expected sep", hdr.contains("missing_sep(',')"));
			}
			else if ("match".equals(site.siteKind)) {
				sawMatch = true;
			}
			if (site.occurrence > 1) {
				sawMultiOcc = true;
				assertTrue(hdr.contains("#" + site.occurrence));
			}
			if (site.predicated) {
				sawPredicated = true;
			}
		}
		assertTrue("expected no_viable_alt site", sawNoViable);
		assertTrue("expected missing_sep site for (',' ID)*", sawMissingSep);
		assertTrue("expected match site", sawMatch);
		assertTrue("expected occurrence > 1 site", sawMultiOcc);
		assertTrue("expected predicated site", sawPredicated);

		// Verify template formatting covers verified, predicated, unverified, missing_sep, no_viable_alt, match & quote escaping
		ErrorSiteEnumerator.ErrorSite unverifiedSite = new ErrorSiteEnumerator.ErrorSite(
			0, "prog", "Quoted", 1, 99, 0, "match", 1, "'\"'", 2,
			null, "<empty>", Token.EOF, "EOF", false, false);
		assertEquals(0, unverifiedSite.getWitnessTokens().length);
		assertEquals("prog#Quoted @ match('\"')#2 on *", unverifiedSite.toSymbolicHeader());

		List<ErrorSiteEnumerator.ErrorSite> combined = Arrays.asList(sites.get(0), unverifiedSite);
		String fullTpl = ErrorSiteEnumerator.formatTemplate(g, sites);
		assertTrue(fullTpl.contains("# Declarative error message catalog generated by ANTLR for grammar Sites"));
		assertTrue(fullTpl.contains("Missing "));
		assertTrue(fullTpl.contains("Unexpected {found}"));
		assertTrue(fullTpl.contains("Expected "));
		assertTrue(fullTpl.contains("[predicated]"));

		String unvTpl = ErrorSiteEnumerator.formatTemplate(g, combined);
		assertTrue(unvTpl.contains("# note: unverified synthetic witness:"));
		assertTrue(unvTpl.contains("\\\""));

		// formatToken edge cases: EOF, invalid token type, null vocab, literal, symbolic, numeric fallback
		assertEquals("EOF", ErrorSiteEnumerator.formatToken(g.getVocabulary(), Token.EOF));
		assertEquals("*", ErrorSiteEnumerator.formatToken(g.getVocabulary(), Token.INVALID_TYPE));
		assertEquals("*", ErrorSiteEnumerator.formatToken(null, 1));
		VocabularyImpl numOnlyVocab = new VocabularyImpl(new String[0], new String[0]);
		assertEquals("5", ErrorSiteEnumerator.formatToken(numOnlyVocab, 5));
	}

	@Test
	public void testWitnessReplayBudgetsPredicateReachabilityAndLoopFallbacks() {
		ErrorQueue eq = new ErrorQueue();
		Grammar g = process(
			"grammar ReplayTest;\n" +
			"start : sub 'end' ;\n" +
			"sub : 'a' 'b' | 'c' ;\n" +
			"deadLoop : ('x' 'y')*? 'z' ;\n" +
			"ID : [a-z]+ ;\n", eq);
		ATN iso = ErrorSiteEnumerator.deserializeIsolated(g);
		assertNotNull(iso);

		// Guard checks on replayWitness
		ErrorSiteEnumerator.ReplayOutcome nullAtnRes =
			ErrorSiteEnumerator.replayWitness(g, null, 0, new int[] { 1 }, -1);
		assertFalse(nullAtnRes.hitSite);
		assertEquals(-1, nullAtnRes.offendingState);

		ErrorSiteEnumerator.ReplayOutcome badRuleRes =
			ErrorSiteEnumerator.replayWitness(g, iso, -1, new int[] { 1 }, -1);
		assertFalse(badRuleRes.hitSite);
		ErrorSiteEnumerator.ReplayOutcome oobRuleRes =
			ErrorSiteEnumerator.replayWitness(g, iso, 999, new int[] { 1 }, -1);
		assertFalse(oobRuleRes.hitSite);

		// Zero/exhausted cumulative budget returns immediately
		ErrorSiteEnumerator.ReplayOutcome zeroBudget =
			ErrorSiteEnumerator.replayWitness(g, iso, 0, new int[] { 1 }, -1, new long[] { 0L });
		assertFalse(zeroBudget.hitSite);

		// Tiny cumulative budget (2 steps) aborts mid-parse via ParseCancellationException
		long[] tinyBudget = { 2L };
		ErrorSiteEnumerator.ReplayOutcome cutOff =
			ErrorSiteEnumerator.replayWitness(g, iso, 0, new int[] { 1, 2, 3 }, -1, tinyBudget);
		assertFalse(cutOff.hitSite);
		assertEquals(0L, tinyBudget[0]);

		// Unconstrained replay (expectedState == -1) on invalid token hits a syntax error
		int idTok = g.getTokenType("ID");
		ErrorSiteEnumerator.ReplayOutcome anyErr =
			ErrorSiteEnumerator.replayWitness(g, iso, 0, new int[] { idTok }, -1, new long[] { 5000L });
		assertTrue("invalid input should trigger error", anyErr.hitSite);
		assertTrue(anyErr.offendingState >= 0);
		assertNotNull(anyErr.siteKind);
		assertFalse(anyErr.predicated);

		// Replaying with exact offendingState matches; replaying with wrong expectedState does not
		ErrorSiteEnumerator.ReplayOutcome exact =
			ErrorSiteEnumerator.replayWitness(g, iso, 0, new int[] { idTok }, anyErr.offendingState);
		assertTrue(exact.hitSite);
		ErrorSiteEnumerator.ReplayOutcome wrongState =
			ErrorSiteEnumerator.replayWitness(g, iso, 0, new int[] { idTok }, 99999);
		assertFalse(wrongState.hitSite);

		// hasReachablePredicate edge cases
		assertFalse(ErrorSiteEnumerator.hasReachablePredicate(null, 0));
		assertFalse(ErrorSiteEnumerator.hasReachablePredicate(iso, -1));
		assertFalse(ErrorSiteEnumerator.hasReachablePredicate(iso, 999));
		ATN emptyRulesAtn = new ATN(ATNType.PARSER, 1);
		emptyRulesAtn.ruleToStartState = new RuleStartState[] { null };
		assertFalse(ErrorSiteEnumerator.hasReachablePredicate(emptyRulesAtn, 0));

		// mapStateAltLabels / mapStateAltNumbers on synthetic ATN with null start & non-BlockStartState
		ATN synthAtn = new ATN(ATNType.PARSER, 4);
		synthAtn.ruleToStartState = new RuleStartState[3];
		synthAtn.ruleToStopState = new RuleStopState[3];
		RuleStartState rs0 = new RuleStartState();
		rs0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState();
		stop0.ruleIndex = 0;
		BasicState directBody = new BasicState();
		directBody.ruleIndex = 0;
		rs0.addTransition(new EpsilonTransition(directBody));
		directBody.addTransition(new AtomTransition(stop0, 1));
		// StarLoopbackStates covering negative branches in detectLoopSeparatorToken:
		// 1) 0 transitions, 2) non-StarLoopEntryState target, 3) nonGreedy entry, 4) non-BlockStartState bodyStart
		StarLoopbackState lbEmpty = new StarLoopbackState();
		lbEmpty.ruleIndex = 0;
		StarLoopbackState lbBadTgt = new StarLoopbackState();
		lbBadTgt.ruleIndex = 0;
		lbBadTgt.addTransition(new EpsilonTransition(directBody));
		StarLoopbackState lbNonGreedy = new StarLoopbackState();
		lbNonGreedy.ruleIndex = 0;
		StarLoopEntryState ngEntry = new StarLoopEntryState();
		ngEntry.nonGreedy = true;
		ngEntry.ruleIndex = 0;
		lbNonGreedy.addTransition(new EpsilonTransition(ngEntry));
		StarLoopbackState lbNonBlk = new StarLoopbackState();
		lbNonBlk.ruleIndex = 0;
		StarLoopEntryState nbEntry = new StarLoopEntryState();
		nbEntry.ruleIndex = 0;
		nbEntry.addTransition(new EpsilonTransition(directBody));
		nbEntry.addTransition(new EpsilonTransition(stop0));
		lbNonBlk.addTransition(new EpsilonTransition(nbEntry));

		for (ATNState st : new ATNState[] { rs0, stop0, directBody, lbEmpty, lbBadTgt, lbNonGreedy, ngEntry, lbNonBlk, nbEntry }) {
			synthAtn.addState(st);
		}
		synthAtn.ruleToStartState[0] = rs0;
		synthAtn.ruleToStopState[0] = stop0;
		// Verify mapping handles non-BlockStartState and null RuleStartState gracefully
		String[][] lbls = ErrorSiteEnumerator.mapStateAltLabels(g, synthAtn);
		int[] nums = ErrorSiteEnumerator.mapStateAltNumbers(g, synthAtn);
		assertEquals(synthAtn.states.size(), lbls.length);
		assertEquals(synthAtn.states.size(), nums.length);
		assertArrayEquals(new int[synthAtn.states.size()], nums);

		// Also verify enumerate() on a grammar with a single-token loop (sep == elem, or non-atom first, or loop of same token)
		Grammar sameTokLoop = process(
			"grammar LoopEdge;\n" +
			"s : ID (ID)* | ID (('a' | 'b') ID)* | ID (',' ',')* ;\n" +
			"ID : [a-z]+ ;\n", eq);
		List<ErrorSiteEnumerator.ErrorSite> edgeSites = ErrorSiteEnumerator.enumerate(sameTokLoop);
		assertFalse(edgeSites.isEmpty());
		// None of (ID)*, (('a'|'b') ID)*, or (',' ',')* should emit missing_sep
		for (ErrorSiteEnumerator.ErrorSite es : edgeSites) {
			assertFalse("degenerate loops must not emit missing_sep", "missing_sep".equals(es.siteKind));
		}
	}
}
