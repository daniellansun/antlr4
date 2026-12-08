/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.TokenVocabParser;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests covering tool-side optimizations and safety guards:
 * <ul>
 *   <li>{@link Target} opt-in defaults ({@code false} for non-Java targets,
 *       {@code true} for {@link JavaTarget})</li>
 *   <li>{@link AnalysisPipeline} multi-alt optional exit lookahead recovery
 *       and Exact Unpredicated Shadowing</li>
 *   <li>{@link JavaTarget} compact rule entry ({@code _enter}/{@code _enter1}),
 *       compact optional/star/alt emission, and string literal escaping</li>
 *   <li>{@link TokenVocabParser} linear-time (ReDoS-free) parsing of
 *       whitespace, quoted {@code '='}, malformed lines, and long inputs</li>
 * </ul>
 */
public class TestOptimizationCoverage extends BaseTest {

	@Test
	public void targetOptInFlagsDefaultFalseAndEnabledOnlyOnJavaTarget() throws Exception {
		Grammar g = new Grammar("grammar T; s : 'a' ;");
		CodeGenerator gen = new CodeGenerator(g);
		Target base = new Target(gen, "Custom") {
			@Override
			protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
				sb.append(codePoint);
			}

			@Override
			public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator generator, String literal, boolean addQuotes) {
				return literal;
			}

