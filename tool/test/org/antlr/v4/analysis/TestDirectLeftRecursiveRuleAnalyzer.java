/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.analysis;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.UnicodeEscapes;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarToken;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link DirectLeftRecursiveRuleAnalyzer},
 * {@link DirectLeftRecursiveAstMatcher}, {@link LeftRecursiveRuleAnalyzer}
 * delegation, zero-Formatter {@link CharSupport}/{@link UnicodeEscapes},
 * zero-regex {@link GrammarToken}, and {@link ATNSerializationCache#getSerializedChars}.
 */
public class TestDirectLeftRecursiveRuleAnalyzer {

	@Test
	public void testDirectAndLegacyAnalyzerProduceIdenticalRulesAndDiagnostics() throws Exception {
		String grammar =
			"grammar LrParity;\n" +
			"e returns [int v]\n" +
			"locals [int tmp]\n" +
			"options { superClass = Object; }\n" +
			"@init { $tmp = 0; }\n" +
			"  : a=e '*' b=e # Mul\n" +
			"  |<assoc=right> a=e '^' b=e # Pow\n" +
			"  |<assoc=left> a=e '+' b=e { $v = 1; } # Add\n" +
			"  | '-' e # Neg\n" +
			"  | x+=e '++' # Inc\n" +
			"  | '(' e ')' # Par\n" +
			"  | INT # Int\n" +
			"  ;\n" +
			"catch [Exception ex] { }\n" +
			"finally { }\n" +
			"INT : [0-9]+ ;\n";

		Tool directTool = new Tool();
		GrammarRootAST directRoot = directTool.parseGrammarFromString(grammar);
		GrammarAST directRule = findRuleAst(directRoot, "e");
		directRule.g = new Grammar(directTool, directRoot);
		DirectLeftRecursiveRuleAnalyzer direct =
			new DirectLeftRecursiveRuleAnalyzer(directRule, directTool, "e");
		assertTrue(DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(directRule, "e"));
		assertTrue(LeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(directRule, "e"));
		assertTrue(direct.analyzeRule(directRule));

		Tool legacyTool = new Tool();
		GrammarRootAST legacyRoot = legacyTool.parseGrammarFromString(grammar);
		GrammarAST legacyRule = findRuleAst(legacyRoot, "e");
		legacyRule.g = new Grammar(legacyTool, legacyRoot);
		LeftRecursiveRuleAnalyzer legacy =
			new LeftRecursiveRuleAnalyzer(legacyRule, legacyTool, "e", "Java", true);
		assertTrue(legacy.rec_rule());

		assertEquals(legacy.getArtificialOpPrecRule(), direct.renderJavaArtificialOpPrecRule());
		assertEquals(legacy.binaryAlts.size(), direct.binaryAlts.size());
		assertEquals(legacy.suffixAlts.size(), direct.suffixAlts.size());
		assertEquals(legacy.prefixAndOtherAlts.size(), direct.prefixAndOtherAlts.size());
		assertEquals(legacy.leftRecursiveRuleRefLabels.size(), direct.leftRecursiveRuleRefLabels.size());
		assertEquals(LeftRecursiveRuleAnalyzer.ASSOC.right, legacy.altAssociativity.get(2));
		assertEquals(LeftRecursiveRuleAnalyzer.ASSOC.left, legacy.altAssociativity.get(1));
		assertEquals(legacy.precedence(2), legacy.nextPrecedence(2));
		assertEquals(legacy.precedence(1) + 1, legacy.nextPrecedence(1));
		assertTrue(legacy.toString().contains("binaryAlts="));
		assertEquals("", legacy.text(null));

		// DR2: Empty options {} on left-recursive rule matches LeftRecursiveRuleWalker across all targets
		String emptyOptLr = "grammar EmptyOptLr;\ne options {} : e '+' e | INT ;\nINT : [0-9]+ ;\n";
		Tool optTool = new Tool();
		GrammarRootAST optRoot = optTool.parseGrammarFromString(emptyOptLr);
		Grammar optG = optTool.createGrammar(optRoot);
		optTool.process(optG, false);
		assertEquals(0, optTool.getNumErrors());
		GrammarAST optRule = findRuleAst(optTool.parseGrammarFromString(emptyOptLr), "e");
		optRule.g = new Grammar(optTool, optRoot);
		DirectLeftRecursiveRuleAnalyzer optDirect = new DirectLeftRecursiveRuleAnalyzer(optRule, optTool, "e");
		assertTrue("Empty options {} must be accepted by DirectLeftRecursiveRuleAnalyzer", optDirect.analyzeRule(optRule));

		// §2: Shared static ST4 render path handles non-Java/ST-debug, tool==null, and legacy ternaryAlts safely
		// ST4's AutoIndentWriter emits System.lineSeparator() ("\r\n" on Windows), whereas
		// renderJavaArtificialOpPrecRule() emits deterministic '\n'; normalize CRLF before exact parity comparison.
		String stRendered = LeftRecursiveRuleAnalyzer.renderArtificialOpPrecRule(optDirect, "Java");
		assertEquals(optDirect.renderJavaArtificialOpPrecRule(), stRendered.replace("\r\n", "\n"));
		DirectLeftRecursiveRuleAnalyzer nullToolDirect = new DirectLeftRecursiveRuleAnalyzer(optRule, null, "e");
		assertTrue(nullToolDirect.analyzeRule(optRule));
		assertEquals(optDirect.renderJavaArtificialOpPrecRule(),
			LeftRecursiveRuleAnalyzer.renderArtificialOpPrecRule(nullToolDirect, "Java").replace("\r\n", "\n"));
		assertEquals(optDirect.renderJavaArtificialOpPrecRule(), nullToolDirect.renderJavaArtificialOpPrecRule());

		LeftRecursiveRuleAnalyzer legacyAnalyzer = new LeftRecursiveRuleAnalyzer(optRule, optTool, "e", "Java");
		legacyAnalyzer.rec_rule();
		AltAST ternAlt = (AltAST) ((GrammarAST) optRule.getFirstChildWithType(ANTLRParser.BLOCK)).getChild(0);
		legacyAnalyzer.ternaryAlts.put(99, new LeftRecursiveRuleAltInfo(99, "'?' e ':' e", null, null, false, ternAlt));
		String legacyWithTernary = legacyAnalyzer.getArtificialOpPrecRule();
		assertTrue("Legacy ternaryAlts field must still be rendered by getArtificialOpPrecRule()",
			legacyWithTernary.contains("'?' e ':' e"));

		// §2: LeftRecursiveRuleTransformer classifies via DirectLeftRecursiveRuleAnalyzer even when ST debug is active
		boolean prevVerbose = org.stringtemplate.v4.STGroup.verbose;
		try {
			org.stringtemplate.v4.STGroup.verbose = true;
			Tool dbgTool = new Tool();
			GrammarRootAST dbgRoot = dbgTool.parseGrammarFromString(emptyOptLr);
			Grammar dbgG = dbgTool.createGrammar(dbgRoot);
			dbgTool.process(dbgG, false);
			assertEquals(0, dbgTool.getNumErrors());
		}
		finally {
			org.stringtemplate.v4.STGroup.verbose = prevVerbose;
		}
	}

	@Test
	public void testInvalidAssocAndNonConformingRuleShapes() {
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString(
			"grammar BadAssoc;\n" +
			"e :<assoc=bogus> e '+' e | INT ;\n" +
			"INT : [0-9]+ ;\n");
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		assertTrue(tool.errMgr.errorTypes.contains(ErrorType.ILLEGAL_OPTION_VALUE));

		// Mixed associativity internal error on same alt index
		GrammarAST ruleAst = findRuleAst(root, "e");
		DirectLeftRecursiveRuleAnalyzer direct = new DirectLeftRecursiveRuleAnalyzer(ruleAst, tool, "e");
		GrammarAST blk = (GrammarAST) ruleAst.getFirstChildWithType(ANTLRParser.BLOCK);
		AltAST alt1 = (AltAST) blk.getChild(0);
		direct.setAltAssoc(alt1, 1);
		alt1.setOption("assoc", new GrammarAST(new CommonToken(ANTLRParser.ID, "right")));
		direct.setAltAssoc(alt1, 1);
		assertTrue(tool.errMgr.errorTypes.contains(ErrorType.INTERNAL_ERROR));

		// Non-conforming shapes rejected cleanly by DirectLeftRecursiveAstMatcher
		assertFalse(DirectLeftRecursiveRuleAnalyzer.hasImmediateRecursiveRuleRefs(null, "e"));
		assertFalse(DirectLeftRecursiveAstMatcher.isRuleModifier(null));
		assertFalse(DirectLeftRecursiveAstMatcher.isRecurse(null, "e"));
		assertFalse(DirectLeftRecursiveAstMatcher.isElementOptions(null));
		assertFalse(DirectLeftRecursiveAstMatcher.isEpsilonElement(null));
		assertFalse(DirectLeftRecursiveAstMatcher.isElement(null));
		assertFalse(direct.analyzeRule(null));

		// Rule with invalid child/empty block
		RuleAST badRule = new RuleAST(ANTLRParser.RULE);
		badRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "e")));
		badRule.addChild(new BlockAST(ANTLRParser.BLOCK));
		assertFalse(direct.analyzeRule(badRule));

		// Exercise synthesized AST rendering path (tokenStartIndex < 0)
		AltAST synthAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		OptionalBlockAST q = new OptionalBlockAST(
			ANTLRParser.OPTIONAL,
			new CommonToken(ANTLRParser.OPTIONAL, "?"),
			new CommonToken(ANTLRParser.QUESTION, "?"));
		BlockAST qb = new BlockAST(ANTLRParser.BLOCK);
		AltAST qa = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		RuleRefAST rr = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"));
		rr.setOption("p", new GrammarAST(new CommonToken(ANTLRParser.INT, "2")));
		qa.addChild(rr);
		qb.addChild(qa);
		q.addChild(qb);
		synthAlt.addChild(q);
		String rendered = direct.text(synthAlt);
		assertTrue("Expected synthesized optional non-greedy rule ref, got: " + rendered,
			rendered.contains("sub<p=2>") && rendered.contains("??"));
	}

	@Test
	public void testCharSupportUnicodeEscapesGrammarTokenAndAtnCacheChars() {
		// CharSupport parity with String.format across all ranges
		assertEquals("'<INVALID>'", CharSupport.getANTLRCharLiteralForChar(-1));
		assertEquals("'\\n'", CharSupport.getANTLRCharLiteralForChar('\n'));
		assertEquals("'\\r'", CharSupport.getANTLRCharLiteralForChar('\r'));
		assertEquals("'\\t'", CharSupport.getANTLRCharLiteralForChar('\t'));
		assertEquals("'\\\\'", CharSupport.getANTLRCharLiteralForChar('\\'));
		assertEquals("'\\''", CharSupport.getANTLRCharLiteralForChar('\''));
		assertEquals("'A'", CharSupport.getANTLRCharLiteralForChar('A'));
		assertEquals("' '", CharSupport.getANTLRCharLiteralForChar(0x20));
		assertEquals("'~'", CharSupport.getANTLRCharLiteralForChar(0x7E));
		assertEquals("'\\u0000'", CharSupport.getANTLRCharLiteralForChar(0x00));
		assertEquals("'\\u001F'", CharSupport.getANTLRCharLiteralForChar(0x1F));
		assertEquals("'\\u007F'", CharSupport.getANTLRCharLiteralForChar(0x7F));
		assertEquals("'\\u00A0'", CharSupport.getANTLRCharLiteralForChar(0xA0));
		assertEquals("'\\uFFFF'", CharSupport.getANTLRCharLiteralForChar(0xFFFF));
		assertEquals("'\\u{01F600}'", CharSupport.getANTLRCharLiteralForChar(0x1F600));
		assertEquals("'\\u{1234567}'", CharSupport.getANTLRCharLiteralForChar(0x1234567));

		// UnicodeEscapes parity across BMP, supplementary, and > 0xFFFF
		StringBuilder sb = new StringBuilder();
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(0x0041, sb);
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(0x1F600, sb);
		UnicodeEscapes.appendJavaStyleEscapedCodePoint(0x200000, sb);
		assertEquals("\\u0041\\uD83D\\uDE00\\u200000", sb.toString());

		// GrammarToken.toString zero-regex escaping
		GrammarToken tok = new GrammarToken(null, new CommonToken(1, "a\nb\rc\td"));
		tok.setChannel(2);
		String ts = tok.toString();
		assertTrue(ts.contains("='a\\nb\\rc\\td'"));
		assertTrue(ts.contains(",channel=2"));
		GrammarToken plain = new GrammarToken(null, new CommonToken(1, "plain"));
		assertTrue(plain.toString().contains("='plain'"));
		GrammarToken noText = new GrammarToken(null, new CommonToken(1, null));
		assertTrue(noText.toString().contains("='<no text>'"));

		// ATNSerializationCache.getSerializedChars defensive copy & bit-identity
		Tool tool = new Tool();
		GrammarRootAST root = tool.parseGrammarFromString("grammar CacheG;\nr : 'a' 'b' EOF ;\n");
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		List<String> ruleNames = Arrays.asList(g.getRuleNames());
		char[] expected = ATNSerializer.getSerializedAsChars(g.atn, ruleNames);
		char[] first = ATNSerializationCache.getSerializedChars(g, g.atn, ruleNames);
		char[] second = ATNSerializationCache.getSerializedChars(g, g.atn, ruleNames);
		assertArrayEquals(expected, first);
		assertNotSame(first, second);
		first[0] = (char) (first[0] ^ 0xFFFF);
		assertArrayEquals(expected, ATNSerializationCache.getSerializedChars(g, g.atn, ruleNames));
		assertArrayEquals(ATNSerializer.getSerializedAsChars(g.atn, Collections.<String>emptyList()),
			ATNSerializationCache.getSerializedChars(null, g.atn, Collections.<String>emptyList()));
	}

	private static GrammarAST findRuleAst(GrammarRootAST root, String name) {
		GrammarAST rules = (GrammarAST) root.getFirstChildWithType(ANTLRParser.RULES);
		for (int i = 0; i < rules.getChildCount(); i++) {
			GrammarAST r = (GrammarAST) rules.getChild(i);
			if (name.equals(r.getChild(0).getText())) {
				return r;
			}
		}
		throw new AssertionError("Rule not found: " + name);
	}
}
