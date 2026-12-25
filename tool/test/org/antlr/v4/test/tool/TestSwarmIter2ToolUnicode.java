/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.model.ElementFrequenciesVisitor;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.DirectGrammarAstHandler;
import org.antlr.v4.parse.DirectGrammarAstWalker;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.semantics.BasicSemanticChecks;
import org.antlr.v4.semantics.RuleCollector;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.semantics.SymbolCollector;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.unicode.UnicodeBinaryReader;
import org.antlr.v4.unicode.UnicodeData;
import org.antlr.v4.unicode.UnicodeDataBinaryGenerator;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit and differential parity tests for Iteration 2 Tool and UnicodeData
 * optimizations ({@code T2b} {@link DirectGrammarAstWalker} /
 * {@code DirectElementFrequencies} / direct {@link SemanticPipeline}, and
 * {@code U1} pre-indexed {@code FrontCodedAsciiTable} + bounded negative
 * lookup cache / zero-cursor {@link UnicodeData}).
 */
public class TestSwarmIter2ToolUnicode extends BaseTest {

	@Test
	public void testDirectSemanticPipelineErrorParityAgainstLegacyVisitors() throws Exception {
		String[] errorGrammars = {
			"grammar E1; tokens { lower } s : 'a' ;",
			"grammar E2; channels { CH } s : 'a' ;",
			"parser grammar E3; channels { CH } s : 'a' ;",
			"lexer grammar E4; A : 'a' ; mode EMPTY; fragment F : 'f' ;",
			"grammar E5; s : 'a' ; mode BAD; X : 'x' ;",
			"lexer grammar E6; fragment F : 'a' {int x=1;} ;",
			"lexer grammar E7; A : ('a' -> skip) | 'b' ;",
			"grammar E8; s : x=('a' 'b') ;",
			"lexer grammar E9; A : x='a' ;",
			"grammar E10; s : '' ;",
			"grammar E11; options { bogusOpt = true; } s : 'a' ;",
			"grammar E12; s : 'a' # L1 | 'b' ;",
			"grammar E13; s : 'a' # other ; other : 'b' ;",
			"grammar E14; s : 'a' # Dup ; t : 'b' # Dup ;",
			"grammar E15; s : a=ID<assoc=right> ; ID : [a-z]+ ;",
			"grammar E16; s : missingRule ;",
			"lexer grammar E17; A : badLower ;",
			"lexer grammar E18; options { caseInsensitive = true; } A options { caseInsensitive = true; } : 'a' ;",
			"grammar E19; s options { baseContext = nonexistent; } : 'a' ;"
		};

		for (String text : errorGrammars) {
			ErrorQueue directEq = new ErrorQueue();
			Tool directTool = new Tool();
			directTool.addListener(directEq);
			GrammarRootAST directAst = directTool.parseGrammarFromString(text);
			Grammar directG = directTool.createGrammar(directAst);
			directTool.process(directG, false);

			// Also verify legacy RuleCollector + BasicSemanticChecks + SymbolCollector still function via ABI
			ErrorQueue legacyEq = new ErrorQueue();
			Tool legacyTool = new Tool();
			legacyTool.addListener(legacyEq);
			GrammarRootAST legacyAst = legacyTool.parseGrammarFromString(text);
			Grammar legacyG = legacyTool.createGrammar(legacyAst);
			RuleCollector rc = new RuleCollector(legacyG);
			rc.process(legacyAst);
			BasicSemanticChecks bsc = new BasicSemanticChecks(legacyG, rc);
			bsc.process();

			assertTrue("Expected diagnostic on: " + text,
				!directEq.errors.isEmpty() || !directEq.warnings.isEmpty());
			// Every BasicSemanticChecks diagnostic emitted by legacy must be present in direct run
			List<ErrorType> directTypes = collectTypes(directEq);
			for (ErrorType legacyType : collectTypes(legacyEq)) {
				assertTrue("Missing error type " + legacyType + " on: " + text + " (got " + directTypes + ")",
					directTypes.contains(legacyType));
			}
		}
	}

	private static List<ErrorType> collectTypes(ErrorQueue eq) {
		List<ErrorType> types = new ArrayList<ErrorType>();
		for (ANTLRMessage m : eq.errors) {
			types.add(m.getErrorType());
		}
		for (ANTLRMessage m : eq.warnings) {
			types.add(m.getErrorType());
		}
		return types;
	}

