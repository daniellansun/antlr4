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
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.green.GreenSlab;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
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
}
