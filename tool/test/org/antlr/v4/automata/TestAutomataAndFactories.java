/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroupString;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.node;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.term;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link CaseInsensitiveRangeFolder},
 * {@link LexerATNFactory}, {@link ParserATNFactory}, {@link DirectATNBuilder},
 * {@link ATNOptimizer}, {@link ATNPrinter}, {@link ATNVisitor}, and
 * {@link TailEpsilonRemover}.
 */
public class TestAutomataAndFactories {

	private static final class NullableChildAST extends GrammarAST {
		private final Tree[] children;

		NullableChildAST(int type, Tree... children) {
			super(new CommonToken(type, ANTLRParser.tokenNames[type]));
			this.children = children;
		}

		@Override public int getChildCount() { return children.length; }
		@Override public Tree getChild(int i) { return children[i]; }
	}

	private static final class NullableChildBlockAST extends BlockAST {
		private final Tree[] children;

		NullableChildBlockAST(Tree... children) {
			super(ANTLRParser.BLOCK);
			this.children = children;
		}

		@Override public int getChildCount() { return children.length; }
		@Override public Tree getChild(int i) { return children[i]; }
	}

	private static BlockAST blockOf(GrammarAST elem) {
		BlockAST blk = new BlockAST(ANTLRParser.BLOCK);
		AltAST alt = new AltAST(ANTLRParser.ALT);
		alt.addChild(elem);
		blk.addChild(alt);
		return blk;
	}

	private static boolean hasMsg(List<ANTLRMessage> msgs, ErrorType type) {
		for (ANTLRMessage m : msgs) {
			if (m.getErrorType() == type) {
				return true;
			}
		}
		return false;
	}

