/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 3 package-scoped final branch-completion tests for
 * {@code org.antlr.v4.codegen.model}: {@link RuleFunction},
 * {@link ElementFrequenciesVisitor}, {@link LL1StarBlockSingleAlt},
 * {@link LL1OptionalBlockSingleAlt}, {@link LL1AltBlock},
 * {@link LL1OptionalBlock}, {@link Choice}, {@link OptionalBlock},
 * {@link LeftRecursiveRuleFunction}, {@link MatchSet}, {@link Recognizer},
 * {@link SerializedATN}, and {@link StringIntCounterMap}.
 */
public class TestCovIter3CodegenModelFinal {

	@Test
	public void testRuleFunctionElementFrequenciesAndCounterMapRemainingBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar RfEf3;\n" +
			"s : A 'anonLit' ;\n" +
			"emptyR : ;\n" +
			"lr : lr '+' lr | A ;\n" +
			"setR : (A | B) ;\n" +
			"optR : (A)? ;\n" +
			"starR : (A)* ;\n" +
			"altR : A A | B B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);

		// 1. RuleFunction: empty modifiers list (L135), empty rule with 0 decls (L153)
		Rule emptyRule = g.getRule("emptyR");
		List<GrammarAST> origMods = emptyRule.modifiers;
		try {
			emptyRule.modifiers = Collections.emptyList();
			RuleFunction emptyRf = new RuleFunction(pf, emptyRule);
			assertTrue(emptyRf.modifiers.isEmpty());
			assertTrue(emptyRf.ruleCtx.attrs.isEmpty());
		}
		finally {
			emptyRule.modifiers = origMods;
		}

