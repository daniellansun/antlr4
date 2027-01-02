/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_index;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_type;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.DecisionState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Alternative;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration-5 branch-completion sweep across {@link JavaFastPathPerfLint},
 * {@link GreenCstCodeGenSupport}, {@link AstProjectionDefaultInferrer},
 * {@link AstProjectionValidator}, and {@link FlatCstActionLoweringHelper}.
 */
public class TestCovCodegenIter5LintGreenAndAst {

	private static Grammar loadGrammar(String grammarText, String... args) {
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
		assertNotNull("Grammar ATN must build", g.atn);
		return g;
	}

	@Test
	public void testJavaFastPathPerfLintBaseContextAndSingleAltLabeledBranches() {
		// 1) Labeled-alt rule with baseContext pointing to:
		//    - a rule with args (line 260!)
		//    - a rule with locals (line 260!)
		//    - a rule with returns (line 260!)
		//    - a non-existent baseContext (line 258!)
		//    - a single-alt labeled rule where top-level block is NOT a DecisionState (line 305!)
		String gText =
			"grammar PlBaseCtx;\n" +
			"baseArgs[int x] : A ;\n" +
			"baseLocs locals [int y] : A ;\n" +
			"baseRets returns [int z] : A ;\n" +
			"subArgs : A #sA1 | B #sA2 ;\n" +
			"subLocs : A #sL1 | B #sL2 ;\n" +
			"subRets : A #sR1 | B #sR2 ;\n" +
			"oneAlt : {_ctx != null}? A #onlyOne ;\n" +
			"A : 'a' ; B : 'b' ;\n";
		Grammar g = loadGrammar(gText);
		g.getRule("subArgs").setBaseContext("baseArgs");
		g.getRule("subLocs").setBaseContext("baseLocs");
		g.getRule("subRets").setBaseContext("baseRets");
		List<JavaFastPathPerfLint.Finding> findings = JavaFastPathPerfLint.analyze(g);
		StringBuilder allMsg = new StringBuilder();
		for (JavaFastPathPerfLint.Finding f : findings) {
			allMsg.append(f.code).append(':').append(f.message).append('\n');
		}
		String report = allMsg.toString();
		assertTrue("Expected PL202 baseContext args/locals/returns diagnostic: " + report,
			report.contains("baseContext rule 'baseArgs'")
				&& report.contains("baseContext rule 'baseLocs'")
				&& report.contains("baseContext rule 'baseRets'"));

		// Also test non-existent baseContext (line 258!)
		Grammar badBase = loadGrammar(
			"grammar PlMissingBase;\n" +
			"r : A #a1 | B #a2 ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		badBase.getRule("r").setBaseContext("ghostRule");
		List<JavaFastPathPerfLint.Finding> fBad = JavaFastPathPerfLint.analyze(badBase);
		boolean sawNonCanonical = false;
		for (JavaFastPathPerfLint.Finding f : fBad) {
			if (f.message.contains("does not resolve to a canonical base rule")) {
				sawNonCanonical = true;
			}
		}
		assertTrue("Expected canonical baseContext PL202 finding", sawNonCanonical);

		// Also test left-recursive rule with nullable recursive alt (hits lines 190, 203!)
		Grammar nullLr = loadGrammar(
			"grammar PlNullLr;\n" +
			"e : e A? | B ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		List<JavaFastPathPerfLint.Finding> fNullLr = JavaFastPathPerfLint.analyze(nullLr);
		boolean sawNullable = false;
		for (JavaFastPathPerfLint.Finding f : fNullLr) {
			if (f.message.contains("nullable or empty on FIRST_1")) {
				sawNullable = true;
			}
		}
		assertTrue("Expected nullable FIRST_1 PL201 finding", sawNullable);
	}

	@Test
	public void testGreenCstPreambleGuardsAndAstDefaultInferrerAndActionLoweringBranches() {
		// 1) GreenCstCodeGenSupport.isSyntheticLeftRecPreambleAction edge guards (lines 168, 172, 176!)
		Tool t = new Tool();
		t.removeListeners();
		t.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { }
			@Override public void warning(ANTLRMessage msg) { }
		});
		GrammarRootAST root = t.parseGrammarFromString("grammar GPre; e : e '+' e | A ; A : 'a' ;");
		Grammar g = t.createGrammar(root);
		t.process(g, false);
		CodeGenerator cg = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(cg);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		ParserFile file = (ParserFile) ctrl.buildParserOutputModel(false);

		Rule eRule = g.getRule("e");
		assertNotNull(eRule);
		// Add a `{}` action with null atnState (hits line 168!)
		ActionAST nullStateAct = new ActionAST(
			new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ACTION, "{}"));
		nullStateAct.atnState = null;
		eRule.actions.add(nullStateAct);
		file.parser.flatCstMethods = null;
		GreenCstCodeGenSupport.populateGreenCst(pf, g, file.parser);
		assertNull("Empty {} action with null atnState is not synthetic preamble", file.parser.flatCstMethods);
		eRule.actions.remove(nullStateAct);

