/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end tests for {@code F10-Diag} ({@code PL304} sound minterm-DFA lexer
 * rule-shadowing inclusion diagnostics) under {@code -perf-lint}.
 */
public class TestF10LexerRuleShadowing extends BaseTest {

	@Test
	public void testDirectRegexShadowingReportsWitnessAndPreservesTokensAbi() throws Exception {
		String grammar =
			"lexer grammar DirectShadow;\n" +
			"ID : [a-z]+ ;\n" +
			"IF : 'if' ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		ErrorQueue eq = antlr("DirectShadow.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue("Unexpected errors: " + eq.errors, eq.errors.isEmpty());
		assertTrue("Unexpected warnings: " + eq.warnings, eq.warnings.isEmpty());
		assertHasLine(eq.infos, "PL304", "mode DEFAULT_MODE", "rule IF", "[ID]");
		assertFalse("Non-shadowed INT must not be flagged", anyMatches(eq.infos, "PL304", "rule INT"));

		File tokensFile = new File(tmpdir, "DirectShadow.tokens");
		assertTrue("Expected DirectShadow.tokens to be generated", tokensFile.isFile());
		String tokens = new String(Files.readAllBytes(tokensFile.toPath()), StandardCharsets.UTF_8);
		assertTrue("Token type constant IF must be preserved in .tokens ABI:\n" + tokens,
			tokens.contains("IF=2"));
	}

