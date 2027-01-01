/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.Tool;
import org.antlr.v4.semantics.BasicSemanticChecks;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.semantics.SymbolCollector;
import org.antlr.v4.test.tool.ToolTestSupport;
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
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.*;
import static org.junit.Assert.*;

/**
 * Consolidated coverage for ANTLR 3 generated {@link GrammarTreeVisitor}
 * (including {@link RuleCollector}, {@link SymbolCollector}, and
 * {@link BasicSemanticChecks} visitor walks): full combined/lexer constructs,
 * rare AST shapes, follow-set matrices, early exits, and rule catch recovery.
 */
public class TestLegacyGrammarTreeVisitor {

	private interface VisitorCall {
		void call(QuietGrammarTreeVisitor v) throws RecognitionException;
	}

	private static void assertRecovery(VisitorCall call, Object... nodes) throws Exception {
		QuietGrammarTreeVisitor v = new QuietGrammarTreeVisitor(nodesOf(nodes));
		call.call(v);
		assertFalse("Expected recognition error", v.errors.isEmpty());
	}

	private static TerminalAST str() {
		return term(ANTLRParser.STRING_LITERAL, "'a'");
	}

	private static TerminalAST tref() {
		return term(ANTLRParser.TOKEN_REF, "ID");
	}

	@Test
	public void testFullGrammarsSemanticVisitorsAndRareValidShapes() throws Exception {
		Tool tool = ToolTestSupport.newQuietTool(null);

		// 1. Rich combined grammar walked by RuleCollector, SymbolCollector, BasicSemanticChecks, and raw GrammarTreeVisitor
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
			"    | ~('a' | 'b') | ~(ID | NUM) | /* eps */\n" +
			"    ;\n" +
			"catch [Exception e] { c = 0; }\n" +
			"finally { b = c; }\n" +
			"r2[int z] : 'a'..'z' | ImpA.ID | ImpA.r3 ;\n" +
			"r3 : ID ;\nID : [a-z]+ ;\nNUM : '0'..'9'+ ;\n";

		GrammarRootAST combinedAst = tool.parseGrammarFromString(fullCombined);
		Grammar cg = new Grammar(tool, combinedAst);
		RuleCollector rc = new RuleCollector(cg);
		rc.process(combinedAst);
		for (Rule r : rc.rules.values()) {
			cg.defineRule(r);
		}
		assertTrue(rc.rules.containsKey("r1") && rc.rules.containsKey("ID"));
		SymbolCollector sc = new SymbolCollector(cg);
		sc.process(combinedAst);
		assertFalse(sc.rulerefs.isEmpty());
		assertFalse(sc.terminals.isEmpty());
		assertSame(cg.tool.errMgr, sc.getErrorManager());
		BasicSemanticChecks bsc = new BasicSemanticChecks(cg, rc);
		bsc.process();
		assertSame(cg.tool.errMgr, bsc.getErrorManager());

		// 2. Rich lexer grammar (modes, channels, commands, labels, options)
		String fullLex =
			"lexer grammar FullLexVisit;\noptions { caseInsensitive = false; }\ntokens { LT1 }\n" +
			"channels { LCH1, LCH2 }\n@members { int m; }\n" +
			"L1 options { caseInsensitive = true; } : x='a' y+='b' z=('c'|'d') 'e'..'z' [0-9] . .<flag> ~('x'|'y') { m++; } { m>=0 }? { m--; }" +
				"<flag> { m>=0 }?<fail='x'> ;\n" +
			"L2 : ('a' | 'b')? ('c' | 'd')* ('e' | 'f')+ ('g' | 'h') -> channel(LCH1), channel(2), skip ;\n" +
			"L3 : (options { k = 1; } : 'x' | ) ;\nfragment LFRAG : 'q' ;\nmode MODE_A;\nMA1 : 'z' -> popMode ;\n";
		GrammarRootAST lexAst = tool.parseGrammarFromString(fullLex);
		LexerGrammar lg = new LexerGrammar(tool, lexAst);
		RuleCollector lrc = new RuleCollector(lg);
		lrc.process(lexAst);
		for (Rule r : lrc.rules.values()) {
			lg.defineRule(r);
		}
		SymbolCollector lsc = new SymbolCollector(lg);
		lsc.process(lexAst);
		assertFalse(lsc.channelDefs.isEmpty());
		new BasicSemanticChecks(lg, lrc).process();

		// 3. Reduced AST with empty prequels + SET nodes
		GrammarRootAST minAst = tool.parseGrammarFromString(
			"grammar NoPrequels;\nr : ('a' | 'b' | ID | NUM) | ~('a' | 'b') ;\nID : 'a'..'z' | '0'..'9' ;\nNUM : [0-9]+ ;\n");
		Grammar mg = new Grammar(tool, minAst);
		new GrammarTransformPipeline(mg, tool).reduceBlocksToSets(minAst);
		RuleCollector mrc = new RuleCollector(mg);
		mrc.process(minAst);
		for (Rule r : mrc.rules.values()) {
			mg.defineRule(r);
		}
		SymbolCollector msc = new SymbolCollector(mg);
		msc.process(minAst);
		assertTrue(msc.strings.contains("'a'") && msc.strings.contains("'b'"));

		// 4. Base GrammarTreeVisitor callbacks, standalone rules, rare AST shapes, traceIn/Out
		final List<String> events = new ArrayList<String>();
		GrammarTreeVisitor raw = new GrammarTreeVisitor() {
			@Override public void discoverGrammar(GrammarRootAST root, GrammarAST ID) {
				super.discoverGrammar(root, ID);
				events.add("g:" + ID.getText());
			}
			@Override public void lexerCallCommand(int alt, GrammarAST ID, GrammarAST arg) {
				super.lexerCallCommand(alt, ID, arg);
				events.add("lc:" + ID.getText());
			}
			@Override public void lexerCommand(int alt, GrammarAST ID) {
				super.lexerCommand(alt, ID);
				events.add("cmd:" + ID.getText());
			}
			@Override public void actionInAlt(ActionAST action) {
				super.actionInAlt(action);
				events.add("act");
			}
			@Override public void tokenRef(TerminalAST ref) {
				super.tokenRef(ref);
				events.add("tr:" + ref.getText());
			}
			@Override public void stringRef(TerminalAST ref) {
				super.stringRef(ref);
				events.add("sr:" + ref.getText());
			}
			@Override public void ruleRef(GrammarAST ref, ActionAST arg) {
				super.ruleRef(ref, arg);
				events.add("rr:" + ref.getText());
			}
			@Override public void elementOption(GrammarASTWithOptions t, GrammarAST ID, GrammarAST val) {
				super.elementOption(t, ID, val);
				events.add("eo:" + ID.getText());
			}
		};
		assertNull(raw.getErrorManager());
		assertNotNull(raw.getTokenNames());
		assertEquals("org/antlr/v4/parse/GrammarTreeVisitor.g", raw.getGrammarFileName().replace('\\', '/'));
		raw.visitGrammar(combinedAst);
		raw.visitGrammar(lexAst);
		assertTrue(events.contains("g:FullVisit") && events.contains("lc:channel") && events.contains("cmd:skip"));

		// astOperand: atom, ^(NOT blockSet), ^(NOT block)
		raw.visit(tref(), "astOperand");
		TerminalAST sOpt = term(ANTLRParser.STRING_LITERAL, "'x'");
		sOpt.addChild(elemOptsAll());
		TerminalAST tOpt = term(ANTLRParser.TOKEN_REF, "ID");
		tOpt.addChild(elemOptsAll());
		GrammarAST setNode = tree(ANTLRParser.SET, "SET", sOpt, tOpt, term(ANTLRParser.STRING_LITERAL, "'y'"),
			term(ANTLRParser.TOKEN_REF, "NUM"),
			tree(ANTLRParser.RANGE, "..", term(ANTLRParser.STRING_LITERAL, "'0'"), term(ANTLRParser.STRING_LITERAL, "'9'")),
			node(ANTLRParser.LEXER_CHAR_SET, "[a-f]"));
		raw.visit(tree(ANTLRParser.NOT, "~", setNode.dupTree()), "astOperand");
		msc.visit(setNode, "blockSet");
		assertTrue(msc.strings.contains("'x'") && msc.strings.contains("'0'"));

		BlockAST blkWithAct = block(tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "init"), act("{}")),
			act("{}"), alt(node(ANTLRParser.EPSILON, "EPSILON")));
		raw.visit(tree(ANTLRParser.NOT, "~", blkWithAct), "astOperand");
		raw.visit(tree(ANTLRParser.NOT, "~", block(alt(term(ANTLRParser.STRING_LITERAL, "'z'")))), "element");
		assertTrue(events.contains("sr:'z'"));

		// actionElement 4 forms, alternative with elemOpts+EPSILON, DOT+terminal, ruleModifier 4 forms
		ActionAST actOpt = act("{b}");
		actOpt.addChild(elemOptsAll());
		PredAST predOpt = pred("{q}?");
		predOpt.addChild(elemOptsAll());
		raw.visit(act("{a}"), "actionElement");
		raw.visit(actOpt.dupTree(), "actionElement");
		raw.visit(pred("{p}?"), "actionElement");
		raw.visit(predOpt, "actionElement");
		raw.visit(actOpt, "element");
		raw.visit(alt(elemOptsAll(), node(ANTLRParser.EPSILON, "EPSILON")), "alternative");
		raw.visit(tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), term(ANTLRParser.TOKEN_REF, "ID")), "atom");
		raw.visit(tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), term(ANTLRParser.STRING_LITERAL, "'q'")), "atom");
		for (int mod : new int[] { ANTLRParser.PUBLIC, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED, ANTLRParser.FRAGMENT }) {
			raw.visit(node(mod, "mod"), "ruleModifier");
		}
		assertEquals(0, raw.getNumberOfSyntaxErrors());

		// Unknown rule name via visit() with ErrorManager vs null ErrorManager, plus traceIn/traceOut
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			raw.visit(tref(), "noSuchRule");
			raw.setTreeNodeStream(streamOf(tref()));
			raw.traceIn("rule", 1);
			raw.traceOut("rule", 1);
			assertTrue(std.err().contains("enter rule:") && std.err().contains("exit rule:"));
		}
		QuietGrammarTreeVisitor withErrMgr = new QuietGrammarTreeVisitor(streamOf(tok(ANTLRParser.COLON)), tool.errMgr);
		withErrMgr.visit(tok(ANTLRParser.COLON), "noSuchRule");
		withErrMgr.visit(tok(ANTLRParser.COLON), "rule");
		assertSame(tool.errMgr, withErrMgr.getErrorManager());
	}

	@Test
	public void testLookaheadEarlyExitCatchAndFollowSetMatrices() throws Exception {
		GrammarAST colon = tok(ANTLRParser.COLON);
		GrammarAST iTok = tok(ANTLRParser.INT);

		// 1. EarlyExitException & LA(2)/LA(3)/LA(4) NoViableAltException recovery
		assertRecovery(v -> v.prequelConstructs(), iTok);
		assertRecovery(v -> v.optionsSpec(), tok(ANTLRParser.OPTIONS), down(), iTok, up());
		assertRecovery(v -> v.alternative(), new AltAST(ANTLRParser.ALT), down(), iTok, up());
		assertRecovery(v -> v.blockSet(), tok(ANTLRParser.SET), down(), iTok, up());
		assertRecovery(v -> v.block(), new BlockAST(ANTLRParser.BLOCK), down(), iTok, up());
		assertRecovery(v -> v.rules(), tok(ANTLRParser.RULES), down(), iTok, up());
		assertRecovery(v -> v.lexerElements(), iTok);
		assertRecovery(v -> v.elementOptions(), tok(ANTLRParser.ELEMENT_OPTIONS), down(), iTok, up());
		assertRecovery(v -> v.element(), act(), iTok);
		assertRecovery(v -> v.element(), pred("{t}?"), iTok);
		assertRecovery(v -> v.element(), tok(ANTLRParser.NOT), iTok);
		assertRecovery(v -> v.lexerElement(), act(), iTok);
		assertRecovery(v -> v.lexerElement(), pred("{t}?"), iTok);
		assertRecovery(v -> v.actionElement(), act(), iTok);
		assertRecovery(v -> v.actionElement(), pred("{t}?"), iTok);
		assertRecovery(v -> v.lexerAtom(), tok(ANTLRParser.WILDCARD), iTok);
		assertRecovery(v -> v.astOperand(), str(), iTok);
		assertRecovery(v -> v.astOperand(), tref(), iTok);
		assertRecovery(v -> v.atom(), tok(ANTLRParser.DOT), down(), iTok, up());
		assertRecovery(v -> v.atom(), tok(ANTLRParser.DOT), iTok);
		assertRecovery(v -> v.atom(), tok(ANTLRParser.WILDCARD), iTok);
		assertRecovery(v -> v.terminal(), str(), iTok);
		assertRecovery(v -> v.terminal(), tref(), iTok);
		assertRecovery(v -> v.elementOption(tref()), tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.ID), colon, up());
		assertRecovery(v -> v.elementOption(tref()), tok(ANTLRParser.ASSIGN), down(), colon, up());
		assertRecovery(v -> v.elementOption(tref()), tok(ANTLRParser.ASSIGN), colon);
		assertRecovery(v -> v.elementOption(tref()), colon);
		assertRecovery(v -> v.exceptionGroup(), tok(ANTLRParser.CATCH), colon);
		assertRecovery(v -> v.lexerOuterAlternative(), new AltAST(ANTLRParser.COLON));
		assertRecovery(v -> v.outerAlternative(), new AltAST(ANTLRParser.COLON));

		// 2. Direct rule catch blocks across all no-arg rules + malformed child trees
		String[] allRules = {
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
		int ruleErrors = 0;
		for (String ruleName : allRules) {
			GrammarAST badNode = "alternative".equals(ruleName) ? new AltAST(ANTLRParser.COLON) : colon;
			QuietGrammarTreeVisitor v = new QuietGrammarTreeVisitor(nodesOf(badNode));
			v.visit(badNode, ruleName);
			ruleErrors += v.errors.size();
		}
		assertTrue("expected errors across allRules, got " + ruleErrors, ruleErrors >= 45);

		// LA(2)/LA(3) broken-child recovery across rules
		GrammarAST badAt = tree(ANTLRParser.AT, "@", node(ANTLRParser.ID, "a"), colon.dupNode());
		GrammarAST badAct = act();
		badAct.addChild(colon.dupNode());
		GrammarAST badPred = pred("{t}?");
		badPred.addChild(colon.dupNode());
		GrammarAST badTok = tref();
		badTok.addChild(colon.dupNode());
		GrammarAST badStr = str();
		badStr.addChild(colon.dupNode());
		GrammarAST badRr = ruleRef("r");
		badRr.addChild(colon.dupNode());
		GrammarAST badRrArg = ruleRef("r");
		badRrArg.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		badRrArg.addChild(colon.dupNode());
		GrammarAST badWc = node(ANTLRParser.WILDCARD, ".");
		badWc.addChild(colon.dupNode());
		GrammarAST badDot = tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "Imp"), colon.dupNode());
		GrammarAST badAssign = tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), colon.dupNode());
		GrammarAST badNot = tree(ANTLRParser.NOT, "~", colon.dupNode());
		GrammarAST badLaa = tree(ANTLRParser.LEXER_ALT_ACTION, "LAA", colon.dupNode());
		GrammarAST badLac = tree(ANTLRParser.LEXER_ACTION_CALL, "LAC", node(ANTLRParser.ID, "mode"), colon.dupNode());
		GrammarAST emptyMods = tree(ANTLRParser.RULE, "RULE", ruleRef("r"), tok(ANTLRParser.RULEMODIFIERS),
			block(alt(str())));
		Object[][] brokenPairs = {
			{ badAt, "action" }, { badAct, "actionElement" }, { badPred, "actionElement" },
			{ badAct, "element" }, { badPred, "element" }, { badNot, "element" }, { badTok, "element" },
			{ badStr, "element" }, { badRr, "element" }, { badWc, "element" }, { badDot, "element" },
			{ badTok, "lexerAtom" }, { badStr, "lexerAtom" }, { badWc, "lexerAtom" }, { badNot, "lexerAtom" },
			{ badTok, "atom" }, { badStr, "atom" }, { badRr, "atom" }, { badWc, "atom" }, { badDot, "atom" },
			{ badRr, "ruleref" }, { badRrArg, "ruleref" }, { badTok, "terminal" }, { badStr, "terminal" },
			{ badAssign, "elementOption" }, { badLaa, "lexerAlternative" }, { badLac, "lexerCommand" },
			{ badAssign, "labeledElement" }, { badAssign, "labeledLexerElement" },
			{ badTok, "astOperand" }, { badStr, "astOperand" }, { badNot, "astOperand" },
			{ emptyMods, "rule" }, { tree(ANTLRParser.IMPORT, "IMPORT"), "delegateGrammars" },
			{ tree(ANTLRParser.TOKENS_SPEC, "TOKENS_SPEC"), "tokensSpec" }
		};
		for (Object[] bp : brokenPairs) {
			QuietGrammarTreeVisitor v = new QuietGrammarTreeVisitor(streamOf((GrammarAST) bp[0]));
			if ("elementOption".equals(bp[1])) {
				v.elementOption(tref());
			}
			else {
				v.visit((GrammarAST) bp[0], (String) bp[1]);
			}
			assertFalse("Expected recovery errors for " + bp[1], v.errors.isEmpty());
		}

		// 3. Follow-set disjunction matrices (parser, lexer, setElement) + valid edge shapes
		int[] parserFollow = {
			Token.UP, ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.DOT,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.RULE_REF,
			ANTLRParser.SEMPRED, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF,
			ANTLRParser.BLOCK, ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL,
			ANTLRParser.POSITIVE_CLOSURE, ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : parserFollow) {
			QuietGrammarTreeVisitor v1 = new QuietGrammarTreeVisitor(nodesOf(act(), tok(ft)));
			v1.element();
			assertTrue(v1.errors.isEmpty());
			QuietGrammarTreeVisitor v2 = new QuietGrammarTreeVisitor(nodesOf(pred("{t}?"), tok(ft)));
			v2.element();
			assertTrue(v2.errors.isEmpty());
			QuietGrammarTreeVisitor v3 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.WILDCARD), tok(ft)));
			v3.atom();
			assertTrue(v3.errors.isEmpty());
			QuietGrammarTreeVisitor v4 = new QuietGrammarTreeVisitor(nodesOf(str(), tok(ft)));
			v4.terminal();
			assertTrue(v4.errors.isEmpty());
			QuietGrammarTreeVisitor v5 = new QuietGrammarTreeVisitor(nodesOf(tref(), tok(ft)));
			v5.terminal();
			assertTrue(v5.errors.isEmpty());
		}
		int[] lexerFollow = {
			Token.UP, ANTLRParser.ACTION, ANTLRParser.ASSIGN, ANTLRParser.LEXER_CHAR_SET,
			ANTLRParser.NOT, ANTLRParser.PLUS_ASSIGN, ANTLRParser.RANGE, ANTLRParser.SEMPRED,
			ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF, ANTLRParser.BLOCK,
			ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL, ANTLRParser.POSITIVE_CLOSURE,
			ANTLRParser.SET, ANTLRParser.WILDCARD
		};
		for (int ft : lexerFollow) {
			QuietGrammarTreeVisitor v1 = new QuietGrammarTreeVisitor(nodesOf(act(), tok(ft)));
			v1.lexerElement();
			assertTrue(v1.errors.isEmpty());
			QuietGrammarTreeVisitor v2 = new QuietGrammarTreeVisitor(nodesOf(pred("{t}?"), tok(ft)));
			v2.lexerElement();
			assertTrue(v2.errors.isEmpty());
			QuietGrammarTreeVisitor v3 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.WILDCARD), tok(ft)));
			v3.lexerAtom();
			assertTrue(v3.errors.isEmpty());
		}
		for (int ft : new int[] { Token.UP, ANTLRParser.STRING_LITERAL, ANTLRParser.TOKEN_REF, ANTLRParser.RANGE, ANTLRParser.LEXER_CHAR_SET }) {
			QuietGrammarTreeVisitor v1 = new QuietGrammarTreeVisitor(nodesOf(str(), tok(ft)));
			v1.setElement();
			assertTrue(v1.errors.isEmpty());
			QuietGrammarTreeVisitor v2 = new QuietGrammarTreeVisitor(nodesOf(tref(), tok(ft)));
			v2.setElement();
			assertTrue(v2.errors.isEmpty());
		}
	}

	@Test
	public void testScriptedValidEdgesRemainingRecoveryAndThrowingFinallyPaths() throws Exception {
		GrammarAST colon = tok(ANTLRParser.COLON);
		GrammarAST iTok = tok(ANTLRParser.INT);

		// Valid scripted edge cases: option, labeledLexerElement, lexerCommand, ruleref, actionElement EOF, empty channels/mode, 4 rule modifiers
		QuietGrammarTreeVisitor vOpt = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.ID), tok(ANTLRParser.STRING_LITERAL), up()));
		vOpt.option();
		assertTrue(vOpt.errors.isEmpty());
		QuietGrammarTreeVisitor vLle = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.PLUS_ASSIGN), down(), tok(ANTLRParser.ID),
			new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), up(), up()));
		vLle.labeledLexerElement();
		assertTrue(vLle.errors.isEmpty());
		QuietGrammarTreeVisitor vLc = new QuietGrammarTreeVisitor(
			nodesOf(tok(ANTLRParser.LEXER_ACTION_CALL), down(), tok(ANTLRParser.ID), tok(ANTLRParser.INT), up()));
		vLc.lexerCommand();
		assertTrue(vLc.errors.isEmpty());
		QuietGrammarTreeVisitor vRr1 = new QuietGrammarTreeVisitor(nodesOf(ruleRef("r"), down(),
			new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")), tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(), up()));
		vRr1.ruleref();
		assertTrue(vRr1.errors.isEmpty());
		QuietGrammarTreeVisitor vRr2 = new QuietGrammarTreeVisitor(nodesOf(ruleRef("r"), down(),
			tok(ANTLRParser.ELEMENT_OPTIONS), down(), tok(ANTLRParser.ID), up(), up()));
		vRr2.ruleref();
		assertTrue(vRr2.errors.isEmpty());
		QuietGrammarTreeVisitor vAe1 = new QuietGrammarTreeVisitor(nodesOf(act()));
		vAe1.actionElement();
		assertTrue(vAe1.errors.isEmpty());
		QuietGrammarTreeVisitor vAe2 = new QuietGrammarTreeVisitor(nodesOf(pred("{t}?")));
		vAe2.actionElement();
		assertTrue(vAe2.errors.isEmpty());
		QuietGrammarTreeVisitor vCh1 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.CHANNELS)));
		vCh1.channelsSpec();
		assertTrue(vCh1.errors.isEmpty());
		QuietGrammarTreeVisitor vCh2 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.CHANNELS), down(), up()));
		vCh2.channelsSpec();
		assertTrue(vCh2.errors.isEmpty());
		QuietGrammarTreeVisitor vMd = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.MODE), down(), tok(ANTLRParser.ID), up()));
		vMd.mode();
		assertTrue(vMd.errors.isEmpty());
		for (int mod : new int[] { ANTLRParser.FRAGMENT, ANTLRParser.PRIVATE, ANTLRParser.PROTECTED, ANTLRParser.PUBLIC }) {
			QuietGrammarTreeVisitor vMod = new QuietGrammarTreeVisitor(nodesOf(new RuleAST(ANTLRParser.RULE), down(), ruleRef("r"),
				tok(ANTLRParser.RULEMODIFIERS), down(), tok(mod), up(),
				new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), up(), up()));
			vMod.rule();
			assertTrue(vMod.errors.isEmpty());
			QuietGrammarTreeVisitor vLexMod = new QuietGrammarTreeVisitor(nodesOf(new RuleAST(ANTLRParser.RULE), down(), term(ANTLRParser.TOKEN_REF, "L"),
				tok(ANTLRParser.RULEMODIFIERS), down(), tok(mod), up(),
				new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), up(), up()));
			vLexMod.lexerRule();
			assertEquals(mod == ANTLRParser.FRAGMENT, vLexMod.errors.isEmpty());
		}
		QuietGrammarTreeVisitor vLexFrag = new QuietGrammarTreeVisitor(nodesOf(new RuleAST(ANTLRParser.RULE), down(), term(ANTLRParser.TOKEN_REF, "L"),
			tok(ANTLRParser.RULEMODIFIERS), down(), tok(ANTLRParser.FRAGMENT), up(),
			new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), up(), up()));
		vLexFrag.lexerRule();
		assertTrue(vLexFrag.errors.isEmpty());

		// Remaining branches: getDelegates, enterPrequelConstruct, empty required loops, lexerAtom RULE_REF, setElement NVAE, follow EOF/EPSILON
		assertEquals(0, vLexFrag.getDelegates().length);
		new GrammarTreeVisitor() {
			void callEnter() { enterPrequelConstruct(null); }
		}.callEnter();
		assertRecovery(v -> v.delegateGrammars(), tok(ANTLRParser.IMPORT), down(), colon, up());
		assertRecovery(v -> v.tokensSpec(), tok(ANTLRParser.TOKENS_SPEC), down(), colon, up());
		assertRecovery(v -> v.rule(), new RuleAST(ANTLRParser.RULE), down(), ruleRef("r"), tok(ANTLRParser.RULEMODIFIERS), down(), colon, up(), up());
		assertRecovery(v -> v.throwsSpec(), tok(ANTLRParser.THROWS), down(), colon, up());
		assertRecovery(v -> v.ruleBlock(), new BlockAST(ANTLRParser.BLOCK), down(), colon, up());
		assertRecovery(v -> v.lexerRuleBlock(), new BlockAST(ANTLRParser.BLOCK), down(), colon, up());
		assertRecovery(v -> v.lexerBlock(), new BlockAST(ANTLRParser.BLOCK), down(), colon, up());
		assertRecovery(v -> v.lexerAlternative(), tok(ANTLRParser.LEXER_ALT_ACTION), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), colon, up());
		assertRecovery(v -> v.setElement(), str(), iTok);
		assertRecovery(v -> v.setElement(), tref(), iTok);
		assertRecovery(v -> v.ruleModifier(), iTok);
		assertRecovery(v -> v.ruleModifier(), tok(ANTLRParser.WILDCARD));
		assertRecovery(v -> v.ebnfSuffix(), iTok);
		assertRecovery(v -> v.ebnfSuffix(), tok(ANTLRParser.WILDCARD));
		assertRecovery(v -> v.blockSuffix(), iTok);
		assertRecovery(v -> v.blockSuffix(), tok(ANTLRParser.WILDCARD));
		QuietGrammarTreeVisitor vLexRr = new QuietGrammarTreeVisitor(nodesOf(ruleRef("r"), up()));
		vLexRr.lexerAtom();
		assertTrue(vLexRr.errors.isEmpty());
		QuietGrammarTreeVisitor vLexEps = new QuietGrammarTreeVisitor(nodesOf(act(), tok(ANTLRParser.EPSILON)));
		vLexEps.lexerElement();
		assertTrue(vLexEps.errors.isEmpty());
		QuietGrammarTreeVisitor vAtomEof = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.WILDCARD), eof()));
		vAtomEof.atom();
		assertTrue(vAtomEof.errors.isEmpty());
		QuietGrammarTreeVisitor vTermEof = new QuietGrammarTreeVisitor(nodesOf(str(), eof()));
		vTermEof.terminal();
		assertTrue(vTermEof.errors.isEmpty());
		QuietGrammarTreeVisitor vTermEps = new QuietGrammarTreeVisitor(nodesOf(str(), tok(ANTLRParser.EPSILON)));
		vTermEps.terminal();
		assertTrue(vTermEps.errors.isEmpty());
		assertRecovery(v -> v.labeledLexerElement(), tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.ID), colon, up());
		assertRecovery(v -> v.labeledElement(), tok(ANTLRParser.ASSIGN), down(), tok(ANTLRParser.ID), colon, up());
		assertRecovery(v -> v.subrule(), new BlockAST(ANTLRParser.BLOCK), down(), colon, up());
		assertRecovery(v -> v.lexerSubrule(), new BlockAST(ANTLRParser.BLOCK), down(), colon, up());
		new GrammarTreeVisitor() {
			void callExit() { exitPrequelConstruct(null); }
		}.callExit();
		assertRecovery(v -> v.prequelConstructs(), tok(ANTLRParser.AT), down(), colon, up());
		assertRecovery(v -> v.lexerAlternative(), new AltAST(ANTLRParser.ALT), down(), colon, up());
		QuietGrammarTreeVisitor vLleBlk = new QuietGrammarTreeVisitor(streamOf(tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), block(alt(str())))));
		vLleBlk.labeledLexerElement();
		assertTrue(vLleBlk.errors.isEmpty());
		QuietGrammarTreeVisitor vLeBlk = new QuietGrammarTreeVisitor(streamOf(tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), block(alt(str())))));
		vLeBlk.labeledElement();
		assertTrue(vLeBlk.errors.isEmpty());
		for (int q : new int[] { ANTLRParser.CLOSURE, ANTLRParser.OPTIONAL, ANTLRParser.POSITIVE_CLOSURE }) {
			QuietGrammarTreeVisitor vs = new QuietGrammarTreeVisitor(streamOf(tree(q, "?", block(alt(str())))));
			vs.subrule();
			assertTrue(vs.errors.isEmpty());
			QuietGrammarTreeVisitor vls = new QuietGrammarTreeVisitor(streamOf(tree(q, "?", block(alt(str())))));
			vls.lexerSubrule();
			assertTrue(vls.errors.isEmpty());
		}
		assertRecovery(v -> v.subrule(), tok(ANTLRParser.WILDCARD));
		assertRecovery(v -> v.lexerSubrule(), tok(ANTLRParser.WILDCARD));
		// labeledLexerElement (L2798) & astOperand (L3763) full token-set arms
		for (GrammarAST rhs : new GrammarAST[] { node(ANTLRParser.LEXER_CHAR_SET, "[a-z]"),
			tree(ANTLRParser.NOT, "~", tree(ANTLRParser.SET, "SET", str())),
			tree(ANTLRParser.RANGE, "..", str(), term(ANTLRParser.STRING_LITERAL, "'z'")),
			ruleRef("r"), str(), tref(), tree(ANTLRParser.SET, "SET", str()), tok(ANTLRParser.WILDCARD) }) {
			QuietGrammarTreeVisitor v = new QuietGrammarTreeVisitor(streamOf(tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "x"), rhs)));
			v.labeledLexerElement();
			assertTrue(v.errors.isEmpty());
		}
		for (GrammarAST op : new GrammarAST[] { tree(ANTLRParser.DOT, ".", node(ANTLRParser.ID, "G"), tref()),
			ruleRef("r"), str(), tref(), tree(ANTLRParser.SET, "SET", str()), tok(ANTLRParser.WILDCARD) }) {
			QuietGrammarTreeVisitor v = new QuietGrammarTreeVisitor(streamOf(op));
			v.astOperand();
			assertTrue(v.errors.isEmpty());
		}
		// Trigger finally exception-exit paths in lexerRule, rule, exceptionHandler, atom, blockSet, terminal
		GrammarTreeVisitor throwing = new GrammarTreeVisitor() {
			@Override public void discoverLexerRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers, GrammarAST block) { throw new RuntimeException("boom"); }
			@Override public void discoverRule(RuleAST rule, GrammarAST ID, List<GrammarAST> modifiers, ActionAST arg, ActionAST returns,
				GrammarAST thrws, GrammarAST options, ActionAST locals, List<GrammarAST> actions, GrammarAST block) { throw new RuntimeException("boom"); }
			@Override public void ruleCatch(GrammarAST arg, ActionAST action) { throw new RuntimeException("boom"); }
			@Override public void stringRef(TerminalAST ref) { throw new RuntimeException("boom"); }
		};
		for (int i = 0; i < 6; i++) {
			try {
				if (i == 0) {
					throwing.setTreeNodeStream(nodesOf(new RuleAST(ANTLRParser.RULE), down(), term(ANTLRParser.TOKEN_REF, "L"),
						new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), up(), up()));
					throwing.lexerRule();
				}
				else if (i == 1) {
					throwing.setTreeNodeStream(nodesOf(new RuleAST(ANTLRParser.RULE), down(), ruleRef("r"),
						new BlockAST(ANTLRParser.BLOCK), down(), new AltAST(ANTLRParser.ALT), down(), str(), up(), up(), up()));
					throwing.rule();
				}
				else if (i == 2) {
					throwing.setTreeNodeStream(nodesOf(tok(ANTLRParser.CATCH), down(), new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "E e")), act(), up()));
					throwing.exceptionHandler();
				}
				else if (i == 3) {
					throwing.setTreeNodeStream(nodesOf(str(), up()));
					throwing.atom();
				}
				else if (i == 4) {
					throwing.setTreeNodeStream(nodesOf(tok(ANTLRParser.SET), down(), str(), up()));
					throwing.blockSet();
				}
				else {
					throwing.setTreeNodeStream(nodesOf(str(), up()));
					throwing.terminal();
				}
				fail("Expected RuntimeException(\"boom\") for case " + i);
			}
			catch (RuntimeException expected) {
				assertEquals("boom", expected.getMessage());
			}
		}
	}

	@Test
	public void testDfaDescriptionsAndQualifiedRuleAtom() throws Exception {
		QuietGrammarTreeVisitor v = new QuietGrammarTreeVisitor(nodesOf(
			tok(ANTLRParser.DOT), down(), node(ANTLRParser.ID, "Imp"), new org.antlr.v4.tool.ast.RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub")), up()));
		v.atom();
		assertTrue(v.errors.isEmpty());
		QuietGrammarTreeVisitor err = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.COLON)));
		err.terminal();
		err.setTreeNodeStream(nodesOf(tok(ANTLRParser.COLON)));
		err.ruleref();
		assertFalse(err.errors.isEmpty());
		GrammarTreeVisitor throwing = new GrammarTreeVisitor(nodesOf(new org.antlr.v4.tool.ast.RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")))) {
			@Override public void ruleRef(GrammarAST ref, ActionAST arg) { throw new RuntimeException("boom"); }
		};
		try {
			throwing.ruleref();
			fail("Expected RuntimeException(\"boom\")");
		}
		catch (RuntimeException expected) {
			assertEquals("boom", expected.getMessage());
		}
		assertTrue(invokeDfaDescriptions(v) > 0);
	}
}
