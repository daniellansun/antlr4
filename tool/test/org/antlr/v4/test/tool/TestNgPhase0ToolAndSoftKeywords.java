/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.tree.flat.FlatCst;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Phase P0 Tool and end-to-end verification covering {@code NG0}
 * (zero-reflection CLI/action/visitor dispatch and GraalVM Native Image
 * metadata hygiene) and {@code NG2} (first-class zero-allocation contextual
 * soft keywords {@code ID<text='...'>}, globally committed, {@code k=1}
 * competing, {@code k=2} hoisted, Unicode, {@code -flat-cst}, ST4 vs. DirectJava
 * 0-byte parity, and compile-time rejection of unhoistable / invalid usages).
 */
public class TestNgPhase0ToolAndSoftKeywords extends BaseTest {

	@Test
	public void ng0NativeImageMetadataAndZeroReflectionOptionDispatch() throws Exception {
		// Verify Native Image metadata resources exist on classpath and satisfy NG0 invariants
		String props = readResource("META-INF/native-image/me.sunlan/antlr4/native-image.properties");
		String resCfg = readResource("META-INF/native-image/me.sunlan/antlr4/resource-config.json");
		String refCfg = readResource("META-INF/native-image/me.sunlan/antlr4/reflect-config.json");

		assertTrue("DOTGenerator must stay run-time initialized",
			props.contains("--initialize-at-run-time=org.antlr.v4.tool.DOTGenerator"));
		assertTrue("unicodedata.bin must be registered", resCfg.contains("unicodedata") && resCfg.contains("bin"));
		assertFalse("StVizBridge must be excluded from headless reflect-config",
			refCfg.contains("StVizBridge"));
		assertTrue("JavaTarget must be registered in reflect-config",
			refCfg.contains("org.antlr.v4.codegen.target.JavaTarget"));

		// Verify ToolOptionDispatcher handles all built-in flags without reflection
		Tool t = new Tool(new String[] {
			"-visitor", "-no-listener", "-Werror", "-flat-cst", "-perf-lint",
			"-static-lexer-dfa", "-static-parser-dfa", "-split-parser",
			"-package", "com.example.gen", "-o", tmpdir
		});
		assertTrue(t.gen_visitor);
		assertFalse(t.gen_listener);
		assertTrue(t.warnings_are_errors);
		assertTrue(t.gen_flat_cst);
		assertTrue(t.perf_lint);
		assertTrue(t.gen_static_lexer_dfa);
		assertTrue(t.gen_static_parser_dfa);
		assertTrue(t.gen_split_parser);
		assertEquals("com.example.gen", t.genPackage);
	}

