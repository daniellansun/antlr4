/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.BitSet;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.IntStream;
import org.antlr.runtime.MismatchedTokenException;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenSource;
import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.lang.reflect.InvocationTargetException;

import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrLexer;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.QuietAntlrParser;
import static org.antlr.v4.parse.ScriptedTreeTestSupport.invokeNoArg;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated coverage for ANTLR 3 generated {@link ANTLRParser} and
 * {@link ToolANTLRParser}: valid grammar constructs, follow-set matrices,
 * direct entry-point rules, missing-semicolon resync, malformed grammar
 * recovery corpora, and scripted {@code EarlyExitException}/mismatch handlers.
 */
public class TestLegacyAntlrParser {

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

	private static QuietAntlrParser parserFor(String text, final boolean lexerRuleMode) {
		QuietAntlrLexer lex = new QuietAntlrLexer(new ANTLRStringStream(text)) {
			@Override public boolean inLexerRule() { return lexerRuleMode || super.inLexerRule(); }
		};
		CommonTokenStream tokens = new CommonTokenStream(lex);
		lex.tokens = tokens;
		return new QuietAntlrParser(tokens);
	}

	private static QuietAntlrParser parserFor(String text) {
		return parserFor(text, false);
	}

	private static ToolANTLRParser toolParserFor(String text, Tool tool) {
		ANTLRStringStream in = new ANTLRStringStream(text);
		QuietAntlrLexer lex = new QuietAntlrLexer(in);
		CommonTokenStream tokens = new CommonTokenStream(lex);
		lex.tokens = tokens;
		ToolANTLRParser parser = new ToolANTLRParser(tokens, tool);
		parser.setTreeAdaptor(new GrammarASTAdaptor(in));
		return parser;
	}

	private static boolean hasError(ErrorQueue eq, ErrorType type) {
		for (ANTLRMessage m : eq.errors) {
			if (m.getErrorType() == type) {
				return true;
			}
		}
		return false;
	}

	private static boolean containsType(GrammarAST tree, int expectedType) {
		if (tree.getType() == expectedType) {
			return true;
		}
		for (int i = 0; i < tree.getChildCount(); i++) {
			if (containsType((GrammarAST) tree.getChild(i), expectedType)) {
				return true;
			}
		}
		return false;
	}

