/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.ATNBuilder;
import org.antlr.v4.parse.BlockSetTransformer;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.parse.GrammarTreeVisitor;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.semantics.BasicSemanticChecks;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.semantics.SymbolCollector;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarTransformPipeline;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Direct invocation and parity tests for legacy ANTLR 3 tree walkers
 * ({@link ATNBuilder}, {@link BlockSetTransformer}, {@link GrammarTreeVisitor},
 * {@link RuleCollector}, {@link SymbolCollector}, {@link BasicSemanticChecks})
 * that are bypassed on valid grammars by the {@code Direct*} walkers.
 */
public class TestCovIter1ToolCoreLegacyWalkers {

	private static final String RICH_COMBINED_GRAMMAR =
		"grammar RichCombined;\n" +
		"options { language = Java; }\n" +
		"tokens { TOK_EXTRA, TOK_TWO }\n" +
		"@header { /* header */ }\n" +
		"@parser::members { int pMember = 1; }\n" +
		"@lexer::members { int lMember = 2; }\n" +
		"start[int arg] returns [int out] locals [int loc]\n" +
		"@init { loc = arg; }\n" +
		"@after { out = loc; }\n" +
		"    : a=ID b+=NUM 'lit'<assoc=right> { loc++; } { loc > 0 }? sub[1] .+? EOF\n" +
		"    | (ID | NUM | 'x' | 'y')? (ID | 'z')* ('a' | 'b')+ ~('x' | ID)\n" +
		"    | <assoc=left> { loc = 2; } { true }?<fail='bad'> .\n" +
		"    | (ID | )\n" +
		"    | ~(ID | NUM)\n" +
		"    ;\n" +
		"catch [RuntimeException re] { loc = -1; }\n" +
		"finally { out = loc; }\n" +
		"sub[int v]\n" +
		"    : ID<assoc=right> 'k' 's' 'a' 'i' 'flag'\n" +
		"    | /* epsilon */\n" +
		"    ;\n" +
		"labeledRule : ID #firstAlt | NUM #secondAlt ;\n" +
		"setRule : ID | NUM | 'lit' ;\n" +
		"ID : [a-zA-Z_] [a-zA-Z_0-9]* ;\n" +
		"NUM : '0'..'9'+ ;\n" +
		"WS : [ \\t\\r\\n]+ -> skip ;\n";

	private static final String RICH_LEXER_GRAMMAR =
		"lexer grammar RichLex;\n" +
		"options { caseInsensitive = false; }\n" +
		"tokens { EXTRA_TOK }\n" +
		"channels { CH_ONE, CH_TWO }\n" +
		"@members { int lexField = 0; }\n" +
		"A : 'a'..'z' | '0'..'9' | '_' ;\n" +
		"B : ('a' | 'b' | 'c'..'f')+ ('x' | 'y')? ('m' | 'n')* ;\n" +
		"C : ~('a' | 'b' | '0'..'9') | ~[x-z] | .+? ;\n" +
		"D : 'cmd' -> channel(CH_ONE), type(EXTRA_TOK), pushMode(M1) ;\n" +
		"E : 'num' -> channel(2), more ;\n" +
		"F : 'act' { lexField++; } { lexField >= 0 }? FRAG_PART ;\n" +
		"G : 'empty' | ;\n" +
		"H : 'sub' (options { k = 1; } : 'p' | 'q') ;\n" +
		"fragment FRAG_PART : [a-z]+ ;\n" +
		"mode M1;\n" +
		"M_RULE : 'end' -> popMode ;\n" +
		"M_SKIP : [ \\t]+ -> skip ;\n";

	private static ATN buildWithLegacyATNBuilder(Grammar g, ParserATNFactory factory) throws Exception {
		// Initialize rule start/stop states via factory.createATN() on a fresh factory, then walk every rule's BLOCK via ATNBuilder
		ATN directAtn = factory.createATN();
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
		for (Rule r : g.rules.values()) {
			GrammarAST blk = (GrammarAST) r.ast.getFirstChildWithType(ANTLRParser.BLOCK);
			factory.setCurrentRuleName(r.name);
			CommonTreeNodeStream nodes = new CommonTreeNodeStream(adaptor, blk);
			ATNBuilder b = new ATNBuilder(nodes, factory);
			ATNFactory.Handle h = b.ruleBlock(null);
			assertNotNull("Expected handle for rule " + r.name, h);
			assertNotNull(h.left);
			assertNotNull(h.right);
			assertEquals(0, b.getNumberOfSyntaxErrors());
		}
		return directAtn;
	}

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override
		public void info(String msg) { }

