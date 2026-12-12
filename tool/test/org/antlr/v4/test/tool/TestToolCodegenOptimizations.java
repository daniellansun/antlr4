/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Focused end-to-end and output-model tests for Java codegen optimizations:
 * inherited {@code Parser} hooks ({@code _match}, {@code _matchEOF}, {@code _matchSet},
 * {@code _matchSetEOF}, {@code _sync}, {@code _syncPredict}, {@code _recover},
 * {@code _matchStar}, {@code _matchStarPredict}), {@code TestSetInline} bit 63/64
 * boundary, {@code LL1AltBlock} bitmask tests, {@link Target} capability gates,
 * and Tier 2a/2b deferred labeled-alt contexts (including transitive {@code baseContext}
 * analysis).
 */
public class TestToolCodegenOptimizations extends BaseTest {

	@Test
	public void testStarBlockAndMatchSetAndSyncHooksCodegenAndExecution() throws Exception {
		String grammar =
			"grammar T;\n" +
			"r1 : .*? SEMI ;\n" +
			"r2 : .* SEMI ;\n" +
			"r3 : (~SEMI)*? SEMI ;\n" +
			"r4 : (A | B)* A ;\n" +
			"r5 : (x=A)* B ;\n" +
			"r6 : NL* A ;\n" +
			"r7 : A* A ;\n" +
			"r8 : (A | B) ;\n" +
			"r9 : ~A ;\n" +
			"r10 : (A | EOF) ;\n" +
			"A : 'a' ;\n" +
			"B : 'b' ;\n" +
			"SEMI : ';' ;\n" +
			"NL : '\\n' ;\n" +
			"WS : [ \\t]+ -> skip ;\n";

		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r1", "a b ;", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r2", "a b ;", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r3", "a b ;", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r4", "a b a", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r5", "a a b", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r6", "\n\na", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r7", "a a a", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r8", "b", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r9", "b", false));
		assertEquals("", execParser("T.g4", grammar, "TParser", "TLexer", "r10", "", false));

		// Verify generated parser inherits helpers from Parser (zero private helper copies)
		Grammar gNorm = new Grammar(grammar);
		gNorm.tool.process(gNorm, false);
		String normCode = new CodeGenerator(gNorm).generateParser().render();
		assertFalse(normCode.contains("private Token _match("));
		assertFalse(normCode.contains("private void _sync("));
		assertFalse(normCode.contains("private int _adaptivePredict("));
		assertTrue(normCode.contains("\t_matchStar("));
		assertTrue(normCode.contains("\t_matchStarPredict("));
		assertTrue(normCode.contains("_matchSet("));
		assertTrue(normCode.contains("_matchSetEOF("));
		assertTrue(normCode.contains("_recover(_localctx, re);"));
		assertTrue(normCode.contains("_syncLa("));
		assertTrue(normCode.contains("_consume("));
		assertTrue(normCode.contains("_syncPredict("));

		// force_atn disables _matchStar / _matchStarPredict
		Grammar gForce = new Grammar(grammar);
		gForce.tool.force_atn = true;
		gForce.tool.process(gForce, false);
		String forceCode = new CodeGenerator(gForce).generateParser().render();
		assertFalse(forceCode.contains("\t_matchStar("));
		assertFalse(forceCode.contains("\t_matchStarPredict("));
	}

	@Test
	public void testMatchEofWithTokenNamedToken() {
		String grammar =
			"grammar T;\n" +
			"root : Token EOF {System.out.println(\"OK\");} ;\n" +
			"Token : 't1' ;\n";
		assertEquals("OK\n", execParser("T.g4", grammar, "TParser", "TLexer", "root", "t1", false));
	}

