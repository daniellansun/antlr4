/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OptionalBlock;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.StarBlock;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.PrecedencePredicateTransition;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.AttributeDict;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LeftRecursiveRule;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.compiler.CompiledST;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 2 branch-completion tests for core codegen and optimizer classes:
 * {@link JavaLeftRecursiveSafetyAnalyzer}, {@link FastObjectModelAdaptor},
 * {@link CodeGenerator}, {@link OutputModelController},
 * {@link JavaCompactLayoutOptimizer}, {@link JavaPrecedenceSwitchOptimizer},
 * {@link JavaOutputModelOptimizer}, {@link CodeGenPipeline}, {@link Target},
 * {@link JavaTarget}, {@link ActionTranslator}, {@link SplitParserCodeGenSupport},
 * {@link PrecompiledSTGroup}, {@link JavaIdentifierScanner}, and
 * {@link OutputModelWalker}.
 */
public class TestCovIter2CodegenCoreBranches {

	@Test
	public void testJavaLeftRecursiveSafetyAnalyzerAllBranchMatrix() throws Exception {
		Grammar g = buildGrammar(
			"grammar LrSafBr;\n" +
			"e : e '+' e | A ;\n" +
			"r[int a] returns [int ret] locals [int loc = 1] : A ;\n" +
			"A : 'a' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory pf = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(pf);
		pf.setController(ctrl);
		JavaLeftRecursiveSafetyAnalyzer analyzer = new JavaLeftRecursiveSafetyAnalyzer(ctrl);

		// 1. isSyntheticPrecedencePred matrix: atnState==null, transitions!=1, wrong text, {_prec(N)}?, {precpred(_ctx, N)}?, null text
		PredAST pNullState = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_prec(2)}?"));
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(pNullState));

