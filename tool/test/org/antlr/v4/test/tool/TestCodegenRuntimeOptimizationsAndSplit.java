/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.*;
import org.antlr.v4.codegen.CodegenTestSupport.ConfigurableJavaTarget;
import org.antlr.v4.codegen.CodegenTestSupport.MinimalTarget;
import org.antlr.v4.codegen.CodegenTestSupport.TargetFlag;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.InputMismatchException;
import org.antlr.v4.runtime.tree.*;
import org.antlr.v4.tool.*;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.io.*;
import java.lang.reflect.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * End-to-end codegen optimization and {@code -split-parser} verification suite:
 * inherited {@code Parser} hooks, bit 63/64 {@code TestSetInline}, Tier 2a/2b
 * deferred contexts and {@code contextSuperClass}, 3-way {@code _consumeVerified}
 * and DGNF deferred-choice-sync parity, raw {@code _ctx} predicate guards,
 * target opt-outs, and full {@code -split-parser} compilation/execution/lazy-DFA
 * invariance.
 */
public class TestCodegenRuntimeOptimizationsAndSplit extends BaseTest {

	@Test
	public void testStarMatchSetSyncBit64AndTargetOptOuts() throws Exception {
		String grammar =
			"grammar T;\nr1 : .*? SEMI ; r2 : .* SEMI ; r3 : (~SEMI)*? SEMI ; r4 : (A | B)* A ; r5 : (x=A)* B ;\n" +
			"r6 : NL* A ; r7 : A* A ; r8 : (A | B) ; r9 : ~A ; r10 : (A | EOF) ;\n" +
			"A:'a'; B:'b'; SEMI:';'; NL:'\\n'; WS:[ \\t]+ -> skip;";
		String[][] runs = {
			{"r1", "a b ;"}, {"r2", "a b ;"}, {"r3", "a b ;"}, {"r4", "a b a"}, {"r5", "a a b"},
			{"r6", "\n\na"}, {"r7", "a a a"}, {"r8", "b"}, {"r9", "b"}, {"r10", ""}
		};
		for (String[] r : runs) {
			assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", r[0], r[1], false));
		}

		Grammar gNorm = new Grammar(grammar);
		gNorm.tool.process(gNorm, false);
		String normCode = new CodeGenerator(gNorm).generateParser().render();
		assertFalse(normCode.contains("private Token _match(")
			|| normCode.contains("private void _sync(")
			|| normCode.contains("private int _adaptivePredict("));
		assertTrue(normCode.contains("\t_matchStar(")
			&& normCode.contains("\t_matchStarPredict(")
			&& normCode.contains("_matchSet(")
			&& normCode.contains("_matchSetEOF(")
			&& normCode.contains("_recover(_localctx, re);")
			&& normCode.contains("_syncLa(")
			&& normCode.contains("_consumeVerified(")
			&& normCode.contains("_syncPredict("));

		Grammar gForce = new Grammar(grammar);
		gForce.tool.force_atn = true;
		gForce.tool.process(gForce, false);
		String forceCode = new CodeGenerator(gForce).generateParser().render();
		assertFalse(forceCode.contains("\t_matchStar(") || forceCode.contains("\t_matchStarPredict("));

		// Token named "Token" + TestSetInline bit 63/64 + verified LL1 / high bitmask execution
		assertEquals("OK\n", execParser("T.g4",
			"grammar T; root : Token EOF {System.out.println(\"OK\");} ; Token : 't1' ;",
			"TParser", "TLexer", "root", "t1", false));

		StringBuilder hi = new StringBuilder(
			"grammar VerLL1;\n" +
			"s : optMulti starMulti altSet twoAlt emptyRule hiMask (T62|T63|T64|T65)+ EOF {System.out.println(\"MATCHED\");} ;\n");
		hi.append("optMulti : (T1 T2)? ; starMulti : (T3 T4)* ; altSet : (T1 | T2) T3 | T4 T5 ; twoAlt : T1 T2 T3 | T1 T2 T4 ;\n");
		hi.append("emptyRule : ; hiMask : ((T65 | T66 | T67 | T68 | T69) T1)? ;\n");
		for (int i = 1; i <= 70; i++) hi.append('T').append(i).append(" : 'k").append(i).append("x' ;\n");
		hi.append("WS : [ \\t]+ -> skip ;\n");
		assertEquals("MATCHED\n", execParser("VerLL1.g4", hi.toString(), "VerLL1Parser", "VerLL1Lexer", "s",
			"k1x k2x k3x k4x k3x k4x k2x k3x k1x k2x k4x k66x k1x k62x k63x k64x k65x", false));

		// Base Target defaults are strictly false; JavaTarget enables opt-in flags; non-Java target disables flat sempreds & compact flags
		StringBuilder hiToks = new StringBuilder(
			"grammar HI;\ns : A* (T1|T2|T3|T4|T5|T6|T7|T8|T9|T10|T65|T66) ;\n" +
			"s2 : (T1|T2|T3|T4|T5) | T6 ;\ns3 : T1* {true}? T2 {System.out.println();} ;\nA:'a';\n");
		for (int i = 1; i <= 66; i++) hiToks.append('T').append(i).append(" : 't").append(i).append("' ;\n");
		Grammar ghi = new Grammar(hiToks.toString());
		ghi.tool.process(ghi, false);
		CodeGenerator javaGen = new CodeGenerator(ghi);
		Target base = new MinimalTarget(javaGen, "Custom");
		assertFalse(base.supportsCompactSingleTokenStarLoop()
			|| base.supportsCompactLL1AltTests()
			|| base.supportsFlatActionAndSempredDispatch()
			|| base.supportsCompactSyncLa()
			|| base.supportsVerifiedLL1Consume()
			|| base.supportsCompactBitmaskTests()
			|| base.supportsCompactTwoAltSwitch()
			|| base.supportsFusedDeferredAltEntry()
			|| base.supportsDeferredChoiceSync());
		assertTrue(javaGen.getTarget().supportsCompactSingleTokenStarLoop()
			&& javaGen.getTarget().supportsCompactLL1AltTests()
			&& javaGen.getTarget().supportsFlatActionAndSempredDispatch());

		ParserFile jPf = (ParserFile) createController(javaGen, false).buildParserOutputModel(false);
		boolean checkedStar = false;
		for (SrcOp outer : jPf.parser.funcs.get(0).code) {
			for (SrcOp op : outer instanceof CodeBlock ? ((CodeBlock) outer).ops : Collections.singletonList(outer)) {
				if (op instanceof LL1StarBlockSingleAlt) {
					LL1StarBlockSingleAlt star = (LL1StarBlockSingleAlt) op;
					assertNotNull(star.getSingleTokenMatch());
					star.preamble = Collections.<SrcOp>singletonList(star);
					assertNull(star.getSingleTokenMatch());
					checkedStar = true;
				}
			}
		}
		assertTrue(checkedStar);

		CodeGenerator nonJavaGen = new CodeGenerator(ghi) {
			@Override
			public Target getTarget() { return new MinimalTarget(this, "Java"); }
		};
		assertNull(((ParserFile) createController(nonJavaGen, false).buildParserOutputModel(false)).parser.flatSempreds);

		Grammar optOutG = new Grammar(
			"grammar OptOut;\ns : (A B)? (C D)* (A | B) twoAlt defLl1 defRec EOF ;\ntwoAlt : A B C | A B D ;\n" +
			"defLl1 : A # DefA | B # DefB ;\ndefRec : A # RecA | B # RecB | defRec C defRec # RecOp ;\n" +
			"A:'a' {int x=1;}; B:'b'; C:'c'; D:'d';");
		optOutG.tool.process(optOutG, false);
		String optedOut = new CodeGenerator(optOutG) {
			@Override
			public Target getTarget() {
				return new ConfigurableJavaTarget(this)
					.set(TargetFlag.COMPACT_SYNC_LA, false)
					.set(TargetFlag.VERIFIED_LL1_CONSUME, false)
					.set(TargetFlag.COMPACT_BITMASK_TESTS, false)
					.set(TargetFlag.COMPACT_TWO_ALT_SWITCH, false)
					.set(TargetFlag.FUSED_DEFERRED_ALT_ENTRY, false)
					.set(TargetFlag.DEFERRED_CHOICE_SYNC, false)
					.set(TargetFlag.COMPACT_RULE_ENTRY, false)
					.set(TargetFlag.COMPACT_ALT_BLOCKS, false);
			}
		}.generateParser().render();
		assertTrue(optedOut.contains("switch ("));
		assertFalse(new CodeGenerator(optOutG) {
			@Override
			public Target getTarget() {
				return new ConfigurableJavaTarget(this).set(TargetFlag.DEFERRED_ALT_BLOCK_CONTEXT, false);
			}
		}.generateParser().render().contains("_syncPredictDeferred("));
		assertTrue(new CodeGenerator(optOutG.getImplicitLexer()) {
			@Override
			public Target getTarget() {
				return new ConfigurableJavaTarget(this).set(TargetFlag.FLAT_ACTION_AND_SEMPRED_DISPATCH, false);
			}
		}.generateLexer().render().contains("switch (ruleIndex)"));
	}

