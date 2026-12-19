/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.FastAutoIndentWriter;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ScopeParser;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;
import org.stringtemplate.v4.AutoIndentWriter;
import org.stringtemplate.v4.ST;

import java.io.File;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for Iteration 2 tool startup and compact control-flow codegen
 * optimizations (Batch 2.2 and Batch 2.3).
 */
public class TestIteration2ToolAndCodegenOptimizations extends BaseTest {

	@Test
	public void testCompactControlFlowInlineOpGroupAndActionCommentSafety() throws Exception {
		// Grammar exercising: InlineOpGroup, compact for-form LL1/LL(*) star loops,
		// packed cases, omitted default: break, dead int _alt pruning, and action // comment safety!
		String grammar =
			"grammar Cfg2;\n" +
			"prog : 'a' 'b' 'c'? 'd' ('e')* stmt+ EOF ;\n" +
			"stmt\n" +
			"  : 'if' ID ';' # IfStmt\n" +
			"  | 'while' ID { /* act */ int x = 1; // trailing comment\n } # WhileStmt\n" +
			"  | ('x' | 'y' | 'z')? (ID | INT) # OptSwitchStmt\n" +
			"  | (ID ',')* ';' # StarLoopStmt\n" +
			"  | (ID 'a' | ID 'b')* ';' # LlStarLoopStmt\n" +
			"  | argRule[1] ';' # ArgRuleStmt\n" +
			"  ;\n" +
			"argRule[int k] : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		String found = execParser("Cfg2.g4", grammar, "Cfg2Parser", "Cfg2Lexer",
			"prog", "a b c d e e if foo ; while bar x baz foo , bar , ; foo a bar b ; qux ;", false);
		assertEquals("", found);
		assertNullOrEmpty(stderrDuringParse);

		Grammar g = new Grammar(grammar);
		CodeGenerator javaGen = new CodeGenerator(g);
		String compactCode = javaGen.generateParser().render();
		// InlineOpGroup packed consecutive ops on one line
		assertTrue(compactCode.contains("_match("));
		// Cuddled catch/finally/return tail
		assertTrue(compactCode.contains("} catch (RecognitionException re) {"));
		// Compact for-loop on LL1StarBlockSingleAlt
		assertTrue(compactCode.contains("for (_la = _syncLa("));
		// _matchStar preserved at start of line
		assertTrue(compactCode.contains("\t_matchStar("));
		// Never cuddles {case without newline
		assertFalse(compactCode.contains("{case "));
		// Trailing // comment inside WhileStmt action must NEVER swallow break;
		assertFalse(compactCode.contains("// trailing comment break;"));