	@Test
	public void testMultiRuleUnionShadowingReportsAllWitnesses() {
		String grammar =
			"lexer grammar UnionShadow;\n" +
			"A : 'a'+ ;\n" +
			"B : 'b'+ ;\n" +
			"AB : 'a'+ | 'b'+ ;\n" +
			"ABC : 'a'+ | 'b'+ | 'c'+ ;\n";
		ErrorQueue eq = antlr("UnionShadow.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());
		assertHasLine(eq.infos, "PL304", "rule AB", "[A, B]");
		assertFalse("ABC has unshadowed 'c'+ branch", anyMatches(eq.infos, "PL304", "rule ABC"));
	}

	@Test
	public void testAcyclicFragmentInliningZeroFalsePositivesAndTruePositives() {
		String grammar =
			"lexer grammar FragShadow;\n" +
			"FLOAT : DIGITS '.' DIGITS ;\n" +
			"TRIPLE : DIGITS '.' DIGITS '.' DIGITS ;\n" +
			"IDENT : LETTER (LETTER | DIGIT)* ;\n" +
			"KW_WHILE : 'while' ;\n" +
			"fragment DIGITS : DIGIT+ ;\n" +
			"fragment DIGIT : [0-9] ;\n" +
			"fragment LETTER : [a-zA-Z_] ;\n";
		ErrorQueue eq = antlr("FragShadow.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());
		assertFalse("Multi-call fragment FLOAT must never over-approximate into shadowing TRIPLE: " + eq.infos,
			anyMatches(eq.infos, "PL304", "rule TRIPLE"));
		assertHasLine(eq.infos, "PL304", "rule KW_WHILE", "[IDENT]");
	}

	@Test
	public void testRecursiveFragmentConservativelyExcluded() {
		String grammar =
			"lexer grammar RecFrag;\n" +
			"NESTED : '/*' BODY '*/' ;\n" +
			"LIT : '/*x*/' ;\n" +
			"fragment BODY : (NESTED_SUB | ~'*')* ;\n" +
			"fragment NESTED_SUB : '/*' BODY '*/' ;\n";
		ErrorQueue eq = antlr("RecFrag.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());
		assertFalse("Recursive fragment rule must be conservatively excluded: " + eq.infos,
			anyContains(eq.infos, "PL304"));
	}

	@Test
	public void testEofAnchoredRulesExcludedFromBothUnionAndCandidate() {
		String grammar =
			"lexer grammar EofShadow;\n" +
			"END_A : 'a' EOF ;\n" +
			"PLAIN_A : 'a' ;\n" +
			"PLAIN_B : 'b' ;\n" +
			"END_B : 'b' EOF ;\n" +
			"FRAG_EOF : 'c' EOF_F ;\n" +
			"PLAIN_C : 'c' ;\n" +
			"fragment EOF_F : EOF ;\n";
		ErrorQueue eq = antlr("EofShadow.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());
		assertFalse("EOF-anchored rules must be excluded from both union and candidate: " + eq.infos,
			anyContains(eq.infos, "PL304"));
	}

	@Test
	public void testPredicatedAndNonGreedyRulesExcludedFromUnionWithoutAbortingLaterRules() {
		String grammar =
			"lexer grammar PredNonGreedy;\n" +
			"PRED_ID : {true}? [a-z]+ ;\n" +
			"AFTER_PRED : 'hello' ;\n" +
			"NG_COMMENT : '/*' .*? '*/' ;\n" +
			"DOUBLE_COMMENT : '/*' 'a' '*/' 'b' '*/' ;\n" +
			"ID : [a-z]+ ;\n" +
			"SHADOWED_KW : 'foo' ;\n" +
			"PRED_CAND : {true}? 'bar' ;\n" +
			"GREEDY_BLOCK : '<<' [a-z]* '>>' ;\n" +
			"NG_SHADOWED : '<<' [a-z]*? '>>' ;\n";
		ErrorQueue eq = antlr("PredNonGreedy.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());

		assertFalse("Predicated rule must not shadow AFTER_PRED",
			anyMatches(eq.infos, "PL304", "rule AFTER_PRED"));
		assertFalse("Non-greedy rule must not shadow DOUBLE_COMMENT",
			anyMatches(eq.infos, "PL304", "rule DOUBLE_COMMENT"));
		assertHasLine(eq.infos, "PL304", "rule SHADOWED_KW", "[ID]");
		assertFalse("Predicated candidate must not be reported",
			anyMatches(eq.infos, "PL304", "rule PRED_CAND"));
		assertHasLine(eq.infos, "PL304", "rule NG_SHADOWED", "[GREEDY_BLOCK]");
	}

	@Test
	public void testUnicodeNotSetWildcardCaseInsensitiveAndModeIsolation() {
		String grammar =
			"lexer grammar UnicodeModes;\n" +
			"NOT_DIGIT : ~[0-9] ;\n" +
			"LETTER_A : 'a' ;\n" +
			"DIGIT_5 : '5' ;\n" +
			"SMP_RANGE : [\\u{1F600}-\\u{1F64F}] ;\n" +
			"SMP_ONE : '\\u{1F601}' ;\n" +
			"ANY_ONE : . ;\n" +
			"DIGIT_9 : '9' ;\n" +
			"mode OTHER;\n" +
			"M_A : 'a' ;\n" +
			"M_ID : [a-z]+ ;\n" +
			"M_KW : 'while' ;\n";
		ErrorQueue eq = antlr("UnicodeModes.g4", grammar, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());

		assertHasLine(eq.infos, "PL304", "mode DEFAULT_MODE", "rule LETTER_A", "[NOT_DIGIT]");
		assertFalse("DIGIT_5 is outside ~[0-9]", anyMatches(eq.infos, "PL304", "rule DIGIT_5"));
		assertHasLine(eq.infos, "PL304", "mode DEFAULT_MODE", "rule SMP_ONE", "[NOT_DIGIT]");
		assertHasLine(eq.infos, "PL304", "mode DEFAULT_MODE", "rule DIGIT_9", "[ANY_ONE]");
		assertFalse("Mode OTHER rule M_A must not be shadowed by DEFAULT_MODE",
			anyMatches(eq.infos, "PL304", "rule M_A"));
		assertHasLine(eq.infos, "PL304", "mode OTHER", "rule M_KW", "[M_ID]");

		String ciGrammar =
			"lexer grammar CiShadow;\n" +
			"options { caseInsensitive = true; }\n" +
			"KW_ALL : 'if' ;\n" +
			"KW_UPPER : 'IF' ;\n";
		ErrorQueue ciEq = antlr("CiShadow.g4", ciGrammar, false, "-perf-lint", "-Werror");
		assertTrue(ciEq.errors.isEmpty());
		assertTrue(ciEq.warnings.isEmpty());
		assertHasLine(ciEq.infos, "PL304", "rule KW_UPPER", "[KW_ALL]");
	}

	@Test
	public void testNullableRuleAndPartialOverlap() {
		String partial =
			"lexer grammar PartialOverlap;\n" +
			"AB : 'a' 'b' ;\n" +
			"AC : 'a' 'c' ;\n" +
			"A_ONLY : 'a' ;\n" +
			"A_PLUS_B : 'a' 'b' 'c' ;\n";
		ErrorQueue eq = antlr("PartialOverlap.g4", partial, false, "-perf-lint", "-Werror");
		assertTrue(eq.errors.isEmpty());
		assertTrue(eq.warnings.isEmpty());
		assertFalse("Partial prefix overlap must not trigger PL304: " + eq.infos,
			anyContains(eq.infos, "PL304"));

		String nullable =
			"lexer grammar NullShadow;\n" +
			"STAR_A : 'a'* ;\n" +
			"OPT_A : 'a'? ;\n";
		ErrorQueue nEq = antlr("NullShadow.g4", nullable, false, "-perf-lint");
		assertTrue(nEq.errors.isEmpty());
		assertHasLine(nEq.infos, "PL304", "rule OPT_A", "[STAR_A]");
	}

	private static void assertHasLine(List<String> lines, String... tokens) {
		assertTrue("Expected line containing " + java.util.Arrays.toString(tokens) + " in:\n" + join(lines),
			anyMatches(lines, tokens));
	}

	private static boolean anyContains(List<String> lines, String needle) {
		for (String line : lines) {
			if (line.contains(needle)) {
				return true;
			}
		}
		return false;
	}

	private static boolean anyMatches(List<String> lines, String... tokens) {
		for (String line : lines) {
			boolean all = true;
			for (String tok : tokens) {
				if (!line.contains(tok)) {
					all = false;
					break;
				}
			}
			if (all) {
				return true;
			}
		}
		return false;
	}

	private static String join(List<String> lines) {
		StringBuilder sb = new StringBuilder();
		for (String line : lines) {
			sb.append("  ").append(line).append('\n');
		}
		return sb.toString();
	}
}