	@Test
	public void testValidGrammarsEntryPointsAndFollowMatrices() throws Exception {
		// 1. Rich combined grammar exercising parser/lexer lookahead matrices, v3 tokens, options, actions, sets
		String richGrammar =
			"grammar Rich;\n" +
			"options { superClass = com.example.BaseParser; k = 2; }\n" +
			"import A, B;\n" +
			"import C, alias = D;\n" +
			"tokens { T1, T2, }\n" +
			"channels { CH1, CH2, }\n" +
			"@header { /* h */ }\n" +
			"@lexer::members { /* m */ }\n" +
			"r : ( @init {} @after {} : T1 )\n" +
			"  | <assoc=right>\n" +
			"  | (T1) {act} (T1) . (T1) (T1) (T1) ~T1 (T1) 'a' (T1) T1 (T1) {p}? (T1) # lbl\n" +
			"  | x=T1 y+=T2 T1<opt=1> r[1] r<a, b> r<a.b> r<a>\n" +
			"  | ~('a'<k=v> | 'b'..'c' | T1<k=v>)\n" +
			"  | { int x = 1; }<k=v> { true }?<fail='msg'> ('a' | 'b')?? ('c')*? ('d')+?\n" +
			"  | . <any> | ~T1 | (T1 | 'a')?\n" +
			"  ;\n" +
			"L1 : A {act} A . A [a] A (A) A ~'a' A+ A? A* A 'x' A B A {p}? -> skip, popMode\n" +
			"   | A -> mode(M), skip, channel(2), BARE_TOK\n" +
			"   | F {act} F . F [a] F (F) F ~'a' F+ F? F* F 'x' F B F {p}? -> bareRule\n" +
			"   | F -> mode(M)\n" +
			"   | (A) {act} (A) . (A) [a] (A) (A) (A) ~'a' (A) 'x' (A) B (A) {p}? -> skip\n" +
			"   | (A)\n" +
			"   ;\n" +
			"L2 : a=. b=[a] c=~'a' d=F e='a' f=A g=('a') h+=A z+=('e' | 'f')\n" +
			"   | x=A {act} x=A . x=A [a] x=A (A) x=A ~'a' x=A 'x' x=A B x=A {p}? -> skip\n" +
			"   | x=A -> skip | x=A | x=A+ | x=A? | x=A* | (x=A) | x=A\n" +
			"   ;\n" +
			"fragment F : 'f' ;\n" +
			"A : 'a' ;\n" +
			"B : 'b' ;\n";
		QuietAntlrParser pRich = parserFor(richGrammar);
		GrammarRootAST root = (GrammarRootAST) pRich.grammarSpec().getTree();
		assertNotNull(root);
		assertTrue("Unexpected errors: " + pRich.errors, pRich.errors.isEmpty());

		// RareParserForms with dotted import, dotted element-option recovery, and lexer block commands
		ErrorQueue rareEq = new ErrorQueue();
		GrammarRootAST rareRoot = ToolTestSupport.newQuietTool(rareEq).parseGrammarFromString(
			"grammar RareParserForms;\noptions { superClass = com.example.BaseParser; k = 2; }\n" +
			"import A.B, alias = C;\ntokens { V3A = 'a'; V3B; }\nchannels { CH1, CH2, }\n" +
			"start : <assoc=right> | ~('a'<k=v> | ID<k=v>) | ID<pkg.opt=pkg.val, flag, s='x', a={1}, n=9> ;\n" +
			"L3 : ('x' -> skip | 'y' -> more) ;\nID : [a-z]+ ;\n");
		assertNotNull(rareRoot);
		assertEquals("RareParserForms", rareRoot.getGrammarName());

		// Also parse through Grammar / LexerGrammar tool pipelines
		ErrorQueue pEq = new ErrorQueue();
		new Grammar(
			"grammar P;\n@members { int x; }\ntokens { EXTRA, ALSO, }\n" +
			"a : ID<foo> ID<bar=baz> ID<b='s'> ID<c={x}> ID<d=1> ;\n" +
			"b : {true}? <fail='no'> ID ;\nc : {x=1;} ID ;\nd : ~ID ;\ne : ~('a' | 'b') ;\n" +
			"f : . <any> ;\ng : x=ID+ y=(ID | 'a')* ;\nh : (ID | 'a')? ;\n" +
			"ID : [A-Z]+ ;\nWS : [ \\t]+ -> skip ;\n", pEq);
		assertFalse(pEq.toString(), hasError(pEq, ErrorType.SYNTAX_ERROR));

		ErrorQueue lEq = new ErrorQueue();
		new LexerGrammar(
			"lexer grammar L;\nchannels { EXTRA }\nfragment F : 'f' ;\nA : [a-z] ;\nB : 'a'..'z' ;\n" +
			"C : ~[0-9] ;\nD : ~('x' | 'y') ;\nE : . ;\nG : x='a'+ ;\nH : y=('a' | 'b')* ;\n" +
			"I : 'ab' -> channel(1), type(2) ;\nJ : 'c' -> skip ;\nK : {int z=1;} 'd' ;\n" +
			"M : {true}? 'e' ;\nP : F ;\n", lEq);
		assertFalse(lEq.toString(), hasError(lEq, ErrorType.SYNTAX_ERROR));

		// v3 tokens & empty tokens
		QuietAntlrParser pV3 = parserFor("lexer grammar V3T; tokens { A = 'a'; B; } X : 'x' ;");
		assertNotNull(pV3.grammarSpec().getTree());
		assertTrue(pV3.grammarErrors.contains(ErrorType.V3_TOKENS_SYNTAX));
		ErrorQueue v3Eq = new ErrorQueue();
		new Grammar("grammar V;\ntokens { A='a'; B; }\na : A ;\n", v3Eq);
		assertTrue(hasError(v3Eq, ErrorType.V3_TOKENS_SYNTAX) || hasError(v3Eq, ErrorType.V3_ASSIGN_IN_TOKENS));
		ErrorQueue emptyEq = new ErrorQueue();
		assertNotNull(new Grammar("grammar E;\ntokens { }\na : 'a' ;\n", emptyEq).getRule("a"));
		assertFalse(hasError(emptyEq, ErrorType.V3_TOKENS_SYNTAX));

		// grammarType alternatives
		assertEquals(ANTLRParser.COMBINED, ((GrammarRootAST) parserFor("grammar").grammarType().getTree()).grammarType);
		assertEquals(ANTLRParser.LEXER, ((GrammarRootAST) parserFor("lexer grammar").grammarType().getTree()).grammarType);
		assertEquals(ANTLRParser.PARSER, ((GrammarRootAST) parserFor("parser grammar").grammarType().getTree()).grammarType);

		// Direct rule invocations & expected AST node types
		Object[][] treeChecks = {
			{ "tokensSpec", "tokens { A }", ANTLRParser.TOKENS_SPEC },
			{ "tokensSpec", "tokens { A = 'a'; }", ANTLRParser.TOKENS_SPEC },
			{ "channelsSpec", "channels { HIDDEN, }", ANTLRParser.CHANNELS },
			{ "delegateGrammars", "import L;", ANTLRParser.IMPORT },
			{ "delegateGrammars", "import P=L;", ANTLRParser.IMPORT },
			{ "action", "@header { package p; }", ANTLRParser.AT },
			{ "action", "@lexer::header { package p; }", ANTLRParser.AT },
			{ "action", "@parser::members { int x; }", ANTLRParser.AT },
			{ "setElement", "'a'..'z'", ANTLRParser.RANGE },
			{ "setElement", "'a'", ANTLRParser.STRING_LITERAL },
			{ "setElement", "ID", ANTLRParser.TOKEN_REF },
		};
		for (Object[] tc : treeChecks) {
			QuietAntlrParser p = parserFor((String) tc[1]);
			Object ret = invokeNoArg(p, (String) tc[0]);
			GrammarAST tree = (GrammarAST) invokeNoArg(ret, "getTree");
			assertNotNull(tree);
			assertTrue(containsType(tree, (Integer) tc[2]));
		}

		// Valid direct invocations across all standalone & internal parser entry points
		String[][] validRules = {
			{ "optionsSpec", "options { language=Java; }" }, { "option", "language=Java;" },
			{ "optionValue", "Java" }, { "delegateGrammar", "L" }, { "tokensSpec", "tokens { }" },
			{ "action", "@lexer {}" }, { "actionScopeName", "header" }, { "modeSpec", "mode M; A:'a';" }, { "rules", "s : ID ;" },
			{ "rule", "s : ID ;" }, { "parserRule", "s : ID ;" }, { "lexerRule", "ID : 'a' ;" },
			{ "lexerRule", "A : 'a' | 'b' ;" }, { "exceptionHandler", "catch [Exception e] {;}" },
			{ "finallyClause", "finally {;}" }, { "ruleReturns", "returns [int r]" },
			{ "throwsSpec", "throws E" }, { "localsSpec", "locals [int x]" }, { "ruleAction", "@init {;}" },
			{ "atom", "ID" }, { "atom", "r" }, { "wildcard", "." }, { "notSet", "~ID" },
			{ "range", "'a'..'z'" }, { "terminal", "'a'" }, { "id", "ID" }, { "qid", "a.b" },
			{ "block", "(ID)" }, { "block", "(options {k=1} : ID)" }, { "block", "('a' | 'b')" },
			{ "ruleref", "s[1]" }, { "elementOptions", "<assoc=right>" }, { "elementOption", "assoc=right" },
			{ "prequelConstruct", "options { language=Java; }" }, { "ruleBlock", "s : ID ;" },
			{ "ruleAltList", "ID | INT" }, { "labeledAlt", "ID" }, { "alternative", "ID" },
			{ "element", "ID" }, { "element", "r" }, { "actionElement", "{;}" }, { "actionElement", "{a}?<fail='x'>" },
			{ "labeledElement", "a=ID" }, { "ebnf", "(ID)?" }, { "ebnf", "(a)" }, { "blockSuffix", "?" },
			{ "ebnfSuffix", "?" }, { "altList", "ID | INT" }, { "blockSet", "'a' | 'b'" },
			{ "ruleEntry", "s : ID ;" }, { "alternativeEntry", "ID 'a'" }, { "elementEntry", "ID+" },
			{ "blockEntry", "(ID | 'x')" }, { "lexerRuleBlock", "A : 'a' ;" }, { "lexerAlt", "'a'" },
			{ "lexerElements", "'a'" }, { "lexerElement", "'a'" }, { "lexerAtom", "[a-z]" },
			{ "lexerBlock", "('a' | 'b')" }, { "lexerCommands", "-> skip" }, { "lexerCommand", "mode(X)" },
			{ "lexerCommand", "channel(HIDDEN)" }, { "lexerCommandName", "skip" }, { "lexerCommandExpr", "skip" },
			{ "exceptionGroup", "catch [E e] {;} finally {;}" }, { "exceptionGroup", "options { }" },
			{ "rulePrequels", "returns [int r]" }, { "rulePrequel", "returns [int r]" },
			{ "v3tokenSpec", "A = 'a' ;" }, { "v3tokenSpec", "A ;" }, { "v3tokenSpec", "A=1" }, { "sync", ";" }
		};
		for (String[] vr : validRules) {
			QuietAntlrParser p = parserFor(vr[1], vr[0].startsWith("lexer"));
			try {
				Object ret = invokeNoArg(p, vr[0]);
				assertNotNull(ret);
				if (ret instanceof org.antlr.runtime.ParserRuleReturnScope) {
					invokeNoArg(ret, "getTree");
				}
			}
			catch (InvocationTargetException e) {
				assertTrue(e.getCause() instanceof RecognitionException || e.getCause() instanceof RuntimeException);
			}
		}

		// Follow-set matrices: lexerCommand, setElement, actionElement, elementOption
		for (String cmd : new String[] { "skip )", "skip |", "skip ,", "skip ;", "mode(M) )", "mode(M) |", "mode(M) ,", "mode(M) ;" }) {
			QuietAntlrParser p = parserFor(cmd);
			assertNotNull(p.lexerCommand().getTree());
			assertTrue(p.errors.isEmpty());
		}
		String[] setFollowers = {
			"", "{act}", ".", "[a]", "(", "~", "|", "+", "#", "?", "->", ")", "r", ";", "{p}?", "*", "'b'", "T"
		};
		for (String f : setFollowers) {
			QuietAntlrParser ps = parserFor("'a' " + f, true);
			assertNotNull(ps.setElement().getTree());
			assertTrue(ps.errors.isEmpty());
		}
		assertTrue(parserFor("'a'..'z'", true).setElement().getTree() != null);
		String[] actFollowers = {
			"", "{act}", ".", "[a]", "(", "~", "|", "#", "->", ")", "r", ";", "{p}?", "'a'", "T"
		};
		for (String f : actFollowers) {
			QuietAntlrParser pa1 = parserFor("{a} " + f, true);
			assertNotNull(pa1.actionElement().getTree());
			assertTrue(pa1.errors.isEmpty());
			QuietAntlrParser pa2 = parserFor("{a}? " + f, true);
			assertNotNull(pa2.actionElement().getTree());
			assertTrue(pa2.errors.isEmpty());
		}
		for (String opt : new String[] { "a,", "a.b", "a>", "a=1", "a='s'", "a=b.c" }) {
			QuietAntlrParser po = parserFor(opt);
			assertNotNull(po.elementOption().getTree());
			assertTrue(po.errors.isEmpty());
		}
	}