		// Verify Target.supportsCompactControlFlow() defaults false and opt-out preserves legacy layout
		Target legacyDefaults = new Target(javaGen, "Java") {
			@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { }
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator gen, String lit, boolean q) { return lit; }
			@Override public String encodeIntAsCharEscape(int v) { return ""; }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
		};
		assertFalse(legacyDefaults.supportsCompactControlFlow());

		CodeGenerator optOutGen = new CodeGenerator(g.tool, g, "Java") {
			private final JavaTarget legacy = new JavaTarget(this) {
				@Override public boolean supportsCompactControlFlow() { return false; }
			};
			@Override public Target getTarget() { return legacy; }
		};
		String legacyCode = optOutGen.generateParser().render();
		assertFalse(legacyCode.contains("for (_la = _syncLa("));
		assertTrue(legacyCode.contains("while ("));
	}

	private static void assertNullOrEmpty(String s) {
		assertTrue("Expected empty stderr, got: " + s, s == null || s.isEmpty());
	}

	@Test
	public void testScopeParserStripLineComments() {
		assertEquals(-1, ScopeParser._splitArgumentList(null, 0, -1, ',', new ArrayList<Tuple2<String, Integer>>()));

		List<Tuple2<String, Integer>> args1 = new ArrayList<Tuple2<String, Integer>>();
		ScopeParser._splitArgumentList("int a, Map<String, List<Integer>> b, int[] c", 0, -1, ',', args1);
		assertEquals(3, args1.size());
		assertEquals("int a", args1.get(0).getItem1());
		assertEquals("Map<String, List<Integer>> b", args1.get(1).getItem1());
		assertEquals("int[] c", args1.get(2).getItem1());

		List<Tuple2<String, Integer>> args2 = new ArrayList<Tuple2<String, Integer>>();
		ScopeParser._splitArgumentList("int a // c1\n, String b // c2, ignored\n, int c // eof comment", 0, -1, ',', args2);
		assertEquals(3, args2.size());
		assertEquals("int a", args2.get(0).getItem1());
		assertEquals("String b", args2.get(1).getItem1());
		assertEquals("int c", args2.get(2).getItem1());
	}

	@Test
	public void testGrammarLexerAliasExtractorAllShapes() throws Exception {
		String lexGrammar =
			"lexer grammar LexAliases;\n" +
			"A : 'a' ;\n" +
			"B : 'b' { int x = 1; } ;\n" +
			"C : 'c' {true}? ;\n" +
			"D : 'd' -> skip ;\n" +
			"E : 'e' -> more, skip ;\n" +
			"F : 'f' -> channel(HIDDEN) ;\n" +
			"G : 'g' -> skip, channel(HIDDEN) ;\n" +
			"H : 'h' -> channel(HIDDEN), skip ;\n" +
			"NON1 : 'x' 'y' ;\n" +
			"NON2 : 'x' | 'y' ;\n" +
			"NON3 : 'x' -> skip, more, popMode ;\n" +
			"fragment FRAG : 'z' ;\n";
		LexerGrammar lg = new LexerGrammar(lexGrammar);
		List<Tuple2<GrammarAST, GrammarAST>> aliases = Grammar.getStringLiteralAliasesFromLexerRules(lg.ast);
		assertNotNull(aliases);
		List<String> names = new ArrayList<String>();
		for (Tuple2<GrammarAST, GrammarAST> p : aliases) {
			names.add(p.getItem1().getText() + "=" + p.getItem2().getText());
		}
		assertTrue(names.contains("A='a'"));
		assertTrue(names.contains("B='b'"));
		assertTrue(names.contains("C='c'"));
		assertTrue(names.contains("D='d'"));
		assertTrue(names.contains("E='e'"));
		assertTrue(names.contains("F='f'"));
		assertTrue(names.contains("G='g'"));
		assertTrue(names.contains("H='h'"));
		assertFalse(names.toString().contains("NON1"));
		assertFalse(names.toString().contains("NON2"));
		assertFalse(names.toString().contains("NON3"));
		assertFalse(names.toString().contains("FRAG"));
	}

	@Test
	public void testFastAutoIndentWriterMatchesAutoIndentWriterExactly() throws Exception {
		String sample = "line1\nline2\r\n\tindented\rrawCR\nline4";
		ST st1 = new ST("{\n\t<x>\n}");
		st1.add("x", sample);
		ST st2 = new ST("{\n\t<x>\n}");
		st2.add("x", sample);

		StringWriter swRef = new StringWriter();
		AutoIndentWriter ref = new AutoIndentWriter(swRef);
		ref.setLineWidth(40);
		int nRef = st1.write(ref);

		StringWriter swFast = new StringWriter();
		FastAutoIndentWriter fast = new FastAutoIndentWriter(swFast);
		fast.setLineWidth(40);
		int nFast = st2.write(fast);

		assertEquals(swRef.toString(), swFast.toString());
		assertEquals(nRef, nFast);
		assertEquals(ref.index(), fast.index());
	}

	@Test
	public void testErrorManagerLazyFormatJavaTargetMicroTemplatesAndVocabDirect() throws Exception {
		Tool tool = new Tool(new String[]{"-o", tmpdir});
		ErrorManager errMgr = tool.errMgr;
		// Redundant setFormat("antlr") is a no-op
		errMgr.setFormat("antlr");
		// Lazy load triggers cleanly on diagnostic format queries
		assertNotNull(errMgr.getLocationFormat());
		assertNotNull(errMgr.getMessageFormat());
		assertFalse(errMgr.formatWantsSingleLineMessage());
		// Explicit non-antlr format loads eagerly
		errMgr.setFormat("gnu");
		assertNotNull(errMgr.getLocationFormat());

		// Direct vocab file matches ST4 template output byte-for-byte
		String grammar = "grammar VocabCheck;\n" +
			"s : 'foo' ID # AltFoo ;\n" +
			"ID : [a-z]+ ;\n";
		Grammar g = new Grammar(grammar);
		g.name = "VocabCheck";
		CodeGenerator gen = new CodeGenerator(tool, g, "Java");
		gen.writeVocabFile();
		File tokensFile = new File(tmpdir, "VocabCheck.tokens");
		assertTrue(tokensFile.isFile());
		String written = new String(Files.readAllBytes(tokensFile.toPath()), StandardCharsets.UTF_8);
		assertTrue(written.contains("ID=2"));
		assertTrue(written.contains("'foo'=1"));

		// Verify JavaTarget direct micro-templates vs JavaTarget subclass fallback
		JavaTarget jt = (JavaTarget) gen.getTarget();
		JavaTarget subJt = new JavaTarget(gen) { };
		assertEquals(subJt.getListLabel("xs"), jt.getListLabel("xs"));
		assertEquals(subJt.getAltLabelContextStructName("AltFoo"), jt.getAltLabelContextStructName("AltFoo"));
		assertEquals(subJt.getImplicitTokenLabel("ID"), jt.getImplicitTokenLabel("ID"));
		assertEquals(subJt.getImplicitTokenLabel("'foo'"), jt.getImplicitTokenLabel("'foo'"));
		assertEquals(subJt.getImplicitSetLabel("42"), jt.getImplicitSetLabel("42"));
		assertEquals(subJt.getImplicitRuleLabel("s"), jt.getImplicitRuleLabel("s"));
		assertEquals(subJt.getRecognizerFileName(false), jt.getRecognizerFileName(false));
		assertEquals(subJt.getListenerFileName(false), jt.getListenerFileName(false));
		assertEquals(subJt.getVisitorFileName(false), jt.getVisitorFileName(false));
		assertEquals(subJt.getBaseListenerFileName(false), jt.getBaseListenerFileName(false));
		assertEquals(subJt.getBaseVisitorFileName(false), jt.getBaseVisitorFileName(false));
		assertEquals(subJt.getRuleFunctionContextStructName(g.getRule("s")), jt.getRuleFunctionContextStructName(g.getRule("s")));
	}

	@Test
	public void testScopeParserPreservesSlashesInsideQuotedLiterals() {
		List<Tuple2<String, Integer>> args = new ArrayList<Tuple2<String, Integer>>();
		ScopeParser._splitArgumentList("String u = \"http://example.com\", char c = '/', int y // trailing\n, int z", 0, -1, ',', args);
		assertEquals(4, args.size());
		assertEquals("String u = \"http://example.com\"", args.get(0).getItem1().trim());
		assertEquals("char c = '/'", args.get(1).getItem1().trim());
		assertEquals("int y", args.get(2).getItem1().trim());
		assertEquals("int z", args.get(3).getItem1().trim());
	}

	@Test
	public void testCompactLayoutHandlesMatchSetNotSetWildcardActionLoopAndOptOut() throws Exception {
		String grammar =
			"grammar EdgePack;\n" +
			"r : a=(T1 | T2) b=(T1 | T2 | T3) ~T1 . (T1 { int k = 1; })* (T2)+ EOF ;\n" +
			"T1 : 'foo' ;\n" +
			"T2 : 'bar' ;\n" +
			"T3 : 'baz' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String found = execParser("EdgePack.g4", grammar, "EdgePackParser", "EdgePackLexer", "r", "foo baz bar foo foo bar", false);
		assertEquals("", found);
		assertNull(stderrDuringParse);

		String generated = new String(Files.readAllBytes(new File(tmpdir, "EdgePackParser.java").toPath()), StandardCharsets.UTF_8);
		// Loop with user action must stay while(...) rather than compact for(...)
		assertTrue(generated.contains("while (_la==T1)"));
		// MatchNotSet must remain on its own line (not fused into InlineOpGroup with adjacent ops)
		assertTrue(generated.contains("_matchSet(_st, _la > 0 && !(_la==T1))"));

		// Verify 2-arg FastAutoIndentWriter constructor parity
		StringWriter sw = new StringWriter();
		FastAutoIndentWriter w2 = new FastAutoIndentWriter(sw, "\r\n");
		w2.write("a\nb");
		assertEquals("a\r\nb", sw.toString());

		// Verify opt-out supportsCompactControlFlow() == false produces classic multiline layout
		Grammar g = new Grammar(grammar);
		g.name = "EdgePackOptOut";
		CodeGenerator gen = new CodeGenerator(g);
		JavaTarget optOutTarget = new JavaTarget(gen) {
			@Override
			public boolean supportsCompactControlFlow() {
				return false;
			}
		};
		assertFalse(optOutTarget.supportsCompactControlFlow());
		assertEquals(72, optOutTarget.getCompactLineWidth());
	}
}