		// Temporarily mark RuleStartState.isPrecedenceRule = false (hits line 172!)
		RuleStartState rs = g.atn.ruleToStartState[eRule.index];
		boolean savedPrec = rs.isPrecedenceRule;
		try {
			rs.isPrecedenceRule = false;
			file.parser.flatCstMethods = null;
			GreenCstCodeGenSupport.populateGreenCst(pf, g, file.parser);
			assertNull(file.parser.flatCstMethods);
		}
		finally {
			rs.isPrecedenceRule = savedPrec;
		}

		// 2) AstProjectionDefaultInferrer: expansion cap hit inside CLOSURE / OPTIONAL / SET / multi-alt BLOCK
		//    (lines 121, 143, 152!) + AstProjectionValidator edge branches (sealed rule with 0 variants, unknown rule!)
		Grammar astG = loadGrammar(
			"grammar AstCaps;\n" +
			"root : (A B)* (C D)? (A | B) (A C | B D) ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d';\n");
		AstProjectionSpecParser.AstSpec emptySpec = new AstProjectionSpecParser.AstSpec();
		AstProjectionValidator.AstModel astModel = AstProjectionValidator.buildAndValidate(astG, emptySpec);
		assertNotNull(astModel);
		org.antlr.v4.tool.ast.AltAST altAst = AstProjectionDefaultInferrer.collectOuterAltAsts(astG.getRule("root")).get(0);
		// Exhaust visit cap right before CLOSURE / OPTIONAL / SET / BLOCK children (hits lines 121, 143, 152!)
		for (int remaining = 1; remaining <= 12; remaining++) {
			AstProjectionDefaultInferrer.extractRawElements(
				astG, altAst, emptySpec, astModel,
				new int[] { 0, AstProjectionDefaultInferrer.MAX_AST_EXPANSION_VISITS - remaining });
		}

		// AstProjectionValidator: capitalize(null) / capitalize("") indirectly & sealed rule with 0 alts
		Rule rRoot = astG.getRule("root");
		int savedNumAlts = rRoot.numberOfAlts;
		try {
			rRoot.numberOfAlts = 0;
			AstProjectionSpecParser.AstSpec sealedSpec = new AstProjectionSpecParser.AstSpec();
			sealedSpec.sealedRules.add("root");
			assertNull("Sealed rule with 0 variants must fail validation (lines 345-347)",
				AstProjectionValidator.buildAndValidate(astG, sealedSpec));
		}
		finally {
			rRoot.numberOfAlts = savedNumAlts;
		}

		// 3) FlatCstActionLoweringHelper branch sweep: SetAttr, TokenPropertyRef_*, LocalRef valid/invalid, null chunk
		Set<String> locals = new HashSet<String>(Collections.singleton("x"));
		Set<String> singleToks = new HashSet<String>(Collections.singleton("tok"));
		Set<String> forbidden = new HashSet<String>(Collections.singleton("bad"));
		Set<String> roOut = new HashSet<String>();

