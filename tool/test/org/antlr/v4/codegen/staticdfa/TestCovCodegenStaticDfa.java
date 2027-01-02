/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.staticdfa;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNConfig;
import org.antlr.v4.runtime.atn.ATNConfigSet;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.OrderedATNConfigSet;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link StaticLexerDfaBuilder},
 * {@link StaticParserDfaBuilder}, {@link StaticPrecedenceDfaBuilder}, and
 * {@link StaticLexerDfaMinimizer}.
 */
public class TestCovCodegenStaticDfa {

	private static ATN compileToRuntimeAtn(String grammarText) {
		Tool tool = new Tool();
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		char[] serialized = ATNSerializationCache.getSerializedChars(g, g.atn, Arrays.asList(g.getRuleNames()));
		return new ATNDeserializer().deserialize(serialized);
	}

	@Test
	public void testStaticLexerDfaBuilderModesActionsChannelsAndRejections() {
		// Guard rejections: null ATN, parser ATN, empty modeToStartState
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(null));
		ATN parserAtn = compileToRuntimeAtn("grammar P; s : A ; A : 'a' ;");
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(parserAtn));
		ATN emptyLexAtn = new ATN(ATNType.LEXER, 10);
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(emptyLexAtn));

		// Lexer with ALL modes ineligible (predicate escaping start state) -> null
		ATN allPredLex = compileToRuntimeAtn(
			"lexer grammar AllPredLex;\n" +
			"A : {true}? 'a' ;\n");
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(allPredLex));

		// Rich multi-mode lexer exercising:
		// - Mode 0 (eligible): keywords + ID (KIND_PLAIN_KEYWORD + START_SELF_LOOP_BASE),
		//   space+tab skip (fastSkipSpaceTabOnly), hidden channel, custom channel(2), channel(5) (>3),
		//   NL ('\n' -> START_PLAIN_LF_BASE), CR ('\r'), compound actions (pushMode + skip -> KIND_SLOW + recordActionSig),
		//   non-greedy comment ('/*' .*? '*/' -> WILDCARD / nonAsciiAllErr=false), non-ASCII range,
		//   EOF token (isEofError=false), inline semantic action (position-dependent -> EDGE_MISS),
		//   mid-rule predicate (budget.escaped -> EDGE_MISS).
		// - Mode M_BAD (ineligible): predicate at start state -> skipped mode writes byte 0!
		ATN richLex = compileToRuntimeAtn(
			"lexer grammar RichStaticLex;\n" +
			"channels { CH2, CH3, CH4, CH5 }\n" +
			"IF : 'if' ;\n" +
			"ELSE : 'else' ;\n" +
			"WHILE : 'while' ;\n" +
			"ID : [a-zA-Z_][a-zA-Z_0-9]* ;\n" +
			"NL : '\\n' ;\n" +
			"CR : '\\r' ;\n" +
			"WS_SP : [ \\t]+ -> skip ;\n" +
			"HID_EQ : '='+ -> channel(HIDDEN) ;\n" +
			"CH5_T : '~'+ -> channel(CH5) ;\n" +
			"BLOCK_CMT : '/*' .*? '*/' -> channel(CH2) ;\n" +
			"NON_ASCII : [\\u0080-\\u00FF]+ ;\n" +
			"MID_PRED : '@' {true}? 'x' ;\n" +
			"ACT_TOK : '$' { setType(ID); } ;\n" +
			"ENTER_BAD : '`' -> pushMode(M_BAD), skip ;\n" +
			"END_EOF : EOF ;\n" +
			"mode M_BAD;\n" +
			"BAD_P : {true}? 'z' -> popMode ;\n");
		List<String> richSegs = StaticLexerDfaBuilder.buildEncodedSegments(richLex);
		assertNotNull("Eligible Mode 0 must produce encoded segments even when M_BAD is skipped", richSegs);
		assertFalse(richSegs.isEmpty());

		// Multi-skip-state lexer (two distinct skip rules -> skipState = -1) + hidden channel(HIDDEN) pure self-loop
		ATN multiSkip = compileToRuntimeAtn(
			"lexer grammar MultiSkipLex;\n" +
			"SP : ' '+ -> skip ;\n" +
			"TB : '\\t'+ -> skip ;\n" +
			"HID : '#'+ -> channel(HIDDEN) ;\n" +
			"A : 'a' ;\n");
		List<String> msSegs = StaticLexerDfaBuilder.buildEncodedSegments(multiSkip);
		assertNotNull(msSegs);
		assertFalse(msSegs.isEmpty());

		// Deep fragment chain triggering MAX_CONTEXT_DEPTH escape in closure()
		StringBuilder deep = new StringBuilder("lexer grammar DeepFragLex;\nA : 'a' ;\nDEEP : F0 ;\n");
		for (int i = 0; i < 40; i++) {
			deep.append("fragment F").append(i).append(" : F").append(i + 1).append(" ;\n");
		}
		deep.append("fragment F40 : 'z' ;\n");
		ATN deepAtn = compileToRuntimeAtn(deep.toString());
		// Mode 0 start closure escapes due to deep fragment chain -> null
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(deepAtn));
	}

	@Test
	public void testStaticParserAndPrecedenceDfaBuildersAndValueObjects() {
		// Guard rejections: null ATN, lexer ATN, empty decisionToState
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(null));
		ATN lexAtn = compileToRuntimeAtn("lexer grammar PureLex; A : 'a' ;");
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(lexAtn));
		ATN emptyParser = new ATN(ATNType.PARSER, 5);
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(emptyParser));

		// Pure LL(1) grammar has no multi-step/conflict tables -> null
		ATN ll1Only = compileToRuntimeAtn("grammar PureLl1; s : 'a' | 'b' ;");
		assertNull(StaticParserDfaBuilder.buildEncodedSegments(ll1Only));

		// Complex parser exercising:
		// - non-greedy star (skipped),
		// - bounded LL(2)/LL(3) decision,
		// - exact local conflict (both alts share identical context & state: ambigLocal),
		// - SLL-only conflict dipping into outer context (ambigOuter called from two contexts),
		// - predicate decision (s0.hasPredicates / next.hasPredicates),
		// - clean multi-precedence left-recursive rule (with deduped precedence buckets),
		// - precedence rules rejected by ActionTransition / PredicateTransition / RuleTransition on epsilon envelope.
		ATN complexParser = compileToRuntimeAtn(
			"grammar ComplexStaticParser;\n" +
			"prog : ll2 | ll3 | ambigLocal | outer1 | outer2 | ng | predDec | expr | exprAct | exprPred | exprRule ;\n" +
			"ll2 : ID '=' ID | ID '(' ID ')' ;\n" +
			"ll3 : 'k' ID '=' | 'k' ID ':' | 'k' ID ';' ;\n" +
			"ambigLocal : 'x' ID | 'x' ID ;\n" +
			"outer1 : sub 'p' ;\n" +
			"outer2 : sub 'q' ;\n" +
			"sub : 'm' 'n' | 'm' 'n' ;\n" +
			"ng : '[' .*? ']' ;\n" +
			"predDec : {true}? 'u' | 'v' ;\n" +
			"expr : expr '*' expr\n" +
			"     | expr '/' expr\n" +
			"     | expr '+' expr\n" +
			"     | expr '-' expr\n" +
			"     | ID\n" +
			"     ;\n" +
			"exprAct : exprAct '*' { int x = 1; } exprAct | ID ;\n" +
			"exprPred : exprPred '+' {true}? exprPred | ID ;\n" +
			"exprRule : exprRule op exprRule | ID ;\n" +
			"op : '^' ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n");
		List<String> parserSegs = StaticParserDfaBuilder.buildEncodedSegments(complexParser);
		assertNotNull("Complex parser should encode eligible non-prec and prec decisions", parserSegs);
		assertFalse(parserSegs.isEmpty());

		// Synthetic StarLoopEntryState with Integer.MAX_VALUE precedence cutoff -> rejected cleanly
		StarLoopEntryState maxCut = new StarLoopEntryState();
		maxCut.precedenceRuleDecision = true;
		BasicState stopTarget = new BasicState();
		maxCut.addTransition(new PrecedencePredicateTransition(stopTarget, Integer.MAX_VALUE));
		assertNull(StaticPrecedenceDfaBuilder.buildPrecedenceDecision(complexParser, maxCut, 10));

		// EncodedFlatTable & TaintedState equals/hashCode behavioral contracts
		StaticParserDfaBuilder.EncodedFlatTable t1 = new StaticParserDfaBuilder.EncodedFlatTable(
			2, 2, 1, false, new byte[]{0, 1}, new short[]{-2, 2}, new short[]{-2, 2, -3, -1});
		StaticParserDfaBuilder.EncodedFlatTable t2 = new StaticParserDfaBuilder.EncodedFlatTable(
			2, 2, 1, false, new byte[]{0, 1}, new short[]{-2, 2}, new short[]{-2, 2, -3, -1});
		StaticParserDfaBuilder.EncodedFlatTable tDiff = new StaticParserDfaBuilder.EncodedFlatTable(
			2, 2, 1, true, new byte[]{0, 1}, new short[]{-2, 2}, new short[]{-2, 2, -3, -1});
		assertEquals(t1, t1);
		assertEquals(t1, t2);
		assertEquals(t1.hashCode(), t2.hashCode());
		assertNotEquals(t1, tDiff);
		assertFalse(t1.equals("not-a-table"));

		ATNConfigSet cs1 = new OrderedATNConfigSet();
		cs1.add(ATNConfig.create(complexParser.states.get(0), 1, PredictionContext.EMPTY_LOCAL));
		ATNConfigSet cs2 = new OrderedATNConfigSet();
		cs2.add(ATNConfig.create(complexParser.states.get(0), 2, PredictionContext.EMPTY_LOCAL));
		StaticParserDfaBuilder.TaintedState ts1 = new StaticParserDfaBuilder.TaintedState(cs1, cs1, false, false, false);
		StaticParserDfaBuilder.TaintedState ts1Copy = new StaticParserDfaBuilder.TaintedState(cs1, cs1, false, false, false);
		StaticParserDfaBuilder.TaintedState ts2 = new StaticParserDfaBuilder.TaintedState(cs1, cs2, true, false, false);
		assertEquals(ts1, ts1);
		assertEquals(ts1, ts1Copy);
		assertEquals(ts1.hashCode(), ts1Copy.hashCode());
		assertNotEquals(ts1, ts2);
		assertFalse(ts1.equals("not-a-state"));
	}

	@Test
	public void testStaticLexerDfaMinimizerMergesEquivalentAndPreservesMinimalStates() {
		// 1. Minimal 1-non-terminal, 1-terminal DFA -> identity remap
		int numNT1 = 1;
		int total1 = 2;
		short[] raw1 = new short[(numNT1 + 1) << 7];
		raw1[(1 << 7) | 'a'] = (short) -(2 + 1); // terminal state 2
		int[] meta1 = new int[]{0, 0, (1 << 16) | 1};
		int[] sigs1 = new int[]{0, 0, 0};
		boolean[] nonAscii1 = new boolean[]{true, true};
		StaticLexerDfaMinimizer.Result rMin = StaticLexerDfaMinimizer.minimize(
			raw1, meta1, sigs1, nonAscii1, numNT1, total1);
		assertEquals(1, rMin.numNonTerminal);
		assertEquals(2, rMin.numStates);
		assertEquals(1, rMin.stateRemap[1]);
		assertEquals(2, rMin.stateRemap[2]);

		// 2. Redundant DFA with 4 non-terminal states (states 2 & 3 equivalent, state 4 distinct)
		//    and 2 identical terminal states (5 & 6) -> collapses to 3 non-terminals + 1 terminal!
		int numNT2 = 4;
		int total2 = 6;
		short[] raw2 = new short[(numNT2 + 1) << 7];
		raw2[(1 << 7) | 'a'] = 2;
		raw2[(1 << 7) | 'b'] = 3;
		raw2[(1 << 7) | 'c'] = 4;
		raw2[(2 << 7) | 'x'] = (short) -(5 + 1); // -> terminal 5
		raw2[(3 << 7) | 'x'] = (short) -(6 + 1); // -> terminal 6 (identical meta to 5!)
		raw2[(4 << 7) | 'y'] = (short) -(5 + 1); // different transition symbol -> splits off!
		int[] meta2 = new int[]{0, 0, 0, 0, 0, (1 << 16) | 7, (1 << 16) | 7};
		int[] sigs2 = new int[total2 + 1];
		boolean[] nonAscii2 = new boolean[]{true, true, true, true, true};
		StaticLexerDfaMinimizer.Result rMerged = StaticLexerDfaMinimizer.minimize(
			raw2, meta2, sigs2, nonAscii2, numNT2, total2);
		assertEquals(3, rMerged.numNonTerminal);
		assertEquals(4, rMerged.numStates);
		assertEquals("Start state must remain ID 1", 1, rMerged.stateRemap[1]);
		assertEquals("Equivalent states 2 and 3 must share remapped ID", rMerged.stateRemap[2], rMerged.stateRemap[3]);
		assertNotEquals("Distinct state 4 must not merge with 2", rMerged.stateRemap[2], rMerged.stateRemap[4]);
		assertEquals("Identical terminals 5 and 6 must merge", rMerged.stateRemap[5], rMerged.stateRemap[6]);

		// 3. colHash collision in StaticLexerDfaMinimizer.colsEqual (L120, L378-379)
		//    3 non-terminal states + 30 distinct terminals: col 'a' = [0, -1, 1] -> h = 31^3 - 30;
		//    col 'b' = [0, 0, -30] (terminal 29 -> -(29+1) = -30) -> same colHash, colsEqual returns false!
		int numNT3 = 3;
		int total3 = numNT3 + 30;
		short[] raw3 = new short[(numNT3 + 1) << 7];
		raw3[(2 << 7) | 'a'] = -1;
		raw3[(3 << 7) | 'a'] = 1;
		raw3[(3 << 7) | 'b'] = (short) -((numNT3 + 29) + 1); // termRemap[32] = 29 -> norm = -30
		int[] meta3 = new int[total3 + 1];
		for (int t = numNT3 + 1; t <= total3; t++) {
			meta3[t] = (1 << 16) | (t - numNT3);
		}
		int[] sigs3 = new int[total3 + 1];
		boolean[] nonAscii3 = new boolean[numNT3 + 1];
		Arrays.fill(nonAscii3, true);
		StaticLexerDfaMinimizer.Result rCol = StaticLexerDfaMinimizer.minimize(
			raw3, meta3, sigs3, nonAscii3, numNT3, total3);
		assertEquals(numNT3, rCol.numNonTerminal);

		// 4. All non-terminals already distinct (numBlocks == numNonTerminal) BUT 2 identical terminals (uniqTermCount < numTerm)
		int numNT4 = 3;
		int total4 = 5;
		short[] raw4 = new short[(numNT4 + 1) << 7];
		raw4[(1 << 7) | 'a'] = (short) -(4 + 1);
		raw4[(2 << 7) | 'b'] = (short) -(5 + 1);
		raw4[(3 << 7) | 'c'] = 1;
		int[] meta4 = new int[]{0, 0, (1 << 16) | 1, (1 << 16) | 2, (1 << 16) | 9, (1 << 16) | 9};
		int[] sigs4 = new int[total4 + 1];
		boolean[] nonAscii4 = new boolean[]{true, true, true, true};
		StaticLexerDfaMinimizer.Result rTermOnly = StaticLexerDfaMinimizer.minimize(
			raw4, meta4, sigs4, nonAscii4, numNT4, total4);
		assertEquals(3, rTermOnly.numNonTerminal);
		assertEquals(4, rTermOnly.numStates);
		assertEquals(rTermOnly.stateRemap[4], rTermOnly.stateRemap[5]);

		// 5. Worklist refinement hitting cnt == bSize (no split) & both branches of smaller = newB : b
		int numNT5 = 5;
		int total5 = 5;
		short[] raw5 = new short[(numNT5 + 1) << 7];
		// Block A = {1,2,3,4} (meta=0), Block B = {5} (accept meta=1)
		// On 'a': {1} -> 5 (splits {1} from {2,3,4}); on 'b': {2,3} -> 1 (splits {2,3} from {4});
		// on 'c': {2,3} both transition to 5, hitting cnt == bSize (no split).
		raw5[(1 << 7) | 'a'] = 5;
		raw5[(2 << 7) | 'b'] = 1;
		raw5[(3 << 7) | 'b'] = 1;
		raw5[(2 << 7) | 'c'] = 5;
		raw5[(3 << 7) | 'c'] = 5;
		raw5[(4 << 7) | 'd'] = 5;
		int[] meta5 = new int[]{0, 0, 0, 0, 0, (1 << 16) | 1};
		int[] sigs5 = new int[total5 + 1];
		boolean[] nonAscii5 = new boolean[]{true, true, true, true, true, true};
		StaticLexerDfaMinimizer.Result rSplit = StaticLexerDfaMinimizer.minimize(
			raw5, meta5, sigs5, nonAscii5, numNT5, total5);
		assertEquals(4, rSplit.numNonTerminal);
		assertEquals(rSplit.stateRemap[2], rSplit.stateRemap[3]);
	}

	@Test
	public void testStaticLexerDfaBuilderFastSkipHiddenCrSealedAndV2EncoderEdges() throws Exception {
		// 1. maxTokenType > META_TYPE_MASK (65535) rejected cleanly
		ATN hugeTokLex = new ATN(ATNType.LEXER, 70000);
		hugeTokLex.modeToStartState.add(new org.antlr.v4.runtime.atn.TokensStartState());
		assertNull(StaticLexerDfaBuilder.buildEncodedSegments(hugeTokLex));

		// 2. Skip/hidden fast-path edge matrix:
		//    - skip with \r self-loop & skip with leading \r? (skipCrFree == false both sides)
		//    - hidden with \r self-loop, hidden with leading \r?, two distinct hidden rules (hiddenState = -1),
		//      hidden with channel(0) (DEFAULT_TOKEN_CHANNEL -> ch == 0),
		//      impure self-loop over mask: (' ' | '\t') ' '* -> isPureSelfLoopOverMask returns false on inMask!
		//    - SEALED_EXIT edge matrix: lfLoop, crLoop, self-loop with trailing \r? / \n? / other edge
		//    - Shared LexerActionExecutor across two distinct states (recordActionSig id != null)
		//    - Recursive/optional fragment producing merged EMPTY_FULL context in closure()
		String[] lexGrammars = {
			"lexer grammar LexSkipCr1;\nWS : [ \\t\\r]+ -> skip ;\nHID : '\\r'? [ !]+ -> channel(HIDDEN) ;\n" +
				"A : 'a'+ '\\r'? ;\nB : 'b'+ '\\n'? ;\nC : '\\n'+ ;\nD : '\\r'+ ;\n" +
				"M1 : 'x' -> more ;\nM2 : 'y' -> more ;\n",
			"lexer grammar LexSkipCr2;\nWS : '\\r'? [ \\t]+ -> skip ;\nHID : [ !\\r]+ -> channel(HIDDEN) ;\n" +
				"DEFCH : '$'+ -> channel(0) ;\nA : 'a'+ 'b'? ;\n",
			"lexer grammar LexMultiHid;\nWS : (' ' | '\\t') ' '* -> skip ;\n" +
				"H1 : '!' '!'* -> channel(HIDDEN) ;\nH2 : '#' '#'* -> channel(HIDDEN) ;\nA : 'a' ;\n",
			"lexer grammar LexImpureHid;\nHID : ('!' | '#') '!'* -> channel(HIDDEN) ;\n" +
				"F1 : 'p' FR? ;\nF2 : FR ;\nfragment FR : 'q' FR? ;\n",
			"lexer grammar LexSuppOnly;\nSUPP : '\\u{10000}'..'\\u{1000F}'+ ;\nID : [a-z]+ ;\n" +
				"BAD_STOP : (~[\\u0000-\\u0005\\u0040-\\u0046])+ ;\n" +
				"ONE_CTRL : (~[\\u0000'a''b''c''d''e'])+ ;\n" +
				"NO_CTRL_FIVE : (~['a''b''c''d''e'])+ ;\n" +
				"LF_EXCL : (~['\"'\\r])+ ;\n" +
				"CR_EXCL : (~['\"'\\n])+ ;\n"
		};
		for (String lg : lexGrammars) {
			ATN atn = compileToRuntimeAtn(lg);
			List<String> segs = StaticLexerDfaBuilder.buildEncodedSegments(atn);
			assertNotNull("Expected static lexer segments for " + lg.substring(0, 30), segs);
			assertFalse(segs.isEmpty());
		}

		// 3. Synthetic LexerChannelAction with channel > META_CHANNEL_MASK (300) -> KIND_SLOW
		ATN chOverAtn = compileToRuntimeAtn("lexer grammar ChOver; A : 'a'+ -> channel(HIDDEN) ;");
		chOverAtn.lexerActions[0] = new org.antlr.v4.runtime.atn.LexerChannelAction(300);
		assertNotNull(StaticLexerDfaBuilder.buildEncodedSegments(chOverAtn));

		// 4. StaticLexerDfaV2Encoder direct edges: rawColsEqual hash collision, null preNonAscii,
		//    populated[newS] skip on merged non-terminal states, & startTrans EF2 demotion
		int nNT = 3;
		short[] raw = new short[(nNT + 1) << 7];
		raw[(2 << 7) | 'a'] = -1;
		raw[(3 << 7) | 'a'] = 1;
		raw[(3 << 7) | 'b'] = -30;
		byte[] cClass = new byte[128];
		int[] repChar = new int[128];
		int classes = ((Integer) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticLexerDfaV2Encoder.class, "compressColumns",
			new Class<?>[]{short[].class, int.class, byte[].class, int[].class},
			raw, Integer.valueOf(nNT), cClass, repChar)).intValue();
		assertTrue("Hash-colliding columns must remain distinct classes", cClass['a'] != cClass['b'] && classes >= 3);

		// encodeModePayload with EF2 state that had START_SELF_LOOP_BASE + non-EF2 state + null preNonAscii
		int[] meta = new int[]{0, 0, (1 << 16) | 1 | (1 << 28), (1 << 16) | 2};
		long[] selfMasks = new long[(nNT + 1) << 1];
		selfMasks[2 << 1] = ~((1L << '\n') | (1L << '\r') | (1L << '"'));
		selfMasks[(2 << 1) | 1] = ~0L;
		short[] startTrans = new short[128];
		startTrans['a'] = (short) (2 + 4096); // EF2-tagged state -> demoted to 2
		startTrans['b'] = (short) (3 + 4096); // non-EF2 state -> kept
		byte[] payload = StaticLexerDfaV2Encoder.encodeModePayload(
			raw, meta, selfMasks, startTrans, nNT, nNT,
			true, false, false, -1, 0, 0L, 0L,
			true, null, new int[]{0, 1, 2, 3}, nNT);
		assertNotNull(payload);
		assertEquals(2, startTrans['a']);
		assertEquals(3 + 4096, startTrans['b']);

		// buildOptionalEf8Section with merged states (populated[newS] == true) & invalid numMinterms
		StaticLexerDfaV2Encoder.PreMinNonAscii emptyPre =
			new StaticLexerDfaV2Encoder.PreMinNonAscii(new int[0], null, new short[0], 0, false);
		assertNull(org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticLexerDfaV2Encoder.class, "buildOptionalEf8Section",
			new Class<?>[]{StaticLexerDfaV2Encoder.PreMinNonAscii.class, int[].class, int.class, int.class},
			emptyPre, new int[]{0, 1, 1}, Integer.valueOf(2), Integer.valueOf(1)));
		StaticLexerDfaV2Encoder.PreMinNonAscii mergedPre =
			new StaticLexerDfaV2Encoder.PreMinNonAscii(new int[]{0x80}, new boolean[]{false, true, true},
				new short[]{0, 1, 1}, 1, true);
		byte[] mergedEf8 = (byte[]) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticLexerDfaV2Encoder.class, "buildOptionalEf8Section",
			new Class<?>[]{StaticLexerDfaV2Encoder.PreMinNonAscii.class, int[].class, int.class, int.class},
			mergedPre, new int[]{0, 1, 1}, Integer.valueOf(2), Integer.valueOf(1));
		assertNotNull(mergedEf8);

		// extractExclusionStops edge: remCount == 0 && runLen == 1 (only bit 0 excluded -> stopCount == 1 <= 4,
		// so also test stopCount == 5 with runLen == 1 and 4 remaining bits vs 5 remaining bits)
		long desc5Rem = ((Long) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			StaticLexerDfaV2Encoder.class, "extractExclusionStops",
			new Class<?>[]{long.class, long.class},
			Long.valueOf(~(1L | (1L << 10) | (1L << 11) | (1L << 12) | (1L << 13) | (1L << 14))),
			Long.valueOf(~0L))).longValue();
		assertEquals(0L, desc5Rem);

		// StaticDfaCodeGenSupport null-segment paths (pure LL(1) parser & all-pred lexer)
		org.antlr.v4.Tool stTool = new org.antlr.v4.Tool();
		org.antlr.v4.codegen.CodegenTestSupport.installQuietListener(stTool, new java.util.ArrayList<ANTLRMessage>(), null);
		stTool.gen_static_parser_dfa = true;
		stTool.gen_static_lexer_dfa = true;
		Grammar ll1P = org.antlr.v4.codegen.CodegenTestSupport.parseAndProcess(stTool, "grammar SdfLl1; s : A | B ; A:'a'; B:'b';");
		org.antlr.v4.codegen.model.ParserFile ll1Pf = (org.antlr.v4.codegen.model.ParserFile)
			org.antlr.v4.codegen.CodegenTestSupport.createController(new org.antlr.v4.codegen.CodeGenerator(ll1P), false)
				.buildParserOutputModel(false);
		assertNull(ll1Pf.parser.staticDfaSegments);
	}
}
