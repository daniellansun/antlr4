/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.FailedPredicateException;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrLexer;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrParser;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.invokeDfaDescriptions;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.tokenStream;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral and error-recovery coverage tests for ANTLR 3 generated
 * {@link ANTLRParser} (including {@code NG12} parameterized rules,
 * {@code @inline}, {@code templateArgs}/{@code templateArg},
 * {@code scanTemplateArg}/{@code scanBalanced}, {@code DFA80}, and
 * rule-level recovery handlers).
 */
public class TestCovToolCoreLegacyAntlrParser {

	private static QuietAntlrParser parserFor(String text, final boolean lexerRuleMode) {
		QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(text)) {
			@Override
			public boolean inLexerRule() {
				return lexerRuleMode || super.inLexerRule();
			}
		};
		CommonTokenStream tokens = new CommonTokenStream(lex);
		lex.tokens = tokens;
		return new QuietAntlrParser(tokens);
	}

	private static QuietAntlrParser parserFor(String text) {
		return parserFor(text, false);
	}

	private static boolean hasNodeType(GrammarAST t, int type) {
		if (t == null) {
			return false;
		}
		if (t.getType() == type) {
			return true;
		}
		for (int i = 0; i < t.getChildCount(); i++) {
			if (hasNodeType((GrammarAST) t.getChild(i), type)) {
				return true;
			}
		}
		return false;
	}

	@Test
	public void testParameterizedConstructsInlineRuleActionsAndTemplateArgForms() throws Exception {
		// 1. Full valid parameterized grammar parsed directly through ANTLR 3 ANTLRParser
		//    (normally bypassed by DirectG4Parser), exercising:
		//    - RULE_PARAMS (single & multi param)
		//    - @inline without ACTION AND @inline { action } WITH ACTION (ruleAction alt34=1, alt33=1/2)
		//    - @init { action } (ruleAction alt34=2)
		//    - templateArgs & ALL 5 templateArg alternatives:
		//      RULE_REF, RULE_REF<nested>, TOKEN_REF, STRING_LITERAL, notSet (~A, ~'a'..'z', ~A<k=v>, ~(A|B)), block ((A|B), ((A)))
		//    - scanTemplateArg & scanBalanced across parens, nested parens, ranges, elementOptions, charsets
		//    - ruleref with templateArgs + [args] + <elementOptions> (exercises DFA80!)
		//    - legacy elementOptions r<k=v, flag> vs templateArgs r<A, B>
		String grammar =
			"grammar ParamLegacy;\n" +
			"options { superClass = Object; }\n" +
			"tokens { T1, T2, }\n" +
			"channels { CH1, }\n" +
			"pNoAct<A, B> @inline : A | B ;\n" +
			"pWithAct<A> @inline { int x = 1; } : A ;\n" +
			"pInit @init { int y = 2; } : ID ;\n" +
			"s\n" +
			"  : pNoAct<ID, 'k'>\n" +
			"  | pNoAct<pWithAct<ID>, ~'a'..'z'>\n" +
			"  | pNoAct<~(ID | 'x'), ~ID<assoc=left>>\n" +
			"  | pNoAct<~'a'<assoc=left>, (ID | 'z')>\n" +
			"  | pNoAct<((ID)), rArg>[1]<assoc=right>\n" +
			"  | rArg[1]<assoc=left>\n" +
			"  | rArg<k=1, flag, s='v', a={x}>\n" +
			"  | rArg\n" +
			"  ;\n" +
			"rArg[int n] : ID ;\n" +
			"ID : [a-z]+ -> channel(CH1), skip ;\n";

		QuietAntlrParser p = parserFor(grammar);
		ANTLRParser.grammarSpec_return ret = p.grammarSpec();
		assertEquals("expected zero parse errors: " + p.errors, 0, p.errors.size());
		GrammarRootAST root = (GrammarRootAST) ret.getTree();
		assertNotNull(root);
		assertTrue(hasNodeType(root, ANTLRParser.RULE_PARAMS));
		assertTrue(hasNodeType(root, ANTLRParser.TEMPLATE_ARGS));
		assertTrue(hasNodeType(root, ANTLRParser.NOT));
		assertTrue(hasNodeType(root, ANTLRParser.RANGE));
		assertTrue(hasNodeType(root, ANTLRParser.ELEMENT_OPTIONS));
		assertTrue(invokeDfaDescriptions(p) > 0);

		// 2. scanTemplateArg / scanBalanced with ~[a-z] (LEXER_CHAR_SET), unclosed parens/angles,
		//    and non-template fallback paths in ruleref / templateArg
		QuietAntlrParser pCharset = parserFor("f<~[a-z]>", true);
		ANTLRParser.ruleref_return csRet = pCharset.ruleref();
		assertEquals(0, pCharset.errors.size());
		assertTrue(hasNodeType(csRet.getTree(), ANTLRParser.TEMPLATE_ARGS));

		// Unclosed balanced parens/angles and invalid '~' target inside templateArgs lookahead:
		// dfa80 enters alt80=1, isTemplateArgsAhead()/scanBalanced returns false/-1, and ruleref rethrows FailedPredicateException.
		for (String badTemplateRef : new String[] { "f<(ID", "f<~ID<a=1", "f<~{bad}>" }) {
			QuietAntlrParser pBad = parserFor(badTemplateRef);
			try {
				pBad.ruleref();
				fail("expected FailedPredicateException for " + badTemplateRef);
			}
			catch (FailedPredicateException expected) {
				assertEquals("ruleref", expected.ruleName);
				assertEquals("isTemplateArgsAhead()", expected.predicateText);
			}
		}

		// Non-template '<123>' triggers NoViableAltException in dfa80, rethrown by ruleref
		QuietAntlrParser pBadArg = parserFor("f<123>");
		try {
			pBadArg.ruleref();
			fail("expected NoViableAltException for f<123>");
		}
		catch (org.antlr.runtime.NoViableAltException expected) {
			assertEquals(ANTLRParser.INT, expected.c);
		}

		// Direct call to templateArg() on invalid token (triggers NoViableAltException + catch recovery)
		QuietAntlrParser pBadDirectArg = parserFor("123");
		pBadDirectArg.templateArg();
		assertFalse(pBadDirectArg.errors.isEmpty());

		// Direct call to templateArgs() on missing '>' (triggers catch recovery)
		QuietAntlrParser pBadArgs = parserFor("<ID ;");
		pBadArgs.templateArgs();
		assertFalse(pBadArgs.errors.isEmpty());

		// Direct call to scanBalanced with non-matching openTok (returns -1)
		assertEquals(Integer.valueOf(-1), ScriptedTreeTestSupport.invoke(
			p, "scanBalanced", new Class<?>[] { int.class, int.class, int.class },
			1, ANTLRParser.LPAREN, ANTLRParser.RPAREN));

		// 3. DFA80 case 3 (LA80_12: f<a, B>) and all scanTemplateArg / scanTemplateArgs branches
		//    (~'a'..'b', ~'a'..123, ~ID<k=v>, ~'a'<k=v>, f<a ;>, and depth > 64 nesting guard)
		QuietAntlrParser pCase3 = parserFor("f<a, B>");
		ANTLRParser.ruleref_return c3Ret = pCase3.ruleref();
		assertEquals(0, pCase3.errors.size());
		assertTrue(hasNodeType(c3Ret.getTree(), ANTLRParser.TEMPLATE_ARGS));

		QuietAntlrParser pNotRange = parserFor("f<~'a'..'b', ~ID<a=1>, ~'x'<k=v>>");
		ANTLRParser.ruleref_return nrRet = pNotRange.ruleref();
		assertEquals(0, pNotRange.errors.size());
		assertTrue(hasNodeType(nrRet.getTree(), ANTLRParser.TEMPLATE_ARGS));

		// Malformed ~'a'..123 and missing GT 'f<~ID ;>' enter state 5 then fail isTemplateArgsAhead -> FailedPredicateException
		for (String badTemplate : new String[] { "f<~'a'..123>", "f<~ID ;>" }) {
			QuietAntlrParser pBadT = parserFor(badTemplate);
			try {
				pBadT.ruleref();
				fail("expected FailedPredicateException for " + badTemplate);
			}
			catch (FailedPredicateException expected) {
				assertEquals("ruleref", expected.ruleName);
			}
		}

		// Depth > 64 nested template args trips scanTemplateArgs recursion guard
		StringBuilder deep = new StringBuilder("f");
		for (int i = 0; i < 66; i++) deep.append("<a");
		for (int i = 0; i < 66; i++) deep.append(">");
		QuietAntlrParser pDeep = parserFor(deep.toString());
		try {
			pDeep.ruleref();
			fail("expected FailedPredicateException for depth > 64 template args");
		}
		catch (FailedPredicateException expected) {
			assertEquals("ruleref", expected.ruleName);
		}

		// templateArg() on "f<123>" hits FailedPredicateException(templateArg, isTemplateArgsAhead()) (L9022)
		QuietAntlrParser pTaFail = parserFor("f<123>");
		pTaFail.templateArg();
		assertFalse("templateArg on f<123> must report FailedPredicateException", pTaFail.errors.isEmpty());

		// Direct DFA80.specialStateTransition(-1, input) exercises default NoViableAltException path
		try {
			ScriptedTreeTestSupport.invoke(
				pCase3.dfa80, "specialStateTransition",
				new Class<?>[] { int.class, org.antlr.runtime.IntStream.class },
				-1, pCase3.getTokenStream());
			fail("expected NoViableAltException from DFA80 invalid state");
		}
		catch (Exception expected) {
			assertTrue(expected.getCause() instanceof org.antlr.runtime.NoViableAltException);
		}
	}

	@Test
	public void testDirectEntryPointRecoveryHandlersAndLexerCommands() throws Exception {
		// 1. ruleAction error recovery: @inline followed by invalid token ';' (alt33 NoViableAltException),
		//    and @other missing ACTION
		QuietAntlrParser ra1 = parserFor("@inline ;");
		ra1.ruleAction();
		assertFalse(ra1.errors.isEmpty());

		QuietAntlrParser ra2 = parserFor("@init ;");
		ra2.ruleAction();
		assertFalse(ra2.errors.isEmpty());

		// 2. elementOption LA(2) NoViableAltException (ID followed by invalid token like ';')
		QuietAntlrParser eoBad = parserFor("k = ;");
		eoBad.elementOption();
		assertFalse(eoBad.errors.isEmpty());

		QuietAntlrParser eoBad2 = parserFor("k ;");
		eoBad2.elementOption();
		// k is valid qid; feed invalid start token '123' and 'k .' for qid/id recovery
		QuietAntlrParser eoBad3 = parserFor("123");
		eoBad3.elementOption();
		assertFalse(eoBad3.errors.isEmpty());

		QuietAntlrParser qidBad = parserFor("a . 123");
		qidBad.qid();
		assertFalse(qidBad.errors.isEmpty());

		// 3. Direct malformed calls hitting catch (RecognitionException) blocks in:
		//    rules, exceptionGroup, rulePrequels, labeledAlt, blockSuffix, wildcard, notSet, setElement,
		//    tokensSpec, lexerCommand, lexerElements, lexerElement, actionScopeName, option, id
		QuietAntlrParser pRules = new QuietAntlrParser(tokenStream(ANTLRParser.INT, ANTLRParser.SEMI));
		pRules.rules();
		// rules() accepts 0 rules unless token fails inside; pass bad token after RULE_REF to trigger error inside parserRule
		QuietAntlrParser pRulesErr = parserFor("r ;");
		pRulesErr.rules();
		assertFalse(pRulesErr.errors.isEmpty());

		QuietAntlrParser pExc = parserFor("catch ;");
		pExc.exceptionGroup();
		assertFalse(pExc.errors.isEmpty());

		QuietAntlrParser pPreq = parserFor("options { 123 }");
		pPreq.rulePrequels();
		assertFalse(pPreq.errors.isEmpty());

		QuietAntlrParser pPreqOne = parserFor(";");
		pPreqOne.rulePrequel();
		assertFalse(pPreqOne.errors.isEmpty());

		QuietAntlrParser pLblAlt = parserFor("ID # ;");
		pLblAlt.labeledAlt();
		assertFalse(pLblAlt.errors.isEmpty());

		QuietAntlrParser pBlkSuf = parserFor(";");
		pBlkSuf.blockSuffix();
		assertFalse(pBlkSuf.errors.isEmpty());

		QuietAntlrParser pWild = parserFor(";");
		pWild.wildcard();
		assertFalse(pWild.errors.isEmpty());

		QuietAntlrParser pNot = parserFor("~ ;");
		pNot.notSet();
		assertFalse(pNot.errors.isEmpty());

		QuietAntlrParser pSetEl = parserFor(";");
		pSetEl.setElement();
		assertFalse(pSetEl.errors.isEmpty());

		// tokensSpec empty, lowercase RULE_REF token (L1369), v3 legacy, & malformed
		QuietAntlrParser pTokEmpty = parserFor("tokens { }");
		pTokEmpty.tokensSpec();
		assertEquals(0, pTokEmpty.errors.size());

		QuietAntlrParser pTokLower = parserFor("tokens { lowerTok, UPPER_TOK }");
		pTokLower.tokensSpec();
		assertEquals(0, pTokLower.errors.size());

		QuietAntlrParser pTokBad = parserFor("tokens { 123 }");
		pTokBad.tokensSpec();
		assertFalse(pTokBad.errors.isEmpty());

		// elementOption TOKEN_REF followed by invalid LA(2) ';' hits nvaeMark (L9638-9645)
		QuietAntlrParser pEoTokBad = parserFor("ID ;");
		pEoTokBad.elementOption();
		assertFalse(pEoTokBad.errors.isEmpty());

		// Entry-point and rule catch blocks: pushEmptyFollow() puts an empty FOLLOW BitSet on the stack
		// so BaseRecognizer.recoverFromMismatchedToken throws genuine MismatchedTokenException into catch:
		// wildcard (L7974), templateArgs (L8927), qid (L9928), alternativeEntry (L9986),
		// elementEntry (L10044), ruleEntry (L10102), blockEntry (L10160)
		QuietAntlrParser pWild2 = parserFor("; ;");
		pWild2.pushEmptyFollow();
		pWild2.wildcard();
		assertFalse(pWild2.errors.isEmpty());

		QuietAntlrParser pTa2 = parserFor("; ;");
		pTa2.pushEmptyFollow();
		pTa2.templateArgs();
		assertFalse(pTa2.errors.isEmpty());

		QuietAntlrParser pQid2 = parserFor("; ;");
		pQid2.pushEmptyFollow();
		pQid2.qid();
		assertFalse(pQid2.errors.isEmpty());

		QuietAntlrParser pAltEntry = parserFor("a ; ;");
		pAltEntry.pushEmptyFollow();
		pAltEntry.alternativeEntry();
		assertFalse(pAltEntry.errors.isEmpty());

		QuietAntlrParser pElEntry = parserFor("a ; ;");
		pElEntry.pushEmptyFollow();
		pElEntry.elementEntry();
		assertFalse(pElEntry.errors.isEmpty());

		QuietAntlrParser pRuleEntry = parserFor("r : 'a' ; ; ;");
		pRuleEntry.pushEmptyFollow();
		pRuleEntry.ruleEntry();
		assertFalse(pRuleEntry.errors.isEmpty());

		QuietAntlrParser pBlkEntry = parserFor("( 'a' ) ; ;");
		pBlkEntry.pushEmptyFollow();
		pBlkEntry.blockEntry();
		assertFalse(pBlkEntry.errors.isEmpty());

		// Missing ';' in lexerElement before 'finally' / 'catch' (x= finally {}) triggers L5175 input.seek(input.range()) + ResyncToEndOfRuleBlock
		for (String missingSemiLex : new String[] {
			"lexer grammar L1; A : x= finally {} B : 'b' ;",
			"lexer grammar L2; A : x= catch [int x] {} B : 'b' ;",
			"lexer grammar L3; A : x= @init {} B : 'b' ;"
		}) {
			QuietAntlrParser pMiss = parserFor(missingSemiLex);
			pMiss.grammarSpec();
			assertFalse("missing semicolon in " + missingSemiLex + " must record error", pMiss.errors.isEmpty());
		}

		// lexerCommand: bare identifier (alt51=2), parameterized command (alt51=1), TOKEN_REF / MODE variants, and invalid LA(2) nvaeMark
		for (String validCmd : new String[] { "skip;", "SKIP;", "mode;", "pushMode(M1)", "SKIP(1)", "mode(M1)" }) {
			QuietAntlrParser pCmd = parserFor(validCmd);
			pCmd.lexerCommand();
			assertEquals("expected 0 errors for " + validCmd, 0, pCmd.errors.size());
		}
		for (String badCmd : new String[] { "skip", "SKIP", "mode", "123" }) {
			QuietAntlrParser pCmdBad = parserFor(badCmd);
			pCmdBad.lexerCommand();
			assertFalse("expected error for " + badCmd, pCmdBad.errors.isEmpty());
		}

		// lexerAlt with RARROW command trailer & malformed lexerElements / lexerElement
		QuietAntlrParser pLexAlt = parserFor("'a' -> skip, type(ID) ;");
		pLexAlt.lexerAlt();
		assertEquals(0, pLexAlt.errors.size());

		QuietAntlrParser pLexAltEmpty = parserFor("-> skip ;");
		pLexAltEmpty.lexerAlt();
		assertEquals(0, pLexAltEmpty.errors.size());

		QuietAntlrParser pLexElBad = parserFor(";");
		pLexElBad.lexerElement();
		assertFalse(pLexElBad.errors.isEmpty());

		// FailedPredicateException paths via scripted token stream on ruleref / templateArg
		// (where DFA80/alt84 check isTemplateArgsAhead() with dynamic LA stream)
		QuietAntlrParser pIdBad = new QuietAntlrParser(tokenStream(new CommonToken(ANTLRParser.SEMI, ";")));
		pIdBad.id();
		assertFalse(pIdBad.errors.isEmpty());

		// Direct rule recovery on actionScopeName, delegateGrammar, optionValue, channelSpec
		QuietAntlrParser pScopeBad = new QuietAntlrParser(tokenStream(ANTLRParser.SEMI));
		pScopeBad.actionScopeName();
		assertFalse(pScopeBad.errors.isEmpty());

		QuietAntlrParser pDelBad = new QuietAntlrParser(tokenStream(ANTLRParser.SEMI));
		pDelBad.delegateGrammar();
		assertFalse(pDelBad.errors.isEmpty());

		QuietAntlrParser pOptValBad = new QuietAntlrParser(tokenStream(ANTLRParser.SEMI));
		pOptValBad.optionValue();
		assertFalse(pOptValBad.errors.isEmpty());

		// Also parse a malformed lexer rule with trailer recovery (L5175 input.seek(input.range()))
		QuietAntlrParser pLexRec = parserFor("lexer grammar BadLex; A : 'a' -> skip ; B : [a-z] ;");
		pLexRec.grammarSpec();
		assertEquals(0, pLexRec.errors.size());
	}

	@Test
	public void testLookaheadMatricesInlinePrequelsAndLexerCatchResync() throws Exception {
		// 1. delegateGrammar RULE_REF+COMMA/SEMI (L1208), tokensSpec RULE_REF/TOKEN_REF forms (L1368/1371/1397/1455),
		//    channelsSpec COMMA+RULE_REF (L1837), modeSpec FRAGMENT (L2247), ruleAction @inline+@init/options (L3654),
		//    elementOption TOKEN_REF+,/./> (L9630)
		String g1 =
			"lexer grammar LexMat;\n" +
			"import a, b;\n" +
			"tokens { a }\n" +
			"tokens { a, b }\n" +
			"tokens { a; }\n" +
			"tokens { a='a'; }\n" +
			"tokens { A; }\n" +
			"tokens { A='b'; }\n" +
			"channels { CH1, ch2 }\n" +
			"Z : 'z' ;\n" +
			"mode M1;\n" +
			"fragment F1 : 'f' ;\n" +
			"A : 'a' ;\n";
		QuietAntlrParser p1 = parserFor(g1);
		assertNotNull(p1.grammarSpec().getTree());
		assertTrue("Expected zero syntax errors: " + p1.errors, p1.errors.isEmpty());

		// @inline followed by AT (@init) and OPTIONS (L3654) + elementOption TOKEN_REF followed by ',', '.', '>' (L9630)
		String g2 =
			"grammar InlineMat;\n" +
			"pAt<X> @inline @init { } : X ;\n" +
			"pOpt<X> @inline options { } : X ;\n" +
			"s : ID<A, B.C, D> | pAt<ID> | pOpt<'a'> ;\n" +
			"ID : [a-z]+ ;\n";
		QuietAntlrParser p2 = parserFor(g2);
		assertNotNull(p2.grammarSpec().getTree());
		assertTrue("Expected zero syntax errors: " + p2.errors, p2.errors.isEmpty());

		// 2. lexerElements all starters & empty alt followers (L4589/4592),
		//    lexerElement RULE_REF with all 16 valid followers (L4767), TOKEN_REF+= (L4788),
		//    lexerBlock +/?/* and followers (L5057/5060), lexerCommand TOKEN_REF & MODE with , | ) ; (L5697/5721)
		String lexMatrix =
			"lexer grammar LexElMat;\n" +
			"L_EMPTY : | -> skip | () | ;\n" +
			"L_START : {a} | . | [a] | ('a') | ~'a' | f | {p}? | 'a' | B ;\n" +
			"L_RREF  : f {a} f . f [a] f (f) f ~'a' f+ f? f* f 'x' f B f f f {p}? -> skip\n" +
			"        | f | (f) | f ;\n" +
			"L_LAB   : X+='a' Y='b' ;\n" +
			"L_BLK   : ('a')+ ('a')? ('a')* ('a') {a} ('a') . ('a') [a] ('a') ('a') ('a') ~'a'\n" +
			"          ('a') 'x' ('a') B ('a') {p}? ('a') -> skip | (('a')) | ('a') ;\n" +
			"L_CMD   : ('a' -> SKIP, mode | 'b' -> SKIP) | ('c' -> mode | 'd' -> mode)\n" +
			"        | 'e' -> SKIP | 'f' -> mode | 'g' -> SKIP, mode | 'h' -> mode, skip ;\n" +
			"B : 'b' ;\n";
		QuietAntlrParser pLexMat = parserFor(lexMatrix);
		assertNotNull(pLexMat.grammarSpec().getTree());
		assertTrue("Expected zero syntax errors: " + pLexMat.errors, pLexMat.errors.isEmpty());

		// 3. lexerElement catch CATCH & FINALLY resync (L5166/L5174/L5175):
		//    LA(1)=TOKEN_REF, LA(2)=CATCH/FINALLY throws NVAE inside lexerElement() with input.range() at CATCH/FINALLY
		for (String missingSemiLex : new String[] {
			"lexer grammar Lc1; A : B catch [int e] {} B : 'b' ;",
			"lexer grammar Lc2; A : B finally {} B : 'b' ;"
		}) {
			QuietAntlrParser pCatch = parserFor(missingSemiLex);
			assertNotNull(pCatch.grammarSpec().getTree());
			assertFalse("Expected missing-semicolon error for " + missingSemiLex, pCatch.errors.isEmpty());
		}

		// 4. Parser element RULE_REF / TOKEN_REF follow matrices (L6371/6392/6395), atom STRING_LITERAL (L7745),
		//    setElement STRING_LITERAL followers (L8328), and element() catch scan-back to TOKEN_REF (L6702)
		String pMatrix =
			"grammar ElMat;\n" +
			"r : T+=ID\n" +
			"  | r {a} r[1] r . r (r) r<k=v> r ~ID r+ r? r* r 'a' r ID r {p}? r # lbl1\n" +
			"  | ID {a} ID . ID (ID) ID<k=v> ID ~ID ID+ ID? ID* ID 'a' ID ID ID {p}? ID # lbl2\n" +
			"  | 'a' {a} 'a' . 'a' ('a') 'a'<k=v> 'a' ~ID 'a'+ 'a'? 'a'* 'a' 'b' 'a' ID 'a' {p}? 'a' # lbl3\n" +
			"  | f<'a', 'b'> | ~('a'<k=v> | 'b')\n" +
			"  ;\n" +
			"f<A, B> : A B ;\n" +
			"ID : [a-z]+ ;\n";
		QuietAntlrParser pEl = parserFor(pMatrix);
		assertNotNull(pEl.grammarSpec().getTree());
		assertTrue("Expected zero syntax errors: " + pEl.errors, pEl.errors.isEmpty());

		// Direct EOF follower for element() (RULE_REF, TOKEN_REF) and atom() (STRING_LITERAL) + setElement() followers
		for (String single : new String[] { "r", "ID" }) {
			QuietAntlrParser pe = parserFor(single);
			assertNotNull(pe.element().getTree());
			assertEquals(0, pe.errors.size());
		}
		QuietAntlrParser pa = parserFor("'a'");
		assertNotNull(pa.atom().getTree());
		assertEquals(0, pa.errors.size());
		for (String setFrag : new String[] { "'a',", "'a'>", "'a'<k=v>" }) {
			QuietAntlrParser ps = parserFor(setFrag);
			assertNotNull(ps.setElement().getTree());
			assertEquals(0, ps.errors.size());
		}

		// element() catch L6702: scan back across intervening tokens until TOKEN_REF rule header
		QuietAntlrParser pScanTok = parserFor("grammar ScanTok;\na : 'a'\nB returns [int y] : 'b' ;\n");
		assertNotNull(pScanTok.grammarSpec().getTree());
		assertFalse(pScanTok.errors.isEmpty());

		// Direct isTemplateArgsAhead / scanTemplateArgs non-LT guard (L181, L185)
		QuietAntlrParser pNonLt = parserFor("ID");
		assertEquals(Boolean.FALSE, ScriptedTreeTestSupport.invoke(pNonLt, "isTemplateArgsAhead", new Class<?>[0]));
		assertEquals(Integer.valueOf(-1), ScriptedTreeTestSupport.invoke(
			pNonLt, "scanTemplateArgs", new Class<?>[] { int.class, int.class }, 1, 0));
	}
}
