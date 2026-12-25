/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenStream;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 3 deep coverage tests for ANTLR 3 generated {@link ANTLRParser}:
 * missing-semicolon lexer/parser rule recovery ({@code lexerElement}/{@code element}),
 * lookahead follow-set matrices ({@code lexerElement}, {@code setElement},
 * {@code lexerCommand}, {@code labeledLexerElement}, {@code ebnf}, {@code atom},
 * {@code tokensSpec}, {@code delegateGrammar}, {@code action}, {@code block}),
 * {@code actionElement}/{@code elementOption} {@code NoViableAltException} paths,
 * and direct-entry rule {@code catch} / {@code EarlyExitException} handlers.
 */
public class TestCovIter3AntlrParserDeep {

	private static class QuietParser extends ANTLRParser {
		final List<String> errors = new ArrayList<String>();
		final List<ErrorType> grammarErrors = new ArrayList<ErrorType>();

		QuietParser(TokenStream input) {
			super(input);
			setTreeAdaptor(new GrammarASTAdaptor());
		}

		@Override
		public void emitErrorMessage(String msg) {
			errors.add(msg);
		}

		@Override
		public void grammarError(ErrorType etype, Token token, Object... args) {
			grammarErrors.add(etype);
		}

		void pushEmptyFollow() {
			pushFollow(new org.antlr.runtime.BitSet());
		}
	}

	/**
	 * Scripted {@link CommonTokenStream} that overrides {@link #LA(int)} at a
	 * given token index after {@code passReads} reads, enabling deterministic
	 * testing of loop-decision vs loop-body error paths in ANTLR 3 parsers.
	 */
	private static final class FlipTokenStream extends CommonTokenStream {
		private final int flipIdx;
		private final int passReads;
		private final int firstLa1;
		private final int thenLa1;
		private int reads;

		FlipTokenStream(ANTLRLexer lexer, int flipIdx, int passReads, int firstLa1, int thenLa1) {
			super(lexer);
			this.flipIdx = flipIdx;
			this.passReads = passReads;
			this.firstLa1 = firstLa1;
			this.thenLa1 = thenLa1;
		}

		@Override
		public int LA(int i) {
			if (i == 1 && index() == flipIdx) {
				return reads++ < passReads ? firstLa1 : thenLa1;
			}
			return super.LA(i);
		}
	}

	private static QuietParser parserFor(String grammarText) {
		return parserFor(grammarText, false);
	}

	private static QuietParser parserFor(String grammarText, final boolean lexerRuleMode) {
		ANTLRLexer lex = new ANTLRLexer(new ANTLRStringStream(grammarText)) {
			@Override public void emitErrorMessage(String msg) { }
			@Override public void grammarError(ErrorType etype, Token token, Object... args) { }
			@Override public boolean inLexerRule() { return lexerRuleMode || super.inLexerRule(); }
		};
		CommonTokenStream tokens = new CommonTokenStream(lex);
		lex.tokens = tokens;
		return new QuietParser(tokens);
	}

