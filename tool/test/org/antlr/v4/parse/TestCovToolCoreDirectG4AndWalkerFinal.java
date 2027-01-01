/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietGrammarTreeVisitor;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.alt;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.node;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.nodesOf;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.ruleRef;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.term;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tok;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tree;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Final Iteration 5 tail line and branch coverage for
 * {@link GrammarTreeVisitorSupport}, {@link DirectG4Parser},
 * {@link DirectG4RuleParser}, {@link DirectGrammarAstWalker},
 * and {@link Antlr3GrammarParserFallback}.
 */
public class TestCovToolCoreDirectG4AndWalkerFinal {

	@Test
	public void testVisitorSupportDirectG4FallbackAndAstWalkerFinal() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. GrammarTreeVisitorSupport: cover all 4 missing switch cases -> 0 L_miss (100% Line!)
		//    ("prequelConstructs", "exceptionGroup", "outerAlternative", "lexerOuterAlternative")
		GrammarAST optAst = tree(ANTLRParser.OPTIONS, "options",
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k"), node(ANTLRParser.ID, "v")));
		QuietGrammarTreeVisitor v1 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.SEMI)), tool.errMgr);
		GrammarTreeVisitorSupport.visit(v1, optAst, "prequelConstructs");
		assertEquals(0, v1.errors.size());

		GrammarAST excAst = tree(ANTLRParser.FINALLY, "finally", new org.antlr.v4.tool.ast.ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		QuietGrammarTreeVisitor v2 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.SEMI)), tool.errMgr);
		GrammarTreeVisitorSupport.visit(v2, excAst, "exceptionGroup");
		assertEquals(0, v2.errors.size());

		AltAST pAlt = alt(term(ANTLRParser.STRING_LITERAL, "'a'"));
		QuietGrammarTreeVisitor v3 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.SEMI)), tool.errMgr);
		GrammarTreeVisitorSupport.visit(v3, pAlt, "outerAlternative");
		assertEquals(0, v3.errors.size());

		AltAST lAlt = alt(term(ANTLRParser.STRING_LITERAL, "'a'"));
		QuietGrammarTreeVisitor v4 = new QuietGrammarTreeVisitor(nodesOf(tok(ANTLRParser.SEMI)), tool.errMgr);
		GrammarTreeVisitorSupport.visit(v4, lAlt, "lexerOuterAlternative");
		assertEquals(0, v4.errors.size());

		// 2. DirectG4Parser remaining lines (L203, L316-317, L351 -> 0 L_miss!):
		//    - empty channels {} (L316-317)
		//    - custom action scope @myScope::header { } (L351)
		//    - unknown prequel construct 'grammar BadP; 123 ;' (L203)
		GrammarRootAST emptyCh = DirectG4Parser.tryParse(null, new ANTLRStringStream(
			"lexer grammar EmptyCh; channels { } A : 'a' ;"));
		assertNotNull("empty channels {} must parse on fast path", emptyCh);

		GrammarRootAST customScope = DirectG4Parser.tryParse(null, new ANTLRStringStream(
			"grammar CustomScp; @myScope::header { } s : 'a' ;"));
		assertNotNull("@myScope::header must parse on fast path", customScope);

		ANTLRStringStream badPreq = new ANTLRStringStream("grammar BadPreq; 123 ;");
		assertNull(DirectG4Parser.tryParse(null, badPreq));
		assertEquals(0, badPreq.index());

		// 3. DirectG4RuleParser remaining lines (L716, L830 -> 0 L_miss!) + branches (L625, L763, L782, L818-825):
		//    - ~123 in notSet -> L716 Fallback
		//    - scanTemplateArg with ~'a'..'b', ~'a'<k=v>, ~ID<k=v>, ~[a-z]
		//    - direct scanBalanced with non-matching openTok -> L830 return -1
		ANTLRStringStream badNot = new ANTLRStringStream("grammar BadNotSet; s : ~123 ;");
		assertNull(DirectG4Parser.tryParse(null, badNot));
		assertEquals(0, badNot.index());

		GrammarRootAST tmplNot = DirectG4Parser.tryParse(null, new ANTLRStringStream(
			"grammar TmplNot; r<X> : X ; s : r<~'a'..'b'> r<~'a'> r<~ID<k=v>> r<~'a'<k=v>> ; ID : 'x' ;"));
		assertNotNull(tmplNot);

		DirectG4TokenStream ts = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar Z; s : ID ;"));
		DirectG4Parser parser = new DirectG4Parser(ts);
		DirectG4RuleParser ruleParser = new DirectG4RuleParser(parser);
		DirectG4ElementParser elemParser = new DirectG4ElementParser(parser, ruleParser);
		Method scanBalM = DirectG4ElementParser.class.getDeclaredMethod(
			"scanBalanced", int.class, int.class, int.class);
		scanBalM.setAccessible(true);
		assertEquals(Integer.valueOf(-1), scanBalM.invoke(elemParser, 1, ANTLRParser.LPAREN, ANTLRParser.RPAREN));

		// 4. DirectGrammarAstWalker remaining lines (L218, L417-418 -> 0 L_miss!) + branches:
		//    - Parser rule carrying RULE_PARAMS hits L417-418 (idx++)
		//    - Unknown prequel AST child hits L218 UnsupportedAstShape
		DirectGrammarAstHandler noopHandler = new DirectGrammarAstHandler() { };
		GrammarRootAST paramRoot = tool.parse("WalkParam.g4", new ANTLRStringStream(
			"grammar WalkParam; r<X> @inline : X ; s : r<ID> ; ID : [a-z]+ ;"));
		assertNotNull(paramRoot);
		DirectGrammarAstWalker.visitGrammar(paramRoot, noopHandler);
		assertEquals("WalkParam", noopHandler.grammarName);

		GrammarRootAST weirdRoot = tool.parse("WalkWeird.g4", new ANTLRStringStream("grammar WalkWeird; s : ID ; ID : 'a' ;"));
		weirdRoot.insertChild(1, tok(ANTLRParser.SEMI)); // unexpected prequel node -> L218 UnsupportedAstShape!
		try {
			DirectGrammarAstWalker.visitGrammar(weirdRoot, new DirectGrammarAstHandler() { });
			fail("expected UnsupportedAstShape for unexpected prequel node");
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertEquals(DirectGrammarAstWalker.UnsupportedAstShape.INSTANCE, expected);
		}

		// Malformed lexerRule & parserRule shapes in DirectGrammarAstWalker (L339-477)
		BlockAST validBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		validBlk.addChild(alt(term(ANTLRParser.STRING_LITERAL, "'a'")));
		RuleAST badLexMod = new RuleAST(ANTLRParser.RULE);
		badLexMod.addChild(term(ANTLRParser.TOKEN_REF, "T"));
		badLexMod.addChild(tree(ANTLRParser.RULEMODIFIERS, "RM", tok(ANTLRParser.PUBLIC)));
		badLexMod.addChild(validBlk);
		try {
			DirectGrammarAstWalker.visitRule(badLexMod, new DirectGrammarAstHandler() { });
			fail("expected UnsupportedAstShape for malformed lexer rule modifier");
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertNotNull(expected);
		}
		RuleAST badEmptyBlk = new RuleAST(ANTLRParser.RULE);
		badEmptyBlk.addChild(ruleRef("r"));
		badEmptyBlk.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		try {
			DirectGrammarAstWalker.visitRule(badEmptyBlk, new DirectGrammarAstHandler() { });
			fail("expected UnsupportedAstShape for empty block");
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertNotNull(expected);
		}

		// 5. Antlr3GrammarParserFallback.parseArtificialRule (L90-94 -> 5 lines!)
		Grammar gBase = tool.createGrammar(tool.parse("Fb.g4", new ANTLRStringStream("grammar Fb; s : 'a' ;")));
		gBase.fileName = "Fb.g4";
		RuleAST parsedArt = Antlr3GrammarParserFallback.parseArtificialRule(tool, gBase, "e[int _p] : 'a' ;");
		assertNotNull("parseArtificialRule must return valid RuleAST", parsedArt);
		assertEquals("e", parsedArt.getChild(0).getText());

		// 6. DirectG4Parser trailing comma in channels (L317) & parsePrequelConstruct default fallback (L203) -> 0L!
		ErrorQueue chEq = new ErrorQueue();
		Tool chTool = ToolTestSupport.newQuietTool(chEq);
		Grammar chG = chTool.createGrammar(chTool.parse("ChTrail.g4", new ANTLRStringStream(
			"lexer grammar ChTrail; channels { MY_CH, } A : 'a' ;")));
		chG.fileName = "ChTrail.g4";
		chTool.process(chG, false);
		assertEquals(0, chEq.errors.size());

		DirectG4TokenStream tsPreq = DirectG4Lexer.tokenize(new ANTLRStringStream("s : 'a' ;"));
		DirectG4Parser d4p = new DirectG4Parser(tsPreq);
		Method parsePrequelM = DirectG4Parser.class.getDeclaredMethod("parsePrequelConstruct");
		parsePrequelM.setAccessible(true);
		try {
			parsePrequelM.invoke(d4p);
			fail("expected Fallback on non-prequel token");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof DirectG4TokenStream.Fallback);
		}

		// 7. DirectG4ElementParser parseAtom default fallback
		DirectG4TokenStream tsSemi = DirectG4Lexer.tokenize(new ANTLRStringStream(";"));
		DirectG4Parser d4pSemi = new DirectG4Parser(tsSemi);
		DirectG4ElementParser d4ep = new DirectG4ElementParser(d4pSemi, new DirectG4RuleParser(d4pSemi));
		Method parseAtomM = DirectG4ElementParser.class.getDeclaredMethod(
			"parseAtom", DirectG4ElementParser.ElementSyntax.class);
		parseAtomM.setAccessible(true);
		try {
			parseAtomM.invoke(d4ep, DirectG4ElementParser.ElementSyntax.PARSER);
			fail("expected Fallback on ';' in parseAtom");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof DirectG4TokenStream.Fallback);
		}

		// 8. DirectGrammarAstWalker unknown prequel (L218 -> 0L!) & DirectGrammarBodyWalker lexerAtom(null) (L220 -> 0L!)
		GrammarAST rootBadPreq = new GrammarAST(new CommonToken(ANTLRParser.GRAMMAR, "GRAMMAR"));
		rootBadPreq.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "BadPreq")));
		rootBadPreq.addChild(new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";")));
		rootBadPreq.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULES, "RULES")));
		try {
			DirectGrammarAstWalker.visitGrammar(rootBadPreq, new DirectGrammarAstHandler() { });
			fail("expected UnsupportedAstShape for unknown prequel construct");
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			assertNotNull(expected);
		}

		DirectGrammarBodyWalker bodyWalker = new DirectGrammarBodyWalker(new DirectGrammarAstHandler() { });
		Method lexAtomM = DirectGrammarBodyWalker.class.getDeclaredMethod("lexerAtom", GrammarAST.class);
		lexAtomM.setAccessible(true);
		try {
			lexAtomM.invoke(bodyWalker, new Object[] { null });
			fail("expected UnsupportedAstShape for null lexerAtom");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
		}

		// DirectGrammarAstWalker.prequelConstruct default switch (L218 -> 0L!) + malformed lexer/parser rules (L339..L477)
		Constructor<DirectGrammarAstWalker> walkerCtor =
			DirectGrammarAstWalker.class.getDeclaredConstructor(DirectGrammarAstHandler.class);
		walkerCtor.setAccessible(true);
		DirectGrammarAstWalker astWalker = walkerCtor.newInstance(new DirectGrammarAstHandler() { });
		Method preqM = DirectGrammarAstWalker.class.getDeclaredMethod("prequelConstruct", GrammarAST.class);
		preqM.setAccessible(true);
		try {
			preqM.invoke(astWalker, new GrammarAST(new CommonToken(ANTLRParser.SEMI, ";")));
			fail("expected UnsupportedAstShape for unknown prequel node");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
		}

		GrammarAST[] badRuleShapes = new GrammarAST[] {
			new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE")),
			new RuleAST(ANTLRParser.RULE),
			tree(ANTLRParser.RULE, "RULE", node(ANTLRParser.SEMI, ";"), new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"))),
		};
		RuleAST lexBadMod = new RuleAST(ANTLRParser.RULE);
		lexBadMod.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		lexBadMod.addChild(tree(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS", node(ANTLRParser.PUBLIC, "public")));
		lexBadMod.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		RuleAST lexNoBlock = new RuleAST(ANTLRParser.RULE);
		lexNoBlock.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		lexNoBlock.addChild(node(ANTLRParser.SEMI, ";"));
		RuleAST parserNoBlock = new RuleAST(ANTLRParser.RULE);
		parserNoBlock.addChild(ruleRef("r"));
		parserNoBlock.addChild(node(ANTLRParser.SEMI, ";"));
		GrammarAST[] allBadRules = new GrammarAST[] {
			badRuleShapes[0], badRuleShapes[1], badRuleShapes[2], lexBadMod, lexNoBlock, parserNoBlock
		};
		int unsupportedCaught = 0;
		for (GrammarAST br : allBadRules) {
			try {
				DirectGrammarAstWalker.visitRule(br, new DirectGrammarAstHandler() { });
				fail("expected UnsupportedAstShape for malformed rule: " + br);
			}
			catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
				unsupportedCaught++;
			}
		}
		assertEquals(allBadRules.length, unsupportedCaught);

		// 9. ANTLRParser unterminated lexer rule before catch / finally (L5174-5175)
		final List<String> pErrs = new ArrayList<String>();
		ANTLRStringStream ulStream = new ANTLRStringStream(
			"grammar UL;\nA : x= catch [Exception e] {} ;\nB : x= finally {} ;\nC : 'z' ;\n");
		ANTLRLexer ulLex = new ANTLRLexer(ulStream) {
			@Override
			public void displayRecognitionError(String[] tokenNames, RecognitionException e) {
				pErrs.add(e.getClass().getSimpleName());
			}
		};
		CommonTokenStream ulTokens = new CommonTokenStream(ulLex);
		ANTLRParser ulParser = new ANTLRParser(ulTokens) {
			@Override
			public void displayRecognitionError(String[] tokenNames, RecognitionException e) {
				pErrs.add(e.getClass().getSimpleName());
			}
		};
		ulParser.setTreeAdaptor(new GrammarASTAdaptor(ulStream));
		assertNotNull(ulParser.grammarSpec());
		assertFalse("expected parser recovery errors on unterminated lexer rules", pErrs.isEmpty());
	}
}