	@Test
	public void testTier2DeferredContextsContextSuperClassSyncThrowRawCtxAndVariants() throws Exception {
		// 1. Tier 2a/2b + extraneous recovery + scoped args/locals + listener clearing + baseContext
		String g1 =
			"grammar T;\ns : single choice withFinally scoped[10] ;\n" +
			"single : x=A {System.out.println(\"S:\" + $x.text);} # SingleAlt ;\n" +
			"choice : x=A {System.out.println(\"CA:\" + $x.text);} # AltA | y=B {System.out.println(\"CB:\" + $y.text);} # AltB ;\n" +
			"withFinally : A {System.out.println(\"FA\");} # FinA | B {System.out.println(\"FB\");} # FinB ;\n" +
			"  finally { System.out.println(\"FIN:\" + (_localctx != null)); }\n" +
			"scoped[int k] locals [int n = 0] : A (A {$n = $k + 1;})? {System.out.println(\"SC:\" + $n);} # ScopedA\n" +
			"  | B {System.out.println(\"SB:\" + $k);} # ScopedB ;\n" +
			"A:'a'; B:'b'; C:'c'; WS:[ \\t]+ -> skip;";
		assertEquals("S:a\nCB:b\nFA\nFIN:true\nSC:11\n",
			execParser("T.g4", g1, "TParser", "TLexer", "s", "a c b a a a", false));
		Grammar gm1 = new Grammar(g1);
		gm1.tool.process(gm1, false);
		assertTrue(new CodeGenerator(gm1).generateParser().render().contains("_enterDeferred("));

		String g2 =
			"grammar T;\ns : { addParseListener(new TBaseListener() {\n" +
			"  @Override public void enterEveryRule(ParserRuleContext ctx) {\n" +
			"    System.out.println(\"ENTER_EVERY:\" + ctx.getClass().getSimpleName()); removeParseListeners();\n" +
			"  }\n" +
			"  @Override public void enterSingleAlt(SingleAltContext ctx) { System.out.println(\"PREMATURE\"); }\n" +
			"}); } single single ;\n" +
			"single : x=A {System.out.println(\"BODY:\" + $x.text);} # SingleAlt ; A:'a'; WS:[ \\t]+ -> skip;";
		assertEquals("ENTER_EVERY:SingleContext\nBODY:a\nBODY:a\n",
			execParser("T.g4", g2, "TParser", "TLexer", "s", "a a", false));

		String g3 =
			"grammar T;\ns : (A B | A C) derivedLocal derivedClean EOF ;\n" +
			"baseLocal locals [int flag = 0] : A # DerA | B # DerB ;\n" +
			"derivedLocal options { baseContext = baseLocal; } : A # DerA | B # DerB ;\n" +
			"baseClean : A # CleanA | B # CleanB ;\n" +
			"derivedClean options { baseContext = baseClean; } : A # CleanA | B # CleanB ;\n" +
			"A:'a'; B:'b'; C:'c';";
		assertEquals("", execParser("T.g4", g3, "TParser", "TLexer", "s", "abaa", false));
		Grammar gm3 = new Grammar(g3);
		gm3.tool.process(gm3, false);
		assertTrue(new CodeGenerator(gm3).generateParser().render().contains("_enterDeferred("));

		// 2. contextSuperClass preserves CustomBaseCtx.copyFrom on listener swap across LL1, LL*, and left-rec
		String ctxSuper =
			"grammar CtxSuper; options { contextSuperClass = CustomBaseCtx; }\n" +
			"@parser::members {\n  public static class CustomBaseCtx extends ParserRuleContext {\n" +
			"    public int tag = 0; public CustomBaseCtx() { super(); }\n" +
			"    public CustomBaseCtx(ParserRuleContext p, int s) {\n" +
			"      super(p, s);\n" +
			"      if (p instanceof CustomBaseCtx && p.getRuleIndex() == getRuleIndex() && getRuleIndex() >= 0)\n" +
			"        throw new IllegalStateException();\n" +
			"    }\n" +
			"    public void copyFrom(CustomBaseCtx ctx) { super.copyFrom(ctx); this.tag = ctx.tag + 100; }\n  }\n}\n" +
			"s : { addParseListener(new CtxSuperBaseListener() {\n" +
			"    @Override public void enterEveryRule(ParserRuleContext c) { if (c instanceof CustomBaseCtx) ((CustomBaseCtx)c).tag = 7; }\n" +
			"  }); } ll1Alt llAlt recAlt EOF ;\n" +
			"ll1Alt : A { System.out.println(\"L1:\" + _localctx.tag); } # L1A | B { System.out.println(\"L1:\" + _localctx.tag); } # L1B ;\n" +
			"llAlt : A B { System.out.println(\"LL:\" + _localctx.tag); } # LLA | A C { System.out.println(\"LL:\" + _localctx.tag); } # LLB ;\n" +
			"recAlt : A { System.out.println(\"REC:\" + _localctx.tag); } # RecA | B { System.out.println(\"REC:\" + _localctx.tag); } # RecB\n" +
			"  | recAlt C recAlt # RecOp ;\n" +
			"A:'a'; B:'b'; C:'c'; WS:[ \\t]+ -> skip;";
		assertEquals("L1:107\nLL:107\nREC:107\n",
			execParser("CtxSuper.g4", ctxSuper, "CtxSuperParser", "CtxSuperLexer", "s", "a a b a", false));

		// 3. Deferred LL1 sync throw preserves context stack (normal & contextSuperClass)
		for (boolean useSuper : new boolean[]{false, true}) {
			String name = useSuper ? "SyncThrowSuper" : "SyncThrowNorm";
			String customCtxDecl = useSuper
				? "  public static class CustomCtx extends ParserRuleContext {\n" +
				  "    public CustomCtx() { super(); } public CustomCtx(ParserRuleContext p, int s) { super(p, s); }\n" +
				  "    public void copyFrom(CustomCtx c) { super.copyFrom(c); }\n  }\n"
				: "";
			String grammar =
				"grammar " + name + ";\n" +
				(useSuper ? "options { contextSuperClass = CustomCtx; }\n" : "") +
				"@parser::members {\n" + customCtxDecl +
				"  int syncHits = 0; boolean throwCancel = false;\n}\n" +
				"s : { setErrorHandler(new DefaultErrorStrategy() {\n" +
				"  @Override public void sync(Parser r) throws RecognitionException {\n" +
				"    if (r.getContext() != null && r.getContext().getRuleIndex() == RULE_ll1 && ++syncHits == 1) {\n" +
				"      if (throwCancel) throw new org.antlr.v4.runtime.misc.ParseCancellationException(\"boom\");\n" +
				"      throw new InputMismatchException(r);\n" +
				"    }\n" +
				"    super.sync(r);\n" +
				"  } }); }\n" +
				"  ll1 B { System.out.println(\"RECOG_OK:\" + (_ctx instanceof SContext) + \":\" + _ctx.getChildCount());\n" +
				"    syncHits = 0; throwCancel = true;\n" +
				"    try { ll1(); System.out.println(\"UNEXPECTED\"); }\n" +
				"    catch (org.antlr.v4.runtime.misc.ParseCancellationException ex) {\n" +
				"      System.out.println(\"CANCEL_OK:\" + (_ctx instanceof SContext) + \":\" + _ctx.getChildCount());\n" +
				"    } } A EOF ;\n" +
				"ll1 : A # AltA | B # AltB ; A:'a'; B:'b'; WS:[ \\t]+ -> skip;";
			assertEquals("RECOG_OK:true:2\nCANCEL_OK:true:2\n",
				execParser(name + ".g4", grammar, name + "Parser", name + "Lexer", "s", "a b a", false));
		}

		// 4. DGNF deferred choice sync + raw _ctx predicate guard + OptVars bailout matrix + custom recRuleDeferredAltInit templates
		String dgnf =
			"grammar DgnfSync;\ns : (A {System.out.println(\"A\");} | B {System.out.println(\"B\");}) (C | D | E | F) EOF ;\n" +
			"withAction returns [int v] : A { if (true) { $v = 1; return _localctx; } } | B { $v = 2; } ;\n" +
			"A:'a'; B:'b'; C:'c'; D:'d'; E:'e'; F:'f'; X:'x'; WS:[ \\t]+ -> skip;";
		Grammar dg = new Grammar(dgnf);
		dg.tool.process(dg, false);
		String dCode = new CodeGenerator(dg).generateParser().render();
		assertTrue(dCode.contains("_laAt(") && dCode.contains("_syncChoiceMiss()"));
		assertEquals("A\n", execParser("DgnfSync.g4", dgnf, "DgnfSyncParser", "DgnfSyncLexer", "s", "a c", false));
		assertEquals("B\n", execParser("DgnfSync.g4", dgnf, "DgnfSyncParser", "DgnfSyncLexer", "s", "x b d", false));
		assertEquals("", execParser("DgnfSync.g4", dgnf, "DgnfSyncParser", "DgnfSyncLexer", "withAction", "a", false));

		String rawCtx =
			"grammar RawCtxObs;\n" +
			"s : {_ctx != null && _ctx.getRuleIndex() == RULE_s}? A B {System.out.println(\"OBS_ALT1\");} # Alt1\n" +
			"  | A C {System.out.println(\"OBS_ALT2\");} # Alt2 ;\n" +
			"A:'a'; B:'b'; C:'c'; WS:[ \\t]+ -> skip;";
		assertEquals("OBS_ALT1\n",
			execParser("RawCtxObs.g4", rawCtx, "RawCtxObsParser", "RawCtxObsLexer", "s", "a b", false));

		String optVars =
			"grammar OptVars;\neLoc locals [int y = 0] : A # LA | B # LB | eLoc C eLoc # LC ;\n" +
			"eRet returns [int v] : A # RA | B # RB | eRet C eRet # RC ;\neDef : A # DA | B # DB | eDef C eDef # DC ;\n" +
			"singleLoc locals [int q = 0] : A # SL ;\nretLbl returns [int v] : A # RLA | B # RLB ;\n" +
			"initLbl @init { int q = 0; } : A # ILA | B # ILB ; initPlain @init { int q = 0; } : A ; afterPlain @after { int q = 0; } : A ;\n" +
			"catchLl1 : A # C1A | B # C1B ; catch [RecognitionException re] { }\n" +
			"catchLlStar : A B # C2A | A C # C2B ; catch [RecognitionException re] { }\n" +
			"finLlStar : A B # F2A | A C # F2B ; finally { }\nbaseArgs[int k] : A # BaA | B # BaB ;\n" +
			"derArgs options { baseContext = baseArgs; } : A # BaA | B # BaB ;\n" +
			"baseRet returns [int v] : A # BrA | B # BrB ;\nderRet options { baseContext = baseRet; } : A # BrA | B # BrB ;\n" +
			"baseClean : A # BcA | B # BcB ;\nderClean options { baseContext = baseClean; } : A # BcA | B # BcB ;\n" +
			"cfThrow : (A { if (true) throw new RuntimeException(); } | B) ; cfBreak : (A { for (int i=0;i<1;i++) break; } | B) ;\n" +
			"cfCont : (A { for (int i=0;i<1;i++) continue; } | B) ; cfNested : (A (C { if (true) return _localctx; } | D) | B) ;\n" +
			"eofAlt : EOF | A ; innerEofSet : ((A | EOF) B)? C ;\n" +
			"unbracedOps : (A { int localX = 1; } | B x+=C | D . | E | F (G B | G C)? | H (G B | G C)+) ;\n" +
			"unbracedEmpty : (A | B | C | D | ) E ; unbracedPred : ({true}? A | B | C | D) ;\n" +
			"ll1BitmaskPreamble : (A | B | C | D | E) F | G ; optMultiAlt : (A C | B D)? E ; threeAlt : A B | A C | A D ;\n" +
			"singleOptLlStar : (A B)? A B ; plusLlStar : (A B)+ A C ;\nA:'a';B:'b';C:'c';D:'d';E:'e';F:'f';G:'g';H:'h';";
		Grammar gv = new Grammar(optVars);
		gv.tool.process(gv, false);
		assertEquals(0, gv.tool.getNumErrors());
		assertTrue(new CodeGenerator(gv).generateParser().render().contains("_enterDeferred("));
		Rule eDefRule = gv.getRule("eDef");
		eDefRule.args = gv.getRule("baseArgs").args;
		assertNotNull(new CodeGenerator(gv).generateParser().render());
		eDefRule.args = null;

		Grammar gRawRec = new Grammar(
			"grammar RawCtxRec; e : {_ctx != null}? A # EA | B # EB | e C e # EC ; A:'a'; B:'b'; C:'c';");
		gRawRec.tool.process(gRawRec, false);
		assertFalse(new CodeGenerator(gRawRec).generateParser().render().contains("_syncPredictDeferred("));

		for (final boolean nullArgs : new boolean[]{false, true}) {
			Grammar gr = new Grammar("grammar SimpleRec; e : A # EA | B # EB | e C e # EC ; A:'a'; B:'b'; C:'c';");
			gr.tool.process(gr, false);
			assertNotNull(new CodeGenerator(gr) {
				@Override
				public Target getTarget() {
					return new JavaTarget(this) {
						private STGroup p;
						@Override
						public STGroup getTemplates() {
							if (p == null) {
								if (nullArgs) {
									p = new STGroup('<', '>');
									p.defineTemplate("recRuleDeferredAltInit", "<ctxName>");
								}
								else {
									p = new STGroupString(
										"delimiters \"<\", \">\"\nrecRuleDeferredAltInit(ctxName, decState, hasLabel) ::= \"<ctxName>\"\n");
								}
								p.importTemplates(super.getTemplates());
							}
							return p;
						}
					};
				}
			}.generateParser().render());
		}
	}