			@Override
			protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
				return false;
			}

			@Override
			public String encodeIntAsCharEscape(int v) {
				return Integer.toString(v);
			}
		};
		assertFalse(base.supportsCompactMetadataTables());
		assertFalse(base.supportsCompactContextClasses());
		assertFalse(base.supportsDeferredAltBlockContext());
		assertFalse(base.supportsFusedStateMatch());
		assertFalse(base.supportsCompactSingleTokenOpt());
		assertFalse(base.supportsExactUtf8ATNSegments());
		assertFalse(base.supportsCompactAltBlocks());
		assertFalse(base.supportsCompactRuleEntry());

		JavaTarget javaTarget = new JavaTarget(gen);
		assertTrue(javaTarget.supportsCompactMetadataTables());
		assertTrue(javaTarget.supportsCompactContextClasses());
		assertTrue(javaTarget.supportsDeferredAltBlockContext());
		assertTrue(javaTarget.supportsFusedStateMatch());
		assertTrue(javaTarget.supportsCompactSingleTokenOpt());
		assertTrue(javaTarget.supportsExactUtf8ATNSegments());
		assertTrue(javaTarget.supportsCompactAltBlocks());
		assertTrue(javaTarget.supportsCompactRuleEntry());

		// Also verify JavaTarget string escaping including control chars & non-ASCII
		String escaped = javaTarget.getTargetStringLiteralFromString("a\nb\rc\td\"\\'\u0007\u4E2D");
		assertTrue(escaped.startsWith("\"") && escaped.endsWith("\""));
		assertTrue(escaped.contains("\\n"));
		assertTrue(escaped.contains("\\u0007"));
	}

	@Test
	public void analysisPipelineExactUnpredicatedShadowingAndMultiAltOptionalExit() throws Exception {
		// 1. Multi-alt optional block ('a' 'x' | 'b' 'y')? followed by a callee with shadowed context-independent pred
		// (using 2-token alts prevents BlockSetTransformer from collapsing ('a'|'b') into a single SetTransition)
		String g1Text =
			"grammar ShadowMultiOpt;\n" +
			"root : item ;\n" +
			"item : ('a' 'x' | 'b' 'y')? tail ;\n" +
			"tail : 'c'\n" +
			"     | {true}? 'c'\n" +
			"     ;\n";
		Grammar g1 = analyzeGrammar(g1Text);
		assertNotNull(g1.decisionLOOK);
		boolean sawRecoveredMultiAltOpt = false;
		for (IntervalSet[] look : g1.decisionLOOK) {
			if (look != null && look.length == 3 && look[2] != null && !look[2].isNil()) {
				sawRecoveredMultiAltOpt = true;
			}
		}
		assertTrue("Expected multi-alt optional exit lookahead recovery", sawRecoveredMultiAltOpt);

		// 2. Multi-alt optional followed by callee with dropped precedence/context-dependent pred (exercises SEE_THROUGH_DROPPED_CALLEE_PREDS)
		String g2Text =
			"grammar MultiOptDroppedPred;\n" +
			"root : item ;\n" +
			"item : ('a' 'x' | 'b' 'y')? expr ;\n" +
			"expr : expr '+' expr | 'z' ;\n";
		Grammar g2 = analyzeGrammar(g2Text);
		assertNotNull(g2.decisionLOOK);
		boolean g2Recovered = false;
		for (IntervalSet[] look : g2.decisionLOOK) {
			if (look != null && look.length == 3 && look[2] != null && !look[2].isNil()) {
				g2Recovered = true;
			}
		}
		assertTrue("Expected multi-alt optional before left-recursive expr to recover exit lookahead", g2Recovered);

		// 3. Multi-alt optional abort cases: nullable body, overlapping exit, unshadowed pred, depth-0 pred
		String g3Text =
			"grammar MultiOptAbort;\n" +
			"root : ('a'? 'x'? | 'b' 'y')? ptail\n" +
			"     | ('a' 'x' | 'b' 'y')? overlapTail\n" +
			"     | ('a' 'x' | 'b' 'y')? unshadowedTail\n" +
			"     | ('a' 'x' | 'b' 'y')? {true}? 'd'\n" +
			"     ;\n" +
			"ptail : 'c' | {true}? 'c' ;\n" +
			"overlapTail : 'a' | {true}? 'a' ;\n" +
			"unshadowedTail : 'c' | {true}? 'q' ;\n";
		Grammar g3 = analyzeGrammar(g3Text);
		assertNotNull(g3.decisionLOOK);
		for (IntervalSet[] look : g3.decisionLOOK) {
			if (look != null && look.length == 3) {
				// None of the 4 aborted 2-alt optionals should produce disjoint non-empty LL(1) lookahead
				assertFalse("Aborted multi-alt optional must not be classified as disjoint LL(1)",
					AnalysisPipeline.disjoint(look));
			}
		}

		// 4. Single-alt optional / star / plus followed by shadowed vs unshadowed pred & dropped callee pred
		String g4Text =
			"grammar OptStarPred;\n" +
			"root : 'a'? ptail | 'b'* ptail | 'c'+ ptail | 'd'? unshadowed | ('e'?)? ptail | calleePred ;\n" +
			"ptail : 'x' | {true}? 'x' ;\n" +
			"unshadowed : 'x' | {false}? 'y' ;\n" +
			"calleePred : expr | 'w' ;\n" +
			"expr : expr '+' expr | 'z' ;\n";
		Grammar g4 = analyzeGrammar(g4Text);
		assertNotNull(g4.decisionLOOK);
		int disjointTwoAlt = 0;
		for (IntervalSet[] look : g4.decisionLOOK) {
			if (look != null && look.length == 2 && AnalysisPipeline.disjoint(look)) {
				disjointTwoAlt++;
			}
		}
		assertTrue("Expected shadowed 'a'?, 'b'*, 'c'+ and calleePred decisions to recover LL(1), got " + disjointTwoAlt,
			disjointTwoAlt >= 4);
	}

	@Test
	public void javaCodegenEmitsCompactRuleEntryAndEndToEndExecutesCorrectly() throws Exception {
		String grammar =
			"grammar CompactExec;\n" +
			"root : header ('+' item)* (';')? EOF ;\n" +
			"header : ID ;\n" +
			"item\n" +
			"    : ID         # IdItem\n" +
			"    | INT        # IntItem\n" +
			"    | '(' item ')' # ParenItem\n" +
			"    ;\n" +
			"ID  : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> skip ;\n";

		// Verify generated Java parser source uses _enter / _enter1 and _matchOpt,
		// and does not produce malformed `switch (...) {case 1:` or overly long single-line switch blocks
		Grammar g = analyzeGrammar(grammar);
		CodeGenerator gen = new CodeGenerator(g);
		ST parserST = gen.generateParser();
		String code = parserST.render();
		assertTrue("Expected _enter1 in generated Java parser", code.contains("_enter1("));
		assertTrue("Expected _matchOpt in generated Java parser", code.contains("_matchOpt("));
		assertFalse("Unexpected `{case ` glitch in generated switch", code.contains("{case "));

		// Compile and execute the generated parser end-to-end
		String found = execParser("CompactExec.g4", grammar, "CompactExecParser", "CompactExecLexer",
			"root", "foo + bar + 42 + (baz);", false);
		assertEquals("", found);
		assertNull(stderrDuringParse);
	}

	@Test
	public void tokenVocabParserWhitespaceTabsQuotedEqualsMalformedAndLinearTime() throws Exception {
		mkdir(tmpdir);
		File vocabFile = new File(tmpdir, "EdgeVocab.tokens");
		StringBuilder content = new StringBuilder();
		content.append("PLUS=1\n");
		content.append("MINUS \t = \t 2\n");
		content.append("'='=3\n");
		content.append("'==' \t=  4\n");
		content.append("TRAIL_WS = 7  \t \n");     // valid trailing spaces/tabs
		content.append("=5\n");                    // missing ID (idEnd == 0)
		content.append("   =6\n");                 // whitespace-only ID (idEnd == 0)
		content.append("NO_EQ_LINE\n");            // no '='
		content.append("NO_VAL=\n");               // empty numeric value
		content.append("BAD_VAL=abc\n");           // non-numeric value
		content.append("GARBAGE=123abc\n");        // trailing non-whitespace garbage must be rejected
		content.append("NEG=-1\n");                // negative number rejected
		content.append("OVERFLOW=999999999999\n"); // NumberFormatException -> INVALID_TOKEN_TYPE
		content.append("   \t   \n");              // blank line
		// Pathological 50,000-space line without '=' that triggered O(N^2) regex backtracking previously
		for (int i = 0; i < 50000; i++) {
			content.append(' ');
		}
		content.append("=99\n");

		try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(vocabFile), StandardCharsets.UTF_8)) {
			w.write(content.toString());
		}

		Tool tool = new Tool(new String[] { "-lib", tmpdir });
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(
			"grammar UseVocab; options { tokenVocab = EdgeVocab; } s : PLUS MINUS ;"));
		long t0 = System.nanoTime();
		TokenVocabParser parser = new TokenVocabParser(g);
		Map<String, Integer> tokens = parser.load();
		long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;

		assertEquals(Integer.valueOf(1), tokens.get("PLUS"));
		assertEquals(Integer.valueOf(2), tokens.get("MINUS"));
		assertEquals(Integer.valueOf(3), tokens.get("'='"));
		assertEquals(Integer.valueOf(4), tokens.get("'=='"));
		assertEquals(Integer.valueOf(7), tokens.get("TRAIL_WS"));
		assertEquals(Integer.valueOf(org.antlr.runtime.Token.INVALID_TOKEN_TYPE), tokens.get("OVERFLOW"));
		assertEquals(6, tokens.size());
		assertFalse(tokens.containsKey("NO_VAL"));
		assertFalse(tokens.containsKey("BAD_VAL"));
		assertFalse(tokens.containsKey("GARBAGE"));
		assertFalse(tokens.containsKey("NEG"));
		assertTrue("TokenVocabParser took too long (" + elapsedMs + " ms)", elapsedMs < 2000L);
	}

	@Test
	public void javaTargetTrailingEscapeFlatActionCaseAndRecognizerPackGuards() throws Exception {
		// 1. JavaTarget trailing backslash right before closing quote
		Grammar g = analyzeGrammar("grammar Esc; s : 'a' ;");
		CodeGenerator gen = new CodeGenerator(g);
		JavaTarget jt = new JavaTarget(gen);
		assertEquals("\"a\\\\\"", jt.getTargetStringLiteralFromANTLRStringLiteral(gen, "'a\\'", true));

		// 2. Lexer with multi-line action & // comment -> exercises FlatActionCase non-singleLine paths
		String lexGrammar =
			"lexer grammar LexEdge;\n" +
			"A : 'a' { int x = 1;\n // comment\n } ;\n" +
			"B : 'b' { int y = 2; // inline\n } ;\n";
		org.antlr.v4.tool.LexerGrammar lg = new org.antlr.v4.tool.LexerGrammar(lexGrammar);
		SemanticPipeline sem = new SemanticPipeline(lg);
		sem.process();
		lg.atn = new org.antlr.v4.automata.LexerATNFactory(lg).createATN();
		CodeGenerator lgen = new CodeGenerator(lg);
		ST lexST = lgen.generateLexer();
		String lexCode = lexST.render();
		assertTrue(lexCode.contains("int x = 1;"));
		assertTrue(lexCode.contains("int y = 2;"));

		// Combined grammar with a NUL literal token -> exercises Recognizer.containsNulEscape fallback to makeLiteralNames()
		Grammar nulG = analyzeGrammar("grammar NulLit; s : '\\u0000' ;");
		String nulParserCode = new CodeGenerator(nulG).generateParser().render();
		assertTrue("NUL literal must fall back to makeLiteralNames()", nulParserCode.contains("makeLiteralNames()"));

		// 3. Direct unit checks for Recognizer.packTargetStringLiterals edge guards:
		//    [null] single-element list, >60000 UTF-8 null-slot overflow, and multi-u \uu0000 NUL escape
		java.lang.reflect.Method packM = org.antlr.v4.codegen.model.Recognizer.class
			.getDeclaredMethod("packTargetStringLiterals", java.util.List.class);
		packM.setAccessible(true);
		assertNull("Single [null] must fall back to array initializer",
			packM.invoke(null, java.util.Collections.singletonList((String) null)));
		assertNull("Multi-u NUL escape must fall back",
			packM.invoke(null, java.util.Arrays.asList("\"a\"", "\"\\uu0000\"")));
		java.util.List<String> hugeNulls = new java.util.ArrayList<String>(35000);
		for (int i = 0; i < 35000; i++) {
			hugeNulls.add(null);
		}
		assertNull("Over-limit null-slot list must fall back", packM.invoke(null, hugeNulls));

		// 4. LL1OptionalBlockSingleAlt & LL1StarBlockSingleAlt extension fallback when preamble is added
		Grammar extG = analyzeGrammar("grammar ExtFallback; s : 'a'? 'b'* ;");
		CodeGenerator extGen = new CodeGenerator(extG);
		org.antlr.v4.codegen.ParserFactory extFactory = new org.antlr.v4.codegen.ParserFactory(extGen);
		org.antlr.v4.codegen.OutputModelController ctrl = new org.antlr.v4.codegen.OutputModelController(extFactory);
		extFactory.setController(ctrl);
		ctrl.addExtension(new org.antlr.v4.codegen.CodeGeneratorExtension(extFactory) {
			@Override
			public org.antlr.v4.codegen.model.Choice getEBNFBlock(org.antlr.v4.codegen.model.Choice c) {
				c.addPreambleOp(new org.antlr.v4.codegen.model.CaptureNextTokenType(extFactory, "_la"));
				return c;
			}
		});
		org.antlr.v4.codegen.model.OutputModelObject pf = ctrl.buildParserOutputModel(false);
		ST extST = new org.antlr.v4.codegen.OutputModelWalker(extG.tool, extGen.getTemplates()).walk(pf, false);
		String extCode = extST.render();
		assertFalse("Extension preamble must never produce empty if ()", extCode.contains("if ()"));
		assertFalse("Extension preamble must never produce empty while ()", extCode.contains("while ()"));
		assertFalse("Extension preamble must disable _matchOpt", extCode.contains("_matchOpt("));
		assertFalse("Extension preamble must disable _matchStar", extCode.contains("_matchStar("));

		// 5. Raw _ctx / getContext predicate in grammar disables deferred AltBlock (_syncPredictDeferred)
		Grammar rawCtxG = analyzeGrammar(
			"grammar RawCtxPred;\n" +
			"s : {_ctx != null}? 'a' 'b' # A1\n" +
			"  | 'a' 'c' # A2\n" +
			"  ;\n"
		);
		String rawCtxCode = new CodeGenerator(rawCtxG).generateParser().render();
		assertFalse("Raw _ctx predicate must disable _syncPredictDeferred", rawCtxCode.contains("_syncPredictDeferred("));
	}

	private static Grammar analyzeGrammar(String grammarText) throws Exception {
		Grammar g = new Grammar(grammarText);
		SemanticPipeline sem = new SemanticPipeline(g);
		sem.process();
		ParserATNFactory factory = new ParserATNFactory(g);
		g.atn = factory.createATN();
		AnalysisPipeline anal = new AnalysisPipeline(g);
		anal.process();
		return g;
	}
}