	@Test
	public void testCaseInsensitiveRangeFolderAndLexerATNFactory() throws Exception {
		// 1. CaseInsensitiveRangeFolder edge cases
		IntervalSet s = new IntervalSet();
		CaseInsensitiveRangeFolder.foldRange('z', 'a', s);
		assertTrue(s.isNil());
		CaseInsensitiveRangeFolder.foldRange(0, Character.MAX_CODE_POINT, s);
		assertTrue(s.contains(0) && s.contains(Character.MAX_CODE_POINT));
		IntervalSet pua = new IntervalSet();
		CaseInsensitiveRangeFolder.foldRange(0xD800, 0xF8FF, pua);
		assertEquals(0xD800, pua.getMinElement());
		assertEquals(0xF8FF, pua.getMaxElement());

		IntervalSet cpSet = new IntervalSet();
		for (int cp : new int[] { 'A', 'b', '5', 0x01C5 }) {
			CaseInsensitiveRangeFolder.foldCodePoint(cp, cpSet);
		}
		assertTrue(cpSet.contains('a') && cpSet.contains('B') && cpSet.contains('5') && cpSet.contains(0x01C4) && cpSet.contains(0x01C6));
		assertNull(CaseInsensitiveRangeFolder.findUnimpliedCharacters('z', 'a'));
		assertNull(CaseInsensitiveRangeFolder.findUnimpliedCharacters('a', 'a'));
		String trunc = CaseInsensitiveRangeFolder.findUnimpliedCharacters('A', 0x0259);
		assertNotNull(trunc);
		assertTrue(trunc.endsWith("..."));
		assertEquals(-1, CaseInsensitiveRangeFolder.firstOverlapCodePoint(cpSet, 10, 5));
		assertEquals(-1, CaseInsensitiveRangeFolder.firstOverlapCodePoint(null, 1, 10));
		assertEquals(-1, CaseInsensitiveRangeFolder.firstOverlapCodePoint(new IntervalSet(), 1, 10));

		IntervalSet col = new IntervalSet();
		assertFalse(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col, 'a'));
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col, 'A'));
		IntervalSet col2 = IntervalSet.of('b');
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col2, 'B'));
		IntervalSet col3 = IntervalSet.of('C');
		assertTrue(CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(col3, 'c'));

		// 2. LexerATNFactory: caseInsensitive ranges, unknown mode/token/channel, empty action, bad literals/ranges, commands, target templates
		ErrorQueue eq = new ErrorQueue();
		LexerGrammar lg = new LexerGrammar(
			"lexer grammar LexFactCov;\noptions { caseInsensitive = true; }\n" +
			"R1 : 'a'..'z' ;\nR2 : ('a'..'f' | 'A'..'C') ;\n" +
			"R3 : 'x' -> pushMode(NO_SUCH_MODE) ;\nR4 : 'y' -> mode(NO_SUCH_MODE2) ;\n" +
			"R5 : 'z' -> type(NO_SUCH_TOK) ;\nR6 : 'w' -> channel(NO_SUCH_CH) ;\n", eq);
		assertNotNull(lg.atn);
		assertTrue(hasMsg(eq.warnings, ErrorType.CHARACTERS_COLLISION_IN_SET));
		assertTrue(hasMsg(eq.warnings, ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME)
			|| hasMsg(eq.errors, ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME));

		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("R1");
		lf.setCurrentOuterAlt(1);
		assertNotNull(lf.action("   ").left);
		GrammarAST leftAst = node(ANTLRParser.STRING_LITERAL, "'\\u{110000}'");
		GrammarAST rightAst = node(ANTLRParser.STRING_LITERAL, "'z'");
		assertFalse(lf.checkRange(leftAst, rightAst, 0x110000, 'z'));
		assertFalse(lf.checkRange(leftAst, rightAst, 'a', 0x110000));
		ATNFactory.Handle emptyLit = lf.stringLiteral(term(ANTLRParser.STRING_LITERAL, "''"));
		assertSame(emptyLit.left, emptyLit.right);
		for (String badLit : new String[] { "'\\u{41}\\q'", "'\\u{41'", "'\\u{zzzz}\\q'" }) {
			ATNFactory.Handle h = lf.stringLiteral(term(ANTLRParser.STRING_LITERAL, badLit));
			assertSame(h.left, h.right);
		}
		ATNFactory.Handle badRng = lf.range(term(ANTLRParser.STRING_LITERAL, "'aa'"), term(ANTLRParser.STRING_LITERAL, "'b'"));
		assertSame(badRng.left, badRng.right);
		assertNotNull(lf.set(new GrammarAST(ANTLRParser.SET), Collections.<GrammarAST>singletonList(term(ANTLRParser.STRING_LITERAL, "'aa'")), false).left);

		int errsBeforeSet = eq.errors.size();
		lf.set(new GrammarAST(ANTLRParser.SET), Collections.<GrammarAST>singletonList(term(ANTLRParser.TOKEN_REF, "R1")), false);
		assertTrue(eq.errors.size() > errsBeforeSet);
		assertEquals(ErrorType.UNSUPPORTED_REFERENCE_IN_LEXER_SET, eq.errors.get(eq.errors.size() - 1).getErrorType());

		GrammarAST nullArg = new GrammarAST(new CommonToken(ANTLRParser.ID, (String) null));
		assertNotNull(lf.lexerCallCommand(node(ANTLRParser.ID, "mode"), nullArg));
		assertNotNull(lf.lexerCallCommand(node(ANTLRParser.ID, "type"), nullArg));
		assertNotNull(lf.lexerCallCommand(node(ANTLRParser.ID, "channel"), nullArg));

		LexerATNFactory customLf = new LexerATNFactory(lg) { };
		customLf.codegenTemplates = new STGroupString(
			"LexerCustomCmdCommand() ::= \"doCustom();\"\nLexerNeedArgCmdCommand(arg) ::= \"needArg(<arg>);\"\n");
		customLf.createATN();
		customLf.setCurrentRuleName("R1");
		customLf.setCurrentOuterAlt(1);
		assertNotNull(customLf.lexerCommand(node(ANTLRParser.ID, "customCmd")));
		int eb = eq.errors.size();
		assertNotNull(customLf.lexerCallCommand(node(ANTLRParser.ID, "customCmd"), node(ANTLRParser.ID, "x")));
		assertNotNull(customLf.lexerCommand(node(ANTLRParser.ID, "needArgCmd")));
		assertTrue(eq.errors.size() >= eb + 2);

		LexerATNFactory nullTplLf = new LexerATNFactory(lg) { };
		nullTplLf.codegenTemplates = null;
		nullTplLf.createATN();
		nullTplLf.setCurrentRuleName("R1");
		nullTplLf.setCurrentOuterAlt(1);
		assertNotNull(nullTplLf.lexerCommand(node(ANTLRParser.ID, "noSuchCmd")));

		// Non-Java language + command arg mismatches + unknown target + inverted/bad lexer charsets + abstract grammar name
		ErrorQueue pyEq = new ErrorQueue();
		LexerGrammar lgPy = new LexerGrammar(
			"lexer grammar LexPy;\noptions { language = Python3; }\n" +
			"A : 'a' -> skip(1) ;\nB : 'b' -> more(1) ;\nC : 'c' -> mode ;\nD : 'd' -> channel ;\n" +
			"E : [-a-z\\p{Lu}-0-9-] ;\n", pyEq);
		assertNotNull(lgPy.atn);
		assertFalse(pyEq.errors.isEmpty());

		LexerGrammar lgUnk = new LexerGrammar("lexer grammar LexUnk;\noptions { language = MissingLangXYZ; }\nA : 'a' ;\n", SILENT);
		LexerATNFactory lfUnk = new LexerATNFactory(lgUnk);
		lfUnk.createATN();
		lfUnk.setCurrentRuleName("A");
		lfUnk.setCurrentOuterAlt(1);
		assertNotNull(lfUnk.lexerCommand(node(ANTLRParser.ID, "customCmd")));

		for (String badLex : new String[] {
			"lexer grammar L; A:'z'..'a';", "lexer grammar L; A:['aa'];",
			"lexer grammar L; A:[\\u{110000}];", "lexer grammar L; A:[\\u{xyz}];"
		}) {
			assertNotNull(new LexerGrammar(badLex, SILENT).atn);
		}
		Grammar absG = new Grammar("grammar T;\noptions { abstract=true; }\ns:A;\nA:'a';", SILENT);
		absG.name = "T";
		assertTrue(absG.isAbstract());
		assertEquals("AbstractTParser", absG.getRecognizerName());

		Method esc = LexerATNFactory.class.getDeclaredMethod("containsOutOfRangeExtendedEscape", String.class);
		esc.setAccessible(true);
		assertFalse((Boolean) esc.invoke(null, "[\\u{xyz}]"));
		assertTrue((Boolean) esc.invoke(null, "[\\u{110000}]"));
		assertFalse((Boolean) esc.invoke(null, "[\\u{41}]"));
		assertFalse((Boolean) esc.invoke(null, "[\\u{41"));
	}

	@Test
	public void testParserATNFactoryOptimizerPrinterVisitorAndTailRemover() throws Exception {
		// Handle & BlankActionSplitterListener basics
		ATNState left = new BasicState();
		ATNState right = new BasicState();
		ATNFactory.Handle handle = new ATNFactory.Handle(left, right);
		assertEquals(left, handle.left);
		assertEquals(right, handle.right);
		assertNotNull(handle.toString());
		BlankActionSplitterListener blank = new BlankActionSplitterListener();
		blank.attr("e", new CommonToken(1, "x"));
		blank.qualifiedAttr("e", new CommonToken(1, "x"), new CommonToken(2, "y"));
		blank.nonLocalAttr("e", new CommonToken(1, "x"), new CommonToken(2, "y"));
		blank.setAttr("e", new CommonToken(1, "x"), new CommonToken(2, "y"));
		blank.setNonLocalAttr("e", new CommonToken(1, "x"), new CommonToken(2, "y"), new CommonToken(3, "z"));
		blank.text("t");

		// Legacy ATNBuilder fallback in ParserATNFactory._createATN when extra unexpected child is injected
		Grammar gFall = new Grammar("grammar PFactFall; r : 'a' ;", SILENT);
		GrammarAST fallBlk = (GrammarAST) gFall.getRule("r").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		fallBlk.addChild(node(ANTLRParser.INT, "99"));
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			assertNotNull(new ParserATNFactory(gFall).createATN());
			assertNotNull(std.err());
		}

		Grammar g = new Grammar("grammar PFactCov; r : 'a' | 'b' ;", SILENT);
		assertNotNull(new ParserATNFactory(g) { @Override protected boolean trackEpsilonClosureBlocks() { return true; } }.createATN());
		assertNotNull(new ParserATNFactory(new LexerGrammar("lexer grammar L2; A : 'a' 'x' | 'b' 'y' ;", SILENT)).createATN());

		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);
		assertNotNull(pf.newState());
		assertNull(pf.ruleRef(node(ANTLRParser.RULE_REF, "doesNotExist")));
		ATNFactory.Handle h1 = pf.epsilon(new GrammarAST(ANTLRParser.EPSILON));
		ATNFactory.Handle h2 = pf.epsilon(new GrammarAST(ANTLRParser.EPSILON));
		assertNotNull(pf.alt(Arrays.asList(h1, null, h2)));
		assertNull(pf.block(new BlockAST(ANTLRParser.BLOCK), node(ANTLRParser.ID, "badEbnf"), Arrays.asList(h1, h2)));
		assertNotNull(pf.elemList(Arrays.asList(h1, new ATNFactory.Handle(null, pf.newState()), new ATNFactory.Handle(pf.newState(), null), h2)));
		ATNState byL = pf.newState();
		ATNState byR = pf.newState();
		byL.addTransition(new AtomTransition(byR, 1));
		assertNotNull(pf.elemList(Arrays.asList(new ATNFactory.Handle(byL, byR), new ATNFactory.Handle(null, pf.newState()))));

		BasicState nonEpsSrc = new BasicState();
		BasicState nonEpsDst = new BasicState();
		nonEpsSrc.addTransition(new AtomTransition(nonEpsDst, 1));
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			pf.epsilon(nonEpsSrc, nonEpsDst, false);
			assertNotNull(std.err());
		}
		assertEquals(2, nonEpsSrc.getNumberOfTransitions());

		// Optional block with 2 bypass transitions throws UnsupportedOperationException
		BasicBlockStartState badOptStart = new BasicBlockStartState();
		BlockEndState badOptEnd = new BlockEndState();
		badOptStart.endState = badOptEnd;
		badOptStart.addTransition(new EpsilonTransition(badOptEnd));
		badOptStart.addTransition(new EpsilonTransition(badOptEnd));
		ParserATNFactory badOptPf = new ParserATNFactory(g);
		badOptPf.atn.addState(badOptStart);
		badOptPf.atn.addState(badOptEnd);
		badOptPf.atn.defineDecisionState(badOptStart);
		badOptPf.preventEpsilonOptionalBlocks.add(Tuple.create(g.getRule("r"), (ATNState) badOptStart, (ATNState) badOptEnd));
		try {
			badOptPf.createATN();
			fail();
		}
		catch (UnsupportedOperationException expected) { assertTrue(expected.getMessage().contains("bypass")); }

		// blockHasWildcardAlt branches
		BlockAST wcBlk1 = new BlockAST(ANTLRParser.BLOCK);
		wcBlk1.addChild(node(ANTLRParser.ID, "notAlt"));
		AltAST twoNonOpts = new AltAST(ANTLRParser.ALT);
		twoNonOpts.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		twoNonOpts.addChild(node(ANTLRParser.WILDCARD, "."));
		wcBlk1.addChild(twoNonOpts);
		assertFalse(ParserATNFactory.blockHasWildcardAlt(wcBlk1));
		BlockAST wcBlk2 = new BlockAST(ANTLRParser.BLOCK);
		AltAST optsWc = new AltAST(ANTLRParser.ALT);
		optsWc.addChild(new GrammarAST(ANTLRParser.ELEMENT_OPTIONS));
		optsWc.addChild(node(ANTLRParser.WILDCARD, "."));
		wcBlk2.addChild(optsWc);
		assertTrue(ParserATNFactory.blockHasWildcardAlt(wcBlk2));

		// ATNOptimizer synthetic lexer ATN: non-epsilon transition, duplicate single-char collapse, galloping advanceIntervalIndex, EOF, NotSetTransition
		LexerGrammar lgOpt = new LexerGrammar("lexer grammar LOpt; A : 'a' ;", SILENT);
		ATN optAtn = new ATN(ATNType.LEXER, 10);
		RuleStartState rs = new RuleStartState();
		rs.ruleIndex = 0;
		RuleStopState rstop = new RuleStopState();
		rstop.ruleIndex = 0;
		rs.stopState = rstop;
		BasicBlockStartState dec1 = new BasicBlockStartState();
		dec1.ruleIndex = 0;
		BlockEndState bend1 = new BlockEndState();
		bend1.ruleIndex = 0;
		dec1.endState = bend1;
		BasicBlockStartState dec2 = new BasicBlockStartState();
		dec2.ruleIndex = 0;
		BlockEndState bend2 = new BlockEndState();
		bend2.ruleIndex = 0;
		dec2.endState = bend2;
		optAtn.addState(rs);
		optAtn.addState(rstop);
		optAtn.addState(dec1);
		optAtn.addState(bend1);
		optAtn.addState(dec2);
		optAtn.addState(bend2);
		optAtn.defineDecisionState(dec1);
		optAtn.defineDecisionState(dec2);
		optAtn.ruleToStartState = new RuleStartState[] { rs };
		optAtn.ruleToStopState = new RuleStopState[] { rstop };

		BasicState a1 = new BasicState();
		a1.ruleIndex = 0;
		optAtn.addState(a1);
		a1.addTransition(new AtomTransition(bend1, 'a'));
		BasicState a2 = new BasicState();
		a2.ruleIndex = 0;
		optAtn.addState(a2);
		a2.addTransition(new AtomTransition(bend1, 'a'));
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			dec1.addTransition(new AtomTransition(bend1, 'z'));
			dec1.addTransition(new EpsilonTransition(a1));
			dec1.addTransition(new EpsilonTransition(a2));
			assertNotNull(std.err());
		}

		IntervalSet many = new IntervalSet();
		for (int i = 0; i < 40; i++) {
			many.add(10 + i * 4, 11 + i * 4);
		}
		BasicState sMany = new BasicState();
		sMany.ruleIndex = 0;
		optAtn.addState(sMany);
		sMany.addTransition(new SetTransition(bend2, many));
		IntervalSet nearStart = new IntervalSet();
		nearStart.add(14, 15);
		nearStart.add(150, 151);
		nearStart.add(999, 1000);
		BasicState sNear = new BasicState();
		sNear.ruleIndex = 0;
		optAtn.addState(sNear);
		sNear.addTransition(new SetTransition(bend2, nearStart));
		IntervalSet tailPair = new IntervalSet();
		tailPair.add(10 + 38 * 4, 11 + 38 * 4);
		tailPair.add(500, 501);
		BasicState sTail = new BasicState();
		sTail.ruleIndex = 0;
		optAtn.addState(sTail);
		sTail.addTransition(new SetTransition(bend2, tailPair));
		IntervalSet withEof = new IntervalSet();
		withEof.add(-1);
		withEof.add(600, 601);
		BasicState sEof = new BasicState();
		sEof.ruleIndex = 0;
		optAtn.addState(sEof);
		sEof.addTransition(new SetTransition(bend2, withEof));
		BasicState sNot = new BasicState();
		sNot.ruleIndex = 0;
		optAtn.addState(sNot);
		sNot.addTransition(new NotSetTransition(bend2, IntervalSet.of('a', 'b')));
		dec2.addTransition(new EpsilonTransition(sMany));
		dec2.addTransition(new EpsilonTransition(sNear));
		dec2.addTransition(new EpsilonTransition(sTail));
		dec2.addTransition(new EpsilonTransition(sEof));
		dec2.addTransition(new EpsilonTransition(sNot));
		rs.addTransition(new EpsilonTransition(dec1));
		bend1.addTransition(new EpsilonTransition(dec2));
		bend2.addTransition(new EpsilonTransition(rstop));
		ATNOptimizer.optimize(lgOpt, optAtn);
		new TailEpsilonRemover(optAtn).visit(rs);
		assertTrue(optAtn.states.size() > 0);

		// ATNPrinter & ATNVisitor
		assertNull(new ATNPrinter(g, null).asString());
		BasicState pStart = new BasicState();
		pStart.stateNumber = 1;
		BasicState pMid = new BasicState();
		pMid.stateNumber = 2;
		BasicState pEnd = new BasicState();
		pEnd.stateNumber = 3;
		pStart.addTransition(new NotSetTransition(pMid, IntervalSet.of(1)));
		pMid.addTransition(new SetTransition(pEnd, IntervalSet.of(1)));
		assertTrue(new ATNPrinter(g, pStart).asString().contains("~"));
		final int[] visited = { 0 };
		new ATNVisitor() {
			@Override public void visitState(ATNState state) { visited[0]++; }
		}
		.visit(pStart);
		assertEquals(3, visited[0]);
	}

	@Test
	public void testDirectATNBuilderValidShapesAndNullGuards() throws Exception {
		Grammar g = new Grammar("grammar DirectAtn;\nr : ID | 'a' ;\nID : [a-z]+ ;\n", SILENT);
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");

		LexerGrammar lg = new LexerGrammar("lexer grammar DirectLexAtn;\nchannels { CH1 }\nA : 'a'..'z' ;\n", SILENT);
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");

		// Valid shapes: ruleBlock OPTIONS, DOT(STRING/TOKEN/RULE), subrule OPTIONS + EPSILON, LEXER_ALT_ACTION commands
		BlockAST rb = new BlockAST(ANTLRParser.BLOCK);
		rb.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		AltAST alt = new AltAST(ANTLRParser.ALT);
		alt.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS"));
		for (GrammarAST dotChild : new GrammarAST[] {
			term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.TOKEN_REF, "ID"), new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"))
		}) {
			GrammarAST dot = node(ANTLRParser.DOT, ".");
			dot.addChild(node(ANTLRParser.ID, "G"));
			dot.addChild(dotChild);
			alt.addChild(dot);
		}
		BlockAST sub = new BlockAST(ANTLRParser.BLOCK);
		sub.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		AltAST subAlt = new AltAST(ANTLRParser.ALT);
		subAlt.addChild(node(ANTLRParser.EPSILON, "EPSILON"));
		sub.addChild(subAlt);
		alt.addChild(sub);
		rb.addChild(alt);
		ATNFactory.Handle h = DirectATNBuilder.buildRuleBlock(pf, rb);
		assertNotNull(h);
		assertNotNull(h.left);

		BlockAST lexBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST laa = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		AltAST inner = new AltAST(ANTLRParser.ALT);
		inner.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		laa.addChild(inner);
		laa.addChild(node(ANTLRParser.ID, "unknownCommandName"));
		laa.addChild(node(ANTLRParser.ID, "skip"));
		GrammarAST callInt = node(ANTLRParser.LEXER_ACTION_CALL, "LEXER_ACTION_CALL");
		callInt.addChild(node(ANTLRParser.ID, "channel"));
		callInt.addChild(node(ANTLRParser.INT, "2"));
		laa.addChild(callInt);
		GrammarAST callId = node(ANTLRParser.LEXER_ACTION_CALL, "LEXER_ACTION_CALL");
		callId.addChild(node(ANTLRParser.ID, "channel"));
		callId.addChild(node(ANTLRParser.ID, "CH1"));
		laa.addChild(callId);
		lexBlk.addChild(laa);
		assertNotNull(DirectATNBuilder.buildRuleBlock(lf, lexBlk));

		// Valid ActionAST & PredAST
		assertNotNull(DirectATNBuilder.buildRuleBlock(pf, blockOf(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")))));
		PredAST realPred = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		pf.g.sempreds.put(realPred, 0);
		assertNotNull(DirectATNBuilder.buildRuleBlock(pf, blockOf(realPred)));

		// All malformed-AST null fallback guards
		BlockAST optsOnly = new BlockAST(ANTLRParser.BLOCK);
		optsOnly.addChild(node(ANTLRParser.OPTIONS, "OPTIONS"));
		BlockAST badAltType = new BlockAST(ANTLRParser.BLOCK);
		badAltType.addChild(node(ANTLRParser.ID, "notAlt"));
		BlockAST emptyAltBlk = new BlockAST(ANTLRParser.BLOCK);
		emptyAltBlk.addChild(new AltAST(ANTLRParser.ALT));
		BlockAST optsOnlyAltBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST optsOnlyAlt = new AltAST(ANTLRParser.ALT);
		optsOnlyAlt.addChild(node(ANTLRParser.ELEMENT_OPTIONS, "EO"));
		optsOnlyAltBlk.addChild(optsOnlyAlt);
		BlockAST laaShortBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST laaShort = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
		laaShort.addChild(new AltAST(ANTLRParser.ALT));
		laaShortBlk.addChild(laaShort);
		AltAST goodAlt = new AltAST(ANTLRParser.ALT);
		goodAlt.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		GrammarAST optBad = node(ANTLRParser.OPTIONAL, "?");
		optBad.addChild(new BlockAST(ANTLRParser.ID));
		GrammarAST notBad = node(ANTLRParser.NOT, "~");
		notBad.addChild(node(ANTLRParser.ID, "x"));

		GrammarAST[] badBlocks = {
			node(ANTLRParser.BLOCK, "BLOCK"), new BlockAST(ANTLRParser.ID), new BlockAST(ANTLRParser.BLOCK),
			optsOnly, blockOf(node(ANTLRParser.BLOCK, "BLOCK")), blockOf(optBad), blockOf(new BlockAST(ANTLRParser.BLOCK)),
			new NullableChildBlockAST(goodAlt, null), badAltType, emptyAltBlk, optsOnlyAltBlk, laaShortBlk,
			new NullableChildBlockAST(new NullableChildAST(ANTLRParser.LEXER_ALT_ACTION, goodAlt, null)),
			new NullableChildBlockAST(new NullableChildAST(ANTLRParser.ALT, term(ANTLRParser.TOKEN_REF, "ID"), null)),
			blockOf(notBad)
		};
		for (GrammarAST bb : badBlocks) {
			assertNull(DirectATNBuilder.buildRuleBlock(pf, bb));
		}

		GrammarAST[] badCmds = {
			node(ANTLRParser.LEXER_ACTION_CALL, "call"),
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, null, node(ANTLRParser.ID, "x")),
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.INT, "1"), node(ANTLRParser.ID, "x")),
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.ID, "x"), null),
			new NullableChildAST(ANTLRParser.LEXER_ACTION_CALL, node(ANTLRParser.ID, "x"), node(ANTLRParser.COLON, ":")),
			new NullableChildAST(ANTLRParser.ID, node(ANTLRParser.ID, "childOfId")),
			node(ANTLRParser.INT, "9")
		};
		for (GrammarAST bc : badCmds) {
			BlockAST b = new BlockAST(ANTLRParser.BLOCK);
			AltAST badLaa = new AltAST(ANTLRParser.LEXER_ALT_ACTION);
			badLaa.addChild(goodAlt.dupTree());
			badLaa.addChild(bc);
			b.addChild(badLaa);
			assertNull(DirectATNBuilder.buildRuleBlock(pf, b));
		}

		GrammarAST[] badElems = {
			node(ANTLRParser.ASSIGN, "="), node(ANTLRParser.PLUS_ASSIGN, "+="), node(ANTLRParser.ACTION, "{}"),
			node(ANTLRParser.SEMPRED, "{p}?"), node(ANTLRParser.NOT, "~"), node(ANTLRParser.OPTIONAL, "?"),
			node(ANTLRParser.SET, "SET"), new NullableChildAST(ANTLRParser.SET, (Tree) null),
			new NullableChildAST(ANTLRParser.SET, node(ANTLRParser.INT, "1")), node(ANTLRParser.RANGE, ".."),
			node(ANTLRParser.DOT, "."), new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), null),
			new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), node(ANTLRParser.STRING_LITERAL, "'a'")),
			new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), node(ANTLRParser.TOKEN_REF, "ID")),
			new NullableChildAST(ANTLRParser.DOT, node(ANTLRParser.ID, "G"), node(ANTLRParser.INT, "1")),
			node(ANTLRParser.STRING_LITERAL, "'a'"), node(ANTLRParser.TOKEN_REF, "ID"), node(ANTLRParser.INT, "1")
		};
		for (GrammarAST be : badElems) {
			assertNull(DirectATNBuilder.buildRuleBlock(pf, blockOf(be)));
		}
	}

	@Test
	public void testCaseInsensitiveCodePointFoldingAndLexerActionEdgeCases() throws Exception {
		LexerGrammar ci = new LexerGrammar(
			"lexer grammar CiCodePoints;\noptions { caseInsensitive = true; }\n" +
			"UP : 'H' ;\nLO : 'a' ;\nDIG : '1' ;\n",
			org.antlr.v4.parse.ScriptedTreeTestSupport.SILENT);
		ci.tool.process(ci, false);
		assertNotNull(ci.atn);

		ErrorQueue eq = new ErrorQueue();
		LexerGrammar badEsc = new LexerGrammar("lexer grammar BadEsc;\nA : '\\u{110000}' ;\n", eq);
		badEsc.tool.process(badEsc, false);
		assertFalse(eq.warnings.isEmpty());

		ErrorQueue eqPush = new ErrorQueue();
		LexerGrammar pushNoArg = new LexerGrammar("lexer grammar PushNoArg;\nA : 'a' -> pushMode ;\n", eqPush);
		pushNoArg.tool.process(pushNoArg, false);
		assertNotNull(pushNoArg.atn);

		ErrorQueue eqIntMode = new ErrorQueue();
		LexerGrammar intMode = new LexerGrammar("lexer grammar IntMode;\nA : 'a' -> mode(4) ;\n", eqIntMode);
		intMode.tool.process(intMode, false);
		assertTrue(eqIntMode.errors.isEmpty());
	}
}