	@Test
	public void testConsumeVerifiedAndDeferredChoiceSyncThreeWayParity() throws Exception {
		String tokBody = "s : A {} | B {} ; A:'a'; B:'b'; WS:[ \\t]+ -> skip;\n";
		String setBody = "s : (A | B) C | D ; innerSet : (A | B)* C ; A:'a'; B:'b'; C:'c'; D:'d'; WS:[ \\t]+ -> skip;\n";
		String enterOv =
			"@parser::members {\n" +
			"  @Override public void enterOuterAlt(ParserRuleContext l, int a) { super.enterOuterAlt(l, a); if (a == 1) consume(); }\n}\n";

		String verOn = compileCustomParser("VerOn", "grammar VerOn;\n" + enterOv + tokBody, false, true, true);
		compileCustomParser("VerForce", "grammar VerForce;\n" + enterOv + tokBody, true, true, true);
		String verOff = compileCustomParser("VerOff", "grammar VerOff;\n" + enterOv + tokBody, false, false, true);
		assertTrue(verOn.contains("_consumeVerified(") && !verOn.contains("_consume(")
			&& !verOff.contains("_consumeVerified(") && !verOff.contains("_consume("));
		for (String in : new String[]{"a b", "a a", "a", "b"}) {
			ParseOutcome on = runCompiledRule("VerOn", "s", in, null);
			on.assertMatches("VerOn vs Force " + in, runCompiledRule("VerForce", "s", in, null));
			on.assertMatches("VerOn vs Off " + in, runCompiledRule("VerOff", "s", in, null));
			assertEquals(("a b".equals(in) || "a".equals(in)) ? 1 : 0, on.errorCount);
		}

		String setOn = compileCustomParser("SetOn", "grammar SetOn;\n" + enterOv + setBody, false, true, true);
		compileCustomParser("SetForce", "grammar SetForce;\n" + enterOv + setBody, true, true, true);
		compileCustomParser("SetOff", "grammar SetOff;\n" + enterOv + setBody, false, false, true);
		int innerIdx = setOn.indexOf("InnerSetContext innerSet()");
		String sCode = setOn.substring(setOn.indexOf("SContext s()"), innerIdx);
		String inCode = setOn.substring(innerIdx);
		assertTrue(!sCode.contains("_consume(") && sCode.contains("_matchSet2(")
			&& sCode.contains("_consumeVerified(") && inCode.contains("_consume("));
		for (String in : new String[]{"a d c", "a b c", "d"}) {
			ParseOutcome on = runCompiledRule("SetOn", "s", in, null);
			on.assertMatches("SetOn vs Force " + in, runCompiledRule("SetForce", "s", in, null));
			on.assertMatches("SetOn vs Off " + in, runCompiledRule("SetOff", "s", in, null));
			assertEquals("a d c".equals(in) ? 1 : 0, on.errorCount);
		}

		// Diverging stream oracle: unoverridden enterOuterAlt executes unchecked _consume; no-op override routes through _match
		compileCustomParser("PlainVer", "grammar PlainVer;\n" + tokBody, false, true, true);
		compileCustomParser("NoopOvVer", "grammar NoopOvVer;\n" +
			"@parser::members { @Override public void enterOuterAlt(ParserRuleContext l, int a) { super.enterOuterAlt(l, a); } }\n" + tokBody,
			false, true, true);
		for (boolean ov : new boolean[]{false, true}) {
			String nm = ov ? "NoopOvVer" : "PlainVer";
			Lexer lx = loadLexerClassFromTempDir(nm + "Lexer").getConstructor(CharStream.class).newInstance(CharStreams.fromString("a"));
			CommonTokenStream diverging = new CommonTokenStream(lx) {
				private boolean consumed;
				@Override public int LA(int i) { return (!consumed && i == 1) ? 1 : Token.EOF; }
				@Override public Token LT(int k) {
					CommonToken t = (!consumed && k == 1) ? new CommonToken(2, "b") : new CommonToken(Token.EOF, "<EOF>");
					t.setTokenIndex(!consumed && k == 1 ? 0 : 1);
					return t;
				}
				@Override public void consume() { consumed = true; }
			};
			Class<? extends Parser> pc = loadParserClassFromTempDir(nm + "Parser");
			Parser p = pc.getConstructor(TokenStream.class).newInstance(diverging);
			p.removeErrorListeners();
			pc.getMethod("s").invoke(p);
			assertEquals(ov ? 1 : 0, p.getNumberOfSyntaxErrors());
		}

		// Deferred choice sync negative lock + 3-way parity
		String lockCode = compileCustomParser("LockOut",
			"grammar LockOut; star : A* EOF ; plus : A+ EOF ; opt : (A|B)? X EOF ; nul : (A|) X EOF ; A:'a'; B:'b'; X:'x';",
			false, true, true);
		assertFalse(lockCode.contains("_laAt(") || lockCode.contains("_syncChoiceMiss("));

		String pBody =
			"s : (A {} | B {}) (C {} | D {} | E {} | F {}) EOF ; opt : G? (A {} | B {}) EOF ;\n" +
			"A:'a';B:'b';C:'c';D:'d';E:'e';F:'f';G:'g';X:'x'; WS:[ \\t]+ -> skip;";
		String onCode = compileCustomParser("DefSyncOn", "grammar DefSyncOn;\n" + pBody, false, true, true);
		String offCode = compileCustomParser("DefSyncOff", "grammar DefSyncOff;\n" + pBody, false, true, false);
		assertTrue(onCode.contains("_laAt(") && onCode.contains("_syncChoiceMiss()") && onCode.contains("switch (_laAt(")
			&& !offCode.contains("_laAt(") && !offCode.contains("_syncChoiceMiss()"));

		String ime = InputMismatchException.class.getName();
		String[][] syncCases = {
			{"s", "a c", "0", ""}, {"s", "x b d", "1", "null"}, {"s", "x x d", "1", ime},
			{"s", "a x x", "1", ime}, {"opt", "x x", "1", ime}
		};
		for (String[] tc : syncCases) {
			final int[] hits = new int[1];
			DefaultErrorStrategy sub = new DefaultErrorStrategy() {
				@Override
				public void sync(Parser r) throws RecognitionException {
					hits[0]++;
					super.sync(r);
				}
			};
			ParseOutcome onEx = runCompiledRule("DefSyncOn", tc[0], tc[1], null);
			ParseOutcome onSub = runCompiledRule("DefSyncOn", tc[0], tc[1], sub);
			ParseOutcome offEx = runCompiledRule("DefSyncOff", tc[0], tc[1], null);
			onEx.assertMatches("exact", offEx);
			onSub.assertMatches("sub", offEx);
			assertEquals(Integer.parseInt(tc[2]), onEx.errorCount);
			assertTrue(hits[0] > 0);
			if (!tc[3].isEmpty()) assertEquals(tc[3], onEx.exceptionClasses.get(0));
		}
	}