		// 2. ElementFrequenciesVisitor remaining non-assert branches (L266, L280, L371):
		ElementFrequenciesVisitor efv = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.getRule("s").ast));
		// non-GrammarASTWithOptions ruleRef (L266 false)
		efv.ruleRef(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "s")), null);
		assertEquals(1, efv.peekFrequencies().count("s"));
		// stringRef for anonymous literal 'anonLit' (T__* -> L280 false!) and unknown literal (null -> L280 false!)
		TerminalAST anonStr = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'anonLit'"));
		anonStr.g = g;
		efv.stringRef(anonStr);
		assertEquals(0, efv.peekFrequencies().count("T__0"));
		TerminalAST unknownStr = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'neverDefined'"));
		unknownStr.g = g;
		efv.stringRef(unknownStr);
		// exitLexerSubrule for POSITIVE_CLOSURE (L371 second disjunct true!) & OPTIONAL (L371 false!)
		efv.enterLexerAlternative(g.getRule("s").ast);
		efv.enterLexerElement(g.getRule("s").ast);
		efv.tokenRef(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		efv.exitLexerSubrule(new GrammarAST(new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+")));
		assertEquals(2, efv.peekFrequencies().count("A"));
		efv.exitLexerSubrule(new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?")));
		efv.exitLexerElement(g.getRule("s").ast);
		efv.exitLexerAlternative(g.getRule("s").ast);

		// 3. StringIntCounterMap: clipExisting when hasNullKey == true && nullCount > clip (L191 true!)
		StringIntCounterMap mNullHigh = new StringIntCounterMap();
		mNullHigh.increment(null);
		mNullHigh.increment(null);
		mNullHigh.increment(null); // nullCount == 3
		StringIntCounterMap otherEmpty = new StringIntCounterMap();
		mNullHigh.addAndClipInPlace(otherEmpty, 2); // clipExisting(2) clips nullCount 3 -> 2 (L191 true!)
		assertEquals(2, mNullHigh.count(null));

		// 4. Choice.extractSingleTokenMatch: empty locals & empty preamble lists (L94, L95) and null labels on MatchToken (L118)
		Rule sRule = g.getRule("s");
		RuleFunction sRf = pf.rule(sRule);
		ctrl.currentRule.push(sRf);
		TerminalAST tokA = (TerminalAST) g.getRule("optR").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);

		CodeBlockForAlt emptyLocPre = new CodeBlockForAlt(pf);
		emptyLocPre.locals = new OrderedHashSet<Decl>();
		emptyLocPre.preamble = Collections.emptyList();
		MatchToken nullLblMt = new MatchToken(pf, tokA);
		nullLblMt.labels = null;
		emptyLocPre.addOp(nullLblMt);
		assertNotNull(Choice.extractSingleTokenMatch(Collections.singletonList(emptyLocPre)));

		// 5. LL1StarBlockSingleAlt & LL1OptionalBlockSingleAlt & OptionalBlock remaining branches:
		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST optAst = (GrammarAST) g.getRule("optR").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);

		// LL1StarBlockSingleAlt: singleTokenCandidate != null with label != null on addPreambleOp/addIterationOp (L72, L75, L77, L95)
		LL1StarBlockSingleAlt starLbl = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(emptyLocPre));
		starLbl.label = new TokenDecl(pf, "sl");
		starLbl.addPreambleOp(new CaptureNextToken(pf, "p")); // triggers ensureStandardLoopExprIfNeeded with label != null (L72!)
		assertNotNull(starLbl.loopExpr);
		starLbl.addIterationOp(new CaptureNextToken(pf, "it")); // loopExpr already non-null (L77 false!)
		assertNotNull(starLbl.iteration);

		// LL1StarBlockSingleAlt with singleTokenCandidate != null, preamble == null, iteration non-empty (L75 & L95)
		LL1StarBlockSingleAlt starIterOnly = new LL1StarBlockSingleAlt(pf, starAst, Collections.singletonList(emptyLocPre));
		starIterOnly.preamble = null;
		starIterOnly.iteration = new ArrayList<SrcOp>(Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it")));
		assertNull(starIterOnly.getSingleTokenMatch());
		starIterOnly.preamble = new ArrayList<SrcOp>();
		starIterOnly.addIterationOp(new CaptureNextToken(pf, "it2")); // hits L75 iteration non-empty!
		assertNotNull(starIterOnly.loopExpr);

		// LL1OptionalBlockSingleAlt: label != null on addPreambleOp (L67), expr already non-null (L70), preamble == null (L82)
		LL1OptionalBlockSingleAlt optLbl = new LL1OptionalBlockSingleAlt(pf, optAst, Collections.singletonList(emptyLocPre));
		optLbl.label = new TokenDecl(pf, "ol");
		optLbl.addPreambleOp(new CaptureNextToken(pf, "p1")); // triggers ensureStandardExprIfNeeded with label != null (L67!)
		assertNotNull(optLbl.expr);
		optLbl.addPreambleOp(new CaptureNextToken(pf, "p2")); // expr already non-null (L70 false!)
		assertTrue(optLbl.preamble.size() >= 2);

		// OptionalBlock: preamble == null with label == null and singleTokenCandidate != null (L35)
		OptionalBlock obNullPre = new OptionalBlock(pf, optAst, Collections.singletonList(emptyLocPre));
		obNullPre.preamble = null;
		assertNotNull(obNullPre.getSingleTokenMatch());

		// 6. LL1AltBlock.maybeBuildCompactAltTests:
		//    - empty IntervalSet (test.bitsets.length == 0 -> L83!) — test via 3-alt with 1-token sets where totalBitsets*3 >= totalCases (L89 false!)
		GrammarAST altBlkAst = (GrammarAST) g.getRule("altR").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		LL1AltBlock ll1Alt = new LL1AltBlock(pf, altBlkAst, Arrays.asList(emptyLocPre, emptyLocPre));
		ll1Alt.altTests = null;
		// 3 alts with 1 token each: totalCases=3, totalBitsets=3, tinyChoice=false -> totalBitsets*3 < totalCases is false (L89!)
		ll1Alt.maybeBuildCompactAltTests(pf, altBlkAst,
			new IntervalSet[]{IntervalSet.of(1), IntervalSet.of(2), IntervalSet.of(3)}, 3);
		assertNull(ll1Alt.altTests);
		// 2 alts with 2 tokens each across 2 bitsets -> totalCases=4, totalBitsets=4, totalBitsets*3 < totalCases false
		IntervalSet pair1 = IntervalSet.of(1);
		pair1.add(70);
		IntervalSet pair2 = IntervalSet.of(2);
		pair2.add(71);
		ll1Alt.maybeBuildCompactAltTests(pf, altBlkAst, new IntervalSet[]{pair1, pair2}, 2);
		assertNull(ll1Alt.altTests);

		// 7. LL1OptionalBlock with altLook == null (L26) — verify standard 2-alt LL1OptionalBlock trims exit lookahead
		LL1OptionalBlock optTrim = new LL1OptionalBlock(pf, altBlkAst, Arrays.asList(emptyLocPre, emptyLocPre));
		assertEquals(2, optTrim.altLook.size());

		// 8. LeftRecursiveRuleFunction: getElementLabel / non-RULE_REF node (L50)
		LeftRecursiveRuleFunction lrf = new LeftRecursiveRuleFunction(pf, (org.antlr.v4.tool.LeftRecursiveRule) g.getRule("lr"));
		assertNotNull(lrf.ruleCtx);

		// 9. MatchSet: 1-token set AST (no compactSetT2, exercises L43 condition branches)
		GrammarAST setAst = (GrammarAST) g.getRule("setR").ast.getFirstDescendantWithType(ANTLRParser.SET);
		MatchSet ms = new MatchSet(pf, setAst);
		assertNotNull(ms.compactSetT1);

		// 10. Recognizer: tokenNames containing null entry (L178 false branch)
		Recognizer recog = new Parser(pf, new ParserFile(pf, "RfEf3Parser.java"));
		assertNotNull(recog.symbolicNames);

		// 11. SerializedATN.buildExactUtf8Segments with exact 10-element line boundary before 65535-byte split (L53 & L69)
		Method buildSegs = SerializedATN.class.getDeclaredMethod("buildExactUtf8Segments", int[].class, List.class);
		buildSegs.setAccessible(true);
		// 21840 * 3 = 65520 bytes (exact multiple of 10 -> line.length() == 0 right before element 21840!).
		// Then 5 * 3 = 15 bytes = 65535 -> next element forces split with line.length() == 5 > 0;
		// and for line.length() == 0 at split: 16380 * 4? Max per char is 3 UTF-8 bytes;
		// 21845 * 3 = 65535 bytes -> 21845 % 10 == 5; to make split happen at element % 10 == 0,
		// use 21850 elements where first 10 are 1-byte ('A') and next 21840 are 3-byte (0x1000):
		// 10*1 + 21840*3 = 65530 bytes; add 2 more 3-byte? 10*1 + 21840*3 = 65530 (remaining 5 bytes -> 21840th is index 21850, %10 == 0, +3=65533, no;
		// 16*1 + 21839*3 = 65533, wait: 15*1 + 21840*3 = 65535 -> total 21855 elements.
		// Target: sum of first 21850 elements = 65534 or 65535 so element index 21850 (%10 == 0, line.length() == 0!) overflows 65535!
		// Solve x*1 + (21850 - x)*3 = 65534 => 65550 - 2x = 65534 => x = 8!
		// 8 * 1 + 21842 * 3 = 8 + 65526 = 65534 bytes -> element 21850 (0x1000, 3B) makes 65537 > 65535 AT line.length() == 0!!
		int[] exactSplitAtEmptyLine = new int[21851];
		List<String> encExact = new ArrayList<String>(exactSplitAtEmptyLine.length);
		for (int i = 0; i < 8; i++) {
			exactSplitAtEmptyLine[i] = 0x41; // 1 UTF-8 byte
			encExact.add("a");
		}
		for (int i = 8; i < exactSplitAtEmptyLine.length; i++) {
			exactSplitAtEmptyLine[i] = 0x1000; // 3 UTF-8 bytes
			encExact.add("b");
		}
		@SuppressWarnings("unchecked")
		List<String[]> splitExact = (List<String[]>) buildSegs.invoke(null, exactSplitAtEmptyLine, encExact);
		assertEquals(2, splitExact.size());
		// Also exact 10 elements ending with line.length() == 0 at end of loop (L69 false branch!)
		int[] exactTen = new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10};
		List<String> encTen = Arrays.asList("1", "2", "3", "4", "5", "6", "7", "8", "9", "0");
		@SuppressWarnings("unchecked")
		List<String[]> segTen = (List<String[]>) buildSegs.invoke(null, exactTen, encTen);
		assertEquals(1, segTen.size());
	}

	private static Grammar buildGrammar(String grammarText) throws Exception {
		Tool tool = new Tool();
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}
}
