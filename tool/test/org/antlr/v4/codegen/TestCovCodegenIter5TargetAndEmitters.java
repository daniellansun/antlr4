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
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1PlusBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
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
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.atn.BlockStartState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-5 branch-completion sweep across {@link JavaTarget},
 * {@link TargetProviderDiscovery}, {@link FlatCstChoiceEmitter},
 * {@link FlatCstRuleEmitter}, and {@link FlatCstBroadEligibilityHelper}.
 */
public class TestCovCodegenIter5TargetAndEmitters {

	private static final class BuiltModel {
		final Tool tool;
		final Grammar g;
		final CodeGenerator gen;
		final ParserFactory factory;
		final ParserFile file;

		BuiltModel(Tool tool, Grammar g, CodeGenerator gen, ParserFactory factory, ParserFile file) {
			this.tool = tool;
			this.g = g;
			this.gen = gen;
			this.factory = factory;
			this.file = file;
		}
	}

	private static BuiltModel buildModel(String grammarText, String... args) {
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = tool.parseGrammarFromString(grammarText);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		assertNotNull("Grammar failed to build ATN", g.atn);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);
		return new BuiltModel(tool, g, gen, pf, file);
	}

	@Test
	public void testJavaTargetFeatureFlagGuardsAndTargetProviderDiscoveryPrefixBranches() {
		// 1) JavaTarget: null CodeGenerator / null grammar / null tool branches across all 6 supports*() flags!
		JavaTarget nullGenTarget = new JavaTarget(null);
		assertFalse(nullGenTarget.supportsFlatCst());
		assertFalse(nullGenTarget.supportsStaticLexerDfa());
		assertFalse(nullGenTarget.supportsStaticParserDfa());
		assertFalse(nullGenTarget.supportsBoundedLL2Dispatch());
		assertFalse(nullGenTarget.supportsAstProjection());
		assertFalse(nullGenTarget.supportsGreenCst());

		BuiltModel m = buildModel("grammar JtFlags; r : A ; A : 'a' ;",
			"-flat-cst", "-static-lexer-dfa", "-static-parser-dfa", "-bounded-ll2", "-gen-ast", "-green-cst");
		JavaTarget enabledTarget = new JavaTarget(m.gen);
		assertTrue(enabledTarget.supportsFlatCst());
		assertTrue(enabledTarget.supportsStaticLexerDfa());
		assertTrue(enabledTarget.supportsStaticParserDfa());
		assertTrue(enabledTarget.supportsBoundedLL2Dispatch());
		assertTrue(enabledTarget.supportsAstProjection());
		assertTrue(enabledTarget.supportsGreenCst());

		// Also test -ast-spec alone (gen_ast=false, ast_spec!=null)
		BuiltModel specOnly = buildModel("grammar JtSpec; r : A ; A : 'a' ;", "-ast-spec", "/x.ast");
		assertTrue(new JavaTarget(specOnly.gen).supportsAstProjection());

		// Test null g and null tool on CodeGenerator
		CodeGenerator nullGCg = new CodeGenerator(m.tool, null, "Java");
		JavaTarget nullGTgt = new JavaTarget(nullGCg);
		assertFalse(nullGTgt.supportsFlatCst());
		assertFalse(nullGTgt.supportsStaticLexerDfa());
		assertFalse(nullGTgt.supportsStaticParserDfa());

		CodeGenerator nullToolCg = new CodeGenerator(null, m.g, "Java");
		JavaTarget nullToolTgt = new JavaTarget(nullToolCg);
		assertFalse(nullToolTgt.supportsBoundedLL2Dispatch());
		assertFalse(nullToolTgt.supportsAstProjection());
		assertFalse(nullToolTgt.supportsGreenCst());

		// JavaTarget escape parser branches: malformed / unclosed / out-of-range unicode-brace escapes
		assertEquals("\\\\u{110000}", enabledTarget.getTargetStringLiteralFromANTLRStringLiteral(m.gen, "'\\u{110000}'", false));
		assertEquals("\\\\u{1234", enabledTarget.getTargetStringLiteralFromANTLRStringLiteral(m.gen, "'\\u{1234'", false));
		assertEquals("\\\\u{xyz}", enabledTarget.getTargetStringLiteralFromANTLRStringLiteral(m.gen, "'\\u{xyz}'", false));

		// 2) TargetProviderDiscovery.hasManifestClassPathHeader: mismatch at EVERY position 0..10 of "class-path:"!
		String[] nearMisses = new String[] {
			"xlass-path: a.jar\n",
			"cxass-path: a.jar\n",
			"clxss-path: a.jar\n",
			"claxs-path: a.jar\n",
			"clasx-path: a.jar\n",
			"classx-path: a.jar\n",
			"class-xath: a.jar\n",
			"class-pxth: a.jar\n",
			"class-paxh: a.jar\n",
			"class-patx: a.jar\n",
			"class-pathx a.jar\n",
			"short\n",
			"CLASS-PATH: a.jar"
		};
		for (int i = 0; i < nearMisses.length - 1; i++) {
			assertFalse("Should not match near-miss: " + nearMisses[i],
				TargetProviderDiscovery.hasManifestClassPathHeader(nearMisses[i].getBytes(StandardCharsets.UTF_8)));
		}
		assertTrue(TargetProviderDiscovery.hasManifestClassPathHeader(
			nearMisses[nearMisses.length - 1].getBytes(StandardCharsets.UTF_8)));

		// parseServiceFile without trailing newline and with bare '\r'
		assertEquals(1, TargetProviderDiscovery.parseServiceFile(
			TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS.getBytes(StandardCharsets.UTF_8)));
		assertEquals(1, TargetProviderDiscovery.parseServiceFile(
			("# hdr\r" + TargetProviderDiscovery.BUILTIN_PROVIDER_CLASS + "\r").getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	public void testFlatCstChoiceEmitterEmptyArmFalseBranchesAndVerifiedFirstOpMatrix() throws Exception {
		String gText =
			"grammar EmptyArms;\n" +
			"start : opt1 star1 plus1 alt2 alt3 atnOpt1 atnOpt2 atnStar atnPlus ll1Sw setRule EOF ;\n" +
			"opt1 : (A B)? ;\n" +
			"star1 : (C D)* ;\n" +
			"plus1 : (E F)+ ;\n" +
			"alt2 : A B | A C ;\n" +
			"alt3 : A B | A C | A D ;\n" +
			"atnOpt1 : (A B | A C)? ;\n" +
			"atnOpt2 : (A B)?? ;\n" +
			"atnStar : (A B | A C)* ;\n" +
			"atnPlus : (A B | A C)+ ;\n" +
			"ll1Sw : A | B | C | D ;\n" +
			"setRule : (A | B) C | D E ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f';\n";
		BuiltModel m = buildModel(gText, "-flat-cst", "-bounded-ll2");
		ParserFactory pf = m.factory;
		RuleFunction startRf = m.file.parser.funcs.get(0);
		EmitContext ctx = new EmitContext(m.file.parser, m.g, startRf, false);

		// Empty-body CodeBlockForAlt (omitBraces=true, ops=[]) makes emitArmBody / emitSrcOps return FALSE!
		CodeBlockForAlt emptyBody = new CodeBlockForAlt(pf);
		emptyBody.omitBraces = true;
		emptyBody.ops = Collections.<SrcOp>emptyList();
		List<CodeBlockForAlt> oneEmpty = Collections.singletonList(emptyBody);
		List<CodeBlockForAlt> twoEmpty = Arrays.asList(emptyBody, emptyBody);

		// Collect real choice ops from the compiled model
		LL1OptionalBlockSingleAlt opt1 = null;
		LL1StarBlockSingleAlt star1 = null;
		LL1PlusBlockSingleAlt plus1 = null;
		AltBlock alt2 = null;
		OptionalBlock atnOpt = null;
		StarBlock atnStar = null;
		PlusBlock atnPlus = null;
		LL1AltBlock ll1Sw = null;
		MatchToken eofMatch = null;
		MatchToken realMatch = null;
		MatchSet realSet = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			List<SrcOp> st = new ArrayList<SrcOp>(rf.code);
			while (!st.isEmpty()) {
				SrcOp op = st.remove(st.size() - 1);
				if (op == null) continue;
				if (op instanceof LL1OptionalBlockSingleAlt && opt1 == null) opt1 = (LL1OptionalBlockSingleAlt) op;
				if (op instanceof LL1StarBlockSingleAlt && star1 == null) star1 = (LL1StarBlockSingleAlt) op;
				if (op instanceof LL1PlusBlockSingleAlt && plus1 == null) plus1 = (LL1PlusBlockSingleAlt) op;
				if (op.getClass() == AltBlock.class && alt2 == null && ((AltBlock) op).compactTwoAlt) alt2 = (AltBlock) op;
				if (op.getClass() == OptionalBlock.class && atnOpt == null) atnOpt = (OptionalBlock) op;
				if (op.getClass() == StarBlock.class && atnStar == null) atnStar = (StarBlock) op;
				if (op.getClass() == PlusBlock.class && atnPlus == null) atnPlus = (PlusBlock) op;
				if (op.getClass() == LL1AltBlock.class && ll1Sw == null) ll1Sw = (LL1AltBlock) op;
				if (op.getClass() == MatchToken.class) {
					MatchToken mt = (MatchToken) op;
					if (mt.isEOF && eofMatch == null) eofMatch = mt;
					if (!mt.isEOF && realMatch == null) realMatch = mt;
				}
				if (op.getClass() == MatchSet.class && realSet == null) realSet = (MatchSet) op;
				if (op instanceof CodeBlockForAlt && ((CodeBlockForAlt) op).ops != null) st.addAll(((CodeBlockForAlt) op).ops);
				else if (op instanceof Choice && ((Choice) op).alts != null) st.addAll(((Choice) op).alts);
			}
		}
		assertNotNull(opt1);
		assertNotNull(star1);
		assertNotNull(plus1);
		assertNotNull(alt2);
		assertNotNull(atnOpt);
		assertNotNull(atnStar);
		assertNotNull(atnPlus);
		assertNotNull(ll1Sw);
		assertNotNull(eofMatch);
		assertNotNull(realMatch);
		assertNotNull(realSet);

		// Emit every choice kind with emptyBody so every `if (emitArmBody/emitSrcOps)` FALSE branch is covered!
		DirectJavaWriter dw = new DirectJavaWriter(new StringWriter(), "\n", -1);

		List<CodeBlockForAlt> saved;
		saved = opt1.alts; opt1.alts = oneEmpty;
		FlatCstChoiceEmitter.emitLL1OptionalBlockSingleAlt(dw, ctx, opt1);
		opt1.alts = saved;

		saved = star1.alts; star1.alts = oneEmpty;
		FlatCstChoiceEmitter.emitLL1StarBlockSingleAlt(dw, ctx, star1);
		star1.alts = saved;

		saved = plus1.alts; plus1.alts = oneEmpty;
		FlatCstChoiceEmitter.emitLL1PlusBlockSingleAlt(dw, ctx, plus1);
		plus1.alts = saved;

		saved = alt2.alts; alt2.alts = twoEmpty;
		FlatCstChoiceEmitter.emitAltBlock(dw, ctx, alt2);
		alt2.compactTwoAlt = false;
		FlatCstChoiceEmitter.emitAltBlock(dw, ctx, alt2);
		alt2.compactTwoAlt = true;
		alt2.alts = saved;

		saved = atnOpt.alts; atnOpt.alts = oneEmpty;
		FlatCstChoiceEmitter.emitOptionalBlock(dw, ctx, atnOpt);
		atnOpt.alts = saved;

		saved = atnStar.alts; atnStar.alts = oneEmpty;
		FlatCstChoiceEmitter.emitStarBlock(dw, ctx, atnStar);
		DirectLL2Switch savedLl2 = atnStar.directLl2;
		atnStar.directLl2 = new DirectLL2Switch(pf, atnStar.decision, atnStar.stateNumber, "_ll2Test",
			Collections.<DirectLL2Switch.DirectCase>emptyList(),
			Collections.<DirectLL2Switch.MaskCase>emptyList(),
			Collections.<DirectLL2Switch.CollisionArm>emptyList(), true);
		FlatCstChoiceEmitter.emitStarBlock(dw, ctx, atnStar);
		atnStar.directLl2 = savedLl2;
		atnStar.alts = saved;

		saved = atnPlus.alts; atnPlus.alts = oneEmpty;
		FlatCstChoiceEmitter.emitPlusBlock(dw, ctx, atnPlus);
		atnPlus.alts = saved;

		// LL1AltBlock: empty defaultArmAlt + empty altTests arm + empty switch arm + verified EOF/softKw/setContainsEOF!
		TestSetInline ts1 = new TestSetInline(pf, null, IntervalSet.of(1), 64);
		LL1AltBlock synthLl1 = new LL1AltBlock(pf, ll1Sw.ast, Arrays.asList(emptyBody, emptyBody));
		synthLl1.decision = ll1Sw.decision;
		synthLl1.altLook = Arrays.asList(new String[] { "A" }, new String[] { "B" });
		synthLl1.defaultArmTest = ts1;
		synthLl1.defaultArmAlt = emptyBody;
		FlatCstChoiceEmitter.emitLL1AltBlock(dw, ctx, synthLl1);

		synthLl1.defaultArmTest = null;
		synthLl1.defaultArmAlt = null;
		synthLl1.altTests = Arrays.asList(ts1, ts1);
		FlatCstChoiceEmitter.emitLL1AltBlock(dw, ctx, synthLl1);

		// findFlatVerifiedFirstOp with EOF MatchToken, softKeyword MatchToken, setContainsEOF MatchSet
		CodeBlockForAlt eofArm = new CodeBlockForAlt(pf);
		eofArm.ops = Collections.<SrcOp>singletonList(eofMatch);
		MatchToken softMt = new MatchToken(pf, realMatch.ast);
		softMt.softKeywordText = "\"kw\"";
		CodeBlockForAlt softArm = new CodeBlockForAlt(pf);
		softArm.ops = Collections.<SrcOp>singletonList(softMt);
		org.antlr.v4.tool.ast.GrammarAST eofSetAst = new org.antlr.v4.tool.ast.GrammarAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.SET, "SET"));
		org.antlr.v4.runtime.atn.BasicState eofSetState = new org.antlr.v4.runtime.atn.BasicState();
		eofSetState.stateNumber = realSet.ast.atnState.stateNumber;
		org.antlr.v4.runtime.misc.IntervalSet eofInterval = org.antlr.v4.runtime.misc.IntervalSet.of(
			org.antlr.v4.runtime.Token.EOF);
		eofInterval.add(1);
		eofSetState.addTransition(new org.antlr.v4.runtime.atn.SetTransition(eofSetState, eofInterval));
		eofSetAst.atnState = eofSetState;
		MatchSet eofSet;
		pf.getController().pushCurrentRule(m.file.parser.funcs.get(0));
		try {
			eofSet = new MatchSet(pf, eofSetAst);
		}
		finally {
			pf.getController().popCurrentRule();
		}
		assertTrue(eofSet.setContainsEOF);
		CodeBlockForAlt eofSetArm = new CodeBlockForAlt(pf);
		eofSetArm.ops = Collections.<SrcOp>singletonList(eofSet);
		LL1AltBlock verLl1 = new LL1AltBlock(pf, ll1Sw.ast, Arrays.asList(eofArm, softArm, eofSetArm, emptyBody));
		verLl1.decision = ll1Sw.decision;
		verLl1.altLook = Arrays.asList(
			new String[] { "A" }, new String[] { "B" }, new String[] { "C" }, new String[] { "D" });
		FlatCstChoiceEmitter.emitLL1AltBlock(dw, ctx, verLl1);

		// FlatCstRuleEmitter branch sweep: empty outlinedAltHelpers / empty directLl2Switches / empty body / soleOuter.alt==null
		RuleFunction emptyRf = new RuleFunction(pf, m.g.getRule("opt1"));
		emptyRf.outlinedAltHelpers = Collections.singletonList(
			new OutlinedAltHelper(pf, "_emptyH", "Opt1Context", false, false, false, Collections.<SrcOp>emptyList()));
		emptyRf.directLl2Switches = Collections.<DirectLL2Switch>emptyList();
		emptyRf.exceptions = Collections.<ExceptionClause>emptyList();
		Action emptyAct = new Action(pf, (ActionAST) null);
		emptyAct.chunks = Collections.<ActionChunk>emptyList();
		emptyRf.finallyAction = emptyAct;
		CodeBlockForOuterMostAlt soleNullAlt = new CodeBlockForOuterMostAlt(pf, m.g.getRule("opt1").alt[1]);
		soleNullAlt.alt = null;
		soleNullAlt.omitBraces = true;
		soleNullAlt.ops = Collections.<SrcOp>emptyList();
		emptyRf.code = Collections.<SrcOp>singletonList(soleNullAlt);
		List<String> outM = new ArrayList<String>();
		FlatCstRuleEmitter.emitRule(m.file.parser, m.g, emptyRf, outM);
		assertFalse(outM.isEmpty());
	}

	@Test
	public void testFlatCstBroadEligibilityHelperBranchSweep() {
		// Cover every remaining short-circuit branch in FlatCstBroadEligibilityHelper!
		BuiltModel m = buildModel(
			"grammar BroadSweep;\n" +
			"start : diamA diamB roOut argsRule[1] retRule ;\n" +
			"diamA : shared ;\n" +
			"diamB : shared ;\n" +
			"shared : ID ;\n" +
			"roOut : t=ID { int ty = $t.type; } ;\n" +
			"argsRule[int a] : ID ;\n" +
			"retRule returns [int r] : ID ;\n" +
			"resLbl locals [int _ctx] : t=ID ;\n" +
			"ruleRefAct : s=shared { String txt = $s.text; } ;\n" +
			"ID : [a-z]+ ;\n", "-flat-cst");

		// 1) Guard branches on line 96 (null atn, null rules, empty rules, null funcs)
		assertFalse(FlatCstBroadEligibilityHelper.analyze(m.g, null).hasAnyEntry());
		org.antlr.v4.runtime.atn.ATN savedAtn = m.g.atn;
		try {
			m.g.atn = null;
			assertFalse(FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs).hasAnyEntry());
		}
		finally {
			m.g.atn = savedAtn;
		}

		// 2) Normal analyze with funcs containing a null slot + outlinedAltHelper on roOut (usedRo non-empty -> line 269!)
		//    and on shared (both empty -> line 269 true!)
		RuleFunction roRf = null;
		RuleFunction sharedRf = null;
		for (RuleFunction rf : m.file.parser.funcs) {
			if ("roOut".equals(rf.name)) roRf = rf;
			if ("shared".equals(rf.name)) sharedRf = rf;
		}
		assertNotNull(roRf);
		assertNotNull(sharedRf);
		OutlinedAltHelper dummyHelper = new OutlinedAltHelper(
			m.factory, "_h", "Ctx", false, false, false, Collections.<SrcOp>emptyList());
		roRf.outlinedAltHelpers = Collections.singletonList(dummyHelper);
		sharedRf.outlinedAltHelpers = Collections.singletonList(dummyHelper);

		List<RuleFunction> funcsWithNull = new ArrayList<RuleFunction>(m.file.parser.funcs);
		funcsWithNull.add(null);
		FlatCstBroadEligibilityHelper.Plan p1 = FlatCstBroadEligibilityHelper.analyze(m.g, funcsWithNull);
		assertFalse("roOut with outlinedAltHelper + usedRo must be rejected", p1.directEligible.contains("roOut"));
		assertTrue("shared with outlinedAltHelper and 0 locals/RO labels stays eligible",
			p1.directEligible.contains("shared"));
		assertFalse("ruleRefAct with $s.text must be rejected (lines 254, 284)",
			p1.directEligible.contains("ruleRefAct"));

		// 3) Rule with null alt slot (line 281), null actions/namedActions/exceptions, empty action text (line 461),
		//    and Attribute with null name (line 476)!
		Rule rShared = m.g.getRule("shared");
		Alternative[] savedAlt = rShared.alt;
		List<ActionAST> savedActs = rShared.actions;
		Map<String, ActionAST> savedNamed = rShared.namedActions;
		List<GrammarAST> savedEx = rShared.exceptions;
		Rule rArgs = m.g.getRule("argsRule");
		Attribute attrA = rArgs.args.attributes.get("a");
		String savedAttrName = attrA.name;
		try {
			rShared.alt = new Alternative[] { null, null };
			rShared.actions = Arrays.<ActionAST>asList(null,
				new ActionAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "")));
			rShared.namedActions = new LinkedHashMap<String, ActionAST>();
			rShared.namedActions.put("init", null);
			rShared.exceptions = Collections.<GrammarAST>singletonList(null);
			attrA.name = null;
			FlatCstBroadEligibilityHelper.Plan p2 = FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs);
			assertFalse(p2.directEligible.contains("argsRule"));

			// Also null r.actions, null r.namedActions, null r.exceptions, null rf.namedActions/exceptions
			rShared.actions = null;
			rShared.namedActions = null;
			rShared.exceptions = null;
			sharedRf.namedActions = null;
			sharedRf.exceptions = null;
			assertNotNull(FlatCstBroadEligibilityHelper.analyze(m.g, m.file.parser.funcs));
		}
		finally {
			rShared.alt = savedAlt;
			rShared.actions = savedActs;
			rShared.namedActions = savedNamed;
			rShared.exceptions = savedEx;
			attrA.name = savedAttrName;
		}
	}
}
