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

	@Test
	public void testDirectG4ElementParserLexerAndScopeParserClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. DirectG4ElementParser:
		//    - parser sub-block starting with ':' and '@init {} :' (L53)
		//    - LEXER_CHAR_SET inside parser rule triggers Fallback (allowsLexerCharSet() == false, L207)
		//    - nested template args > MAX_DEPTH (65 deep -> L465)
		//    - negated template arg range mismatch r<~'a'..ID> (L506) & r<~[a-z]> / r<~123> (L514)
		GrammarRootAST subBlk = DirectG4Parser.tryParse(tool, new ANTLRStringStream(
			"grammar SubBlk;\ns : (: 'a' | 'b') (@init { int x = 0; } : 'c') ;\n"));
		assertNotNull(subBlk);
		assertNull("lexer char set in parser rule must fall back",
			DirectG4Parser.tryParse(tool, new ANTLRStringStream("grammar BadCs; s : [a-z] ;")));
		StringBuilder deepTmpl = new StringBuilder("grammar DeepTmpl; s : ");
		for (int i = 0; i < DirectG4Parser.MAX_DEPTH + 4; i++) {
			deepTmpl.append("r<");
		}
		deepTmpl.append("'a'");
		for (int i = 0; i < DirectG4Parser.MAX_DEPTH + 4; i++) {
			deepTmpl.append(">");
		}
		deepTmpl.append(" ;");
		assertNull("template args deeper than MAX_DEPTH must fall back",
			DirectG4Parser.tryParse(tool, new ANTLRStringStream(deepTmpl.toString())));
		assertNull(DirectG4Parser.tryParse(tool, new ANTLRStringStream("grammar NegRangeBad; s : r<~'a'..ID> ;")));
		assertNull(DirectG4Parser.tryParse(tool, new ANTLRStringStream("grammar NegIntBad; s : r<~123> ;")));
		GrammarRootAST negRangeOk = DirectG4Parser.tryParse(tool, new ANTLRStringStream("grammar NegRangeOk; s : r<~'a'..'z'> ;"));
		assertNotNull(negRangeOk);

		// 2. DirectG4Lexer remaining branches: /*/ and /** at EOF (L151), '=' at EOF & '=x' (L288), '@{' (L193)
		for (String fallbackSrc : new String[] { "grammar X; /**", "grammar X; s : @{" }) {
			try {
				DirectG4Lexer.tokenize(new ANTLRStringStream(fallbackSrc));
				fail("expected DirectG4TokenStream.Fallback for: " + fallbackSrc);
			}
			catch (DirectG4TokenStream.Fallback expected) {
				assertNotNull(expected);
			}
		}
		assertNotNull(DirectG4Lexer.tokenize(new ANTLRStringStream("grammar X; /*/*/ s : 'a' ;")));
		assertNotNull(DirectG4Lexer.tokenize(new ANTLRStringStream("grammar X; s : 'a' ; =")));

		// 3. ScopeParser: _parsePostfixDecl with empty name before colon ":int" (L278-279 -> 0 missed lines!),
		//    trailing '/' at end of action & // comment without trailing newline (L141), invalid decl (L118)
		org.antlr.v4.tool.Grammar g = tool.createGrammar(tool.parse("SpG.g4", new ANTLRStringStream(
			"grammar SpG; s : 'a' ;")));
		g.fileName = "SpG.g4";
		org.antlr.v4.tool.Attribute a1 = new org.antlr.v4.tool.Attribute();
		org.antlr.v4.runtime.misc.Tuple2<Integer, Integer> postfixEmpty = ScopeParser._parsePostfixDecl(a1, ":int", null, g);
		assertEquals(Integer.valueOf(-1), postfixEmpty.getItem1());
		assertEquals(Integer.valueOf(-1), postfixEmpty.getItem2());
		assertEquals("", a1.name);

		org.antlr.v4.tool.Grammar gSlash = tool.createGrammar(tool.parse("SpSlash.g4", new ANTLRStringStream(
			"grammar SpSlash;\ns[int x = 1/2 // trailing comment\n, int y = 3] : 'a' ;\n")));
		gSlash.fileName = "SpSlash.g4";
		tool.process(gSlash, false);
		assertNotNull(gSlash.getRule("s").args.get("x"));
		assertNotNull(gSlash.getRule("s").args.get("y"));
		assertNull(ScopeParser.parseAttributeDef(null, org.antlr.v4.runtime.misc.Tuple.create("   ", 0), g));

		// 4. DirectGrammarAstWalker remaining malformed & multi-@inline branches (L339, 343, 353, 355, 362, 366, 383, 455, 457)
		RuleAST lexNullId = new RuleAST(ANTLRParser.RULE);
		lexNullId.addChild(null);
		lexNullId.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		RuleAST lexEmptyMod = new RuleAST(ANTLRParser.RULE);
		lexEmptyMod.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		lexEmptyMod.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS")));
		lexEmptyMod.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		RuleAST lexOptsOnly = new RuleAST(ANTLRParser.RULE);
		lexOptsOnly.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		lexOptsOnly.addChild(new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS")));
		RuleAST lexModOnly = new RuleAST(ANTLRParser.RULE);
		lexModOnly.addChild(node(ANTLRParser.TOKEN_REF, "A"));
		lexModOnly.addChild(tree(ANTLRParser.RULEMODIFIERS, "RULEMODIFIERS", node(ANTLRParser.FRAGMENT, "fragment")));
		RuleAST parserBadAt = new RuleAST(ANTLRParser.RULE);
		parserBadAt.addChild(ruleRef("p"));
		parserBadAt.addChild(tree(ANTLRParser.AT, "AT", node(ANTLRParser.ID, "notInline")));
		parserBadAt.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		RuleAST parserAtNonId = new RuleAST(ANTLRParser.RULE);
		parserAtNonId.addChild(ruleRef("p"));
		parserAtNonId.addChild(tree(ANTLRParser.AT, "AT", node(ANTLRParser.SEMI, ";")));
		parserAtNonId.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));

		Method lexRuleM = DirectGrammarAstWalker.class.getDeclaredMethod("lexerRule", GrammarAST.class);
		lexRuleM.setAccessible(true);
		Method ruleM = DirectGrammarAstWalker.class.getDeclaredMethod("rule", GrammarAST.class);
		ruleM.setAccessible(true);
		Constructor<DirectGrammarAstWalker> wCtor =
			DirectGrammarAstWalker.class.getDeclaredConstructor(DirectGrammarAstHandler.class);
		wCtor.setAccessible(true);
		DirectGrammarAstWalker walker = wCtor.newInstance(new DirectGrammarAstHandler() { });

		GrammarAST[] badLexNodes = new GrammarAST[] {
			new GrammarAST(new CommonToken(ANTLRParser.RULE, "RULE")),
			new RuleAST(ANTLRParser.RULE),
			new RuleAST(ANTLRParser.SEMI),
			lexNullId,
			tree(ANTLRParser.RULE, "RULE", ruleRef("notToken"), new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"))),
			lexEmptyMod,
			lexOptsOnly,
			lexModOnly
		};
		for (GrammarAST bn : badLexNodes) {
			try {
				lexRuleM.invoke(walker, bn);
				fail("expected UnsupportedAstShape in lexerRule for: " + bn);
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
			}
		}
		for (GrammarAST bp : new GrammarAST[] { parserBadAt, parserAtNonId }) {
			try {
				ruleM.invoke(walker, bp);
				fail("expected UnsupportedAstShape in rule for: " + bp);
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
			}
		}
		// Valid parser rule with TWO @inline annotations exercises L457 (actions.isEmpty() == false)!
		RuleAST dualInline = new RuleAST(ANTLRParser.RULE);
		dualInline.addChild(ruleRef("p"));
		dualInline.addChild(tree(ANTLRParser.AT, "AT", node(ANTLRParser.ID, "inline")));
		dualInline.addChild(tree(ANTLRParser.AT, "AT", node(ANTLRParser.ID, "inline")));
		BlockAST simpleBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST simpleAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		simpleAlt.addChild(new org.antlr.v4.tool.ast.TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'")));
		simpleBlk.addChild(simpleAlt);
		dualInline.addChild(simpleBlk);
		ruleM.invoke(walker, dualInline);
	}

	@Test
	public void testIter4ParseBranchClosures() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);

		// 1. DirectG4Lexer L151 (/**/ and /* at EOF), L193 (truncated unicode escape at EOF), L288 ({a}?= & {a}?=x), L547 (< before :), L678 & L697 (Unicode boundaries)
		DirectG4TokenStream docEmptyTs = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar DocEmpty; /**/ s : 'a' ;"));
		assertEquals(ANTLRParser.GRAMMAR, docEmptyTs.LA(1));
		for (String fb : new String[] { "grammar EofBlk; /*", "grammar U; A : '\\u" }) {
			try {
				DirectG4Lexer.tokenize(new ANTLRStringStream(fb));
				fail("expected Fallback on truncated escape/comment: " + fb);
			}
			catch (DirectG4TokenStream.Fallback expected) {
				assertEquals(DirectG4TokenStream.Fallback.INSTANCE, expected);
			}
		}
		DirectG4TokenStream predEqTs = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar P; s : {a}?= ;"));
		assertEquals(ANTLRParser.SEMPRED, predEqTs.LT(6).getType());
		assertEquals(ANTLRParser.ASSIGN, predEqTs.LT(7).getType());
		assertEquals(ANTLRParser.SEMI, predEqTs.LT(8).getType());

		DirectG4TokenStream predEqXTs = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar P2; s : {a}?=x ;"));
		assertEquals(ANTLRParser.SEMPRED, predEqXTs.LT(6).getType());
		assertEquals(ANTLRParser.ASSIGN, predEqXTs.LT(7).getType());
		assertEquals(ANTLRParser.RULE_REF, predEqXTs.LT(8).getType());
		assertEquals("x", predEqXTs.LT(8).getText());

		DirectG4TokenStream ltBeforeColonTs = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar LtBeforeColon; a < : 'x' ;"));
		assertEquals(ANTLRParser.LT, ltBeforeColonTs.LT(5).getType());
		assertEquals(ANTLRParser.COLON, ltBeforeColonTs.LT(6).getType());

		// Exercise every Unicode boundary of DirectG4Lexer.isNameStartChar (L678) and isNameChar (L697)
		Method nameStartM = DirectG4Lexer.class.getDeclaredMethod("isNameStartChar", char.class);
		nameStartM.setAccessible(true);
		Method nameCharM = DirectG4Lexer.class.getDeclaredMethod("isNameChar", char.class);
		nameCharM.setAccessible(true);
		int[][] boundaryMatrix = {
			{ 0x00BF, 0, 0 }, { 0x00C0, 1, 1 }, { 0x00D6, 1, 1 }, { 0x00D7, 0, 0 }, { 0x00D8, 1, 1 },
			{ 0x00F6, 1, 1 }, { 0x00F7, 0, 0 }, { 0x00F8, 1, 1 }, { 0x02FF, 1, 1 }, { 0x0300, 0, 1 },
			{ 0x036F, 0, 1 }, { 0x0370, 1, 1 }, { 0x037D, 1, 1 }, { 0x037E, 0, 0 }, { 0x037F, 1, 1 },
			{ 0x1FFF, 1, 1 }, { 0x2000, 0, 0 }, { 0x200C, 1, 1 }, { 0x200D, 1, 1 }, { 0x200E, 0, 0 },
			{ 0x203E, 0, 0 }, { 0x203F, 0, 1 }, { 0x2040, 0, 1 }, { 0x2041, 0, 0 }, { 0x206F, 0, 0 },
			{ 0x2070, 1, 1 }, { 0x218F, 1, 1 }, { 0x2190, 0, 0 }, { 0x2BFF, 0, 0 }, { 0x2C00, 1, 1 },
			{ 0x2FEF, 1, 1 }, { 0x2FF0, 0, 0 }, { 0x3000, 0, 0 }, { 0x3001, 1, 1 }, { 0xD7FF, 1, 1 },
			{ 0xD800, 0, 0 }, { 0xF8FF, 0, 0 }, { 0xF900, 1, 1 }, { 0xFDCF, 1, 1 }, { 0xFDD0, 0, 0 },
			{ 0xFDEF, 0, 0 }, { 0xFDF0, 1, 1 }, { 0xFEFE, 1, 1 }, { 0xFEFF, 0, 0 }, { 0xFF00, 1, 1 },
			{ 0xFFFD, 1, 1 }, { 0xFFFE, 0, 0 }, { 0x00B7, 0, 1 }, { 'A', 1, 1 }, { 'z', 1, 1 },
			{ '0', 0, 1 }, { '_', 0, 1 }
		};
		for (int[] row : boundaryMatrix) {
			char ch = (char) row[0];
			assertEquals("isNameStartChar for U+" + Integer.toHexString(ch),
				Boolean.valueOf(row[1] != 0), nameStartM.invoke(null, Character.valueOf(ch)));
			assertEquals("isNameChar for U+" + Integer.toHexString(ch),
				Boolean.valueOf(row[2] != 0), nameCharM.invoke(null, Character.valueOf(ch)));
		}

		// 2. DirectG4ElementParser L207 (LEXER_CHAR_SET under PARSER syntax), L465 (scanTemplateArgs non-LT), L514 (scanNegatedTemplateArg LEXER_CHAR_SET)
		DirectG4TokenStream ts1 = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar Z; s : ID ;"));
		DirectG4Parser p1 = new DirectG4Parser(ts1);
		DirectG4ElementParser ep1 = new DirectG4ElementParser(p1, new DirectG4RuleParser(p1));
		Method scanTmplM = DirectG4ElementParser.class.getDeclaredMethod("scanTemplateArgs", int.class, int.class);
		scanTmplM.setAccessible(true);
		assertEquals(Integer.valueOf(-1), scanTmplM.invoke(ep1, 1, 0));

		DirectG4TokenStream tsLexCs = DirectG4Lexer.tokenize(new ANTLRStringStream("lexer grammar Cs; A : [a-z] ;"));
		while (tsLexCs.LA(1) != ANTLRParser.LEXER_CHAR_SET && tsLexCs.LA(1) != org.antlr.runtime.Token.EOF) {
			tsLexCs.consumeDefault();
		}
		assertEquals(ANTLRParser.LEXER_CHAR_SET, tsLexCs.LA(1));
		DirectG4Parser pLexCs = new DirectG4Parser(tsLexCs);
		DirectG4ElementParser epLexCs = new DirectG4ElementParser(pLexCs, new DirectG4RuleParser(pLexCs));
		Method scanNegM = DirectG4ElementParser.class.getDeclaredMethod("scanNegatedTemplateArg", int.class);
		scanNegM.setAccessible(true);
		assertEquals(Integer.valueOf(2), scanNegM.invoke(epLexCs, 1));
		Method parseAtomM2 = DirectG4ElementParser.class.getDeclaredMethod("parseAtom", DirectG4ElementParser.ElementSyntax.class);
		parseAtomM2.setAccessible(true);
		try {
			parseAtomM2.invoke(epLexCs, DirectG4ElementParser.ElementSyntax.PARSER);
			fail("expected Fallback for LEXER_CHAR_SET under PARSER syntax");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof DirectG4TokenStream.Fallback);
		}

		// 3. DirectG4TokenStream L100 (prev < 0), L132 (rawPos <= range), L140 (idx < 0)
		DirectG4TokenStream dts = DirectG4Lexer.tokenize(new ANTLRStringStream("grammar S; s : 'a' ;"));
		assertNull(dts.lastConsumedToken());
		assertNull(dts.LT(-1));
		assertNotNull(dts.LT(3));
		assertNotNull(dts.LT(1)); // rawPos <= range (L132 false!)
		dts.seek(dts.size());
		assertNotNull(dts.lastConsumedToken());
		assertNotNull(dts.LT(-1));

		// 4. DirectGrammarAstWalker L343 (lexerRule null child(0)) & L383 (parser rule null/non-RULE_REF child(0))
		Constructor<DirectGrammarAstWalker> wCtor =
			DirectGrammarAstWalker.class.getDeclaredConstructor(DirectGrammarAstHandler.class);
		wCtor.setAccessible(true);
		DirectGrammarAstWalker astW = wCtor.newInstance(new DirectGrammarAstHandler() { });
		Method lexRuleM2 = DirectGrammarAstWalker.class.getDeclaredMethod("lexerRule", GrammarAST.class);
		lexRuleM2.setAccessible(true);
		RuleAST lNullId = new RuleAST(ANTLRParser.RULE);
		lNullId.addChild(new GrammarAST(ANTLRParser.TOKEN_REF));
		lNullId.getChildren().set(0, null);
		lNullId.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		try {
			lexRuleM2.invoke(astW, lNullId);
			fail("expected UnsupportedAstShape for null lexerRule id");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
		}
		Method ruleM = DirectGrammarAstWalker.class.getDeclaredMethod("rule", GrammarAST.class);
		ruleM.setAccessible(true);
		RuleAST pNullId = new RuleAST(ANTLRParser.RULE);
		pNullId.addChild(new GrammarAST(ANTLRParser.RULE_REF));
		pNullId.getChildren().set(0, null);
		pNullId.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		RuleAST pBadId = new RuleAST(ANTLRParser.RULE);
		pBadId.addChild(node(ANTLRParser.TOKEN_REF, "BAD"));
		pBadId.addChild(new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK")));
		for (RuleAST bad : new RuleAST[] { pNullId, pBadId }) {
			try {
				ruleM.invoke(astW, bad);
				fail("expected UnsupportedAstShape in rule()");
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
			}
		}

		// 5. DirectGrammarBodyWalker L112 (lexerElements bad shapes), L384 (blockSet bad shapes), L487 (optionalElementOptions bad shapes)
		DirectGrammarBodyWalker bw = new DirectGrammarBodyWalker(new DirectGrammarAstHandler() { });
		Method lexElsM = DirectGrammarBodyWalker.class.getDeclaredMethod("lexerElements", GrammarAST.class);
		lexElsM.setAccessible(true);
		for (GrammarAST bad : new GrammarAST[] { null, node(ANTLRParser.ID, "x"), new AltAST(new CommonToken(ANTLRParser.ALT, "ALT")) }) {
			try {
				lexElsM.invoke(bw, bad);
				fail("expected UnsupportedAstShape in lexerElements");
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
			}
		}
		Method blkSetM = DirectGrammarBodyWalker.class.getDeclaredMethod("blockSet", GrammarAST.class);
		blkSetM.setAccessible(true);
		for (GrammarAST bad : new GrammarAST[] { null, node(ANTLRParser.ID, "x"), new GrammarAST(new CommonToken(ANTLRParser.SET, "SET")) }) {
			try {
				blkSetM.invoke(bw, bad);
				fail("expected UnsupportedAstShape in blockSet");
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
			}
		}
		Method optOptsM = DirectGrammarBodyWalker.class.getDeclaredMethod("optionalElementOptions", GrammarAST.class);
		optOptsM.setAccessible(true);
		GrammarAST twoKids = tree(ANTLRParser.WILDCARD, ".", node(ANTLRParser.ID, "a"), node(ANTLRParser.ID, "b"));
		GrammarAST oneBadKid = tree(ANTLRParser.WILDCARD, ".", node(ANTLRParser.ID, "a"));
		for (GrammarAST bad : new GrammarAST[] { twoKids, oneBadKid }) {
			try {
				optOptsM.invoke(bw, bad);
				fail("expected UnsupportedAstShape in optionalElementOptions");
			}
			catch (InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof DirectGrammarAstWalker.UnsupportedAstShape);
			}
		}

		// 6. TokenVocabParser L222 (subclass returning null vs non-null under MemoryToolFileSystem) & L235-236 (fileName null & root, bypassing lib/output dirs)
		org.antlr.v4.tool.MemoryToolFileSystem memFs = org.antlr.v4.tool.MemoryToolFileSystem.create();
		memFs.createDirectories("/lib");
		memFs.createDirectories("/out");
		memFs.createDirectories("/sub");
		memFs.putText("/sub/MyVoc.tokens", "A=1\n");
		memFs.putText("/MyVoc.tokens", "A=1\n");
		Tool vTool = new Tool(new String[] { "-lib", "/lib", "-o", "/out" }, memFs);
		vTool.removeListeners();
		vTool.addListener(new ErrorQueue());
		Grammar vg = vTool.createGrammar(vTool.parse("/sub/MyP.g4", new ANTLRStringStream(
			"parser grammar MyP; options { tokenVocab = MyVoc; } s : A ;")));
		vg.fileName = "/sub/MyP.g4";
		assertEquals(Integer.valueOf(1), new TokenVocabParser(vg).load().get("A"));
		vg.fileName = null; // g.fileName == null -> L235 false, L236 false!
		TokenVocabParser subNull = new TokenVocabParser(vg) {
			@Override
			public java.io.File getImportedVocabFile() {
				return null;
			}
		};
		assertEquals(Integer.valueOf(1), subNull.load().get("A"));
		TokenVocabParser subCustom = new TokenVocabParser(vg) {
			@Override
			public java.io.File getImportedVocabFile() {
				return new java.io.File("/MyVoc.tokens");
			}
		};
		assertEquals(Integer.valueOf(1), subCustom.load().get("A"));
		vg.fileName = "/"; // fs.parent("/") == null -> L235 true, L236 false!
		assertEquals(Integer.valueOf(1), new TokenVocabParser(vg).load().get("A"));

		// 7. ScopeParser L453 (unclosed '[' leaves p > n)
		List<org.antlr.v4.runtime.misc.Tuple2<String, Integer>> splitArgs = ScopeParser.splitDecls("int a[", ',');
		assertTrue(splitArgs.isEmpty());
	}
}