	@Test
	public void testMissingSemicolonRecoveryInLexerAndParserElements() throws Exception {
		// 1. lexerElement catch recovery (L4899-4919):
		//    - ttype == CATCH (L4907-4908)
		//    - ttype == FINALLY (L4907-4908)
		//    - ttype == RETURNS with RULE_REF scan-back (L4910-4917)
		//    - ttype == AT with RULE_REF scan-back AND TOKEN_REF scan-back (L4910-4917 while loop >= 1 iter!)
		//    - ttype == COLON (L4899)
		//    - ttype == EOF (L4904-4905)
		String[] missingSemiLexerGrammars = {
			"grammar G;\nA : 'a' catch [int e] {}\nB : 'b';",
			"grammar G;\nA : 'a' finally {}\nB : 'b';",
			"grammar G;\nA : 'a'\nb returns [int x] : 'b';",
			"grammar G;\nA : 'a'\nb [int a] returns [int x] : 'b';",
			"grammar G;\nA : 'a'\nb @init {} : 'b';",
			"grammar G;\nA : 'a'\nB [int a] @init {} : 'b';",
			"grammar G;\nA : 'a'\nB : 'b';",
			"grammar G;\nA : 'a' "
		};
		for (String g : missingSemiLexerGrammars) {
			QuietParser p = parserFor(g);
			ANTLRParser.grammarSpec_return ret = p.grammarSpec();
			assertNotNull("Expected grammarSpec AST for: " + g, ret.getTree());
			assertFalse("Expected missing-semicolon syntax error for: " + g, p.errors.isEmpty());
		}

		// 2. element catch recovery (L6424-6439): parser rule missing ';' before COLON, RETURNS, CATCH, FINALLY, AT
		//    with both RULE_REF and TOKEN_REF scan-back (iterating while loop at L6435!)
		String[] missingSemiParserGrammars = {
			"grammar G;\na : 'a' catch [int e] {}\nb : 'b';",
			"grammar G;\na : 'a' finally {}\nb : 'b';",
			"grammar G;\na : 'a'\nb [int x] returns [int y] : 'b';",
			"grammar G;\na : 'a'\nB [int x] @init {} : 'b';",
			"grammar G;\na : 'a'\nb @init {} : 'b';",
			"grammar G;\na : 'a'\nB : 'b';"
		};
		for (String g : missingSemiParserGrammars) {
			QuietParser p = parserFor(g);
			ANTLRParser.grammarSpec_return ret = p.grammarSpec();
			assertNotNull("Expected grammarSpec AST for: " + g, ret.getTree());
			assertFalse("Expected missing-semicolon error for: " + g, p.errors.isEmpty());
		}
	}

