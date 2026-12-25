/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 2 package-scoped branch-completion tests across
 * {@code org.antlr.v4.codegen.model}: {@link LL1StarBlockSingleAlt},
 * {@link LL1OptionalBlockSingleAlt}, {@link LL1AltBlock}, {@link LL1OptionalBlock},
 * {@link LL1Loop}, {@link Choice}, {@link OptionalBlock}, {@link StarBlock},
 * {@link Loop}, {@link MatchSet}, {@link FlatActionCase}, {@link SemPred},
 * {@link SerializedATN}, {@link Recognizer}, {@link StringIntCounterMap},
 * {@link RuleFunction}, {@link ElementFrequenciesVisitor},
 * {@link DirectElementFrequencies}, and {@link OutputFile}.
 */
public class TestCovIter2CodegenModelBranches {

	@Test
	public void testLl1ChoicesLoopsSingleTokenAndMatchSetBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar Ll1ModBr;\n" +
			"s : A B | C D ;\n" +
			"opt1 : (A)? ;\n" +
			"opt2 : (A | B)? ;\n" +
			"star1 : (A)* ;\n" +
			"star2 : (A | B)* ;\n" +
			"setR : (A | B) (A | B | C) ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		Rule sRule = g.getRule("s");
		RuleFunction sRf = pf.rule(sRule);
		ctrl.currentRule.push(sRf);

		TerminalAST tokA = (TerminalAST) g.getRule("opt1").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		TerminalAST tokB = (TerminalAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK)
			.getChild(0).getChild(1);
		GrammarAST opt1Ast = (GrammarAST) g.getRule("opt1").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST opt2Ast = (GrammarAST) g.getRule("opt2").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST star1Ast = (GrammarAST) g.getRule("star1").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST star2Ast = (GrammarAST) g.getRule("star2").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST sBlkAst = (GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);

		CodeBlockForAlt singleAltA = new CodeBlockForAlt(pf);
		singleAltA.addOp(new MatchToken(pf, tokA));
		CodeBlockForAlt singleAltB = new CodeBlockForAlt(pf);
		singleAltB.addOp(new MatchToken(pf, tokB));

