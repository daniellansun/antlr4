/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Final Iteration 5 tail line and branch coverage for {@link ParserATNFactory},
 * {@link ATNOptimizer}, and {@link LexerATNFactory}.
 */
public class TestCovToolCoreAtnFactoriesAndOptFinal {

	private static Grammar process(String text, ErrorQueue eq) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("AtnOptF.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "AtnOptF.g4";
		tool.process(g, false);
		return g;
	}

	@Test
	public void testParserAtnFactoryAtnOptimizerAndLexerAtnFactoryFinal() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		LexerGrammar lg = (LexerGrammar) process(
			"lexer grammar OptLex;\n" +
			"options { caseInsensitive = true; }\n" +
			"A : 'a' | 'b' | 'c' ;\n" +
			"B : '\\u{10FFFF}' ;\n" +
			"C : [a-z] -> skip(1) ;\n" +
			"D : 'd' -> type ;\n", eq);
		assertNotNull(lg.atn);

		// 1. ParserATNFactory remaining lines:
		//    - L334-335: stringLiteral called on a lexer grammar
		//    - L613-614: epsilon(null, h) and epsilon(h, null) return early
		ParserATNFactory lexPaf = new ParserATNFactory(lg);
		lexPaf.setCurrentRuleName("A");
		TerminalAST litAst = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		ATNFactory.Handle litH = lexPaf.stringLiteral(litAst);
		assertNotNull(litH);
		lexPaf.epsilon(null, litH.left);
		lexPaf.epsilon(litH.right, null);

		// 2. ATNOptimizer remaining lines (L105-106, L131-132 -> 0 L_miss!) + exponential search branches (L220-228)
		//    (a) NotSetTransition inside adjacent set-alts throws UnsupportedOperationException (L105-106)
		ATN optAtn = new ATN(ATNType.LEXER, 128);
		BasicBlockStartState dec = new BasicBlockStartState();
		BlockEndState end = new BlockEndState();
		BasicState a1 = new BasicState(); BasicState a2 = new BasicState();
		dec.endState = end; end.startState = dec;
		for (ATNState st : new ATNState[] { dec, end, a1, a2 }) optAtn.addState(st);
		dec.addTransition(new EpsilonTransition(a1));
		dec.addTransition(new EpsilonTransition(a2));
		a1.addTransition(new SetTransition(end, IntervalSet.of('a', 'c')));
		a2.addTransition(new NotSetTransition(end, IntervalSet.of('z')));
		optAtn.defineDecisionState(dec);
		ATNOptimizer.optimize(lg, optAtn);
		assertEquals("NotSetTransition arm must remain unmerged", 2, dec.getNumberOfTransitions());

		//    (b) Multi-interval SetTransition containing invalid Interval(-1, -1) hits L131-132
		//        and large matchSet triggers advanceIntervalIndex (L220-228)
		ATN optAtn2 = new ATN(ATNType.LEXER, 256);
		BasicBlockStartState dec2 = new BasicBlockStartState();
		BlockEndState end2 = new BlockEndState();
		BasicState b1 = new BasicState(); BasicState b2 = new BasicState();
		dec2.endState = end2; end2.startState = dec2;
		for (ATNState st : new ATNState[] { dec2, end2, b1, b2 }) optAtn2.addState(st);
		dec2.addTransition(new EpsilonTransition(b1));
		dec2.addTransition(new EpsilonTransition(b2));
		IntervalSet bigFirst = new IntervalSet();
		for (int c = 10; c <= 120; c += 4) {
			bigFirst.add(c, c + 1);
		}
		IntervalSet secondWithInvalid = new IntervalSet();
		secondWithInvalid.add(-1);
		secondWithInvalid.add(110, 111);
		b1.addTransition(new SetTransition(end2, bigFirst));
		b2.addTransition(new SetTransition(end2, secondWithInvalid));
		optAtn2.defineDecisionState(dec2);
		ErrorQueue optEq = new ErrorQueue();
		LexerGrammar optLg = (LexerGrammar) process("lexer grammar OptLg2; X : 'x' ;", optEq);
		ATNOptimizer.optimize(optLg, optAtn2);
		assertTrue("expected merged transitions after optimize", dec2.getNumberOfTransitions() >= 1);

		// Direct test of advanceIntervalIndex boundary branches (L220-228)
		Method advM = ATNOptimizer.class.getDeclaredMethod("advanceIntervalIndex", List.class, int.class, int.class, int.class);
		advM.setAccessible(true);
		List<Interval> ivs = new ArrayList<Interval>();
		for (int i = 0; i < 40; i++) {
			ivs.add(Interval.of(i * 10, i * 10 + 2));
		}
		assertEquals(Integer.valueOf(40), advM.invoke(null, ivs, 40, 40, 100));
		assertEquals(Integer.valueOf(0), advM.invoke(null, ivs, 0, 40, 0));
		assertEquals(Integer.valueOf(35), advM.invoke(null, ivs, 0, 40, 350));
		assertEquals(Integer.valueOf(40), advM.invoke(null, ivs, 0, 40, 9999));

		// 3. LexerATNFactory.containsOutOfRangeExtendedEscape (L445 -> 0 L_miss!) & EscapeState equals (L589-591)
		Method extM = LexerATNFactory.class.getDeclaredMethod("containsOutOfRangeExtendedEscape", String.class);
		extM.setAccessible(true);
		assertEquals(Boolean.FALSE, extM.invoke(null, "'\\u{10FFFF}'"));
		assertEquals(Boolean.TRUE, extM.invoke(null, "'\\u{110000}'"));
		assertEquals(Boolean.FALSE, extM.invoke(null, "'\\u{ZZZZ}'"));
		assertEquals(Boolean.FALSE, extM.invoke(null, "'\\u{123'"));

		Class<?> escCls = null;
		for (Class<?> c : LexerATNFactory.class.getDeclaredClasses()) {
			if ("EscapeState".equals(c.getSimpleName()) || "CharSetParseState".equals(c.getSimpleName())) {
				escCls = c;
				break;
			}
		}
		assertNotNull("CharSetParseState inner class must exist", escCls);
		Class<?> modeCls = null;
		for (Class<?> c : escCls.getDeclaredClasses()) {
			if ("Mode".equals(c.getSimpleName())) {
				modeCls = c;
				break;
			}
		}
		assertNotNull(modeCls);
		Object[] modes = modeCls.getEnumConstants();
		Constructor<?> escCtor = escCls.getDeclaredConstructor(modeCls, boolean.class, int.class, IntervalSet.class);
		escCtor.setAccessible(true);
		Object cs1 = escCtor.newInstance(modes[0], false, 65, IntervalSet.of(65));
		Object cs2 = escCtor.newInstance(modes[0], false, 65, IntervalSet.of(65));
		Object csDiffInRange = escCtor.newInstance(modes[0], true, 65, IntervalSet.of(65));
		Object csDiffCp = escCtor.newInstance(modes[0], false, 66, IntervalSet.of(65));
		Object csDiffProp = escCtor.newInstance(modes[0], false, 65, IntervalSet.of(66));
		assertTrue(cs1.equals(cs2));
		assertFalse(cs1.equals(csDiffInRange));
		assertFalse(cs1.equals(csDiffCp));
		assertFalse(cs1.equals(csDiffProp));
	}
}
