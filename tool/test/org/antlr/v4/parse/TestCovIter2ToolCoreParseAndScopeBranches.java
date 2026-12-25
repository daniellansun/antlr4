/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Deep branch and edge-case coverage tests for {@link ScopeParser},
 * {@link DirectGrammarAstWalker}, {@link DirectGrammarBodyWalker},
 * {@link TokenVocabParser}, and {@link CharSupport}.
 */
public class TestCovIter2ToolCoreParseAndScopeBranches {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private static final class CapturingListener implements ANTLRToolListener {
		final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	@Test
	public void testScopeParserCommentsUnmatchedAngleQuotesAndDeclEdges() throws Exception {
		CapturingListener listener = new CapturingListener();
		Grammar g = new Grammar("grammar ScopeB; r : 'a' ;", listener);

		// 1. stripLineComments paths:
		//    - no '//' at all -> sb == null -> returns s unchanged (L329!)
		//    - single '/' not followed by '/', and trailing '/' at end of string (L313)
		//    - '//' inside single & double quotes (ignored by scanQuoted)
		//    - '//' followed by EOF without '\n' (L319)
		//    - multiple '//' lines with '\n'
		List<org.antlr.v4.runtime.misc.Tuple2<String, Integer>> args =
			new ArrayList<org.antlr.v4.runtime.misc.Tuple2<String, Integer>>();
		assertEquals(-1, ScopeParser._splitArgumentList(null, 0, -1, ',', args));

		ScopeParser._splitArgumentList("int a = 1 / 2, String s = \"//notComment\", char c = '/', int b = x/", 0, -1, ',', args);
		assertEquals(4, args.size());

		// '<' WITH matching '>' (generics) followed by '<' WITHOUT matching '>' ahead (L376, L378)
		args.clear();
		ScopeParser._splitArgumentList("Map<String, Integer> m = null, boolean flag = a < b", 0, -1, ',', args);
		assertEquals(2, args.size());
		assertEquals("Map<String, Integer> m = null", args.get(0).getItem1());
		assertEquals("boolean flag = a < b", args.get(1).getItem1());

		// Unclosed quote & trailing backslash inside scanQuoted (L286, L287, L293)
		args.clear();
		ScopeParser._splitArgumentList("String s = \"unclosed\\", 0, -1, ',', args);
		assertEquals(1, args.size());

		// Line comment terminated by EOF without newline (L123, L319) + empty segments (", ,")
		String eofCommentRaw = "[int a = 1, , // eof comment]";
		ANTLRStringStream cs = new ANTLRStringStream(eofCommentRaw);
		CommonToken tok = new CommonToken(cs, ANTLRParser.ARG_ACTION, 0, 0, eofCommentRaw.length() - 1);
		tok.setLine(1);
		tok.setCharPositionInLine(0);
		String inner = eofCommentRaw.substring(1, eofCommentRaw.length() - 1);
		tok.setText(inner);
		ActionAST act = new ActionAST(tok);
		AttributeDict dict = ScopeParser.parseTypedArgList(act, inner, g);
		assertNotNull(dict.get("a"));
		assertEquals(1, dict.size());

		// parseTypedArgList with invalid decl (no identifier) and non-null ActionAST (L59, L171)
		String badRaw = "[   , !!!]";
		ANTLRStringStream badCs = new ANTLRStringStream(badRaw);
		CommonToken badTok = new CommonToken(badCs, ANTLRParser.ARG_ACTION, 0, 0, badRaw.length() - 1);
		badTok.setText(badRaw.substring(1, badRaw.length() - 1));
		ActionAST badAct = new ActionAST(badTok);
		AttributeDict badDict = ScopeParser.parseTypedArgList(badAct, badRaw.substring(1, badRaw.length() - 1), g);
		assertEquals(0, badDict.size());
		assertFalse(listener.errors.isEmpty());

		// _parsePostfixDecl: leading underscore, trailing spaces before ':', non-null ActionAST on invalid decl (L216, L223, L232)
		Attribute p1 = new Attribute();
		ScopeParser._parsePostfixDecl(p1, "  _my_var  :  List<Int>", badAct, g);
		assertEquals("_my_var", p1.name);
		assertEquals("List<Int>", p1.type);

		Attribute p2 = new Attribute();
		assertEquals(Integer.valueOf(-1), ScopeParser._parsePostfixDecl(p2, "  :  Int", badAct, g).getItem1());
	}