	@Test
	public void testLexerAndParserLookaheadMatricesAndValidConstructs() throws Exception {
		// 1. Rich combined grammar covering:
		//    - delegateGrammar B1156 (import A, B; and import C;)
		//    - tokensSpec B1319/B1345 & v3tokenSpec B1647 (tokens { T1 = 'x'; T2; } and tokens { U1, U2 })
		//    - block B8290 (two ruleActions in one block -> list_ra != null)
		//    - ebnf B6900, element B6104/B6125, atom B7478
		//    - labeledLexerElement B5009 (a=. b=[a] c=~'a' d=FRAG e='a' f=TOK g=('a'))
		//    - lexerElement B4500/B4521/B4524/B4578/B4581/B4793 (TOKEN_REF, RULE_REF, labeled, block followed by every follow token!)
		//    - lexerCommand B5430/B5454 (skip/mode(M) followed by COMMA, OR, SEMI)
		String richGrammar =
			"grammar Rich;\n" +
			"import A, B;\n" +
			"import C;\n" +
			"tokens { T1, T2 }\n" +
			"@header { /* h */ }\n" +
			"@lexer::members { /* m */ }\n" +
			"r : ( @init {} @after {} : T1 )\n" +
			"  | (T1) {act} (T1) . (T1) (T1) (T1) ~T1 (T1) 'a' (T1) T1 (T1) {p}? (T1) # lbl\n" +
			"  | x=T1 y+=T2 T1<opt=1> r[1] r<a, b> r<a.b> r<a>\n" +
			"  | ~('a' | 'b'..'c' | T1)\n" +
			"  ;\n" +
			"L1 : A {act} A . A [a] A (A) A ~'a' A+ A? A* A 'x' A B A {p}? -> skip, popMode\n" +
			"   | A -> mode(M), skip\n" +
			"   | F {act} F . F [a] F (F) F ~'a' F+ F? F* F 'x' F B F {p}? -> skip\n" +
			"   | F -> mode(M)\n" +
			"   | (A) {act} (A) . (A) [a] (A) (A) (A) ~'a' (A) 'x' (A) B (A) {p}? -> skip\n" +
			"   | (A)\n" +
			"   ;\n" +
			"L2 : a=. b=[a] c=~'a' d=F e='a' f=A g=('a') h+=A\n" +
			"   | x=A {act} x=A . x=A [a] x=A (A) x=A ~'a' x=A 'x' x=A B x=A {p}? -> skip\n" +
			"   | x=A | x=A+ | x=A? | x=A* | (x=A)\n" +
			"   ;\n" +
			"fragment F : 'f' ;\n" +
			"A : 'a' ;\n" +
			"B : 'b' ;\n";
		QuietParser pRich = parserFor(richGrammar);
		GrammarRootAST root = (GrammarRootAST) pRich.grammarSpec().getTree();
		assertNotNull(root);
		assertTrue("Expected zero syntax errors on Rich grammar, got: " + pRich.errors, pRich.errors.isEmpty());

		// 2. v3 tokensSpec with '=' and ';' (B1319, B1345, B1647) + grammarType without lexer/parser prefix
		QuietParser pV3Tok = parserFor("lexer grammar V3T; tokens { A = 'a'; B; } X : 'x' ;");
		assertNotNull(pV3Tok.grammarSpec().getTree());
		assertTrue(pV3Tok.grammarErrors.contains(ErrorType.V3_TOKENS_SYNTAX));

		// 3. Direct rule-level follow-set coverage for lexerCommand (RPAREN), setElement (B8061 8/34!),
		//    action (B1907 LA17_2 != COLONCOLON), actionElement (B6492/B6514/B6517), ebnf (EOF), atom (B7478)
		for (String cmd : new String[]{ "skip )", "skip |", "skip ,", "skip ;", "mode(M) )", "mode(M) |", "mode(M) ,", "mode(M) ;" }) {
			QuietParser pc = parserFor(cmd);
			assertNotNull(pc.lexerCommand().getTree());
			assertTrue("Unexpected error on lexerCommand(" + cmd + "): " + pc.errors, pc.errors.isEmpty());
		}

		// setElement B8061: 'a' followed by every valid follow token + range 'a'..'z' (lexerRuleMode=true so '[a]' lexes as LEXER_CHAR_SET!)
		String[] setFollowers = {
			"", "{act}", ".", "[a]", "(", "~", "|", "+", "#", "?", "->", ")", "r", ";", "{p}?", "*", "'b'", "T"
		};
		for (String f : setFollowers) {
			QuietParser ps = parserFor("'a' " + f, true);
			assertNotNull(ps.setElement().getTree());
			assertTrue("Unexpected error on setElement('a' " + f + "): " + ps.errors, ps.errors.isEmpty());
		}
		QuietParser psRange = parserFor("'a'..'z'", true);
		assertNotNull(psRange.setElement().getTree());
		assertTrue(psRange.errors.isEmpty());

		// action B1907: '@lexer {}' where LA17_2 is ACTION (not COLONCOLON -> takes scope-less branch!)
		QuietParser pActNoScope = parserFor("@lexer {}");
		assertNotNull(pActNoScope.action().getTree());

		// actionElement B6492/B6514/B6517 + L6522-6529 NoViableAltException!
		String[] actFollowers = {
			"", "{act}", ".", "[a]", "(", "~", "|", "#", "->", ")", "r", ";", "{p}?", "'a'", "T"
		};
		for (String f : actFollowers) {
			QuietParser pa1 = parserFor("{a} " + f, true);
			assertNotNull(pa1.actionElement().getTree());
			assertTrue("Unexpected error on actionElement({a} " + f + "): " + pa1.errors, pa1.errors.isEmpty());

			QuietParser pa2 = parserFor("{a}? " + f, true);
			assertNotNull(pa2.actionElement().getTree());
			assertTrue("Unexpected error on actionElement({a}? " + f + "): " + pa2.errors, pa2.errors.isEmpty());
		}
		QuietParser paOpt = parserFor("{a}?<fail='x'>");
		assertNotNull(paOpt.actionElement().getTree());
		assertTrue(paOpt.errors.isEmpty());

		// actionElement L6522-6529 NVAE: "{a}? :" (LA57_1==QUESTION, LA57_2==COLON -> not follow and not LT -> throws NVAE, caught by actionElement!)
		QuietParser paNvae = parserFor("{a}? :");
		assertNotNull(paNvae.actionElement().getTree());
		assertFalse(paNvae.errors.isEmpty());

		// actionElement LA57_1 not in follow (e.g. "{a} :") -> NVAE at L6503
		QuietParser paNvae1 = parserFor("{a} :");
		assertNotNull(paNvae1.actionElement().getTree());
		assertFalse(paNvae1.errors.isEmpty());

		// ebnf B6900 with EOF directly after "(a)"
		QuietParser pEbnfEof = parserFor("(a)");
		assertNotNull(pEbnfEof.ebnf().getTree());
		assertTrue(pEbnfEof.errors.isEmpty());

		// elementOption B8961/B8964 + L8969-8976 NVAE ("a ;" where LA83_2==SEMI is neither COMMA/DOT/GT nor ASSIGN!)
		for (String opt : new String[]{ "a,", "a.b", "a>", "a=1", "a='s'", "a=b.c" }) {
			QuietParser po = parserFor(opt);
			assertNotNull(po.elementOption().getTree());
			assertTrue("Unexpected error on elementOption(" + opt + "): " + po.errors, po.errors.isEmpty());
		}
		QuietParser poNvae = parserFor("a ;");
		assertNotNull(poNvae.elementOption().getTree());
		assertFalse(poNvae.errors.isEmpty());

		// element B6104 & atom B7478 with EOF directly after rule ref / labeled element
		QuietParser pElemEof = parserFor("r");
		assertNotNull(pElemEof.element().getTree());
		assertTrue(pElemEof.errors.isEmpty());
		QuietParser pAtomEof = parserFor("r");
		assertNotNull(pAtomEof.atom().getTree());
		assertTrue(pAtomEof.errors.isEmpty());
	}