	@Test
	public void testMissingSemicolonAndMalformedGrammarRecoveryCorpora() throws Exception {
		// 1. Missing semicolon recovery in lexerElement & element catch blocks
		String[] missingSemi = {
			"grammar G;\nA : 'a' catch [int e] {}\nB : 'b';",
			"grammar G;\nA : 'a' finally {}\nB : 'b';",
			"grammar G;\nA : 'a'\nb returns [int x] : 'b';",
			"grammar G;\nA : 'a'\nb [int a] returns [int x] : 'b';",
			"grammar G;\nA : 'a'\nb @init {} : 'b';",
			"grammar G;\nA : 'a'\nB [int a] @init {} : 'b';",
			"grammar G;\nA : 'a'\nB : 'b';",
			"grammar G;\nA : 'a' ",
			"grammar G;\na : 'a' catch [int e] {}\nb : 'b';",
			"grammar G;\na : 'a' finally {}\nb : 'b';",
			"grammar G;\na : 'a'\nb [int x] returns [int y] : 'b';",
			"grammar G;\na : 'a'\nB [int x] @init {} : 'b';",
			"grammar G;\na : 'a'\nb @init {} : 'b';",
			"grammar G;\na : 'a'\nB : 'b';",
			"lexer grammar L;\nA : 'a' 'b'\nB : 'c' ;\nfragment C : 'd'\nD : 'e' ;\n"
		};
		for (String g : missingSemi) {
			QuietAntlrParser p = parserFor(g);
			assertNotNull(p.grammarSpec().getTree());
			assertFalse("Expected missing-semicolon error for: " + g, p.errors.isEmpty());
		}

		// 2. Resync through Tool/Grammar/LexerGrammar pipelines
		ErrorQueue resyncP = new ErrorQueue();
		new Grammar(
			"grammar Bad;\na : 'a'\nb : 'b' ;\nc : 'c' returns [int x]\nd : 'd' ;\n" +
			"e : 'e' catch [E ex] { }\nf : 'f' ;\ng : 'g' finally { }\nh : 'h' ;\n@members { int m; }\ni : 'i'\n", resyncP);
		assertTrue(hasError(resyncP, ErrorType.SYNTAX_ERROR));

		ErrorQueue resyncL = new ErrorQueue();
		new LexerGrammar(
			"lexer grammar L;\nA : 'a'\nB : 'b' ;\nC : 'c' -> skip\nD : x='d'+ ;\n" +
			"E : y=('e' | 'f')* ;\nfragment F : 'g' {side();} ;\nH : 'h' EOF ;\n", resyncL);
		assertTrue(hasError(resyncL, ErrorType.SYNTAX_ERROR));

		String[] syntaxBad = {
			"grammar T;\ntokens { A . }\na : A ;\n", "grammar T;\ntokens { + }\na : 'a' ;\n",
			"grammar T;\ntokens { 'a' }\na : 'a' ;\n", "lexer grammar L;\nA : foo : 'b' ;\n",
			"lexer grammar L;\nA : FOO : 'b' ;\n", "lexer grammar L;\nA : , 'b' ;\n",
			"lexer grammar L;\nA : x=FOO : 'b' ;\n", "grammar T;\na : ID<,> ;\nID : [A-Z]+ ;\n",
			"grammar T;\na : ID<foo=> ;\nID : [A-Z]+ ;\n", "grammar T;\nimport Foo = ;\na : 'a' ;\n",
			"grammar P;\na : ID = ;\nb : ( 'x' ;\nc : 'c' { int q = 1; } 'd' ;\nd : 'd' EOF ;\nID : [A-Z]+ ;\n"
		};
		for (String g : syntaxBad) {
			ErrorQueue eq = new ErrorQueue();
			if (g.startsWith("lexer grammar")) {
				new LexerGrammar(g, eq);
			}
			else {
				new Grammar(g, eq);
			}
			assertTrue(g, hasError(eq, ErrorType.SYNTAX_ERROR));
		}

		// 3. Broad malformed grammar corpus via ToolANTLRParser (exercises ToolANTLRParser error reporting)
		String[] malformed = {
			"grammar T; options { language } s:A; A:'a';", "grammar T; import ; s:A; A:'a';",
			"grammar T; tokens { = } s:A; A:'a';", "grammar T; @ {;} s:A; A:'a';",
			"grammar T; s : ID catch ; A:'a';", "grammar T; s : ID finally ; A:'a';",
			"lexer grammar L; A : -> ;", "grammar T; s : [a- ; A:'a';", "tree grammar T; s : ID;",
			"grammar B; options { = 1; } r : 'a' ;", "grammar B; tokens { 123 } r : 'a' ;",
			"grammar B; channels { 123 } r : 'a' ;", "grammar B; import 123; r : 'a' ;",
			"grammar B; 123 : 'a' ;", "grammar B; r : | ;", "grammar B; r : ID< = 1 > ;",
			"grammar B; r : ~() ;", "grammar B; r : ~(123) ;", "grammar B; r : ( 'a' ) <k=v> ;",
			"grammar B; L : 'a' -> 123 ;", "grammar B; L : 'a' -> mode( ) ;",
			"grammar B; L : 'a' -> mode : ;", "grammar B; L : 'a' -> MODE_TOK : ;",
			"grammar B; r : 'a' ; catch 123 finally 456", "grammar B; r : x= ;", "grammar B; L : x= ;",
			"grammar B; r : { }< = > ;", "grammar B; r : { }?< = > ;", "grammar B; L : 'a'.. ;",
			"grammar B; mode 123; A : 'a' ;", "grammar B; r throws 123 : 'a' ;",
			"grammar B; r returns 123 : 'a' ;", "grammar B; r locals 123 : 'a' ;", "grammar B; r : A.123 ;",
			"grammar T options { language=Java; } s:A; A:'a';", "grammar T; options language=Java; } s:A; A:'a';",
			"grammar T; options { =Java; } s:A; A:'a';", "grammar T; import L s:A; A:'a';",
			"grammar T; tokens A } s:A; A:'a';", "grammar T; channels HIDDEN } s:A; A:'a';",
			"grammar T; @header package p; } s:A; A:'a';", "grammar T; s returns int r] : A ; A:'a';",
			"grammar T; s throws : A ; A:'a';", "grammar T; s locals int x] : A ; A:'a';",
			"grammar T; s @init : A ; A:'a';", "grammar T; s : (A | B ; A:'a'; B:'b';",
			"grammar T; s : A+? ; A:'a';", "grammar T; s : A*? ; A:'a';", "grammar T; s : A?? ; A:'a';",
			"lexer grammar L; A : 'a' -> type ;", "lexer grammar L; mode ; A:'a';",
			"grammar T; s : A catch [E e] ; A:'a';", "grammar T; s : A< ; A:'a';",
			"grammar T; s : A> ; A:'a';", "grammar T; s : A= ; A:'a';", "grammar T; s : +=A ; A:'a';",
			"grammar T; s : A.. ; A:'a';", "grammar T; s : ~ ; A:'a';", "grammar T; s : .<> ; A:'a';",
			"grammar T; fragment s : A ; A:'a';", "parser grammar P; s : A ;", "lexer grammar L; A : ;",
			"grammar T; s : A ; A : 'a' -> channel( ;", "grammar T; @lexer::members {;} s:A; A:'a';",
			"grammar T; options { tokenVocab=L; k= ; } s:A; A:'a';"
		};
		int totalToolErrors = 0;
		for (String bad : malformed) {
			ErrorQueue eq = new ErrorQueue();
			Tool t = ToolTestSupport.newQuietTool(eq);
			GrammarRootAST ast = t.parseGrammarFromString(bad);
			totalToolErrors += eq.errors.size();
			assertTrue(bad, ast != null || t.getNumErrors() > 0);
		}
		assertTrue("Expected syntax errors across malformed corpus", totalToolErrors >= 40);
	}

