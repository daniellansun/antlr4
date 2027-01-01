/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.GrammarSemanticsMessage;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TestCompositeGrammars extends BaseTest {
	protected boolean debug = false;

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private static final String SLAVE_SA = "parser grammar S;\na : B {System.out.println(\"S.a\");} ;\n";
	private static final String MASTER_S = "grammar M;\nimport S;\ns : a ;\nB : 'b' ;WS : (' '|'\\n') -> skip ;\n";

	private void writeGrammars(String... nameAndContent) {
		mkdir(tmpdir);
		for (int i = 0; i < nameAndContent.length; i += 2) {
			writeFile(tmpdir, nameAndContent[i], nameAndContent[i + 1]);
		}
	}

	private void checkCompositeParser(String masterName, String master, String parser, String lexer,
									  String rule, String input, String expected, String... slaves)
	{
		writeGrammars(slaves);
		assertEquals(expected, execParser(masterName, master, parser, lexer, rule, input, debug));
	}

	@Test
	public void testImportLocationsSelfLoopAndDiagnostics() throws Exception {
		mkdir(tmpdir);
		String subdir = tmpdir + "/sub";
		mkdir(subdir);
		writeFile(subdir, "S.g4", SLAVE_SA);
		writeFile(tmpdir, "M.g4", MASTER_S);
		assertEquals(0, antlr("M.g4", false, "-lib", subdir).size());

		String outdir = tmpdir + "/out";
		mkdir(outdir);
		assertEquals(0, antlr("M.g4", false, "-o", outdir, "-lib", subdir).size());

		// Output dir must not be searched for imports
		writeFile(outdir, "S2.g4", SLAVE_SA.replace("grammar S;", "grammar S2;"));
		writeFile(tmpdir, "M2.g4", MASTER_S.replace("grammar M;", "grammar M2;").replace("import S;", "import S2;"));
		assertEquals(ErrorType.CANNOT_FIND_IMPORTED_GRAMMAR,
			antlr("M2.g4", false, "-o", outdir).errors.get(0).getErrorType());

		// Self-import loop (#1317)
		writeFile(tmpdir, "MSelf.g4", "grammar MSelf;\nimport MSelf;\ns : 'a' ;\n");
		assertEquals(0, antlr("MSelf.g4", false, "-lib", tmpdir).size());

		// Error in imported grammar reports imported filename and position
		writeFile(tmpdir, "SErr.g4", "parser grammar SErr;\na : 'a' | c;\n");
		writeFile(tmpdir, "MErr.g4", "grammar MErr;\nimport SErr;\n");
		ANTLRMessage msg = antlr("MErr.g4", false, "-lib", tmpdir).errors.get(0);
		assertEquals(ErrorType.UNDEFINED_RULE_REF, msg.getErrorType());
		assertEquals("c", msg.getArgs()[0]);
		assertEquals(2, msg.line);
		assertEquals(10, msg.charPosition);
		assertEquals("SErr.g4", new File(msg.fileName).getName());

		// Tokens file in output dir and import in subdir
		writeFile(tmpdir, "MParser.g4", "parser grammar MParser;\nimport S;\noptions {tokenVocab=MLexer;}\ns : a ;\n");
		writeFile(tmpdir, "MLexer.g4", "lexer grammar MLexer;\nB : 'b' ;WS : (' '|'\\n') -> skip ;\n");
		assertEquals(0, antlr("MLexer.g4", false, "-o", outdir).size());
		assertEquals(0, antlr("MParser.g4", false, "-o", outdir, "-lib", subdir).size());

		// Headers propagated to imported grammars
		writeFile(tmpdir, "S.g4", "parser grammar S;\na : B {System.out.print(\"S.a\");} ;\n");
		String masterHdr = "grammar MHdr;\nimport S;\n@header{package mypackage;}\ns : a ;\nB : 'b' ;WS : (' '|'\\n') -> skip ;\n";
		assertEquals(0, antlr("MHdr.g4", masterHdr, false).errors.size());

		// Imported tokenVocab ignored with warning
		ErrorQueue warnQ = new ErrorQueue();
		writeFile(tmpdir, "SWarn.g4", "parser grammar SWarn;\noptions {tokenVocab=whatever;}\ntokens { A }\nx : A {System.out.println(\"S.x\");} ;\n");
		String mWarn = "grammar MWarn;\nimport SWarn;\ns : x ;\nWS : (' '|'\\n') -> skip ;\n";
		writeFile(tmpdir, "MWarn.g4", mWarn);
		Grammar gWarn = new Grammar(tmpdir + "/MWarn.g4", mWarn, warnQ);
		checkGrammarSemanticsWarning(warnQ, new GrammarSemanticsMessage(ErrorType.OPTIONS_IN_DELEGATE, gWarn.fileName, null, "SWarn"));
		assertEquals(0, warnQ.errors.size());
		assertEquals(1, warnQ.warnings.size());

		// Syntax errors in imports preserved
		ErrorQueue synQ = new ErrorQueue();
		writeFile(tmpdir, "SSyn.g4", "parser grammar SSyn;\noptions {toke\n");
		String mSyn = "grammar MSyn;\nimport SSyn;\ns : x ;\nWS : (' '|'\\n') -> skip ;\n";
		writeFile(tmpdir, "MSyn.g4", mSyn);
		new Grammar(tmpdir + "/MSyn.g4", mSyn, synQ);
		assertEquals(ErrorType.SYNTAX_ERROR, synQ.errors.get(0).getErrorType());
	}

	@Test
	public void testParserDelegationAndOverrides() throws Exception {
		checkCompositeParser("M.g4", MASTER_S, "MParser", "MLexer", "s", "b", "S.a\n", "S.g4", SLAVE_SA);

		checkCompositeParser("M.g4", "grammar M;\nimport S;\ns : a ;\nWS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "s", "=a", "S.a\n",
			"S.g4", "parser grammar S;\na : '=' 'a' {System.out.println(\"S.a\");} ;\n");

		checkCompositeParser("M.g4",
			"grammar M;\nimport S;\ns : label=a[3] {System.out.println($label.y);} ;\nB : 'b' ;WS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "s", "b", "S.a1000\n",
			"S.g4", "parser grammar S;\na[int x] returns [int y] : B {System.out.print(\"S.a\"); $y=1000;} ;\n");

		checkCompositeParser("M.g4",
			"grammar M;\nimport S;\ns : a {System.out.println($a.text);} ;\nB : 'b' ;WS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "s", "b", "S.ab\n",
			"S.g4", "parser grammar S;\na : B {System.out.print(\"S.a\");} ;\n");

		checkCompositeParser("M.g4",
			"grammar M;\nimport S;\ns : 'b' {foo();} ;\nWS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "s", "b", "foo\n",
			"S.g4", "parser grammar S;\n@parser::members {\n  public void foo() {System.out.println(\"foo\");}\n}\na : B ;\n");

		checkCompositeParser("M.g4",
			"grammar M;\nimport S,T;\ns : a ;\nB : 'b' ;\nWS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "s", "b", "S.a\n",
			"S.g4", "parser grammar S;\na : b {System.out.println(\"S.a\");} ;\nb : B ;\n",
			"T.g4", "parser grammar T;\na : B {System.out.println(\"T.a\");} ;\n");

		checkCompositeParser("M.g4",
			"grammar M;\nimport S;\nb : 'b'|'c' ;\nWS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "a", "c", "S.a\n",
			"S.g4", "parser grammar S;\na : b {System.out.println(\"S.a\");} ;\nb : B ;\n");

		checkCompositeParser("Java.g4",
			"grammar Java;\nimport JavaDecl;\nprog : decl ;\ntype : 'int' | 'float' ;\nID : 'a'..'z'+ ;\nINT : '0'..'9'+ ;\nWS : (' '|'\\n') -> skip ;\n",
			"JavaParser", "JavaLexer", "prog", "float x = 3;", "JavaDecl: floatx=3;\n",
			"JavaDecl.g4", "parser grammar JavaDecl;\ntype : 'int' ;\ndecl : type ID ';'\n | type ID init ';' {System.out.println(\"JavaDecl: " +
				"\"+$text);}\n ;\ninit : '=' INT ;\n");

		checkCompositeParser("M.g4",
			"grammar M;\nimport S, T;\nb : 'b'|'c' {System.out.println(\"M.b\");}|B|A ;\nWS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "a", "c", "M.b\nS.a\n",
			"S.g4", "parser grammar S;\na : b {System.out.println(\"S.a\");} ;\nb : 'b' ;\n",
			"T.g4", "parser grammar T;\ntokens { A }\nb : 'b' {System.out.println(\"T.b\");} ;\n");

		checkCompositeParser("M.g4", MASTER_S, "MParser", "MLexer", "s", "b", "",
			"S.g4", "parser grammar S;\na @after {int x;} : B ;\n");

		checkCompositeParser("M.g4", MASTER_S, "MParser", "MLexer", "s", "b", "",
			"S.g4", "parser grammar S;\noptions {}\na : B ;\n");
	}

	@Test
	public void testTokenTypeSharingAndMultiLevelImports() throws Exception {
		String slaveS = "parser grammar S;\ntokens { A, B, C }\nx : A {System.out.println(\"S.x\");} ;\n";
		String slaveT = "parser grammar T;\ntokens { C, B, A }\ny : A {System.out.println(\"T.y\");} ;\n";
		String master = "grammar M;\nimport S,T;\ns : x y ;\nB : 'b' ;\nA : 'a' ;\nC : 'c' ;\nWS : (' '|'\\n') -> skip ;\n";
		writeGrammars("S.g4", slaveS, "T.g4", slaveT, "M.g4", master);
		ErrorQueue eq = new ErrorQueue();
		Grammar g = new Grammar(tmpdir + "/M.g4", master, eq);
		assertEquals("{EOF=-1, B=1, A=2, C=3, WS=4}", g.tokenNameToTypeMap.toString());
		assertEquals("{'a'=2, 'b'=1, 'c'=3}", sort(g.stringLiteralToTypeMap).toString());
		assertEquals("[B, A, C, WS]", realElements(g.typeToTokenList).toString());
		assertEquals(0, eq.errors.size());
		assertEquals("S.x\nT.y\n", execParser("M.g4", master, "MParser", "MLexer", "s", "aa", debug));

		// Combined imports combined
		String combS = "grammar S;\ntokens { A, B, C }\nx : 'x' INT {System.out.println(\"S.x\");} ;\nINT : '0'..'9'+ ;\nWS : (' '|'\\n') -> skip ;\n";
		String combM = "grammar M;\nimport S;\ns : x INT ;\n";
		writeGrammars("S.g4", combS, "M.g4", combM);
		eq = new ErrorQueue();
		new Grammar(tmpdir + "/M.g4", combM, eq);
		assertEquals(0, eq.errors.size());
		assertEquals("S.x\n", execParser("M.g4", combM, "MParser", "MLexer", "s", "x 34 9", debug));

		// 3-level import override
		String m3 = "grammar M3;\nimport S3;\na : M ;\n";
		writeGrammars("T3.g4", "parser grammar T3;\na : T ;\n", "S3.g4", "parser grammar S3;\nimport T3;\na : S ;\n", "M3.g4", m3);
		eq = new ErrorQueue();
		Grammar g3 = new Grammar(tmpdir + "/M3.g4", m3, eq);
		assertEquals("{EOF=-1, M=1}", g3.tokenNameToTypeMap.toString());
		assertEquals("{}", g3.stringLiteralToTypeMap.toString());
		assertEquals("[M]", realElements(g3.typeToTokenList).toString());
		assertEquals(0, eq.errors.size());
		assertTrue(rawGenerateAndBuildRecognizer("M3.g4", m3, "M3Parser", null));

		// Big tree of imports
		String mBig = "grammar MBig;\nimport SB,AB;\ntokens{M}\na : M ;\n";
		writeGrammars(
			"TB.g4", "parser grammar TB;\ntokens{T}\nx : T ;\n",
			"SB.g4", "parser grammar SB;\nimport TB;\ntokens{S}\ny : S ;\n",
			"CB.g4", "parser grammar CB;\ntokens{C}\ni : C ;\n",
			"BB.g4", "parser grammar BB;\ntokens{B}\nj : B ;\n",
			"AB.g4", "parser grammar AB;\nimport BB,CB;\ntokens{A}\nk : A ;\n",
			"MBig.g4", mBig);
		eq = new ErrorQueue();
		Grammar gBig = new Grammar(tmpdir + "/MBig.g4", mBig, eq);
		assertEquals("[]", eq.errors.toString());
		assertEquals("[]", eq.warnings.toString());
		assertEquals("{EOF=-1, M=1, S=2, T=3, A=4, B=5, C=6}", gBig.tokenNameToTypeMap.toString());
		assertEquals("{}", gBig.stringLiteralToTypeMap.toString());
		assertEquals("[M, S, T, A, B, C]", realElements(gBig.typeToTokenList).toString());
		assertTrue(rawGenerateAndBuildRecognizer("MBig.g4", mBig, "MBigParser", null));

		// Rules visible through multilevel import
		String mVis = "grammar MVis;\nimport SVis;\na : M x ;\n";
		writeGrammars("TVis.g4", "parser grammar TVis;\nx : T ;\n", "SVis.g4", "parser grammar SVis;\nimport TVis;\na : S ;\n", "MVis.g4", mVis);
		eq = new ErrorQueue();
		Grammar gVis = new Grammar(tmpdir + "/MVis.g4", mVis, eq);
		assertEquals("{EOF=-1, M=1, T=2}", gVis.tokenNameToTypeMap.toString());
		assertEquals("[M, T]", realElements(gVis.typeToTokenList).toString());
		assertEquals(0, eq.errors.size());

		// Nested composite (ANTLR-438)
		String g3Str = "grammar G3;\nimport G2;\nb: T4;\n";
		writeGrammars(
			"L.g4", "lexer grammar L;\nT1: '1';\nT2: '2';\nT3: '3';\nT4: '4';\n",
			"G1.g4", "parser grammar G1;\ns: a | b;\na: T1;\nb: T2;\n",
			"G2.g4", "parser grammar G2;\nimport G1;\na: T3;\n",
			"G3.g4", g3Str);
		eq = new ErrorQueue();
		Grammar gNest = new Grammar(tmpdir + "/G3.g4", g3Str, eq);
		assertEquals("{EOF=-1, T4=1, T3=2}", gNest.tokenNameToTypeMap.toString());
		assertEquals("[T4, T3]", realElements(gNest.typeToTokenList).toString());
		assertEquals(0, eq.errors.size());
		assertTrue(rawGenerateAndBuildRecognizer("G3.g4", g3Str, "G3Parser", null));
	}

	@Test
	public void testLexerInheritanceFragmentsLargeAndLRImports() throws Exception {
		writeGrammars("S.g4", "lexer grammar S;\nA : 'a' {System.out.println(\"S.A\");} ;\nC : 'c' ;\n");
		assertEquals("S.A\n[@0,0:0='a',<3>,1:0]\n[@1,1:1='b',<1>,1:1]\n[@2,2:2='c',<4>,1:2]\n[@3,3:2='<EOF>',<-1>,1:3]\n",
			execLexer("M.g4", "lexer grammar M;\nimport S;\nB : 'b' ;\nWS : (' '|'\\n') -> skip ;\n", "M", "abc", debug));

		writeGrammars("S.g4", "lexer grammar S;\nA : 'a' {System.out.println(\"S.A\");} ;\nB : 'b' {System.out.println(\"S.B\");} ;\n");
		assertEquals("M.A\n[@0,0:1='ab',<1>,1:0]\n[@1,2:1='<EOF>',<-1>,1:2]\n",
			execLexer("M.g4", "lexer grammar M;\nimport S;\nA : 'a' B {System.out.println(\"M.A\");} ;\nWS : (' '|'\\n') -> skip ;\n", "M", "ab", debug));

		checkCompositeParser("M.g4",
			"grammar M;\nimport S;\na : A {System.out.println(\"M.a: \"+$A);} ;\nA : 'abc' {System.out.println(\"M.A\");} ;\nWS : (' '|'\\n') -> skip ;\n",
			"MParser", "MLexer", "a", "abc", "M.A\nM.a: [@0,0:2='abc',<1>,1:0]\n",
			"S.g4", "lexer grammar S;\nID : 'a'..'z'+ ;\n");

		// Issue #248: fragment-only lexer import
		writeGrammars("Unicode.g4",
			"lexer grammar Unicode;\nfragment UNICODE_CLASS_Zs : '\\u0020' | '\\u00A0' | '\\u1680' | '\\u180E' | '\\u2000'..'\\u200A' | " +
				"'\\u202F' | '\\u205F' | '\\u3000';\n");
		assertEquals("", execParser("Test.g4",
			"grammar Test;\nimport Unicode;\nprogram : 'test' 'test' ;\nWS : (UNICODE_CLASS_Zs)+ -> skip;\n",
			"TestParser", "TestLexer", "program", "test test", debug));
		assertNull(stderrDuringParse);

		// Issue #670: large and left-recursive imports
		writeGrammars("Java.g4", load("Java.g4", "UTF-8"));
		assertEquals("", execParser("NewJava.g4", "grammar NewJava;\nimport Java;\n",
			"NewJavaParser", "NewJavaLexer", "compilationUnit", "package Foo;", debug));
		assertNull(stderrDuringParse);

		writeGrammars("JavaLRImp.g4", "grammar JavaLRImp;\ne : '(' e ')' | e '=' e | ID ;\nID : [a-z]+ ;\n");
		assertEquals("", execParser("TLR.g4", "grammar TLR;\nimport JavaLRImp;\ns : e ;\n",
			"TLRParser", "TLRLexer", "s", "a=b", debug));
		assertNull(stderrDuringParse);
	}
}