	@Test
	public void ng2GloballyCommittedAndCompetingK1SoftKeywordsAndSt4Parity() throws Exception {
		// 1. Globally committed: zero predicates in ATN!
		String committedGrammar =
			"grammar SoftCommit;\n" +
			"decl : ID<text='var'> name=ID '=' INT ';' EOF {System.out.println(\"VAR:\" + $name.text);} ;\n" +
			"ID : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar gCommit = new Grammar(committedGrammar);
		gCommit.tool.process(gCommit, false);
		assertTrue("Globally committed soft keyword must inject 0 ATN predicates", gCommit.sempreds.isEmpty());
		assertEquals("VAR:count\n",
			execParser("SoftCommit.g4", committedGrammar, "SoftCommitParser", "SoftCommitLexer", "decl", "var count = 42;", false));

		// Wrong text at committed position reports error expecting 'var' and recovers cleanly on missing 'var'
		execParser("SoftCommit.g4", committedGrammar, "SoftCommitParser", "SoftCommitLexer", "decl", "count = 42;", false);
		assertTrue("Expected soft-keyword mismatch diagnostic, got: " + stderrDuringParse,
			stderrDuringParse != null && stderrDuringParse.contains("expecting 'var'"));

		// 2. Competing k == 1 soft keywords + optional + star + multi-keyword + non-ASCII
		String k1Grammar =
			"grammar SoftK1;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : ID<text='var'> n=ID ';' {System.out.println(\"var:\" + $n.text);}\n" +
			"     | ID<text='get'> n=ID ';' {System.out.println(\"get:\" + $n.text);}\n" +
			"     | ID<text='\\u03bb'> n=ID ';' {System.out.println(\"lam:\" + $n.text);}\n" +
			"     | n=ID ';' {System.out.println(\"id:\" + $n.text);}\n" +
			"     ;\n" +
			"ID : [a-zA-Z_\\u03b1-\\u03c9][a-zA-Z0-9_]* ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String input = "var x; var; get y; get; \u03bb z; \u03bb; foo;";
		assertEquals("var:x\nid:var\nget:y\nid:get\nlam:z\nid:\u03bb\nid:foo\n",
			execParser("SoftK1.g4", k1Grammar, "SoftK1Parser", "SoftK1Lexer", "prog", input, false));

		// Verify PredicateCseSupport metadata emitted AND 0-byte DirectJava vs ST4 parity!
		ErrorQueue eq = antlr("SoftK1.g4", k1Grammar, false);
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		String directCode = new String(
			Files.readAllBytes(new File(tmpdir, "SoftK1Parser.java").toPath()), StandardCharsets.UTF_8);
		assertTrue("Must emit _matchKw", directCode.contains("_matchKw("));
		assertTrue("Must emit _kw(1, \"var\")", directCode.contains("_kw(1, \"var\")"));
		assertTrue("Must emit getSempredText for _kw CSE",
			directCode.contains("public String getSempredText(int ruleIndex, int predIndex)"));

		Tool st4Tool = new Tool(new String[] { "-o", tmpdir });
		Grammar gSt4 = st4Tool.loadGrammar(new File(tmpdir, "SoftK1.g4").getAbsolutePath());
		String st4Code = new CodeGenerator(gSt4).generateParser().render();
		assertEquals("DirectJava and ST4 Java.stg output must be byte-for-byte identical for soft keywords",
			st4Code, directCode);
	}

	@Test
	public void ng2HoistedK2SoftKeywordAndFlatCstSupport() throws Exception {
		// Competing k == 2 arm-post-dominated soft keyword: hoists _kw(2, "record") to arm 1 entry!
		String k2Grammar =
			"grammar SoftK2;\n" +
			"prog : decl+ EOF ;\n" +
			"decl : 'public' ID<text='record'> n=ID ';' {System.out.println(\"REC:\" + $n.text);}\n" +
			"     | 'public' t=ID n=ID ';' {System.out.println(\"FLD:\" + $t.text + \":\" + $n.text);}\n" +
			"     ;\n" +
			"ID : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("REC:Point\nFLD:String:name\nREC:record\n",
			execParser("SoftK2.g4", k2Grammar, "SoftK2Parser", "SoftK2Lexer", "prog",
				"public record Point; public String name; public record record;", false));

		// -flat-cst soft keyword end-to-end execution
		String flatGrammar =
			"grammar SoftFlat;\n" +
			"prog : stmt+ EOF ;\n" +
			"stmt : ID<text='var'> ID ';' | ID ';' ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("SoftFlat.g4", flatGrammar, false, "-flat-cst");
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		assertTrue(compile("SoftFlatLexer.java", "SoftFlatParser.java"));