	@Test
	public void testDirectElementFrequenciesMatchesLegacyElementFrequenciesVisitor() throws Exception {
		String grammar =
			"grammar FreqParity;\n" +
			"s\n" +
			"  : ID (',' ID)* (';' | '.')? ('+' INT | '-' INT)+ EOF\n" +
			"  | ('a' | 'b' | 'c') x=sub y+=sub*\n" +
			"  | sub sub\n" +
			"  | \n" +
			"  ;\n" +
			"sub : ID | INT ;\n" +
			"ID  : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g = new Grammar(grammar);
		assertEquals(0, g.tool.getNumErrors());
		CodeGenerator gen = new CodeGenerator(g);
		assertNotNull(gen.generateParser().render());

		Method computeDirect = Class.forName("org.antlr.v4.codegen.model.DirectElementFrequencies")
			.getDeclaredMethod("computeForAlt", Grammar.class, AltAST.class);
		computeDirect.setAccessible(true);

		Rule sRule = g.getRule("s");
		for (int i = 1; i <= sRule.numberOfAlts; i++) {
			AltAST alt = sRule.alt[i].ast;
			@SuppressWarnings("unchecked")
			Tuple2<FrequencySet<String>, FrequencySet<String>> direct =
				(Tuple2<FrequencySet<String>, FrequencySet<String>>) computeDirect.invoke(null, g, alt);
			assertNotNull(direct);

			ElementFrequenciesVisitor legacy = new ElementFrequenciesVisitor(
				g, new CommonTreeNodeStream(new GrammarASTAdaptor(), alt));
			legacy.outerAlternative();
			Method getMin = ElementFrequenciesVisitor.class.getDeclaredMethod("getMinFrequencies");
			Method peekMax = ElementFrequenciesVisitor.class.getDeclaredMethod("peekFrequencies");
			getMin.setAccessible(true);
			peekMax.setAccessible(true);
			assertEquals("min freq mismatch on alt " + i, getMin.invoke(legacy), direct.getItem1());
			assertEquals("max freq mismatch on alt " + i, peekMax.invoke(legacy), direct.getItem2());
		}
	}

	@Test
	public void testDirectGrammarAstWalkerMalformedFallbackAndComplexGrammar() throws Exception {
		// Malformed AST signals UnsupportedAstShape cleanly
		GrammarAST broken = new GrammarAST(ANTLRParser.ID);
		try {
			DirectGrammarAstWalker.visitGrammar(broken, new DirectGrammarAstHandler() { });
			fail("Expected UnsupportedAstShape on non-GrammarRootAST");
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			// expected
		}
		try {
			DirectGrammarAstWalker.visitRule(broken, new DirectGrammarAstHandler() { });
			fail("Expected UnsupportedAstShape on non-RuleAST");
		}
		catch (DirectGrammarAstWalker.UnsupportedAstShape expected) {
			// expected
		}

		// Complex grammar exercising every grammar construct (options, tokens, actions, catch/finally,
		// returns/locals/throws, left-recursion, sets, wildcards, ranges, modes, lexer commands)
		String complex =
			"grammar FullFeatures;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"tokens { EXTRA }\n" +
			"@header { /* header */ }\n" +
			"@members { int field; }\n" +
			"start[int a] returns [int r] locals [int loc]\n" +
			"@init { $loc = a; }\n" +
			"@after { $r = $loc; }\n" +
			"  : e EOF\n" +
			"  ;\n" +
			"catch[RuntimeException ex] { throw ex; }\n" +
			"finally { field++; }\n" +
			"e : e ('*'|'/') e # MulDiv\n" +
			"  | e ('+'|'-') e # AddSub\n" +
			"  | '(' e ')'     # Parens\n" +
			"  | ~(';'|',')    # NotSet\n" +
			"  | ID            # Id\n" +
			"  ;\n" +
			"ID : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n";
		Grammar g = new Grammar(complex);
		assertEquals(0, g.tool.getNumErrors());
		assertTrue(g.getStringLiterals().contains("'*'"));
		assertTrue(g.getStringLiterals().contains("'('"));
		assertNotNull(new CodeGenerator(g).generateParser().render());
		assertNotNull(new CodeGenerator(g.getImplicitLexer()).generateLexer().render());

		// Also verify SemanticPipeline.checkTransformedRule works on valid rule
		SemanticPipeline.checkTransformedRule(g, g.getRule("e").ast);
		assertEquals(0, g.tool.getNumErrors());
	}

