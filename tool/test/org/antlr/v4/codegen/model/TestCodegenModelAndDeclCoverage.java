/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.codegen.*;
import org.antlr.v4.codegen.CodegenTestSupport.ConfigurableJavaTarget;
import org.antlr.v4.codegen.CodegenTestSupport.TargetFlag;
import org.antlr.v4.codegen.model.chunk.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.*;
import org.antlr.v4.runtime.misc.*;
import org.antlr.v4.tool.*;
import org.antlr.v4.tool.ast.*;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * Unit tests for {@code org.antlr.v4.codegen.model} and {@code model.decl}:
 * {@link RuleFunction}, {@link Choice}/{@code LL1*}/{@link Loop},
 * {@link MatchSet}, {@link FlatActionCase}, {@link SemPred},
 * {@link Recognizer}, {@link SerializedATN}, {@link StructDecl},
 * {@link CodeBlock}, {@link OutputFile}/{@link ListenerFile}/{@link VisitorFile},
 * {@link BlankOutputModelFactory}, and {@link CodeGeneratorExtension}.
 */
public class TestCodegenModelAndDeclCoverage {

	@Test
	public void testRuleFunctionModifiersOverloadsEffectiveContextBaseContextAndFallback() throws Exception {
		Grammar g = buildGrammar(
			"grammar RfCov;\nstart[int a] returns [int r] locals [int loc] : sub A B ;\n" +
			"sub : A # LblA | B # LblB ;\nemptyR : ;\nlr : lr '+' lr | A ;\nA : 'a' ; B : 'b' ;");
		installQuietListener(g.tool, new ArrayList<ANTLRMessage>(), null);

		Rule startRule = g.getRule("start");
		startRule.modifiers = Collections.singletonList(ast(ANTLRParser.PUBLIC, "public"));
		CodeGenerator noOverloadGen = new CodeGenerator(g) {
			@Override public Target getTarget() {
				return new ConfigurableJavaTarget(this).set(TargetFlag.OVERLOADED_METHODS, false);
			}
		};
		OutputModelController noOvCtrl = createController(noOverloadGen, false);
		ParserFactory noOvPf = (ParserFactory) noOvCtrl.delegate;
		RuleFunction startRf = new RuleFunction(noOvPf, startRule);
		assertEquals(Collections.singletonList("public"), startRf.modifiers);

		Rule emptyRule = g.getRule("emptyR");
		emptyRule.modifiers = Collections.emptyList();
		RuleFunction emptyRf = new RuleFunction(noOvPf, emptyRule);
		assertTrue(emptyRf.modifiers.isEmpty() && emptyRf.ruleCtx.attrs.isEmpty());
		assertNotNull(new LeftRecursiveRuleFunction(noOvPf, (LeftRecursiveRule) g.getRule("lr")).ruleCtx);

		// RULE_VARIANT_DELIMITER with supportsOverloadedMethods() == false
		GrammarAST startBlk = (GrammarAST) startRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST ruleRefAst = (GrammarAST) startBlk.getFirstDescendantWithType(ANTLRParser.RULE_REF);
		GrammarAST tokRefAst = (GrammarAST) startBlk.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		assertEquals(1, startRf.getDeclForAltElement(ruleRefAst, "sub" + ATNSimulator.RULE_VARIANT_DELIMITER + "1", true, false).size());
		assertEquals(1, startRf.getDeclForAltElement(tokRefAst, "A" + ATNSimulator.RULE_VARIANT_DELIMITER + "1", true, false).size());

		// getEffectiveRuleContext / getEffectiveAltLabelContexts delegation & self-cycle error
		final RuleFunction selfMissing = new RuleFunction(noOvPf, g.getRule("sub"));
		selfMissing.ruleCtx = null;
		selfMissing.altLabelCtxs = null;
		assertNotNull(selfMissing.getEffectiveRuleContext(noOvCtrl));
		assertNotNull(selfMissing.getEffectiveAltLabelContexts(noOvCtrl));
		final OutputModelController selfCtrl = new OutputModelController(noOvPf) {
			@Override public RuleFunction rule(Rule r) { return selfMissing; }
		};
		assertThrows(IllegalStateException.class, () -> selfMissing.getEffectiveRuleContext(selfCtrl));
		assertThrows(IllegalStateException.class, () -> selfMissing.getEffectiveAltLabelContexts(selfCtrl));

		// Custom baseContext rejects args, retvals, and locals
		Grammar bcG = buildGrammar("grammar BcCov; base : A ; derived options { baseContext = base; } : A ; A : 'a' ;");
		final Rule derived = bcG.getRule("derived");
		final ParserFactory bcPf = (ParserFactory) createController(new CodeGenerator(bcG), false).delegate;
		derived.args = startRule.args;
		assertThrows(UnsupportedOperationException.class, () -> new RuleFunction(bcPf, derived));
		derived.args = null;
		derived.retvals = new AttributeDict(AttributeDict.DictType.RET);
		assertThrows(UnsupportedOperationException.class, () -> new RuleFunction(bcPf, derived));
		derived.retvals = null;
		derived.locals = new AttributeDict(AttributeDict.DictType.LOCAL);
		assertThrows(UnsupportedOperationException.class, () -> new RuleFunction(bcPf, derived));

		// SUPPRESS_ACCESSOR removes element decls
		RuleRefAST supRef = (RuleRefAST) ruleRefAst.dupNode();
		supRef.setOption(LeftFactoringRuleTransformer.SUPPRESS_ACCESSOR, ast(ANTLRParser.ID, "true"));
		AltAST supAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		supAlt.addChild(supRef);
		assertTrue(startRf.getDeclsForAllElements(Collections.singletonList(supAlt)).isEmpty());

		// LegacyElementFrequenciesFallback: DOT valid fallback + malformed/empty AST recovery
		AltAST dotAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		TerminalAST aTerm = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		aTerm.g = g;
		dotAlt.addChild(ast(ANTLRParser.DOT, ".", ast(ANTLRParser.ID, "M"), aTerm));
		Tuple2<FrequencySet<String>, FrequencySet<String>> dotFreq = startRf.getElementFrequenciesForAlt(dotAlt);
		assertEquals(1, dotFreq.getItem1().count("A"));
		assertEquals(1, dotFreq.getItem2().count("A"));

		PrintStream prevErr = System.err;
		System.setErr(new PrintStream(new ByteArrayOutputStream()));
		try {
			AltAST malformed = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
			malformed.addChild(ast(ANTLRParser.INT, "99"));
			assertNotNull(startRf.getElementFrequenciesForAlt(malformed));
			Tuple2<FrequencySet<String>, FrequencySet<String>> empty = startRf.getElementFrequenciesForAlt(
				new AltAST(new CommonToken(ANTLRParser.INT, "0")));
			assertTrue(empty.getItem1().isEmpty() && empty.getItem2().isEmpty());
		}
		finally {
			System.setErr(prevErr);
		}
	}

