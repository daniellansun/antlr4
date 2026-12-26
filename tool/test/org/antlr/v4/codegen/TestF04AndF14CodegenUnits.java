/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.HugeRuleArmScanner.ArmCandidate;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Package-private unit and branch-coverage tests for {@code F04-HUGE}
 * ({@link RuleBytecodeEstimator}, {@link HugeRuleOutliner},
 * {@link HugeRuleArmScanner}, {@link InSetHelper}, {@link OutlinedAltCall},
 * {@link OutlinedAltHelper}) and {@code F14-COMPACT}
 * ({@link TestSetInline}, {@link CompactSwitchOptimizer},
 * {@link JavaCompactLayoutOptimizer}).
 */
public class TestF04AndF14CodegenUnits {

	@Test
	public void testTargetDefaultsAndJavaTargetOptIn() throws Exception {
		Grammar g = loadGrammar("grammar T;\ns : A ;\nA : 'a' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		Target base = new Target(gen, "Test") {
			@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { }
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator cg, String s, boolean q) { return s; }
			@Override public String encodeIntAsCharEscape(int v) { return ""; }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
		};
		assertFalse(base.supportsHugeRuleOutlining());
		assertFalse(base.supportsCompactSwitchLowering());

		JavaTarget java = new JavaTarget(gen);
		assertTrue(java.supportsHugeRuleOutlining());
		assertTrue(java.supportsCompactSwitchLowering());
	}

	@Test
	public void testTestSetInlineMediumRangeFoldingWordSize32AndGuards() throws Exception {
		StringBuilder sb = new StringBuilder("grammar W32;\ns : T1 ;\n");
		for (int i = 1; i <= 110; i++) sb.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		Grammar g = loadGrammar(sb.toString());

		// Custom target with wordSize = 32 to exercise medium-range (4 <= len <= 64) strict reduction!
		CodeGenerator gen32 = new CodeGenerator(g) {
			private Target t;
			@Override
			public Target getTarget() {
				if (t == null) {
					t = new JavaTarget(this) {
						@Override public int getInlineTestSetWordSize() { return 32; }
					};
				}
				return t;
			}
		};
		ParserFactory pf32 = new ParserFactory(gen32);
		OutputModelController ctrl32 = new OutputModelController(pf32);
		pf32.setController(ctrl32);
		ctrl32.buildParserOutputModel(false);

		// Medium interval [10..45] (36 tokens on wordSize=32 -> 2 mask words) strictly reduces
		// (bitsets + ranges) from 2 -> 1 AND eliminates both mask words -> folded into 1 range!
		IntervalSet s1 = new IntervalSet();
		s1.add(10, 45);
		TestSetInline tsi1 = new TestSetInline(pf32, null, s1, 32);
		assertNotNull("Expected medium range extracted on wordSize=32", tsi1.ranges);
		assertEquals(1, tsi1.ranges.length);
		assertEquals(10, tsi1.ranges[0].min);
		assertEquals(45, tsi1.ranges[0].max);
		assertEquals(tsi1.bitsets.length + tsi1.ranges.length, tsi1.getTermCount());

		// Copy for helper retains bitsets & ranges with varName="_la" and helperName=null.
		tsi1.helperName = "_inSet_s_0";
		TestSetInline copy = tsi1.copyForHelper();
		assertNull(copy.helperName);
		assertEquals("_la", copy.varName);
		assertEquals(tsi1.getTermCount(), copy.getTermCount());

		// Interval starting at EOF (-1..70): iv.a < Token.MIN_USER_TOKEN_TYPE -> MUST NOT fold!
		IntervalSet withEof = new IntervalSet();
		withEof.add(Token.EOF, 70);
		TestSetInline tsiEof = new TestSetInline(pf32, null, withEof, 64);
		assertNull("Intervals including EOF must never fold to range", tsiEof.ranges);

		// Nil set with compactSwitchLowering enabled -> empty bitsets, null ranges, termCount=0.
		TestSetInline tsiNil = new TestSetInline(pf32, null, new IntervalSet(), 64);
		assertNull(tsiNil.ranges);
		assertEquals(0, tsiNil.getTermCount());

		// Null bitsets/ranges safety in getTermCount().
		tsiNil.bitsets = null;
		assertEquals(0, tsiNil.getTermCount());

		// Large contiguous range >= 65 tokens on wordSize=64 with no remaining tokens -> bitsets.length==0, ranges.length==1.
		CodeGenerator gen64 = new CodeGenerator(g);
		ParserFactory pf64 = new ParserFactory(gen64);
		OutputModelController ctrl64 = new OutputModelController(pf64);
		pf64.setController(ctrl64);
		ctrl64.buildParserOutputModel(false);
		IntervalSet big = new IntervalSet();
		big.add(1, 70);
		TestSetInline tsiBig = new TestSetInline(pf64, null, big, 64);
		assertEquals(0, tsiBig.bitsets.length);
		assertEquals(1, tsiBig.ranges.length);
		assertEquals(1, tsiBig.getTermCount());

		// Medium interval that does NOT strictly reduce words (e.g., [1..5] alone) -> stays in bitsets.
		IntervalSet small = new IntervalSet();
		small.add(1, 5);
		small.add(80, 84);
		TestSetInline tsiSmall = new TestSetInline(pf64, null, small, 64);
		assertNull(tsiSmall.ranges);
	}

	@Test
	public void testLL1AltBlockTermCountIncludesRanges() throws Exception {
		// Declare tokens { T1, ..., T300 } FIRST so token types keep gaps:
		// T1..T3 = 1..3 (1 bitset) + 4 ranges of 66 tokens = 5 terms > 4 -> altTests stays null!
		StringBuilder sb = new StringBuilder("grammar TermCnt;\ntokens { ");
		for (int i = 1; i <= 300; i++) {
			if (i > 1) sb.append(", ");
			sb.append("T").append(i);
		}
		sb.append(" }\n");
		sb.append("fiveTerms : (T1 | T2 | T3");
		for (int i = 10; i <= 75; i++) sb.append(" | T").append(i);
		for (int i = 80; i <= 145; i++) sb.append(" | T").append(i);
		for (int i = 150; i <= 215; i++) sb.append(" | T").append(i);
		for (int i = 220; i <= 285; i++) sb.append(" | T").append(i);
		sb.append(") T299 | T298 T299 ;\n");
		sb.append("oneRange : (");
		for (int i = 10; i <= 75; i++) {
			if (i > 10) sb.append(" | ");
			sb.append("T").append(i);
		}
		sb.append(") T299 | T298 T299 ;\n");
		for (int i = 1; i <= 300; i++) sb.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		Grammar g = loadGrammar(sb.toString());
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		LL1AltBlock blk5 = findFirst(file.parser.funcs.get(0).code, LL1AltBlock.class);
		LL1AltBlock blk1 = findFirst(file.parser.funcs.get(1).code, LL1AltBlock.class);
		assertNotNull(blk5);
		assertNotNull(blk1);
		assertNull("5-term alt (1 bitset + 4 ranges) must exceed per-alt limit 4", blk5.altTests);
		assertNotNull("1-range alt must build compact altTests", blk1.altTests);
		assertEquals(2, blk1.altTests.size());
	}

	@Test
	public void testCompactSwitchOptimizerRejectionGatesAndNonCompactFallback() throws Exception {
		// Null / guard checks.
		CompactSwitchOptimizer.optimize(null, null, null);

		StringBuilder sb = new StringBuilder("grammar Rej;\n");
		sb.append("rSmall : T1 | T2 | T3 ;\n"); // < 4 alts
		sb.append("rDense : T1 | T2 | T3 | (T4 | T5 | T6 | T7 | T8 | T9 | T10 | T11 | T12 | T13 | T14 | T15) ;\n"); // dense tableswitch
		sb.append("rSmallArm : T1 | T2 | T3 | (T4 | T5 | T6 | T7 | T8 | T9) | T80 ;\n"); // max arm < 10
		// Fragmented giant arm: 10 tokens spaced 70 apart -> 10 bitset words -> 10*3 >= 10!
		sb.append("rFrag : T1 | T2 | T3 | (T10 | T80 | T150 | T220 | T290 | T360 | T430 | T500 | T570 | T640) ;\n");
		// Giant arm with 10 contiguous tokens, remaining 3 arms dense (T1, T2, T3) + 1 arm far (T500) ->
		// wait: also build an arm where savedBytes < 48 (e.g., 10 labels -> 80 B lookup, remaining still sparse,
		// test overhead > 32 B when compactBitmaskTests == false!).
		sb.append("rLegacyCost : T1 | T2 | T3 | (T10 | T11 | T12 | T13 | T14 | T15 | T16 | T17 | T18 | T19) | T100 | T200 ;\n");
		for (int i = 1; i <= 650; i++) sb.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		Grammar g = loadGrammar(sb.toString());

		// Default JavaTarget: rSmall, rDense, rSmallArm, rFrag must NOT extract; rLegacyCost extracts with compact bitmasks.
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		for (RuleFunction rf : file.parser.funcs) {
			LL1AltBlock blk = findFirst(rf.code, LL1AltBlock.class);
			if (blk == null) continue;
			if ("rLegacyCost".equals(rf.name)) {
				assertNotNull("rLegacyCost should extract giant arm under compact bitmask", blk.defaultArmTest);
			}
			else {
				assertNull("Rule " + rf.name + " must NOT extract giant arm", blk.defaultArmTest);
			}
		}

		// With compactBitmaskTests == false: rLegacyCost's 10-token test costs 20+60+6=86 B > 80 B saved -> NOT extracted!
		CodeGenerator genLegacyMask = new CodeGenerator(g) {
			private Target t;
			@Override
			public Target getTarget() {
				if (t == null) {
					t = new JavaTarget(this) {
						@Override public boolean supportsCompactBitmaskTests() { return false; }
					};
				}
				return t;
			}
		};
		ParserFactory pfLegacy = new ParserFactory(genLegacyMask);
		OutputModelController ctrlLegacy = new OutputModelController(pfLegacy);
		pfLegacy.setController(ctrlLegacy);
		ParserFile fileLegacy = (ParserFile) ctrlLegacy.buildParserOutputModel(false);
		for (RuleFunction rf : fileLegacy.parser.funcs) {
			if ("rLegacyCost".equals(rf.name)) {
				LL1AltBlock blk = findFirst(rf.code, LL1AltBlock.class);
				assertNull("Non-compact bitmask test overhead should reject rLegacyCost", blk.defaultArmTest);
			}
		}
	}

	@Test
	public void testHugeRuleArmScannerSoundnessExclusionsAndHelpers() throws Exception {
		StringBuilder sb = new StringBuilder("grammar ScanTest;\n");
		sb.append("@members { void _r_alt_0() {} }\n");
		sb.append("r : A A | B B | C C ;\n");
		sb.append("A : 'a' ;\nB : 'b' ;\nC : 'c' ;\n");
		for (int i = 1; i <= 150; i++) sb.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		Grammar g = loadGrammar(sb.toString());
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		RuleFunction rf = file.parser.funcs.get(0);
		StructDecl ctx = rf.ruleCtx;

		// Name reservation & collision avoidance with rules, tokens, and @members.
		Set<String> reserved = HugeRuleArmScanner.buildReservedNames(g);
		assertTrue(reserved.contains("r"));
		assertTrue(reserved.contains("A"));
		assertEquals("_r_alt_1", HugeRuleArmScanner.allocateName("_r_alt_", 0, reserved, g));

		// Build synthetic switch arms using real AST nodes from the parsed grammar!
		Grammar richG = loadGrammarWithArgs(
			new String[]{ "-split-parser" },
			"grammar RichScan;\n"
			+ "@members { void _r_alt_0() {} }\n"
			+ "r : A A | B B | C C ;\n"
			+ "optG : (A B | A C | B A)? A B ;\n"
			+ "starG : (A B | A C)* A B ;\n"
			+ "plusG : (A B | A C)+ A B ;\n"
			+ "altG : A B | A C ;\n"
			+ "predG : {true}? A ;\n"
			+ "A : 'a' ;\nB : 'b' ;\nC : 'c' ;\n");
		CodeGenerator richGen = new CodeGenerator(richG);
		ParserFactory richPf = new ParserFactory(richGen);
		OutputModelController richCtrl = new OutputModelController(richPf);
		richPf.setController(richCtrl);
		ParserFile richFile = (ParserFile) richCtrl.buildParserOutputModel(false);
		RuleFunction richRf = richFile.parser.funcs.get(0);
		LL1AltBlock realSw = findFirst(richRf.code, LL1AltBlock.class);
		MatchToken realTok = findFirst(richRf.code, MatchToken.class);
		StarBlock realStar = findFirst(richFile.parser.funcs.get(2).code, StarBlock.class);
		PlusBlock realPlus = findFirst(richFile.parser.funcs.get(3).code, PlusBlock.class);
		AltBlock realAlt = findFirst(richFile.parser.funcs.get(4).code, AltBlock.class);
		SemPred realPred = findFirst(richFile.parser.funcs.get(5).code, SemPred.class);
		assertNotNull(realSw);
		assertNotNull(realTok);
		assertNotNull(realStar);
		assertNotNull(realPlus);
		assertNotNull(realAlt);
		assertNotNull(realPred);

		List<ArmCandidate> out = new ArrayList<ArmCandidate>();
		realSw.altTests = null;
		realSw.alts = new ArrayList<CodeBlockForAlt>();

		// 1. Unsafe: user Action
		realSw.alts.add(heavyArm(pf, realTok, new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null)));
		// 2. Unsafe: ArgAction
		realSw.alts.add(heavyArm(pf, realTok, new ArgAction(pf, null, "1")));
		// 3. Unsafe: CaptureNextToken
		realSw.alts.add(heavyArm(pf, realTok, new CaptureNextToken(pf, "_t")));
		// 4. Unsafe: Sync
		realSw.alts.add(heavyArm(pf, realTok, new Sync(pf, null, null, 0, null)));
		// 5. Unsafe: non-direct SemPred
		realPred.hasDirectPrecedence = false;
		realSw.alts.add(heavyArm(pf, realTok, realPred));
		// 6. Unsafe: CaptureNextTokenType with non-_la var
		realSw.alts.add(heavyArm(pf, realTok, new CaptureNextTokenType(pf, "_customLa")));
		// 7. Unsafe: MatchToken with isLocal label
		MatchToken localTok = findFirst(((ParserFile) richCtrl.buildParserOutputModel(false)).parser.funcs.get(0).code, MatchToken.class);
		TokenDecl localDecl = new TokenDecl(pf, "x");
		localDecl.isLocal = true;
		localTok.labels = Collections.<Decl>singletonList(localDecl);
		realSw.alts.add(heavyArm(pf, realTok, localTok));
		// 8. Unsafe: AddToLabelList with isLocal label
		realSw.alts.add(heavyArm(pf, realTok, new AddToLabelList(pf, "xs", localDecl)));
		// 9. Unsafe: nested LL1AltBlock with deferredSync
		LL1AltBlock nestedDef = findFirst(rf.code, LL1AltBlock.class);
		nestedDef.deferredSync = true;
		realSw.alts.add(heavyArm(pf, realTok, nestedDef));
		// 10. Unsafe: nested AltBlock with deferredRule
		realAlt.deferredRule = richRf;
		realSw.alts.add(heavyArm(pf, realTok, realAlt));
		// 11. Unsafe: nested Choice with isLocal label
		realPlus.label = localDecl;
		realSw.alts.add(heavyArm(pf, realTok, realPlus));
		// Use fresh copies for safe arm #14 below.
		ParserFile cleanRich = (ParserFile) richCtrl.buildParserOutputModel(false);
		PlusBlock cleanPlus = findFirst(cleanRich.parser.funcs.get(3).code, PlusBlock.class);
		SemPred leadPrec = findFirst(cleanRich.parser.funcs.get(5).code, SemPred.class);
		SemPred innerPrec = findFirst(((ParserFile) richCtrl.buildParserOutputModel(false)).parser.funcs.get(5).code, SemPred.class);
		assertNotNull(cleanPlus);
		// 12. Unsafe: arm with locals (falls back to inner scan, no inner switches -> 0 candidates)
		CodeBlockForAlt localArm = heavyArm(pf, realTok, null);
		localArm.addLocalDecl(localDecl);
		realSw.alts.add(localArm);
		// 13. Unsafe: StarBlock with Action in iteration (left-rec _prevctx trap!)
		realStar.iteration = Collections.<SrcOp>singletonList(
			DirectJavaActionEmitter.buildRecRuleSetPrevCtx(pf, ctx, false));
		realSw.alts.add(heavyArm(pf, realTok, realStar));

		// 14. SAFE: leading ST4 ActionTemplate (synthetic left-rec action) + leading direct prec SemPred
		//     + inner direct prec SemPred + CaptureNextTokenType("_la") + PlusBlock (sets needsPrecParam, needsLaLocal, needsAltLocal!)
		Action st4RecAct = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		st4RecAct.chunks = Collections.<ActionChunk>singletonList(new ActionTemplate(ctx, new ST("_localctx = null;")));
		leadPrec.hasDirectPrecedence = true;
		leadPrec.directPrecedence = 3;
		leadPrec.failChunks = null;
		innerPrec.hasDirectPrecedence = true;
		innerPrec.directPrecedence = 2;
		innerPrec.failChunks = null;
		CodeBlockForAlt safeArm = new CodeBlockForAlt(pf);
		safeArm.ops = new ArrayList<SrcOp>();
		safeArm.ops.add(st4RecAct);
		safeArm.ops.add(leadPrec);
		for (int i = 0; i < 8; i++) safeArm.ops.add(realTok);
		safeArm.ops.add(innerPrec);
		safeArm.ops.add(new CaptureNextTokenType(pf, "_la"));
		safeArm.ops.add(cleanPlus);
		realSw.alts.add(safeArm);

		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(realSw), richG, out);
		assertEquals("Only the single safe arm should be collected", 1, out.size());
		ArmCandidate cand = out.get(0);
		assertEquals("Must split past leading ST4 ActionTemplate and precedence SemPred", 2, cand.splitIdx);
		assertTrue("Inner precedence SemPred must require _p", cand.info.needsPrecParam);
		assertTrue("CaptureNextTokenType(_la) must require _la", cand.info.needsLaLocal);
		assertTrue("PlusBlock must require _alt", cand.info.needsAltLocal);

		// Verify DirectJavaOpEmitter emits OutlinedAltCall & OutlinedAltHelper with _p, _la, _alt, and ctxPrefix!
		richRf.outlinedInSetHelpers = Collections.singletonList(
			new InSetHelper(pf, "_inSet_r_0", new TestSetInline(pf, null, IntervalSet.of(1, 70), 64)));
		richRf.outlinedAltHelpers = Collections.singletonList(
			new OutlinedAltHelper(pf, "_r_alt_1", richRf.ctxType, true, true, true,
				Collections.<SrcOp>singletonList(realSw.error)));
		StringWriter sw1 = new StringWriter();
		DirectJavaWriter djw = new DirectJavaWriter(sw1, "\n", 80);
		DirectJavaOpEmitter.emitOutlinedHelpers(djw, richFile.parser, richRf, "Token", false);
		String helperText = sw1.toString();
		assertTrue(helperText.contains("private static boolean _inSet_r_0(int _la)"));
		assertTrue(helperText.contains("private final void _r_alt_1(RichScanParserContexts.RContext _localctx, int _p) throws RecognitionException"));
		assertTrue(helperText.contains("\tint _la;"));
		assertTrue(helperText.contains("\tint _alt;"));

		StringWriter sw2 = new StringWriter();
		DirectJavaOpEmitter.emitSrcOp(new DirectJavaWriter(sw2, "\n", 80), richFile.parser,
			new OutlinedAltCall(pf, "_r_alt_1", Arrays.asList("_localctx", "_p")), "Token");
		assertEquals("_r_alt_1(_localctx, _p);", sw2.toString());
	}

	@Test
	public void testEstimatorAndPreFilterEdgeBranches() throws Exception {
		Grammar g = loadGrammar("grammar Est;\ns : A A | B B ;\nw : . ;\nA : 'a' ;\nB : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		LL1AltBlock estSw = findFirst(file.parser.funcs.get(0).code, LL1AltBlock.class);
		Wildcard realWd = findFirst(file.parser.funcs.get(1).code, Wildcard.class);
		assertNotNull(estSw);
		assertNotNull(realWd);

		assertEquals(0, RuleBytecodeEstimator.estimate((RuleFunction) null, g));
		assertEquals(0, RuleBytecodeEstimator.estimateOps(null, g));
		assertEquals(0, RuleBytecodeEstimator.estimateOp(null, g));
		assertEquals(0, RuleBytecodeEstimator.estimateTestSetInline(null));

		// Helper-delegated TestSetInline -> 5 B.
		TestSetInline tsi = new TestSetInline(pf, null, IntervalSet.of(1, 2), 64);
		assertTrue(RuleBytecodeEstimator.estimateTestSetInline(tsi) > 0);
		tsi.helperName = "_inSet_x_0";
		assertEquals(5, RuleBytecodeEstimator.estimateTestSetInline(tsi));

		// Individual op estimators.
		assertTrue(RuleBytecodeEstimator.estimateOp(realWd, g) > 0);
		assertTrue(RuleBytecodeEstimator.estimateOp(new AddToLabelList(pf, "xs", null), g) > 0);
		assertTrue(RuleBytecodeEstimator.estimateOp(new CaptureNextToken(pf, "t"), g) > 0);
		assertTrue(RuleBytecodeEstimator.estimateOp(estSw.error, g) > 0);
		assertTrue(RuleBytecodeEstimator.estimateOp(tsi, g) == 5);
		assertTrue(RuleBytecodeEstimator.estimateOp(new Sync(pf, null, null, 0, null), g) == 10);
		assertTrue(RuleBytecodeEstimator.estimateOp(new OutlinedAltCall(pf, "_h", Collections.singletonList("_localctx")), g) == 6);

		Action act = new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null);
		act.chunks = Arrays.<ActionChunk>asList(new ActionText(null, "int x = 1;"), new ActionTemplate(null, new ST("y")));
		assertTrue(RuleBytecodeEstimator.estimateOp(act, g) > 14);
		assertEquals(0, RuleBytecodeEstimator.estimateOp(new Action(pf, (org.antlr.v4.tool.ast.ActionAST) null), g));

		// Pre-filter null/empty guards.
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(null, g));
		assertFalse(JavaCompactLayoutOptimizer.hasCandidateSparseSwitch(Collections.<SrcOp>emptyList(), null));
		HugeRuleOutliner.optimize(null, pf, g);

		// Cover finallyAction, legacy bitmask TestSetInline, LL1AltBlock defaultArmTest + null-grammar fallback, and ArgAction pre-filter.
		RuleFunction rf = file.parser.funcs.get(0);
		rf.finallyAction = act;
		assertTrue(RuleBytecodeEstimator.estimate(rf, g) > 50);
		rf.finallyAction = null;

		estSw.defaultArmTest = new TestSetInline(pf, null, IntervalSet.of(1, 2), 64);
		estSw.defaultArmAlt = new CodeBlockForAlt(pf);
		assertTrue(RuleBytecodeEstimator.estimateOp(estSw, null) > 0);
		estSw.defaultArmTest = null;
		estSw.defaultArmAlt = null;

		// Non-compact bitmask TestSetInline with > 2 tokens.
		Grammar g4 = loadGrammar("grammar Est4;\ns : A | B | C | D ;\nA : 'a' ;\nB : 'b' ;\nC : 'c' ;\nD : 'd' ;\n");
		CodeGenerator genLegacy = new CodeGenerator(g4) {
			private Target t;
			@Override public Target getTarget() {
				if (t == null) t = new JavaTarget(this) {
					@Override public boolean supportsCompactBitmaskTests() { return false; }
				};
				return t;
			}
		};
		ParserFactory pfLegacy = new ParserFactory(genLegacy);
		OutputModelController ctrlLegacy = new OutputModelController(pfLegacy);
		pfLegacy.setController(ctrlLegacy);
		ctrlLegacy.buildParserOutputModel(false);
		TestSetInline legacySet = new TestSetInline(pfLegacy, null, IntervalSet.of(1, 4), 64);
		assertTrue(RuleBytecodeEstimator.estimateTestSetInline(legacySet) >= 44);

		// Pre-filter ArgAction branch.
		RuleFunction rfArg = file.parser.funcs.get(0);
		List<SrcOp> origCode = rfArg.code;
		rfArg.code = Collections.<SrcOp>singletonList(new ArgAction(pf, null, "1"));
		assertFalse(JavaCompactLayoutOptimizer.mightReachHugeLimit(rfArg));
		rfArg.code = origCode;
	}

	@Test
	public void testNonCompactGiantArmDirectVsSt4ParityAndDirectCompactSwitchGuards() throws Exception {
		// 1. DirectJavaChoiceEmitter non-compact deferredSync + defaultArmTest 0-byte parity vs ST4,
		//    plus DirectJavaActionEmitter multi-range separator.
		StringBuilder g = new StringBuilder("grammar NcGiant;\n");
		g.append("sDef : S1 | S2 | S3 | (");
		for (int i = 1; i <= 20; i++) {
			if (i > 1) g.append(" | ");
			g.append("K").append(i);
		}
		g.append(") ;\n");
		g.append("sSmall : S1 S1 | S2 S2 | S3 S3 ;\n");
		g.append("sDense : S1 | S2 | S3 | (K1 | K2 | K3 | K4 | K5 | K6 | K7 | K8 | K9 | K10 | K11 | K12) ;\n");
		g.append("S1 : 's1' ;\n");
		for (int i = 1; i <= 25; i++) g.append("PA").append(i).append(" : 'pa").append(i).append("' ;\n");
		g.append("S2 : 's2' ;\n");
		for (int i = 1; i <= 25; i++) g.append("PB").append(i).append(" : 'pb").append(i).append("' ;\n");
		g.append("S3 : 's3' ;\n");
		for (int i = 1; i <= 25; i++) g.append("PC").append(i).append(" : 'pc").append(i).append("' ;\n");
		for (int i = 1; i <= 20; i++) g.append("K").append(i).append(" : 'k").append(i).append("' ;\n");
		for (int i = 1; i <= 150; i++) g.append("R").append(i).append(" : 'r").append(i).append("' ;\n");
		Grammar gram = loadGrammar(g.toString());

		CodeGenerator ncGen = new CodeGenerator(gram) {
			private Target t;
			@Override public Target getTarget() {
				if (t == null) t = new JavaTarget(this) {
					@Override public boolean supportsCompactControlFlow() { return false; }
				};
				return t;
			}
		};
		ST st4Out = ncGen.generateParser(false);
		String expected = st4Out.render(80);
		ParserFactory ncPf = new ParserFactory(ncGen);
		OutputModelController ncCtrl = new OutputModelController(ncPf);
		ncCtrl.directJavaMode = true;
		ncPf.setController(ncCtrl);
		ParserFile ncModel = (ParserFile) ncCtrl.buildParserOutputModel(false);
		StringWriter directSw = new StringWriter();
		DirectJavaMetadataEmitter.emitParserFile(new DirectJavaWriter(directSw, "\n", 80), ncModel,
			SourceType.SOURCE);
		assertEquals("Non-compact giant-arm ST4 vs DirectJava mismatch", expected, directSw.toString());
		assertTrue(directSw.toString().contains("if (_syncChoiceMiss()) continue;"));

		// DirectJavaActionEmitter with 2+ ranges exercises `if (i > 0) w.s(" || ");`.
		IntervalSet twoRanges = new IntervalSet();
		twoRanges.add(105, 175);
		twoRanges.add(180, 248);
		TestSetInline tsi2 = new TestSetInline(ncPf, null, twoRanges, 64);
		assertNotNull(tsi2.ranges);
		assertEquals(2, tsi2.ranges.length);
		StringWriter swRange = new StringWriter();
		DirectJavaActionEmitter.emitTestSetInline(new DirectJavaWriter(swRange, "\n", 80), tsi2);
		assertTrue(swRange.toString().contains(") || ("));

		// Direct CompactSwitchOptimizer calls covering all rejection/guard lines (bypassing pre-filter).
		for (RuleFunction rf : ncModel.parser.funcs) {
			CompactSwitchOptimizer.optimize(rf, ncPf, gram);
		}
		RuleFunction smallRf = ncModel.parser.funcs.get(1);
		LL1AltBlock smallSw = findFirst(smallRf.code, LL1AltBlock.class);
		assertNotNull(smallSw);
		// InlineOpGroup recursion + null ops guard + decision out of range + null altLookSets + nil set + <10 arm.
		RuleFunction synth = ncModel.parser.funcs.get(0);
		List<SrcOp> savedCode = synth.code;
		synth.code = Collections.<SrcOp>singletonList(new InlineOpGroup(ncPf, Collections.<SrcOp>singletonList(smallSw)));
		CompactSwitchOptimizer.optimize(synth, ncPf, gram);
		int savedDec = smallSw.decision;
		smallSw.altTests = null;
		smallSw.alts = Arrays.asList(new CodeBlockForAlt(ncPf), new CodeBlockForAlt(ncPf),
			new CodeBlockForAlt(ncPf), new CodeBlockForAlt(ncPf));
		smallSw.altLook = Arrays.asList(new String[]{"A"}, new String[]{"B"}, new String[]{"C"}, new String[]{"D"});
		smallSw.decision = 9999;
		CompactSwitchOptimizer.optimize(synth, ncPf, gram);
		smallSw.decision = savedDec;
		// Temporarily test null/nil decisionLOOK guard and dense/small-arm/costWords guards.
		IntervalSet[] origLook = gram.decisionLOOK.get(savedDec);
		gram.decisionLOOK.set(savedDec, null);
		CompactSwitchOptimizer.optimize(synth, ncPf, gram);
		gram.decisionLOOK.set(savedDec, new IntervalSet[]{ new IntervalSet(), IntervalSet.of(1), IntervalSet.of(2), IntervalSet.of(3) });
		CompactSwitchOptimizer.optimize(synth, ncPf, gram);
		gram.decisionLOOK.set(savedDec, new IntervalSet[]{ IntervalSet.of(1), IntervalSet.of(2), IntervalSet.of(3), IntervalSet.of(4, 20) });
		CompactSwitchOptimizer.optimize(synth, ncPf, gram);
		gram.decisionLOOK.set(savedDec, new IntervalSet[]{ IntervalSet.of(1), IntervalSet.of(50), IntervalSet.of(100), IntervalSet.of(150, 158) });
		CompactSwitchOptimizer.optimize(synth, ncPf, gram);
		gram.decisionLOOK.set(savedDec, new IntervalSet[]{ IntervalSet.of(1), IntervalSet.of(50), IntervalSet.of(100),
			IntervalSet.of(110).or(IntervalSet.of(180)).or(IntervalSet.of(250)).or(IntervalSet.of(320))
				.or(IntervalSet.of(390)).or(IntervalSet.of(460)).or(IntervalSet.of(530)).or(IntervalSet.of(600))
				.or(IntervalSet.of(670)).or(IntervalSet.of(740)) });
		CompactSwitchOptimizer.optimize(synth, ncPf, gram);
		gram.decisionLOOK.set(savedDec, origLook);
		synth.code = savedCode;
	}

	@Test
	public void testHugeRuleOutlinerAllChoiceTypesAndOversizedArmSplitting() throws Exception {
		// Grammar containing LL1OptionalBlockSingleAlt, LL1StarBlockSingleAlt, LL1PlusBlockSingleAlt,
		// LL1AltBlock (altTests & defaultArmTest), MatchNotSet, InlineOpGroup, and directPrecSwitch!
		StringBuilder sb = new StringBuilder("grammar DeepOutline;\ntokens { ");
		for (int i = 1; i <= 160; i++) {
			if (i > 1) sb.append(", ");
			sb.append("T").append(i);
		}
		sb.append(" }\n");
		// 3-term TestSetInline: T1 (1-tok bitset <= 2!) + T10..T75 (range!) + T80..T145 (range!) -> 3 terms!
		String set3 = "(T1 | " + rangeExpr("T", 10, 75) + " | " + rangeExpr("T", 80, 145) + ")";
		sb.append("optSingle : ").append(set3).append("? T150 ;\n");
		sb.append("starSingle : ").append(set3).append("* T150 ;\n");
		sb.append("plusSingle : ").append(set3).append("+ T150 ;\n");
		sb.append("altTestsRule : ").append(set3).append(" T150 | T151 T150 ;\n");
		sb.append("notSetRule : ~").append(set3).append(" T150 ;\n");
		sb.append("lrPrec : T1 | lrPrec T2 lrPrec ;\n");
		sb.append("sparseRule : T1 | T50 | T100 | (").append(rangeExpr("T", 120, 140)).append(") ;\n");
		sb.append("subArg[int a] : T1 ;\n");
		sb.append("callArg : subArg[1] ;\n");
		sb.append("predRule : {true}? T1 ;\n");
		for (int i = 1; i <= 160; i++) sb.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		Grammar g = loadGrammar(sb.toString());
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);

		LL1OptionalBlockSingleAlt opt1 = findFirst(file.parser.funcs.get(0).code, LL1OptionalBlockSingleAlt.class);
		LL1StarBlockSingleAlt star1 = findFirst(file.parser.funcs.get(1).code, LL1StarBlockSingleAlt.class);
		LL1PlusBlockSingleAlt plus1 = findFirst(file.parser.funcs.get(2).code, LL1PlusBlockSingleAlt.class);
		LL1AltBlock altTestsBlk = findFirst(file.parser.funcs.get(3).code, LL1AltBlock.class);
		MatchNotSet notSet = findFirst(file.parser.funcs.get(4).code, MatchNotSet.class);
		StarBlock directPrecStar = findFirst(file.parser.funcs.get(5).code, StarBlock.class);
		LL1AltBlock sparseBlk = findFirst(file.parser.funcs.get(6).code, LL1AltBlock.class);
		InvokeRule invokeWithArg = findFirst(file.parser.funcs.get(8).code, InvokeRule.class);
		SemPred precPred = findFirst(file.parser.funcs.get(9).code, SemPred.class);
		MatchToken tok = findFirst(file.parser.funcs.get(0).code, MatchToken.class);
		assertNotNull(opt1);
		assertNotNull(star1);
		assertNotNull(plus1);
		assertNotNull(altTestsBlk);
		assertNotNull(notSet);
		assertNotNull(directPrecStar);
		assertNotNull(sparseBlk);
		assertNotNull(sparseBlk.defaultArmTest);
		assertNotNull(invokeWithArg);
		assertNotNull(precPred);

		// Build a synthetic > 6,000 B RuleFunction containing:
		//  - an oversized arm (> MAX_HELPER_BYTES) wrapping an inner switch (tests recursive split!),
		//  - an arm containing opt1, star1, plus1, altTestsBlk, notSet, sparseBlk, InlineOpGroup, and direct prec SemPred (tests args.add("_p") + dedup across ALL choice types!).
		RuleFunction hugeRf = file.parser.funcs.get(0);
		LL1AltBlock innerSw = findFirst(((ParserFile) ctrl.buildParserOutputModel(false)).parser.funcs.get(6).code, LL1AltBlock.class);
		assertNotNull(innerSw);
		innerSw.defaultArmTest = null;
		innerSw.defaultArmAlt = null;
		innerSw.deferredSync = false;
		CodeBlockForAlt innerArm = new CodeBlockForAlt(pf);
		innerArm.ops = new ArrayList<SrcOp>();
		for (int i = 0; i < 10; i++) innerArm.ops.add(tok);
		innerSw.alts = Arrays.asList(innerArm);
		innerSw.altLook = Collections.singletonList(new String[]{"T1"});

		CodeBlockForAlt giantArm = new CodeBlockForAlt(pf);
		giantArm.ops = new ArrayList<SrcOp>();
		for (int i = 0; i < 650; i++) giantArm.ops.add(tok); // > 5,000 B MAX_HELPER_BYTES!
		giantArm.ops.add(innerSw);

		precPred.hasDirectPrecedence = true;
		precPred.directPrecedence = 2;
		precPred.failChunks = null;
		altTestsBlk.deferredSync = false;
		sparseBlk.deferredSync = false;
		CodeBlockForAlt richSafeArm = new CodeBlockForAlt(pf);
		richSafeArm.ops = new ArrayList<SrcOp>();
		richSafeArm.ops.add(new InlineOpGroup(pf, Arrays.<SrcOp>asList(tok, tok, notSet)));
		richSafeArm.ops.add(opt1);
		richSafeArm.ops.add(star1);
		richSafeArm.ops.add(plus1);
		richSafeArm.ops.add(altTestsBlk);
		richSafeArm.ops.add(sparseBlk);
		richSafeArm.ops.add(precPred);
		for (int i = 0; i < 60; i++) richSafeArm.ops.add(tok);

		// Also an arm with directPrecSwitch StarBlock (needsPrecParam=true via StarBlock),
		// and unsafe arms with non-_la vars & InvokeRule with args!
		CodeBlockForAlt unsafeArgArm = heavyArm(pf, tok, invokeWithArg);
		TestSetInline badVarSet = new TestSetInline(pf, null, IntervalSet.of(1, 2), 64);
		badVarSet.varName = "_other";
		CodeBlockForAlt unsafeSetVarArm = heavyArm(pf, tok, badVarSet);

		LL1AltBlock outerSw = findFirst(((ParserFile) ctrl.buildParserOutputModel(false)).parser.funcs.get(6).code, LL1AltBlock.class);
		outerSw.defaultArmTest = null;
		outerSw.defaultArmAlt = null;
		outerSw.deferredSync = false;
		outerSw.alts = new ArrayList<CodeBlockForAlt>(Arrays.asList(
			giantArm, richSafeArm, unsafeArgArm, unsafeSetVarArm,
			new CodeBlockForAlt(pf), null));
		outerSw.altLook = Arrays.asList(
			new String[]{"T1"}, new String[]{"T2"}, new String[]{"T3"},
			new String[]{"T4"}, new String[]{"T5"}, new String[]{"T6"});

		hugeRf.code = Collections.<SrcOp>singletonList(outerSw);
		HugeRuleOutliner.optimize(hugeRf, pf, g);
		assertNotNull("Expected deduplicated _inSet helpers across opt/star/plus/altTests/notSet", hugeRf.outlinedInSetHelpers);
		assertTrue(hugeRf.outlinedInSetHelpers.size() >= 1);
		assertNotNull("Expected outlined alt helpers including _p param & recursive split", hugeRf.outlinedAltHelpers);
		boolean sawPrecHelper = false;
		for (OutlinedAltHelper h : hugeRf.outlinedAltHelpers) {
			if (h.needsPrecParam) sawPrecHelper = true;
		}
		assertTrue("Expected helper with needsPrecParam=true", sawPrecHelper);

		// Exercise HugeRuleArmScanner non-_la fused var & directPrecSwitch & null guards directly.
		HugeRuleArmScanner.collectCandidates(null, g, new ArrayList<ArmCandidate>());
		if (directPrecStar.directPrecSwitch != null) {
			List<ArmCandidate> dpsOut = new ArrayList<ArmCandidate>();
			HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(directPrecStar), g, dpsOut);
		}
		opt1.preamble = Collections.<SrcOp>singletonList(new CaptureNextTokenType(pf, "_badLa"));
		List<ArmCandidate> badLaOut = new ArrayList<ArmCandidate>();
		LL1AltBlock swBadLa = findFirst(((ParserFile) ctrl.buildParserOutputModel(false)).parser.funcs.get(6).code, LL1AltBlock.class);
		swBadLa.defaultArmTest = null;
		swBadLa.defaultArmAlt = null;
		swBadLa.alts = Collections.singletonList(heavyArm(pf, tok, opt1));
		HugeRuleArmScanner.collectCandidates(Collections.<SrcOp>singletonList(swBadLa), g, badLaOut);
		assertTrue("Non-_la fusedSyncLaVar must reject outlining", badLaOut.isEmpty());
	}

	private static String rangeExpr(String prefix, int from, int to) {
		StringBuilder sb = new StringBuilder();
		for (int i = from; i <= to; i++) {
			if (i > from) sb.append(" | ");
			sb.append(prefix).append(i);
		}
		return sb.toString();
	}

	private static CodeBlockForAlt heavyArm(ParserFactory pf, MatchToken tok, SrcOp extra) {
		CodeBlockForAlt blk = new CodeBlockForAlt(pf);
		blk.ops = new ArrayList<SrcOp>();
		for (int i = 0; i < 8; i++) blk.ops.add(tok);
		if (extra != null) blk.ops.add(extra);
		return blk;
	}

	private static <T> T findFirst(List<? extends SrcOp> ops, Class<T> cls) {
		if (ops == null) return null;
		for (SrcOp op : ops) {
			if (cls.isInstance(op)) return cls.cast(op);
			if (op instanceof InlineOpGroup) {
				T found = findFirst(((InlineOpGroup) op).ops, cls);
				if (found != null) return found;
			}
			else if (op instanceof CodeBlockForAlt) {
				T found = findFirst(((CodeBlockForAlt) op).ops, cls);
				if (found != null) return found;
			}
			else if (op instanceof Choice) {
				T found = findFirst(((Choice) op).alts, cls);
				if (found != null) return found;
			}
		}
		return null;
	}

	private static Grammar loadGrammar(String text) throws Exception {
		return loadGrammarWithArgs(new String[0], text);
	}

	private static Grammar loadGrammarWithArgs(String[] args, String text) throws Exception {
		Tool tool = new Tool(args);
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(text));
		tool.process(g, false);
		return g;
	}
}
