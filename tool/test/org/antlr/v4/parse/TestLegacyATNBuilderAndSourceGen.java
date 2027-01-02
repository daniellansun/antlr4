/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.*;
import static org.junit.Assert.*;

/**
 * Consolidated coverage for ANTLR 3 generated {@link ATNBuilder} and
 * tool-core's {@link SourceGenTriggers} integration paths: full parser/lexer
 * rule walks, crafted AST forms, follow-set matrices, early exits, and
 * malformed tree recovery.
 */
public class TestLegacyATNBuilderAndSourceGen {

	private interface BuilderCall {
		void call(QuietATNBuilder b) throws RecognitionException;
	}

	private static void assertRecovery(ATNFactory f, BuilderCall call, Object... nodes) throws Exception {
		QuietATNBuilder b = new QuietATNBuilder(nodesOf(nodes), f);
		call.call(b);
		assertFalse("Expected ATNBuilder error", b.errors.isEmpty());
	}

	private static ATN walkAllRules(Grammar g, ParserATNFactory factory) throws Exception {
		ATN atn = factory.createATN();
		for (Rule r : g.rules.values()) {
			GrammarAST blk = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
			factory.setCurrentRuleName(r.name);
			QuietATNBuilder b = new QuietATNBuilder(streamOf(blk), factory);
			ATNFactory.Handle h = b.ruleBlock(null);
			assertNotNull(h);
			assertNotNull(h.left);
			assertNotNull(h.right);
			assertTrue(b.errors.isEmpty());
		}
		return atn;
	}

	@Test
	public void testFullParserLexerWalksAndCraftedShapes() throws Exception {
		String richCombined =
			"grammar RichAtn;\noptions { language = Java; }\ntokens { TOK_EXTRA }\n" +
			"start[int arg] returns [int out] locals [int loc]\n@init { loc = arg; }\n" +
			"    : a=ID b+=NUM 'lit'<assoc=right> { loc++; } { loc > 0 }? sub[1] .+? EOF\n" +
			"    | (ID | NUM | 'x' | 'y')? (ID | 'z')* ('a' | 'b')+ ~('x' | ID)\n" +
			"    | <assoc=left> { loc = 2; } { true }?<fail='bad'> .\n" +
			"    | (ID | ) | ~(ID | NUM)\n    ;\n" +
			"sub[int v] : ID<assoc=right> 'k' | ;\n" +
			"optRule options { k=1; } : ID | NUM ;\n" +
			"ID : [a-z]+ ;\nNUM : '0'..'9'+ ;\nWS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar g = new Grammar(richCombined, SILENT);
		assertTrue(walkAllRules(g, new ParserATNFactory(g)).states.size() > g.atn.states.size());

		String richLexer =
			"lexer grammar RichAtnLex;\ntokens { EXTRA_TOK }\nchannels { CH_ONE }\n@members { int f; }\n" +
			"A : 'a'..'z' | '0'..'9' | '_' ;\nB : ('a' | 'b' | 'c'..'f')+ ('x' | 'y')? ('m' | 'n')* ;\n" +
			"C : ~('a' | 'b' | '0'..'9') | ~[x-z] | .+? ;\n" +
			"D : 'cmd' -> channel(CH_ONE), type(EXTRA_TOK), pushMode(M1) ;\n" +
			"E : 'num' -> channel(2), more ;\nF : 'act' { f++; } { f >= 0 }? FRAG_PART ;\n" +
			"G : 'empty' | ;\nH : 'sub' (options { k = 1; } : 'p' | 'q') ;\n" +
			"fragment FRAG_PART : [a-z]+ ;\nmode M1;\nM_RULE : 'end' -> popMode ;\n";
		LexerGrammar lg = new LexerGrammar(richLexer, SILENT);
		assertTrue(walkAllRules(lg, new LexerATNFactory(lg)).states.size() > lg.atn.states.size());

		// Crafted valid AST shapes on ParserATNFactory & LexerATNFactory
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("start");
		pf.setCurrentOuterAlt(1);

		QuietATNBuilder bDummy = new QuietATNBuilder(streamOf(block(alt(term(ANTLRParser.TOKEN_REF, "ID")))), pf);
		bDummy.dummy();
		assertTrue(bDummy.errors.isEmpty());
		assertNotNull(bDummy.getTokenNames());
		assertEquals("org/antlr/v4/parse/ATNBuilder.g", bDummy.getGrammarFileName().replace('\\', '/'));

		// astOperand: atom & ^(NOT blockSet) with optioned/plain elements
		assertNotNull(new QuietATNBuilder(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), pf).astOperand());
		TerminalAST strOpt = term(ANTLRParser.STRING_LITERAL, "'lit'");
		strOpt.addChild(elemOptsAll());
		TerminalAST tokOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokOpt.addChild(elemOptsAll());
		GrammarAST notSet = tree(ANTLRParser.NOT, "~", tree(ANTLRParser.SET, "SET",
			strOpt.dupTree(), tokOpt.dupTree(), term(ANTLRParser.STRING_LITERAL, "'lit'"), term(ANTLRParser.TOKEN_REF, "NUM")));
		assertNotNull(new QuietATNBuilder(streamOf(notSet), pf).astOperand());