	@Test
	public void testLl1ChoicesLoopsSingleTokenExtractionMatchSetAndFlatAction() throws Exception {
		Grammar g = buildGrammar(
			"grammar Ll1Mod;\ns : A B | C D ;\nopt1 : (A)? ;\nopt2 : (A | B)? ;\n" +
			"star1 : (A)* ;\nstar2 : (A | B)* ;\nsetR : (A | B) (A | B | C) ;\nA:'a'; B:'b'; C:'c'; D:'d';");
		CodeGenerator gen = new CodeGenerator(g);
		OutputModelController ctrl = createController(gen, false);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
		Rule sRule = g.getRule("s");
		RuleFunction sRf = pf.rule(sRule);
		ctrl.currentRule.push(sRf);

		TerminalAST tokA = (TerminalAST) g.getRule("opt1").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		TerminalAST tokB = (TerminalAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(1);
		GrammarAST opt1Ast = (GrammarAST) g.getRule("opt1").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST opt2Ast = (GrammarAST) g.getRule("opt2").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		GrammarAST star1Ast = (GrammarAST) g.getRule("star1").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST star2Ast = (GrammarAST) g.getRule("star2").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST sBlkAst = (GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);

		CodeBlockForAlt altA = new CodeBlockForAlt(pf), altB = new CodeBlockForAlt(pf);
		altA.addOp(new MatchToken(pf, tokA));
		altB.addOp(new MatchToken(pf, tokB));

		// LL1StarBlockSingleAlt
		LL1StarBlockSingleAlt starM = new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(altA));
		assertNotNull(starM.getSingleTokenMatch());
		starM.label = new TokenDecl(pf, "lbl");
		assertNull(starM.getSingleTokenMatch());
		starM.label = null;
		starM.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		assertNull(starM.getSingleTokenMatch());
		assertNull(starM.getFusedSyncLaVar());
		starM.preamble = Collections.emptyList();
		assertNotNull(starM.getSingleTokenMatch());
		starM.iteration = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it"));
		assertNull(starM.getSingleTokenMatch());
		assertNull(starM.getFusedIterSyncLaVar());
		starM.iteration = Collections.emptyList();
		assertNotNull(starM.getSingleTokenMatch());

		assertNull(new LL1StarBlockSingleAlt(pf, star2Ast, Collections.singletonList(altA)).getSingleTokenMatch());
		assertNull(new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(altB)).getSingleTokenMatch());