		Action badLocal = new Action(pf, (ActionAST) null);
		badLocal.chunks = Collections.<ActionChunk>singletonList(new LocalRef(null, "notALocal"));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badLocal, locals, singleToks, forbidden, roOut));

		Action badSetAttr = new Action(pf, (ActionAST) null);
		badSetAttr.chunks = Collections.<ActionChunk>singletonList(
			new SetAttr(null, "notALocal", Collections.<ActionChunk>emptyList()));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badSetAttr, locals, singleToks, forbidden, roOut));

		Action goodSetAttr = new Action(pf, (ActionAST) null);
		goodSetAttr.chunks = Collections.<ActionChunk>singletonList(
			new SetAttr(null, "x", Collections.<ActionChunk>singletonList(new TokenPropertyRef_type(null, "tok"))));
		assertTrue(FlatCstActionLoweringHelper.validateAction(goodSetAttr, locals, singleToks, forbidden, roOut));
		assertTrue(roOut.contains("tok"));

		Action badTokProp = new Action(pf, (ActionAST) null);
		badTokProp.chunks = Arrays.<ActionChunk>asList(
			new TokenPropertyRef_text(null, "unknownTok"),
			new TokenPropertyRef_index(null, "tok"));
		assertFalse(FlatCstActionLoweringHelper.validateAction(badTokProp, locals, singleToks, forbidden, roOut));
	}

	@Test
	public void testPerfLintDeepGuardsAndAstProjectionInferrerValidatorBranches() {
		// 1) JavaFastPathPerfLint remaining branches:
		//    - analyze(null), g.atn == null, g.rules == null (L93)
		//    - chained non-canonical baseContext (L257)
		//    - left-recursive rule where ALL recursive alts are nullable -> unionFirst.isNil() (L216)
		//    - isTopLevelDecisionLL1 decision < 0 and decision >= size (L308)
		//    - findPrecedenceStar nonGreedy / != 2 trans / !isDirectRuleStopLoopEnd (L317-318)
		//    - findInnerOperatorBlock >= 8 epsilon hops & non-epsilon transition (L328, L332)
		assertTrue(JavaFastPathPerfLint.analyze(null).isEmpty());
		Grammar gNullAtn = loadGrammar("grammar PlNullAtn; r : A ; A : 'a' ;");
		org.antlr.v4.runtime.atn.ATN savedAtn = gNullAtn.atn;
		org.antlr.v4.misc.OrderedHashMap<String, Rule> savedRules = gNullAtn.rules;
		try {
			gNullAtn.atn = null;
			assertTrue(JavaFastPathPerfLint.analyze(gNullAtn).isEmpty());
			gNullAtn.atn = savedAtn;
			gNullAtn.rules = null;
			assertTrue(JavaFastPathPerfLint.analyze(gNullAtn).isEmpty()); // L93 g.rules == null
		}
		finally {
			gNullAtn.atn = savedAtn;
			gNullAtn.rules = savedRules;
		}

		// Chained baseContext: r -> mid -> base (L257) AND clean baseContext: cleanSub -> base (L260 false!)
		Grammar gChain = loadGrammar(
			"grammar PlChain;\n" +
			"base : A ;\n" +
			"mid : A ;\n" +
			"r : A #a1 | B #a2 ;\n" +
			"cleanSub : A #c1 | B #c2 ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		gChain.getRule("mid").setBaseContext("base");
		gChain.getRule("r").setBaseContext("mid");
		gChain.getRule("cleanSub").setBaseContext("base");
		List<JavaFastPathPerfLint.Finding> fChain = JavaFastPathPerfLint.analyze(gChain);
		boolean sawChain = false;
		for (JavaFastPathPerfLint.Finding f : fChain) {
			if (f.message.contains("canonical base rule")) sawChain = true;
		}
		assertTrue(sawChain);

		// Decision index out-of-range in isTopLevelDecisionLL1 (L308)
		Grammar gDecOob = loadGrammar("grammar PlDecOob; r : {_ctx != null}? A #a | A B #b ; A:'a'; B:'b';");
		ATNState topBlk = gDecOob.atn.ruleToStartState[0].transition(0).target;
		int origDec = ((DecisionState) topBlk).decision;
		try {
			((DecisionState) topBlk).decision = -1;
			assertFalse(JavaFastPathPerfLint.analyze(gDecOob).isEmpty());
			((DecisionState) topBlk).decision = 9999;
			assertFalse(JavaFastPathPerfLint.analyze(gDecOob).isEmpty());
		}
		finally {
			((DecisionState) topBlk).decision = origDec;
		}

		// Left-recursive rule with EOF-only / empty recursive alt + star loop edge shapes (L189, 216, 317-318, 328, 332)
		Grammar gLrShapes = loadGrammar("grammar PlLrShp; e : e '+' e | e '*' e | A ; A:'a';");
		StarLoopEntryState lrStar = null;
		for (ATNState st : gLrShapes.atn.states) {
			if (st instanceof StarLoopEntryState && st.ruleIndex == 0) {
				lrStar = (StarLoopEntryState) st;
				break;
			}
		}
		assertNotNull(lrStar);
		boolean savedNg = lrStar.nonGreedy;
		org.antlr.v4.runtime.atn.Transition savedT0 = lrStar.transition(0);
		org.antlr.v4.runtime.atn.Transition savedT1 = lrStar.transition(1);
		try {
			// Non-greedy star -> skipped by findPrecedenceStar (L317)
			lrStar.nonGreedy = true;
			JavaFastPathPerfLint.analyze(gLrShapes);
			lrStar.nonGreedy = false;

			// Loop exit not pointing to direct rule stop -> skipped by findPrecedenceStar (L318)
			BasicState bogusExit = new BasicState();
			lrStar.setTransition(1, new EpsilonTransition(bogusExit));
			JavaFastPathPerfLint.analyze(gLrShapes);
			lrStar.setTransition(1, savedT1);

			// 9-hop epsilon chain from star.transition(0) -> exceeds hops < 8 in findInnerOperatorBlock (L328)
			BasicState chainHead = new BasicState();
			BasicState cur = chainHead;
			for (int i = 0; i < 9; i++) {
				BasicState nxt = new BasicState();
				cur.addTransition(new EpsilonTransition(nxt));
				cur = nxt;
			}
			lrStar.setTransition(0, new EpsilonTransition(chainHead));
			JavaFastPathPerfLint.analyze(gLrShapes);

			// Non-epsilon single transition & 0-transition dead state in findInnerOperatorBlock (L332),
			// plus 3-transition star (L317) and LeftRecursiveRule originalAST==null (L107)
			BasicState atomHop = new BasicState();
			atomHop.addTransition(new AtomTransition(new BasicState(), 1));
			lrStar.setTransition(0, new EpsilonTransition(atomHop));
			JavaFastPathPerfLint.analyze(gLrShapes);
			lrStar.setTransition(0, new EpsilonTransition(new BasicState())); // 0 transitions (L332)
			JavaFastPathPerfLint.analyze(gLrShapes);

			lrStar.addTransition(new EpsilonTransition(new BasicState())); // 3 transitions (L317)
			JavaFastPathPerfLint.analyze(gLrShapes);
			lrStar.removeTransition(2);

			LeftRecursiveRule lrE = (LeftRecursiveRule) gLrShapes.getRule("e");
			org.antlr.v4.tool.ast.RuleAST savedOrigLr = lrE.originalAST;
			try {
				lrE.originalAST = null;
				JavaFastPathPerfLint.analyze(gLrShapes); // L107
			}
			finally {
				lrE.originalAST = savedOrigLr;
			}

			// Inner BlockStartState whose 2 alts have empty / EOF-only LOOK -> unionFirst.isNil() (L189, L216)
			org.antlr.v4.runtime.atn.BasicBlockStartState emptyInner = new org.antlr.v4.runtime.atn.BasicBlockStartState();
			BasicState emptyAlt1 = new BasicState();
			BasicState eofAlt2 = new BasicState();
			BasicState eofSink = new BasicState();
			gLrShapes.atn.addState(emptyInner);
			gLrShapes.atn.addState(emptyAlt1);
			gLrShapes.atn.addState(eofAlt2);
			gLrShapes.atn.addState(eofSink);
			eofAlt2.addTransition(new AtomTransition(eofSink, org.antlr.v4.runtime.Token.EOF));
			emptyInner.addTransition(new EpsilonTransition(emptyAlt1));
			emptyInner.addTransition(new EpsilonTransition(eofAlt2));
			lrStar.setTransition(0, new EpsilonTransition(emptyInner));
			List<JavaFastPathPerfLint.Finding> fEmpty = JavaFastPathPerfLint.analyze(gLrShapes);
			assertFalse(fEmpty.isEmpty());
		}
		finally {
			lrStar.nonGreedy = savedNg;
			lrStar.setTransition(0, savedT0);
			lrStar.setTransition(1, savedT1);
		}

		// 2) AstProjectionDefaultInferrer & AstProjectionValidator remaining branches:
		//    - totalRawElems length 1 (Inferrer L111)
		//    - PLUS_ASSIGN inside repeat & outside repeat (L161)
		//    - pruned RULE_REF & unknown RULE_REF (L169, Validator L256)
		//    - inlined 1-alt rule inside optional & outside optional (L174)
		//    - Java keyword token CLASS -> field name "class" disambiguated (L265)
		//    - collectOuterAltAsts on LeftRecursiveRule with null originalAST & non-AltAST block child (L332, 336, 340, 347-348)
		//    - findMatchingRawElem via prefix.equalsIgnoreCase(baseFieldName(e)) (L373)
		//    - Validator: single-alt rule WITH altLabel (L305), non-rule / repeated / optional single-elem pass-through rejection (L317),
		//      explicit field binding optional+list (L460), binding to "Node", targetBase, targetVariant, incompatible with/without vars (L483-487),
		//      resolveAltNumber with empty alt-label list (L523)
		Grammar astG = loadGrammar(
			"grammar AstDeep;\n" +
			"root : CLASS (x+=ID)* (y=ID)* singleInl? prunedRule subLabeled multiNoPass optRule ;\n" +
			"singleInl : ID ;\n" +
			"prunedRule : ID ;\n" +
			"subLabeled : ID #onlyLbl ;\n" +
			"multiNoPass : ID | (multiNoPass)+ | (multiNoPass)? ;\n" +
			"optRule : (subRule)? (subRule)* ID ID ;\n" +
			"subRule : ID #subV1 | CLASS #subV2 ;\n" +
			"lrRule : lrRule '+' lrRule | ID ;\n" +
			"CLASS : 'class' ; ID : [a-z]+ ;\n");

		AstProjectionSpecParser.AstSpec spec = AstProjectionSpecParser.parseContent(astG.tool, "test.ast",
			"prune prunedRule;\n" +
			"inline singleInl;\n" +
			"node SubVar from subRule#subV1 { val : String <- ID; }\n" +
			"node OptNode from optRule { a : Node <- subRule0; b : List<SubRuleAst> <- subRule0; c : String <- id0; d : String <- id1; }\n");
		assertNotNull(spec);
		AstProjectionValidator.AstModel model = AstProjectionValidator.buildAndValidate(astG, spec);
		assertNotNull("Expected valid AST model covering prune rule, inline, keyword field, Node/List bindings, case-insensitive id0", model);

		// Bind rule element to declared variant SubVar (L487 false) AND incompatible type when targetVars != null vs null (L485, 487)
		AstProjectionSpecParser.AstSpec varBindSpec = AstProjectionSpecParser.parseContent(astG.tool, "var.ast",
			"node SubVar from subRule#subV1 { val : String <- ID; }\n" +
			"node OptVar from optRule { a : SubVar <- subRule0; }\n");
		assertNotNull(AstProjectionValidator.buildAndValidate(astG, varBindSpec));

		AstProjectionSpecParser.AstSpec badTypeSpec = AstProjectionSpecParser.parseContent(astG.tool, "bad.ast",
			"node SubVar from subRule#subV1 { val : String <- ID; }\n" +
			"node OptBad from optRule { a : RootAst <- subRule0; }\n");
		assertNull(AstProjectionValidator.buildAndValidate(astG, badTypeSpec));

		AstProjectionSpecParser.AstSpec badTypeNoVarsSpec = AstProjectionSpecParser.parseContent(astG.tool, "bad2.ast",
			"node OptBad2 from optRule { a : RootAst <- subRule0; }\n");
		assertNull(AstProjectionValidator.buildAndValidate(astG, badTypeNoVarsSpec));

		// Inferrer L111 (totalRawElems length 1) + L169 (unknown RULE_REF target == null)
		AltAST synthUnknownRef = new AltAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT"));
		synthUnknownRef.addChild(new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.RULE_REF, "noSuchRule")));
		List<AstProjectionDefaultInferrer.RawElem> elems =
			AstProjectionDefaultInferrer.extractRawElements(astG, synthUnknownRef, spec, model, new int[] { 0 });
		assertNotNull(elems);
		assertTrue(elems.isEmpty());

		// collectOuterAltAsts edge branches on LeftRecursiveRule (L332, 336, 340) & r.alt nulls (L347-348)
		LeftRecursiveRule lrR = (LeftRecursiveRule) astG.getRule("lrRule");
		org.antlr.v4.tool.ast.RuleAST savedOrig = lrR.getOriginalAST();
		Alternative[] savedLrAlts = lrR.alt;
		try {
			// originalAST with BLOCK containing only a non-AltAST child -> L336 false & L340 list.isEmpty()!
			org.antlr.v4.tool.ast.RuleAST fakeOrig = new org.antlr.v4.tool.ast.RuleAST(org.antlr.v4.parse.ANTLRParser.RULE);
			GrammarAST blkNoAlts = new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.BLOCK, "BLOCK"));
			blkNoAlts.addChild(new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.OPTIONS, "OPTIONS")));
			fakeOrig.addChild(blkNoAlts);
			lrR.originalAST = fakeOrig;
			assertFalse(AstProjectionDefaultInferrer.collectOuterAltAsts(lrR).isEmpty());

			lrR.originalAST = null;
			lrR.alt = new Alternative[] { null, new Alternative(lrR, 1) }; // non-null alt with ast==null (L348) & numberOfAlts > alt.length (L347)
			int savedLrNumAlts = lrR.numberOfAlts;
			try {
				lrR.numberOfAlts = 5;
				assertTrue(AstProjectionDefaultInferrer.collectOuterAltAsts(lrR).isEmpty());
			}
			finally {
				lrR.numberOfAlts = savedLrNumAlts;
			}
		}
		finally {
			lrR.originalAST = savedOrig;
			lrR.alt = savedLrAlts;
		}

		// Validator L308 (alt - 1 >= altAsts.size()) & unknown alt label check
		AstProjectionSpecParser.AstSpec unknownLblSpec = AstProjectionSpecParser.parseContent(astG.tool, "unk.ast",
			"node BadV1 from subRule#noSuchAlt { val : String <- ID; }\n");
		assertNull(AstProjectionValidator.buildAndValidate(astG, unknownLblSpec));
		// Validator L308 (alt - 1 >= altAsts.size()): LeftRecursiveRule with 2 original alts but originalAST holding 1 AltAST
		org.antlr.v4.tool.ast.RuleAST oneAltOrig = new org.antlr.v4.tool.ast.RuleAST(org.antlr.v4.parse.ANTLRParser.RULE);
		GrammarAST blkOneAlt = new GrammarAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.BLOCK, "BLOCK"));
		blkOneAlt.addChild(new AltAST(new org.antlr.runtime.CommonToken(org.antlr.v4.parse.ANTLRParser.ALT, "ALT")));
		oneAltOrig.addChild(blkOneAlt);
		try {
			lrR.originalAST = oneAltOrig;
			assertNotNull(AstProjectionValidator.buildAndValidate(astG, new AstProjectionSpecParser.AstSpec()));
		}
		finally {
			lrR.originalAST = savedOrig;
		}
	}
}