	@Test
	public void testDirectGrammarWalkersRemainingValidAndGuardBranches() throws Exception {
		Tool tool = new Tool();
		tool.addListener(new CapturingListener());

		// Cover rich valid grammar features walked through DirectGrammarAstWalker & DirectGrammarBodyWalker
		String fullGrammar =
			"grammar DirectFull;\n" +
			"options { superClass = Base; }\n" +
			"import Imp1, a = Imp2;\n" +
			"tokens { T1, T2 }\n" +
			"channels { CH1 }\n" +
			"@header { // h\n }\n" +
			"@parser::members { int m; }\n" +
			"r[int x] returns [int y] throws MyEx locals [int z]\n" +
			"options { sll = true; }\n" +
			"@init { y = 0; }\n" +
			"@after { y = 1; }\n" +
			"    : <assoc=right> a=sub[1] b+=ID . .<k=v> ~('a' | 'b') ~(ID)\n" +
			"      { int k; } { true }?<fail='m'> (options { k = 1; } : 'm' | 'n')*?\n" +
			"    | <assoc=left> 'e' #labeledAlt\n" +
			"    ;\n" +
			"catch [Exception e] { }\n" +
			"finally { }\n" +
			"sub[int p] : ID ;\n" +
			"pRule : 'z' ;\n" +
			"fragment F : [a-z] | '0'..'9' | ~'x' | . | { } | { true }? ;\n" +
			"ID : x='a' y+=('b' | 'c') ('d')+? -> skip, channel(CH1) ;\n";

		String modeLexerGrammar =
			"lexer grammar DirectModeLex;\n" +
			"channels { CH1 }\n" +
			"A : 'a' -> pushMode(M1), channel(CH1) ;\n" +
			"mode M1;\n" +
			"M_TOK : 'm' -> popMode ;\n";

		CapturingListener parseListener = new CapturingListener();
		tool.addListener(parseListener);
		GrammarRootAST root = tool.parseGrammarFromString(fullGrammar);
		assertNotNull(root);
		GrammarRootAST modeRoot = tool.parseGrammarFromString(modeLexerGrammar);
		assertNotNull(modeRoot);
		assertTrue("Unexpected parse errors: " + parseListener.errors, parseListener.errors.isEmpty());
		final List<String> visits = new ArrayList<String>();
		DirectGrammarAstHandler recorder = new DirectGrammarAstHandler() {
			@Override public void discoverGrammar(GrammarRootAST r, GrammarAST id) { visits.add("g:" + id.getText()); }
			@Override public void modeDef(GrammarAST m, GrammarAST id) { visits.add("mode:" + id.getText()); }
			@Override public void ruleCatch(GrammarAST arg, ActionAST action) { visits.add("catch"); }
			@Override public void finallyAction(ActionAST action) { visits.add("finally"); }
		};
		DirectGrammarAstWalker.visitGrammar(root, recorder);
		DirectGrammarAstWalker.visitGrammar(modeRoot, recorder);
		assertTrue(visits.contains("g:DirectFull"));
		assertTrue(visits.contains("g:DirectModeLex"));
		assertTrue(visits.contains("catch"));
		assertTrue(visits.contains("finally"));
		assertTrue(visits.contains("mode:M1"));
	}

	@Test
	public void testTokenVocabParserDirectoryIoErrorAndCharSupportEscapes() throws Exception {
		// Passing a directory named "DirVocab.tokens" triggers IOException inside TokenVocabParser.load() (L126-141)
		File dir = tmp.getRoot();
		File dirAsTokens = new File(dir, "DirVocab.tokens");
		assertTrue(dirAsTokens.mkdir());

		CapturingListener listener = new CapturingListener();
		Tool tool = new Tool(new String[] { "-lib", dir.getAbsolutePath() });
		tool.addListener(listener);
		Grammar g = new Grammar(tool, tool.parseGrammarFromString(
			"parser grammar UsesDirVocab;\n" +
			"options { tokenVocab = DirVocab; }\n" +
			"s : 'a' ;\n"));
		g.fileName = new File(dir, "UsesDirVocab.g4").getAbsolutePath();
		g.ast.setOption("tokenVocab", new GrammarAST(new CommonToken(ANTLRParser.ID, "DirVocab")));
		assertTrue(new TokenVocabParser(g).load().isEmpty());
		assertFalse("Expected CANNOT_OPEN_FILE error when .tokens is a directory", listener.errors.isEmpty());

		// CharSupport branches: getANTLRCharLiteralForChar('\\'), short/long escapes, boundary hex digits '0','9','a','f','A','F'
		assertEquals("'\\\\'", CharSupport.getANTLRCharLiteralForChar('\\'));
		assertEquals("\u0000", CharSupport.getStringFromGrammarStringLiteral("'\\u0000'"));
		assertEquals("\u0099", CharSupport.getStringFromGrammarStringLiteral("'\\u0099'"));
		assertEquals("\u00aa", CharSupport.getStringFromGrammarStringLiteral("'\\u00aa'"));
		assertEquals("\u00ff", CharSupport.getStringFromGrammarStringLiteral("'\\u00ff'"));
		assertEquals("\u00AA", CharSupport.getStringFromGrammarStringLiteral("'\\u00AA'"));
		assertEquals("\u00FF", CharSupport.getStringFromGrammarStringLiteral("'\\u00FF'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u000/'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u000:'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u000@'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u000`'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u{0/}'"));
		assertNull(CharSupport.getStringFromGrammarStringLiteral("'\\u'"));
	}
}