		// DOT (terminal & ruleref), WILDCARD with opts, RULE_REF (arg+opts, arg, opts), TOKEN_REF (arg+opts, opts, action), STRING_LITERAL+opts
		assertNotNull(new QuietATNBuilder(streamOf(tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), term(ANTLRParser.TOKEN_REF, "ID"))), pf).atom());
		assertNotNull(new QuietATNBuilder(streamOf(tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), ruleRef("sub"))), pf).atom());
		GrammarAST wildOpt = node(ANTLRParser.WILDCARD, ".");
		wildOpt.addChild(elemOptsAll());
		assertNotNull(new QuietATNBuilder(streamOf(wildOpt), pf).atom());

		RuleRefAST rr1 = ruleRef("sub");
		rr1.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "[1]")));
		rr1.addChild(elemOptsAll());
		RuleRefAST rr2 = ruleRef("sub");
		rr2.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "[2]")));
		RuleRefAST rr3 = ruleRef("sub");
		rr3.addChild(elemOptsAll());
		for (RuleRefAST rr : new RuleRefAST[] { rr1, rr2, rr3 }) {
			QuietATNBuilder b = new QuietATNBuilder(streamOf(rr), pf);
			assertNotNull(b.ruleref());
			assertTrue(b.errors.isEmpty());
		}

		TerminalAST trArgOpt = term(ANTLRParser.TOKEN_REF, "ID");
		trArgOpt.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "[1]")));
		trArgOpt.addChild(elemOptsAll());
		for (TerminalAST t : new TerminalAST[] { trArgOpt, tokOpt, strOpt }) {
			QuietATNBuilder b = new QuietATNBuilder(streamOf(t), pf);
			assertNotNull(b.terminal());
			assertTrue(b.errors.isEmpty());
		}

		ActionAST actOpt = act("{int x;}");
		actOpt.addChild(elemOptsAll());
		assertNotNull(new QuietATNBuilder(streamOf(actOpt), pf).element());
		PredAST predOpt = pred("{true}?");
		predOpt.addChild(elemOptsAll());
		g.sempreds.put(predOpt, 0);
		assertNotNull(new QuietATNBuilder(streamOf(predOpt), pf).element());
		QuietATNBuilder bEo = new QuietATNBuilder(streamOf(elemOptsAll()), pf);
		bEo.elementOptions();
		assertTrue(bEo.errors.isEmpty());

		// Lexer range, setElement, blockSet
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);
		GrammarAST rng = tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"));
		assertNotNull(new QuietATNBuilder(streamOf(rng.dupTree()), lf).atom());
		assertNotNull(new QuietATNBuilder(streamOf(tree(ANTLRParser.SET, "SET", rng, node(ANTLRParser.LEXER_CHAR_SET, "[0-9]"))), lf).blockSet(false));
	}

	@Test
	public void testScriptedLookaheadFollowMatricesAndRecovery() throws Exception {
		Grammar g = new Grammar("grammar AtnScr;\nr : sub[1] ID 'a' . ;\nsub[int x] : ID ;\nID : [a-z]+ ;\n", SILENT);
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);

		LexerGrammar lg = new LexerGrammar("lexer grammar AtnScrLex; A : [a-z] | '0'..'9' ;", SILENT);
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);

		PredAST pred = pred("{true}?");
		g.sempreds.put(pred, 0);
		ActionAST act = act("{ int a; }");
		RuleRefAST subRef = ruleRef("sub");
		TerminalAST idTok = term(ANTLRParser.TOKEN_REF, "ID");
		TerminalAST aStr = term(ANTLRParser.STRING_LITERAL, "'a'");
		GrammarAST wc = node(ANTLRParser.WILDCARD, ".");

		// 1. EarlyExitException & LA(2)/LA(3)/LA(4) NoViableAltException
		assertRecovery(pf, b -> b.ruleBlock(null), new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.alternative(), new AltAST(ANTLRParser.ALT), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.alternative(), new AltAST(ANTLRParser.ALT), down(),
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.element(), act.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.element(), pred.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.setElement(), aStr.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.setElement(), idTok.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.atom(), tok(ANTLRParser.DOT), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.atom(), tok(ANTLRParser.DOT), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.atom(), wc.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.ruleref(), subRef.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.ruleref(), subRef.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), eof());
		assertRecovery(pf, b -> b.ruleref(), subRef.dupNode(), down(), eof());
		assertRecovery(pf, b -> b.terminal(), aStr.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.terminal(), idTok.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), eof());
		assertRecovery(pf, b -> b.terminal(), idTok.dupNode(), down(), eof());
		assertRecovery(pf, b -> b.terminal(), idTok.dupNode(), tok(ANTLRParser.INT));
		assertRecovery(pf, b -> b.elementOption(), tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.elementOption(), tok(ANTLRParser.ASSIGN), tok(ANTLRParser.INT));
		assertRecovery(lf, b -> b.lexerCommands(), tok(ANTLRParser.LEXER_ACTION_CALL), down(), tok(ANTLRParser.INT), up());
		assertRecovery(pf, b -> b.blockSet(false), tok(ANTLRParser.SET), down(), tok(ANTLRParser.EPSILON), up());

		// Valid scripted terminal/ruleref/OPTIONS/labeledElement shapes
		assertNotNull(new QuietATNBuilder(nodesOf(subRef.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), up()), pf).ruleref());
		assertNotNull(new QuietATNBuilder(nodesOf(idTok.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), up()), pf).terminal());
		assertNotNull(new QuietATNBuilder(nodesOf(idTok.dupNode(), down(), act.dupNode(), up()), pf).terminal());
		assertNotNull(new QuietATNBuilder(nodesOf(new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.OPTIONS),
			new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(), up()), pf).ruleBlock(null));
		assertNotNull(new QuietATNBuilder(nodesOf(new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.OPTIONS),
			new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(), up()), pf).block(null));
		assertNotNull(new QuietATNBuilder(nodesOf(new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.OPTIONS),
			down(), up(), new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(), up()), pf).ruleBlock(null));

		// 2. Follow-set branch matrix across ACTION, SEMPRED, WILDCARD, RULE_REF, STRING_LITERAL, TOKEN_REF
		int[] follow = {
			Token.UP, ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT, ANTLRParser.LEXER_CHAR_SET,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF,
			ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL,
			ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : follow) {
			QuietATNBuilder b1 = new QuietATNBuilder(nodesOf(act.dupNode(), tok(ft)), pf);
			assertNotNull(b1.element());
			assertTrue(b1.errors.isEmpty());
			QuietATNBuilder b2 = new QuietATNBuilder(nodesOf(pred, tok(ft)), pf);
			assertNotNull(b2.element());
			assertTrue(b2.errors.isEmpty());
			QuietATNBuilder b3 = new QuietATNBuilder(nodesOf(wc.dupNode(), tok(ft)), pf);
			assertNotNull(b3.atom());
			assertTrue(b3.errors.isEmpty());
			QuietATNBuilder b4 = new QuietATNBuilder(nodesOf(subRef.dupNode(), tok(ft)), pf);
			assertNotNull(b4.ruleref());
			assertTrue(b4.errors.isEmpty());
			QuietATNBuilder b5 = new QuietATNBuilder(nodesOf(aStr.dupNode(), tok(ft)), pf);
			assertNotNull(b5.terminal());
			assertTrue(b5.errors.isEmpty());
			QuietATNBuilder b6 = new QuietATNBuilder(nodesOf(idTok.dupNode(), tok(ft)), pf);
			assertNotNull(b6.terminal());
			assertTrue(b6.errors.isEmpty());
		}

		// astOperand, blockSet, and full labeledElement RHS matrix
		assertNotNull(new QuietATNBuilder(nodesOf(wc.dupNode(), up()), pf).astOperand());
		assertNotNull(new QuietATNBuilder(nodesOf(tok(ANTLRParser.NOT), down(), tok(ANTLRParser.SET), down(), aStr.dupNode(), up(), up(), up()), pf).astOperand());
		assertNotNull(new QuietATNBuilder(nodesOf(aStr.dupNode(), up()), pf).astOperand());
		assertNotNull(new QuietATNBuilder(nodesOf(idTok.dupNode(), up()), pf).astOperand());
		assertNotNull(new QuietATNBuilder(nodesOf(tok(ANTLRParser.SET), down(), aStr.dupNode(), idTok.dupNode(), up()), pf).blockSet(false));

		Object[][] lblRhs = {
			{ tok(ANTLRParser.DOT), down(), tok(ANTLRParser.ID), idTok.dupNode(), up() },
			{ subRef.dupNode() }, { aStr.dupNode() }, { idTok.dupNode() }, { wc.dupNode() },
			{ new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(), up() },
			{ tok(ANTLRParser.SET), down(), aStr.dupNode(), up() },
			{ tok(ANTLRParser.NOT), down(), tok(ANTLRParser.SET), down(), aStr.dupNode(), up(), up() }
		};
		for (Object[] rhs : lblRhs) {
			Object[] full = new Object[rhs.length + 4];
			full[0] = tok(ANTLRParser.ASSIGN);
			full[1] = down();
			full[2] = tok(ANTLRParser.ID);
			System.arraycopy(rhs, 0, full, 3, rhs.length);
			full[full.length - 1] = up();
			QuietATNBuilder bLbl = new QuietATNBuilder(nodesOf(full), pf);
			assertNotNull(bLbl.labeledElement());
			assertTrue(bLbl.errors.isEmpty());
		}

		// 3. Direct rule catch blocks on COLON and broken children
		GrammarAST colon = tok(ANTLRParser.COLON);
		assertRecovery(pf, b -> b.dummy(), colon);
		assertRecovery(pf, b -> b.ruleBlock(null), colon);
		assertRecovery(pf, b -> b.block(null), colon);
		assertRecovery(pf, b -> b.alternative(), colon);
		assertRecovery(lf, b -> b.lexerCommands(), colon);
		assertRecovery(lf, b -> b.lexerCommand(), colon);
		assertRecovery(lf, b -> b.lexerCommandExpr(), colon);
		assertRecovery(pf, b -> b.element(), colon);
		assertRecovery(pf, b -> b.astOperand(), colon);
		assertRecovery(pf, b -> b.labeledElement(), colon);
		assertRecovery(pf, b -> b.subrule(), colon);
		assertRecovery(pf, b -> b.blockSet(false), colon);
		assertRecovery(pf, b -> b.setElement(), colon);
		assertRecovery(pf, b -> b.atom(), colon);
		assertRecovery(pf, b -> b.ruleref(), colon);
		assertRecovery(pf, b -> b.range(), colon);
		assertRecovery(pf, b -> b.terminal(), colon);
		assertRecovery(pf, b -> b.elementOptions(), colon);
		assertRecovery(pf, b -> b.elementOption(), colon);
		assertRecovery(pf, b -> b.ruleBlock(null), new BlockAST(ANTLRParser.BLOCK));
		assertRecovery(pf, b -> b.block(null), new BlockAST(ANTLRParser.BLOCK));
		assertRecovery(lf, b -> b.alternative(), tok(ANTLRParser.LEXER_ALT_ACTION), down(), colon, up());
		assertRecovery(lf, b -> b.lexerCommand(), tok(ANTLRParser.LEXER_ACTION_CALL), down(), node(ANTLRParser.ID, "mode"), colon, up());
		assertRecovery(pf, b -> b.ruleref(), subRef.dupNode(), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), colon, up());
	}

	@Test
	public void testSourceGenTriggersIntegrationAndRecovery() throws Exception {
		// Walks processed blocks & crafted/broken trees through SourceGenTriggers quietly
		String[] grammars = {
			"grammar T1;\ns : a=ID b+=INT+ | (ID | INT)? | <x=1> ID | r[1] ;\nr[int i] : ID ;\nID : [a-z]+ ;\nINT : [0-9]+ ;\n",
			"grammar T2;\ns options { k=1; } : ID | INT ;\nID : 'a' ;\nINT : '1' ;\n"
		};
		for (String src : grammars) {
			Grammar g = new Grammar(src, SILENT);
			CodeGenerator gen = new CodeGenerator(g);
			OutputModelController controller = new OutputModelController(new ParserFactory(gen));
			controller.getGrammar();
			GrammarAST block = (GrammarAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK);
			assertNotNull(block);
			QuietSourceGenTriggers triggers = new QuietSourceGenTriggers(streamOf(block), controller);
			assertNotNull(triggers.getTokenNames());
			expectNpe(() -> triggers.block(null, null));
			assertTrue(gen.generateParser(false).render().contains("s("));

			// Recovery paths on mismatched/empty trees
			GrammarAST bad = tok(ANTLRParser.SEMI);
			GrammarAST emptyBlk = new BlockAST(ANTLRParser.BLOCK);
			QuietSourceGenTriggers tDummy = new QuietSourceGenTriggers(streamOf(bad), controller);
			tDummy.dummy();
			assertFalse(tDummy.errors.isEmpty());
			QuietSourceGenTriggers tEmpty = new QuietSourceGenTriggers(streamOf(emptyBlk), controller);
			tEmpty.block(null, null);
			assertFalse(tEmpty.errors.isEmpty());
			QuietSourceGenTriggers tAtom = new QuietSourceGenTriggers(streamOf(bad), controller);
			tAtom.atom(null, false);
			assertFalse(tAtom.errors.isEmpty());
			QuietSourceGenTriggers tTerm = new QuietSourceGenTriggers(streamOf(bad), controller);
			tTerm.terminal(null);
			assertFalse(tTerm.errors.isEmpty());
			QuietSourceGenTriggers tRr = new QuietSourceGenTriggers(streamOf(bad), controller);
			tRr.ruleref(null);
			assertFalse(tRr.errors.isEmpty());
			QuietSourceGenTriggers tAlt = new QuietSourceGenTriggers(streamOf(bad), controller);
			try {
				tAlt.alternative();
				fail("Expected ClassCastException for non-AltAST root");
			}
			catch (ClassCastException expected) {
				assertTrue(expected.getMessage().contains("AltAST"));
			}
			QuietSourceGenTriggers tElem = new QuietSourceGenTriggers(streamOf(bad), controller);
			tElem.element();
			assertFalse(tElem.errors.isEmpty());
			QuietSourceGenTriggers tSub = new QuietSourceGenTriggers(streamOf(bad), controller);
			tSub.subrule();
			assertFalse(tSub.errors.isEmpty());
			QuietSourceGenTriggers tBs = new QuietSourceGenTriggers(streamOf(bad), controller);
			tBs.blockSet(null, false);
			assertFalse(tBs.errors.isEmpty());
			QuietSourceGenTriggers tLbl = new QuietSourceGenTriggers(streamOf(bad), controller);
			tLbl.labeledElement();
			assertFalse(tLbl.errors.isEmpty());
			assertTrue(tDummy.getNumberOfSyntaxErrors() > 0);
			assertEquals(0, tDummy.getDelegates().length);
		}

		// ATNBuilder remaining branches: getDelegates, non-empty OPTIONS in ruleBlock, alternative with ELEMENT_OPTIONS,
		// DOT/elementOption LA(4) NVAE, ruleref EOF follow, and uninitialized-factory finally exit edges
		Grammar g = new Grammar("grammar AtnRem; r : sub ID 'a' ; sub : ID ; ID : 'a' ;", SILENT);
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);
		assertEquals(0, new QuietATNBuilder(nodesOf(tok(ANTLRParser.COLON)), pf).getDelegates().length);
		assertNotNull(new QuietATNBuilder(nodesOf(new BlockAST(ANTLRParser.BLOCK), down(),
			tok(ANTLRParser.OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.STRING_LITERAL, "'a'"), up(), up()), pf).ruleBlock(null));
		assertNotNull(new QuietATNBuilder(nodesOf(new AltAST(ANTLRParser.ALT), down(),
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			term(ANTLRParser.STRING_LITERAL, "'a'"), up()), pf).alternative());
		assertRecovery(pf, b -> b.atom(), tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "G"), tok(ANTLRParser.COLON), up());
		assertRecovery(pf, b -> b.elementOption(), tok(ANTLRParser.ASSIGN), down(), node(ANTLRParser.ID, "k"), tok(ANTLRParser.COLON), up());
		assertNotNull(new QuietATNBuilder(nodesOf(ruleRef("sub"), eof()), pf).ruleref());
		// Uninitialized ParserATNFactory triggers NPE exception exits across finally blocks
		final ParserATNFactory uninit = new ParserATNFactory(g);
		expectNpe(() -> new QuietATNBuilder(streamOf(block(alt(term(ANTLRParser.TOKEN_REF, "ID")))), uninit).ruleBlock(null));
		expectNpe(() -> new QuietATNBuilder(streamOf(block(alt(term(ANTLRParser.TOKEN_REF, "ID")))), uninit).block(null));
		expectNpe(() -> new QuietATNBuilder(streamOf(alt(term(ANTLRParser.TOKEN_REF, "ID"))), uninit).alternative());
		expectNpe(() -> new QuietATNBuilder(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), uninit).element());
		expectNpe(() -> new QuietATNBuilder(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), uninit).astOperand());
		expectNpe(() -> new QuietATNBuilder(
			streamOf(tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), term(ANTLRParser.TOKEN_REF, "ID"))), uninit).labeledElement());
		expectNpe(() -> new QuietATNBuilder(
			streamOf(tree(ANTLRParser.OPTIONAL, "?", block(alt(term(ANTLRParser.TOKEN_REF, "ID"))))), uninit).subrule());
		expectNpe(() -> new QuietATNBuilder(streamOf(tree(ANTLRParser.SET, "SET", term(ANTLRParser.TOKEN_REF, "ID"))), uninit).blockSet(false));
		assertNotNull(new QuietATNBuilder(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), uninit).setElement());
		expectNpe(() -> new QuietATNBuilder(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), uninit).atom());
		expectNpe(() -> new QuietATNBuilder(streamOf(ruleRef("sub")), uninit).ruleref());
		expectNpe(() -> new QuietATNBuilder(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), uninit).terminal());
		expectNpe(() -> new QuietATNBuilder(
			streamOf(tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"))), uninit).range());

		// Crafted SourceGenTriggers walks covering labeledElement, atom (DOT term/rule, terminal, range), ruleref (ARG+opts), elementOptions/elementOption
		CodeGenerator gen = new CodeGenerator(g);
		final OutputModelController ctrl = new OutputModelController(new ParserFactory(gen));
		ctrl.getGrammar();
		expectNpe(() -> new QuietSourceGenTriggers(
			streamOf(tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), term(ANTLRParser.TOKEN_REF, "ID"))), ctrl).labeledElement());
		expectNpe(() -> new QuietSourceGenTriggers(
			streamOf(tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "G"), term(ANTLRParser.TOKEN_REF, "ID"))), ctrl).atom(null, false));
		expectNpe(() -> new QuietSourceGenTriggers(
			streamOf(tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "G"), ruleRef("sub"))), ctrl).atom(null, false));
		expectNpe(() -> new QuietSourceGenTriggers(
			streamOf(tree(ANTLRParser.RULE_REF, "sub", new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), elemOptsAll())), ctrl).ruleref(null));

		QuietSourceGenTriggers tAtomTerm = new QuietSourceGenTriggers(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), ctrl);
		tAtomTerm.atom(null, false);
		assertEquals(1, tAtomTerm.errors.size());
		QuietSourceGenTriggers tTermOnly = new QuietSourceGenTriggers(streamOf(term(ANTLRParser.TOKEN_REF, "ID")), ctrl);
		tTermOnly.terminal(null);
		assertEquals(1, tTermOnly.errors.size());

		QuietSourceGenTriggers tRange = new QuietSourceGenTriggers(
			streamOf(tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'a'"), term(ANTLRParser.STRING_LITERAL, "'z'"))), ctrl);
		tRange.range(null);
		assertTrue(tRange.errors.isEmpty());
		QuietSourceGenTriggers tElemOpts = new QuietSourceGenTriggers(streamOf(elemOptsAll()), ctrl);
		tElemOpts.elementOptions();
		assertTrue(tElemOpts.errors.isEmpty());
		GrammarAST[] elemOptTrees = {
			node(ANTLRParser.ID, "flag"),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.ID, "v")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), term(ANTLRParser.STRING_LITERAL, "'s'")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), act("{1}")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.INT, "1"))
		};
		for (GrammarAST optTree : elemOptTrees) {
			QuietSourceGenTriggers tOpt = new QuietSourceGenTriggers(streamOf(optTree), ctrl);
			tOpt.elementOption();
			assertTrue(tOpt.errors.isEmpty());
		}

		// Scripted SourceGenTriggers terminal plain TOKEN_REF + UP and NVAE + empty elementOptions + empty block EEE + alt(true/false) + EPSILON+opts
		expectNpe(() -> new QuietSourceGenTriggers(nodesOf(term(ANTLRParser.TOKEN_REF, "ID"), up()), ctrl).terminal(null));
		QuietSourceGenTriggers tTermInt = new QuietSourceGenTriggers(nodesOf(term(ANTLRParser.TOKEN_REF, "ID"), tok(ANTLRParser.INT)), ctrl);
		tTermInt.terminal(null);
		assertFalse(tTermInt.errors.isEmpty());
		QuietSourceGenTriggers tEoBad = new QuietSourceGenTriggers(nodesOf(tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.COLON), up()), ctrl);
		tEoBad.elementOptions();
		assertFalse(tEoBad.errors.isEmpty());
		QuietSourceGenTriggers tBlkBad = new QuietSourceGenTriggers(nodesOf(new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.COLON), up()), ctrl);
		tBlkBad.block(null, null);
		assertFalse(tBlkBad.errors.isEmpty());
		final AltAST realAlt = g.getRule("r").alt[1].ast;
		expectNpe(() -> new QuietSourceGenTriggers(streamOf(realAlt), ctrl).alt(true));
		expectNpe(() -> new QuietSourceGenTriggers(streamOf(alt(elemOptsAll(), tok(ANTLRParser.EPSILON))), ctrl).alt(false));
		expectNpe(() -> new QuietSourceGenTriggers(streamOf(alt(tok(ANTLRParser.EPSILON))), ctrl).alt(false));

		// ATNBuilder remaining: block EEE, alternative ^(ALT ELEMENT_OPTIONS EPSILON), uninit LexerATNFactory lexerCommands/lexerCommand finally
		assertRecovery(pf, b -> b.block(null), new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.COLON), up());
		assertNotNull(new QuietATNBuilder(nodesOf(new AltAST(ANTLRParser.ALT), down(),
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), node(ANTLRParser.ID, "k"), up(),
			tok(ANTLRParser.EPSILON), up()), pf).alternative());
		LexerGrammar lgUninit = new LexerGrammar("lexer grammar U; A : 'a' -> skip ;", SILENT);
		final LexerATNFactory lfUninit = new LexerATNFactory(lgUninit);
		expectNpe(() -> new QuietATNBuilder(nodesOf(node(ANTLRParser.ID, "skip")), lfUninit).lexerCommands());
		expectNpe(() -> new QuietATNBuilder(nodesOf(node(ANTLRParser.ID, "skip")), lfUninit).lexerCommand());
	}

	@Test
	public void testDfaDescriptionsAndSourceGenElementOptionNvae() throws Exception {
		Grammar g = new Grammar("grammar T;\ns : ID ;\nID : [a-z]+ ;\n", SILENT);
		g.tool.process(g, false);
		ParserFactory factory = new ParserFactory(new CodeGenerator(g));
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		QuietATNBuilder ab = new QuietATNBuilder(nodesOf(tok(ANTLRParser.SEMI)), new ParserATNFactory(g));
		assertTrue(invokeDfaDescriptions(ab) > 0);
		final java.util.List<RecognitionException> sgtErrors = new java.util.ArrayList<RecognitionException>();
		SourceGenTriggers sgt = new SourceGenTriggers(nodesOf(tok(ANTLRParser.COLON)), ctrl) {
			@Override
			public void reportError(RecognitionException e) {
				sgtErrors.add(e);
			}
		};
		sgt.elementOption();
		assertFalse("Expected RecognitionException on malformed elementOption", sgtErrors.isEmpty());
		assertTrue(invokeDfaDescriptions(sgt) > 0);
	}

	@Test
	public void testRemainingATNBuilderBranchesAndFailFastPropagation() throws Exception {
		Grammar g = new Grammar(
			"grammar AtnEdge;\nr : sub[1] ID 'a' . ;\nsub[int x] : ID ;\nID : [a-z]+ ;\n", SILENT);
		ParserATNFactory pf = new ParserATNFactory(g);
		pf.createATN();
		pf.setCurrentRuleName("r");
		pf.setCurrentOuterAlt(1);

		LexerGrammar lg = new LexerGrammar(
			"lexer grammar AtnEdgeLex;\nA : 'a'..'z' | [0-9] ;\nB : 'x' -> skip ;\n", SILENT);
		LexerATNFactory lf = new LexerATNFactory(lg);
		lf.createATN();
		lf.setCurrentRuleName("A");
		lf.setCurrentOuterAlt(1);

		TerminalAST aStr = term(ANTLRParser.STRING_LITERAL, "'a'");
		TerminalAST zStr = term(ANTLRParser.STRING_LITERAL, "'z'");
		TerminalAST idTok = term(ANTLRParser.TOKEN_REF, "ID");
		RuleRefAST subRef = ruleRef("sub");
		GrammarAST wc = node(ANTLRParser.WILDCARD, ".");
		ActionAST actNode = act("{ int v = 0; }");
		PredAST predNode = pred("{ true }?");
		g.sempreds.put(predNode, 0);

		// 1. ruleBlock/block ^(OPTIONS EOF) (non-UP exit in OPTIONS wildcard loop) & block with LEXER_ALT_ACTION
		assertRecovery(pf, b -> b.ruleBlock(null),
			new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.OPTIONS), down(), eof(), up(),
			new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(), up());
		assertRecovery(pf, b -> b.block(null),
			new BlockAST(ANTLRParser.BLOCK), down(), tok(ANTLRParser.OPTIONS), down(), eof(), up(),
			new AltAST(ANTLRParser.ALT), down(), aStr.dupNode(), up(), up());

		QuietATNBuilder lexBlock = new QuietATNBuilder(
			streamOf(block(tree(ANTLRParser.LEXER_ALT_ACTION, "LAA",
				alt(aStr.dupNode()), node(ANTLRParser.ID, "skip")))), lf);
		ATNFactory.Handle lexBlkHandle = lexBlock.block(null);
		assertNotNull(lexBlkHandle);
		assertNotNull(lexBlkHandle.left);
		assertNotNull(lexBlkHandle.right);
		assertTrue(lexBlock.errors.isEmpty());

		// 2. alternative() loop9 covering every element-start token type in parser and lexer modes
		StarBlockAST starNode = new StarBlockAST(ANTLRParser.CLOSURE, new CommonToken(ANTLRParser.CLOSURE, "*"), null);
		starNode.addChild(block(alt(aStr.dupNode())));
		OptionalBlockAST optNode = new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null);
		optNode.addChild(block(alt(aStr.dupNode())));
		PlusBlockAST plusNode = new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null);
		plusNode.addChild(block(alt(aStr.dupNode())));
		AltAST parserAllElems = alt(
			actNode.dupNode(),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), idTok.dupNode()),
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), idTok.dupNode()),
			tree(ANTLRParser.NOT, "~", set(aStr.dupNode())),
			tree(ANTLRParser.PLUS_ASSIGN, "+=", node(ANTLRParser.ID, "xs"), idTok.dupNode()),
			subRef.dupNode(),
			predNode,
			aStr.dupNode(),
			idTok.dupNode(),
			block(alt(aStr.dupNode())),
			starNode,
			optNode,
			plusNode,
			set(aStr.dupNode()),
			wc.dupNode());
		QuietATNBuilder bAllParser = new QuietATNBuilder(streamOf(parserAllElems), pf);
		ATNFactory.Handle hAllParser = bAllParser.alternative();
		assertNotNull(hAllParser);
		assertTrue(bAllParser.errors.isEmpty());

		AltAST lexerRangeAndCharset = alt(
			node(ANTLRParser.LEXER_CHAR_SET, "[0-9]"),
			tree(ANTLRParser.RANGE, "..", aStr.dupNode(), zStr.dupNode()));
		QuietATNBuilder bAllLexer = new QuietATNBuilder(streamOf(lexerRangeAndCharset), lf);
		ATNFactory.Handle hAllLexer = bAllLexer.alternative();
		assertNotNull(hAllLexer);
		assertTrue(bAllLexer.errors.isEmpty());

		// 3. element() ACTION/SEMPRED followed by EOF (< UP -> NVAE)
		assertRecovery(pf, b -> b.element(), actNode.dupNode(), eof());
		assertRecovery(pf, b -> b.element(), predNode, eof());

		// 4. astOperand() remaining atom start tokens: DOT, RANGE, RULE_REF, SET
		GrammarAST[] parserAstOperands = {
			tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), idTok.dupNode()),
			subRef.dupNode(),
			set(aStr.dupNode())
		};
		for (GrammarAST op : parserAstOperands) {
			QuietATNBuilder bOp = new QuietATNBuilder(streamOf(op), pf);
			ATNFactory.Handle hOp = bOp.astOperand();
			assertNotNull(hOp);
			assertTrue(bOp.errors.isEmpty());
		}
		QuietATNBuilder bRangeOp = new QuietATNBuilder(
			streamOf(tree(ANTLRParser.RANGE, "..", aStr.dupNode(), zStr.dupNode())), lf);
		assertNotNull(bRangeOp.astOperand());
		assertTrue(bRangeOp.errors.isEmpty());

		// 5. setElement() STRING_LITERAL and TOKEN_REF followed by every valid LA(2) token
		int[] setFollow = {
			Token.UP, ANTLRParser.LEXER_CHAR_SET, ANTLRParser.RANGE,
			ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF
		};
		for (int ft : setFollow) {
			QuietATNBuilder bs = new QuietATNBuilder(nodesOf(aStr.dupNode(), tok(ft)), pf);
			assertNotNull(bs.setElement());
			assertTrue(bs.errors.isEmpty());
			QuietATNBuilder bt = new QuietATNBuilder(nodesOf(idTok.dupNode(), tok(ft)), pf);
			assertNotNull(bt.setElement());
			assertTrue(bt.errors.isEmpty());
		}

		// 6. atom() ^(DOT ID STRING_LITERAL), WILDCARD + EOF / EOR; ruleref() + EOR / childless ELEMENT_OPTIONS / EOF
		QuietATNBuilder bDotStr = new QuietATNBuilder(
			streamOf(tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), aStr.dupNode())), pf);
		assertNotNull(bDotStr.atom());
		assertTrue(bDotStr.errors.isEmpty());

		QuietATNBuilder bWcEof = new QuietATNBuilder(nodesOf(wc.dupNode(), eof()), pf);
		assertNotNull(bWcEof.atom());
		assertTrue(bWcEof.errors.isEmpty());
		assertRecovery(pf, b -> b.atom(), wc.dupNode(), tok(Token.EOR_TOKEN_TYPE));

		assertRecovery(pf, b -> b.ruleref(), subRef.dupNode(), tok(Token.EOR_TOKEN_TYPE));
		QuietATNBuilder bRrChildlessEo = new QuietATNBuilder(
			nodesOf(subRef.dupNode(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), up()), pf);
		assertNotNull(bRrChildlessEo.ruleref());
		assertTrue(bRrChildlessEo.errors.isEmpty());
		assertRecovery(pf, b -> b.ruleref(),
			subRef.dupNode(), down(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), eof(), up(), up());

		// 7. terminal() STRING_LITERAL/TOKEN_REF followed by EOF and EOR; childless elementOptions()
		for (TerminalAST termNode : new TerminalAST[] { aStr, idTok }) {
			QuietATNBuilder bEof = new QuietATNBuilder(nodesOf(termNode.dupNode(), eof()), pf);
			assertNotNull(bEof.terminal());
			assertTrue(bEof.errors.isEmpty());
			assertRecovery(pf, b -> b.terminal(), termNode.dupNode(), tok(Token.EOR_TOKEN_TYPE));
		}
		QuietATNBuilder bEoLeaf = new QuietATNBuilder(nodesOf(tok(ANTLRParser.ELEMENT_OPTIONS)), pf);
		bEoLeaf.elementOptions();
		assertTrue(bEoLeaf.errors.isEmpty());

		// 8. Fail-fast exception propagation through finally blocks in dummy, lexerCommandExpr, setElement, elementOptions, elementOption
		final ParserATNFactory uninit = new ParserATNFactory(g);
		expectNpe(() -> new QuietATNBuilder(streamOf(block(alt(idTok.dupNode()))), uninit).dummy());
		String[] failFastRules = { "lexerCommandExpr", "setElement", "elementOptions", "elementOption" };
		for (final String ruleName : failFastRules) {
			ATNBuilder failFast = new ATNBuilder(nodesOf(tok(ANTLRParser.COLON)), pf) {
				@Override
				public void reportError(RecognitionException e) {
					throw new IllegalStateException("fail-fast-atn:" + ruleName, e);
				}
			};
			try {
				if ("lexerCommandExpr".equals(ruleName)) failFast.lexerCommandExpr();
				else if ("setElement".equals(ruleName)) failFast.setElement();
				else if ("elementOptions".equals(ruleName)) failFast.elementOptions();
				else failFast.elementOption();
				fail("Expected fail-fast IllegalStateException for " + ruleName);
			}
			catch (IllegalStateException expected) {
				assertEquals("fail-fast-atn:" + ruleName, expected.getMessage());
				assertTrue(expected.getCause() instanceof RecognitionException);
			}
		}
	}

	private interface ThrowingAction {
		void run() throws Exception;
	}

	private static void expectNpe(ThrowingAction action) throws Exception {
		try {
			action.run();
			fail("Expected NullPointerException");
		}
		catch (NullPointerException expected) {
			// Expected when walker factory or controller has no active rule/alt context
		}
	}
}