	@Test
	public void testDirectRuleCatchBlocksAndScriptedEarlyExitRecovery() throws Exception {
		// 1. Direct entry rules hitting their catch (RecognitionException re) blocks cleanly:
		//    blockSuffix (L7036-7039), wildcard (L7707-7710), qid (L9259-9262), labeledAlt (L3799-3802),
		//    alternativeEntry (L9317-9320), elementEntry (L9375-9378), ruleEntry (L9433-9436), blockEntry (L9491-9494)
		QuietParser pBs = parserFor(";");
		assertNotNull(pBs.blockSuffix().getTree());
		assertFalse(pBs.errors.isEmpty());

		QuietParser pWc = parserFor(";");
		assertNotNull(pWc.wildcard().getTree());
		assertFalse(pWc.errors.isEmpty());

		QuietParser pQid = parserFor(";");
		assertNotNull(pQid.qid().getTree());
		assertFalse(pQid.errors.isEmpty());

		// ruleref (L8504-8505, L8508) rethrows RecognitionException directly when follow stack does not permit insertion!
		QuietParser pRr = parserFor(":");
		pRr.pushEmptyFollow();
		try {
			pRr.ruleref();
			fail("expected RecognitionException from ruleref(':')");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		// labeledAlt (L3799-3802): 'a # ;' fails matching id after '#' -> catch block!
		QuietParser pLa = parserFor("a # ;");
		assertNotNull(pLa.labeledAlt().getTree());
		assertFalse(pLa.errors.isEmpty());

		// Direct entry rules failing match(EOF) -> catch blocks (L9317-9320, L9375-9378, L9433-9436, L9491-9494)!
		QuietParser pAltEntry = parserFor("a ;");
		assertNotNull(pAltEntry.alternativeEntry().getTree());
		assertFalse(pAltEntry.errors.isEmpty());

		QuietParser pElemEntry = parserFor("a ;");
		assertNotNull(pElemEntry.elementEntry().getTree());
		assertFalse(pElemEntry.errors.isEmpty());

		QuietParser pRuleEntry = parserFor("a : b ; ;");
		assertNotNull(pRuleEntry.ruleEntry().getTree());
		assertFalse(pRuleEntry.errors.isEmpty());

		QuietParser pBlkEntry = parserFor("(a) ;");
		assertNotNull(pBlkEntry.blockEntry().getTree());
		assertFalse(pBlkEntry.errors.isEmpty());

		// 2. Deterministic match(OR) failure + scripted FlipTokenStream for loop EarlyExitException:
		//    a) altList (L5845-5848), ruleAltList (L3723-3726), lexerAltList (L4152-4155):
		//       match(OR) fails with MismatchedTokenException -> enters each rule's catch (RecognitionException) block!
		QuietParser pAltCatch = new QuietParser(new CommonTokenStream(new ANTLRLexer(new ANTLRStringStream("a|b")))) {
			@Override public Object match(org.antlr.runtime.IntStream in, int ttype, org.antlr.runtime.BitSet follow) throws RecognitionException {
				if (ttype == ANTLRParser.OR) throw new org.antlr.runtime.MismatchedTokenException(ttype, in);
				return super.match(in, ttype, follow);
			}
		};
		assertNotNull(pAltCatch.altList().getTree());
		assertFalse(pAltCatch.errors.isEmpty());

		QuietParser pRuleAltCatch = new QuietParser(new CommonTokenStream(new ANTLRLexer(new ANTLRStringStream("a|b")))) {
			@Override public Object match(org.antlr.runtime.IntStream in, int ttype, org.antlr.runtime.BitSet follow) throws RecognitionException {
				if (ttype == ANTLRParser.OR) throw new org.antlr.runtime.MismatchedTokenException(ttype, in);
				return super.match(in, ttype, follow);
			}
		};
		assertNotNull(pRuleAltCatch.ruleAltList().getTree());
		assertFalse(pRuleAltCatch.errors.isEmpty());

		QuietParser pLexAltCatch = new QuietParser(new CommonTokenStream(new ANTLRLexer(new ANTLRStringStream("'a'|'b'")))) {
			@Override public Object match(org.antlr.runtime.IntStream in, int ttype, org.antlr.runtime.BitSet follow) throws RecognitionException {
				if (ttype == ANTLRParser.OR) throw new org.antlr.runtime.MismatchedTokenException(ttype, in);
				return super.match(in, ttype, follow);
			}
		};
		assertNotNull(pLexAltCatch.lexerAltList().getTree());
		assertFalse(pLexAltCatch.errors.isEmpty());

		//    d) lexerElements EarlyExitException(37) (L4362-4364): at index 0, alt38 sees STRING_LITERAL (enters non-empty alt 1),
		//       then loop37 sees SEMI (cnt37==0 -> throws EarlyExitException -> caught by lexerElements)!
		ANTLRLexer lexLE = new ANTLRLexer(new ANTLRStringStream("'a'"));
		QuietParser pLexElemsEee = new QuietParser(new FlipTokenStream(lexLE, 0, 1, ANTLRParser.STRING_LITERAL, ANTLRParser.SEMI));
		assertNotNull(pLexElemsEee.lexerElements().getTree());
		assertFalse(pLexElemsEee.errors.isEmpty());

		//    e) alternative EarlyExitException(52) (L5949-5951): at index 0, LA51_0 (elementOptions?) and LA53_0 (alt53) see TOKEN_REF (passReads=2),
		//       then loop52 sees SEMI (cnt52==0 -> throws EarlyExitException -> caught by alternative)!
		ANTLRLexer lexAltE = new ANTLRLexer(new ANTLRStringStream("A"));
		QuietParser pAltEee = new QuietParser(new FlipTokenStream(lexAltE, 0, 2, ANTLRParser.TOKEN_REF, ANTLRParser.SEMI));
		assertNotNull(pAltEee.alternative().getTree());
		assertFalse(pAltEee.errors.isEmpty());

		//    f) tokensSpec EarlyExitException(11) (L1551-1553): "tokens{A='a';}" -> index 1 is 'A'; alt12 reads LA(2)='A' (passReads=1?
		//       Actually alt12 checks LA(2)/LA(3) at index 0, then consumes TOKENS_SPEC to index 1 where loop11 sees RBRACE -> cnt11==0 -> EEE)!
		ANTLRLexer lexTokSpec = new ANTLRLexer(new ANTLRStringStream("tokens{A='a';}"));
		QuietParser pTokEee = new QuietParser(new FlipTokenStream(lexTokSpec, 1, 0, ANTLRParser.TOKEN_REF, ANTLRParser.RBRACE));
		assertNotNull(pTokEee.tokensSpec().getTree());
		assertFalse(pTokEee.errors.isEmpty());

		// 3. grammarType with empty / missing lexer|parser keyword (default GRAMMAR) & with lexer/parser (B521)
		QuietParser pGtPlain = parserFor("grammar");
		assertEquals(ANTLRParser.COMBINED, ((GrammarRootAST) pGtPlain.grammarType().getTree()).grammarType);
		QuietParser pGtLex = parserFor("lexer grammar");
		assertEquals(ANTLRParser.LEXER, ((GrammarRootAST) pGtLex.grammarType().getTree()).grammarType);
		QuietParser pGtPar = parserFor("parser grammar");
		assertEquals(ANTLRParser.PARSER, ((GrammarRootAST) pGtPar.grammarType().getTree()).grammarType);
	}
}