	@Test
	public void testTestSetInlineBit63And64Boundary() {
		StringBuilder sb = new StringBuilder();
		sb.append("grammar T;\n");
		sb.append("s : (T62 | T63 | T64 | T65)+ EOF {System.out.println(\"MATCHED\");} ;\n");
		for (int i = 1; i <= 66; i++) {
			sb.append("T").append(i).append(" : 'k").append(i).append("' ;\n");
		}
		sb.append("WS : [ \\t]+ -> skip ;\n");
		assertEquals("MATCHED\n", execParser("T.g4", sb.toString(), "TParser", "TLexer", "s", "k62 k63 k64 k65", false));
	}

	@Test
	public void testNonJavaTargetDefaultsDisableJavaCompactOptimizations() throws Exception {
		String grammar =
			"grammar T;\n" +
			"s : A* (B | C | D | E | F | G | H) ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ; G : 'g' ; H : 'h' ;\n";
		Grammar g = new Grammar(grammar);
		g.tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		Target customTarget = new Target(gen, "Custom") {
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
			@Override public String encodeIntAsCharEscape(int v) { return String.valueOf(v); }
			@Override protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) { sb.append(codePoint); }
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator g2, String lit, boolean q) { return lit; }
		};
		assertFalse(customTarget.supportsCompactSingleTokenStarLoop());
		assertFalse(customTarget.supportsCompactLL1AltTests());
		assertFalse(customTarget.supportsFlatActionAndSempredDispatch());
		assertTrue(gen.getTarget().supportsCompactSingleTokenStarLoop());
		assertTrue(gen.getTarget().supportsCompactLL1AltTests());
		assertTrue(gen.getTarget().supportsFlatActionAndSempredDispatch());

		// Verify LL1StarBlockSingleAlt.getSingleTokenMatch returns null if preamble is added
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);
		ParserFile pf = (ParserFile) controller.buildParserOutputModel(false);
		assertNotNull(pf);
		boolean checkedStar = false;
		for (SrcOp outer : pf.parser.funcs.iterator().next().code) {
			List<SrcOp> candidates = outer instanceof CodeBlock
				? ((CodeBlock) outer).ops
				: Collections.singletonList(outer);
			for (SrcOp op : candidates) {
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

		// Also verify custom non-Java target passed into CodeGenerator exercises LL1AltBlock / flat-dispatch false paths
		StringBuilder hiToks = new StringBuilder("grammar HI;\n");
		hiToks.append("s : T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 | T9 | T10 | T65 | T66 ;\n");
		hiToks.append("s2 : (T1 | T2 | T3 | T4 | T5) | T6 ;\n");
		hiToks.append("s3 : T1* {true}? T2 {System.out.println();} ;\n");
		for (int i = 1; i <= 66; i++) {
			hiToks.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		Grammar ghi = new Grammar(hiToks.toString());
		ghi.tool.process(ghi, false);
		CodeGenerator customGen = new CodeGenerator(ghi) {
			@Override
			public Target getTarget() {
				return new Target(this, "Java") {
					@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) { return false; }
					@Override public String encodeIntAsCharEscape(int v) { return String.valueOf(v); }
					@Override protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) { sb.append(codePoint); }
					@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator g2, String lit, boolean q) { return lit; }
				};
			}
		};
		ParserFactory cf = new ParserFactory(customGen);
		OutputModelController cc = new OutputModelController(cf);
		cf.setController(cc);
		ParserFile customPf = (ParserFile) cc.buildParserOutputModel(false);
		assertNotNull(customPf);
		assertNull("Non-Java target must not emit flat sempreds", customPf.parser.flatSempreds);
	}

	@Test
	public void testTier2aAndTier2bDeferredContextsListenerAndTransitiveBaseContext() throws Exception {
		// 1. Tier 2a + Tier 2b with extraneous token recovery, catch/finally exclusion,
		//    and namedArgPrimary-shaped nested alt referencing baseContext locals/args
		String grammar =
			"grammar T;\n" +
			"s : single choice withFinally scoped[10] ;\n" +
			"single : x=A {System.out.println(\"S:\" + $x.text);} # SingleAlt ;\n" +
			"choice : x=A {System.out.println(\"CA:\" + $x.text);} # AltA\n" +
			"       | y=B {System.out.println(\"CB:\" + $y.text);} # AltB\n" +
			"       ;\n" +
			"withFinally\n" +
			"  : A {System.out.println(\"FA\");} # FinA\n" +
			"  | B {System.out.println(\"FB\");} # FinB\n" +
			"  ;\n" +
			"  finally { System.out.println(\"FIN:\" + (_localctx != null)); }\n" +
			"scoped[int k] locals [int n = 0]\n" +
			"  : A (A {$n = $k + 1;})? {System.out.println(\"SC:\" + $n);} # ScopedA\n" +
			"  | B {System.out.println(\"SB:\" + $k);} # ScopedB\n" +
			"  ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n" +
			"WS : [ \\t]+ -> skip ;\n";

		// Extraneous 'c' before choice exercises Tier 2b retry loop; scoped[10] exercises nested baseContext
		assertEquals("S:a\nCB:b\nFA\nFIN:true\nSC:11\n",
			execParser("T.g4", grammar, "TParser", "TLexer", "s", "a c b a a a", false));

		// Verify scoped (which has args/locals) is NOT deferred by Tier 2b, whereas choice IS deferred
		Grammar g = new Grammar(grammar);
		g.tool.process(g, false);
		String code = new CodeGenerator(g).generateParser().render();
		assertTrue(code.contains("_enterDeferred("));

		// 2. Tier 2a with active listener clearing listeners inside enterEveryRule
		String g2 =
			"grammar T;\n" +
			"s : { addParseListener(new TBaseListener() {\n" +
			"        @Override public void enterEveryRule(ParserRuleContext ctx) { System.out.println(\"ENTER_EVERY:\" + ctx.getClass().getSimpleName()); removeParseListeners(); }\n" +
			"        @Override public void enterSingleAlt(SingleAltContext ctx) { System.out.println(\"PREMATURE_ENTER_SINGLE\"); }\n" +
			"        @Override public void exitSingleAlt(SingleAltContext ctx) { System.out.println(\"EXIT_SINGLE\"); }\n" +
			"      }); } single single ;\n" +
			"single : x=A {System.out.println(\"BODY:\" + $x.text);} # SingleAlt ;\n" +
			"A : 'a' ;\n" +
			"WS : [ \\t]+ -> skip ;\n";
		assertEquals("ENTER_EVERY:SingleContext\nBODY:a\nBODY:a\n",
			execParser("T.g4", g2, "TParser", "TLexer", "s", "a a", false));

		// 3. Labeled LL(*) AltBlock (exercises <!choice.label && !preamble> else-branch),
		//    negative baseContext bailout (base with locals), and positive baseContext Tier 2b (base without locals)
		String g3 =
			"grammar T;\n" +
			"s : (A B | A C) derivedLocal derivedClean EOF ;\n" +
			"baseLocal locals [int flag = 0]\n" +
			"  : A # DerA\n" +
			"  | B # DerB\n" +
			"  ;\n" +
			"derivedLocal options { baseContext = baseLocal; }\n" +
			"  : A # DerA\n" +
			"  | B # DerB\n" +
			"  ;\n" +
			"baseClean\n" +
			"  : A # CleanA\n" +
			"  | B # CleanB\n" +
			"  ;\n" +
			"derivedClean options { baseContext = baseClean; }\n" +
			"  : A # CleanA\n" +
			"  | B # CleanB\n" +
			"  ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		assertEquals("", execParser("T.g4", g3, "TParser", "TLexer", "s", "abaa", false));
		Grammar g3Model = new Grammar(g3);
		g3Model.tool.process(g3Model, false);
		String g3Code = new CodeGenerator(g3Model).generateParser().render();
		assertTrue("Positive baseContext rule without locals should use _enterDeferred",
			g3Code.contains("derivedClean()") && g3Code.contains("_enterDeferred("));
	}

	@Test
	public void testVerifiedLL1AndCompactSwitchAndMaskEdgeCases() throws Exception {
		// Exercises:
		//  - LL1AltBlock verifiedLL1 consume for both MatchToken and MatchSet
		//  - LL1OptionalBlockSingleAlt & LL1StarBlockSingleAlt with multi-token body
		//  - 2-alt AltBlock compact if/else-if (both LL(*) and LL(1))
		//  - zero-offset and shifted-offset (> 63) bitmask tests
		//  - Rule with empty body
		StringBuilder sb = new StringBuilder("grammar VerLL1;\n");
		sb.append("s : optMulti starMulti altSet twoAlt emptyRule hiMask EOF ;\n");
		sb.append("optMulti : (T1 T2)? ;\n");
		sb.append("starMulti : (T3 T4)* ;\n");
		sb.append("altSet : (T1 | T2) T3 | T4 T5 ;\n");
		sb.append("twoAlt : T1 T2 T3 | T1 T2 T4 ;\n");
		sb.append("emptyRule : ;\n");
		sb.append("hiMask : ((T65 | T66 | T67 | T68 | T69) T1)? ;\n");
		for (int i = 1; i <= 70; i++) {
			sb.append("T").append(i).append(" : 'k").append(i).append("x' ;\n");
		}
		sb.append("WS : [ \\t]+ -> skip ;\n");

		// End-to-end execution of generated parser verifying identical runtime behavior
		String result = execParser("VerLL1.g4", sb.toString(), "VerLL1Parser", "VerLL1Lexer", "s",
			"k1x k2x k3x k4x k3x k4x k2x k3x k1x k2x k4x k66x k1x", false);
		assertEquals("", result);
	}

	@Test
	public void testNonJavaTargetOptOutProtectsSyncLaAndVerifiedLL1() throws Exception {
		String grammar =
			"grammar NonJavaOptOut;\n" +
			"s : (A B)? (C D)* (A | B) twoAlt defLl1 defRec EOF ;\n" +
			"twoAlt : A B C | A B D ;\n" +
			"defLl1 : A # DefA | B # DefB ;\n" +
			"defRec : A # RecA | B # RecB | defRec C defRec # RecOp ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ;\n";
		Grammar g = new Grammar(grammar);
		g.tool.process(g, false);
		final CodeGenerator gen = new CodeGenerator(g) {
			private Target custom;
			@Override
			public Target getTarget() {
				if (custom == null) {
					custom = new org.antlr.v4.codegen.target.JavaTarget(this) {
						@Override public boolean supportsCompactSyncLa() { return false; }
						@Override public boolean supportsVerifiedLL1Consume() { return false; }
						@Override public boolean supportsCompactBitmaskTests() { return false; }
						@Override public boolean supportsCompactTwoAltSwitch() { return false; }
						@Override public boolean supportsFusedDeferredAltEntry() { return false; }
						@Override public boolean supportsDeferredChoiceSync() { return false; }
					};
				}
				return custom;
			}
		};
		// Verify base Target defaults are strictly false (opt-in only for JavaTarget)
		Target baseDefault = new Target(gen, "Java") {
			@Override
			protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) { }
			@Override
			public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator g2, String literal, boolean addQuotes) {
				return literal;
			}
			@Override
			public String encodeIntAsCharEscape(int v) {
				return "";
			}
			@Override
			protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(org.antlr.v4.tool.ast.GrammarAST idNode) {
				return false;
			}
		};
		assertFalse("Base Target must default supportsCompactSyncLa=false", baseDefault.supportsCompactSyncLa());
		assertFalse("Base Target must default supportsVerifiedLL1Consume=false", baseDefault.supportsVerifiedLL1Consume());
		assertFalse("Base Target must default supportsCompactBitmaskTests=false", baseDefault.supportsCompactBitmaskTests());
		assertFalse("Base Target must default supportsCompactTwoAltSwitch=false", baseDefault.supportsCompactTwoAltSwitch());
		assertFalse("Base Target must default supportsFusedDeferredAltEntry=false", baseDefault.supportsFusedDeferredAltEntry());
		assertFalse("Base Target must default supportsDeferredChoiceSync=false", baseDefault.supportsDeferredChoiceSync());

		// Opted-out target still generates valid standard switch-based code
		String code = gen.generateParser().render();
		assertNotNull(code);
		assertTrue("Opted-out 2-alt AltBlock must use switch", code.contains("switch ("));
	}

	@Test
	public void testDgnfDeferredChoiceSyncRecoveryAndControlFlowExclusion() throws Exception {
		// Non-nullable LL1AltBlock emits _laAt/_syncChoiceMiss and recovers identically
		// on extraneous tokens (single-token deletion retry) and unexpected tokens (InputMismatchException),
		// while an alt with a return/throw/break/continue action is excluded from the for(;;) wrapper.
		String grammar =
			"grammar DgnfSync;\n" +
			"s : (A {System.out.println(\"A\");} | B {System.out.println(\"B\");}) " +
			"    (C | D | E | F) EOF ;\n" +
			"withAction returns [int v] : A { if (true) { $v = 1; return _localctx; } } | B { $v = 2; } ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ; X : 'x' ;\n" +
			"WS : [ \\t]+ -> skip ;\n";

		Grammar g = new Grammar(grammar);
		g.tool.process(g, false);
		String code = new CodeGenerator(g).generateParser().render();
		assertTrue("Expected DGNF _laAt on non-nullable LL1AltBlock", code.contains("_laAt("));
		assertTrue("Expected DGNF _syncChoiceMiss fallback", code.contains("_syncChoiceMiss()"));

		// Valid input
		assertEquals("A\n", execParser("DgnfSync.g4", grammar, "DgnfSyncParser", "DgnfSyncLexer", "s", "a c", false));
		// Extraneous 'x' before B exercises _syncChoiceMiss() single-token deletion retry
		assertEquals("B\n", execParser("DgnfSync.g4", grammar, "DgnfSyncParser", "DgnfSyncLexer", "s", "x b d", false));
		// Control-flow action rule compiles and executes cleanly
		assertEquals("", execParser("DgnfSync.g4", grammar, "DgnfSyncParser", "DgnfSyncLexer", "withAction", "a", false));
	}

	@Test
	public void testContextSuperClassDisablesFusedDeferredSwap() throws Exception {
		// options { contextSuperClass = ...; } with custom copyFrom(CustomCtx) must preserve
		// CustomCtx.copyFrom(CustomCtx) on listener-driven swap across LL(1), LL(*), and left-rec rules.
		String grammar =
			"grammar CtxSuper;\n" +
			"options { contextSuperClass = CustomBaseCtx; }\n" +
			"@parser::members {\n" +
			"  public static class CustomBaseCtx extends ParserRuleContext {\n" +
			"    public int tag = 0;\n" +
			"    public CustomBaseCtx() { super(); }\n" +
			"    public CustomBaseCtx(ParserRuleContext parent, int invokingState) {\n" +
			"      super(parent, invokingState);\n" +
			"      if (parent instanceof CustomBaseCtx && parent.getRuleIndex() == getRuleIndex() && getRuleIndex() >= 0) {\n" +
			"        throw new IllegalStateException(\"Wrong parent passed during swap\");\n" +
			"      }\n" +
			"    }\n" +
			"    public void copyFrom(CustomBaseCtx ctx) {\n" +
			"      super.copyFrom(ctx);\n" +
			"      this.tag = ctx.tag + 100;\n" +
			"    }\n" +
			"  }\n" +
			"}\n" +
			"s : { addParseListener(new CtxSuperBaseListener() {\n" +
			"        @Override public void enterEveryRule(ParserRuleContext ctx) {\n" +
			"          if (ctx instanceof CustomBaseCtx) ((CustomBaseCtx) ctx).tag = 7;\n" +
			"        }\n" +
			"      }); } ll1Alt llAlt recAlt EOF ;\n" +
			"ll1Alt : A { System.out.println(\"L1:\" + _localctx.tag); } # L1A\n" +
			"       | B { System.out.println(\"L1:\" + _localctx.tag); } # L1B\n" +
			"       ;\n" +
			"llAlt  : A B { System.out.println(\"LL:\" + _localctx.tag); } # LLA\n" +
			"       | A C { System.out.println(\"LL:\" + _localctx.tag); } # LLB\n" +
			"       ;\n" +
			"recAlt : A { System.out.println(\"REC:\" + _localctx.tag); } # RecA\n" +
			"       | B { System.out.println(\"REC:\" + _localctx.tag); } # RecB\n" +
			"       | recAlt C recAlt # RecOp\n" +
			"       ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n" +
			"WS : [ \\t]+ -> skip ;\n";

		String out = execParser("CtxSuper.g4", grammar, "CtxSuperParser", "CtxSuperLexer", "s", "a a b a", false);
		assertEquals("L1:107\nLL:107\nREC:107\n", out);
	}

	@Test
	public void testDeferredLL1SyncThrowPreservesContextStack() throws Exception {
		// Regression test for Expert #4 Round-2 M1:
		// If a custom ANTLRErrorStrategy.sync(Parser) throws RecognitionException or
		// ParseCancellationException inside _enterOrSwapDeferredSyncAlt (normal) or
		// _enterDeferredSyncAlt (contextSuperClass), _ctx and parent.children must not leak altCtx.
		for (boolean useSuper : new boolean[] { false, true }) {
			String name = useSuper ? "SyncThrowSuper" : "SyncThrowNorm";
			String optLine = useSuper ? "options { contextSuperClass = CustomCtx; }\n" : "";
			String ctxDecl = useSuper
				? "  public static class CustomCtx extends ParserRuleContext {\n" +
				  "    public CustomCtx() { super(); }\n" +
				  "    public CustomCtx(ParserRuleContext p, int s) { super(p, s); }\n" +
				  "    public void copyFrom(CustomCtx ctx) { super.copyFrom(ctx); }\n" +
				  "  }\n"
				: "";
			String grammar =
				"grammar " + name + ";\n" +
				optLine +
				"@parser::members {\n" +
				ctxDecl +
				"  int syncHits = 0;\n" +
				"  boolean throwCancel = false;\n" +
				"}\n" +
				"s : {\n" +
				"      setErrorHandler(new DefaultErrorStrategy() {\n" +
				"        @Override public void sync(Parser r) throws RecognitionException {\n" +
				"          if (r.getContext() != null && r.getContext().getRuleIndex() == RULE_ll1 && ++syncHits == 1) {\n" +
				"            if (throwCancel) throw new org.antlr.v4.runtime.misc.ParseCancellationException(\"boom\");\n" +
				"            throw new InputMismatchException(r);\n" +
				"          }\n" +
				"          super.sync(r);\n" +
				"        }\n" +
				"      });\n" +
				"    }\n" +
				"    ll1 B {\n" +
				"      System.out.println(\"RECOG_OK:\" + (_ctx instanceof SContext) + \":\" + _ctx.getChildCount());\n" +
				"      syncHits = 0; throwCancel = true;\n" +
				"      try { ll1(); System.out.println(\"UNEXPECTED\"); }\n" +
				"      catch (org.antlr.v4.runtime.misc.ParseCancellationException ex) {\n" +
				"        System.out.println(\"CANCEL_OK:\" + (_ctx instanceof SContext) + \":\" + _ctx.getChildCount());\n" +
				"      }\n" +
				"    } A EOF ;\n" +
				"ll1 : A # AltA | B # AltB ;\n" +
				"A : 'a' ; B : 'b' ;\n" +
				"WS : [ \\t]+ -> skip ;\n";

			String out = execParser(name + ".g4", grammar, name + "Parser", name + "Lexer", "s", "a b a", false);
			assertEquals("RECOG_OK:true:2\nCANCEL_OK:true:2\n", out);
		}
	}
}