		@Override
		public void error(ANTLRMessage msg) {
			errors.add(msg);
		}

		@Override
		public void warning(ANTLRMessage msg) {
			warnings.add(msg);
		}
	}

	private static GrammarAST tok(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static TerminalAST term(int type, String text) {
		return new TerminalAST(new CommonToken(type, text));
	}

	private static ActionAST act(int type, String text) {
		return new ActionAST(new CommonToken(type, text));
	}

	private static PredAST pred(String text) {
		return new PredAST(new CommonToken(ANTLRParser.SEMPRED, text));
	}

	private static GrammarAST elemOptsAllForms() {
		GrammarAST eo = new GrammarAST(ANTLRParser.ELEMENT_OPTIONS);
		eo.addChild(tok(ANTLRParser.ID, "flag"));
		GrammarAST a1 = tok(ANTLRParser.ASSIGN, "=");
		a1.addChild(tok(ANTLRParser.ID, "k1"));
		a1.addChild(tok(ANTLRParser.ID, "v1"));
		eo.addChild(a1);
		GrammarAST a2 = tok(ANTLRParser.ASSIGN, "=");
		a2.addChild(tok(ANTLRParser.ID, "k2"));
		a2.addChild(tok(ANTLRParser.STRING_LITERAL, "'s'"));
		eo.addChild(a2);
		GrammarAST a3 = tok(ANTLRParser.ASSIGN, "=");
		a3.addChild(tok(ANTLRParser.ID, "k3"));
		a3.addChild(act(ANTLRParser.ACTION, "{x}"));
		eo.addChild(a3);
		GrammarAST a4 = tok(ANTLRParser.ASSIGN, "=");
		a4.addChild(tok(ANTLRParser.ID, "k4"));
		a4.addChild(tok(ANTLRParser.INT, "42"));
		eo.addChild(a4);
		return eo;
	}

	@Test
	public void testLegacyATNBuilderParserAndLexerRules() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar(RICH_COMBINED_GRAMMAR, listener);
		assertNotNull(g.atn);
		ATN builtParser = buildWithLegacyATNBuilder(g, new ParserATNFactory(g));
		assertTrue(builtParser.states.size() > g.atn.states.size());

		LexerGrammar lg = new LexerGrammar(RICH_LEXER_GRAMMAR, listener);
		assertNotNull(lg.atn);
		ATN builtLexer = buildWithLegacyATNBuilder(lg, new LexerATNFactory(lg));
		assertTrue(builtLexer.states.size() > lg.atn.states.size());
	}

	@Test
	public void testLegacyATNBuilderAllRuleShapesAndCraftedNodes() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar(
			"grammar AtnShapes;\n" +
			"r : ID | NUM | 'a' ;\n" +
			"ID : [a-z]+ ;\n" +
			"NUM : [0-9]+ ;\n",
			listener);
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.createATN();
		factory.setCurrentRuleName("r");

		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();

		// dummy -> block[null]
		BlockAST dummyBlk = new BlockAST(ANTLRParser.BLOCK);
		AltAST dummyAlt = new AltAST(ANTLRParser.ALT);
		dummyAlt.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		dummyBlk.addChild(dummyAlt);
		ATNBuilder bDummy = new ATNBuilder(new CommonTreeNodeStream(adaptor, dummyBlk), factory);
		bDummy.dummy();
		assertEquals(0, bDummy.getNumberOfSyntaxErrors());

		// astOperand: atom and ^(NOT blockSet)
		TerminalAST idAtom = term(ANTLRParser.TOKEN_REF, "ID");
		ATNBuilder bOp1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, idAtom), factory);
		assertNotNull(bOp1.astOperand());

		GrammarAST notSet = tok(ANTLRParser.NOT, "~");
		GrammarAST set = tok(ANTLRParser.SET, "SET");
		TerminalAST strOpt = term(ANTLRParser.STRING_LITERAL, "'a'");
		strOpt.addChild(elemOptsAllForms());
		TerminalAST tokOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tokOpt.addChild(elemOptsAllForms());
		set.addChild(strOpt);
		set.addChild(tokOpt);
		set.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		set.addChild(term(ANTLRParser.TOKEN_REF, "NUM"));
		notSet.addChild(set);
		ATNBuilder bOp2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, notSet), factory);
		assertNotNull(bOp2.astOperand());

		// DOT with terminal and DOT with ruleref
		GrammarAST dotTerm = tok(ANTLRParser.DOT, ".");
		dotTerm.addChild(tok(ANTLRParser.ID, "Imp"));
		dotTerm.addChild(term(ANTLRParser.TOKEN_REF, "ID"));
		ATNBuilder bDot1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, dotTerm), factory);
		assertNotNull(bDot1.atom());

		GrammarAST dotRule = tok(ANTLRParser.DOT, ".");
		dotRule.addChild(tok(ANTLRParser.ID, "Imp"));
		dotRule.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")));
		ATNBuilder bDot2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, dotRule), factory);
		assertNotNull(bDot2.atom());

		// WILDCARD with and without child options
		GrammarAST wildWithOpts = tok(ANTLRParser.WILDCARD, ".");
		wildWithOpts.addChild(elemOptsAllForms());
		ATNBuilder bWild1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, wildWithOpts), factory);
		assertNotNull(bWild1.atom());

		// RULE_REF with ARG_ACTION + ELEMENT_OPTIONS, with ARG_ACTION only, and bare
		RuleRefAST rr1 = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rr1.addChild(act(ANTLRParser.ARG_ACTION, "[1]"));
		rr1.addChild(elemOptsAllForms());
		ATNBuilder bRr1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, rr1), factory);
		assertNotNull(bRr1.ruleref());

		RuleRefAST rr2 = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rr2.addChild(act(ANTLRParser.ARG_ACTION, "[2]"));
		ATNBuilder bRr2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, rr2), factory);
		assertNotNull(bRr2.ruleref());

		// TOKEN_REF with ARG_ACTION + options, with options, STRING_LITERAL with options
		TerminalAST trWithArg = term(ANTLRParser.TOKEN_REF, "ID");
		trWithArg.addChild(act(ANTLRParser.ARG_ACTION, "[1]"));
		trWithArg.addChild(elemOptsAllForms());
		ATNBuilder bTr1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, trWithArg), factory);
		assertNotNull(bTr1.terminal());

		TerminalAST trWithOpt = term(ANTLRParser.TOKEN_REF, "ID");
		trWithOpt.addChild(elemOptsAllForms());
		ATNBuilder bTr2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, trWithOpt), factory);
		assertNotNull(bTr2.terminal());

		TerminalAST slWithOpt = term(ANTLRParser.STRING_LITERAL, "'a'");
		slWithOpt.addChild(elemOptsAllForms());
		ATNBuilder bSl = new ATNBuilder(new CommonTreeNodeStream(adaptor, slWithOpt), factory);
		assertNotNull(bSl.terminal());

		// ACTION with child options and SEMPRED with child options
		ActionAST actWithOpt = act(ANTLRParser.ACTION, "{int x;}");
		actWithOpt.addChild(elemOptsAllForms());
		ATNBuilder bAct = new ATNBuilder(new CommonTreeNodeStream(adaptor, actWithOpt), factory);
		assertNotNull(bAct.element());

		PredAST predWithOpt = pred("{true}?");
		predWithOpt.addChild(elemOptsAllForms());
		g.sempreds.put(predWithOpt, 0);
		ATNBuilder bPred = new ATNBuilder(new CommonTreeNodeStream(adaptor, predWithOpt), factory);
		assertNotNull(bPred.element());

		// elementOptions with all 5 elementOption forms
		ATNBuilder bEo = new ATNBuilder(new CommonTreeNodeStream(adaptor, elemOptsAllForms()), factory);
		bEo.elementOptions();
		assertEquals(0, bEo.getNumberOfSyntaxErrors());

		// Lexer range & setElement with RANGE and LEXER_CHAR_SET
		LexerGrammar lg = new LexerGrammar(RICH_LEXER_GRAMMAR, listener);
		LexerATNFactory lexFactory = new LexerATNFactory(lg);
		lexFactory.createATN();
		lexFactory.setCurrentRuleName("A");
		GrammarAST lexSet = tok(ANTLRParser.SET, "SET");
		GrammarAST range = tok(ANTLRParser.RANGE, "..");
		range.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		range.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		lexSet.addChild(range);
		lexSet.addChild(tok(ANTLRParser.LEXER_CHAR_SET, "[0-9]"));
		ATNBuilder bLexSet = new ATNBuilder(new CommonTreeNodeStream(adaptor, lexSet), lexFactory);
		assertNotNull(bLexSet.blockSet(false));
		assertNotNull(bLexSet.getTokenNames());
		assertEquals("org/antlr/v4/parse/ATNBuilder.g", bLexSet.getGrammarFileName());
	}

	@Test
	public void testLegacyBlockSetTransformerParityAndEdgeCases() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		String[] grammars = new String[] {
			RICH_COMBINED_GRAMMAR,
			RICH_LEXER_GRAMMAR,
			"grammar SetOpts;\n" +
			"p1 : 'a'<k=v> | 'b'<k='s'> | ID<k={act}> | NUM<k=3> | 'c'<flag> ;\n" +
			"p2 : ('a' | 'b')? ('c' | 'd')* (ID | NUM)+ ;\n" +
			"p3 : <assoc=right> 'a' | <assoc=left> 'b' ;\n" +
			"p4 : 'a' #lbl1 | 'b' #lbl2 ;\n" +
			"ID : 'x' | 'y' | 'a'..'f' ;\n" +
			"NUM : ('0'..'9' | '_') ;\n" +
			"MULTI : 'ab' | 'cd' ;\n"
		};

		for (String text : grammars) {
			GrammarRootAST root1 = tool.parseGrammarFromString(text);
			GrammarRootAST root2 = tool.parseGrammarFromString(text);
			Grammar g = root1.grammarType == ANTLRParser.LEXER
				? new LexerGrammar(tool, root1)
				: new Grammar(tool, root1);

			GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
			CommonTreeNodeStream nodes = new CommonTreeNodeStream(adaptor, root1);
			BlockSetTransformer legacy = new BlockSetTransformer(nodes, g);
			legacy.setTreeAdaptor(adaptor);
			Object transformed = legacy.downup(root1);
			assertNotNull(transformed);
			assertNotNull(legacy.getTokenNames());
			assertEquals("org/antlr/v4/parse/BlockSetTransformer.g", legacy.getGrammarFileName());

			GrammarTransformPipeline pipeline = new GrammarTransformPipeline(g, tool);
			pipeline.reduceBlocksToSets(root2);

			assertEquals(root1.toStringTree(), root2.toStringTree());
		}

		// Explicitly invoke elementOptions / elementOption / setElement / ebnfSuffix directly
		GrammarRootAST root = tool.parseGrammarFromString("grammar Small; r : 'a' | 'b';");
		Grammar g = new Grammar(tool, root);
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
		BlockSetTransformer bst = new BlockSetTransformer(
			new CommonTreeNodeStream(adaptor, elemOptsAllForms()), g);
		bst.setTreeAdaptor(adaptor);
		BlockSetTransformer.elementOptions_return eoRet = bst.elementOptions();
		assertNotNull(eoRet);
		assertEquals(0, bst.getNumberOfSyntaxErrors());
		assertNull(eoRet.getTree());

		GrammarAST singleOpt = tok(ANTLRParser.ID, "flag");
		BlockSetTransformer bstOpt = new BlockSetTransformer(
			new CommonTreeNodeStream(adaptor, singleOpt), g);
		bstOpt.setTreeAdaptor(adaptor);
		BlockSetTransformer.elementOption_return optRet = bstOpt.elementOption();
		assertNotNull(optRet);
		assertEquals(0, bstOpt.getNumberOfSyntaxErrors());
		assertNull(optRet.getTree());
	}

	@Test
	public void testLegacyGrammarTreeVisitorAllConstructsAndSemantics() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		String fullCombined =
			"grammar FullVisit;\n" +
			"options { language = Java; tokenVocab = MissingVocab; numOpt = 42; actOpt = {foo}; strOpt = 'bar'; }\n" +
			"import ImpA, aliasB = ImpB;\n" +
			"tokens { T1, T2 }\n" +
			"@header { /* hdr */ }\n" +
			"@parser::members { int x; }\n" +
			"r1[int a] returns [int b] throws Ex1, Ex2 locals [int c]\n" +
			"options { k = 1; }\n" +
			"@init { c = a; }\n" +
			"    : x=ID y+=NUM 'lit'<flag, k=v, s='str', a={1}, i=2> r2[1]<k=v> .<flag> .\n" +
			"    | { c++; } { c > 0 }? { c--; } { c >= 0 }?<fail='m'>\n" +
			"    | (options { k = 1; } : ID | NUM)? (ID | 'a')* ('b' | 'c')+ (ID | 'd')\n" +
			"    | ~('a' | 'b') | ~(ID | NUM)\n" +
			"    | /* eps */\n" +
			"    ;\n" +
			"catch [Exception e] { c = 0; }\n" +
			"finally { b = c; }\n" +
			"r2[int z] : 'a'..'z' | ImpA.ID | ImpA.r3 ;\n" +
			"r3 : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"NUM : '0'..'9'+ ;\n";

		GrammarRootAST combinedAst = tool.parseGrammarFromString(fullCombined);
		Grammar cg = new Grammar(tool, combinedAst);
		RuleCollector rc = new RuleCollector(cg);
		rc.process(combinedAst);
		assertTrue(rc.rules.containsKey("r1"));
		assertTrue(rc.rules.containsKey("r2"));
		assertTrue(rc.rules.containsKey("r3"));
		assertTrue(rc.rules.containsKey("ID"));
		for (Rule r : rc.rules.values()) {
			cg.defineRule(r);
		}

		SymbolCollector sc = new SymbolCollector(cg);
		sc.process(combinedAst);
		assertFalse(sc.rulerefs.isEmpty());
		assertFalse(sc.terminals.isEmpty());
		assertFalse(sc.strings.isEmpty());
		assertFalse(sc.tokensDefs.isEmpty());
		assertSame(cg.tool.errMgr, sc.getErrorManager());

		BasicSemanticChecks bsc = new BasicSemanticChecks(cg, rc);
		bsc.process();
		assertSame(cg.tool.errMgr, bsc.getErrorManager());

		// Also run on rich lexer grammar (modes, channels, lexer commands, lexer labels, lexer options)
		String lexerWithExtra =
			"lexer grammar FullLexVisit;\n" +
			"options { caseInsensitive = false; }\n" +
			"tokens { LT1 }\n" +
			"channels { LCH1, LCH2 }\n" +
			"@members { int m; }\n" +
			"L1 options { caseInsensitive = true; } : x='a' y+='b' z=('c'|'d') 'e'..'z' [0-9] . .<flag> ~('x'|'y') { m++; } { m>=0 }? { m--; }<flag> { m>=0 }?<fail='x'> ;\n" +
			"L2 : ('a' | 'b')? ('c' | 'd')* ('e' | 'f')+ ('g' | 'h') -> channel(LCH1), channel(2), skip ;\n" +
			"L3 : (options { k = 1; } : 'x' | ) ;\n" +
			"fragment LFRAG : 'q' ;\n" +
			"mode MODE_A;\n" +
			"MA1 : 'z' -> popMode ;\n";

		GrammarRootAST lexAst = tool.parseGrammarFromString(lexerWithExtra);
		LexerGrammar lg = new LexerGrammar(tool, lexAst);
		RuleCollector lrc = new RuleCollector(lg);
		lrc.process(lexAst);
		assertTrue(lrc.rules.containsKey("L1"));
		assertTrue(lrc.rules.containsKey("MA1"));
		for (Rule r : lrc.rules.values()) {
			lg.defineRule(r);
		}

		SymbolCollector lsc = new SymbolCollector(lg);
		lsc.process(lexAst);
		assertFalse(lsc.channelDefs.isEmpty());
		assertFalse(lsc.tokensDefs.isEmpty());

		BasicSemanticChecks lbsc = new BasicSemanticChecks(lg, lrc);
		lbsc.process();

		// Direct GrammarTreeVisitor base-class callbacks (including no-op defaults, astOperand, actionElement, traceIn/Out)
		final List<String> events = new ArrayList<String>();
		GrammarTreeVisitor rawVisitor = new GrammarTreeVisitor() {
			@Override
			public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
				super.discoverGrammar(root, ID);
				events.add("grammar:" + ID.getText());
			}

			@Override
			public void lexerCallCommand(int outerAltNumber, GrammarAST ID, GrammarAST arg) {
				super.lexerCallCommand(outerAltNumber, ID, arg);
				events.add("lexCall:" + ID.getText());
			}

			@Override
			public void lexerCommand(int outerAltNumber, GrammarAST ID) {
				super.lexerCommand(outerAltNumber, ID);
				events.add("lexCmd:" + ID.getText());
			}
		};
		assertNull(rawVisitor.getErrorManager());
		rawVisitor.visitGrammar(combinedAst);
		rawVisitor.visitGrammar(lexAst);
		assertTrue(events.contains("grammar:FullVisit"));
		assertTrue(events.contains("grammar:FullLexVisit"));
		assertTrue(events.contains("lexCall:channel"));
		assertTrue(events.contains("lexCmd:skip"));

		// Visit standalone rules in GrammarTreeVisitor that aren't reachable from grammarSpec:
		// astOperand (atom, ^(NOT blockSet), ^(NOT block)), actionElement (4 forms), block with ruleAction & ACTION
		rawVisitor.visit(term(ANTLRParser.TOKEN_REF, "ID"), "astOperand");
		GrammarAST notSet = tok(ANTLRParser.NOT, "~");
		GrammarAST set = tok(ANTLRParser.SET, "SET");
		set.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		GrammarAST range = tok(ANTLRParser.RANGE, "..");
		range.addChild(term(ANTLRParser.STRING_LITERAL, "'a'"));
		range.addChild(term(ANTLRParser.STRING_LITERAL, "'z'"));
		set.addChild(range);
		set.addChild(tok(ANTLRParser.LEXER_CHAR_SET, "[0-9]"));
		notSet.addChild(set);
		rawVisitor.visit(notSet, "astOperand");

		GrammarAST notBlk = tok(ANTLRParser.NOT, "~");
		BlockAST blkWithAct = new BlockAST(ANTLRParser.BLOCK);
		GrammarAST ruleAct = tok(ANTLRParser.AT, "@");
		ruleAct.addChild(tok(ANTLRParser.ID, "init"));
		ruleAct.addChild(act(ANTLRParser.ACTION, "{}"));
		blkWithAct.addChild(ruleAct);
		blkWithAct.addChild(act(ANTLRParser.ACTION, "{}"));
		AltAST altWithEps = new AltAST(ANTLRParser.ALT);
		altWithEps.addChild(tok(ANTLRParser.EPSILON, "EPSILON"));
		blkWithAct.addChild(altWithEps);
		notBlk.addChild(blkWithAct);
		rawVisitor.visit(notBlk, "astOperand");

		// actionElement 4 alternatives
		rawVisitor.visit(act(ANTLRParser.ACTION, "{a}"), "actionElement");
		ActionAST actOpt = act(ANTLRParser.ACTION, "{b}");
		actOpt.addChild(elemOptsAllForms());
		rawVisitor.visit(actOpt, "actionElement");
		rawVisitor.visit(pred("{p}?"), "actionElement");
		PredAST predOpt = pred("{q}?");
		predOpt.addChild(elemOptsAllForms());
		rawVisitor.visit(predOpt, "actionElement");

		// traceIn / traceOut with captured stderr
		PrintStream origErr = System.err;
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		try {
			System.setErr(new PrintStream(errBuf, true, "UTF-8"));
			rawVisitor.setTreeNodeStream(new CommonTreeNodeStream(new GrammarASTAdaptor(), term(ANTLRParser.TOKEN_REF, "ID")));
			rawVisitor.traceIn("rule", 1);
			rawVisitor.traceOut("rule", 1);
		}
		finally {
			System.setErr(origErr);
		}
		String traceOut = errBuf.toString("UTF-8");
		assertTrue(traceOut.contains("enter rule:"));
		assertTrue(traceOut.contains("exit rule:"));
		assertNotNull(rawVisitor.getTokenNames());
		assertEquals("org/antlr/v4/parse/GrammarTreeVisitor.g", rawVisitor.getGrammarFileName());
	}

	@Test
	public void testLegacyWalkersOnReducedAstAndEmptyPrequels() throws Exception {
		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool();
		tool.addListener(listener);

		// Grammar with NO prequels so prequelConstructs empty alt is taken, and SET nodes after reduction
		String minimal =
			"grammar NoPrequels;\n" +
			"r : ('a' | 'b' | ID | NUM) | ~('a' | 'b') ;\n" +
			"ID : 'a'..'z' | '0'..'9' ;\n" +
			"NUM : [0-9]+ ;\n";
		GrammarRootAST ast = tool.parseGrammarFromString(minimal);
		Grammar g = new Grammar(tool, ast);
		new GrammarTransformPipeline(g, tool).reduceBlocksToSets(ast);

		RuleCollector rc = new RuleCollector(g);
		rc.process(ast);
		for (Rule r : rc.rules.values()) {
			g.defineRule(r);
		}

		SymbolCollector sc = new SymbolCollector(g);
		sc.process(ast);
		assertTrue(sc.strings.contains("'a'"));
		assertTrue(sc.strings.contains("'b'"));

		// Also cover lexer setElement with STRING_LITERAL+opts, TOKEN_REF+opts in GrammarTreeVisitor
		GrammarAST set = tok(ANTLRParser.SET, "SET");
		TerminalAST sOpt = term(ANTLRParser.STRING_LITERAL, "'x'");
		sOpt.addChild(elemOptsAllForms());
		TerminalAST tOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tOpt.addChild(elemOptsAllForms());
		set.addChild(sOpt);
		set.addChild(tOpt);
		set.addChild(term(ANTLRParser.STRING_LITERAL, "'y'"));
		set.addChild(term(ANTLRParser.TOKEN_REF, "NUM"));
		GrammarAST range = tok(ANTLRParser.RANGE, "..");
		range.addChild(term(ANTLRParser.STRING_LITERAL, "'0'"));
		range.addChild(term(ANTLRParser.STRING_LITERAL, "'9'"));
		set.addChild(range);
		set.addChild(tok(ANTLRParser.LEXER_CHAR_SET, "[a-f]"));
		sc.visit(set, "blockSet");
		assertTrue(sc.strings.contains("'x'"));
		assertTrue(sc.strings.contains("'y'"));
		assertTrue(sc.strings.contains("'0'"));
		assertTrue(sc.strings.contains("'9'"));
	}

	@Test
	public void testLegacyWalkersSyntaxErrorRecovery() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar("grammar ErrRec; r : ID ; ID : 'a' ;", listener);
		ParserATNFactory factory = new ParserATNFactory(g);
		factory.createATN();
		factory.setCurrentRuleName("r");
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();

		// Unexpected token node triggers NoViableAltException / MismatchedTokenException recovery in each walker rule
		GrammarAST unexpected = tok(ANTLRParser.COLON, ":");
		GrammarAST unexpectedWithChild = tok(ANTLRParser.ASSIGN, "=");
		unexpectedWithChild.addChild(tok(ANTLRParser.ID, "k"));
		unexpectedWithChild.addChild(tok(ANTLRParser.COLON, ":"));

		GrammarAST badNot = tok(ANTLRParser.NOT, "~");
		badNot.addChild(tok(ANTLRParser.COLON, ":"));
		GrammarAST badDot = tok(ANTLRParser.DOT, ".");
		badDot.addChild(tok(ANTLRParser.ID, "G"));
		badDot.addChild(tok(ANTLRParser.COLON, ":"));
		GrammarAST badAlt = new AltAST(ANTLRParser.ALT);
		badAlt.addChild(tok(ANTLRParser.COLON, ":"));

		PrintStream origErr = System.err;
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
		try {
			System.setErr(new PrintStream(errBuf, true, "UTF-8"));

			// 1. ATNBuilder recovery paths across entry points
			int atnErrors = 0;
			ATNBuilder b1 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b1.ruleBlock(null); atnErrors += b1.getNumberOfSyntaxErrors();
			ATNBuilder b2 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b2.block(null); atnErrors += b2.getNumberOfSyntaxErrors();
			ATNBuilder b3 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b3.alternative(); atnErrors += b3.getNumberOfSyntaxErrors();
			ATNBuilder b4 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b4.lexerCommands(); atnErrors += b4.getNumberOfSyntaxErrors();
			ATNBuilder b5 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b5.lexerCommand(); atnErrors += b5.getNumberOfSyntaxErrors();
			ATNBuilder b6 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b6.lexerCommandExpr(); atnErrors += b6.getNumberOfSyntaxErrors();
			ATNBuilder b7 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b7.element(); atnErrors += b7.getNumberOfSyntaxErrors();
			ATNBuilder b8 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b8.astOperand(); atnErrors += b8.getNumberOfSyntaxErrors();
			ATNBuilder b9 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b9.labeledElement(); atnErrors += b9.getNumberOfSyntaxErrors();
			ATNBuilder b10 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b10.subrule(); atnErrors += b10.getNumberOfSyntaxErrors();
			ATNBuilder b11 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b11.blockSet(false); atnErrors += b11.getNumberOfSyntaxErrors();
			ATNBuilder b12 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b12.setElement(); atnErrors += b12.getNumberOfSyntaxErrors();
			ATNBuilder b13 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b13.atom(); atnErrors += b13.getNumberOfSyntaxErrors();
			ATNBuilder b14 = new ATNBuilder(new CommonTreeNodeStream(adaptor, badDot), factory);
			b14.atom(); atnErrors += b14.getNumberOfSyntaxErrors();
			ATNBuilder b15 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b15.ruleref(); atnErrors += b15.getNumberOfSyntaxErrors();
			ATNBuilder b16 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b16.range(); atnErrors += b16.getNumberOfSyntaxErrors();
			ATNBuilder b17 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b17.terminal(); atnErrors += b17.getNumberOfSyntaxErrors();
			ATNBuilder b18 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b18.elementOptions(); atnErrors += b18.getNumberOfSyntaxErrors();
			ATNBuilder b19 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpected), factory);
			b19.elementOption(); atnErrors += b19.getNumberOfSyntaxErrors();
			ATNBuilder b20 = new ATNBuilder(new CommonTreeNodeStream(adaptor, unexpectedWithChild), factory);
			b20.elementOption(); atnErrors += b20.getNumberOfSyntaxErrors();
			assertTrue("Expected ATNBuilder syntax errors on malformed ASTs", atnErrors >= 15);

			// 2. GrammarTreeVisitor recovery paths across entry points
			String[] gtvRules = new String[] {
				"grammarSpec", "prequelConstruct", "optionsSpec", "option", "optionValue",
				"delegateGrammars", "delegateGrammar", "tokensSpec", "tokenSpec",
				"channelsSpec", "channelSpec", "action", "rules", "mode",
				"lexerRule", "rule", "exceptionHandler", "finallyClause",
				"locals", "ruleReturns", "throwsSpec", "ruleAction", "ruleModifier",
				"lexerRuleBlock", "ruleBlock", "lexerAlternative", "lexerElements",
				"lexerElement", "labeledLexerElement", "lexerBlock", "lexerAtom",
				"actionElement", "alternative", "lexerCommand", "lexerCommandExpr",
				"element", "astOperand", "labeledElement", "subrule", "lexerSubrule",
				"blockSuffix", "ebnfSuffix", "atom", "blockSet", "setElement",
				"block", "ruleref", "range", "terminal", "elementOptions"
			};
			GrammarTreeVisitor gtv = new GrammarTreeVisitor();
			for (String ruleName : gtvRules) {
				gtv.visit(unexpected, ruleName);
			}
			gtv.visit(badNot, "element");
			gtv.visit(badNot, "astOperand");
			gtv.visit(badDot, "atom");
			gtv.visit(badAlt, "alternative");
			assertTrue("Expected GrammarTreeVisitor syntax errors", gtv.getNumberOfSyntaxErrors() > 0);
		}
		finally {
			System.setErr(origErr);
		}
		assertFalse(errBuf.toString("UTF-8").isEmpty());
	}
}