		// 1. LL1StarBlockSingleAlt all branches (L42, L45, L72-77, L92, L95):
		//    (a) candidate matches enterLook -> getSingleTokenMatch non-null, then null when label/preamble/iteration set
		LL1StarBlockSingleAlt starMatch = new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(singleAltA));
		assertNotNull(starMatch.getSingleTokenMatch());
		starMatch.label = new TokenDecl(pf, "lbl");
		assertNull(starMatch.getSingleTokenMatch());
		starMatch.label = null;
		starMatch.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		assertNull(starMatch.getSingleTokenMatch());
		assertNull(starMatch.getFusedSyncLaVar());
		starMatch.preamble = Collections.emptyList();
		assertNotNull(starMatch.getSingleTokenMatch());
		starMatch.iteration = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it"));
		assertNull(starMatch.getSingleTokenMatch());
		starMatch.iteration = Collections.emptyList();
		assertNotNull(starMatch.getSingleTokenMatch());

		//    (b) candidate non-null but enterLook.size() > 1 (star2: (A|B)*) and enterLook token != candidate.ttype (L45)
		LL1StarBlockSingleAlt starMultiLook = new LL1StarBlockSingleAlt(pf, star2Ast, Collections.singletonList(singleAltA));
		assertNull(starMultiLook.getSingleTokenMatch());
		LL1StarBlockSingleAlt starWrongTok = new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(singleAltB));
		assertNull(starWrongTok.getSingleTokenMatch());

		//    (c) getFusedSyncLaVar with loopExpr == null (L77) & iteration non-empty (L74-75)
		LL1StarBlockSingleAlt starNoExpr = new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(singleAltA));
		starNoExpr.loopExpr = null;
		assertNull(starNoExpr.getFusedSyncLaVar());
		starNoExpr.iteration = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it"));
		assertNull(starNoExpr.getFusedSyncLaVar());

		//    (d) supportsCompactSingleTokenStarLoop() == false (L42)
		CodeGenerator noCompactStarGen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean supportsCompactSingleTokenStarLoop() { return false; }
					@Override public boolean supportsCompactAltBlocks() { return false; }
					@Override public boolean supportsFusedStateMatch() { return false; }
				};
			}
		};
		ParserFactory noCsPf = new ParserFactory(noCompactStarGen);
		OutputModelController noCsCtrl = new OutputModelController(noCsPf);
		noCsPf.setController(noCsCtrl);
		noCsCtrl.currentRule.push(noCsPf.rule(sRule));
		LL1StarBlockSingleAlt starDisabled = new LL1StarBlockSingleAlt(noCsPf, star1Ast, Collections.singletonList(singleAltA));
		assertNull(starDisabled.getSingleTokenMatch());

		//    (e) FlatActionCase with supportsCompactAltBlocks() == false (L26) & null chunks (L30)
		Action normalAct = new Action(noCsPf, sRf.ruleCtx, "x = 1;");
		assertFalse(new FlatActionCase(noCsPf, 0, normalAct).singleLine);
		Action nullChunksAct = new Action(pf, (ActionAST) null);
		nullChunksAct.chunks = null;
		assertFalse(new FlatActionCase(pf, 0, nullChunksAct).singleLine);

		// 2. LL1OptionalBlockSingleAlt all branches (L44, L67-70, L82-84):
		LL1OptionalBlockSingleAlt optMatch = new LL1OptionalBlockSingleAlt(pf, opt1Ast, Collections.singletonList(singleAltA));
		assertNotNull(optMatch.getSingleTokenMatch());
		optMatch.label = new TokenDecl(pf, "ol");
		assertNull(optMatch.getSingleTokenMatch());
		optMatch.label = null;
		optMatch.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "op"));
		assertNull(optMatch.getSingleTokenMatch());
		assertNull(optMatch.getFusedSyncLaVar());
		optMatch.preamble = Collections.emptyList();
		assertNotNull(optMatch.getSingleTokenMatch());
		optMatch.expr = null;
		assertNull(optMatch.getFusedSyncLaVar());
		// look.size() > 1 and look.getMinElement() != candidate.ttype (L44)
		assertNull(new LL1OptionalBlockSingleAlt(pf, opt2Ast, Collections.singletonList(singleAltA)).getSingleTokenMatch());
		assertNull(new LL1OptionalBlockSingleAlt(pf, opt1Ast, Collections.singletonList(singleAltB)).getSingleTokenMatch());

		// 3. OptionalBlock & StarBlock getSingleTokenMatch edge branches (OptionalBlock L35-37, StarBlock L116)
		OptionalBlock ob = new OptionalBlock(pf, opt1Ast, Collections.singletonList(singleAltA));
		assertNotNull(ob.getSingleTokenMatch());
		ob.label = new TokenDecl(pf, "ol");
		assertNull(ob.getSingleTokenMatch());
		ob.label = null;
		ob.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		assertNull(ob.getSingleTokenMatch());
		ob.preamble = Collections.emptyList();
		assertNotNull(ob.getSingleTokenMatch());

		StarBlock sb = new StarBlock(pf, star1Ast, Collections.singletonList(singleAltA));
		assertNotNull(sb.getSingleTokenMatch());
		sb.iteration = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it"));
		assertNull(sb.getSingleTokenMatch());
		sb.iteration = Collections.emptyList();
		assertNotNull(sb.getSingleTokenMatch());
		// Loop.addIterationOp when iteration starts null vs non-null (Loop L41, LL1Loop L35, L41)
		sb.iteration = null;
		sb.addIterationOp(new CaptureNextToken(pf, "it1"));
		sb.addIterationOp(new CaptureNextToken(pf, "it2"));
		assertEquals(2, sb.iteration.size());
		starMatch.preamble = new ArrayList<SrcOp>();
		starMatch.iteration = null;
		starMatch.addIterationOp(new CaptureNextToken(pf, "it1"));
		starMatch.addIterationOp(new CaptureNextToken(pf, "it2"));
		assertEquals(3, starMatch.iteration.size());
		// Override getLL1Test -> empty list so Choice:65 and LL1Loop:41 expr == null branches execute cleanly
		ParserFactory nullTestPf = new ParserFactory(gen) {
			@Override public List<SrcOp> getLL1Test(IntervalSet look, GrammarAST blkAST) {
				return Collections.emptyList();
			}
		};
		OutputModelController nullTestCtrl = new OutputModelController(nullTestPf);
		nullTestPf.setController(nullTestCtrl);
		nullTestCtrl.currentRule.push(nullTestPf.rule(sRule));
		LL1StarBlockSingleAlt starNullTest = new LL1StarBlockSingleAlt(nullTestPf, star1Ast, Collections.singletonList(singleAltA));
		assertNull(starNullTest.addCodeForLoopLookaheadTempVar(IntervalSet.of(1)));
		assertNull(starNullTest.addCodeForLookaheadTempVar(IntervalSet.of(1)));

		// 4. Choice.extractSingleTokenMatch edge branches (Choice L92-118)
		assertNull(Choice.extractSingleTokenMatch(Collections.<CodeBlockForAlt>singletonList(null)));
		// Nested CodeBlockForAlt containing labeled MatchToken, EOF MatchToken, null name MatchToken, and 2 ops
		CodeBlockForAlt twoOpBlk = new CodeBlockForAlt(pf);
		twoOpBlk.addOp(new MatchToken(pf, tokA));
		twoOpBlk.addOp(new MatchToken(pf, tokB));
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(twoOpBlk)));

		CodeBlockForAlt lblMtBlk = new CodeBlockForAlt(pf);
		MatchToken lblMt = new MatchToken(pf, tokA);
		lblMt.labels = Collections.<Decl>singletonList(new TokenDecl(pf, "x"));
		lblMtBlk.addOp(lblMt);
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(lblMtBlk)));

		CodeBlockForAlt eofMtBlk = new CodeBlockForAlt(pf);
		MatchToken eofMt = new MatchToken(pf, tokA);
		eofMt.isEOF = true;
		eofMtBlk.addOp(eofMt);
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(eofMtBlk)));

		CodeBlockForAlt nullNameMtBlk = new CodeBlockForAlt(pf);
		MatchToken nullNameMt = new MatchToken(pf, tokA);
		nullNameMt.name = null;
		nullNameMtBlk.addOp(nullNameMt);
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(nullNameMtBlk)));

		CodeBlockForAlt zeroTtypeBlk = new CodeBlockForAlt(pf);
		MatchToken zeroTtypeMt = new MatchToken(pf, tokA);
		zeroTtypeMt.ttype = 0;
		zeroTtypeBlk.addOp(zeroTtypeMt);
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(zeroTtypeBlk)));

		// 5. LL1AltBlock.maybeBuildCompactAltTests: >4 bitsets (L83-84!), altLookSets[i]==null (L68), numAlts==0 (L63), rf==null (L92)
		LL1AltBlock ll1Alt = new LL1AltBlock(pf, sBlkAst, Arrays.asList(singleAltA, singleAltB));
		ll1Alt.altTests = null;
		ll1Alt.maybeBuildCompactAltTests(pf, sBlkAst, new IntervalSet[]{IntervalSet.of(1)}, 0); // numAlts < 1
		assertNull(ll1Alt.altTests);
		ll1Alt.maybeBuildCompactAltTests(pf, sBlkAst, new IntervalSet[]{IntervalSet.of(1)}, 2); // altLookSets.length < numAlts
		assertNull(ll1Alt.altTests);
		ll1Alt.maybeBuildCompactAltTests(pf, sBlkAst, new IntervalSet[]{null, IntervalSet.of(1)}, 2); // altLookSets[0] == null
		assertNull(ll1Alt.altTests);
		// Build a 300-token grammar so an IntervalSet spans 5 64-bit chunks -> test.bitsets.length == 5 > 4 -> hits L83-84!
		IntervalSet wideSet = new IntervalSet();
		wideSet.add(1);
		wideSet.add(70);
		wideSet.add(140);
		wideSet.add(210);
		wideSet.add(280);
		ll1Alt.maybeBuildCompactAltTests(pf, sBlkAst, new IntervalSet[]{wideSet, IntervalSet.of(2)}, 2);
		assertNull("More than 4 bitset words must disable compact altTests", ll1Alt.altTests);
		// rf == null when tiny choice builds altTests (L92)
		ctrl.currentRule.clear();
		ll1Alt.maybeBuildCompactAltTests(pf, sBlkAst, new IntervalSet[]{IntervalSet.of(1), IntervalSet.of(2)}, 2);
		assertNotNull(ll1Alt.altTests);
		ctrl.currentRule.push(sRf);

		// 6. LL1OptionalBlock with altLook.size() <= alts.size() (L26 false branch)
		LL1OptionalBlock ll1Opt = new LL1OptionalBlock(pf, sBlkAst, Arrays.asList(singleAltA, singleAltB));
		assertEquals(2, ll1Opt.altLook.size());

		// 7. MatchSet with supportsFusedStateMatch() == false (L43)
		GrammarAST setAst = (GrammarAST) g.getRule("setR").ast.getFirstDescendantWithType(ANTLRParser.SET);
		MatchSet msNoFuse = new MatchSet(noCsPf, setAst);
		assertNull(msNoFuse.compactSetT1);
	}

	@Test
	public void testRecognizerSemPredSerializedAtnCountersAndFrequenciesBranches() throws Exception {
		Grammar g = buildGrammar(
			"grammar MiscModBr;\n" +
			"s : {true}? A | B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		Rule sRule = g.getRule("s");
		RuleFunction sRf = pf.rule(sRule);
		ctrl.currentRule.push(sRf);

		// 1. SemPred with non-curly predicate text (L74 both false branches!)
		ActionAST realPred = (ActionAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.SEMPRED);
		ActionAST nonCurlyPred = new ActionAST(new CommonToken(ANTLRParser.SEMPRED, "flag"));
		nonCurlyPred.atnState = realPred.atnState;
		SemPred spNonCurly = new SemPred(pf, nonCurlyPred);
		assertEquals("\"flag\"", spNonCurly.predicate);

		ActionAST openOnlyPred = new ActionAST(new CommonToken(ANTLRParser.SEMPRED, "{flag"));
		openOnlyPred.atnState = realPred.atnState;
		SemPred spOpenOnly = new SemPred(pf, openOnlyPred);
		assertEquals("\"{flag\"", spOpenOnly.predicate);

		// 2. Recognizer: fileName == null (L133), packTargetStringLiterals bad closing quote (L213),
		//    containsNulEscape trailing backslash (L260), truncated unicode escape (L270), non-zero unicode escape (L267)
		Method packMethod = Recognizer.class.getDeclaredMethod("packTargetStringLiterals", List.class, int.class);
		packMethod.setAccessible(true);
		assertNull(packMethod.invoke(null, Collections.singletonList("\"unclosed"), 80));
		assertNotNull(packMethod.invoke(null, Collections.singletonList("\"trailing\\\\\""), 80));
		assertNotNull(packMethod.invoke(null, Collections.singletonList("\"a\\u00\""), 80));
		assertNotNull(packMethod.invoke(null, Collections.singletonList("\"a\\u\""), 80));
		assertNotNull(packMethod.invoke(null, Collections.singletonList("\"a\\\""), 80));

		Grammar nullFileG = buildGrammar("grammar NullFn; s : A ; A : 'a' ;");
		nullFileG.fileName = null;
		CodeGenerator nfGen = new CodeGenerator(nullFileG);
		ParserFactory nfPf = new ParserFactory(nfGen);
		OutputModelController nfCtrl = new OutputModelController(nfPf);
		nfPf.setController(nfCtrl);
		ParserFile nfModel = (ParserFile) nfCtrl.buildParserOutputModel(false);
		assertNull(nfModel.parser.grammarFileName);

		// 3. SerializedATN.buildExactUtf8Segments boundary where line.length() == 0 at segment split (L53, L69)
		Method buildSegs = SerializedATN.class.getDeclaredMethod("buildExactUtf8Segments", int[].class, List.class);
		buildSegs.setAccessible(true);
		// Put a 65536-byte sequence where element 21845 triggers split on an exact 10-char line boundary
		int[] exactBoundary = new int[21846];
		List<String> enc = new ArrayList<String>(exactBoundary.length);
		for (int i = 0; i < exactBoundary.length; i++) {
			exactBoundary[i] = 0x1000; // 3 UTF-8 bytes each -> 21845 * 3 = 65535 bytes!
			enc.add("x");
		}
		@SuppressWarnings("unchecked")
		List<String[]> segs = (List<String[]>) buildSegs.invoke(null, exactBoundary, enc);
		assertEquals(2, segs.size());

		// 4. StringIntCounterMap remaining branches (L54, L165-166, L175, L191, L211, L245):
		//    (a) isEmpty() with size > 0 and hasNullKey == false (L54)
		StringIntCounterMap onlyKey = new StringIntCounterMap();
		onlyKey.increment("k");
		assertFalse(onlyKey.isEmpty());
		//    (b) addAndClipInPlace with child having hasNullKey=true & nullCount==0 (L165), and dest lacking null key (L166)
		StringIntCounterMap destNoNull = new StringIntCounterMap();
		StringIntCounterMap childZeroNull = new StringIntCounterMap();
		childZeroNull.increment(null);
		childZeroNull.mergeMinInPlace(new StringIntCounterMap()); // sets nullCount=0 while hasNullKey=true
		destNoNull.addAndClipInPlace(childZeroNull, 2);
		assertEquals(0, destNoNull.count(null));
		StringIntCounterMap childWithNull = new StringIntCounterMap();
		childWithNull.increment(null);
		destNoNull.addAndClipInPlace(childWithNull, 2); // dest hasNullKey was false (L166)
		assertEquals(1, destNoNull.count(null));
		//    (c) addAndClipInPlace when child has a key with count == 0 (L175)
		StringIntCounterMap childZeroKey = new StringIntCounterMap();
		childZeroKey.increment("z");
		childZeroKey.mergeMinInPlace(new StringIntCounterMap()); // sets count("z") == 0
		destNoNull.addAndClipInPlace(childZeroKey, 2);
		assertEquals(0, destNoNull.count("z"));
		//    (d) clipExisting when hasNullKey=true & nullCount <= clip (L191)
		destNoNull.addAndClipInPlace(childZeroKey, 1); // triggers clipExisting(1) with nullCount == 1 <= 1
		assertEquals(1, destNoNull.count(null));
		//    (e) mergeMaxInPlace with child nullCount <= 2 (L211 false) and mergeMinInPlace with child nullCount >= nullCount (L245 false)
		StringIntCounterMap destSmallNull = new StringIntCounterMap();
		destSmallNull.increment(null);
		destSmallNull.mergeMaxInPlace(childWithNull);
		assertEquals(1, destSmallNull.count(null));
		destSmallNull.mergeMinInPlace(childWithNull);
		assertEquals(1, destSmallNull.count(null));

		// 5. RuleFunction: LegacyElementFrequenciesFallback returning valid result (L393 false -> L397!)
		//    DOT node triggers DirectGrammarAstWalker.UnsupportedAstShape, while ElementFrequenciesVisitor walks DOT cleanly!
		AltAST dotAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		GrammarAST dotNode = new GrammarAST(new CommonToken(ANTLRParser.DOT, "."));
		dotNode.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "M")));
		TerminalAST aTerm = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		aTerm.g = g;
		dotNode.addChild(aTerm);
		dotAlt.addChild(dotNode);
		Tuple2<FrequencySet<String>, FrequencySet<String>> legacyOk = sRf.getElementFrequenciesForAlt(dotAlt);
		assertEquals(1, legacyOk.getItem1().count("A"));
		assertEquals(1, legacyOk.getItem2().count("A"));

		//    Also test RuleFunction custom baseContext with retvals / locals throwing UnsupportedOperationException (L170)
		Grammar bcG = buildGrammar("grammar BcRetLoc; base : A ; derived options { baseContext = base; } : A ; A : 'a' ;");
		Rule derived = bcG.getRule("derived");
		CodeGenerator bcGen = new CodeGenerator(bcG);
		ParserFactory bcPf = new ParserFactory(bcGen);
		bcPf.setController(new OutputModelController(bcPf));
		derived.retvals = new org.antlr.v4.tool.AttributeDict(org.antlr.v4.tool.AttributeDict.DictType.RET);
		try {
			new RuleFunction(bcPf, derived);
			fail("Expected UnsupportedOperationException for retvals on custom baseContext");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("customized fields"));
		}
		derived.retvals = null;
		derived.locals = new org.antlr.v4.tool.AttributeDict(org.antlr.v4.tool.AttributeDict.DictType.LOCAL);
		try {
			new RuleFunction(bcPf, derived);
			fail("Expected UnsupportedOperationException for locals on custom baseContext");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("customized fields"));
		}

		// 6. DirectElementFrequencies.computeForAlt returning null (L55-56) & addCount when minCur == MIN_SENTINEL (L133)
		//    and DirectElementFrequencies when top != 0
		java.lang.reflect.Constructor<DirectElementFrequencies> defCtor =
			DirectElementFrequencies.class.getDeclaredConstructor(Grammar.class);
		defCtor.setAccessible(true);
		DirectElementFrequencies def = defCtor.newInstance(g);
		// Calling tokenRef before enterAlternative hits addCount with minStack[0] == MIN_SENTINEL (L133 false branch!)
		def.tokenRef(aTerm);
		Field fsField = DirectElementFrequencies.class.getDeclaredField("freqStack");
		fsField.setAccessible(true);
		assertEquals(1, ((StringIntCounterMap[]) fsField.get(def))[0].count("A"));

		// 7. OutputFile.UNSCOPED_ACTION_FILTER with null ActionAST (L28)
		assertFalse(OutputFile.UNSCOPED_ACTION_FILTER.test(null));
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