		BasicState bs0 = new BasicState();
		PredAST pNoTrans = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_prec(2)}?"));
		pNoTrans.atnState = bs0;
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(pNoTrans));

		BasicState bsPrec = new BasicState();
		bsPrec.addTransition(new PrecedencePredicateTransition(new BasicState(), 3));
		PredAST pFast = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_prec(3)}?"));
		pFast.atnState = bsPrec;
		assertTrue(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(pFast));

		PredAST pStd = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{precpred(_ctx, 3)}?"));
		pStd.atnState = bsPrec;
		assertTrue(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(pStd));

		PredAST pMismatch = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{customPred()}?"));
		pMismatch.atnState = bsPrec;
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(pMismatch));

		PredAST pNullTxt = new PredAST(new CommonToken(ANTLRParser.SEMPRED, null));
		pNullTxt.atnState = bsPrec;
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(pNullTxt));

		// 2. Private helpers: astMentionsAny(null), ARG_ACTION mentioning blocked id, ActionAST mentioning blocked id,
		//    GrammarASTWithOptions option referencing blocked id, dictMentionsAny (args/retvals/locals decl & initValue),
		//    ruleMentionsAny with null actions/namedActions/exceptions and short exception AST
		Method astMentions = JavaLeftRecursiveSafetyAnalyzer.class.getDeclaredMethod("astMentionsAny", GrammarAST.class, String[].class);
		Method ruleMentions = JavaLeftRecursiveSafetyAnalyzer.class.getDeclaredMethod("ruleMentionsAny", Rule.class, String[].class);
		Method dictMentions = JavaLeftRecursiveSafetyAnalyzer.class.getDeclaredMethod("dictMentionsAny", AttributeDict.class, String[].class);
		astMentions.setAccessible(true);
		ruleMentions.setAccessible(true);
		dictMentions.setAccessible(true);

		String[] blocked = new String[]{"_prevctx", "_input"};
		assertFalse((Boolean) astMentions.invoke(null, null, blocked));
		assertTrue((Boolean) astMentions.invoke(null, new GrammarAST(new CommonToken(ANTLRParser.ARG_ACTION, "_prevctx")), blocked));
		assertFalse((Boolean) astMentions.invoke(null, new GrammarAST(new CommonToken(ANTLRParser.ARG_ACTION, "1 + 2")), blocked));
		assertTrue((Boolean) astMentions.invoke(null, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ _input.LA(1); }")), blocked));
		assertFalse((Boolean) astMentions.invoke(null, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int x = 1; }")), blocked));

		RuleRefAST withOpts = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		withOpts.setOption("k1", new GrammarAST(new CommonToken(ANTLRParser.ID, "safe")));
		assertFalse((Boolean) astMentions.invoke(null, withOpts, blocked));
		GrammarAST nestedOpt = new GrammarAST(new CommonToken(ANTLRParser.ID, "outer"));
		nestedOpt.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ _prevctx }")));
		withOpts.setOption("k2", nestedOpt);
		assertTrue((Boolean) astMentions.invoke(null, withOpts, blocked));

		// dictMentionsAny: decl match, initValue match, null attribute value
		AttributeDict dict = new AttributeDict(AttributeDict.DictType.LOCAL);
		Attribute aDecl = new Attribute("x", "int _prevctx");
		dict.add(aDecl);
		assertTrue((Boolean) dictMentions.invoke(null, dict, blocked));
		AttributeDict dictInit = new AttributeDict(AttributeDict.DictType.LOCAL);
		Attribute aInit = new Attribute("y", "int y");
		aInit.initValue = "_input.index()";
		dictInit.add(aInit);
		assertTrue((Boolean) dictMentions.invoke(null, dictInit, blocked));

		// ruleMentionsAny with null actions/namedActions/exceptions, short exception, args/retvals/locals matching
		Rule r = g.getRule("r");
		List<ActionAST> origActs = r.actions;
		Map<String, ActionAST> origNamed = r.namedActions;
		List<GrammarAST> origExcs = r.exceptions;
		AttributeDict origArgs = r.args;
		AttributeDict origRets = r.retvals;
		try {
			r.actions = null;
			r.namedActions = null;
			r.exceptions = null;
			assertFalse((Boolean) ruleMentions.invoke(null, r, blocked));

			// Short exception AST (childCount < 2) and null entry
			GrammarAST shortEx = new GrammarAST(new CommonToken(ANTLRParser.CATCH, "catch"));
			shortEx.addChild(new GrammarAST(new CommonToken(ANTLRParser.ARG_ACTION, "Exception e")));
			r.exceptions = Arrays.<GrammarAST>asList(null, shortEx);
			assertFalse((Boolean) ruleMentions.invoke(null, r, blocked));

			// args & retvals matching blocked ids (L231)
			r.args = dict;
			assertTrue((Boolean) ruleMentions.invoke(null, r, blocked));
			r.args = origArgs;
			r.retvals = dictInit;
			assertTrue((Boolean) ruleMentions.invoke(null, r, blocked));
		}
		finally {
			r.actions = origActs;
			r.namedActions = origNamed;
			r.exceptions = origExcs;
			r.args = origArgs;
			r.retvals = origRets;
		}

		// 3. canOmitPrevCtx with null recPrimaryAlts / null recOpAlts / non-empty leftRecursiveRuleRefLabels
		LeftRecursiveRule lrr = (LeftRecursiveRule) g.getRule("e");
		LeftRecursiveRuleFunction lrf = new LeftRecursiveRuleFunction(pf, lrr);
		List<LeftRecursiveRuleAltInfo> origPrim = lrr.recPrimaryAlts;
		try {
			lrr.recPrimaryAlts = null;
			assertTrue(analyzer.canOmitPrevCtx(lrr, lrf));
			lrr.recPrimaryAlts = Collections.<LeftRecursiveRuleAltInfo>singletonList(null);
			assertTrue(analyzer.canOmitPrevCtx(lrr, lrf));
		}
		finally {
			lrr.recPrimaryAlts = origPrim;
		}
	}

	@Test
	public void testFastObjectModelAdaptorSuperMethodBridgeAndFieldPriority() throws Exception {
		FastObjectModelAdaptor adaptor = FastObjectModelAdaptor.INSTANCE;

		// 1. Non-public subclass OVERRIDING public superclass method -> hits findPublicSuperOrInterfaceMethod L211-212!
		PublicParent overridingSub = new PkgOverridingSub();
		assertEquals("overridden-in-pkg", adaptor.getProperty(null, null, overridingSub, "parentProp", "parentProp"));

		// 2. Non-public subclass implementing package-private interface extending public interface -> L226 false branch
		assertEquals("from-pub-iface", adaptor.getProperty(null, null, overridingSub, "ifaceProp", "ifaceProp"));

		// 3. Non-public subclass whose public superclass declares ONLY a bridge method for getCovariant -> L249, L252-253
		assertEquals("bridge-target", adaptor.getProperty(null, null, new PkgBridgeSub(), "covariant", "covariant"));

		// 4. Direct reflection test of putFieldIfBetter when superclass field is inserted BEFORE subclass field (L170-173)
		Method putField = FastObjectModelAdaptor.class.getDeclaredMethod(
			"putFieldIfBetter", Map.class, Map.class, String.class, Field.class);
		putField.setAccessible(true);
		Field baseF = ShadowParent.class.getField("shared");
		Field subF = ShadowChild.class.getField("shared");
		Map<String, java.lang.reflect.Member> memberMap = new HashMap<String, java.lang.reflect.Member>();
		Map<String, Integer> prioMap = new HashMap<String, Integer>();
		putField.invoke(null, memberMap, prioMap, "shared", baseF);
		putField.invoke(null, memberMap, prioMap, "shared", subF); // subclass replaces superclass field (L173!)
		assertSame(subF, memberMap.get("shared"));
		// Higher priority entry (method prio 8) is NOT replaced by field (L168 false branch)
		prioMap.put("methodKey", Integer.valueOf(8));
		putField.invoke(null, memberMap, prioMap, "methodKey", subF);
		assertNull(memberMap.get("methodKey"));
		// Duplicate same-declaring-class field does not overwrite (L171 false branch)
		putField.invoke(null, memberMap, prioMap, "shared", subF);
		assertSame(subF, memberMap.get("shared"));
	}

	@Test
	public void testCodeGeneratorProvidersVocabAndCodeGenPipelineBranches() throws Exception {
		// 1. CodeGenerator static SPI provider helpers: getTargetProviders(null), registerProvider(null),
		//    duplicate non-Java provider, and cleared WeakReference rediscovery (L156, L160-167, L171-172, L194, L219-220, L228)
		Method getProviders = CodeGenerator.class.getDeclaredMethod("getTargetProviders", ClassLoader.class);
		Method regProvider = CodeGenerator.class.getDeclaredMethod("registerProvider", Map.class, TargetProvider.class);
		Method resolveProvider = CodeGenerator.class.getDeclaredMethod("resolveTargetProviderClass", String.class);
		getProviders.setAccessible(true);
		regProvider.setAccessible(true);
		resolveProvider.setAccessible(true);

		assertNotNull(getProviders.invoke(null, new Object[]{null}));

		Map<String, WeakReference<Class<? extends TargetProvider>>> pmap =
			new LinkedHashMap<String, WeakReference<Class<? extends TargetProvider>>>();
		regProvider.invoke(null, pmap, null); // hits L219-220
		assertTrue(pmap.isEmpty());

		TargetProvider custom1 = new DummyTargetProviderA();
		TargetProvider custom2 = new DummyTargetProviderB();
		regProvider.invoke(null, pmap, custom1);
		regProvider.invoke(null, pmap, custom2); // existing != null && existing != JavaTargetProvider -> L228 false branch
		assertSame(DummyTargetProviderA.class, pmap.get("DummyLang").get());

		// Cleared WeakReference rediscovery (L156 false -> L160-167) on an isolated ClassLoader
		Field cacheField = CodeGenerator.class.getDeclaredField("TARGET_PROVIDER_CACHE");
		cacheField.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<ClassLoader, Map<String, WeakReference<Class<? extends TargetProvider>>>> cache =
			(Map<ClassLoader, Map<String, WeakReference<Class<? extends TargetProvider>>>>) cacheField.get(null);
		ClassLoader isolatedCl = new ClassLoader(CodeGenerator.class.getClassLoader()) { };
		Map<String, WeakReference<Class<? extends TargetProvider>>> clearedEntry =
			new LinkedHashMap<String, WeakReference<Class<? extends TargetProvider>>>();
		clearedEntry.put("Java", new WeakReference<Class<? extends TargetProvider>>(null));
		clearedEntry.put("GoneLang", new WeakReference<Class<? extends TargetProvider>>(null));
		ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
		try {
			synchronized (cache) {
				cache.put(isolatedCl, clearedEntry);
			}
			Thread.currentThread().setContextClassLoader(isolatedCl);
			Object rediscovered = resolveProvider.invoke(null, "Java");
			assertNotNull("Cleared WeakReference for Java must be rediscovered", rediscovered);
			// Re-seed cleared entry for missing language so refreshedRef == null (L167 false branch)
			synchronized (cache) {
				cache.put(isolatedCl, clearedEntry);
			}
			assertNull(resolveProvider.invoke(null, "GoneLang"));
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevTccl);
			synchronized (cache) {
				cache.remove(isolatedCl);
			}
		}

		// 2. CodeGenerator.writeRecognizer(st, true), writeVocabFile when vocabFileName == null, write with target == null
		Grammar g = buildGrammar("grammar CgBr; s : A ; A : 'a' ;");
		final List<String> written = new ArrayList<String>();
		Tool memTool = new Tool() {
			@Override
			public Writer getOutputFileWriter(Grammar grammar, String fileName) {
				written.add(fileName);
				return new StringWriter();
			}
		};
		final List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
		memTool.removeListeners();
		memTool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { errs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Grammar mg = memTool.createGrammar(memTool.parseGrammarFromString("grammar MemCg; s : A ; A : 'a' ;"));
		mg.fileName = "MemCg.g4";
		memTool.process(mg, false);
		CodeGenerator memGen = new CodeGenerator(mg) {
			@Override public String getVocabFileName() { return null; }
		};
		memGen.writeRecognizer(new ST("hdr"), true); // L330 header=true
		assertTrue(written.contains("MemCgParser.java"));
		int countBeforeVocab = written.size();
		memGen.writeVocabFile(); // L394 fileName == null -> no-op
		assertEquals(countBeforeVocab, written.size());

		// 3. CodeGenPipeline with needsHeader=true, wantsBaseListener=false, wantsBaseVisitor=false (L73,86,97,101,111,122,126)
		memTool.gen_listener = true;
		memTool.gen_visitor = true;
		CodeGenerator hdrGen = new CodeGenerator(mg) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean needsHeader() { return true; }
					@Override public boolean wantsBaseListener() { return false; }
					@Override public boolean wantsBaseVisitor() { return false; }
				};
			}
		};
		// Run pipeline via reflection/direct path with ST4 templates missing *Header (records errors cleanly without crashing)
		CodeGenPipeline pipe = new CodeGenPipeline(mg);
		// Verify writeRecognizer(ST, gen, true) directly
		pipe.writeRecognizer(new ST("ok"), hdrGen, true);
		assertTrue(written.size() > countBeforeVocab);

		// 4. Target base methods: getRuleFunctionContextStructName(lexerRuleFn), getElementListName, getElementName(rule)
		Grammar lg = buildGrammar("lexer grammar TBlex; A : 'a' ;");
		CodeGenerator lgen = new CodeGenerator(lg);
		ParserFactory pf = new ParserFactory(new CodeGenerator(g));
		pf.setController(new OutputModelController(pf));
		RuleFunction lexRf = new RuleFunction(pf, g.getRule("s"));
		lexRf.rule = lg.getRule("A");
		Target baseLexT = new MinimalJavaNamedTarget(lgen);
		assertEquals("RuleContext", baseLexT.getRuleFunctionContextStructName(lexRf));
		Target baseParT = new MinimalJavaNamedTarget(new CodeGenerator(g));
		assertEquals("A", baseParT.getElementListName("A"));
		assertEquals("s", baseParT.getElementName("s"));
		assertEquals("unknownSym", baseParT.getElementName("unknownSym"));
		assertEquals("_wild", baseParT.getElementName("."));
	}

	@Test
	public void testOutputModelControllerOptimizersAndMiscCoreBranches() throws Exception {
		// 1. OutputModelController:
		//    (a) Defensive deferLeftRec checks on valid all-labeled left-rec rule:
		//        - all primary altLabels null (!anyLabeled -> L290-291)
		//        - missing altLabelCtxs key (!altLabelCtxs.containsKey -> L283-285)
		//        - mixed labeled + unlabeled primary alts in deferredLeftRec (L303-305)
		Grammar validLr = buildGrammar(
			"grammar LrDefBr;\n" +
			"e : e '+' e # AddOp\n" +
			"  | A B     # P1\n" +
			"  | A C     # P2\n" +
			"  ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n");
		LeftRecursiveRule lrRule = (LeftRecursiveRule) validLr.getRule("e");
		String origL0 = lrRule.recPrimaryAlts.get(0).altLabel;
		String origL1 = lrRule.recPrimaryAlts.get(1).altLabel;
		try {
			// Case 1: all primary altLabels null -> !anyLabeled (L290-291)
			lrRule.recPrimaryAlts.get(0).altLabel = null;
			lrRule.recPrimaryAlts.get(1).altLabel = null;
			ParserFactory pf1 = new ParserFactory(new CodeGenerator(validLr));
			OutputModelController c1 = new OutputModelController(pf1);
			pf1.setController(c1);
			ParserFile m1 = (ParserFile) c1.buildParserOutputModel(false);
			assertFalse(((LeftRecursiveRuleFunction) m1.parser.funcs.get(0)).deferredLeftRec);

			// Case 2: missing altLabelCtxs key -> !altLabelCtxs.containsKey (L283-285)
			lrRule.recPrimaryAlts.get(0).altLabel = "MissingCtx";
			ParserFactory pf2 = new ParserFactory(new CodeGenerator(validLr));
			OutputModelController c2 = new OutputModelController(pf2);
			pf2.setController(c2);
			ParserFile m2 = (ParserFile) c2.buildParserOutputModel(false);
			assertFalse(((LeftRecursiveRuleFunction) m2.parser.funcs.get(0)).deferredLeftRec);

			// Case 3: mixed labeled + unlabeled primary alts -> deferredLeftRec true with hasLabel false branch (L303-305)
			lrRule.recPrimaryAlts.get(0).altLabel = origL0;
			lrRule.recPrimaryAlts.get(1).altLabel = null;
			ParserFactory pf3 = new ParserFactory(new CodeGenerator(validLr));
			OutputModelController c3 = new OutputModelController(pf3);
			pf3.setController(c3);
			ParserFile m3 = (ParserFile) c3.buildParserOutputModel(false);
			assertTrue(((LeftRecursiveRuleFunction) m3.parser.funcs.get(0)).deferredLeftRec);
		}
		finally {
			lrRule.recPrimaryAlts.get(0).altLabel = origL0;
			lrRule.recPrimaryAlts.get(1).altLabel = origL1;
		}

		//    (c) Left-recursive rule with @init action (L271) and single primary alt (L274)
		Grammar initLr = buildGrammar(
			"grammar LrInit;\n" +
			"e @init { int x = 0; } : e '+' e # Add | A # Atom ;\n" +
			"A : 'a' ;\n");
		assertNotNull(new CodeGenerator(initLr).generateParser(false));

		//    (d) Custom ST4 templates lacking optional formal args (useFusedRecAlt, fastRecStop, omitPrevCtx -> L316-317, L354-355, L373)
		Grammar stFallbackLr = buildGrammar(
			"grammar LrOldTpl;\n" +
			"e : e '+' e # Add | A B # P1 | A C # P2 ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n");
		CodeGenerator oldTplGen = new CodeGenerator(stFallbackLr) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					private STGroup custom;
					@Override
					public STGroup getTemplates() {
						if (custom == null) {
							STGroup child = new STGroupString(
								"recRuleDeferredAltInit(ctxName, decState, hasLabel) ::= \"/* old deferred */\"\n" +
								"recRuleSetStopToken() ::= \"_ctx.stop = _input.LT(-1);\"\n" +
								"recRuleSetPrevCtx() ::= \"_prevctx = _localctx;\"\n");
							child.importTemplates(super.getTemplates());
							custom = child;
						}
						return custom;
					}
				};
			}
		};
		String oldRendered = oldTplGen.generateParser(false).render();
		assertTrue(oldRendered.contains("/* old deferred */"));
		assertTrue(oldRendered.contains("_ctx.stop = _input.LT(-1);"));

		//    (e) buildNormalRuleFunction fallback where DirectSourceGenTriggers throws UnsupportedAstShape
		//        AND legacy SourceGenTriggers SUCCEEDS (L449-450!) using plain GrammarAST(BLOCK) wrapping valid AltAST
		Grammar fbOkG = buildGrammar("grammar FbOk; s : A ; A : 'a' ;");
		Rule fbRule = fbOkG.getRule("s");
		GrammarAST origBlk = (GrammarAST) fbRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST plainBlk = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		plainBlk.addChild(((GrammarAST) origBlk.getChild(0)).dupTree());
		int blkIdx = origBlk.getChildIndex();
		fbRule.ast.setChild(blkIdx, plainBlk);
		CodeGenerator fbOkGen = new CodeGenerator(fbOkG);
		ParserFactory fbOkPf = new ParserFactory(fbOkGen);
		OutputModelController fbOkCtrl = new OutputModelController(fbOkPf);
		fbOkPf.setController(fbOkCtrl);
		RuleFunction fbOkRf = fbOkPf.rule(fbRule);
		fbOkCtrl.currentRule.push(fbOkRf);
		fbOkCtrl.buildNormalRuleFunction(fbRule, fbOkRf);
		assertNotNull("Legacy SourceGenTriggers fallback must succeed on plain GrammarAST(BLOCK)", fbOkRf.code);
		assertFalse(fbOkRf.code.isEmpty());

		// 2. JavaCompactLayoutOptimizer remaining edge branches:
		//    containsAction(null) (L140-141), containsActionOps(null) (L153-154), packBlock(null/empty),
		//    MAX_GROUP_OPS cap (L197), omitBraces with locals/non-simple last op (L221),
		//    null names & non-empty labels on MatchToken/InvokeRule/OptionalBlock/LL1OptionalBlockSingleAlt
		Grammar optG = buildGrammar(
			"grammar CompOptBr;\n" +
			"s : A B C D E F G H I J K L M N ;\n" +
			"optR : (A)? (A B)? ;\n" +
			"starR : (A)* ;\n" +
			"A:'a';B:'b';C:'c';D:'d';E:'e';F:'f';G:'g';H:'h';I:'i';J:'j';K:'k';L:'l';M:'m';N:'n';");
		CodeGenerator optGen = new CodeGenerator(optG);
		ParserFactory optPf = new ParserFactory(optGen);
		OutputModelController optCtrl = new OutputModelController(optPf);
		optPf.setController(optCtrl);
		RuleFunction sRf = optPf.rule(optG.getRule("s"));
		optCtrl.currentRule.push(sRf);

		// LL1StarBlockSingleAlt with alts == null (hits containsAction(null) L140-141) and blk.ops == null (L153-154, L172)
		GrammarAST starAst = (GrammarAST) optG.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		LL1StarBlockSingleAlt nullAltsStar = new LL1StarBlockSingleAlt(optPf, starAst, Collections.singletonList(new CodeBlockForAlt(optPf)));
		nullAltsStar.alts = null;
		CodeBlockForAlt nullOpsBlk = new CodeBlockForAlt(optPf);
		nullOpsBlk.ops = null;
		LL1StarBlockSingleAlt nullOpsStar = new LL1StarBlockSingleAlt(optPf, starAst, Arrays.asList(null, nullOpsBlk));
		// Block with > MAX_GROUP_OPS (8) tiny MatchTokens -> hits group.size() < MAX_GROUP_OPS false branch (L197)
		TerminalAST tokA = (TerminalAST) optG.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		CodeBlockForAlt manyShort = new CodeBlockForAlt(optPf);
		for (int i = 0; i < 8; i++) {
			MatchToken mt = new MatchToken(optPf, tokA);
			mt.name = "A";
			manyShort.addOp(mt);
		}
		// MatchToken with null name & label, InvokeRule with args/labels/null name,
		// OptionalBlock & LL1OptionalBlockSingleAlt with null singleTokenMatch.name
		CodeBlockForAlt edgeWidths = new CodeBlockForAlt(optPf);
		edgeWidths.omitBraces = true;
		edgeWidths.addLocalDecl(new TokenDecl(optPf, "loc"));
		MatchToken nullNameMt = new MatchToken(optPf, tokA);
		nullNameMt.name = null;
		nullNameMt.labels = Collections.<org.antlr.v4.codegen.model.decl.Decl>singletonList(new TokenDecl(optPf, "t"));
		edgeWidths.addOp(nullNameMt);

		optCtrl.setCurrentOuterMostAlt(optG.getRule("s").alt[1]);
		optCtrl.currentOuterMostAlternativeBlock = new CodeBlockForOuterMostAlt(optPf, optG.getRule("s").alt[1]);
		InvokeRule irArgs = new InvokeRule(optPf, new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "s")), null);
		irArgs.argExprsChunks = Collections.<ActionChunk>singletonList(new ActionText(null, "1"));
		edgeWidths.addOp(irArgs);

		InvokeRule irNullName = new InvokeRule(optPf, new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "s")), null);
		irNullName.name = null;
		org.antlr.v4.runtime.misc.OrderedHashSet<org.antlr.v4.codegen.model.decl.Decl> irLbls =
			new org.antlr.v4.runtime.misc.OrderedHashSet<org.antlr.v4.codegen.model.decl.Decl>();
		irLbls.add(new TokenDecl(optPf, "r"));
		irNullName.labels = irLbls;
		edgeWidths.addOp(irNullName);

		GrammarAST optAst = (GrammarAST) optG.getRule("optR").ast.getFirstDescendantWithType(ANTLRParser.OPTIONAL);
		CodeBlockForAlt singleAltNullName = new CodeBlockForAlt(optPf);
		MatchToken mtNamed = new MatchToken(optPf, tokA);
		singleAltNullName.addOp(mtNamed);
		LL1OptionalBlockSingleAlt ll1OptNull = new LL1OptionalBlockSingleAlt(optPf, optAst, Collections.singletonList(singleAltNullName));
		OptionalBlock optBlkNull = new OptionalBlock(optPf, optAst, Collections.singletonList(singleAltNullName));
		mtNamed.name = null; // after constructor captured candidate!
		edgeWidths.addOp(ll1OptNull);
		edgeWidths.addOp(optBlkNull);
		// Non-simple last op so inlineBreak stays false even if locals empty
		CodeBlockForAlt nonSimpleLast = new CodeBlockForAlt(optPf);
		nonSimpleLast.omitBraces = true;
		nonSimpleLast.addOp(new CaptureNextToken(optPf, "cap"));

		sRf.hasLookaheadBlock = true;
		sRf.code = Arrays.<SrcOp>asList(nullAltsStar, nullOpsStar, manyShort, edgeWidths, nonSimpleLast);
		JavaCompactLayoutOptimizer.optimizeRuleFunction(optPf, sRf);
		assertFalse("non-simple last op must not set inlineBreak", nonSimpleLast.inlineBreak);
		assertFalse("omitBraces with locals must not set inlineBreak", edgeWidths.inlineBreak);
		assertTrue("8 short ops should compact into fewer InlineOpGroups", manyShort.ops.size() < 8);

		// 3. JavaOutputModelOptimizer.nextOpSetsStateImmediately with trailing null (L334-335, L339)
		Method nextOp = JavaOutputModelOptimizer.class.getDeclaredMethod("nextOpSetsStateImmediately", List.class, int.class);
		nextOp.setAccessible(true);
		assertFalse((Boolean) nextOp.invoke(null, Arrays.<SrcOp>asList(new CaptureNextToken(optPf, "x"), null), 0));
		assertTrue((Boolean) nextOp.invoke(null, Arrays.<SrcOp>asList(new CaptureNextToken(optPf, "x"), null, nullNameMt), 0));

		// 4. JavaPrecedenceSwitchOptimizer remaining guard branches (L170-174, L201-211)
		Grammar precG = buildGrammar("grammar PrecBr; e : e '+' e | A ; s : (A B)* ; altR : A A | B B ; A:'a'; B:'b';");
		CodeGenerator precGen = new CodeGenerator(precG);
		ParserFactory precPf = new ParserFactory(precGen);
		OutputModelController precCtrl = new OutputModelController(precPf);
		precPf.setController(precCtrl);
		LeftRecursiveRule precRule = (LeftRecursiveRule) precG.getRule("e");
		LeftRecursiveRuleFunction precRf = new LeftRecursiveRuleFunction(precPf, precRule);
		GrammarAST sStarAst = (GrammarAST) precG.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST realAltBlkAst = (GrammarAST) precG.getRule("altR").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		LL1Analyzer ll1 = new LL1Analyzer(precG.atn);

		// StarBlock with label != null (L171), preamble non-empty (L171), alts == null (L172)
		StarBlock sbLbl = new StarBlock(precPf, sStarAst, Collections.singletonList(new CodeBlockForAlt(precPf)));
		sbLbl.label = new TokenDecl(precPf, "lbl");
		checkPrecOptSkip(precPf, precRule, precRf, precG, precGen.getTarget(), ll1, sbLbl);

		StarBlock sbPre = new StarBlock(precPf, sStarAst, Collections.singletonList(new CodeBlockForAlt(precPf)));
		sbPre.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(precPf, "p"));
		checkPrecOptSkip(precPf, precRule, precRf, precG, precGen.getTarget(), ll1, sbPre);

		// Wrapper with locals/preamble/2 ops (L201-203) and inner AltBlock with preamble / < 2 alts (L208-211)
		CodeBlockForAlt wrapLoc = new CodeBlockForAlt(precPf);
		wrapLoc.addLocalDecl(new TokenDecl(precPf, "l"));
		checkPrecOptSkip(precPf, precRule, precRf, precG, precGen.getTarget(), ll1,
			new StarBlock(precPf, sStarAst, Collections.singletonList(wrapLoc)));

		CodeBlockForAlt wrapPre = new CodeBlockForAlt(precPf);
		wrapPre.addPreambleOp(new CaptureNextToken(precPf, "p"));
		checkPrecOptSkip(precPf, precRule, precRf, precG, precGen.getTarget(), ll1,
			new StarBlock(precPf, sStarAst, Collections.singletonList(wrapPre)));

		AltBlock innerPre = new AltBlock(precPf, realAltBlkAst,
			Collections.singletonList(new CodeBlockForAlt(precPf)));
		innerPre.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(precPf, "p"));
		CodeBlockForAlt wrapInner = new CodeBlockForAlt(precPf);
		wrapInner.addOp(innerPre);
		checkPrecOptSkip(precPf, precRule, precRf, precG, precGen.getTarget(), ll1,
			new StarBlock(precPf, sStarAst, Collections.singletonList(wrapInner)));

		// 5. JavaIdentifierScanner remaining 3 branches: block comment trailing backslash, quotes at end, truncated backslash-u at EOF
		assertFalse(JavaIdentifierScanner.containsIdentifier("/* trailing \\", "_prevctx"));
		assertFalse(JavaIdentifierScanner.containsIdentifier("\"\"a", "_prevctx"));
		assertTrue(JavaIdentifierScanner.containsIdentifier("\"\\u\"", "_prevctx"));

		// 6. PrecompiledSTGroup: writeGroup with null dictionaries & non-empty List default (throws IOException),
		//    empty UTF string (bytes.length == 0), and load(name) when !alreadyLoaded (L182)
		STGroupString emptyStrG = new STGroupString("e() ::= \"\"\n");
		emptyStrG.load();
		CompiledST emptySt = emptyStrG.rawGetTemplate("/e");
		emptySt.strings = new String[]{""};
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		PrecompiledSTGroup.writeGroup("eg", "eg.stg", '<', '>',
			Collections.singletonMap("/e", emptySt), null, new DataOutputStream(baos));
		PrecompiledSTGroup reloadedEmpty = PrecompiledSTGroup.readFromStream(new ByteArrayInputStream(baos.toByteArray()));
		assertEquals("eg", reloadedEmpty.getName());
		assertEquals("eg.stg", reloadedEmpty.getFileName());

		String javaBin = CodeGenerator.TEMPLATE_ROOT + "/Java/Java" + STGroup.GROUP_FILE_EXTENSION + ".bin";
		PrecompiledSTGroup reloadByLoad = PrecompiledSTGroup.loadResource(javaBin);
		reloadByLoad.unload();
		assertNotNull(reloadByLoad.getInstanceOf("ParserFile")); // hits protected load(String name) when !alreadyLoaded (L182)!

		// Non-empty List in dictionary -> hits L611 ((List<?>)v).isEmpty() false branch -> throws IOException
		Map<String, Object> nonEmptyListDict = Collections.<String, Object>singletonMap("k", Collections.singletonList("x"));
		try {
			PrecompiledSTGroup.writeGroup("g", "g.stg", '<', '>', Collections.<String, CompiledST>emptyMap(),
				Collections.singletonMap("d", nonEmptyListDict), new DataOutputStream(new ByteArrayOutputStream()));
			fail("Expected IOException for non-empty list in dictionary");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("Unsupported ST4 default/dictionary value type"));
		}

		// 7. SplitParserCodeGenSupport: isSplitParser with lexer grammar & controller.isSplitParserMode()
		Grammar lexG = buildGrammar("lexer grammar SpLex; A : 'a' ;");
		CodeGenerator lexGen = new CodeGenerator(lexG);
		ParserFactory lexPf = new ParserFactory(lexGen);
		assertFalse(SplitParserCodeGenSupport.isSplitParser(lexPf));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(lexGen.getTarget(), lexG));
		assertFalse(SplitParserCodeGenSupport.isSplitParser(new MinimalJavaNamedTarget(optGen), optG));
		assertEquals("", SplitParserCodeGenSupport.getRuleIndexPrefix(optPf));

		// 8. OutputModelWalker: walk with non-empty SourceType.templateSuffix (L125) and custom OutputModelObject without matching template
		OutputModelWalker splitWalker = new OutputModelWalker(optG.tool, optGen.getTarget().getSplitTemplates());
		ParserFile splitPf = (ParserFile) optCtrl.buildParserOutputModel(SourceType.SOURCE_DFA);
		assertNotNull(splitWalker.walk(splitPf, SourceType.SOURCE_DFA));

		// 9. JavaTarget: braced unicode overflow (hits L166/L177), hex digit a-f & A-F (L344)
		JavaTarget jt = (JavaTarget) optGen.getTarget();
		assertEquals("\"\\u00AB\"", jt.getTargetStringLiteralFromANTLRStringLiteral(optGen, "'\\u00aB'", true));
		assertEquals("\"\\\\u{123456789}\"", jt.getTargetStringLiteralFromANTLRStringLiteral(optGen, "'\\u{123456789}'", true));
	}

	private static void checkPrecOptSkip(ParserFactory pf, LeftRecursiveRule rule,
										 LeftRecursiveRuleFunction lrf, Grammar g,
										 Target target, LL1Analyzer ll1, StarBlock sb) {
		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(pf, rule.alt[1]);
		oa.addOp(sb);
		lrf.code = Collections.<SrcOp>singletonList(oa);
		lrf.directPrecSwitch = null;
		JavaPrecedenceSwitchOptimizer.optimize(lrf, g, target, ll1);
		assertNull(lrf.directPrecSwitch);
	}

	private static Grammar buildGrammar(String grammarText) throws Exception {
		Tool tool = new Tool();
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}

	public interface PubIface {
		String getIfaceProp();
	}

	interface PkgSubIface extends PubIface {
	}

	public static class PublicParent {
		public String getParentProp() { return "parent"; }
	}

	static class PkgOverridingSub extends PublicParent implements PkgSubIface {
		@Override public String getParentProp() { return "overridden-in-pkg"; }
		@Override public String getIfaceProp() { return "from-pub-iface"; }
	}

	public static class GenericHolder<T> {
		public T getCovariant() { return null; }
	}

	public static class StringHolder extends GenericHolder<String> {
		@Override public String getCovariant() { return "bridge-target"; }
	}

	static class PkgBridgeSub extends StringHolder {
		@Override public String getCovariant() { return "bridge-target"; }
	}

	public static class ShadowParent {
		public String shared = "p";
	}

	public static class ShadowChild extends ShadowParent {
		public String shared = "c";
	}

	public static final class DummyTargetProviderA implements TargetProvider {
		@Override public String getLanguage() { return "DummyLang"; }
		@Override public Target createTarget(CodeGenerator gen) { return new JavaTarget(gen); }
	}

	public static final class DummyTargetProviderB implements TargetProvider {
		@Override public String getLanguage() { return "DummyLang"; }
		@Override public Target createTarget(CodeGenerator gen) { return new JavaTarget(gen); }
	}

	private static final class MinimalJavaNamedTarget extends Target {
		private final STGroup customTemplates = new STGroupString(
			"LexerRuleContext() ::= \"RuleContext\"\n" +
			"RuleContextNameSuffix() ::= \"Context\"\n" +
			"ElementListName(elemName) ::= \"<elemName>\"\n");

		MinimalJavaNamedTarget(CodeGenerator gen) {
			super(gen, "Java");
		}

		@Override public STGroup getTemplates() { return customTemplates; }
		@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
		@Override public String encodeIntAsCharEscape(int v) { return String.valueOf((char) v); }
		@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator gen, String lit, boolean q) { return lit; }
		@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { UnicodeEscapes.appendJavaStyleEscapedCodePoint(cp, sb); }
	}
}