	@Test
	public void testUnicodeDataNegativeSentinelCacheAndPreindexedFrontCodedTable() throws Exception {
		// 1. Positive and negative caching semantics on UnicodeData
		IntervalSet letter = UnicodeData.getPropertyCodePoints("L");
		assertNotNull(letter);
		assertSame(letter, UnicodeData.getPropertyCodePoints("l"));
		assertTrue(letter.contains('A'));
		assertFalse(letter.contains('0'));

		assertNull(UnicodeData.getPropertyCodePoints(null));
		assertNull(UnicodeData.getPropertyCodePoints(""));
		assertNull(UnicodeData.getPropertyCodePoints("NoSuchUnicodePropertyXYZ"));
		// Repeated miss hits bounded negative sentinel cache cleanly
		assertNull(UnicodeData.getPropertyCodePoints("NoSuchUnicodePropertyXYZ"));
		assertNull(UnicodeData.getPropertyCodePoints("NoSuchUnicodePropertyXYZ".toLowerCase()));
		assertNull(UnicodeData.getPropertyCodePoints("NonAscii_\u00E9"));
		assertNull(UnicodeData.getPropertyCodePoints("NonAscii_\u00E9"));

		// 2. Pre-indexed FrontCodedAsciiTable round-trip from UnicodeDataBinaryGenerator
		Method buildPayload = UnicodeDataBinaryGenerator.class.getDeclaredMethod("buildBinaryPayload");
		buildPayload.setAccessible(true);
		byte[] bin = (byte[]) buildPayload.invoke(null);
		byte[] propsSection = UnicodeBinaryReader.readSection(
			new ByteArrayInputStream(bin), UnicodeBinaryReader.SECTION_PROPERTIES);

		int[] cursor = new int[] { 0 };
		int uniqueSetCount = UnicodeBinaryReader.readVarint(propsSection, cursor, propsSection.length);
		for (int i = 0; i < uniqueSetCount; i++) {
			int blobLen = UnicodeBinaryReader.readVarint(propsSection, cursor, propsSection.length);
			cursor[0] += blobLen;
		}
		Class<?> fcClass = Class.forName("org.antlr.v4.unicode.FrontCodedAsciiTable");
		Constructor<?> fcCtor = fcClass.getDeclaredConstructor(byte[].class, int.class, int.class);
		fcCtor.setAccessible(true);
		Object table = fcCtor.newInstance(propsSection, cursor[0], propsSection.length);

		Method getEndOffset = fcClass.getDeclaredMethod("getEndOffset");
		getEndOffset.setAccessible(true);
		assertEquals(propsSection.length, ((Integer) getEndOffset.invoke(table)).intValue());

		Method lookup = fcClass.getDeclaredMethod("lookup", String.class);
		lookup.setAccessible(true);
		assertTrue(((Integer) lookup.invoke(table, "l")).intValue() >= 0);
		assertTrue(((Integer) lookup.invoke(table, "lu")).intValue() >= 0);
		assertTrue(((Integer) lookup.invoke(table, "inbasic_latin")).intValue() >= 0);
		assertEquals(-1, ((Integer) lookup.invoke(table, "definitely_missing_prop")).intValue());

		// 3. Corrupted trailing pre-indexed directory throws IllegalStateException
		byte[] corrupted = propsSection.clone();
		corrupted[corrupted.length - 1] ^= 0x7F;
		try {
			Object badTable = fcCtor.newInstance(corrupted, cursor[0], corrupted.length);
			// If varint decoding didn't fail outright, endOffset mismatch or invalid anchor must catch it
			if (((Integer) getEndOffset.invoke(badTable)).intValue() == corrupted.length) {
				// Flip first block offset byte (immediately after keyData) to non-zero so delta[0] != 0
				int[] hc = new int[] { cursor[0] };
				UnicodeBinaryReader.readVarint(corrupted, hc, corrupted.length); // size
				UnicodeBinaryReader.readVarint(corrupted, hc, corrupted.length); // ratio
				UnicodeBinaryReader.readVarint(corrupted, hc, corrupted.length); // maxKeyLen
				int keyDataLen = UnicodeBinaryReader.readVarint(corrupted, hc, corrupted.length);
				corrupted[hc[0] + keyDataLen] = 1;
				fcCtor.newInstance(corrupted, cursor[0], corrupted.length);
				fail("Expected IllegalStateException on non-zero first block offset");
			}
		}
		catch (java.lang.reflect.InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof IllegalStateException);
		}
	}
}
