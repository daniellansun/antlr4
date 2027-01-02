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
import static org.junit.Assert.assertNull;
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

		// 1. ParserATNFactory remaining lines & branches:
		//    - L334-335: getTokenType called on a lexer grammar vs parser grammar
		//    - L222: legacy ATNBuilder fallback on 2 rules (adaptor == null then adaptor != null)
		//    - L519: block(blk, null, emptyList) hits alts.size() == 0 (neither == 1 nor > 1)
		//    - L613-614 & L636: connectElements(null, h) / connectElements(h, null) & canBypassRightState null edges
		ParserATNFactory lexPaf = new ParserATNFactory(lg);
		lexPaf.setCurrentRuleName("A");
		TerminalAST litAst = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"));
		assertEquals('a', lexPaf.getTokenType(litAst));
		ATNFactory.Handle litH = lexPaf.stringLiteral(litAst);
		assertNotNull(litH);
		lexPaf.epsilon(null, litH.left);
		lexPaf.epsilon(litH.right, null);

		org.antlr.v4.tool.ast.BlockAST emptyBlk = new org.antlr.v4.tool.ast.BlockAST(
			new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		assertNotNull(lexPaf.block(emptyBlk, null, java.util.Collections.<ATNFactory.Handle>emptyList()));

		Method connectM = ParserATNFactory.class.getDeclaredMethod(
			"connectElements", ATNFactory.Handle.class, ATNFactory.Handle.class);
		connectM.setAccessible(true);
		connectM.invoke(lexPaf, null, litH);
		connectM.invoke(lexPaf, litH, null);
		connectM.invoke(lexPaf, new ATNFactory.Handle(null, new BasicState()), litH);
		connectM.invoke(lexPaf, new ATNFactory.Handle(new BasicState(), null), litH);

		// Empty BlockAST triggers DirectATNBuilder fallback -> legacy ATNBuilder.ruleBlock recovers with null Handle
		Grammar badFbG = process("grammar BadFb; r1 : 'a' ;", new ErrorQueue());
		org.antlr.v4.tool.ast.BlockAST emptyRuleBlk = new org.antlr.v4.tool.ast.BlockAST(
			new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		org.antlr.v4.tool.ast.RuleAST r1Ast = badFbG.getRule("r1").ast;
		r1Ast.setChild(r1Ast.getFirstChildWithType(ANTLRParser.BLOCK).getChildIndex(), emptyRuleBlk);
		ToolTestSupport.StdCapture cap = new ToolTestSupport.StdCapture();
		ATN badAtn;
		String badErr;
		try {
			badAtn = new ParserATNFactory(badFbG).createATN();
			badErr = cap.err();
		}
		finally {
			cap.close();
		}
		assertNotNull(badAtn);
		assertEquals(1, badAtn.ruleToStartState.length);
		assertEquals(0, badAtn.ruleToStartState[0].getNumberOfTransitions());
		assertTrue("Expected legacy ATNBuilder diagnostic on stderr: " + badErr,
			badErr.contains("mismatched tree node"));

		// 2. ATNOptimizer remaining lines (L131-132 -> a > b, b == -1, sSize == 0, v < 0) + advanceIntervalIndex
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

		// Multi-interval SetTransition covering a == -1, b == -1, a > b (L131-132), v < 0 (L147),
		// empty SetTransition (sSize == 0 -> L123 false), single-interval a == -1 / b == -1 (L116), and advanceIntervalIndex
		ATN optAtn2 = new ATN(ATNType.LEXER, 256);
		BasicBlockStartState dec2 = new BasicBlockStartState();
		BlockEndState end2 = new BlockEndState();
		BasicState b1 = new BasicState(); BasicState b2 = new BasicState();
		BasicState b3 = new BasicState(); BasicState b4 = new BasicState();
		dec2.endState = end2; end2.startState = dec2;
		for (ATNState st : new ATNState[] { dec2, end2, b1, b2, b3, b4 }) optAtn2.addState(st);
		for (ATNState arm : new ATNState[] { b1, b2, b3, b4 }) dec2.addTransition(new EpsilonTransition(arm));
		IntervalSet bigFirst = new IntervalSet();
		bigFirst.add(-5, -2);
		for (int c = 10; c <= 120; c += 4) {
			bigFirst.add(c, c + 1);
		}
		final List<Interval> customIntervals = new ArrayList<Interval>();
		customIntervals.add(Interval.of(-1, -1)); // a == -1
		customIntervals.add(Interval.of(-2, -1)); // a != -1, b == -1
		customIntervals.add(Interval.of(5, 2));   // a != -1, b != -1, a > b -> L132!
		customIntervals.add(Interval.of(-5, -2)); // overlaps bigFirst with v = -5 < 0 -> L147 false!
		customIntervals.add(Interval.of(110, 111));
		IntervalSet secondWithInvalid = new IntervalSet() {
			@Override
			public List<Interval> getIntervals() {
				return customIntervals;
			}
		};
		IntervalSet singleNegB = new IntervalSet();
		singleNegB.add(-2, -1); // sSize == 1, a != -1, b == -1 (L116!)
		b1.addTransition(new SetTransition(end2, bigFirst));
		b2.addTransition(new SetTransition(end2, secondWithInvalid));
		b3.addTransition(new SetTransition(end2, new IntervalSet())); // sSize == 0 -> L123 false!
		b4.addTransition(new SetTransition(end2, singleNegB));
		optAtn2.defineDecisionState(dec2);
		ErrorQueue optEq = new ErrorQueue();
		LexerGrammar optLg = (LexerGrammar) process("lexer grammar OptLg2; X : 'x' ;", optEq);
		ATNOptimizer.optimize(optLg, optAtn2);
		assertEquals("all 4 set arms should collapse to 1", 1, dec2.getNumberOfTransitions());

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

	@Test
	public void testIter4AutomataBranchClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. ATNPrinter L105: NotSetTransition in a lexer grammar
		LexerGrammar notSetLg = (LexerGrammar) process("lexer grammar NotPrt;\nA : ~[a-z] ;\n", eq);
		String printed = new ATNPrinter(notSetLg, notSetLg.atn.ruleToStartState[0]).asString();
		assertTrue("expected '~' in lexer ATNPrinter output: " + printed, printed.contains("~"));

		// 2. TailEpsilonRemover L107 & L109: multi-transition q, non-epsilon q, PlusLoopback/StarLoopback/Basic targets
		ATN tailAtn = new ATN(ATNType.PARSER, 8);
		BasicState p1 = new BasicState(); BasicState qMulti = new BasicState();
		BasicState p2 = new BasicState(); BasicState qAtom = new BasicState();
		BasicState p3 = new BasicState(); BasicState qPlus = new BasicState();
		BasicState p4 = new BasicState(); BasicState qStar = new BasicState();
		BasicState p5 = new BasicState(); BasicState qBasic = new BasicState();
		org.antlr.v4.runtime.atn.PlusLoopbackState plusLb = new org.antlr.v4.runtime.atn.PlusLoopbackState();
		org.antlr.v4.runtime.atn.StarLoopbackState starLb = new org.antlr.v4.runtime.atn.StarLoopbackState();
		BasicState sink = new BasicState();
		for (ATNState st : new ATNState[] { p1, qMulti, p2, qAtom, p3, qPlus, p4, qStar, p5, qBasic, plusLb, starLb, sink }) {
			tailAtn.addState(st);
		}
		p1.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(qMulti, 1));
		qMulti.addTransition(new EpsilonTransition(plusLb));
		qMulti.addTransition(new EpsilonTransition(starLb));
		p2.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(qAtom, 2));
		qAtom.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(sink, 3));
		p3.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(qPlus, 4));
		qPlus.addTransition(new EpsilonTransition(plusLb));
		p4.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(qStar, 5));
		qStar.addTransition(new EpsilonTransition(starLb));
		p5.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(qBasic, 6));
		qBasic.addTransition(new EpsilonTransition(sink));
		TailEpsilonRemover remover = new TailEpsilonRemover(tailAtn);
		for (ATNState st : new ATNState[] { p1, p2, p3, p4, p5 }) {
			remover.visitState(st);
		}
		assertEquals(plusLb, p3.transition(0).target);
		assertEquals(starLb, p4.transition(0).target);
		assertEquals(qBasic, p5.transition(0).target);

		// 3. DirectATNBuilder L122 (null lexerCommand result) & L205 (blockSet null / non-SET / empty SET via NOT)
		LexerGrammar dabLg = (LexerGrammar) process("lexer grammar DabL;\nA : 'a' -> skip ;\n", eq);
		LexerATNFactory nullCmdFactory = new LexerATNFactory(dabLg) {
			@Override
			public Handle lexerCommand(org.antlr.v4.tool.ast.GrammarAST ID) {
				return null;
			}
		};
		nullCmdFactory.setCurrentRuleName("A");
		org.antlr.v4.tool.ast.GrammarAST aBlk =
			(org.antlr.v4.tool.ast.GrammarAST) dabLg.getRule("A").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		assertNotNull(DirectATNBuilder.buildRuleBlock(nullCmdFactory, aBlk));

		org.antlr.v4.tool.ast.BlockAST badNotBlk1 = new org.antlr.v4.tool.ast.BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		org.antlr.v4.tool.ast.AltAST badNotAlt1 = new org.antlr.v4.tool.ast.AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		org.antlr.v4.tool.ast.GrammarAST notNullChild = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.NOT, "~"));
		notNullChild.addChild(new org.antlr.v4.tool.ast.GrammarAST(ANTLRParser.SET));
		notNullChild.getChildren().set(0, null);
		badNotAlt1.addChild(notNullChild);
		badNotBlk1.addChild(badNotAlt1);
		assertEquals(null, DirectATNBuilder.buildRuleBlock(nullCmdFactory, badNotBlk1));

		org.antlr.v4.tool.ast.BlockAST badNotBlk2 = new org.antlr.v4.tool.ast.BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		org.antlr.v4.tool.ast.AltAST badNotAlt2 = new org.antlr.v4.tool.ast.AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		org.antlr.v4.tool.ast.GrammarAST notNonSet = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.NOT, "~"));
		notNonSet.addChild(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		badNotAlt2.addChild(notNonSet);
		badNotBlk2.addChild(badNotAlt2);
		assertEquals(null, DirectATNBuilder.buildRuleBlock(nullCmdFactory, badNotBlk2));

		// 4. LexerATNFactory:
		//    - L107: explicit language=Java on LexerATNFactory.class (language != null && "Java".equals(language))
		//    - L124: lazy getCodegenTemplates() when language mutated to nonexistent target after construction
		//    - L320 & L352: custom template with formal arg "other" (formalArguments != null && !containsKey("arg"))
		//    - L414: set() with non-TOKEN_REF / non-STRING_LITERAL / non-RANGE / non-LEXER_CHAR_SET element
		//    - L648: charset '-' edge cases ([-a], [a-], [a--z], [a-b-c], [\p{Letter}-z])
		//    - L739: getTokenFromCharSet() when currentRule == null
		LexerGrammar javaOptLg = (LexerGrammar) process(
			"lexer grammar LexJavaOpt;\n" +
			"options { language = Java; }\n" +
			"A : [-a] | [a-] | [a--z] | [a-b-c] ;\n" +
			"B : [\\p{Letter}-z] ;\n", new ErrorQueue());
		assertNotNull(javaOptLg.atn);

		LexerGrammar lazyBadLg = (LexerGrammar) process("lexer grammar LazyBad;\nA : 'a' ;\n", new ErrorQueue());
		LexerATNFactory lazyFac = new LexerATNFactory(lazyBadLg);
		lazyFac.setCurrentRuleName("A");
		lazyFac.setCurrentOuterAlt(1);
		lazyBadLg.ast.setOption("language", new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "NoSuchLangXYZ")));
		// Unknown lexer command triggers lazy getCodegenTemplates() with target == null (L124!)
		assertNotNull(lazyFac.lexerCommand(new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "unknownCmd"))));
		// Constructing exact LexerATNFactory.class with non-Java language triggers L107 non-Java eager branch!
		LexerATNFactory nonJavaFac = new LexerATNFactory(lazyBadLg);
		assertNull(nonJavaFac.codegenTemplates);

		LexerGrammar cmdLg = (LexerGrammar) process("lexer grammar CmdTpl;\nA : 'a' ;\n", new ErrorQueue());
		LexerATNFactory cmdFac = new LexerATNFactory(cmdLg);
		cmdFac.setCurrentRuleName("A");
		cmdFac.setCurrentOuterAlt(1);
		cmdFac.codegenTemplates = new org.stringtemplate.v4.STGroupString(
			"LexerCustomCommand(other) ::= \"custom\"\n");
		org.antlr.v4.tool.ast.GrammarAST customId = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.ID, "custom"));
		org.antlr.v4.tool.ast.GrammarAST customArg = new org.antlr.v4.tool.ast.GrammarAST(new CommonToken(ANTLRParser.INT, "1"));
		assertNotNull(cmdFac.lexerCallCommand(customId, customArg));
		assertNotNull(cmdFac.lexerCommand(customId));
		assertNotNull(cmdFac.set(customId, java.util.Collections.singletonList(customId), false));
		// currentRule == null on fresh factory -> isCurrentRuleCaseInsensitive() L739 false
		assertNotNull(new LexerATNFactory(cmdLg).getSetFromCharSetLiteral(new org.antlr.v4.tool.ast.GrammarAST(
			new CommonToken(ANTLRParser.LEXER_CHAR_SET, "[a]"))));

		// 5. CaseInsensitiveRangeFolder L143 & L445
		IntervalSet foldOut = new IntervalSet();
		CaseInsensitiveRangeFolder.foldRange(0, 10, foldOut);
		CaseInsensitiveRangeFolder.foldRange(1, Character.MAX_CODE_POINT, foldOut);
		CaseInsensitiveRangeFolder.foldRange(0, Character.MAX_CODE_POINT, foldOut);
		assertTrue(foldOut.contains(0) && foldOut.contains(Character.MAX_CODE_POINT));
		IntervalSet overlapSet = new IntervalSet();
		assertFalse(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(overlapSet, '1'));
		assertFalse(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(overlapSet, 'A'));
		IntervalSet lowerOnly = IntervalSet.of('b');
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(lowerOnly, 'B'));
		IntervalSet upperOnly = IntervalSet.of('C');
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(upperOnly, 'c'));

		// 6. ATNOptimizer L116 (a == -1 single interval), L127 (mi >= mSize while si < sSize), L226 (bound < size)
		ATN optAtn3 = new ATN(ATNType.LEXER, 256);
		BasicBlockStartState dec3 = new BasicBlockStartState();
		BlockEndState end3 = new BlockEndState();
		BasicState c1 = new BasicState();
		BasicState c2 = new BasicState();
		BasicState c3 = new BasicState();
		dec3.endState = end3; end3.startState = dec3;
		for (ATNState st : new ATNState[] { dec3, end3, c1, c2, c3 }) optAtn3.addState(st);
		for (ATNState arm : new ATNState[] { c1, c2, c3 }) dec3.addTransition(new EpsilonTransition(arm));
		c1.addTransition(new SetTransition(end3, IntervalSet.of('a', 'b')));
		c2.addTransition(new SetTransition(end3, IntervalSet.of(-1, 5))); // sSize == 1, a == -1 (L116!)
		IntervalSet multiHigh = new IntervalSet();
		multiHigh.add(-1);
		multiHigh.add('x');
		multiHigh.add('z');
		c3.addTransition(new SetTransition(end3, multiHigh)); // sSize > 1 with a == -1 & mi >= mSize (L127!)
		optAtn3.defineDecisionState(dec3);
		ATNOptimizer.optimize(notSetLg, optAtn3);
		assertEquals(1, dec3.getNumberOfTransitions());

		// ATNOptimizer.advanceIntervalIndex L226 (start >= size & list.get(start).b >= target) & L228 (step > size - bound)
		Method advIdxM = ATNOptimizer.class.getDeclaredMethod(
			"advanceIntervalIndex", java.util.List.class, int.class, int.class, int.class);
		advIdxM.setAccessible(true);
		java.util.List<org.antlr.v4.runtime.misc.Interval> ivs = new java.util.ArrayList<org.antlr.v4.runtime.misc.Interval>();
		for (int i = 0; i < 10; i++) {
			ivs.add(org.antlr.v4.runtime.misc.Interval.of(i * 2, i * 2));
		}
		assertEquals(10, advIdxM.invoke(null, ivs, 10, 10, 50));
		assertEquals(0, advIdxM.invoke(null, ivs, 0, 10, 0));
		assertEquals(10, advIdxM.invoke(null, ivs, 0, 10, 100));

		// 7. ParserATNFactory L222 (adaptor != null on 2nd fallback rule) & L636 (canBypassRightState tr == null & null ends)
		Method canBypassM = ParserATNFactory.class.getDeclaredMethod(
			"canBypassRightState", ATNFactory.Handle.class, org.antlr.v4.runtime.atn.Transition.class, boolean.class);
		canBypassM.setAccessible(true);
		BasicState bs = new BasicState();
		org.antlr.v4.runtime.atn.Transition dummyTr = new EpsilonTransition(bs);
		assertEquals(Boolean.FALSE, canBypassM.invoke(null, new ATNFactory.Handle(bs, bs), null, false));
		assertEquals(Boolean.FALSE, canBypassM.invoke(null, new ATNFactory.Handle(null, bs), dummyTr, false));
		assertEquals(Boolean.FALSE, canBypassM.invoke(null, new ATNFactory.Handle(bs, null), dummyTr, false));

		// Two rules with double ELEMENT_OPTIONS trigger DirectATNBuilder fallback on both r1 and r2 while
		// legacy ATNBuilder recovers cleanly without throwing, exercising adaptor reuse on r2 (L222).
		Grammar twoFbG = process("grammar TwoFb;\nr1 : 'a' ;\nr2 : 'b' ;\n", new ErrorQueue());
		for (String rName : new String[] { "r1", "r2" }) {
			org.antlr.v4.tool.ast.GrammarAST blk =
				(org.antlr.v4.tool.ast.GrammarAST) twoFbG.getRule(rName).ast.getFirstChildWithType(ANTLRParser.BLOCK);
			org.antlr.v4.tool.ast.AltAST alt = (org.antlr.v4.tool.ast.AltAST) blk.getChild(0);
			alt.insertChild(0, new org.antlr.v4.tool.ast.GrammarAST(
				new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS")));
			alt.insertChild(0, new org.antlr.v4.tool.ast.GrammarAST(
				new CommonToken(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS")));
		}
		ParserATNFactory twoFbFac = new ParserATNFactory(twoFbG);
		assertNull(DirectATNBuilder.buildRuleBlock(
			twoFbFac, (org.antlr.v4.tool.ast.GrammarAST) twoFbG.getRule("r1").ast.getFirstChildWithType(ANTLRParser.BLOCK)));
		assertNull(DirectATNBuilder.buildRuleBlock(
			twoFbFac, (org.antlr.v4.tool.ast.GrammarAST) twoFbG.getRule("r2").ast.getFirstChildWithType(ANTLRParser.BLOCK)));
		ToolTestSupport.StdCapture fbCap = new ToolTestSupport.StdCapture();
		ATN atn;
		String fbErr;
		try {
			atn = twoFbFac.createATN();
			fbErr = fbCap.err();
		}
		finally {
			fbCap.close();
		}
		assertNotNull(atn);
		assertEquals(2, atn.ruleToStartState.length);
		assertTrue("Expected legacy ATNBuilder fallback diagnostic for both r1 and r2: " + fbErr,
			fbErr.indexOf("ELEMENT_OPTIONS") >= 0
				&& fbErr.indexOf("ELEMENT_OPTIONS") != fbErr.lastIndexOf("ELEMENT_OPTIONS"));
	}
}