		LL1StarBlockSingleAlt starNoExpr = new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(altA));
		starNoExpr.loopExpr = null;
		assertNull(starNoExpr.getFusedSyncLaVar());
		starNoExpr.iteration = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it"));
		assertNull(starNoExpr.getFusedSyncLaVar());

		LL1StarBlockSingleAlt starLbl = new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(altA));
		starLbl.label = new TokenDecl(pf, "sl");
		starLbl.addPreambleOp(new CaptureNextToken(pf, "p"));
		assertNotNull(starLbl.loopExpr);
		starLbl.addIterationOp(new CaptureNextToken(pf, "it"));

		LL1StarBlockSingleAlt starIterOnly = new LL1StarBlockSingleAlt(pf, star1Ast, Collections.singletonList(altA));
		starIterOnly.preamble = null;
		starIterOnly.iteration = new ArrayList<SrcOp>(Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it")));
		assertNull(starIterOnly.getSingleTokenMatch());
		starIterOnly.preamble = new ArrayList<SrcOp>();
		starIterOnly.addIterationOp(new CaptureNextToken(pf, "it2"));
		assertNotNull(starIterOnly.loopExpr);

		// Disabled target flags for LL1StarBlockSingleAlt, FlatActionCase, MatchSet
		CodeGenerator noCompactGen = new CodeGenerator(g) {
			@Override public Target getTarget() {
				return new ConfigurableJavaTarget(this)
					.set(TargetFlag.COMPACT_SINGLE_TOKEN_STAR_LOOP, false)
					.set(TargetFlag.COMPACT_ALT_BLOCKS, false)
					.set(TargetFlag.FUSED_STATE_MATCH, false);
			}
		};
		OutputModelController noCsCtrl = createController(noCompactGen, false);
		ParserFactory noCsPf = (ParserFactory) noCsCtrl.delegate;
		noCsCtrl.currentRule.push(noCsPf.rule(sRule));
		assertNull(new LL1StarBlockSingleAlt(noCsPf, star1Ast, Collections.singletonList(altA)).getSingleTokenMatch());
		assertFalse(new FlatActionCase(noCsPf, 0, new Action(noCsPf, sRf.ruleCtx, "x = 1;")).singleLine);
		GrammarAST setAst = (GrammarAST) g.getRule("setR").ast.getFirstDescendantWithType(ANTLRParser.SET);
		assertNull(new MatchSet(noCsPf, setAst).compactSetT1);
		assertNotNull(new MatchSet(pf, setAst).compactSetT1);

		// FlatActionCase edge cases
		assertFalse(new FlatActionCase(pf, 0, null).singleLine);
		for (List<ActionChunk> chunks : Arrays.<List<ActionChunk>>asList(null, Collections.<ActionChunk>emptyList(),
			Collections.<ActionChunk>singletonList(new ActionText(null, "a();\rb();")),
			Collections.<ActionChunk>singletonList(new ActionText(null, "a(); // c")),
			Collections.<ActionChunk>singletonList(new ActionText(null, null)))) {
			Action a = new Action(pf, (ActionAST) null);
			a.chunks = chunks;
			assertFalse(new FlatActionCase(pf, 0, a).singleLine);
		}

		// LL1OptionalBlockSingleAlt, OptionalBlock, StarBlock, Loop, LL1Loop
		LL1OptionalBlockSingleAlt optM = new LL1OptionalBlockSingleAlt(pf, opt1Ast, Collections.singletonList(altA));
		assertNotNull(optM.getSingleTokenMatch());
		optM.label = new TokenDecl(pf, "ol");
		assertNull(optM.getSingleTokenMatch());
		optM.label = null;
		optM.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "op"));
		assertNull(optM.getSingleTokenMatch());
		assertNull(optM.getFusedSyncLaVar());
		optM.preamble = Collections.emptyList();
		assertNotNull(optM.getSingleTokenMatch());
		optM.expr = null;
		assertNull(optM.getFusedSyncLaVar());
		LL1OptionalBlockSingleAlt optLbl = new LL1OptionalBlockSingleAlt(pf, opt1Ast, Collections.singletonList(altA));
		optLbl.label = new TokenDecl(pf, "ol");
		optLbl.addPreambleOp(new CaptureNextToken(pf, "p1"));
		assertNotNull(optLbl.expr);
		optLbl.addPreambleOp(new CaptureNextToken(pf, "p2"));
		assertNull(new LL1OptionalBlockSingleAlt(pf, opt2Ast, Collections.singletonList(altA)).getSingleTokenMatch());
		assertNull(new LL1OptionalBlockSingleAlt(pf, opt1Ast, Collections.singletonList(altB)).getSingleTokenMatch());

		OptionalBlock ob = new OptionalBlock(pf, opt1Ast, Collections.singletonList(altA));
		assertNotNull(ob.getSingleTokenMatch());
		ob.label = new TokenDecl(pf, "ol");
		assertNull(ob.getSingleTokenMatch());
		ob.label = null;
		ob.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		assertNull(ob.getSingleTokenMatch());
		ob.preamble = Collections.emptyList();
		assertNotNull(ob.getSingleTokenMatch());
		ob.preamble = null;
		assertNotNull(ob.getSingleTokenMatch());

		StarBlock sb = new StarBlock(pf, star1Ast, Collections.singletonList(altA));
		assertNotNull(sb.getSingleTokenMatch());
		sb.iteration = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "it"));
		assertNull(sb.getSingleTokenMatch());
		sb.iteration = Collections.emptyList();
		assertNotNull(sb.getSingleTokenMatch());
		sb.iteration = null;
		sb.addIterationOp(new CaptureNextToken(pf, "it1"));
		sb.addIterationOp(new CaptureNextToken(pf, "it2"));
		assertEquals(2, sb.iteration.size());
		starM.preamble = new ArrayList<SrcOp>();
		starM.iteration = null;
		starM.addIterationOp(new CaptureNextToken(pf, "it1"));
		starM.addIterationOp(new CaptureNextToken(pf, "it2"));
		assertEquals(3, starM.iteration.size());

		ParserFactory nullTestPf = new ParserFactory(gen) {
			@Override public List<SrcOp> getLL1Test(IntervalSet look, GrammarAST blkAST) { return Collections.emptyList(); }
		};
		OutputModelController nullTestCtrl = new OutputModelController(nullTestPf);
		nullTestPf.setController(nullTestCtrl);
		nullTestCtrl.currentRule.push(nullTestPf.rule(sRule));
		LL1StarBlockSingleAlt starNullTest = new LL1StarBlockSingleAlt(nullTestPf, star1Ast, Collections.singletonList(altA));
		assertNull(starNullTest.addCodeForLoopLookaheadTempVar(IntervalSet.of(1)));
		assertNull(starNullTest.addCodeForLookaheadTempVar(IntervalSet.of(1)));

		// Choice.extractSingleTokenMatch
		assertNull(Choice.extractSingleTokenMatch(null));
		assertNull(Choice.extractSingleTokenMatch(Arrays.asList(altA, altB)));
		assertNull(Choice.extractSingleTokenMatch(Collections.<CodeBlockForAlt>singletonList(null)));
		CodeBlockForAlt cLoc = new CodeBlockForAlt(pf);
		cLoc.addLocalDecl(new TokenDecl(pf, "A"));
		CodeBlockForAlt cPre = new CodeBlockForAlt(pf);
		cPre.addPreambleOp(new CaptureNextToken(pf, "p"));
		CodeBlockForAlt cEmpty = new CodeBlockForAlt(pf);
		cEmpty.ops = Collections.emptyList();
		CodeBlockForAlt cNullOp = new CodeBlockForAlt(pf);
		cNullOp.ops = Collections.<SrcOp>singletonList(null);
		CodeBlockForAlt cTwo = new CodeBlockForAlt(pf);
		cTwo.addOp(new MatchToken(pf, tokA));
		cTwo.addOp(new MatchToken(pf, tokB));
		CodeBlockForAlt cLbl = new CodeBlockForAlt(pf);
		MatchToken mtLbl = new MatchToken(pf, tokA);
		mtLbl.labels = Collections.<Decl>singletonList(new TokenDecl(pf, "x"));
		cLbl.addOp(mtLbl);
		CodeBlockForAlt cEof = new CodeBlockForAlt(pf);
		MatchToken mtEof = new MatchToken(pf, tokA);
		mtEof.isEOF = true;
		cEof.addOp(mtEof);
		CodeBlockForAlt cNullName = new CodeBlockForAlt(pf);
		MatchToken mtNn = new MatchToken(pf, tokA);
		mtNn.name = null;
		cNullName.addOp(mtNn);
		CodeBlockForAlt cZero = new CodeBlockForAlt(pf);
		MatchToken mtZ = new MatchToken(pf, tokA);
		mtZ.ttype = 0;
		cZero.addOp(mtZ);
		for (CodeBlockForAlt bad : Arrays.asList(cLoc, cPre, cEmpty, cNullOp, cTwo, cLbl, cEof, cNullName, cZero)) {
			assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(bad)));
		}
		CodeBlockForAlt emptyLocPre = new CodeBlockForAlt(pf);
		emptyLocPre.locals = new OrderedHashSet<Decl>();
		emptyLocPre.preamble = Collections.emptyList();
		MatchToken nullLblMt = new MatchToken(pf, tokA);
		nullLblMt.labels = null;
		emptyLocPre.addOp(nullLblMt);
		assertNotNull(Choice.extractSingleTokenMatch(Collections.singletonList(emptyLocPre)));

		// LL1AltBlock.maybeBuildCompactAltTests & LL1OptionalBlock
		LL1AltBlock ll1Alt = new LL1AltBlock(pf, sBlkAst, Arrays.asList(altA, altB));
		IntervalSet wide = new IntervalSet();
		for (int v : new int[]{1, 70, 140, 210, 280}) wide.add(v);
		IntervalSet pair1 = IntervalSet.of(1), pair2 = IntervalSet.of(2);
		pair1.add(70);
		pair2.add(71);
		Object[][] rejectedCases = {
			{null, 2}, {new IntervalSet[]{new IntervalSet(), IntervalSet.of(1)}, 2},
			{new IntervalSet[]{IntervalSet.of(1), IntervalSet.of(2)}, 4},
			{new IntervalSet[]{IntervalSet.of(1)}, 0}, {new IntervalSet[]{IntervalSet.of(1)}, 2},
			{new IntervalSet[]{null, IntervalSet.of(1)}, 2}, {new IntervalSet[]{wide, IntervalSet.of(2)}, 2},
			{new IntervalSet[]{IntervalSet.of(1), IntervalSet.of(2), IntervalSet.of(3)}, 3},
			{new IntervalSet[]{pair1, pair2}, 2}
		};
		for (Object[] c : rejectedCases) {
			ll1Alt.altTests = null;
			ll1Alt.maybeBuildCompactAltTests(pf, sBlkAst, (IntervalSet[]) c[0], (Integer) c[1]);
			assertNull(ll1Alt.altTests);
		}
		ctrl.currentRule.clear();
		ll1Alt.maybeBuildCompactAltTests(pf, sBlkAst, new IntervalSet[]{IntervalSet.of(1), IntervalSet.of(2)}, 2);
		assertNotNull(ll1Alt.altTests);
		ctrl.currentRule.push(sRf);
		assertEquals(2, new LL1OptionalBlock(pf, sBlkAst, Arrays.asList(altA, altB)).altLook.size());
	}

	@Test
	public void testRecognizerSemPredSerializedAtnDeclsFilesAndBlankFactory() throws Exception {
		Grammar g = buildGrammar("grammar ModCov;\n@header { /* hdr */ }\ns : {true}? A # AltOne | B # AltTwo ;\nA:'a'; B:'b';");
		OutputModelController ctrl = createController(new CodeGenerator(g), false);
		ParserFactory factory = (ParserFactory) ctrl.delegate;
		ctrl.buildParserOutputModel(false);
		Rule sRule = g.getRule("s");
		RuleFunction sRf = factory.rule(sRule);
		ctrl.currentRule.push(sRf);

		// Recognizer packing & null fileName
		Class<?>[] packArgs = {List.class, int.class};
		assertEquals("\"\"", invokeStatic(Recognizer.class, "packTargetStringLiterals", packArgs, null, 80));
		assertEquals("\"\"", invokeStatic(Recognizer.class, "packTargetStringLiterals", packArgs, Collections.emptyList(), 80));
		char[] huge = new char[20005];
		Arrays.fill(huge, 'a');
		for (String bad : new String[]{null, "x", "ab", "\"\"", "\"unclosed", "\"a\0b\"", "\"a\\0b\"", "\"a\\uuuu0000b\"", "\"" + new String(huge) + "\""}) {
			assertNull(invokeStatic(Recognizer.class, "packTargetStringLiterals", packArgs, Collections.singletonList(bad), 80));
		}
		for (String ok : new String[]{"\"a\\u0041b\\n\"", "\"trailing\\\\\"", "\"a\\u00\"", "\"a\\u\"", "\"a\\\""}) {
			assertNotNull(invokeStatic(Recognizer.class, "packTargetStringLiterals", packArgs, Collections.singletonList(ok), 80));
		}
		Grammar nfG = buildGrammar("grammar NullFn; s : A ; A : 'a' ;");
		nfG.fileName = null;
		assertNull(((ParserFile) createController(new CodeGenerator(nfG), false).buildParserOutputModel(false)).parser.grammarFileName);
		assertNotNull(new Parser(factory, new ParserFile(factory, "ModCovParser.java")).symbolicNames);

		// SemPred non-curly text
		ActionAST realPred = (ActionAST) sRule.ast.getFirstDescendantWithType(ANTLRParser.SEMPRED);
		for (String txt : new String[]{"flag", "{flag"}) {
			ActionAST pAst = new ActionAST(new CommonToken(ANTLRParser.SEMPRED, txt));
			pAst.atnState = realPred.atnState;
			assertEquals("\"" + txt + "\"", new SemPred(factory, pAst).predicate);
		}

		// SerializedATN.buildExactUtf8Segments (all UTF-8 widths, empty, exact 10, exact split at line.length()==0 and >0)
		Class<?>[] segArgs = {int[].class, Target.class};
		Target target = factory.getTarget();
		assertEquals(1, ((List<?>) invokeStatic(SerializedATN.class, "buildExactUtf8Segments", segArgs, new int[0], target)).size());
		assertEquals(1, ((List<?>) invokeStatic(SerializedATN.class, "buildExactUtf8Segments", segArgs,
			new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, target)).size());

		int[] mixed = new int[23000];
		for (int i = 0; i < mixed.length; i++) {
			mixed[i] = (i == 0) ? 0 : (i == 1 ? 0x41 : (i == 2 ? 0x100 : (i == 3 ? -1 : 0x1000)));
		}
		assertTrue(((List<?>) invokeStatic(SerializedATN.class, "buildExactUtf8Segments", segArgs, mixed, target)).size() >= 2);

		int[] exactBoundary = new int[21846];
		Arrays.fill(exactBoundary, 0x1000);
		assertEquals(2, ((List<?>) invokeStatic(SerializedATN.class, "buildExactUtf8Segments", segArgs,
			exactBoundary, target)).size());

		int[] exactEmptyLine = new int[21851];
		Arrays.fill(exactEmptyLine, 0, 8, 0x41);
		Arrays.fill(exactEmptyLine, 8, exactEmptyLine.length, 0x1000);
		assertEquals(2, ((List<?>) invokeStatic(SerializedATN.class, "buildExactUtf8Segments", segArgs,
			exactEmptyLine, target)).size());

		// StructDecl, AltLabelStructDecl, ContextGetterDecl, Decl, CodeBlock, SrcOp, Action
		AltLabelStructDecl a1 = new AltLabelStructDecl(factory, sRule, "AltOne");
		AltLabelStructDecl a2 = new AltLabelStructDecl(factory, sRule, "AltOne");
		AltLabelStructDecl a3 = new AltLabelStructDecl(factory, sRule, "AltTwo");
		assertTrue(a1.hashCode() == a2.hashCode() && a1.equals(a1) && a1.equals(a2) && !a1.equals(a3) && !a1.equals("x"));

		StructDecl sd = new StructDecl(factory, sRule);
		assertTrue(sd.isEmpty());
		sd.addDecl(new TokenTypeDecl(factory, "_la"));
		assertFalse(sd.isEmpty());
		sd.addExtensionMember(new Action(factory, (ActionAST) null));
		sd.implementInterface(new Action(factory, (ActionAST) null));
		sd.implementInterface(new Action(factory, (ActionAST) null));
		assertEquals(1, sd.extensionMembers.size());
		assertEquals(2, sd.interfaces.size());

		ContextTokenGetterDecl tg1 = new ContextTokenGetterDecl(factory, "A", false);
		ContextTokenGetterDecl tg2 = new ContextTokenGetterDecl(factory, "A", false);
		ContextTokenGetterDecl tgDiff = new ContextTokenGetterDecl(factory, "B", false);
		ContextTokenListIndexedGetterDecl tgIdx = new ContextTokenListIndexedGetterDecl(factory, "A");
		ContextRuleGetterDecl rg1 = new ContextRuleGetterDecl(factory, "A", "AContext", false);
		TokenDecl td = new TokenDecl(factory, "A");
		assertTrue(tg1.equals(tg1) && tg1.equals(tg2) && tg1.equals(rg1));
		assertFalse(tg1.equals(tgIdx) || tg1.equals(tgDiff) || tg1.equals("str") || tg1.equals(td) || td.equals("str") || td.equals(tg1));

		CodeBlock cb = new CodeBlock(factory);
		cb.addLocalDecl(td);
		cb.addLocalDecl(new TokenDecl(pf(factory), "B"));
		cb.addPreambleOp(new CaptureNextToken(factory, "p1"));
		cb.addPreambleOp(new CaptureNextToken(factory, "p2"));
		cb.addOp(new CaptureNextToken(factory, "o1"));
		cb.insertOp(0, new CaptureNextToken(factory, "o0"));
		cb.addOps(Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "o2")));
		assertEquals(3, cb.ops.size());
		CodeBlock cb2 = new CodeBlock(factory);
		cb2.insertOp(0, new CaptureNextToken(factory, "first"));
		CodeBlock cb3 = new CodeBlock(factory);
		cb3.addOps(Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "bulk")));
		assertTrue(cb2.ops.size() == 1 && cb3.ops.size() == 1);

		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(factory, sRule.alt[1]);
		oa.altLabel = "AltOne";
		assertSame(oa, oa.getOuterMostAltCodeBlock());
		assertEquals("AltOne", oa.getContextName());
		oa.altLabel = null;
		assertEquals("s", oa.getContextName());
		cb.enclosingBlock = null;
		assertEquals("s", cb.getContextName());

		assertEquals(1, new Action(factory, sRf.ruleCtx, "int y = 2;").chunks.size());
		ctrl.currentRule.clear();
		assertEquals(1, new Action(factory, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int x = 1; }"))).chunks.size());
		assertEquals(1, new Action(factory, sRf.ruleCtx, "int z = 3;").chunks.size());

		// OutputFile, ListenerFile, VisitorFile
		assertFalse(OutputFile.UNSCOPED_ACTION_FILTER.test(null));
		assertNull(OutputFile.normalizeGrammarFileName(null));
		assertEquals("a/b/T.g4", OutputFile.normalizeGrammarFileName("a\\b\\T.g4"));
		g.tool.genPackage = "org.example.pkg";
		ListenerFile lf = new ListenerFile(factory, "ModCovListener.java");
		VisitorFile vf = new VisitorFile(factory, "ModCovVisitor.java");
		assertTrue("org.example.pkg".equals(lf.genPackage) && "org.example.pkg".equals(vf.genPackage) && lf.header != null && vf.header != null);
		ParserFactory scopedPf = (ParserFactory) createController(new CodeGenerator(
			buildGrammar("grammar ScopedHdr; @parser::header { /* parser-only */ } s : A ; A : 'a' ;")), false).delegate;
		assertNull(new ListenerFile(scopedPf, "ScopedHdrListener.java").header);
		assertNull(new VisitorFile(scopedPf, "ScopedHdrVisitor.java").header);

		// BlankOutputModelFactory, CodeGeneratorExtension & model constructors
		StubBlankFactory blank = new StubBlankFactory(null);
		CodeGeneratorExtension ext = new CodeGeneratorExtension(blank);
		List<SrcOp> ops = new ArrayList<SrcOp>();
		assertTrue(ext.parserFile(null) == null && ext.parser(null) == null && ext.lexerFile(null) == null
			&& ext.lexer(null) == null && ext.rule(null) == null && ext.alternative(null, true) == null
			&& ext.finishAlternative(null, true) == null && ext.epsilon(null) == null
			&& ext.getChoiceBlock(null) == null && ext.getEBNFBlock(null) == null && !ext.needsImplicitLabel(null, null));
		assertTrue(ext.rulePostamble(ops) == ops && ext.ruleRef(ops) == ops && ext.tokenRef(ops) == ops
			&& ext.set(ops) == ops && ext.stringRef(ops) == ops && ext.wildcard(ops) == ops
			&& ext.action(ops) == ops && ext.sempred(ops) == ops);
		assertTrue(blank.parserFile("f") == null && blank.parser(null) == null && blank.rule(null) == null
			&& blank.rulePostamble(null, null) == null && blank.lexerFile("f") == null && blank.lexer(null) == null
			&& blank.alternative(null, true) == null && blank.finishAlternative(null, null) == null
			&& blank.epsilon(null, true) == null && blank.ruleRef(null, null, null) == null
			&& blank.tokenRef(null, null, null) == null && blank.stringRef(null, null) == null
			&& blank.set(null, null, false) == null && blank.wildcard(null, null) == null
			&& blank.action(null) == null && blank.sempred(null) == null && blank.getChoiceBlock(null, null, null) == null
			&& blank.getEBNFBlock(null, null) == null && blank.getLL1ChoiceBlock(null, null) == null
			&& blank.getComplexChoiceBlock(null, null) == null && blank.getLL1EBNFBlock(null, null) == null
			&& blank.getComplexEBNFBlock(null, null) == null && blank.getLL1Test(null, null) == null
			&& !blank.needsImplicitLabel(null, null) && blank.getRoot() == null && blank.getCurrentRuleFunction() == null
			&& blank.getCurrentOuterMostAlt() == null && blank.getCurrentBlock() == null
			&& blank.getCurrentOuterMostAlternativeBlock() == null && blank.getCodeBlockLevel() == 0
			&& blank.getTreeLevel() == 0 && blank.getGenerator() == null && blank.getTarget() == null
			&& blank.getGrammar() == null && blank.getController() == null);

		Grammar gRaw = new Grammar("grammar T; r : 'a' ;");
		gRaw.atn = new ATN(ATNType.PARSER, 100);
		gRaw.atn.ruleToStartState = new RuleStartState[10];
		StubBlankFactory bf = new StubBlankFactory(gRaw);
		RuleAST rAst = new RuleAST(new CommonToken(1, "r"));
		rAst.setOption("baseContext", ast(1, "base"));
		Rule rawR = new Rule(gRaw, "r", rAst, 0);
		ExceptionClause exc = new ExceptionClause(bf,
			new ActionAST(new CommonToken(1, "C")), new ActionAST(new CommonToken(2, "e")));
		assertTrue(exc.catchArg != null && exc.catchAction != null);
		ThrowEarlyExitException earlyExit = new ThrowEarlyExitException(bf, ast(1, "STAR"), null);
		assertEquals("STAR", earlyExit.ast.getText());
		ArgAction argAct = new ArgAction(bf, new ActionAST(new CommonToken(1, "x=1;")), "MyRule");
		assertEquals("MyRule", argAct.ctxType);
		assertEquals("myList", new ElementListDecl(bf, "myList").name);
		assertEquals("r", new LeftFactoredRuleFunction(bf, rawR).name);
		assertEquals("r", new LeftUnfactoredRuleFunction(bf, rawR).name);
		Decl decl = new Decl(bf, "myDecl");
		assertEquals("myDecl", decl.name);
		assertNull(decl.decl);
	}

	@Test
	public void testJavaTargetSubclassEncodeOverrideHonoredBySerializedATN() throws Exception {
		Grammar g = buildGrammar("grammar SubEsc; s : 'a' ;");
		CodeGenerator gen = new CodeGenerator(g);
		final org.antlr.v4.codegen.target.JavaTarget customTarget = new org.antlr.v4.codegen.target.JavaTarget(gen) {
			@Override
			public String encodeIntAsCharEscape(int v) {
				return "<" + v + ">";
			}
		};
		CodeGenerator customGen = new CodeGenerator(g) {
			@Override public Target getTarget() { return customTarget; }
		};
		OutputModelController ctrl = createController(customGen, false);
		SerializedATN satn = new SerializedATN(ctrl.delegate, g.atn, Arrays.asList(g.getRuleNames()));
		List<String[]> segments = satn.getCompactSegments();
		assertNotNull(segments);
		assertFalse(segments.isEmpty());
		StringBuilder joined = new StringBuilder();
		for (String[] seg : segments) {
			for (String line : seg) {
				joined.append(line);
			}
		}
		assertTrue(joined.toString().startsWith("<"));
		StringBuilder serJoined = new StringBuilder();
		for (String entry : satn.serialized) {
			serJoined.append(entry);
		}
		assertEquals(serJoined.toString(), joined.toString());
	}

	private static ParserFactory pf(ParserFactory f) { return f; }

	private static final class StubBlankFactory extends BlankOutputModelFactory {
		private OutputModelController controller;
		private final Grammar grammar;
		StubBlankFactory(Grammar g) { this.grammar = g; }
		@Override public void setController(OutputModelController c) { this.controller = c; }
		@Override public OutputModelController getController() { return controller; }
		@Override public Target getTarget() { return null; }
		@Override public Grammar getGrammar() { return grammar; }
		@Override public OutputModelObject getRoot() { return null; }
		@Override public RuleFunction getCurrentRuleFunction() { return null; }
		@Override public Alternative getCurrentOuterMostAlt() { return null; }
		@Override public CodeBlock getCurrentBlock() { return null; }
		@Override public CodeBlockForOuterMostAlt getCurrentOuterMostAlternativeBlock() { return null; }
		@Override public int getCodeBlockLevel() { return 0; }
		@Override public int getTreeLevel() { return 0; }
		@Override public CodeGenerator getGenerator() { return null; }
	}
}
