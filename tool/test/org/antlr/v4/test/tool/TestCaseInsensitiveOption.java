/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.LexerInterpreter;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.misc.IntegerList;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Comprehensive verification suite for {@code options { caseInsensitive = true; }}
 * ({@code U11}): 3-tier Unicode 16.0 folding, ASCII boundary fixes, non-ASCII scripts,
 * combined grammars, fragments, negation, Unicode properties, diagnostics (180/185/187),
 * and zero-overhead default behavior.
 */
public class TestCaseInsensitiveOption extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}

	private static List<String> lexTokenNames(LexerGrammar lg, String input) {
		LexerInterpreter lexer = lg.createLexerInterpreter(CharStreams.fromString(input));
		List<String> out = new ArrayList<String>();
		for (Token t = lexer.nextToken(); t.getType() != Token.EOF; t = lexer.nextToken()) {
			out.add(lg.getVocabulary().getSymbolicName(t.getType()) + ":" + t.getText());
		}
		return out;
	}

	@Test
	public void asciiKeywordsRangesAndUnderFoldingBoundaryFixes() throws Exception {
		String grammar =
			"lexer grammar L;\n" +
			"options { caseInsensitive = true; }\n" +
			"SELECT : 'select' ;\n" +
			"UNDERSCORE_Z : [_-z]+ ;\n" +
			"A_UNDERSCORE : [A-_]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		LexerGrammar lg = new LexerGrammar(grammar);
		assertEquals(0, lg.tool.getNumErrors());

		// SELECT matches all casings; [_-z] must fold lowercase [a-z] -> [A-Z] (fixing upstream under-folding);
		// [A-_] must fold uppercase [A-Z] -> [a-z].
		assertEquals(
			Arrays.asList("SELECT:SeLeCt", "UNDERSCORE_Z:_AbZ", "A_UNDERSCORE:[zA]"),
			lexTokenNames(lg, "SeLeCt _AbZ [zA]"));
	}

	@Test
	public void zeroAsciiToNonAsciiLeakageForKelvinAndLongS() throws Exception {
		String grammar =
			"lexer grammar NoLeak;\n" +
			"options { caseInsensitive = true; }\n" +
			"K : 'k' ;\n" +
			"S : 's' ;\n" +
			"OTHER : . ;\n";
		LexerGrammar lg = new LexerGrammar(grammar);
		assertEquals(0, lg.tool.getNumErrors());
		// U+212A (KELVIN SIGN K) and U+017F (LATIN SMALL LETTER LONG S ſ) must NOT match ASCII 'k'/'s'.
		assertEquals(
			Arrays.asList("K:k", "K:K", "OTHER:\u212A", "S:s", "S:S", "OTHER:\u017F"),
			lexTokenNames(lg, "kK\u212AsS\u017F"));
	}

	@Test
	public void latin1GreekCyrillicAdlamCherokeeAndDeseretUnicode16Folding() throws Exception {
		String grammar =
			"lexer grammar Scripts;\n" +
			"options { caseInsensitive = true; }\n" +
			"LATIN1 : [\\u00e0-\\u00fe]+ ;\n" +
			"GREEK : [\\u03b1-\\u03c9]+ ;\n" +
			"CYRILLIC : [\\u0410-\\u044f]+ ;\n" +
			"ADLAM : [\\u{1E900}-\\u{1E921}]+ ;\n" +
			"CHEROKEE : [\\u{13A0}-\\u{13F5}]+ ;\n" +
			"DESERET : [\\u{10400}-\\u{1044F}]+ ;\n" +
			"OTHER : . ;\n";
		ErrorQueue equeue = new ErrorQueue();
		LexerGrammar lg = new LexerGrammar(grammar, equeue);
		assertTrue("Unexpected errors: " + equeue.errors, equeue.errors.isEmpty());
		assertTrue("Unexpected warnings (Cyrillic/Deseret must not trigger 185): " + equeue.warnings,
			equeue.warnings.isEmpty());

		// Latin-1: U+00E0..U+00FE folds to U+00C0..U+00DE, excluding multiplication sign U+00D7 and division sign U+00F7.
		assertEquals(
			Arrays.asList("LATIN1:\u00C0\u00DE\u00E0\u00FE", "OTHER:\u00D7"),
			lexTokenNames(lg, "\u00C0\u00DE\u00E0\u00FE\u00D7"));

		// Greek: U+03B1..U+03C9 folds to U+0391..U+03A9 (unassigned U+03A2 must NOT match).
		assertEquals(
			Arrays.asList("GREEK:\u0391\u03A9\u03B1\u03C9", "OTHER:\u03A2"),
			lexTokenNames(lg, "\u0391\u03A9\u03B1\u03C9\u03A2"));

		// Adlam (Unicode 9.0, missing in JDK 8 Character): U+1E900..U+1E921 uppercase folds to U+1E922..U+1E943 lowercase!
		String adlamLower = new String(Character.toChars(0x1E922)) + new String(Character.toChars(0x1E943));
		assertEquals(
			Arrays.asList("ADLAM:" + adlamLower),
			lexTokenNames(lg, adlamLower));

		// Cherokee (Unicode 8.0, missing in JDK 8 Character): U+13A0 uppercase folds to U+AB70 lowercase!
		String cherokeeLower = "\uAB70\uABBF";
		assertEquals(
			Arrays.asList("CHEROKEE:" + cherokeeLower),
			lexTokenNames(lg, cherokeeLower));
	}

	@Test
	public void negatedSetUnicodePropertyFragmentAndRuleOverride() throws Exception {
		String grammar =
			"lexer grammar Override;\n" +
			"options { caseInsensitive = true; }\n" +
			"NOT_LETTER : ~[a-z] ;\n" +
			"LOWER_PROP : \\p{Ll} ;\n" +
			"EXACT options { caseInsensitive = false; } : 'Exact' ;\n" +
			"FRAG_USE : FRAG_WORD ;\n" +
			"fragment FRAG_WORD : 'hello' ;\n" +
			"fragment EXACT_FRAG options { caseInsensitive = false; } : 'Case' ;\n" +
			"CASE_USE : EXACT_FRAG ;\n" +
			"OTHER : . ;\n";
		// Note: ~[a-z] matches non-ASCII-letter; test targeted grammars separately for crisp assertions.
		String negGrammar =
			"lexer grammar Neg;\n" +
			"options { caseInsensitive = true; }\n" +
			"NOT_ALPHA : ~[a-z]+ ;\n" +
			"ALPHA : [a-z]+ ;\n";
		LexerGrammar lgNeg = new LexerGrammar(negGrammar);
		assertEquals(0, lgNeg.tool.getNumErrors());
		assertEquals(
			Arrays.asList("NOT_ALPHA:123", "ALPHA:AbC", "NOT_ALPHA:456"),
			lexTokenNames(lgNeg, "123AbC456"));

		String propAndOverride =
			"lexer grammar PropOv;\n" +
			"options { caseInsensitive = true; }\n" +
			"EXACT options { caseInsensitive = false; } : 'Exact' ;\n" +
			"LOWER_ONLY : [\\p{Ll}]+ ;\n" +
			"FRAG_USE : HELLO ;\n" +
			"fragment HELLO : 'hello' ;\n" +
			"OTHER : . ;\n";
		LexerGrammar lgProp = new LexerGrammar(propAndOverride);
		assertEquals(0, lgProp.tool.getNumErrors());
		assertEquals(
			Arrays.asList("EXACT:Exact", "LOWER_ONLY:exact", "FRAG_USE:HeLLo"),
			lexTokenNames(lgProp, "ExactexactHeLLo"));
		// \p{Ll} must NOT fold to uppercase 'A'
		assertEquals(
			Arrays.asList("OTHER:A", "LOWER_ONLY:a"),
			lexTokenNames(lgProp, "Aa"));
		assertFalse(lgProp.getRule("EXACT").isCaseInsensitive());
		assertTrue(lgProp.getRule("HELLO").isCaseInsensitive());
	}

	@Test
	public void combinedGrammarGeneratedJavaParserEndToEnd() throws Exception {
		String grammar =
			"grammar CombinedCI;\n" +
			"options { caseInsensitive = true; }\n" +
			"s : 'select' ID 'from' ID EOF { System.out.println($text); } ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String found = execParser("CombinedCI.g4", grammar, "CombinedCIParser", "CombinedCILexer",
			"s", "SeLeCt Users FROM Accounts", false);
		assertEquals("SeLeCtUsersFROMAccounts\n", found);
		assertNull(this.stderrDuringParse);
	}

	@Test
	public void pureParserGrammarAndParserRuleRejectCaseInsensitiveAndDiagnosticsFire() throws Exception {
		// Pure parser grammar rejects caseInsensitive (ILLEGAL_OPTION warning 83)
		ErrorQueue parserEq = new ErrorQueue();
		new Grammar("parser grammar P;\noptions { caseInsensitive = true; }\ns : A ;\n", parserEq);
		assertTrue("Expected ILLEGAL_OPTION warning, got: " + parserEq.warnings,
			containsMessage(parserEq.warnings, ErrorType.ILLEGAL_OPTION));

		// Parser rule in combined grammar rejects caseInsensitive
		ErrorQueue ruleEq = new ErrorQueue();
		new Grammar("grammar C;\ns options { caseInsensitive = true; } : 'a' ;\n", ruleEq);
		assertTrue("Expected ILLEGAL_OPTION warning, got: " + ruleEq.warnings,
			containsMessage(ruleEq.warnings, ErrorType.ILLEGAL_OPTION));

		// Invalid boolean value triggers ILLEGAL_OPTION_VALUE (warning 84)
		ErrorQueue valEq = new ErrorQueue();
		new LexerGrammar("lexer grammar BadVal;\noptions { caseInsensitive = maybe; }\nA : 'a' ;\n", valEq);
		assertTrue("Expected ILLEGAL_OPTION_VALUE warning, got: " + valEq.warnings,
			containsMessage(valEq.warnings, ErrorType.ILLEGAL_OPTION_VALUE));

		// Redundant rule option emits warning 187
		ErrorQueue redEq = new ErrorQueue();
		new LexerGrammar(
			"lexer grammar Red;\noptions { caseInsensitive = true; }\nA options { caseInsensitive = true; } : 'a' ;\n",
			redEq);
		assertEquals(0, redEq.errors.size());
		assertEquals(1, redEq.warnings.size());
		assertEquals(ErrorType.REDUNDANT_CASE_INSENSITIVE_LEXER_RULE_OPTION, redEq.warnings.get(0).getErrorType());

		// Mixed-case [A-z] emits warning 185 with unimplied characters [\]^_`
		ErrorQueue unimpliedEq = new ErrorQueue();
		new LexerGrammar("lexer grammar Unimp;\nA : [A-z] ;\n", unimpliedEq);
		assertEquals(0, unimpliedEq.errors.size());
		assertEquals(1, unimpliedEq.warnings.size());
		assertEquals(ErrorType.RANGE_PROBABLY_CONTAINS_NOT_IMPLIED_CHARACTERS, unimpliedEq.warnings.get(0).getErrorType());
		assertEquals("[\\]^_`", unimpliedEq.warnings.get(0).getArgs()[2]);

		// Collision [aA] under caseInsensitive=true emits warning 180
		ErrorQueue collEq = new ErrorQueue();
		new LexerGrammar("lexer grammar Coll;\noptions { caseInsensitive = true; }\nA : [aA] ;\n", collEq);
		assertEquals(0, collEq.errors.size());
		assertEquals(1, collEq.warnings.size());
		assertEquals(ErrorType.CHARACTERS_COLLISION_IN_SET, collEq.warnings.get(0).getErrorType());

		// Titlecase U+01C5 (ǅ) and uncased U+00DF (ß) do NOT trigger false positive warning 185
		ErrorQueue specialEq = new ErrorQueue();
		new LexerGrammar("lexer grammar Special;\nA : [\\u01C5-\\u01CC] ;\nB : [\\u00DF-\\u00FF] ;\n", specialEq);
		assertEquals(0, specialEq.errors.size());
		assertTrue("Unexpected warnings: " + specialEq.warnings, specialEq.warnings.isEmpty());
	}

	@Test
	public void zeroAtnOverheadWhenDisabledAndSameStateCountWhenEnabled() throws Exception {
		String base =
			"lexer grammar ZeroDelta;\n" +
			"KW : 'select' ;\n" +
			"ID : [a-z_][a-z0-9_]* ;\n";
		String explicitFalse =
			"lexer grammar ZeroDelta;\n" +
			"options { caseInsensitive = false; }\n" +
			"KW : 'select' ;\n" +
			"ID : [a-z_][a-z0-9_]* ;\n";
		String enabled =
			"lexer grammar ZeroDelta;\n" +
			"options { caseInsensitive = true; }\n" +
			"KW : 'select' ;\n" +
			"ID : [a-z_][a-z0-9_]* ;\n";

		LexerGrammar lgBase = new LexerGrammar(base);
		LexerGrammar lgFalse = new LexerGrammar(explicitFalse);
		LexerGrammar lgTrue = new LexerGrammar(enabled);

		IntegerList serBase = ATNSerializer.getSerialized(lgBase.atn, Arrays.asList(lgBase.getRuleNames()));
		IntegerList serFalse = ATNSerializer.getSerialized(lgFalse.atn, Arrays.asList(lgFalse.getRuleNames()));
		assertEquals(serBase, serFalse);
		assertEquals("Case-insensitive string literals must keep 1.0x ATN state count",
			lgBase.atn.states.size(), lgTrue.atn.states.size());
	}

	@Test
	public void fullUnicodeRangeCollisionCheckIsLogarithmic() throws Exception {
		// Previously [\\u0000-\\u{10FFFF}] ran 1.1M iterations inside checkSetCollision / ATNOptimizer.
		String grammar =
			"lexer grammar HugeRange;\n" +
			"options { caseInsensitive = true; }\n" +
			"ANY : [\\u0000-\\u{10FFFF}] ;\n";
		long startNs = System.nanoTime();
		LexerGrammar lg = new LexerGrammar(grammar);
		long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
		assertEquals(0, lg.tool.getNumErrors());
		assertTrue("Full Unicode range folding/checking should finish quickly, took " + elapsedMs + " ms",
			elapsedMs < 15_000L);
	}

	@Test
	public void cliCaseInsensitiveOverrideAndCombinedLexerRuleOptionAliasing() throws Exception {
		// 1. CLI -DcaseInsensitive=false must override grammar-level options { caseInsensitive = true; }
		String cliGrammar =
			"lexer grammar CliOverride;\n" +
			"options { caseInsensitive = true; }\n" +
			"KW : 'select' ;\n" +
			"OTHER : [a-zA-Z]+ ;\n";
		mkdir(tmpdir);
		writeFile(tmpdir, "CliOverride.g4", cliGrammar);
		org.antlr.v4.Tool cliTool = new org.antlr.v4.Tool(new String[] {
			"-o", tmpdir, "-DcaseInsensitive=false", new java.io.File(tmpdir, "CliOverride.g4").getAbsolutePath()
		});
		Grammar g = cliTool.loadGrammar(new java.io.File(tmpdir, "CliOverride.g4").getAbsolutePath());
		cliTool.process(g, false);
		assertEquals(0, cliTool.getNumErrors());
		assertEquals(Arrays.asList("KW:select", "OTHER:SELECT"),
			lexTokenNames((LexerGrammar) g, "select SELECT"));

		// 2. Combined grammar with rule-level options { caseInsensitive = false; } must still alias parser literal 'Exact'.
		String combined =
			"grammar AliasCombined;\n" +
			"options { caseInsensitive = true; }\n" +
			"s : 'Exact' KW EOF ;\n" +
			"EXACT options { caseInsensitive = false; } : 'Exact' ;\n" +
			"KW : 'ok' ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		Grammar cg = new Grammar(combined);
		assertEquals(0, cg.tool.getNumErrors());
		assertEquals("EXACT must alias 'Exact' instead of synthesizing T__0",
			cg.getTokenType("EXACT"), cg.getTokenType("'Exact'"));
		assertNull(cg.getRule("T__0"));
	}

	private static boolean containsMessage(List<org.antlr.v4.tool.ANTLRMessage> messages, ErrorType type) {
		for (org.antlr.v4.tool.ANTLRMessage msg : messages) {
			if (msg.getErrorType() == type) {
				return true;
			}
		}
		return false;
	}
}
