/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.FlatCstRuleEmitter.EmitContext;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.ExceptionClause;
import org.antlr.v4.codegen.model.InlineOpGroup;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchNotSet;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.OutlinedAltCall;
import org.antlr.v4.codegen.model.OutlinedAltHelper;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.PlusBlock;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.TestSetInline;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarASTWithOptions;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.junit.Test;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-4 deep branch and tail-line coverage tests for
 * {@link FlatCstChoiceEmitter}, {@link FlatCstOpEmitter},
 * {@link FlatCstRuleEmitter}, {@link FlatCstActionLoweringHelper},
 * {@link FlatCstBroadEligibilityHelper}, {@link FlatCstEligibilityAnalyzer},
 * and {@link GreenCstCodeGenSupport}.
 */
public class TestCovCodegenIter4FlatAndGreen {

	private static final class BuiltModel {
		final Tool tool;
		final List<String> infos;
		final Grammar g;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Tool tool, List<String> infos, Grammar g, ParserFactory factory, ParserFile file) {
			this.tool = tool;
			this.infos = infos;
			this.g = g;
			this.factory = factory;
			this.file = file;
		}
	}

	private static BuiltModel buildModel(String grammarText, String... args) {
		final List<String> infos = new ArrayList<String>();
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { infos.add(msg); }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		return new BuiltModel(tool, infos, g, pf, file);
	}

	@Test
	public void testFlatCstChoiceOpRuleAndActionLoweringTailBranches() throws Exception {
		String gText =
			"grammar FlatTail;\n" +
			"start : argRule[1] callLr plusMulti setRule optMulti EOF ;\n" +
			"argRule[int p] : A { int q = $p; } ;\n" +
			"callLr : lrExpr ;\n" +
			"lrExpr : lrExpr '+' lrExpr | A ;\n" +
			"plusMulti : (A B | A C)+ ;\n" +
			"setRule : (A | B) C | D E ;\n" +
			"optMulti : (A | B | C | D | E)? ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e';\n";
		BuiltModel m = buildModel(gText, "-flat-cst");
		ParserFactory pf = m.factory;
		RuleFunction startRf = m.file.parser.funcs.get(0);
		FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
		assertTrue(plan.hasAnyEntry());

		// 1) FlatCstActionLoweringHelper: ArgRef valid & unknown + emitFlatChunks(ArgRef)
		Set<String> argsAndLocals = new HashSet<String>(Collections.singleton("p"));
		Set<String> empty = Collections.<String>emptySet();
		Set<String> roOut = new HashSet<String>();
		Action validArgAct = new Action(pf, (ActionAST) null);
		validArgAct.chunks = Collections.<ActionChunk>singletonList(new ArgRef(null, "p"));
		assertTrue(FlatCstActionLoweringHelper.validateAction(validArgAct, argsAndLocals, empty, empty, roOut));
		Action badArgAct = new Action(pf, (ActionAST) null);
		badArgAct.chunks = Collections.<ActionChunk>singletonList(new ArgRef(null, "missingArg"));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badArgAct, argsAndLocals, empty, empty, roOut));

		StringWriter argSw = new StringWriter();
		DirectJavaWriter argDw = new DirectJavaWriter(argSw, "\n", -1);
		FlatCstActionLoweringHelper.emitFlatChunks(argDw, validArgAct.chunks);
		assertTrue(argSw.toString().contains("p"));

		// 2) FlatCstOpEmitter remaining lines:
		//    - isSkippedFlatOp(InlineOpGroup with empty ops) -> true (line 73)
		//    - isSyntheticOrEmptyAction(Action with LocalRef non-ActionText chunk) -> false (line 98)
		//    - emitSrcOp(skippedOp) -> early return (line 168)
		//    - ThrowNoViableAlt with non-null ast.atnState (line 249)
		//    - emitArmBody(omitBraces=true, empty ops) -> false (line 290)
		//    - emitConditionExpr(non-TestSetInline SrcOp) (line 307)
		//    - emitCodeBlockForAlt with non-skipped preamble after flatRecPrimaryAltNum (lines 348-349)
		//    - emitInvokeRule targeting LeftRecursiveRule with no <p=...> option -> ", 0" (line 389)
		assertTrue(FlatCstOpEmitter.isSkippedFlatOp(new InlineOpGroup(pf, Collections.<SrcOp>emptyList())));
		Action localRefAct = new Action(pf, (ActionAST) null);
		localRefAct.chunks = Collections.<ActionChunk>singletonList(new LocalRef(null, "k"));
		assertFalse(FlatCstOpEmitter.isSkippedFlatOp(localRefAct));

		EmitContext ctx = new EmitContext(m.file.parser, m.g, startRf, false, plan);
		StringWriter sw = new StringWriter();
		DirectJavaWriter dw = new DirectJavaWriter(sw, "\n", -1);

		Action emptyAct = new Action(pf, (ActionAST) null);
		emptyAct.chunks = Collections.<ActionChunk>emptyList();
		FlatCstOpEmitter.emitSrcOp(dw, ctx, emptyAct); // line 168

		// Find a real GrammarAST with non-null atnState
		GrammarAST stateAst = null;
		InvokeRule lrInvoke = null;
		MatchToken realMatch = null;
		MatchSet realMatchSet = null;
		PlusBlock realPlus = null;
		LL1AltBlock realLl1Alt = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			List<SrcOp> stack = new ArrayList<SrcOp>(rf.code);
			while (!stack.isEmpty()) {
				SrcOp op = stack.remove(stack.size() - 1);
				if (op == null) continue;
				if (stateAst == null && op.ast != null && op.ast.atnState != null) {
					stateAst = op.ast;
				}
				if (op instanceof InvokeRule && "lrExpr".equals(((InvokeRule) op).name)) {
					lrInvoke = (InvokeRule) op;
				}
				if (op instanceof MatchToken && op.getClass() == MatchToken.class && realMatch == null) {
					realMatch = (MatchToken) op;
				}
				if (op instanceof MatchSet && !(op instanceof MatchNotSet) && realMatchSet == null) {
					realMatchSet = (MatchSet) op;
				}
				if (op instanceof PlusBlock && realPlus == null) {
					realPlus = (PlusBlock) op;
				}
				if (op instanceof LL1AltBlock && !(op instanceof LL1OptionalBlock) && realLl1Alt == null) {
					realLl1Alt = (LL1AltBlock) op;
				}
				if (op instanceof CodeBlockForAlt) {
					CodeBlockForAlt cba = (CodeBlockForAlt) op;
					if (cba.ops != null) stack.addAll(cba.ops);
					if (cba.preamble != null) stack.addAll(cba.preamble);
				}
				else if (op instanceof Choice) {
					Choice ch = (Choice) op;
					if (ch.alts != null) stack.addAll(ch.alts);
				}
			}
		}
		assertNotNull(stateAst);
		assertNotNull(lrInvoke);
		assertNotNull(realMatch);

		FlatCstOpEmitter.emitSrcOp(dw, ctx, new ThrowNoViableAlt(pf, stateAst, IntervalSet.of(1)));
		dw.nl();
		CodeBlockForAlt blankArm = new CodeBlockForAlt(pf);
		blankArm.omitBraces = true;
		blankArm.ops = Collections.<SrcOp>singletonList(emptyAct);
		assertFalse(FlatCstOpEmitter.emitArmBody(dw, ctx, blankArm));

		FlatCstOpEmitter.emitConditionExpr(dw, ctx, validArgAct);
		dw.nl();

		CodeBlockForAlt preArm = new CodeBlockForAlt(pf);
		preArm.flatRecPrimaryAltNum = 1;
		preArm.preamble = Collections.<SrcOp>singletonList(validArgAct);
		preArm.ops = Collections.<SrcOp>singletonList(realMatch);
		assertTrue(FlatCstOpEmitter.emitArmBody(dw, ctx, preArm));
		dw.nl();

		// InvokeRule on LeftRecursiveRule with plain GrammarAST (no <p=...> option) -> emits ", 0" (line 389!)
		GrammarAST savedLrAst = lrInvoke.ast;
		try {
			lrInvoke.ast = new GrammarAST(org.antlr.v4.parse.ANTLRParser.RULE_REF);
			FlatCstOpEmitter.emitSrcOp(dw, ctx, lrInvoke);
		}
		finally {
			lrInvoke.ast = savedLrAst;
		}
		dw.nl();
		assertTrue(sw.toString().contains(", 0);"));
		assertTrue(sw.toString().contains(".throwNoViableAlt(" + stateAst.atnState.stateNumber + ");"));

		// 3) FlatCstChoiceEmitter:
		//    - emitPlusBlock with c.alts.size() > 1 (lines 310-318!)
		//    - findFlatVerifiedFirstOp branches: flatRecOpAltNum > 0 (line 410), InlineOpGroup (line 415),
		//      ops == null (line 418), all-skipped ops -> first == null (line 429), verified MatchSet (line 439),
		//      getFlatVerifiedLookSets with decision < 0 (line 395)!
		CodeBlockForAlt arm1 = new CodeBlockForAlt(pf);
		arm1.ops = Collections.<SrcOp>singletonList(realMatch);
		CodeBlockForAlt arm2 = new CodeBlockForAlt(pf);
		arm2.ops = Collections.<SrcOp>singletonList(realMatch);
		assertNotNull("Expected PlusBlock in plusMulti", realPlus);
		assertNotNull("Expected LL1AltBlock in setRule", realLl1Alt);
		assertNotNull("Expected MatchSet in setRule", realMatchSet);
		List<CodeBlockForAlt> savedAlts = realPlus.alts;
		try {
			realPlus.alts = Arrays.asList(arm1, arm2);
			StringWriter plusSw = new StringWriter();
			FlatCstChoiceEmitter.emitPlusBlock(new DirectJavaWriter(plusSw, "\n", -1), ctx, realPlus);
			String ps = plusSw.toString();
			assertTrue(ps.contains("switch (_alt)"));
			assertTrue(ps.contains("throwNoViableAlt("));
		}
		finally {
			realPlus.alts = savedAlts;
		}

		// Exercise findFlatVerifiedFirstOp via emitLL1OptionalBlock with crafted arms!
		CodeBlockForAlt recOpArm = new CodeBlockForAlt(pf);
		recOpArm.flatRecOpAltNum = 1;
		recOpArm.ops = Collections.<SrcOp>singletonList(realMatch);

		CodeBlockForAlt inlineArm = new CodeBlockForAlt(pf);
		inlineArm.ops = Collections.<SrcOp>singletonList(
			new InlineOpGroup(pf, Collections.<SrcOp>singletonList(realMatch)));

		CodeBlockForAlt nullOpsArm = new CodeBlockForAlt(pf);
		nullOpsArm.ops = null;

		CodeBlockForAlt onlySkipArm = new CodeBlockForAlt(pf);
		onlySkipArm.ops = Collections.<SrcOp>singletonList(emptyAct);

		CodeBlockForAlt setArm = new CodeBlockForAlt(pf);
		setArm.ops = Collections.<SrcOp>singletonList(realMatchSet);

		LL1OptionalBlock synthOpt = new LL1OptionalBlock(pf, realLl1Alt.ast,
			Arrays.asList(recOpArm, inlineArm, nullOpsArm, onlySkipArm, setArm));
		synthOpt.altLook = Arrays.asList(
			new String[] { "A" }, new String[] { "B" }, new String[] { "C" },
			new String[] { "D" }, new String[] { "E" });
		synthOpt.decision = realLl1Alt.decision;
		StringWriter optSw = new StringWriter();
		FlatCstChoiceEmitter.emitLL1OptionalBlock(new DirectJavaWriter(optSw, "\n", -1), ctx, synthOpt);
		assertTrue(optSw.toString().contains("switch ("));

		// decision < 0 -> getFlatVerifiedLookSets returns null (line 395)
		synthOpt.decision = -1;
		FlatCstChoiceEmitter.emitLL1OptionalBlock(new DirectJavaWriter(new StringWriter(), "\n", -1), ctx, synthOpt);

		// 4) FlatCstRuleEmitter:
		//    - scanLocalNeeds on LL1OptionalBlock with non-empty altTests & empty altTests (lines 464-467!)
		//    - OutlinedAltHelper needing _alt (PlusBlock inside helper -> line 393!)
		//    - rf.exceptions containing null slot (line 345!)
		FlatCstRuleEmitter.LocalNeeds ln1 = new FlatCstRuleEmitter.LocalNeeds();
		FlatCstRuleEmitter.scanLocalNeeds(Collections.<SrcOp>singletonList(synthOpt), ln1);
		assertFalse(ln1.needsLa);

		synthOpt.altTests = Collections.singletonList(new TestSetInline(pf, null, IntervalSet.of(1), 64));
		FlatCstRuleEmitter.LocalNeeds ln2 = new FlatCstRuleEmitter.LocalNeeds();
		FlatCstRuleEmitter.scanLocalNeeds(Collections.<SrcOp>singletonList(synthOpt), ln2);
		assertTrue(ln2.needsLa);

		startRf.outlinedAltHelpers = Collections.singletonList(
			new OutlinedAltHelper(pf, "_altHelp", "StartContext", false, false, true,
				Collections.<SrcOp>singletonList(realPlus)));
		startRf.exceptions = Collections.<ExceptionClause>singletonList(null);
		List<String> renderedMethods = new ArrayList<String>();
		FlatCstRuleEmitter.emitRule(m.file.parser, m.g, startRf, plan, renderedMethods);
		boolean sawAltDecl = false;
		for (String meth : renderedMethods) {
			if (meth.contains("_altHelp_flat(") && meth.contains("int _alt;")) {
				sawAltDecl = true;
			}
		}
		assertTrue("Expected int _alt; emitted inside OutlinedAltHelper", sawAltDecl);
	}

	@Test
	public void testBroadEligibilityAnalyzerAndGreenCstStructuralTailLines() {
		// 1) FlatCstBroadEligibilityHelper & FlatCstEligibilityAnalyzer & GreenCstCodeGenSupport null/cap guards
		BuiltModel m = buildModel(
			"grammar StructCaps;\n" +
			"start : a b ;\n" +
			"a locals [int x] : {} A ;\n" +
			"b : A ;\n" +
			"A : 'a' ;\n");

		// Null rule entry in g.rules (BroadEligibility:117, EligibilityAnalyzer:136, GreenCst:100)
		// Null ATNState in g.atn.states (BroadEligibility:508)
		// Rule with null alt slot (BroadEligibility:281) & index >= MAX_FLAT_RULES (BroadEligibility:235)
		// Local attribute with null type (BroadEligibility:461)
		Rule ruleA = m.g.getRule("a");
		Rule ruleB = m.g.getRule("b");
		int savedBIdx = ruleB.index;
		int savedAlts = ruleB.numberOfAlts;
		Attribute attrX = ruleA.locals.attributes.get("x");
		String savedType = attrX.type;
		try {
			m.g.atn.states.add(null);
			attrX.type = null;

			FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
			assertFalse(plan.directEligible.contains("a"));

			// Set null rule slot & ruleB.index >= MAX_FLAT_RULES for FlatCstEligibilityAnalyzer & GreenCstCodeGenSupport
			m.g.rules.put("nullSlot", null);
			ruleB.index = FlatCstEligibilityAnalyzer.MAX_FLAT_RULES;
			FlatCstEligibilityAnalyzer.Result elig = FlatCstEligibilityAnalyzer.analyze(m.g);
			assertFalse(elig.eligible);

			// GreenCstCodeGenSupport: rule with alt count > GreenSlab.MAX_ALT_NUM (line 104!)
			ruleB.index = savedBIdx;
			Rule startR = m.g.getRule("start");
			int savedStartAlts = startR.numberOfAlts;
			try {
				startR.numberOfAlts = GreenSlab.MAX_ALT_NUM + 1;
				m.file.parser.flatCstMethods = null;
				GreenCstCodeGenSupport.populateGreenCst(m.factory, m.g, m.file.parser);
				assertNull(m.file.parser.flatCstMethods);
				assertTrue(m.infos.get(m.infos.size() - 1).contains("14-bit cap"));
			}
			finally {
				startR.numberOfAlts = savedStartAlts;
			}
		}
		finally {
			m.g.rules.remove("nullSlot");
			if (m.g.atn.states.get(m.g.atn.states.size() - 1) == null) {
				m.g.atn.states.remove(m.g.atn.states.size() - 1);
			}
			ruleB.index = savedBIdx;
			ruleB.numberOfAlts = savedAlts;
			attrX.type = savedType;
		}

		// Left-recursive rule with non-empty user action `{ int z = 1; }` hits isSyntheticLeftRecPreambleAction false
		BuiltModel lrAct = buildModel(
			"grammar LrUserAct;\n" +
			"e : e '+' { int z = 1; } e | A ;\n" +
			"A : 'a' ;\n");
		lrAct.file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(lrAct.factory, lrAct.g, lrAct.file.parser);
		assertNull(lrAct.file.parser.flatCstMethods);
	}

	@Test
	public void testFlatCstChoiceOpRuleActionLoweringAndBroadEligibilityBranches() throws Exception {
		// 1) FlatCstChoiceEmitter: skipped-only c.alts across all 6 loop/optional emitters (L133,159,177,281,290,322),
		//    altLookSets shorter than tests (L341), getFlatVerifiedLookSets guards (L390),
		//    findFlatVerifiedFirstOp preamble / MatchToken mismatch / MatchSet guards (L409,436,442-446)
		BuiltModel m = buildModel(
			"grammar FlatChoiceDeep;\n" +
			"start : (A B)? (C D)* (E F)+ (A B | A C)* (A B | A C)+ (A | B) G ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f'; G:'g';\n", "-flat-cst");
		ParserFactory pf = m.factory;
		RuleFunction startRf = m.file.parser.funcs.get(0);
		EmitContext ctx = new EmitContext(m.file.parser, m.g, startRf, false, null);

		Action emptyAct = new Action(pf, (ActionAST) null);
		emptyAct.chunks = Collections.<ActionChunk>emptyList();
		Action nonEmptyAct = new Action(pf, (ActionAST) null);
		nonEmptyAct.chunks = Collections.<ActionChunk>singletonList(
			new org.antlr.v4.codegen.model.chunk.ActionText(null, "/*x*/"));
		CodeBlockForAlt skippedAlt = new CodeBlockForAlt(pf);
		skippedAlt.omitBraces = true;
		skippedAlt.ops = Collections.<SrcOp>singletonList(emptyAct);

		GrammarAST someBlockAst = null;
		LL1OptionalBlockSingleAlt realL1Opt = null;
		LL1StarBlockSingleAlt realL1Star = null;
		LL1PlusBlockSingleAlt realL1Plus = null;
		StarBlock realStar = null;
		PlusBlock realPlus = null;
		MatchToken realMt = null;
		MatchSet realMs = null;
		for (SrcOp op : startRf.code) {
			List<SrcOp> stk = new ArrayList<SrcOp>();
			stk.add(op);
			while (!stk.isEmpty()) {
				SrcOp cur = stk.remove(stk.size() - 1);
				if (cur instanceof Choice && someBlockAst == null && cur.ast != null) someBlockAst = cur.ast;
				if (cur instanceof LL1OptionalBlockSingleAlt && realL1Opt == null) realL1Opt = (LL1OptionalBlockSingleAlt) cur;
				if (cur instanceof LL1StarBlockSingleAlt && realL1Star == null) realL1Star = (LL1StarBlockSingleAlt) cur;
				if (cur instanceof LL1PlusBlockSingleAlt && realL1Plus == null) realL1Plus = (LL1PlusBlockSingleAlt) cur;
				if (cur instanceof StarBlock && !(cur instanceof LL1StarBlockSingleAlt) && realStar == null) realStar = (StarBlock) cur;
				if (cur instanceof PlusBlock && !(cur instanceof LL1PlusBlockSingleAlt) && realPlus == null) realPlus = (PlusBlock) cur;
				if (cur instanceof MatchToken && cur.getClass() == MatchToken.class && realMt == null) realMt = (MatchToken) cur;
				if (cur instanceof MatchSet && cur.getClass() == MatchSet.class && realMs == null) realMs = (MatchSet) cur;
				if (cur instanceof CodeBlockForAlt && ((CodeBlockForAlt) cur).ops != null) stk.addAll(((CodeBlockForAlt) cur).ops);
				if (cur instanceof Choice && ((Choice) cur).alts != null) stk.addAll(((Choice) cur).alts);
			}
		}
		assertNotNull(someBlockAst);
		assertNotNull(realL1Opt);
		assertNotNull(realL1Star);
		assertNotNull(realL1Plus);
		assertNotNull(realStar);
		assertNotNull(realPlus);
		assertNotNull(realMt);
		assertNotNull(realMs);

		StringWriter sw = new StringWriter();
		DirectJavaWriter dw = new DirectJavaWriter(sw, "\n", -1);
		TestSetInline ts1 = new TestSetInline(pf, null, IntervalSet.of(1), 64);

		List<CodeBlockForAlt> onlySkip = Collections.<CodeBlockForAlt>emptyList();
		List<CodeBlockForAlt> s1 = realL1Opt.alts;
		List<CodeBlockForAlt> s2 = realL1Star.alts;
		List<CodeBlockForAlt> s3 = realL1Plus.alts;
		List<CodeBlockForAlt> s4 = realStar.alts;
		List<CodeBlockForAlt> s5 = realPlus.alts;
		DirectLL2Switch savedStarLl2 = realStar.directLl2;
		try {
			realL1Opt.alts = onlySkip;
			FlatCstChoiceEmitter.emitLL1OptionalBlockSingleAlt(dw, ctx, realL1Opt); // L133 false
			realL1Star.alts = onlySkip;
			FlatCstChoiceEmitter.emitLL1StarBlockSingleAlt(dw, ctx, realL1Star); // L159 false
			realL1Plus.alts = onlySkip;
			FlatCstChoiceEmitter.emitLL1PlusBlockSingleAlt(dw, ctx, realL1Plus); // L177 false
			realStar.alts = onlySkip;
			realStar.directLl2 = null;
			FlatCstChoiceEmitter.emitStarBlock(dw, ctx, realStar); // L290 false
			realStar.directLl2 = new DirectLL2Switch(pf, 0, 1, "_ll2_0",
				Collections.<DirectLL2Switch.DirectCase>emptyList(), Collections.<DirectLL2Switch.CollisionArm>emptyList());
			FlatCstChoiceEmitter.emitStarBlock(dw, ctx, realStar); // L281 false
			realPlus.alts = onlySkip;
			FlatCstChoiceEmitter.emitPlusBlock(dw, ctx, realPlus); // L322 false
		}
		finally {
			realL1Opt.alts = s1;
			realL1Star.alts = s2;
			realL1Plus.alts = s3;
			realStar.alts = s4;
			realStar.directLl2 = savedStarLl2;
			realPlus.alts = s5;
		}

		// emitTestIfChain with altLookSets shorter than tests (L341) + findFlatVerifiedFirstOp branches (L409,436,442-446)
		CodeBlockForAlt preArm = new CodeBlockForAlt(pf);
		preArm.preamble = Collections.<SrcOp>singletonList(nonEmptyAct);
		preArm.ops = Collections.<SrcOp>singletonList(realMt);
		CodeBlockForAlt mtArm = new CodeBlockForAlt(pf);
		mtArm.ops = Collections.<SrcOp>singletonList(realMt);
		pf.getController().pushCurrentRule(startRf);
		try {
			GrammarAST eofSetAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			eofSetAst.atnState = new BasicState();
			eofSetAst.atnState.addTransition(new SetTransition(new BasicState(), IntervalSet.of(org.antlr.v4.runtime.Token.EOF)));
			MatchSet msEof = new MatchSet(pf, eofSetAst);
			MatchSet msNullAst = new MatchSet(pf, realMs.ast);
			msNullAst.ast = null;
			MatchSet msNullState = new MatchSet(pf, realMs.ast);
			msNullState.ast = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			GrammarAST zeroTransAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			zeroTransAst.atnState = new BasicState();
			MatchSet msZeroTrans = new MatchSet(pf, realMs.ast);
			msZeroTrans.ast = zeroTransAst;
			GrammarAST nonSetTransAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			nonSetTransAst.atnState = new BasicState();
			nonSetTransAst.atnState.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(new BasicState(), 1));
			MatchSet msNonSetTrans = new MatchSet(pf, realMs.ast);
			msNonSetTrans.ast = nonSetTransAst;
			GrammarAST nullSetAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			nullSetAst.atnState = new BasicState();
			nullSetAst.atnState.addTransition(new SetTransition(new BasicState(), null));
			MatchSet msNullSet = new MatchSet(pf, realMs.ast);
			msNullSet.ast = nullSetAst;
			GrammarAST mismatchSetAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			mismatchSetAst.atnState = new BasicState();
			mismatchSetAst.atnState.addTransition(new SetTransition(new BasicState(), IntervalSet.of(99)));
			MatchSet msMismatchSet = new MatchSet(pf, realMs.ast);
			msMismatchSet.ast = mismatchSetAst;
			GrammarAST matchSetAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			matchSetAst.atnState = new BasicState();
			matchSetAst.atnState.addTransition(new SetTransition(new BasicState(), IntervalSet.of(1, 2)));
			MatchSet msVerifiedHit = new MatchSet(pf, realMs.ast);
			msVerifiedHit.ast = matchSetAst;

			List<CodeBlockForAlt> verAlts = new ArrayList<CodeBlockForAlt>();
			List<TestSetInline> verTests = new ArrayList<TestSetInline>();
			verAlts.add(preArm);
			verAlts.add(mtArm);
			for (MatchSet msCase : new MatchSet[] { msVerifiedHit, msEof, msNullAst, msNullState, msZeroTrans, msNonSetTrans, msNullSet, msMismatchSet }) {
				CodeBlockForAlt a = new CodeBlockForAlt(pf);
				a.ops = Collections.<SrcOp>singletonList(msCase);
				verAlts.add(a);
			}
			for (int i = 0; i < verAlts.size(); i++) {
				verTests.add(ts1);
			}
			LL1OptionalBlock verOpt = new LL1OptionalBlock(pf, someBlockAst, verAlts);
			verOpt.altTests = verTests;
			verOpt.decision = 0;
			List<IntervalSet[]> savedDecLook = m.g.decisionLOOK;
			boolean savedForceAtn = m.g.tool.force_atn;
			try {
				IntervalSet twoToks = IntervalSet.of(1, 2);
				m.g.decisionLOOK = Collections.singletonList(new IntervalSet[] {
					IntervalSet.of(1), twoToks, IntervalSet.of(1), IntervalSet.of(1),
					IntervalSet.of(1), IntervalSet.of(1), IntervalSet.of(1), IntervalSet.of(1),
					IntervalSet.of(1)
				}); // 9 entries for 10 alts -> hits i >= altLookSets.length (L341) AND msVerifiedHit at index 2 (L446)!
				FlatCstChoiceEmitter.emitLL1OptionalBlock(dw, ctx, verOpt);
				m.g.tool.force_atn = true;
				FlatCstChoiceEmitter.emitLL1OptionalBlock(dw, ctx, verOpt); // L390 force_atn==true!
				m.g.tool.force_atn = false;
				m.g.decisionLOOK = null;
				FlatCstChoiceEmitter.emitLL1OptionalBlock(dw, ctx, verOpt);
				FlatCstChoiceEmitter.emitLL1OptionalBlock(dw, new EmitContext(m.file.parser, null, startRf, false, null), verOpt);
			}
			finally {
				m.g.tool.force_atn = savedForceAtn;
				m.g.decisionLOOK = savedDecLook;
			}
			assertTrue(sw.toString().contains("switch") || sw.toString().contains("if ("));
		}
		finally {
			pf.getController().popCurrentRule();
		}
	}

	@Test
	public void testFlatCstOpRuleAndActionLoweringDeepBranches() throws Exception {
		BuiltModel m = buildModel(
			"grammar FlatOpDeep;\n" +
			"start : A B | C D ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n", "-flat-cst");
		ParserFactory pf = m.factory;
		RuleFunction startRf = m.file.parser.funcs.get(0);
		EmitContext ctx = new EmitContext(m.file.parser, m.g, startRf, false, null);
		FlatCstBroadEligibilityHelper.Plan plan = FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
		EmitContext planCtx = new EmitContext(m.file.parser, m.g, startRf, false, plan);

		Action emptyAct = new Action(pf, (ActionAST) null);
		emptyAct.chunks = Collections.<ActionChunk>emptyList();
		Action nonEmptyAct = new Action(pf, (ActionAST) null);
		nonEmptyAct.chunks = Collections.<ActionChunk>singletonList(
			new org.antlr.v4.codegen.model.chunk.ActionText(null, "/*x*/"));
		CodeBlockForAlt skippedAlt = new CodeBlockForAlt(pf);
		skippedAlt.omitBraces = true;
		skippedAlt.ops = Collections.<SrcOp>singletonList(emptyAct);

		MatchToken realMt = null;
		GrammarAST someBlockAst = null;
		for (SrcOp op : startRf.code) {
			List<SrcOp> stk = new ArrayList<SrcOp>();
			stk.add(op);
			while (!stk.isEmpty()) {
				SrcOp cur = stk.remove(stk.size() - 1);
				if (cur instanceof Choice && someBlockAst == null && cur.ast != null) someBlockAst = cur.ast;
				if (cur instanceof MatchToken && cur.getClass() == MatchToken.class && realMt == null) realMt = (MatchToken) cur;
				if (cur instanceof CodeBlockForAlt && ((CodeBlockForAlt) cur).ops != null) stk.addAll(((CodeBlockForAlt) cur).ops);
				if (cur instanceof Choice && ((Choice) cur).alts != null) stk.addAll(((Choice) cur).alts);
			}
		}
		assertNotNull(realMt);
		TestSetInline ts1 = new TestSetInline(pf, null, IntervalSet.of(1), 64);

		pf.getController().pushCurrentRule(startRf);
		try {
			GrammarAST eofSetAst = new GrammarAST(org.antlr.v4.parse.ANTLRParser.SET);
			eofSetAst.atnState = new BasicState();
			eofSetAst.atnState.addTransition(new SetTransition(new BasicState(), IntervalSet.of(org.antlr.v4.runtime.Token.EOF)));

			StringWriter opSw = new StringWriter();
			DirectJavaWriter opDw = new DirectJavaWriter(opSw, "\n", -1);
			FlatCstOpEmitter.emitSrcOp(opDw, ctx, new OutlinedAltCall(pf, "_h0", Collections.<String>emptyList()));
			FlatCstOpEmitter.emitSrcOp(opDw, ctx, new OutlinedAltCall(pf, "_h1", Collections.singletonList("_fc")));
			FlatCstOpEmitter.emitSrcOp(opDw, ctx, new OutlinedAltCall(pf, "_h2", Arrays.asList("_fc", "_p")));
			CodeBlockForAlt opAltArm = new CodeBlockForAlt(pf);
			opAltArm.omitBraces = true;
			opAltArm.flatRecOpAltNum = 2;
			FlatCstOpEmitter.emitArmBody(opDw, ctx, opAltArm);
			CodeBlockForAlt emptyBraced = new CodeBlockForAlt(pf);
			emptyBraced.omitBraces = false;
			FlatCstOpEmitter.emitArmBody(opDw, ctx, emptyBraced);
			CodeBlockForAlt preOnlyArm = new CodeBlockForAlt(pf);
			preOnlyArm.omitBraces = true;
			preOnlyArm.preamble = Collections.<SrcOp>singletonList(nonEmptyAct);
			FlatCstOpEmitter.emitArmBody(opDw, ctx, preOnlyArm);
			CodeBlockForOuterMostAlt outerRecOp = new CodeBlockForOuterMostAlt(pf, m.g.getRule("start").alt[1]);
			outerRecOp.omitBraces = true;
			outerRecOp.flatRecOpAltNum = 2;
			FlatCstOpEmitter.emitArmBody(opDw, ctx, outerRecOp);
			CodeBlockForOuterMostAlt outerRecPrim = new CodeBlockForOuterMostAlt(pf, m.g.getRule("start").alt[1]);
			outerRecPrim.omitBraces = true;
			outerRecPrim.flatRecPrimaryAltNum = 1;
			FlatCstOpEmitter.emitArmBody(opDw, ctx, outerRecPrim); // L322
			CodeBlockForOuterMostAlt outerPreOnly = new CodeBlockForOuterMostAlt(pf, m.g.getRule("start").alt[1]);
			outerPreOnly.omitBraces = true;
			outerPreOnly.preamble = Collections.<SrcOp>singletonList(nonEmptyAct);
			FlatCstOpEmitter.emitArmBody(opDw, ctx, outerPreOnly); // L323
			MatchNotSet notSetEof = new MatchNotSet(pf, eofSetAst);
			notSetEof.expr = ts1;
			FlatCstOpEmitter.emitSrcOp(opDw, ctx, notSetEof); // invert=true, setContainsEOF=true (L434)
			MatchSet posSetEof = new MatchSet(pf, eofSetAst);
			posSetEof.expr = ts1;
			FlatCstOpEmitter.emitSrcOp(opDw, ctx, posSetEof); // invert=false, setContainsEOF=true -> matchSetEOF! (L434)
			GrammarAST rrAst = new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "start"));
			rrAst.atnState = new BasicState();
			rrAst.atnState.addTransition(new RuleTransition(m.g.atn.ruleToStartState[0], 0, 0, new BasicState()));
			InvokeRule irArgsNoPlan = new InvokeRule(pf, rrAst, null);
			irArgsNoPlan.name = "start";
			irArgsNoPlan.argExprsChunks = Collections.<ActionChunk>singletonList(new org.antlr.v4.codegen.model.chunk.ActionText(null, "1"));
			FlatCstOpEmitter.emitSrcOp(opDw, ctx, irArgsNoPlan); // plan == null with argExprsChunks (L392)
			irArgsNoPlan.argExprsChunks = Collections.<ActionChunk>emptyList();
			FlatCstOpEmitter.emitSrcOp(opDw, planCtx, irArgsNoPlan); // plan != null with empty argExprsChunks (L392)
			assertTrue(opSw.toString().contains("_h2_flat(_fc, _p);"));
			assertTrue(opSw.toString().contains("matchSetEOF("));

			// FlatCstRuleEmitter remaining branches (L268, 304, 312, 331, 333, 341)
			RuleFunction syntheticRf = new RuleFunction(pf, m.g.getRule("start"));
			syntheticRf.code = Collections.<SrcOp>singletonList(skippedAlt);
			syntheticRf.finallyAction = emptyAct;
			syntheticRf.namedActions = Collections.singletonMap("init", emptyAct);
			syntheticRf.exceptions = Collections.<ExceptionClause>emptyList();
			List<String> outMeths = new ArrayList<String>();
			FlatCstRuleEmitter.emitRule(m.file.parser, m.g, syntheticRf, plan, outMeths);
			syntheticRf.rule = null;
			syntheticRf.namedActions = null;
			FlatCstRuleEmitter.emitRule(m.file.parser, m.g, syntheticRf, plan, outMeths);
			syntheticRf.finallyAction = nonEmptyAct;
			syntheticRf.exceptions = Collections.singletonList(new ExceptionClause(pf,
				new ActionAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "RuntimeException e")),
				new ActionAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}"))));
			FlatCstRuleEmitter.emitRule(m.file.parser, m.g, syntheticRf, null, outMeths); // plan == null with non-empty exceptions (L341)
			assertFalse(outMeths.isEmpty());

			// FlatCstActionLoweringHelper remaining branches (L115, 266, 270, 318)
			GrammarAST blkForLl1 = (GrammarAST) m.g.getRule("start").ast.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.BLOCK);
			LL1AltBlock ll1DefCheck = new LL1AltBlock(pf, blkForLl1, Collections.singletonList(skippedAlt));
			CodeBlockForAlt badDef = new CodeBlockForAlt(pf);
			Action retAct = new Action(pf, (ActionAST) null);
			retAct.chunks = Collections.<ActionChunk>singletonList(new org.antlr.v4.codegen.model.chunk.ActionText(null, "return;"));
			badDef.ops = Collections.<SrcOp>singletonList(retAct);
			ll1DefCheck.defaultArmAlt = badDef;
			assertFalse(FlatCstActionLoweringHelper.validateModelOps(
				Collections.<SrcOp>singletonList(ll1DefCheck),
				Collections.<String>emptySet(), Collections.<String>emptySet(), Collections.<String>emptySet(), new HashSet<String>()));
			badDef.ops = Collections.<SrcOp>singletonList(nonEmptyAct);
			assertTrue(FlatCstActionLoweringHelper.validateModelOps(
				Collections.<SrcOp>singletonList(ll1DefCheck),
				Collections.<String>emptySet(), Collections.<String>emptySet(), Collections.<String>emptySet(), new HashSet<String>()));

			FlatCstBroadEligibilityHelper.Plan roPlan = new FlatCstBroadEligibilityHelper.Plan(
				Collections.singleton("start"), Collections.<String>emptySet(), Collections.singleton("start"),
				Collections.singleton("start"), Collections.<String, String>emptyMap(),
				Collections.<String, Set<String>>singletonMap("start", Collections.<String>emptySet()));
			FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(opDw, new EmitContext(m.file.parser, m.g, startRf, false, roPlan), realMt);
			FlatCstBroadEligibilityHelper.Plan roPlan2 = new FlatCstBroadEligibilityHelper.Plan(
				Collections.singleton("start"), Collections.<String>emptySet(), Collections.singleton("start"),
				Collections.singleton("start"), Collections.<String, String>emptyMap(),
				Collections.<String, Set<String>>singletonMap("start", Collections.singleton("lbl")));
			EmitContext roCtx = new EmitContext(m.file.parser, m.g, startRf, false, roPlan2);
			FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(opDw, roCtx, null);
			MatchToken emptyLblMt = new MatchToken(pf, (org.antlr.v4.tool.ast.TerminalAST) realMt.ast);
			emptyLblMt.labels = null;
			FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(opDw, roCtx, emptyLblMt); // L270 labels==null
			emptyLblMt.labels = Collections.<Decl>emptyList();
			FlatCstActionLoweringHelper.emitLabelCaptureIfNeeded(opDw, roCtx, emptyLblMt);
		}
		finally {
			pf.getController().popCurrentRule();
		}

		// hasUnsafeElementOption with null option text and forbidden label (L318)
		GrammarASTWithOptions optNode = new org.antlr.v4.tool.ast.TerminalAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.TOKEN_REF, "A"));
		optNode.setOption("a", null);
		optNode.setOption("n", new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, null)));
		optNode.setOption("b", new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "forbLbl")));
		assertTrue(FlatCstActionLoweringHelper.hasUnsafeElementOption(optNode, Collections.singleton("forbLbl")));
	}

	@Test
	public void testBroadEligibilityAnalyzerAndGreenCstDeepGuards() {
		// 1) FlatCstBroadEligibilityHelper null/empty/nullRule (L96, 116-117), throws (L241), ruleIndex bounds (L244),
		//    outlinedAltHelpers with locals (L268), reserved/local-colliding label (L296-297), leftRec labels (L309-312),
		//    catchArg/catchAction/PredAST (L344-345, 360-361), RuleTransition bad target index (L515)
		assertFalse(FlatCstBroadEligibilityHelper.analyze(null, Collections.<RuleFunction>emptyList()).hasAnyEntry());
		BuiltModel m = buildModel(
			"grammar BroadDeep;\n" +
			"start : e goodRule throwsRule lrLblRule argDirect[1] ctxPred[1] roOutlined ruleRefAct badCatchOpt ;\n" +
			"e : a=e '+' b=e | A ;\n" +
			"goodRule locals [int x] : y=A { int k = $x; } ;\n" +
			"throwsRule throws RuntimeException : A ;\n" +
			"argDirect[int p] : A ;\n" +
			"ctxPred[int p] : { $p > 0 }? A ;\n" +
			"roOutlined : t=A { String s = $t.text; } ;\n" +
			"ruleRefAct : lrLblRule { String s = $lrLblRule.text; } ;\n" +
			"badCatchOpt : u=lrLblRule A ; catch [RuntimeException _fc] { }\n" +
			"lrLblRule : A ;\n" +
			"lrLblRuleFlat : A ;\n" +
			"A:'a'; B:'b';\n");
		assertFalse(FlatCstBroadEligibilityHelper.analyze(m.g, null).hasAnyEntry());

		// Synthetic reserved ("_fc") & local-colliding ("x") single-token labels (L296-297),
		// outlinedAltHelpers with roTokenLabel (L268), RuleTransition with negative & OOB ruleIndex (L515),
		// LeftRecursiveRule originalAST==null & leftRecursiveRuleRefLabels==null (L259,309, Elig L161,272),
		// r.ast==null (L241, Elig L164), alt.labelDefs==null (L286, Elig L265), rf.exceptions null/badCatch (L344-345)
		Rule goodR = m.g.getRule("goodRule");
		Rule roR = m.g.getRule("roOutlined");
		LeftRecursiveRule lrE0 = (LeftRecursiveRule) m.g.getRule("e");
		RuleFunction goodRf = null;
		RuleFunction roRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("goodRule".equals(rf.name)) goodRf = rf;
			if ("roOutlined".equals(rf.name)) roRf = rf;
		}
		assertNotNull(goodRf);
		assertNotNull(roRf);
		org.antlr.v4.tool.LabelElementPair samplePair = goodR.alt[1].labelDefs.get("y").get(0);
		goodR.alt[1].labelDefs.map("_fc", samplePair);
		goodR.alt[1].labelDefs.map("x", samplePair);
		RuleStartState badTargetHi = new RuleStartState();
		badTargetHi.ruleIndex = 9999;
		RuleStartState badTargetNeg = new RuleStartState();
		badTargetNeg.ruleIndex = -1;
		BasicState carrier = new BasicState();
		carrier.ruleIndex = 0;
		carrier.addTransition(new RuleTransition(badTargetHi, 9999, 0, new BasicState()));
		carrier.addTransition(new RuleTransition(badTargetNeg, -1, 0, new BasicState()));
		m.g.atn.states.add(carrier);
		int savedGoodIdx = goodR.index;
		List<OutlinedAltHelper> savedOut = goodRf.outlinedAltHelpers;
		List<OutlinedAltHelper> savedRoOut = roRf.outlinedAltHelpers;
		List<ExceptionClause> savedGoodExc = goodRf.exceptions;
		org.antlr.v4.tool.ast.RuleAST savedLrOrig = lrE0.originalAST;
		List<org.antlr.v4.runtime.misc.Tuple2<GrammarAST, String>> savedLrLbls = lrE0.leftRecursiveRuleRefLabels;
		org.antlr.v4.tool.ast.RuleAST savedGoodAst = goodR.ast;
		try {
			goodRf.outlinedAltHelpers = Collections.singletonList(
				new OutlinedAltHelper(m.factory, "_h", "GoodRuleContext", false, false, false, Collections.<SrcOp>emptyList()));
			roRf.outlinedAltHelpers = goodRf.outlinedAltHelpers;
			FlatCstBroadEligibilityHelper.Plan p1 = FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
			assertTrue(p1.hasAnyEntry());
			assertFalse(p1.directEligible.contains("goodRule"));
			assertFalse(p1.directEligible.contains("roOutlined"));
			assertFalse(p1.directEligible.contains("throwsRule"));
			assertFalse(p1.entryEligible.contains("argDirect")); // args != null (L147)
			assertFalse(p1.entryEligible.contains("lrLblRule")); // collides with lrLblRuleFlat (L147)

			// Exercise null originalAST, null leftRecursiveRuleRefLabels, null r.ast, null labelDefs, null exception clause
			lrE0.originalAST = null;
			lrE0.leftRecursiveRuleRefLabels = null;
			goodR.ast = null;
			goodRf.exceptions = Collections.<ExceptionClause>singletonList(null);
			org.antlr.v4.runtime.misc.MultiMap<String, org.antlr.v4.tool.LabelElementPair> savedLblDefs = roR.alt[1].labelDefs;
			try {
				roR.alt[1].labelDefs = null;
				FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
				FlatCstEligibilityAnalyzer.analyze(m.g);
			}
			finally {
				roR.alt[1].labelDefs = savedLblDefs;
			}

			goodR.index = -1;
			FlatCstEligibilityAnalyzer.analyze(m.g); // L205 r.index < 0
			goodR.index = 9999;
			FlatCstEligibilityAnalyzer.analyze(m.g); // L205 r.index >= length
		}
		finally {
			goodR.index = savedGoodIdx;
			goodR.ast = savedGoodAst;
			goodRf.outlinedAltHelpers = savedOut;
			goodRf.exceptions = savedGoodExc;
			roRf.outlinedAltHelpers = savedRoOut;
			lrE0.originalAST = savedLrOrig;
			lrE0.leftRecursiveRuleRefLabels = savedLrLbls;
			goodR.alt[1].labelDefs.remove("_fc");
			goodR.alt[1].labelDefs.remove("x");
			m.g.atn.states.remove(carrier);
		}

		// PredAST with null text, $, _ctx, _fc (L360-361) + catchArg/catchAction + r.alt==null + lr.leftRecursiveRuleRefLabels==null
		Rule lrLblR = m.g.getRule("lrLblRule");
		List<ActionAST> savedActs = lrLblR.actions;
		Alternative[] savedAlts = lrLblR.alt;
		try {
			// PredAST with null text, $, _ctx, _fc (L360-361) + r.exceptions with non-GrammarAST child (L452) + alt.ruleRefsInActions==null (L283)
			PredAST nullTxtPred = new PredAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SEMPRED, null));
			PredAST ctxPredAst = new PredAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SEMPRED, "{_ctx != null}?"));
			PredAST fcPred = new PredAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SEMPRED, "{_fc != null}?"));
			lrLblR.actions = Arrays.<ActionAST>asList(nullTxtPred, ctxPredAst, fcPred);
			GrammarAST badCatchNode = m.g.getRule("badCatchOpt").exceptions.get(0);
			org.antlr.runtime.tree.CommonTree nonGrammarChild = new org.antlr.runtime.tree.CommonTree(
				new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ID, "x"));
			badCatchNode.addChild(nonGrammarChild);
			org.antlr.v4.runtime.misc.MultiMap<String, GrammarAST> savedRuleRefs = roR.alt[1].ruleRefsInActions;
			try {
				roR.alt[1].ruleRefsInActions = null;
				lrLblR.alt = null;
				FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
				FlatCstEligibilityAnalyzer.analyze(m.g);
			}
			finally {
				roR.alt[1].ruleRefsInActions = savedRuleRefs;
				badCatchNode.deleteChild(badCatchNode.getChildCount() - 1);
			}
		}
		finally {
			lrLblR.actions = savedActs;
			lrLblR.alt = savedAlts;
		}
	}
}