	@Test
	public void testDirectRuleRecoveryCatchBlocksAndScriptedEarlyExit() throws Exception {
		// 1. Direct token-type prediction failures via ToolANTLRParser
		int[][] tokenCases = {
			{ ANTLRParser.TOKENS_SPEC, ANTLRParser.RULE_REF, ANTLRParser.DOT },
			{ ANTLRParser.TOKENS_SPEC, ANTLRParser.PLUS }
		};
		for (int[] tc : tokenCases) {
			assertTrue(syntaxErrorsFromTokens("tokensSpec", tc) > 0);
		}
		int[][] lexElemCases = {
			{ ANTLRParser.COMMA },
			{ ANTLRParser.LPAREN, ANTLRParser.COLON, ANTLRParser.RPAREN },
			{ ANTLRParser.RULE_REF, Token.EOF },
			{ ANTLRParser.TOKEN_REF, ANTLRParser.ASSIGN, ANTLRParser.STRING_LITERAL }
		};
		for (int[] lc : lexElemCases) {
			assertTrue(syntaxErrorsFromTokens("lexerElement", lc) > 0);
		}

		// 2. Direct rule calls on mismatched / partial inputs (both QuietAntlrParser & ToolANTLRParser)
		String[][] recoverMatrix = {
			{ "optionsSpec", "s : ID ;" }, { "optionsSpec", "options { language }" },
			{ "option", "grammar T;" }, { "optionValue", ";" },
			{ "delegateGrammars", "s : ID ;" }, { "delegateGrammars", "import ;" },
			{ "delegateGrammar", ";" }, { "delegateGrammar", "import A B;" },
			{ "tokensSpec", "s : ID ;" }, { "tokensSpec", "tokens { = }" },
			{ "channelsSpec", "s : ID ;" }, { "action", "s : ID ;" }, { "action", "@header" },
			{ "actionScopeName", ";" }, { "modeSpec", "s : ID ;" }, { "modeSpec", "mode ;" },
			{ "rules", "options { }" }, { "rules", ":" }, { "rule", ";" },
			{ "parserRule", "ID : 'a';" }, { "parserRule", "s :" },
			{ "lexerRule", "s : ID;" }, { "lexerRule", "A :" },
			{ "exceptionHandler", ";" }, { "exceptionHandler", "catch [E e]" },
			{ "finallyClause", ";" }, { "finallyClause", "finally" },
			{ "ruleReturns", ";" }, { "ruleReturns", "returns [" },
			{ "throwsSpec", ";" }, { "throwsSpec", "throws ;" }, { "throwsSpec", "throws" },
			{ "localsSpec", ";" }, { "localsSpec", "locals [" },
			{ "ruleAction", ";" }, { "ruleAction", "@init" },
			{ "lexerAtom", ";" }, { "atom", ";" }, { "range", ";" }, { "range", "'a'.." },
			{ "terminal", ";" }, { "block", ";" }, { "block", "(ID" }, { "ruleref", ";" }, { "id", ";" },
			{ "notSet", "~" }, { "elementOptions", ";" }, { "elementOptions", "<assoc" },
			{ "elementOption", ":" }, { "elementOption", "a ;" },
			{ "labeledElement", "a=" }, { "ebnf", "(ID" }, { "ebnf", ":" },
			{ "blockSuffix", ";" }, { "blockSuffix", ":" }, { "wildcard", ";" }, { "wildcard", ":" },
			{ "qid", ";" }, { "qid", ":" }, { "prequelConstruct", ";" },
			{ "lexerCommands", "->" }, { "lexerCommand", "type(" }, { "lexerCommand", "skip +" },
			{ "setElement", "'a' =" }, { "setElement", ":" }, { "v3tokenSpec", "A = ;" }, { "v3tokenSpec", ":" },
			{ "labeledAlt", "a # ;" }, { "labeledAlt", ":" }, { "altList", ":" },
			{ "ruleAltList", "s : ;" }, { "ruleAltList", ":" }, { "lexerAltList", ":" },
			{ "actionElement", ":" }, { "actionElement", "{a} :" }, { "actionElement", "{a}? :" },
			{ "exceptionGroup", "catch 123" }, { "rulePrequels", "options { 123 }" },
			{ "alternativeEntry", ";" }, { "alternativeEntry", "a ;" }, { "alternativeEntry", ":" },
			{ "elementEntry", ";" }, { "elementEntry", "a ;" }, { "elementEntry", "123" },
			{ "ruleEntry", ";" }, { "ruleEntry", "a : b ; ;" }, { "ruleEntry", ":" },
			{ "blockEntry", ";" }, { "blockEntry", "(a) ;" }, { "blockEntry", ":" }
		};
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		for (String[] rm : recoverMatrix) {
			ToolANTLRParser p = toolParserFor(rm[1], tool);
			boolean threw = false;
			int start = p.getTokenStream().index();
			try {
				invokeNoArg(p, rm[0]);
			}
			catch (InvocationTargetException e) {
				threw = true;
				assertTrue(e.getCause() instanceof RecognitionException || e.getCause() instanceof RuntimeException);
			}
			assertTrue(rm[0] + " on " + rm[1], threw || p.getNumberOfSyntaxErrors() > 0 || p.getTokenStream().index() != start);
		}
		// elementEntry(":") throws ResyncToEndOfRuleBlock; ruleref(":") with empty follow rethrows RecognitionException
		try {
			toolParserFor(":", tool).elementEntry();
			fail("expected ResyncToEndOfRuleBlock");
		}
		catch (ResyncToEndOfRuleBlock expected) {
			assertNotNull(expected);
		}
		QuietAntlrParser pRr = parserFor(":");
		pRr.pushEmptyFollow();
		try {
			pRr.ruleref();
			fail("expected RecognitionException");
		}
		catch (RecognitionException expected) {
			assertNotNull(expected);
		}

		// 3. Deterministic match(OR) failure + FlipTokenStream EarlyExitException catch blocks
		for (String[] orCase : new String[][] { { "altList", "a|b" }, { "ruleAltList", "a|b" }, { "lexerAltList", "'a'|'b'" } }) {
			QuietAntlrParser p = new QuietAntlrParser(new CommonTokenStream(new QuietAntlrLexer(new ANTLRStringStream(orCase[1])))) {
				@Override
				public Object match(IntStream in, int ttype, BitSet follow) throws RecognitionException {
					if (ttype == ANTLRParser.OR) {
						throw new MismatchedTokenException(ttype, in);
					}
					return super.match(in, ttype, follow);
				}
			};
			assertNotNull(invokeNoArg(invokeNoArg(p, orCase[0]), "getTree"));
			assertFalse(p.errors.isEmpty());
		}

		QuietAntlrParser pLexElemsEee = new QuietAntlrParser(
			new FlipTokenStream(new QuietAntlrLexer(new ANTLRStringStream("'a'")), 0, 1, ANTLRParser.STRING_LITERAL, ANTLRParser.SEMI));
		assertNotNull(pLexElemsEee.lexerElements().getTree());
		assertFalse(pLexElemsEee.errors.isEmpty());

		QuietAntlrParser pAltEee = new QuietAntlrParser(
			new FlipTokenStream(new QuietAntlrLexer(new ANTLRStringStream("A")), 0, 2, ANTLRParser.TOKEN_REF, ANTLRParser.SEMI));
		assertNotNull(pAltEee.alternative().getTree());
		assertFalse(pAltEee.errors.isEmpty());

		QuietAntlrParser pTokEee = new QuietAntlrParser(
			new FlipTokenStream(new QuietAntlrLexer(new ANTLRStringStream("tokens{A='a';}")), 1, 0, ANTLRParser.TOKEN_REF, ANTLRParser.RBRACE));
		assertNotNull(pTokEee.tokensSpec().getTree());
		assertFalse(pTokEee.errors.isEmpty());

		// FlipTokenStream catch blocks for labeledAlt (POUND mismatch) and qid (DOT mismatch)
		QuietAntlrParser pLblCatch = new QuietAntlrParser(new CommonTokenStream(new QuietAntlrLexer(new ANTLRStringStream("ID#lbl")))) {
			@Override
			public Object match(IntStream in, int ttype, BitSet follow) throws RecognitionException {
				if (ttype == ANTLRParser.POUND) {
					throw new MismatchedTokenException(ttype, in);
				}
				return super.match(in, ttype, follow);
			}
		};
		assertNotNull(pLblCatch.labeledAlt().getTree());
		assertFalse(pLblCatch.errors.isEmpty());

		QuietAntlrParser pQidCatch = new QuietAntlrParser(new CommonTokenStream(new QuietAntlrLexer(new ANTLRStringStream("a.b")))) {
			@Override
			public Object match(IntStream in, int ttype, BitSet follow) throws RecognitionException {
				if (ttype == ANTLRParser.DOT) {
					throw new MismatchedTokenException(ttype, in);
				}
				return super.match(in, ttype, follow);
			}
		};
		assertNotNull(pQidCatch.qid().getTree());
		assertFalse(pQidCatch.errors.isEmpty());

		// Base ANTLRParser metadata & default grammarError (quieted)
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			ANTLRParser bare = new ANTLRParser(new CommonTokenStream(new QuietAntlrLexer(new ANTLRStringStream("grammar T; a:;"))));
			bare.setTreeAdaptor(new GrammarASTAdaptor());
			assertEquals(0, bare.getDelegates().length);
			assertTrue(bare.getGrammarFileName().endsWith("ANTLRParser.g"));
			bare.grammarError(ErrorType.SYNTAX_ERROR, null);
			assertNotNull(bare.grammarSpec().getTree());
			assertNotNull(std.err());
		}
	}

	private static int syntaxErrorsFromTokens(String rule, int... tokenTypes) throws RecognitionException {
		final Token[] tokens = new Token[tokenTypes.length + 1];
		for (int i = 0; i < tokenTypes.length; i++) {
			int type = tokenTypes[i];
			tokens[i] = new CommonToken(type, type == Token.EOF ? "<EOF>" : ANTLRParser.tokenNames[type]);
		}
		tokens[tokenTypes.length] = new CommonToken(Token.EOF, "<EOF>");
		TokenSource source = new TokenSource() {
			private int index;
			@Override public Token nextToken() { return tokens[Math.min(index++, tokens.length - 1)]; }
			@Override public String getSourceName() { return "frag"; }
		};
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		ToolANTLRParser parser = new ToolANTLRParser(new CommonTokenStream(source), tool);
		parser.setTreeAdaptor(new GrammarASTAdaptor());
		try {
			if ("tokensSpec".equals(rule)) {
				parser.tokensSpec();
			}
			else {
				parser.lexerElement();
			}
		}
		catch (ResyncToEndOfRuleBlock resync) {
			return Math.max(1, parser.getNumberOfSyntaxErrors());
		}
		return parser.getNumberOfSyntaxErrors();
	}

	@Test
	public void testParserEntryPointsAndMalformedSnippets() throws Exception {
		Tool quiet = ToolTestSupport.newQuietTool(new ErrorQueue());
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor();
		String[][] entries = {
			{ "ID | INT", "alternativeEntry" }, { "ID+", "elementEntry" }, { "x=ID", "elementEntry" },
			{ "a : ID | INT ;", "ruleEntry" }, { "(ID | INT)+", "blockEntry" }, { "A='a';", "v3tokenSpec" },
			{ "FOO;", "v3tokenSpec" }, { "ID", "atom" }, { "'lit'", "atom" }, { ".", "wildcard" },
			{ "~ID", "notSet" }, { "('a'|'b')", "blockSet" }, { "ID<assoc=right>", "element" },
			{ "ID -> type(ID)", "element" }, { "{true}?", "element" }, { "{ $x = 1; }", "actionElement" },
			{ "x=ID", "labeledElement" }, { "xs+=ID", "labeledElement" }, { "throws E, F", "throwsSpec" },
			{ "import A, B=C;", "delegateGrammars" }, { ";", "delegateGrammars" },
			{ "A=B", "delegateGrammar" }, { "a;", "delegateGrammar" },
			{ "tokens { A, B, }", "tokensSpec" }, { "tokens { A='a'; B; }", "tokensSpec" }, { "tokens { a='x'; a; }", "tokensSpec" },
			{ "channels { X, Y }", "channelsSpec" }, { ";", "channelsSpec" },
			{ "@parser::header { }", "action" }, { "@members { }", "action" },
			{ "@custom::header { }", "action" }, { "@Custom::header { }", "action" }, { "@Custom { }", "action" },
			{ "lexer", "actionScopeName" }, { "parser", "actionScopeName" },
			{ "Java", "optionValue" }, { "'str'", "optionValue" }, { "{act}", "optionValue" }, { "3", "optionValue" },
			{ "ID+", "ebnfSuffix" }, { "ID*", "ebnf" }, { "(ID|INT)", "block" },
			{ "ID | INT", "altList" }, { "ID | INT", "ruleAltList" },
			{ "x ;", "labeledLexerElement" }, { ";", "lexerBlock" }, { ";", "lexerCommands" },
			{ "TYPE(ID)", "lexerCommand" }, { "type(ID)", "lexerCommand" }, { ";", "lexerCommandName" },
			{ "x=ID", "element" }, { "x=ID {}", "element" }, { "x=ID .", "element" }, { "x=ID (", "element" },
			{ "x=ID ~", "element" }, { "x=ID |", "element" }, { "x=ID #", "element" }, { "x=ID )", "element" },
			{ "x=ID ;", "element" }, { "x=ID 'a'", "element" }, { "x=ID A", "element" }, { "x=ID :", "element" },
			{ "x ;", "labeledElement" }, { ";", "notSet" }, { ";", "blockSet" }
		};
		for (String[] pair : entries) {
			ToolANTLRParser p = new ToolANTLRParser(new CommonTokenStream(new ToolANTLRLexer(new ANTLRStringStream(pair[0]), quiet)), quiet);
			p.setTreeAdaptor(adaptor);
			org.junit.Assert.assertSame(adaptor, p.getTreeAdaptor());
			if ("x=ID :".equals(pair[0]) && "element".equals(pair[1])) {
				try {
					ANTLRParser.class.getMethod(pair[1]).invoke(p);
					fail("Expected ResyncToEndOfRuleBlock for " + pair[0]);
				}
				catch (java.lang.reflect.InvocationTargetException expected) {
					assertTrue(expected.getCause() instanceof ResyncToEndOfRuleBlock);
				}
			}
			else {
				Object ret = ANTLRParser.class.getMethod(pair[1]).invoke(p);
				assertNotNull(ret);
				ret.getClass().getMethod("getTree").invoke(ret);
			}
		}
		// Default CommonTreeAdaptor triggers ClassCastException across rule finally blocks
		String[][] defaultAdaptorEntries = {
			{ "A='a';", "v3tokenSpec" }, { "ID | INT", "ruleBlock" }, { "'a' | 'b'", "lexerRuleBlock" },
			{ "ID", "id" }, { "ID | INT", "alternativeEntry" }, { "a : ID ;", "ruleEntry" }, { "(ID)", "blockEntry" },
			{ "options { language=Java; }", "prequelConstruct" }, { "options { language=Java; }", "optionsSpec" },
			{ "language=Java", "option" }, { "Java", "optionValue" }, { "import L;", "delegateGrammars" },
			{ "L", "delegateGrammar" }, { "tokens { A }", "tokensSpec" }, { "channels { C }", "channelsSpec" },
			{ "@header { }", "action" }, { "lexer", "actionScopeName" }, { "mode M; A : 'a' ;", "modeSpec" },
			{ "a : ID ;", "rules" }, { "a : ID ;", "rule" }, { "a : ID ;", "parserRule" },
			{ "catch [E e] { }", "exceptionGroup" }, { "catch [E e] { }", "exceptionHandler" },
			{ "finally { }", "finallyClause" }, { "returns [int x]", "rulePrequels" },
			{ "returns [int x]", "rulePrequel" }, { "returns [int x]", "ruleReturns" },
			{ "throws E", "throwsSpec" }, { "locals [int x]", "localsSpec" }, { "@init { }", "ruleAction" },
			{ "A : 'a' ;", "lexerRule" }, { "x='a'", "labeledLexerElement" }, { "('a')", "lexerBlock" },
			{ "-> skip", "lexerCommands" }, { "skip;", "lexerCommand" }, { "skip", "lexerCommandExpr" },
			{ "skip", "lexerCommandName" }, { "ID | INT", "altList" }, { "{;}", "actionElement" },
			{ "x=ID", "labeledElement" }, { "(ID)?", "ebnf" }, { "?", "blockSuffix" }, { "?", "ebnfSuffix" },
			{ ".", "wildcard" }, { "~ID", "notSet" }, { "('a'|'b')", "blockSet" }, { "'a'", "setElement" },
			{ "(ID)", "block" }, { "<ID>", "templateArgs" }, { "ID", "templateArg" }, { "'a'..'z'", "range" },
			{ "'a'", "terminal" }, { "<k=v>", "elementOptions" }, { "k=v", "elementOption" }, { "a.b", "qid" }
		};
		for (String[] pair : defaultAdaptorEntries) {
			ToolANTLRParser p = new ToolANTLRParser(new CommonTokenStream(new ToolANTLRLexer(new ANTLRStringStream(pair[0]), quiet)), quiet);
			try {
				ANTLRParser.class.getMethod(pair[1]).invoke(p);
				fail("Expected ClassCastException for default adaptor on " + pair[1]);
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof ClassCastException);
			}
		}
		ToolANTLRParser badP = new ToolANTLRParser(new CommonTokenStream(new ToolANTLRLexer(new ANTLRStringStream("`"), quiet)), quiet);
		assertNotNull(badP.getTokenNames());
		assertNotNull(badP.getGrammarFileName());
		assertNotNull(badP.getDelegates());
		try {
			badP.grammarSpec();
			fail("Expected ClassCastException on default adaptor grammarSpec");
		}
		catch (ClassCastException expected) {
			assertTrue(expected.getMessage().contains("GrammarAST"));
		}
		badP.grammarError(ErrorType.SYNTAX_ERROR, badP.input.LT(1), "x");

		String[] unsupportedSnippets = { "", "grammar T", "tree grammar T; s : ID ;" };
		String[] grammarSnippets = {
			"grammar ;", "parser grammar T; options { }", "lexer grammar T; tokens { }",
			"grammar T; tokens { A, }", "grammar T; @members { int x; ", "grammar T; s : ;", "grammar T; s : | ;",
			"grammar T; s : ( ;", "grammar T; s : 'a' | ;", "grammar T; s : ~ ;", "grammar T; s : { ;",
			"grammar T; s : # ;", "grammar T; fragment : 'x' ;", "lexer grammar T; mode ;",
			"lexer grammar T; A : 'a' -> ;", "lexer grammar T; A : 'a' -> channel() ;", "grammar T; s : e[ ;",
			"grammar T; s[int x] returns [int y] locals [int z] : ID ; ID : 'a';", "grammar T; s : ID -> type(ID) ; ID : 'a';",
			"grammar T; import Missing;", "grammar T; options { tokenVocab=Nope; } s : A ;", "grammar T; s : 'a'..'z' ;",
			"grammar T; s : ID ; ID : [a-z ;", "grammar T; s : /* unterminated",
			"grammar T; s : \"unterminated", "grammar T; s : '\\u' ;", "grammar T; s : '\\u{110000}' ;",
			"grammar T; : ID ; ID : 'a';"
		};
		try (ToolTestSupport.StdCapture std = ToolTestSupport.captureStd()) {
			for (String gtext : unsupportedSnippets) {
				try {
					new Grammar(gtext, ScriptedTreeTestSupport.SILENT);
					fail("Expected UnsupportedOperationException for: " + gtext);
				}
				catch (UnsupportedOperationException expected) {
					// Empty / incomplete / ANTLR v3 tree grammar header
				}
				expectDefaultAdaptorClassCast(gtext, quiet);
			}
			for (String gtext : grammarSnippets) {
				assertNotNull(new Grammar(gtext, ScriptedTreeTestSupport.SILENT));
				expectDefaultAdaptorClassCast(gtext, quiet);
			}
			assertTrue(std.out().contains("imbalanced {}"));
		}
	}

	private static void expectDefaultAdaptorClassCast(String gtext, Tool quiet) throws Exception {
		ToolANTLRParser p = new ToolANTLRParser(new CommonTokenStream(new ToolANTLRLexer(new ANTLRStringStream(gtext), quiet)), quiet);
		try {
			p.grammarSpec();
			fail("Expected ClassCastException for: " + gtext);
		}
		catch (ClassCastException expected) {
			assertTrue(expected.getMessage().contains("GrammarAST"));
		}
	}
}