		try (URLClassLoader loader = new URLClassLoader(
			new URL[] { new File(tmpdir).toURI().toURL() }, getClass().getClassLoader())) {
			Class<?> lexCls = loader.loadClass("SoftFlatLexer");
			Class<?> parCls = loader.loadClass("SoftFlatParser");
			Constructor<?> lexCtor = lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<?> parCtor = parCls.getConstructor(TokenStream.class);

			Lexer lexer = (Lexer) lexCtor.newInstance(CharStreams.fromString("var x; var; foo;"));
			CommonTokenStream tokens = new CommonTokenStream(lexer);
			Parser parser = (Parser) parCtor.newInstance(tokens);
			Method progFlat = parCls.getMethod("progFlat");
			FlatCst cst = (FlatCst) progFlat.invoke(parser);
			assertNotNull(cst);
			assertEquals(0, parser.getNumberOfSyntaxErrors());
			assertTrue("FlatCst must contain parsed nodes", cst.getNodeCount() > 5);
		}
	}

	@Test
	public void ng2RejectsUnhoistableK2AndInvalidSoftKeywordConstructs() throws Exception {
		// 1. Variable-length prefix before competing k >= 2 soft keyword -> compile-time error
		String varPrefix =
			"grammar BadVarPrefix;\n" +
			"stmt : 'a'* ID<text='record'> ID | 'a'* ID ID ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eq1 = antlr("BadVarPrefix.g4", varPrefix, false);
		assertFalse("Variable-length competing k>=2 soft keyword must fail at compile time", eq1.errors.isEmpty());

		// 2. Non-post-dominated branch before competing k >= 2 soft keyword -> compile-time error
		String nonPostDom =
			"grammar BadNonPostDom;\n" +
			"stmt : 'p' (ID<text='record'> | INT) ID | 'p' ID ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n";
		ErrorQueue eq2 = antlr("BadNonPostDom.g4", nonPostDom, false);
		assertFalse("Non-post-dominated competing k>=2 soft keyword must fail at compile time", eq2.errors.isEmpty());

		// 3. Soft keyword inside NOT (~ID<text='var'>) -> compile-time error
		String inNot =
			"grammar BadInNot;\n" +
			"r : ~ID<text='var'> ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eq3 = antlr("BadInNot.g4", inNot, false);
		assertFalse("Soft keyword inside NOT must fail at compile time", eq3.errors.isEmpty());

		// 4. Empty soft keyword literal -> compile-time error
		String emptyLit =
			"grammar BadEmpty;\n" +
			"r : ID<text=''> ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eq4 = antlr("BadEmpty.g4", emptyLit, false);
		assertFalse("Empty text='' soft keyword must fail at compile time", eq4.errors.isEmpty());

		// 5. Block-set non-erasure: (ID<text='var'> | INT) must NOT collapse into SetTransition
		String setGuard =
			"grammar SoftSetGuard;\n" +
			"r : (ID<text='var'> | INT) EOF ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq5 = antlr("SoftSetGuard.g4", setGuard, false);
		assertTrue("Unexpected errors: " + eq5.errors, eq5.errors.isEmpty());
		String setGuardCode = new String(
			Files.readAllBytes(new File(tmpdir, "SoftSetGuardParser.java").toPath()), StandardCharsets.UTF_8);
		assertTrue("BlockSetTransformer must not erase ID<text='var'> into SetTransition",
			setGuardCode.contains("_matchKw("));

		// 6. ASCII control character in soft-keyword text option -> compile-time error
		String ctrlLit =
			"grammar BadCtrl;\n" +
			"r : ID<text='a\\u0007b'> ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eq6 = antlr("BadCtrl.g4", ctrlLit, false);
		assertFalse("Control char inside text='...' soft keyword must fail at compile time", eq6.errors.isEmpty());

		// 7. Left-recursive rule with soft keyword compiles and parses cleanly
		String lrSoft =
			"grammar SoftLeftRec;\n" +
			"prog : expr EOF ;\n" +
			"expr : expr ID<text='as'> t=ID {System.out.println(\"CAST:\" + $t.text);}\n" +
			"     | expr '+' expr\n" +
			"     | ID\n" +
			"     ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("CAST:int\n",
			execParser("SoftLeftRec.g4", lrSoft, "SoftLeftRecParser", "SoftLeftRecLexer", "prog", "x as int + y", false));

		// 8. Shared helper rule with soft keyword does not leak across unrelated callers
		String sharedHelper =
			"grammar SoftSharedHelper;\n" +
			"prog : (s1 | s2)+ EOF ;\n" +
			"s1 : 'a' h 'x' {System.out.println(\"S1\");} ;\n" +
			"s2 : 'b' h 'y' {System.out.println(\"S2\");} ;\n" +
			"h : ID<text='var'> | INT ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("S1\nS2\n",
			execParser("SoftSharedHelper.g4", sharedHelper, "SoftSharedHelperParser", "SoftSharedHelperLexer",
				"prog", "a var x b 1 y", false));
	}

	@Test
	public void ng2LeftRecursivePrimaryAltZeroSoftKeywords() throws Exception {
		// 1. Intra-rule k=1 soft keyword in primary alt 0 of a left-recursive rule
		String lrK1 =
			"grammar SoftLrK1;\n" +
			"prog : expr EOF ;\n" +
			"expr : expr '*' expr {System.out.println(\"MUL\");}\n" +
			"     | ID<text='self'> {System.out.println(\"SELF\");}\n" +
			"     | ID {System.out.println(\"ID:\" + $ID.text);}\n" +
			"     | INT {System.out.println(\"INT:\" + $INT.text);}\n" +
			"     ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("SELF\n",
			execParser("SoftLrK1.g4", lrK1, "SoftLrK1Parser", "SoftLrK1Lexer", "prog", "self", false));
		assertNull(stderrDuringParse);
		assertEquals("ID:foo\n",
			execParser("SoftLrK1.g4", lrK1, "SoftLrK1Parser", "SoftLrK1Lexer", "prog", "foo", false));
		assertNull(stderrDuringParse);
		assertEquals("ID:foo\nSELF\nMUL\n",
			execParser("SoftLrK1.g4", lrK1, "SoftLrK1Parser", "SoftLrK1Lexer", "prog", "foo * self", false));
		assertNull(stderrDuringParse);
		assertEquals("SELF\nID:foo\nMUL\n",
			execParser("SoftLrK1.g4", lrK1, "SoftLrK1Parser", "SoftLrK1Lexer", "prog", "self * foo", false));
		assertNull(stderrDuringParse);

		// 2. Cross-rule k=1 soft keyword in a single-primary-alt left-recursive rule
		String lrCross =
			"grammar SoftLrCross;\n" +
			"s : expr EOF {System.out.println(\"EXPR\");}\n" +
			"  | ID EOF {System.out.println(\"PLAIN:\" + $ID.text);}\n" +
			"  ;\n" +
			"expr : expr '*' expr | ID<text='self'> ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("PLAIN:foo\n",
			execParser("SoftLrCross.g4", lrCross, "SoftLrCrossParser", "SoftLrCrossLexer", "s", "foo", false));
		assertNull(stderrDuringParse);
		assertEquals("EXPR\n",
			execParser("SoftLrCross.g4", lrCross, "SoftLrCrossParser", "SoftLrCrossLexer", "s", "self * self", false));
		assertNull(stderrDuringParse);

		// 3. Hoistable k=2 soft keyword in primary alt 0 of a left-recursive rule
		String lrK2 =
			"grammar SoftLrK2;\n" +
			"prog : expr EOF ;\n" +
			"expr : expr '*' expr {System.out.println(\"MUL\");}\n" +
			"     | '(' ID<text='self'> ')' {System.out.println(\"PSELF\");}\n" +
			"     | '(' ID ')' {System.out.println(\"PID:\" + $ID.text);}\n" +
			"     | INT {System.out.println(\"INT:\" + $INT.text);}\n" +
			"     ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		assertEquals("PSELF\n",
			execParser("SoftLrK2.g4", lrK2, "SoftLrK2Parser", "SoftLrK2Lexer", "prog", "(self)", false));
		assertNull(stderrDuringParse);
		assertEquals("PID:foo\n",
			execParser("SoftLrK2.g4", lrK2, "SoftLrK2Parser", "SoftLrK2Lexer", "prog", "(foo)", false));
		assertNull(stderrDuringParse);
		assertEquals("PID:foo\nPSELF\nMUL\n",
			execParser("SoftLrK2.g4", lrK2, "SoftLrK2Parser", "SoftLrK2Lexer", "prog", "(foo) * (self)", false));
		assertNull(stderrDuringParse);
	}

	private String readResource(String path) throws Exception {
		InputStream in = getClass().getClassLoader().getResourceAsStream(path);
		assertNotNull("Missing classpath resource: " + path, in);
		StringBuilder sb = new StringBuilder();
		try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			String line;
			while ((line = br.readLine()) != null) {
				sb.append(line).append('\n');
			}
		}
		return sb.toString();
	}
}