	@Test
	public void testSplitParserMonolithicInvarianceFeatureMatrixOptionsAndLazyDfa() throws Exception {
		// 1. Monolithic invariance: split templates remain unloaded
		Field splitF = JavaTarget.class.getDeclaredField("targetSplitTemplates");
		splitF.setAccessible(true);
		((ThreadLocal<?>) splitF.get(null)).remove();
		ErrorQueue monoEq = antlr("Mono.g4",
			"grammar Mono; s : expr EOF ; expr : expr '*' expr #Mul | expr '+' expr #Add | INT #Int ;\n" +
			"INT:[0-9]+; WS:[ \\t\\r\\n]+ -> skip;", false, "-visitor");
		assertTrue(monoEq.errors.isEmpty() && ((ThreadLocal<?>) splitF.get(null)).get() == null);
		File dir = new File(tmpdir);
		assertFalse(new File(dir, "MonoParserContexts.java").exists() || new File(dir, "MonoParserDFA.java").exists());
		String monoSrc = readUtf8(new File(dir, "MonoParser.java"));
		assertTrue(!monoSrc.contains("MonoParserContexts")
			&& !monoSrc.contains("MonoParserDFA")
			&& monoSrc.contains("public static final String _serializedATN"));

		// 2. Full feature-matrix parity (monolithic vs split) with strict -Werror compilation
		String richG =
			"grammar Rich;\n@parser::members { public boolean allowGuard = true; }\n" +
			"prog returns [int total] locals [int count = 0] : (s+=stmt)+ EOF { $total = $count; } ;\n" +
			"stmt : ID '=' e=expr ';' { $prog::count += $e.val; } #Assign\n" +
			"     | 'guard' id=ID { allowGuard && $id.text.equals(\"ok\") }? ';' { $prog::count += 100; } #Guarded\n" +
			"     | 'calc' v=calc[10] ';' { $prog::count += $v.val; } #CalcStmt | ';' #Empty ;\n" +
			"calc[int base] returns [int val] : n=INT { $val = $base + Integer.parseInt($n.text); } ;\n" +
			"expr returns [int val] : l=expr '*' r=expr { $val = $l.val * $r.val; } #Mul\n" +
			"     | l=expr '+' r=expr { $val = $l.val + $r.val; } #Add\n" +
			"     | '(' e=expr ')' { $val = $e.val; } #Paren | n=INT { $val = Integer.parseInt($n.text); } #Int ;\n" +
			"ID:[a-zA-Z_][a-zA-Z0-9_]*; INT:[0-9]+; WS:[ \\t\\r\\n]+ -> skip;";
		File monoD = new File(tmpdir, "mono");
		File splitD = new File(tmpdir, "split");
		assertTrue(monoD.mkdirs() && splitD.mkdirs());
		writeFile(monoD.getAbsolutePath(), "Rich.g4", richG);
		writeFile(splitD.getAbsolutePath(), "Rich.g4", richG);
		ErrorQueue meq = runSplitTool(monoD, "Rich.g4", "-visitor", "-listener");
		ErrorQueue seq = runSplitTool(splitD, "Rich.g4", "-visitor", "-listener", "-split-parser");
		assertEquals(meq.warnings.size(), seq.warnings.size());
		for (ANTLRMessage w : seq.warnings) assertFalse(w.getErrorType() == ErrorType.STRING_TEMPLATE_WARNING);

		compileStrictFiles(monoD, "RichLexer.java", "RichParser.java",
			"RichListener.java", "RichBaseListener.java", "RichVisitor.java", "RichBaseVisitor.java");
		compileStrictFiles(splitD, "RichLexer.java", "RichParser.java", "RichParserContexts.java", "RichParserDFA.java",
			"RichListener.java", "RichBaseListener.java", "RichVisitor.java", "RichBaseVisitor.java");
		assertTrue(readUtf8(new File(splitD, "RichListener.java")).contains("RichParserContexts.ProgContext")
			&& readUtf8(new File(splitD, "RichListener.java")).contains("{@link RichParser}")
			&& readUtf8(new File(splitD, "RichVisitor.java")).contains("RichParserContexts.AddContext"));

		String input = "x = (2 + 3) * 4; guard ok; calc 5; ;";
		String[] mr = runRichParser(monoD, input);
		String[] sr = runRichParser(splitD, input);
		assertEquals("135", sr[1]);
		for (int i = 0; i < 4; i++) assertEquals("Rich parity #" + i, mr[i], sr[i]);

		// 3. Options matrix: contextSuperClass, accessLevel=package, baseContext
		File pkgDir = new File(tmpdir, "demo");
		assertTrue(pkgDir.mkdirs());
		writeFile(pkgDir.getAbsolutePath(), "CustomRuleCtx.java",
			"package demo;\nimport org.antlr.v4.runtime.ParserRuleContext;\n" +
			"public class CustomRuleCtx extends ParserRuleContext {\n" +
			"  public CustomRuleCtx() { super(); }\n" +
			"  public CustomRuleCtx(ParserRuleContext p, int s) { super(p, s); }\n}\n");
		writeFile(tmpdir, "Opts.g4",
			"grammar Opts; options { contextSuperClass = CustomRuleCtx; accessLevel = package; }\n" +
			"entry : (a | b) EOF ; a : 'a' ID ; b options { baseContext = a; } : 'b' ID ; ID:[a-z]+; WS:[ \\t\\r\\n]+ -> skip;");
		runSplitTool(pkgDir, new File(tmpdir, "Opts.g4").getAbsolutePath(),
			"-package", "demo", "-visitor", "-listener", "-split-parser");
		assertTrue(readUtf8(new File(pkgDir, "OptsParser.java")).contains("\nclass OptsParser extends Parser")
			&& readUtf8(new File(pkgDir, "OptsParserContexts.java")).contains("\nfinal class OptsParserContexts")
			&& readUtf8(new File(pkgDir, "OptsParserDFA.java")).contains("\nfinal class OptsParserDFA"));
		compileStrictFiles(new File(tmpdir), "demo/CustomRuleCtx.java", "demo/OptsLexer.java", "demo/OptsParser.java",
			"demo/OptsParserContexts.java", "demo/OptsParserDFA.java",
			"demo/OptsListener.java", "demo/OptsBaseListener.java", "demo/OptsVisitor.java", "demo/OptsBaseVisitor.java");
		try (URLClassLoader cl = new URLClassLoader(new URL[]{new File(tmpdir).toURI().toURL()}, getClass().getClassLoader())) {
			Constructor<?> lc = cl.loadClass("demo.OptsLexer").getDeclaredConstructor(CharStream.class);
			lc.setAccessible(true);
			Constructor<?> pc = cl.loadClass("demo.OptsParser").getDeclaredConstructor(TokenStream.class);
			pc.setAccessible(true);
			Parser p = (Parser) pc.newInstance(new CommonTokenStream((Lexer) lc.newInstance(CharStreams.fromString("b hello"))));
			Method em = p.getClass().getMethod("entry");
			em.setAccessible(true);
			ParseTree tree = (ParseTree) em.invoke(p);
			assertTrue(cl.loadClass("demo.CustomRuleCtx").isInstance(tree));
			assertEquals("demo.OptsParserContexts$AContext", tree.getChild(0).getClass().getName());
			assertEquals("(entry (a b hello) <EOF>)", tree.toStringTree(p));
		}

		// 4. Force-ATN + deferred choices, zero <clinit> + lazy *DFA loading, -depend, @header package, standalone SourceType
		String deferG =
			"grammar Defer;\nstart : decl+ EOF ;\n" +
			"decl : ID ID ';' #TwoId | ID INT ';' #IdInt | '(' expr ')' ';' #Group ;\n" +
			"expr : expr '+' expr #Plus | expr '-' expr #Minus | INT #Num | ID #Var ;\n" +
			"ID:[a-z]+; INT:[0-9]+; WS:[ \\t\\r\\n]+ -> skip;";
		File d1 = new File(tmpdir, "defer");
		File d2 = new File(tmpdir, "force");
		assertTrue(d1.mkdirs() && d2.mkdirs());
		writeFile(d1.getAbsolutePath(), "Defer.g4", deferG);
		writeFile(d2.getAbsolutePath(), "Defer.g4", deferG);
		runSplitTool(d1, "Defer.g4", "-split-parser", "-visitor");
		runSplitTool(d2, "Defer.g4", "-split-parser", "-Xforce-atn", "-visitor");
		String[] dFiles = {
			"DeferLexer.java", "DeferParser.java", "DeferParserContexts.java", "DeferParserDFA.java",
			"DeferListener.java", "DeferBaseListener.java", "DeferVisitor.java", "DeferBaseVisitor.java"
		};
		compileStrictFiles(d1, dFiles);
		compileStrictFiles(d2, dFiles);
		assertEquals(
			parseTreeWith(d1, "Defer", "start", "a b; x 42; (1 + y - 3);"),
			parseTreeWith(d2, "Defer", "start", "a b; x 42; (1 + y - 3);"));

		File lazyDir = new File(tmpdir, "lazy");
		assertTrue(lazyDir.mkdirs());
		writeFile(lazyDir.getAbsolutePath(), "Lazy.g4",
			"grammar Lazy; s : item+ EOF ; item : ID #IdItem | INT #IntItem ; ID:[a-z]+; INT:[0-9]+; WS:[ \\t\\r\\n]+ -> skip;");
		runSplitTool(lazyDir, "Lazy.g4", "-split-parser", "-visitor");
		String leanSrc = readUtf8(new File(lazyDir, "LazyParser.java"));
		assertTrue(!leanSrc.contains("_serializedATN")
			&& !leanSrc.contains("public static final ATN _ATN")
			&& leanSrc.contains("LazyParserDFA.getSerializedATN()"));
		compileStrictFiles(lazyDir, "LazyLexer.java", "LazyParser.java", "LazyParserContexts.java", "LazyParserDFA.java",
			"LazyListener.java", "LazyBaseListener.java", "LazyVisitor.java", "LazyBaseVisitor.java");
		int ctxCount = 0;
		for (File cf : lazyDir.listFiles()) {
			if (cf.getName().startsWith("LazyParserContexts") && cf.getName().endsWith(".class")) {
				assertFalse(classHasClinit(cf));
				ctxCount++;
			}
		}
		assertTrue(ctxCount >= 4);
		final Set<String> loaded = new HashSet<String>();
		try (URLClassLoader cl = new URLClassLoader(new URL[]{lazyDir.toURI().toURL()}, getClass().getClassLoader()) {
			@Override
			protected Class<?> findClass(String name) throws ClassNotFoundException {
				loaded.add(name);
				return super.findClass(name);
			}
		}) {
			Class<?> pc = cl.loadClass("LazyParser");
			assertNotNull(pc.getField("VOCABULARY").get(null));
			assertNotNull(pc.getField("ruleNames").get(null));
			assertFalse(loaded.contains("LazyParserDFA"));
			Lexer lx = (Lexer) cl.loadClass("LazyLexer").getConstructor(CharStream.class).newInstance(CharStreams.fromString("abc 123"));
			Parser p = (Parser) pc.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lx));
			assertTrue(loaded.contains("LazyParserDFA"));
			assertEquals("(s (item abc) (item 123) <EOF>)", ((ParseTree) pc.getMethod("s").invoke(p)).toStringTree(p));
		}

		// -depend, lexer no-op, @header package, standalone CodeGenerator.generateParser(SourceType.*) without flag
		File depG = new File(tmpdir, "Dep.g4");
		writeFile(tmpdir, "Dep.g4", "grammar Dep; s : expr EOF ; expr : expr '+' expr #Plus | INT #Num ; INT:[0-9]+;");
		Tool depTool = new Tool(new String[]{"-o", tmpdir, "-split-parser", "-no-listener", depG.getAbsolutePath()});
		Grammar dg = depTool.loadGrammar(depG.getAbsolutePath());
		depTool.process(dg, false);
		Set<String> depNames = new HashSet<String>();
		for (File f : new BuildDependencyGenerator(depTool, dg).getGeneratedFileList()) depNames.add(f.getName());
		assertTrue(depNames.contains("DepParser.java")
			&& depNames.contains("DepParserContexts.java")
			&& depNames.contains("DepParserDFA.java"));
		assertTrue(antlr("PureLex.g4", "lexer grammar PureLex; ID : [a-z]+ ;", false, "-split-parser").errors.isEmpty());
		assertTrue(new File(tmpdir, "PureLex.java").isFile()
			&& !new File(tmpdir, "PureLexDFA.java").exists()
			&& !new File(tmpdir, "PureLexContexts.java").exists());

		File hdrDir = new File(tmpdir, "hdrpkg");
		assertTrue(hdrDir.mkdirs());
		writeFile(tmpdir, "Hdr.g4", "grammar Hdr; @header { package hdrpkg; } s : ID EOF ; ID : [a-z]+ ;");
		runSplitTool(hdrDir, new File(tmpdir, "Hdr.g4").getAbsolutePath(), "-split-parser", "-visitor");
		assertTrue(readUtf8(new File(hdrDir, "HdrParserDFA.java")).contains("package hdrpkg;"));
		compileStrictFiles(new File(tmpdir), "hdrpkg/HdrLexer.java", "hdrpkg/HdrParser.java", "hdrpkg/HdrParserContexts.java",
			"hdrpkg/HdrParserDFA.java", "hdrpkg/HdrListener.java", "hdrpkg/HdrBaseListener.java",
			"hdrpkg/HdrVisitor.java", "hdrpkg/HdrBaseVisitor.java");

		File directDir = new File(tmpdir, "direct");
		assertTrue(directDir.mkdirs());
		writeFile(directDir.getAbsolutePath(), "Direct.g4",
			"grammar Direct; s : expr EOF ; expr : expr '+' expr #Plus | INT #Num ; INT:[0-9]+;");
		Tool defT = new Tool(new String[]{
			"-o", directDir.getAbsolutePath(), "-no-listener", new File(directDir, "Direct.g4").getAbsolutePath()
		});
		assertFalse(defT.gen_split_parser);
		Grammar directG = defT.loadGrammar(new File(directDir, "Direct.g4").getAbsolutePath());
		CodeGenerator cg = new CodeGenerator(directG);
		writeFile(directDir.getAbsolutePath(), "DirectLexer.java", new CodeGenerator(directG.implicitLexer).generateLexer().render());
		writeFile(directDir.getAbsolutePath(), "DirectParserDFA.java", cg.generateParser(SourceType.SOURCE_DFA).render());
		writeFile(directDir.getAbsolutePath(), "DirectParserContexts.java", cg.generateParser(SourceType.SOURCE_CONTEXTS).render());
		writeFile(directDir.getAbsolutePath(), "DirectParser.java", cg.generateParser(SourceType.SOURCE_LEAN).render());
		compileStrictFiles(directDir, "DirectLexer.java", "DirectParser.java", "DirectParserContexts.java", "DirectParserDFA.java");
		assertEquals("(s (expr (expr 1) + (expr 2)) <EOF>)", parseTreeWith(directDir, "Direct", "s", "1+2"));
	}

	private ErrorQueue runSplitTool(File outDir, String grammarPath, String... flags) {
		String gPath = new File(grammarPath).isAbsolute() ? grammarPath : new File(outDir, grammarPath).getAbsolutePath();
		List<String> args = new ArrayList<String>();
		args.add("-o");
		args.add(outDir.getAbsolutePath());
		Collections.addAll(args, flags);
		args.add(gPath);
		Tool t = new Tool(args.toArray(new String[0]));
		ErrorQueue eq = new ErrorQueue(t);
		t.addListener(eq);
		t.processGrammarsOnCommandLine();
		assertTrue("Errors: " + eq.errors, eq.errors.isEmpty());
		return eq;
	}

	private static void compileStrictFiles(File dir, String... names) throws IOException {
		List<File> files = new ArrayList<File>(names.length);
		for (String n : names) {
			File f = new File(dir, n);
			assertTrue("Missing " + f, f.isFile());
			files.add(f);
		}
		javax.tools.JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK compiler required", compiler);
		javax.tools.DiagnosticCollector<javax.tools.JavaFileObject> diags =
			new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
		try (javax.tools.StandardJavaFileManager fm =
			compiler.getStandardFileManager(diags, null, java.nio.charset.StandardCharsets.UTF_8)) {
			List<String> opts = Arrays.asList("-proc:none", "-Xlint:all", "-Xlint:-serial", "-Xlint:-options", "-Werror",
				"-d", dir.getAbsolutePath(), "-cp", System.getProperty("java.class.path"));
			boolean ok = Boolean.TRUE.equals(
				compiler.getTask(null, fm, diags, opts, null, fm.getJavaFileObjectsFromFiles(files)).call());
			assertTrue("Strict javac failed: " + diags.getDiagnostics(), ok && diags.getDiagnostics().isEmpty());
		}
	}

	private static String parseTreeWith(File classesDir, String grammarName, String startRule, String input) throws Exception {
		ClassLoader parent = TestCodegenRuntimeOptimizationsAndSplit.class.getClassLoader();
		try (URLClassLoader cl = new URLClassLoader(new URL[]{classesDir.toURI().toURL()}, parent)) {
			Lexer lex = (Lexer) cl.loadClass(grammarName + "Lexer")
				.getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
			Class<?> parCls = cl.loadClass(grammarName + "Parser");
			Parser par = (Parser) parCls.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lex));
			return ((ParseTree) parCls.getMethod(startRule).invoke(par)).toStringTree(par);
		}
	}

	private static String[] runRichParser(File dir, String input) throws Exception {
		ClassLoader parent = TestCodegenRuntimeOptimizationsAndSplit.class.getClassLoader();
		try (URLClassLoader cl = new URLClassLoader(new URL[]{dir.toURI().toURL()}, parent)) {
			Lexer lex = (Lexer) cl.loadClass("RichLexer").getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
			Class<?> pc = cl.loadClass("RichParser");
			Parser p = (Parser) pc.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lex));
			ParserRuleContext tree = (ParserRuleContext) pc.getMethod("prog").invoke(p);
			assertEquals(0, p.getNumberOfSyntaxErrors());
			final StringBuilder walk = new StringBuilder();
			ParseTreeWalker.DEFAULT.walk(new ParseTreeListener() {
				@Override public void visitTerminal(TerminalNode n) { walk.append('T').append(n.getText()).append('|'); }
				@Override public void visitErrorNode(ErrorNode n) { walk.append('E'); }
				@Override public void enterEveryRule(ParserRuleContext c) {
					walk.append('+').append(c.getRuleIndex()).append(':').append(c.getClass().getSimpleName()).append('|');
				}
				@Override public void exitEveryRule(ParserRuleContext c) { walk.append('-').append(c.getRuleIndex()).append('|'); }
			}, tree);
			ParseTreeWalker.DEFAULT.walk((ParseTreeListener) cl.loadClass("RichBaseListener").getDeclaredConstructor().newInstance(), tree);
			return new String[]{
				tree.toStringTree(p),
				String.valueOf(tree.getClass().getField("total").getInt(tree)),
				p.getSerializedATN(),
				walk.toString()
			};
		}
	}

	private String compileCustomParser(String name, String text, boolean forceAtn,
									   final boolean verLl1, final boolean defSync) throws Exception {
		mkdir(tmpdir);
		Tool t = new Tool();
		t.force_atn = forceAtn;
		t.gen_listener = false;
		t.gen_visitor = false;
		GrammarRootAST root = t.parse(name + ".g4", new ANTLRStringStream(text));
		Grammar g = t.createGrammar(root);
		g.fileName = name + ".g4";
		t.process(g, false);
		assertEquals(0, t.getNumErrors());
		String lexCode = new CodeGenerator(g.getImplicitLexer()).generateLexer().render();
		String parCode = new CodeGenerator(g) {
			private Target c;
			@Override
			public Target getTarget() {
				if (c == null) {
					c = new ConfigurableJavaTarget(this)
						.set(TargetFlag.VERIFIED_LL1_CONSUME, verLl1)
						.set(TargetFlag.DEFERRED_CHOICE_SYNC, defSync);
				}
				return c;
			}
		}.generateParser().render();
		writeFile(tmpdir, name + "Lexer.java", lexCode);
		writeFile(tmpdir, name + "Parser.java", parCode);
		assertTrue(compile(name + "Lexer.java", name + "Parser.java"));
		return parCode;
	}

	private ParseOutcome runCompiledRule(String name, String rule, String input, ANTLRErrorStrategy strat) throws Exception {
		Lexer lex = loadLexerClassFromTempDir(name + "Lexer").getConstructor(CharStream.class).newInstance(CharStreams.fromString(input));
		Class<? extends Parser> pc = loadParserClassFromTempDir(name + "Parser");
		Parser p = pc.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lex));
		if (strat != null) p.setErrorHandler(strat);
		final List<String> exs = new ArrayList<String>();
		final List<String> msgs = new ArrayList<String>();
		p.removeErrorListeners();
		p.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> r, T o, int l, int c, String m, RecognitionException e) {
				exs.add(e == null ? "null" : e.getClass().getName());
				msgs.add(l + ":" + c + ":" + m);
			}
		});
		ParserRuleContext ctx = (ParserRuleContext) pc.getMethod(rule).invoke(p);
		return new ParseOutcome(
			p.getNumberOfSyntaxErrors(), exs,
			ctx.exception == null ? "null" : ctx.exception.getClass().getName(), msgs,
			ctx.start != null ? ctx.start.getTokenIndex() : -2,
			ctx.start != null ? ctx.start.getType() : -2,
			ctx.stop != null ? ctx.stop.getTokenIndex() : -2,
			ctx.stop != null ? ctx.stop.getType() : -2);
	}

	private static boolean classHasClinit(File classFile) throws IOException {
		try (DataInputStream in = new DataInputStream(Files.newInputStream(classFile.toPath()))) {
			assertEquals(0xCAFEBABE, in.readInt());
			in.readUnsignedShort();
			in.readUnsignedShort();
			int cp = in.readUnsignedShort();
			String[] utf8 = new String[cp];
			for (int i = 1; i < cp; i++) {
				int tag = in.readUnsignedByte();
				if (tag == 1) {
					utf8[i] = in.readUTF();
				}
				else if (tag == 5 || tag == 6) {
					in.skipBytes(8);
					i++;
				}
				else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) {
					in.skipBytes(2);
				}
				else if (tag == 15) {
					in.skipBytes(3);
				}
				else {
					in.skipBytes(4);
				}
			}
			in.skipBytes(6);
			in.skipBytes(in.readUnsignedShort() * 2);
			for (int f = in.readUnsignedShort(); f > 0; f--) {
				in.skipBytes(6);
				for (int a = in.readUnsignedShort(); a > 0; a--) {
					in.readUnsignedShort();
					in.skipBytes(in.readInt());
				}
			}
			for (int m = in.readUnsignedShort(); m > 0; m--) {
				in.readUnsignedShort();
				int nameIdx = in.readUnsignedShort();
				in.readUnsignedShort();
				if ("<clinit>".equals(utf8[nameIdx])) return true;
				for (int a = in.readUnsignedShort(); a > 0; a--) {
					in.readUnsignedShort();
					in.skipBytes(in.readInt());
				}
			}
			return false;
		}
	}

	private static final class ParseOutcome {
		final int errorCount;
		final int startIndex;
		final int startType;
		final int stopIndex;
		final int stopType;
		final List<String> exceptionClasses;
		final List<String> messages;
		final String ctxExceptionClass;

		ParseOutcome(int ec, List<String> ex, String ce, List<String> m, int si, int st, int ei, int et) {
			this.errorCount = ec;
			this.exceptionClasses = ex;
			this.ctxExceptionClass = ce;
			this.messages = m;
			this.startIndex = si;
			this.startType = st;
			this.stopIndex = ei;
			this.stopType = et;
		}

		void assertMatches(String lbl, ParseOutcome o) {
			assertEquals(lbl, errorCount, o.errorCount);
			assertEquals(lbl, exceptionClasses, o.exceptionClasses);
			assertEquals(lbl, ctxExceptionClass, o.ctxExceptionClass);
			assertEquals(lbl, messages, o.messages);
			assertEquals(lbl, startIndex, o.startIndex);
			assertEquals(lbl, startType, o.startType);
			assertEquals(lbl, stopIndex, o.stopIndex);
			assertEquals(lbl, stopType, o.stopType);
		}
	}
}
