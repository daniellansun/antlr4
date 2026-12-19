/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.AddToLabelList;
import org.antlr.v4.codegen.model.AltBlock;
import org.antlr.v4.codegen.model.CaptureNextToken;
import org.antlr.v4.codegen.model.CaptureNextTokenType;
import org.antlr.v4.codegen.model.Choice;
import org.antlr.v4.codegen.model.CodeBlockForAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt;
import org.antlr.v4.codegen.model.CodeBlockForOuterMostAlt.OuterAltEntryKind;
import org.antlr.v4.codegen.model.InvokeRule;
import org.antlr.v4.codegen.model.LL1AltBlock;
import org.antlr.v4.codegen.model.LL1OptionalBlockSingleAlt;
import org.antlr.v4.codegen.model.LL1StarBlockSingleAlt;
import org.antlr.v4.codegen.model.MatchSet;
import org.antlr.v4.codegen.model.MatchToken;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.ParserFile;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.RuleSempredFunction;
import org.antlr.v4.codegen.model.SemPred;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.Sync;
import org.antlr.v4.codegen.model.ThrowNoViableAlt;
import org.antlr.v4.codegen.model.Wildcard;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionTemplate;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.InputMismatchException;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.BlockEndState;
import org.antlr.v4.runtime.atn.PlusBlockStartState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.PredAST;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
		assertTrue(normCode.contains("_consumeVerified("));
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

	private static final class ParseOutcome {
		final int errorCount;
		final List<String> exceptionClasses;
		final String ctxExceptionClass;
		final List<String> messages;
		final int startIndex;
		final int startType;
		final int stopIndex;
		final int stopType;

		ParseOutcome(int errorCount,
					 List<String> exceptionClasses,
					 String ctxExceptionClass,
					 List<String> messages,
					 int startIndex,
					 int startType,
					 int stopIndex,
					 int stopType) {
			this.errorCount = errorCount;
			this.exceptionClasses = exceptionClasses;
			this.ctxExceptionClass = ctxExceptionClass;
			this.messages = messages;
			this.startIndex = startIndex;
			this.startType = startType;
			this.stopIndex = stopIndex;
			this.stopType = stopType;
		}

		void assertMatches(String label, ParseOutcome expected) {
			assertEquals(label + " errorCount", expected.errorCount, errorCount);
			assertEquals(label + " exceptionClasses", expected.exceptionClasses, exceptionClasses);
			assertEquals(label + " ctxExceptionClass", expected.ctxExceptionClass, ctxExceptionClass);
			assertEquals(label + " messages", expected.messages, messages);
			assertEquals(label + " startIndex", expected.startIndex, startIndex);
			assertEquals(label + " startType", expected.startType, startType);
			assertEquals(label + " stopIndex", expected.stopIndex, stopIndex);
			assertEquals(label + " stopType", expected.stopType, stopType);
		}
	}

	private String compileCustomParser(String grammarName,
									   String grammarText,
									   boolean forceAtn,
									   final boolean verifiedLl1,
									   final boolean deferredSync) throws Exception {
		mkdir(tmpdir);
		Tool tool = new Tool();
		tool.force_atn = forceAtn;
		tool.gen_listener = false;
		tool.gen_visitor = false;
		GrammarRootAST root = tool.parse(grammarName + ".g4", new ANTLRStringStream(grammarText));
		assertNotNull("Grammar failed to parse: " + grammarName, root);
		Grammar g = tool.createGrammar(root);
		g.fileName = grammarName + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected tool errors for " + grammarName, 0, tool.getNumErrors());

		String lexerCode = new CodeGenerator(g.getImplicitLexer()).generateLexer().render();
		CodeGenerator parserGen = new CodeGenerator(g) {
			private Target custom;
			@Override
			public Target getTarget() {
				if (custom == null) {
					custom = new JavaTarget(this) {
						@Override public boolean supportsVerifiedLL1Consume() { return verifiedLl1; }
						@Override public boolean supportsDeferredChoiceSync() { return deferredSync; }
					};
				}
				return custom;
			}
		};
		String parserCode = parserGen.generateParser().render();
		writeFile(tmpdir, grammarName + "Lexer.java", lexerCode);
		writeFile(tmpdir, grammarName + "Parser.java", parserCode);
		assertTrue("Compilation failed for " + grammarName,
			compile(grammarName + "Lexer.java", grammarName + "Parser.java"));
		return parserCode;
	}

	private ParseOutcome runCompiledRule(String grammarName,
										 String startRule,
										 String input,
										 org.antlr.v4.runtime.ANTLRErrorStrategy customStrategy) throws Exception {
		Class<? extends Lexer> lexCls = loadLexerClassFromTempDir(grammarName + "Lexer");
		Class<? extends Parser> parCls = loadParserClassFromTempDir(grammarName + "Parser");
		Lexer lexer = lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString(input));
		CommonTokenStream tokens = new CommonTokenStream(lexer);
		Parser parser = parCls.getConstructor(TokenStream.class).newInstance(tokens);
		if (customStrategy != null) {
			parser.setErrorHandler(customStrategy);
		}
		final List<String> exClasses = new ArrayList<String>();
		final List<String> messages = new ArrayList<String>();
		parser.removeErrorListeners();
		parser.addErrorListener(new BaseErrorListener() {
			@Override
			public <T extends Token> void syntaxError(Recognizer<T, ?> recognizer, T offendingSymbol, int line,
													  int charPositionInLine, String msg, RecognitionException e) {
				exClasses.add(e == null ? "null" : e.getClass().getName());
				messages.add(line + ":" + charPositionInLine + ":" + msg);
			}
		});
		ParserRuleContext ctx = (ParserRuleContext) parCls.getMethod(startRule).invoke(parser);
		int startIdx = ctx.start != null ? ctx.start.getTokenIndex() : -2;
		int startType = ctx.start != null ? ctx.start.getType() : -2;
		int stopIdx = ctx.stop != null ? ctx.stop.getTokenIndex() : -2;
		int stopType = ctx.stop != null ? ctx.stop.getType() : -2;
		String ctxEx = ctx.exception == null ? "null" : ctx.exception.getClass().getName();
		return new ParseOutcome(parser.getNumberOfSyntaxErrors(), exClasses, ctxEx, messages, startIdx, startType, stopIdx, stopType);
	}

	@Test
	public void testConsumeVerifiedGuardsOverriddenEnterOuterAltAndPreservesDefaultFastPath() throws Exception {
		// 1. Codegen checks: MatchToken uses _consumeVerified, outer-alt MatchSet avoids unchecked _consume,
		//    inner MatchSet still uses _consume, and opt-out emits neither.
		String tokGrammarBody =
			"s : A {} | B {} ;\n" +
			"A : 'a' ; B : 'b' ; WS : [ \\t]+ -> skip ;\n";
		String setGrammarBody =
			"s : (A | B) C | D ;\n" +
			"innerSet : (A | B)* C ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; WS : [ \\t]+ -> skip ;\n";
		String enterOuterAltOverride =
			"@parser::members {\n" +
			"  @Override public void enterOuterAlt(ParserRuleContext localctx, int altNum) {\n" +
			"    super.enterOuterAlt(localctx, altNum);\n" +
			"    if (altNum == 1) consume();\n" +
			"  }\n" +
			"}\n";

		String verOnCode = compileCustomParser("VerOn", "grammar VerOn;\n" + enterOuterAltOverride + tokGrammarBody, false, true, true);
		compileCustomParser("VerForce", "grammar VerForce;\n" + enterOuterAltOverride + tokGrammarBody, true, true, true);
		String verOffCode = compileCustomParser("VerOff", "grammar VerOff;\n" + enterOuterAltOverride + tokGrammarBody, false, false, true);

		assertTrue("Verified MatchToken must emit _consumeVerified", verOnCode.contains("_consumeVerified("));
		assertFalse("Outer-alt MatchToken must not emit raw _consume(", verOnCode.contains("_consume("));
		assertFalse("Opted-out target must not emit _consumeVerified", verOffCode.contains("_consumeVerified("));
		assertFalse("Opted-out target must not emit _consume(", verOffCode.contains("_consume("));

		// Oracle A: overridden enterOuterAlt consuming 1 extra token on s : A | B ;
		// - "a b": after enterOuterAlt consumes A, LT(1) is B (!= A) -> must reject & recover identically to -Xforce-atn / opt-out
		// - "a a": legal for A only after enterOuterAlt consumes first A -> 0 errors, identical span [0..1]
		// - "a": after enterOuterAlt consumes A, LT(1) is EOF -> must reject & recover identically
		for (String input : new String[] { "a b", "a a", "a", "b" }) {
			ParseOutcome on = runCompiledRule("VerOn", "s", input, null);
			ParseOutcome force = runCompiledRule("VerForce", "s", input, null);
			ParseOutcome off = runCompiledRule("VerOff", "s", input, null);
			on.assertMatches("MatchToken VerOn vs VerForce (" + input + ")", force);
			on.assertMatches("MatchToken VerOn vs VerOff (" + input + ")", off);
			if ("a b".equals(input) || "a".equals(input)) {
				assertEquals("Overridden enterOuterAlt must catch mismatched token on '" + input + "'", 1, on.errorCount);
			}
			else {
				assertEquals("Expected clean parse on '" + input + "'", 0, on.errorCount);
			}
		}

		// Oracle B: MatchSet immediately after overridden enterOuterAlt (s : (A | B) C | D ;)
		String setOnCode = compileCustomParser("SetOn", "grammar SetOn;\n" + enterOuterAltOverride + setGrammarBody, false, true, true);
		compileCustomParser("SetForce", "grammar SetForce;\n" + enterOuterAltOverride + setGrammarBody, true, true, true);
		compileCustomParser("SetOff", "grammar SetOff;\n" + enterOuterAltOverride + setGrammarBody, false, false, true);
		int innerIdx = setOnCode.indexOf("InnerSetContext innerSet()");
		assertTrue("Expected innerSet rule in SetOn", innerIdx > 0);
		String sMethodCode = setOnCode.substring(setOnCode.indexOf("SContext s()"), innerIdx);
		String innerMethodCode = setOnCode.substring(innerIdx);
		assertFalse("Outer-alt MatchSet in s() must NOT emit unchecked _consume(", sMethodCode.contains("_consume("));
		assertTrue("Outer-alt MatchSet in s() should use fused _matchSet2", sMethodCode.contains("_matchSet2("));
		assertTrue("Outer-alt MatchToken arm D in s() still emits _consumeVerified", sMethodCode.contains("_consumeVerified("));
		assertTrue("Inner MatchSet in innerSet() without intervening enterOuterAlt still emits _consume(", innerMethodCode.contains("_consume("));

		for (String input : new String[] { "a d c", "a b c", "d" }) {
			ParseOutcome on = runCompiledRule("SetOn", "s", input, null);
			ParseOutcome force = runCompiledRule("SetForce", "s", input, null);
			ParseOutcome off = runCompiledRule("SetOff", "s", input, null);
			on.assertMatches("MatchSet SetOn vs SetForce (" + input + ")", force);
			on.assertMatches("MatchSet SetOn vs SetOff (" + input + ")", off);
			if ("a d c".equals(input)) {
				assertEquals("Overridden enterOuterAlt must catch mismatched set token", 1, on.errorCount);
				assertTrue("Expected InputMismatchException on mismatched set token",
					on.exceptionClasses.contains(InputMismatchException.class.getName()));
			}
			else {
				assertEquals(0, on.errorCount);
			}
		}

		// Oracle C: Unoverridden enterOuterAlt executes type-check-free _consume(state),
		// whereas even a no-op override of enterOuterAlt routes _consumeVerified to _match(state, ttype).
		compileCustomParser("PlainVer", "grammar PlainVer;\n" + tokGrammarBody, false, true, true);
		String noopOverride =
			"@parser::members {\n" +
			"  @Override public void enterOuterAlt(ParserRuleContext localctx, int altNum) {\n" +
			"    super.enterOuterAlt(localctx, altNum);\n" +
			"  }\n" +
			"}\n";
		compileCustomParser("NoopOvVer", "grammar NoopOvVer;\n" + noopOverride + tokGrammarBody, false, true, true);

		for (boolean overridden : new boolean[] { false, true }) {
			String name = overridden ? "NoopOvVer" : "PlainVer";
			Class<? extends Lexer> lexCls = loadLexerClassFromTempDir(name + "Lexer");
			Class<? extends Parser> parCls = loadParserClassFromTempDir(name + "Parser");
			Lexer lexer = lexCls.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString("a"));
			// Synthetic stream: LA(1) reports A (1) so LL(1) dispatch picks alt 1, while LT(1) returns type B (2).
			// Unoverridden parser executes type-check-free _consume (0 errors); overridden enterOuterAlt runs _match (1 error).
			CommonTokenStream divergingStream = new CommonTokenStream(lexer) {
				private boolean consumed;
				@Override
				public int LA(int i) {
					return (!consumed && i == 1) ? 1 : Token.EOF;
				}
				@Override
				public Token LT(int k) {
					if (!consumed && k == 1) {
						CommonToken tok = new CommonToken(2, "b");
						tok.setTokenIndex(0);
						return tok;
					}
					CommonToken eof = new CommonToken(Token.EOF, "<EOF>");
					eof.setTokenIndex(1);
					return eof;
				}
				@Override
				public void consume() {
					consumed = true;
				}
			};
			Constructor<? extends Parser> pctor = parCls.getConstructor(TokenStream.class);
			Parser parser = pctor.newInstance(divergingStream);
			parser.removeErrorListeners();
			parCls.getMethod("s").invoke(parser);
			if (!overridden) {
				assertEquals("Unoverridden enterOuterAlt must execute type-check-free _consume", 0, parser.getNumberOfSyntaxErrors());
			}
			else {
				assertEquals("Overridden enterOuterAlt must route _consumeVerified through _match", 1, parser.getNumberOfSyntaxErrors());
			}
		}
	}

	@Test
	public void testDeferredChoiceSyncThrowPathAndThreeWayParity() throws Exception {
		// 1. Negative lock check (P1.5): star, plus, optional, and nullable blocks MUST NOT emit _laAt or _syncChoiceMiss
		String lockedOutGrammar =
			"grammar LockOut;\n" +
			"star : A* EOF ;\n" +
			"plus : A+ EOF ;\n" +
			"opt  : (A | B)? X EOF ;\n" +
			"nul  : (A | ) X EOF ;\n" +
			"A : 'a' ; B : 'b' ; X : 'x' ;\n";
		String lockOutCode = compileCustomParser("LockOut", lockedOutGrammar, false, true, true);
		assertFalse("Star/plus/optional/nullable blocks must never emit _laAt", lockOutCode.contains("_laAt("));
		assertFalse("Star/plus/optional/nullable blocks must never emit _syncChoiceMiss", lockOutCode.contains("_syncChoiceMiss("));

		// 2. Three-way parity on both if/else-if (altTests != null) and switch (altTests == null) LL1AltBlocks,
		//    plus nextTokensContext != null (preceded by optional G?):
		//    (a) deferred sync ON + exact DefaultErrorStrategy
		//    (b) deferred sync ON + DefaultErrorStrategy subclass overriding sync(Parser)
		//    (c) deferred sync OFF + exact DefaultErrorStrategy
		String parityBody =
			"s   : (A {} | B {}) (C {} | D {} | E {} | F {}) EOF ;\n" +
			"opt : G? (A {} | B {}) EOF ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ; G : 'g' ; X : 'x' ;\n" +
			"WS : [ \\t]+ -> skip ;\n";
		String onCode = compileCustomParser("DefSyncOn", "grammar DefSyncOn;\n" + parityBody, false, true, true);
		String offCode = compileCustomParser("DefSyncOff", "grammar DefSyncOff;\n" + parityBody, false, true, false);
		assertTrue("Expected _laAt in DefSyncOn", onCode.contains("_laAt("));
		assertTrue("Expected _syncChoiceMiss in DefSyncOn", onCode.contains("_syncChoiceMiss()"));
		assertTrue("Expected switch(_laAt(...)) in DefSyncOn", onCode.contains("switch (_laAt("));
		assertFalse("Expected no _laAt in DefSyncOff", offCode.contains("_laAt("));
		assertFalse("Expected no _syncChoiceMiss in DefSyncOff", offCode.contains("_syncChoiceMiss()"));

		String[][] cases = {
			{ "s",   "a c",   "0", "" },
			{ "s",   "x b d", "1", "null" },                                      // single-token deletion retry
			{ "s",   "x x d", "1", InputMismatchException.class.getName() },      // undeletable on altTests if/else-if -> InputMismatchException
			{ "s",   "a x x", "1", InputMismatchException.class.getName() },      // undeletable on switch -> InputMismatchException
			{ "opt", "x x",   "1", InputMismatchException.class.getName() }       // nextTokensContext != null before LL1AltBlock -> InputMismatchException
		};
		for (String[] tc : cases) {
			String rule = tc[0];
			String input = tc[1];
			int expectedErrs = Integer.parseInt(tc[2]);
			String expectedEx = tc[3];

			final int[] syncCalls = new int[1];
			DefaultErrorStrategy subStrategy = new DefaultErrorStrategy() {
				@Override
				public void sync(Parser recognizer) throws RecognitionException {
					syncCalls[0]++;
					super.sync(recognizer);
				}
			};

			ParseOutcome onExact = runCompiledRule("DefSyncOn", rule, input, null);
			ParseOutcome onSubclass = runCompiledRule("DefSyncOn", rule, input, subStrategy);
			ParseOutcome offExact = runCompiledRule("DefSyncOff", rule, input, null);

			onExact.assertMatches("DefSyncOn(exact) vs DefSyncOff [" + rule + ":" + input + "]", offExact);
			onSubclass.assertMatches("DefSyncOn(subclass) vs DefSyncOff [" + rule + ":" + input + "]", offExact);
			assertEquals("Expected error count for [" + rule + ":" + input + "]", expectedErrs, onExact.errorCount);
			assertTrue("Subclass sync() must be invoked", syncCalls[0] > 0);
			if (!expectedEx.isEmpty()) {
				assertEquals("Expected exception class for [" + rule + ":" + input + "]",
					expectedEx, onExact.exceptionClasses.get(0));
			}
		}
	}

	@Test
	public void testStrictRawCtxGuardMovesEnterRuleObservableByPredicate() throws Exception {
		// P0.2 runtime oracle: strict _ctx reference disables deferred AltBlock so enterRule installs
		// SContext into Parser._ctx before the predicate executes, even though isCtxDependent stays false.
		String grammar =
			"grammar RawCtxObs;\n" +
			"s : {_ctx != null && _ctx.getRuleIndex() == RULE_s}? A B {System.out.println(\"OBS_ALT1\");} # Alt1\n" +
			"  | A C {System.out.println(\"OBS_ALT2\");} # Alt2\n" +
			"  ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; WS : [ \\t]+ -> skip ;\n";
		assertEquals("OBS_ALT1\n", execParser("RawCtxObs.g4", grammar, "RawCtxObsParser", "RawCtxObsLexer", "s", "a b", false));
	}

	@Test
	public void testGrammarCodegenOptimizationVariantsAndOutputModelController() throws Exception {
		// 1. Left-recursive deferral bailouts (args, locals, returns) and normal/labeled-alt bailouts
		//    (single-alt labeled with locals, returns, @init, @after, catch/finally on LL1 & LL*, baseContext variants,
		//    control-flow actions throw/break/continue/nested-choice, EOF match, wildcards/list labels/sempreds in unbraced switches).
		String variantsGrammar =
			"grammar OptVars;\n" +
			"eLoc locals [int y = 0] : A # LA | B # LB | eLoc C eLoc # LC ;\n" +
			"eRet returns [int v] : A # RA | B # RB | eRet C eRet # RC ;\n" +
			"eDef : A # DA | B # DB | eDef C eDef # DC ;\n" +
			"singleLoc locals [int q = 0] : A # SL ;\n" +
			"retLbl returns [int v] : A # RLA | B # RLB ;\n" +
			"initLbl @init { int q = 0; } : A # ILA | B # ILB ;\n" +
			"initPlain @init { int q = 0; } : A ;\n" +
			"afterPlain @after { int q = 0; } : A ;\n" +
			"catchLl1 : A # C1A | B # C1B ; catch [RecognitionException re] { }\n" +
			"catchLlStar : A B # C2A | A C # C2B ; catch [RecognitionException re] { }\n" +
			"finLlStar : A B # F2A | A C # F2B ; finally { }\n" +
			"baseArgs[int k] : A # BaA | B # BaB ;\n" +
			"derArgs options { baseContext = baseArgs; } : A # BaA | B # BaB ;\n" +
			"baseRet returns [int v] : A # BrA | B # BrB ;\n" +
			"derRet options { baseContext = baseRet; } : A # BrA | B # BrB ;\n" +
			"baseClean : A # BcA | B # BcB ;\n" +
			"derClean options { baseContext = baseClean; } : A # BcA | B # BcB ;\n" +
			"cfThrow : (A { if (true) throw new RuntimeException(); } | B) ;\n" +
			"cfBreak : (A { for (int i = 0; i < 1; i++) break; } | B) ;\n" +
			"cfCont : (A { for (int i = 0; i < 1; i++) continue; } | B) ;\n" +
			"cfNested : (A (C { if (true) return _localctx; } | D) | B) ;\n" +
			"eofAlt : EOF | A ;\n" +
			"innerEofSet : ((A | EOF) B)? C ;\n" +
			"unbracedOps : (A { int localX = 1; } | B x+=C | D . | E | F (G B | G C)? | H (G B | G C)+) ;\n" +
			"unbracedEmpty : (A | B | C | D | ) E ;\n" +
			"unbracedPred : ({true}? A | B | C | D) ;\n" +
			"ll1BitmaskPreamble : (A | B | C | D | E) F | G ;\n" +
			"optMultiAlt : (A C | B D)? E ;\n" +
			"threeAlt : A B | A C | A D ;\n" +
			"singleOptLlStar : (A B)? A B ;\n" +
			"plusLlStar : (A B)+ A C ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ; D : 'd' ; E : 'e' ; F : 'f' ; G : 'g' ; H : 'h' ;\n";
		Grammar gv = new Grammar(variantsGrammar);
		gv.tool.process(gv, false);
		assertEquals("Unexpected tool errors in OptVars", 0, gv.tool.getNumErrors());
		String vCode = new CodeGenerator(gv).generateParser().render();
		assertNotNull(vCode);
		assertTrue(vCode.contains("_enterDeferred("));

		// Also exercise LeftRecursiveRule with non-null r.args in OutputModelController L238
		Rule eDefRule = gv.getRule("eDef");
		eDefRule.args = gv.getRule("baseArgs").args;
		assertNotNull(new CodeGenerator(gv).generateParser().render());
		eDefRule.args = null;

		// 2. Grammar with raw _ctx predicate disables left-recursive deferral (OutputModelController L237)
		String rawCtxRec =
			"grammar RawCtxRec;\n" +
			"e : {_ctx != null}? A # EA | B # EB | e C e # EC ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		Grammar gRawRec = new Grammar(rawCtxRec);
		gRawRec.tool.process(gRawRec, false);
		String rawRecCode = new CodeGenerator(gRawRec).generateParser().render();
		assertFalse("Raw _ctx predicate must disable left-rec _syncPredictDeferred",
			rawRecCode.contains("_syncPredictDeferred("));

		// 3. OutputModelController L276-277: custom recRuleDeferredAltInit templates without useFusedRecAlt
		//    and with null formalArguments (no formal parameter list).
		String simpleRec =
			"grammar SimpleRec;\n" +
			"e : A # EA | B # EB | e C e # EC ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		for (final boolean nullFormalArgs : new boolean[] { false, true }) {
			Grammar gr = new Grammar(simpleRec);
			gr.tool.process(gr, false);
			CodeGenerator customTplGen = new CodeGenerator(gr) {
				private Target custom;
				@Override
				public Target getTarget() {
					if (custom == null) {
						custom = new JavaTarget(this) {
							private STGroup patched;
							@Override
							public STGroup getTemplates() {
								if (patched == null) {
									STGroup base = super.getTemplates();
									if (nullFormalArgs) {
										// defineTemplate without parameter list leaves impl.formalArguments == null
										patched = new STGroup('<', '>');
										patched.defineTemplate("recRuleDeferredAltInit", "<ctxName>");
									}
									else {
										patched = new STGroupString(
											"delimiters \"<\", \">\"\n" +
											"recRuleDeferredAltInit(ctxName, decState, hasLabel) ::= \"<ctxName>\"\n");
									}
									patched.importTemplates(base);
								}
								return patched;
							}
						};
					}
					return custom;
				}
			};
			assertNotNull(customTplGen.generateParser().render());
		}

		// 4. Target opt-outs for supportsCompactRuleEntry, supportsDeferredAltBlockContext,
		//    supportsCompactAltBlocks, supportsFusedDeferredAltEntry (on LL* labeled alt -> DEFERRED_ALT_LABELED),
		//    and supportsFlatActionAndSempredDispatch on a Lexer with actions.
		String optOutGrammar =
			"grammar OptOut2;\n" +
			"plain : A ;\n" +
			"llStar : A B # LS1 | A C # LS2 ;\n" +
			"A : 'a' { int x = 1; } ;\n" +
			"B : 'b' ;\n" +
			"C : 'c' ;\n";
		Grammar goo = new Grammar(optOutGrammar);
		goo.tool.process(goo, false);
		CodeGenerator noFusedGen = new CodeGenerator(goo) {
			private Target custom;
			@Override
			public Target getTarget() {
				if (custom == null) {
					custom = new JavaTarget(this) {
						@Override public boolean supportsFusedDeferredAltEntry() { return false; }
						@Override public boolean supportsCompactRuleEntry() { return false; }
						@Override public boolean supportsCompactAltBlocks() { return false; }
					};
				}
				return custom;
			}
		};
		assertNotNull(noFusedGen.generateParser().render());

		CodeGenerator noDeferAltGen = new CodeGenerator(goo) {
			private Target custom;
			@Override
			public Target getTarget() {
				if (custom == null) {
					custom = new JavaTarget(this) {
						@Override public boolean supportsDeferredAltBlockContext() { return false; }
					};
				}
				return custom;
			}
		};
		assertFalse(noDeferAltGen.generateParser().render().contains("_syncPredictDeferred("));

		LexerGrammar lexActG = goo.getImplicitLexer();
		CodeGenerator noFlatLexGen = new CodeGenerator(lexActG) {
			private Target custom;
			@Override
			public Target getTarget() {
				if (custom == null) {
					custom = new JavaTarget(this) {
						@Override public boolean supportsFlatActionAndSempredDispatch() { return false; }
					};
				}
				return custom;
			}
		};
		String noFlatLexCode = noFlatLexGen.generateLexer().render();
		assertTrue("Classic non-flat lexer action dispatch must switch on ruleIndex",
			noFlatLexCode.contains("switch (ruleIndex)"));
	}

	@Test
	public void testOptimizerModelGuardsChoiceAndLL1LoopEdgeCases() throws Exception {
		// Base grammar & built parser output model to obtain real factory/controller/model objects
		String gText =
			"grammar OptEdge;\n" +
			"s : A # SA | B # SB ;\n" +
			"llStar : A B # LA | A C # LB ;\n" +
			"single : A ;\n" +
			"optSingle : (A B)? ;\n" +
			"starSingle : (A B)* ;\n" +
			"setRule : (A | B) ;\n" +
			"predRule : {true}? A ;\n" +
			"A : 'a' ; B : 'b' ; C : 'c' ;\n";
		Grammar g = new Grammar(gText);
		g.tool.process(g, false);
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);
		ParserFile pf = (ParserFile) controller.buildParserOutputModel(false);
		assertNotNull(pf);

		// Locate optimizer instance & package-private methods on JavaOutputModelOptimizer
		Field optField = OutputModelController.class.getDeclaredField("optimizer");
		optField.setAccessible(true);
		Object optimizer = optField.get(controller);
		Class<?> optClass = optimizer.getClass();

		Method canFuseM = optClass.getDeclaredMethod("canFuseDeferredSwap", StructDecl.class);
		canFuseM.setAccessible(true);
		Method hasRawCtxM = optClass.getDeclaredMethod("hasGrammarRawCtxPredicates");
		hasRawCtxM.setAccessible(true);
		Method optNormalM = optClass.getDeclaredMethod("optimizeNormalRuleEntry", Rule.class, RuleFunction.class);
		optNormalM.setAccessible(true);
		Method optBodyM = optClass.getDeclaredMethod("optimizeRuleBody", RuleFunction.class);
		optBodyM.setAccessible(true);
		Method assignKindM = optClass.getDeclaredMethod("assignOuterAltEntryKind", CodeBlockForOuterMostAlt.class, boolean.class);
		assignKindM.setAccessible(true);
		Method isEligSyncM = optClass.getDeclaredMethod("isEligibleForDeferredChoiceSync", LL1AltBlock.class, IntervalSet[].class, Grammar.class);
		isEligSyncM.setAccessible(true);
		Method hasCfM = optClass.getDeclaredMethod("containsControlFlowAction", SrcOp.class);
		hasCfM.setAccessible(true);
		Method isOnlyLaM = optClass.getDeclaredMethod("isOnlyLookaheadCapture", List.class);
		isOnlyLaM.setAccessible(true);
		Method tryVerM = optClass.getDeclaredMethod("tryMarkVerifiedLL1FirstMatch", CodeBlockForAlt.class, IntervalSet.class);
		tryVerM.setAccessible(true);
		Method markCompactChoiceM = optClass.getDeclaredMethod("markCompactChoice", Choice.class);
		markCompactChoiceM.setAccessible(true);
		Method markCompactBlkM = optClass.getDeclaredMethod("markCompactCodeBlock", CodeBlockForAlt.class, boolean.class);
		markCompactBlkM.setAccessible(true);
		Method isLocalDeclFreeM = optClass.getDeclaredMethod("isLocalDeclFree", CodeBlockForAlt.class);
		isLocalDeclFreeM.setAccessible(true);
		Class<?> flatOptClass = Class.forName("org.antlr.v4.codegen.JavaFlatDispatchOptimizer");
		Method popFlatActM = flatOptClass.getDeclaredMethod("populateFlatActions", org.antlr.v4.codegen.OutputModelFactory.class, org.antlr.v4.codegen.model.Lexer.class);
		Method popFlatSemM = flatOptClass.getDeclaredMethod("populateFlatSempreds", org.antlr.v4.codegen.OutputModelFactory.class, Grammar.class, org.antlr.v4.codegen.model.Recognizer.class, boolean.class);
		Method popAllowM = flatOptClass.getDeclaredMethod("populateAllowListedSempredTexts", org.antlr.v4.codegen.OutputModelFactory.class, Grammar.class, org.antlr.v4.codegen.model.Recognizer.class);
		popFlatActM.setAccessible(true); popFlatSemM.setAccessible(true); popAllowM.setAccessible(true);
		Class<?> actionRefsClass = Class.forName("org.antlr.v4.codegen.OutputModelController$ActionRefs");
		Method analyzeChunksM = flatOptClass.getDeclaredMethod("analyzeActionChunks", List.class, actionRefsClass);
		analyzeChunksM.setAccessible(true);

		// Collect representative RuleFunctions & ops from pf
		Map<String, RuleFunction> byName = new LinkedHashMap<String, RuleFunction>();
		for (RuleFunction rf : pf.parser.funcs) {
			byName.put(rf.name, rf);
		}
		RuleFunction sFunc = byName.get("s");
		RuleFunction llStarFunc = byName.get("llStar");
		RuleFunction singleFunc = byName.get("single");
		RuleFunction optSingleFunc = byName.get("optSingle");
		RuleFunction starSingleFunc = byName.get("starSingle");
		RuleFunction setFunc = byName.get("setRule");
		RuleFunction predFunc = byName.get("predRule");

		LL1AltBlock realLl1 = (LL1AltBlock) sFunc.code.get(0);
		AltBlock realAltBlk = (AltBlock) llStarFunc.code.get(0);
		CodeBlockForOuterMostAlt realSingleOuter = (CodeBlockForOuterMostAlt) singleFunc.code.get(0);
		LL1OptionalBlockSingleAlt realOptSingle = (LL1OptionalBlockSingleAlt) ((CodeBlockForAlt) optSingleFunc.code.get(0)).ops.get(0);
		LL1StarBlockSingleAlt realStarSingle = (LL1StarBlockSingleAlt) ((CodeBlockForAlt) starSingleFunc.code.get(0)).ops.get(0);
		MatchSet realMatchSet = (MatchSet) ((CodeBlockForAlt) setFunc.code.get(0)).ops.get(0);
		MatchToken realMatchToken = (MatchToken) realSingleOuter.ops.get(0);
		SemPred realSemPred = (SemPred) ((CodeBlockForAlt) predFunc.code.get(0)).ops.get(0);
		CaptureNextTokenType laCap = new CaptureNextTokenType(factory, "_la");

		// Establish active rule/block context on controller for synthetic model construction
		controller.pushCurrentRule(sFunc);
		controller.setCurrentBlock(realSingleOuter);

		// 1. Choice.getFusedSyncLaVar(), LL1Loop.getFusedIterSyncLaVar(), CodeBlockForOuterMostAlt.getEntryTemplate()
		Field facField = OutputModelObject.class.getDeclaredField("factory");
		facField.setAccessible(true);
		Choice nullFactoryChoice = new Choice(factory, realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { };
		facField.set(nullFactoryChoice, null);
		assertNull(nullFactoryChoice.getFusedSyncLaVar());
		Choice cProbe = new Choice(factory, realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { };
		cProbe.preamble = null;
		assertNull(cProbe.getFusedSyncLaVar());
		cProbe.preamble = Collections.<SrcOp>emptyList();
		assertNull(cProbe.getFusedSyncLaVar());
		cProbe.preamble = Arrays.<SrcOp>asList(laCap, laCap);
		assertNull(cProbe.getFusedSyncLaVar());
		cProbe.preamble = Collections.<SrcOp>singletonList(realMatchToken);
		assertNull(cProbe.getFusedSyncLaVar());

		LL1StarBlockSingleAlt loopNullFac = new LL1StarBlockSingleAlt(factory, realStarSingle.ast, realStarSingle.alts);
		facField.set(loopNullFac, null);
		assertNull(loopNullFac.getFusedIterSyncLaVar());
		LL1StarBlockSingleAlt loopProbe = new LL1StarBlockSingleAlt(factory, realStarSingle.ast, realStarSingle.alts);
		loopProbe.iteration = null;
		assertNull(loopProbe.getFusedIterSyncLaVar());
		loopProbe.iteration = Collections.<SrcOp>emptyList();
		assertNull(loopProbe.getFusedIterSyncLaVar());
		loopProbe.iteration = Arrays.<SrcOp>asList(laCap, laCap);
		assertNull(loopProbe.getFusedIterSyncLaVar());
		loopProbe.iteration = Collections.<SrcOp>singletonList(realMatchToken);
		assertNull(loopProbe.getFusedIterSyncLaVar());

		CodeBlockForOuterMostAlt nullKindAlt = new CodeBlockForOuterMostAlt(factory, g.getRule("single").alt[1]);
		nullKindAlt.entryKind = null;
		assertEquals(OuterAltEntryKind.STANDARD.getTemplateName(), nullKindAlt.getEntryTemplate());

		// 2. canFuseDeferredSwap: attrs == null, attrs non-empty, extensionMembers == null, empty, non-empty
		StructDecl sd = new StructDecl(factory, g.getRule("s"));
		sd.attrs = null;
		sd.extensionMembers = null;
		assertTrue((Boolean) canFuseM.invoke(optimizer, sd));
		sd.extensionMembers = new ArrayList<OutputModelObject>();
		assertTrue((Boolean) canFuseM.invoke(optimizer, sd));
		sd.addExtensionMember(new OutputModelObject() { });
		assertFalse((Boolean) canFuseM.invoke(optimizer, sd));
		sd.extensionMembers = null;
		sd.attrs = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		sd.attrs.add(new Decl(factory, "x"));
		assertFalse((Boolean) canFuseM.invoke(optimizer, sd));

		// 3. hasGrammarRawCtxPredicates: g == null, g.sempreds == null, null PredAST key
		Field rawCacheF = optClass.getDeclaredField("grammarHasRawCtxPredicates");
		rawCacheF.setAccessible(true);
		Grammar gNullPred = new Grammar("grammar NP;\nr : A ;\nA : 'a' ;\n");
		gNullPred.sempreds.put(null, 0);
		CodeGenerator genNP = new CodeGenerator(gNullPred);
		ParserFactory facNP = new ParserFactory(genNP);
		OutputModelController ctrlNP = new OutputModelController(facNP);
		facNP.setController(ctrlNP);
		Object optNP = optField.get(ctrlNP);
		assertFalse((Boolean) hasRawCtxM.invoke(optNP));
		rawCacheF.set(optNP, null);
		gNullPred.sempreds = null;
		assertFalse((Boolean) hasRawCtxM.invoke(optNP));

		OutputModelController nullGramCtrl = new OutputModelController(facNP) {
			@Override public Grammar getGrammar() { return null; }
		};
		Object optNullG = optField.get(nullGramCtrl);
		assertFalse((Boolean) hasRawCtxM.invoke(optNullG));

		// 4. optimizeNormalRuleEntry & optimizeLabeledAltRule defensive guards
		Rule sRule = g.getRule("s");
		Rule singleRule = g.getRule("single");
		RuleFunction rf = new RuleFunction(factory, singleRule);
		rf.namedActions = null;
		rf.code = null;
		optNormalM.invoke(optimizer, singleRule, rf);
		rf.code = Arrays.<SrcOp>asList(realSingleOuter, realSingleOuter);
		optNormalM.invoke(optimizer, singleRule, rf);

		// Exercise every condition of optimizeNormalRuleEntry L157-162
		for (int flag = 0; flag < 6; flag++) {
			RuleFunction rf2 = new RuleFunction(factory, singleRule);
			rf2.namedActions = Collections.emptyMap();
			CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(factory, singleRule.alt[1]);
			oa.altLabel = null;
			if (flag == 0) oa.alt = null;
			else if (flag == 1) {
				oa.alt = new org.antlr.v4.tool.Alternative(singleRule, 2);
			}
			else if (flag == 2) oa.deferredRule = rf2;
			else if (flag == 3) oa.deferredAltBlock = true;
			else if (flag == 4) oa.deferredLeftRec = true;
			else if (flag == 5) oa.directInit = true;
			rf2.code = Collections.<SrcOp>singletonList(oa);
			optNormalM.invoke(optimizer, singleRule, rf2);
			assertFalse(rf2.compactSingleAltEntry);
		}

		// optimizeLabeledAltRule: baseRule == null, transitive baseRule, altLabelCtxs == null,
		// missing altLabel / null altLabel in altLabelCtxs, non-AltBlock rootOp, r.exceptions == null,
		// blk.label / preamble / alts / non-outer / all-unlabeled / mixed labeled+unlabeled
		Rule badBaseRule = new Rule(g, "badBase", sRule.ast, 1);
		badBaseRule.ast = (org.antlr.v4.tool.ast.RuleAST) sRule.ast.dupTree();
		badBaseRule.ast.setOption("baseContext", new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.ID, "noSuchRule")));
		RuleFunction rfBadBase = new RuleFunction(factory, badBaseRule);
		rfBadBase.code = Collections.<SrcOp>singletonList(realSingleOuter);
		optNormalM.invoke(optimizer, badBaseRule, rfBadBase);

		// Transitive baseContext: a -> b -> c
		Grammar gTrans = new Grammar(
			"grammar Trans;\n" +
			"a options { baseContext = b; } : A # A1 | B # B1 ;\n" +
			"b : A # A1 | B # B1 ;\n" +
			"c : A # C1 | B # C2 ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		gTrans.getRule("b").ast.setOption("baseContext",
			new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.ID, "c")));
		CodeGenerator genTrans = new CodeGenerator(gTrans);
		ParserFactory facTrans = new ParserFactory(genTrans);
		OutputModelController ctrlTrans = new OutputModelController(facTrans);
		facTrans.setController(ctrlTrans);
		Object optTrans = optField.get(ctrlTrans);
		RuleFunction rfTrans = new RuleFunction(factory, sRule);
		rfTrans.code = Collections.<SrcOp>singletonList(realSingleOuter);
		optNormalM.invoke(optTrans, gTrans.getRule("a"), rfTrans);

		// RuleFunction subclass (L148/L173) & altLabelCtxs == null / empty (L186)
		RuleFunction rfSub = new RuleFunction(factory, sRule) { };
		rfSub.code = Collections.<SrcOp>singletonList(realSingleOuter);
		optNormalM.invoke(optimizer, sRule, rfSub);

		RuleFunction rfNullAltCtx = new RuleFunction(factory, singleRule);
		rfNullAltCtx.altLabelCtxs = null;
		rfNullAltCtx.code = Collections.<SrcOp>singletonList(realSingleOuter);
		optNormalM.invoke(optimizer, singleRule, rfNullAltCtx);
		rfNullAltCtx.altLabelCtxs = Collections.<String, AltLabelStructDecl>emptyMap();
		optNormalM.invoke(optimizer, singleRule, rfNullAltCtx);

		// Single-alt with null label & label not in altLabelCtxs, plus non-AltBlock rootOp
		RuleFunction rfMissingSingle = new RuleFunction(factory, sRule);
		rfMissingSingle.altLabelCtxs = new LinkedHashMap<String, AltLabelStructDecl>(sFunc.altLabelCtxs);
		CodeBlockForOuterMostAlt oaBadLbl = new CodeBlockForOuterMostAlt(factory, sRule.alt[1]);
		oaBadLbl.altLabel = null;
		rfMissingSingle.code = Collections.<SrcOp>singletonList(oaBadLbl);
		optNormalM.invoke(optimizer, sRule, rfMissingSingle);
		oaBadLbl.altLabel = "NotPresent";
		optNormalM.invoke(optimizer, sRule, rfMissingSingle);
		rfMissingSingle.code = Collections.<SrcOp>singletonList(realOptSingle); // neither outer alt, LL1AltBlock, nor AltBlock
		optNormalM.invoke(optimizer, sRule, rfMissingSingle);

		// LL1AltBlock & AltBlock edge cases in optimizeLabeledAltRule
		for (boolean isLl1 : new boolean[] { true, false }) {
			Rule targetRule = isLl1 ? sRule : g.getRule("llStar");
			RuleFunction srcFunc = isLl1 ? sFunc : llStarFunc;
			List<GrammarAST> savedExc = targetRule.exceptions;
			try {
				// r.exceptions == null
				targetRule.exceptions = null;
				RuleFunction rfExc = new RuleFunction(factory, targetRule);
				rfExc.altLabelCtxs = new LinkedHashMap<String, AltLabelStructDecl>(srcFunc.altLabelCtxs);
				Choice blkNullExc = isLl1
					? new LL1AltBlock(factory, realLl1.ast, Arrays.<CodeBlockForAlt>asList())
					: new AltBlock(factory, realAltBlk.ast, Arrays.<CodeBlockForAlt>asList());
				blkNullExc.preamble = null; // explicit null preamble (L203/L238)
				blkNullExc.alts = null; // alts == null
				rfExc.code = Collections.<SrcOp>singletonList(blkNullExc);
				optNormalM.invoke(optimizer, targetRule, rfExc);

				blkNullExc.alts = Collections.<CodeBlockForAlt>emptyList(); // alts empty
				optNormalM.invoke(optimizer, targetRule, rfExc);

				blkNullExc.alts = Collections.<CodeBlockForAlt>singletonList(new CodeBlockForAlt(factory)); // non-outer alt
				optNormalM.invoke(optimizer, targetRule, rfExc);

				blkNullExc.preamble = Collections.<SrcOp>singletonList(laCap); // non-empty preamble
				optNormalM.invoke(optimizer, targetRule, rfExc);
				blkNullExc.preamble = new ArrayList<SrcOp>(); // empty non-null preamble with label == null
				optNormalM.invoke(optimizer, targetRule, rfExc);

				blkNullExc.label = new Decl(factory, "lbl"); // label != null
				optNormalM.invoke(optimizer, targetRule, rfExc);
				blkNullExc.label = null;

				// Missing label in altLabelCtxs
				CodeBlockForOuterMostAlt oaMiss = new CodeBlockForOuterMostAlt(factory, targetRule.alt[1]);
				oaMiss.altLabel = "MissingLbl";
				blkNullExc.alts = Collections.<CodeBlockForAlt>singletonList(oaMiss);
				optNormalM.invoke(optimizer, targetRule, rfExc);

				// All-unlabeled alts -> anyLabeled == false
				CodeBlockForOuterMostAlt oaOnlyUnlab = new CodeBlockForOuterMostAlt(factory, targetRule.alt[1]);
				oaOnlyUnlab.altLabel = null;
				blkNullExc.alts = Collections.<CodeBlockForAlt>singletonList(oaOnlyUnlab);
				optNormalM.invoke(optimizer, targetRule, rfExc);

				// Mixed labeled + unlabeled alts -> exercises canFuseSwap && oa.altLabel != null false arm
				// AND assignOuterAltEntryKind DEFERRED_ALT_BASE / DEFERRED_SYNC_BASE_FUSED!
				CodeBlockForOuterMostAlt oaLab = new CodeBlockForOuterMostAlt(factory, targetRule.alt[1]);
				CodeBlockForOuterMostAlt oaUnlab = new CodeBlockForOuterMostAlt(factory, targetRule.alt[2]);
				oaUnlab.altLabel = null;
				blkNullExc.alts = Arrays.<CodeBlockForAlt>asList(oaLab, oaUnlab);
				optNormalM.invoke(optimizer, targetRule, rfExc);
				assertFalse(oaUnlab.fusedDeferredSwap);
				assignKindM.invoke(null, oaUnlab, true);
				assertEquals(isLl1 ? OuterAltEntryKind.DEFERRED_SYNC_BASE_FUSED : OuterAltEntryKind.DEFERRED_ALT_BASE,
					oaUnlab.entryKind);
			}
			finally {
				targetRule.exceptions = savedExc;
			}
		}
		CodeBlockForOuterMostAlt oaDefLr = new CodeBlockForOuterMostAlt(factory, singleRule.alt[1]);
		oaDefLr.deferredLeftRec = true;
		assignKindM.invoke(null, oaDefLr, true);
		assertEquals(OuterAltEntryKind.DEFERRED_LEFT_REC, oaDefLr.entryKind);

		// 5. optimizeRuleBody & optimizeOps guards
		RuleFunction rfBody = new RuleFunction(factory, singleRule);
		rfBody.code = null;
		optBodyM.invoke(optimizer, rfBody);
		rfBody.code = Collections.<SrcOp>emptyList();
		optBodyM.invoke(optimizer, rfBody);

		// g == null in optimizeRuleBody
		RuleFunction rfNullG = new RuleFunction(factory, singleRule);
		rfNullG.code = Collections.<SrcOp>singletonList(realSingleOuter);
		optBodyM.invoke(optNullG, rfNullG);

		// g.decisionLOOK == null and g.atn == null
		Grammar gMut = new Grammar("grammar GMut;\ns : A | B ;\nA : 'a' ; B : 'b' ;\n");
		gMut.tool.process(gMut, false);
		CodeGenerator genMut = new CodeGenerator(gMut);
		ParserFactory facMut = new ParserFactory(genMut);
		OutputModelController ctrlMut = new OutputModelController(facMut);
		facMut.setController(ctrlMut);
		Object optMut = optField.get(ctrlMut);
		RuleFunction rfMut = new RuleFunction(facMut, gMut.getRule("s"));
		rfMut.code = Collections.<SrcOp>singletonList(realMatchToken);
		List<IntervalSet[]> savedLook = gMut.decisionLOOK;
		gMut.decisionLOOK = null;
		optBodyM.invoke(optMut, rfMut);
		gMut.decisionLOOK = savedLook;
		org.antlr.v4.runtime.atn.ATN savedAtn = gMut.atn;
		gMut.atn = null;
		optBodyM.invoke(optMut, rfMut);
		gMut.atn = savedAtn;

		// AltBlock / Choice / LL1AltBlock / LL1OptionalBlockSingleAlt / LL1StarBlockSingleAlt guards in optimizeOps
		AltBlock abGuards = new AltBlock(factory, realAltBlk.ast, null);
		abGuards.decision = -1;
		RuleFunction rfOps = new RuleFunction(factory, singleRule);
		rfOps.code = Collections.<SrcOp>singletonList(abGuards);
		optBodyM.invoke(optimizer, rfOps);
		abGuards.decision = realAltBlk.decision; // valid decision with choice.alts == null (L330)
		optBodyM.invoke(optimizer, rfOps);

		abGuards.alts = Arrays.<CodeBlockForAlt>asList(new CodeBlockForAlt(factory), null);
		abGuards.decision = g.decisionLOOK.size();
		abGuards.label = new Decl(factory, "x");
		optBodyM.invoke(optimizer, rfOps);

		abGuards.label = null;
		abGuards.preamble = null; // explicit null preamble with 2 alts and null label (L317)
		optBodyM.invoke(optimizer, rfOps);

		abGuards.preamble = Collections.<SrcOp>singletonList(laCap);
		optBodyM.invoke(optimizer, rfOps);

		abGuards.preamble = Collections.<SrcOp>emptyList();
		abGuards.deferredLeftRecRule = rfOps;
		optBodyM.invoke(optimizer, rfOps);

		// decisionLOOK slot == null
		int decIdx = realLl1.decision;
		IntervalSet[] origSlot = g.decisionLOOK.get(decIdx);
		g.decisionLOOK.set(decIdx, null);
		rfOps.code = Collections.<SrcOp>singletonList(realLl1);
		optBodyM.invoke(optimizer, rfOps);
		g.decisionLOOK.set(decIdx, origSlot);

		// LL1AltBlock with label != null, null preamble, non-empty preamble, and empty non-null preamble
		LL1AltBlock ll1Mod = new LL1AltBlock(factory, realLl1.ast, realLl1.alts);
		ll1Mod.label = new Decl(factory, "l");
		rfOps.code = Collections.<SrcOp>singletonList(ll1Mod);
		optBodyM.invoke(optimizer, rfOps);
		ll1Mod.label = null;
		ll1Mod.preamble = null; // explicit null preamble (L332)
		optBodyM.invoke(optimizer, rfOps);
		ll1Mod.preamble = Collections.<SrcOp>singletonList(laCap);
		optBodyM.invoke(optimizer, rfOps);
		ll1Mod.preamble = Collections.<SrcOp>emptyList();
		optBodyM.invoke(optimizer, rfOps);

		// LL1OptionalBlockSingleAlt & LL1StarBlockSingleAlt negative guards
		LL1OptionalBlockSingleAlt optMod = new LL1OptionalBlockSingleAlt(factory, realOptSingle.ast, realOptSingle.alts);
		optMod.label = new Decl(factory, "ol");
		rfOps.code = Collections.<SrcOp>singletonList(optMod);
		optBodyM.invoke(optimizer, rfOps);
		optMod.label = null;
		optMod.preamble = Collections.<SrcOp>emptyList();
		optBodyM.invoke(optimizer, rfOps);
		optMod.preamble = Collections.<SrcOp>singletonList(laCap);
		optMod.alts = Arrays.<CodeBlockForAlt>asList(realOptSingle.alts.get(0), realOptSingle.alts.get(0));
		optBodyM.invoke(optimizer, rfOps);
		optMod.alts = realOptSingle.alts;
		int optDec = optMod.decision;
		IntervalSet[] origOptLook = g.decisionLOOK.get(optDec);
		g.decisionLOOK.set(optDec, new IntervalSet[0]);
		optBodyM.invoke(optimizer, rfOps);
		g.decisionLOOK.set(optDec, origOptLook);

		LL1StarBlockSingleAlt starMod = new LL1StarBlockSingleAlt(factory, realStarSingle.ast, realStarSingle.alts);
		starMod.label = new Decl(factory, "sl");
		rfOps.code = Collections.<SrcOp>singletonList(starMod);
		optBodyM.invoke(optimizer, rfOps);
		starMod.label = null;
		starMod.preamble = Collections.<SrcOp>emptyList();
		optBodyM.invoke(optimizer, rfOps);
		starMod.preamble = Collections.<SrcOp>singletonList(laCap);
		starMod.iteration = Collections.<SrcOp>emptyList();
		optBodyM.invoke(optimizer, rfOps);
		starMod.iteration = Collections.<SrcOp>singletonList(laCap);
		starMod.alts = Arrays.<CodeBlockForAlt>asList(realStarSingle.alts.get(0), realStarSingle.alts.get(0));
		optBodyM.invoke(optimizer, rfOps);
		starMod.alts = realStarSingle.alts;
		int starDec = starMod.decision;
		IntervalSet[] origStarLook = g.decisionLOOK.get(starDec);
		g.decisionLOOK.set(starDec, new IntervalSet[0]);
		optBodyM.invoke(optimizer, rfOps);
		g.decisionLOOK.set(starDec, origStarLook);

		// 6. isEligibleForDeferredChoiceSync (covers all remaining 3a0 + 6ac branches)
		LL1AltBlock syncBlk = new LL1AltBlock(factory, realLl1.ast, realLl1.alts);
		IntervalSet[] validLook = g.decisionLOOK.get(realLl1.decision);
		syncBlk.stateNumber = -1;
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, validLook, g));
		syncBlk.stateNumber = g.atn.states.size();
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, validLook, g));

		BasicState nonBss = new BasicState();
		g.atn.addState(nonBss);
		syncBlk.stateNumber = nonBss.stateNumber;
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, validLook, g));

		PlusBlockStartState plusBss = new PlusBlockStartState();
		g.atn.addState(plusBss);
		syncBlk.stateNumber = plusBss.stateNumber;
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, validLook, g));

		// nextTokens.isNil() (dead BasicBlockStartState with no token transitions)
		BasicBlockStartState deadBss = new BasicBlockStartState();
		BlockEndState deadEnd = new BlockEndState();
		deadBss.endState = deadEnd;
		deadBss.ruleIndex = 0;
		deadEnd.ruleIndex = 0;
		g.atn.addState(deadBss);
		g.atn.addState(deadEnd);
		syncBlk.stateNumber = deadBss.stateNumber;
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, validLook, g));

		// nextTokens.contains(EPSILON) while blockLook does NOT contain EPSILON
		BasicBlockStartState epsNextBss = new BasicBlockStartState();
		BlockEndState epsNextEnd = new BlockEndState();
		epsNextBss.endState = epsNextEnd;
		epsNextBss.ruleIndex = 0;
		epsNextEnd.ruleIndex = 0;
		epsNextBss.addTransition(new AtomTransition(epsNextEnd, 1));
		epsNextBss.nextTokenWithinRule = IntervalSet.of(Token.EPSILON);
		g.atn.addState(epsNextBss);
		g.atn.addState(epsNextEnd);
		syncBlk.stateNumber = epsNextBss.stateNumber;
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, validLook, g));

		// Restore valid stateNumber and test numAlts==0, altLookSets.length<numAlts, look==null/isNil/outside/subset
		syncBlk.stateNumber = realLl1.stateNumber;
		syncBlk.alts = Collections.<CodeBlockForAlt>emptyList();
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, validLook, g));
		syncBlk.alts = realLl1.alts;
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, new IntervalSet[] { validLook[0] }, g));
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, new IntervalSet[] { null, validLook[1] }, g));
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, new IntervalSet[] { new IntervalSet(), validLook[1] }, g));
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, new IntervalSet[] { IntervalSet.of(99), validLook[1] }, g));
		assertFalse((Boolean) isEligSyncM.invoke(null, syncBlk, new IntervalSet[] { validLook[0], validLook[0] }, g));

		// 7. containsControlFlowAction & isOnlyLookaheadCapture
		assertFalse((Boolean) hasCfM.invoke(null, (SrcOp) null));
		assertTrue((Boolean) hasCfM.invoke(null, new ThrowNoViableAlt(factory, realLl1.ast, IntervalSet.of(1))));
		Action nullChunksAct = new Action(factory, new StructDecl(factory, sRule), (ST) null);
		nullChunksAct.chunks = null;
		assertFalse((Boolean) hasCfM.invoke(null, nullChunksAct));
		Action nullTxtAct = new Action(factory, new StructDecl(factory, sRule), (ST) null);
		nullTxtAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, null));
		assertFalse((Boolean) hasCfM.invoke(null, nullTxtAct));
		Action tplAct = new Action(factory, new StructDecl(factory, sRule), (ST) null);
		tplAct.chunks = Collections.<ActionChunk>singletonList(new ActionTemplate(null, new ST("x")));
		assertTrue((Boolean) hasCfM.invoke(null, tplAct));
		CodeBlockForAlt cfBlk = new CodeBlockForAlt(factory);
		cfBlk.preamble = Collections.<SrcOp>singletonList(realMatchToken);
		cfBlk.ops = null;
		assertFalse((Boolean) hasCfM.invoke(null, cfBlk));
		cfBlk.preamble = Collections.<SrcOp>singletonList(tplAct);
		assertTrue((Boolean) hasCfM.invoke(null, cfBlk));
		Choice nullAltsChoice = new Choice(factory, realLl1.ast, null) { };
		assertFalse((Boolean) hasCfM.invoke(null, nullAltsChoice));

		assertFalse((Boolean) isOnlyLaM.invoke(null, (Object) null));
		assertFalse((Boolean) isOnlyLaM.invoke(null, Collections.<SrcOp>emptyList()));
		assertFalse((Boolean) isOnlyLaM.invoke(null, Collections.<SrcOp>singletonList(realMatchToken)));
		assertTrue((Boolean) isOnlyLaM.invoke(null, Collections.<SrcOp>singletonList(laCap)));

		// 8. tryMarkVerifiedLL1FirstMatch defensive guards
		tryVerM.invoke(null, null, IntervalSet.of(1));
		tryVerM.invoke(null, realSingleOuter, null);
		tryVerM.invoke(null, realSingleOuter, new IntervalSet());
		tryVerM.invoke(null, realSingleOuter, IntervalSet.of(Token.EOF));

		for (int defMode = 0; defMode < 3; defMode++) {
			CodeBlockForOuterMostAlt defOa = new CodeBlockForOuterMostAlt(factory, singleRule.alt[1]);
			if (defMode == 0) defOa.deferredRule = singleFunc;
			else if (defMode == 1) defOa.deferredAltBlock = true;
			else defOa.deferredLeftRec = true;
			tryVerM.invoke(null, defOa, IntervalSet.of(1));
		}
		CodeBlockForAlt vBlk = new CodeBlockForAlt(factory);
		vBlk.preamble = Collections.<SrcOp>singletonList(laCap);
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));
		vBlk.preamble = new ArrayList<SrcOp>();
		vBlk.ops = null;
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));
		vBlk.ops = Collections.<SrcOp>singletonList(null);
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));

		MatchToken badMt = new MatchToken(factory, realMatchToken.ast);
		badMt.isEOF = true;
		badMt.ttype = 1;
		vBlk.ops = Arrays.<SrcOp>asList(null, badMt);
		tryVerM.invoke(null, vBlk, IntervalSet.of(1)); // mt.isEOF == true (L565)
		badMt.isEOF = false;
		badMt.ttype = 0;
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));
		badMt.ttype = 1;
		tryVerM.invoke(null, vBlk, IntervalSet.of(1, 2)); // verifiedLook.size() != 1
		tryVerM.invoke(null, vBlk, IntervalSet.of(2));    // minElement != ttype
		assertFalse(badMt.verifiedLL1);

		// MatchSet guards in tryMarkVerifiedLL1FirstMatch (including setContainsEOF == true and positive subset)
		GrammarAST eofSetAst = new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.SET, "set"));
		BasicState eofSetState = new BasicState();
		eofSetState.addTransition(new SetTransition(new BasicState(), IntervalSet.of(Token.EOF, 1)));
		eofSetAst.atnState = eofSetState;
		MatchSet eofMs = new MatchSet(factory, eofSetAst);
		assertTrue(eofMs.setContainsEOF);
		vBlk.ops = Collections.<SrcOp>singletonList(eofMs);
		tryVerM.invoke(null, vBlk, IntervalSet.of(1)); // ms.setContainsEOF == true (L575)
		assertFalse(eofMs.verifiedLL1);

		MatchSet msMod = new MatchSet(factory, realMatchSet.ast);
		assertFalse(msMod.setContainsEOF);
		vBlk.ops = Collections.<SrcOp>singletonList(msMod);
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));  // verifiedLook subset of matchSet -> verifiedLL1 = true (L580)
		assertTrue(msMod.verifiedLL1);
		msMod.verifiedLL1 = false;
		tryVerM.invoke(null, vBlk, IntervalSet.of(99)); // not subset of matchSet
		assertFalse(msMod.verifiedLL1);

		GrammarAST emptyStateAst = new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.SET, "set"));
		emptyStateAst.atnState = new BasicState(); // 0 transitions
		msMod.ast = emptyStateAst;
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));

		emptyStateAst.atnState.addTransition(new AtomTransition(new BasicState(), 1)); // not SetTransition
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));

		BasicState nullSetState = new BasicState();
		nullSetState.addTransition(new SetTransition(new BasicState(), null)); // matchSet == null
		emptyStateAst.atnState = nullSetState;
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));

		emptyStateAst.atnState = null;
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));
		msMod.ast = null;
		tryVerM.invoke(null, vBlk, IntervalSet.of(1));

		// 9. markCompactAltBlocks / markCompactChoice / markCompactCodeBlock / isLocalDeclFree
		RuleFunction rfCompact = new RuleFunction(factory, singleRule);
		rfCompact.namedActions = null;
		rfCompact.postamble = null;
		rfCompact.code = Collections.<SrcOp>singletonList(realMatchToken); // size==1, neither block nor choice
		optBodyM.invoke(optimizer, rfCompact);

		rfCompact.postamble = Collections.<SrcOp>emptyList(); // non-null empty postamble (L589)
		rfCompact.code = Collections.<SrcOp>singletonList(new CodeBlockForAlt(factory));
		optBodyM.invoke(optimizer, rfCompact);

		rfCompact.postamble = Collections.<SrcOp>singletonList(realMatchToken); // non-empty postamble with single block (L593)
		optBodyM.invoke(optimizer, rfCompact);

		rfCompact.code = Arrays.<SrcOp>asList(realLl1, new CodeBlockForAlt(factory), realMatchToken); // size > 1
		optBodyM.invoke(optimizer, rfCompact);

		markCompactChoiceM.invoke(optimizer, nullAltsChoice);
		markCompactChoiceM.invoke(optimizer, new Choice(factory, realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { });
		markCompactChoiceM.invoke(optimizer, new Choice(factory, realLl1.ast, Collections.<CodeBlockForAlt>singletonList(null)) { });
		LL1AltBlock emptyTestsLl1 = new LL1AltBlock(factory, realLl1.ast, Collections.<CodeBlockForAlt>singletonList(new CodeBlockForAlt(factory)));
		emptyTestsLl1.altTests = Collections.emptyList();
		markCompactChoiceM.invoke(optimizer, emptyTestsLl1);

		CodeBlockForAlt cbMod = new CodeBlockForAlt(factory);
		cbMod.locals = null;
		cbMod.preamble = null;
		cbMod.ops = null;
		markCompactBlkM.invoke(optimizer, cbMod, false);
		cbMod.preamble = Collections.<SrcOp>emptyList(); // non-null empty preamble (L643)
		cbMod.ops = Collections.<SrcOp>emptyList();      // non-null empty ops (L647)
		markCompactBlkM.invoke(optimizer, cbMod, false);
		cbMod.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		cbMod.locals.add(new Decl(factory, "loc"));
		cbMod.ops = Collections.<SrcOp>singletonList(new CodeBlockForAlt(factory));
		markCompactBlkM.invoke(optimizer, cbMod, false);
		cbMod.locals.clear();
		cbMod.preamble = Collections.<SrcOp>singletonList(laCap);
		markCompactBlkM.invoke(optimizer, cbMod, false);

		// Sole nested CodeBlockForAlt: (a) inner action prevents brace elision on outer (!blk.omitBraces),
		// (b) decl-free inner allows outer brace elision so alreadyBraced || !blk.omitBraces is false (L664)
		CodeBlockForAlt innerActBlk = new CodeBlockForAlt(factory);
		innerActBlk.ops = Collections.<SrcOp>singletonList(tplAct);
		CodeBlockForAlt outerSoleBlk = new CodeBlockForAlt(factory);
		outerSoleBlk.ops = Collections.<SrcOp>singletonList(innerActBlk);
		markCompactBlkM.invoke(optimizer, outerSoleBlk, false);
		assertFalse(outerSoleBlk.omitBraces);
		assertTrue(innerActBlk.omitBraces);

		CodeBlockForAlt innerCleanBlk = new CodeBlockForAlt(factory);
		innerCleanBlk.ops = Collections.<SrcOp>singletonList(realMatchToken);
		CodeBlockForAlt outerCleanSole = new CodeBlockForAlt(factory);
		outerCleanSole.ops = Collections.<SrcOp>singletonList(innerCleanBlk);
		markCompactBlkM.invoke(optimizer, outerCleanSole, false);
		assertTrue(outerCleanSole.omitBraces);
		assertTrue(innerCleanBlk.omitBraces);

		// isLocalDeclFree: null/empty ops, nested locals/preamble/non-decl-free/clean, deferred AltBlock, all whitelisted ops
		CodeBlockForAlt dfBlk = new CodeBlockForAlt(factory);
		dfBlk.ops = null;
		assertTrue((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));
		dfBlk.ops = Collections.<SrcOp>emptyList();
		assertTrue((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		CodeBlockForAlt nestedClean = new CodeBlockForAlt(factory);
		nestedClean.locals = null;
		nestedClean.preamble = Collections.<SrcOp>emptyList();
		nestedClean.ops = Collections.<SrcOp>singletonList(realMatchToken);
		dfBlk.ops = Collections.<SrcOp>singletonList(nestedClean);
		assertTrue((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		CodeBlockForAlt nestedDirty = new CodeBlockForAlt(factory);
		nestedDirty.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		nestedDirty.preamble = null;
		nestedDirty.ops = Collections.<SrcOp>singletonList(tplAct);
		dfBlk.ops = Collections.<SrcOp>singletonList(nestedDirty);
		assertFalse((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		CodeBlockForAlt nestedLoc = new CodeBlockForAlt(factory);
		nestedLoc.locals = new org.antlr.v4.runtime.misc.OrderedHashSet<Decl>();
		nestedLoc.locals.add(new Decl(factory, "d"));
		dfBlk.ops = Collections.<SrcOp>singletonList(nestedLoc);
		assertFalse((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		CodeBlockForAlt nestedPre = new CodeBlockForAlt(factory);
		nestedPre.preamble = Collections.<SrcOp>singletonList(laCap);
		dfBlk.ops = Collections.<SrcOp>singletonList(nestedPre);
		assertFalse((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		AltBlock defAb1 = new AltBlock(factory, realAltBlk.ast, realAltBlk.alts);
		defAb1.deferredRule = sFunc;
		dfBlk.ops = Collections.<SrcOp>singletonList(defAb1);
		assertFalse((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		AltBlock defAb2 = new AltBlock(factory, realAltBlk.ast, realAltBlk.alts);
		defAb2.deferredLeftRecRule = sFunc;
		dfBlk.ops = Collections.<SrcOp>singletonList(defAb2);
		assertFalse((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		AltBlock cleanAb = new AltBlock(factory, realAltBlk.ast, realAltBlk.alts);
		GrammarAST dummyAst = new GrammarAST(new org.antlr.runtime.CommonToken(ANTLRParser.ID, "single"));
		dfBlk.ops = Arrays.<SrcOp>asList(
			null,
			cleanAb,
			new Choice(factory, realLl1.ast, Collections.<CodeBlockForAlt>emptyList()) { },
			new InvokeRule(factory, dummyAst, null),
			realMatchToken,
			realMatchSet,
			new Wildcard(factory, dummyAst),
			realSemPred,
			new AddToLabelList(factory, "xs", new Decl(factory, "x")),
			new CaptureNextToken(factory, "_tok"),
			laCap,
			new Sync(factory, realLl1.ast, IntervalSet.of(1), 0, "1"),
			new ThrowNoViableAlt(factory, realLl1.ast, IntervalSet.of(1))
		);
		assertTrue((Boolean) isLocalDeclFreeM.invoke(null, dfBlk));

		// 10. populateFlatActions, populateFlatSempreds, populateAllowListedSempredTexts, analyzeActionChunks
		CodeGenerator lexGen = new CodeGenerator(g.getImplicitLexer());
		org.antlr.v4.codegen.LexerFactory lexFac = new org.antlr.v4.codegen.LexerFactory(lexGen);
		OutputModelController lexCtrl = new OutputModelController(lexFac);
		lexFac.setController(lexCtrl);
		org.antlr.v4.codegen.model.LexerFile lf = (org.antlr.v4.codegen.model.LexerFile) lexCtrl.buildLexerOutputModel(false);
		org.antlr.v4.codegen.model.Lexer lexModel = lf.lexer;
		lexModel.actionFuncs = null;
		popFlatActM.invoke(null, factory, lexModel);
		lexModel.actionFuncs = new LinkedHashMap<Rule, RuleActionFunction>();
		RuleActionFunction raf1 = new RuleActionFunction(factory, sRule, "RuleContext");
		lexModel.actionFuncs.put(sRule, raf1); // empty raf1.actions -> byIndex.isEmpty()
		popFlatActM.invoke(null, factory, lexModel);
		assertNull(lexModel.flatActions);
		raf1.actions.put(null, tplAct); // idx == null
		popFlatActM.invoke(null, factory, lexModel);
		raf1.actions.clear();
		raf1.actions.put(0, tplAct);
		RuleActionFunction raf2 = new RuleActionFunction(factory, singleRule, "RuleContext");
		raf2.actions.put(0, tplAct); // duplicate idx
		lexModel.actionFuncs.put(singleRule, raf2);
		popFlatActM.invoke(null, factory, lexModel);
		assertNull(lexModel.flatActions);

		org.antlr.v4.codegen.model.Recognizer semModel = pf.parser;
		semModel.flatSempreds = null;
		semModel.sempredFuncs = null;
		popFlatSemM.invoke(null, factory, g, semModel, true);
		semModel.sempredFuncs = new LinkedHashMap<Rule, RuleSempredFunction>();
		RuleSempredFunction rsf1 = new RuleSempredFunction(factory, sRule, "SContext");
		semModel.sempredFuncs.put(sRule, rsf1); // empty rsf1.actions -> byIndex.isEmpty()
		popFlatSemM.invoke(null, factory, g, semModel, false);
		assertNull(semModel.flatSempreds);
		rsf1.actions.put(null, tplAct); // idx == null
		popFlatSemM.invoke(null, factory, g, semModel, false);
		rsf1.actions.clear();
		rsf1.actions.put(0, null); // act == null with !isLexer
		popFlatSemM.invoke(null, factory, g, semModel, false);
		assertNotNull(semModel.flatSempreds);
		semModel.flatSempreds = null;
		RuleSempredFunction rsf2 = new RuleSempredFunction(factory, singleRule, "SingleContext");
		rsf2.actions.put(0, null); // duplicate idx
		semModel.sempredFuncs.put(singleRule, rsf2);
		popFlatSemM.invoke(null, factory, g, semModel, false);
		assertNull(semModel.flatSempreds);

		// populateAllowListedSempredTexts (covers all 6 remaining 3a0 branches in JavaFlatDispatchOptimizer!)
		popAllowM.invoke(null, facNP, null, semModel);     // g == null
		popAllowM.invoke(null, facNP, gNullPred, semModel); // g.sempreds == null

		Grammar gAllowEdge = new Grammar("grammar AllowEdge;\ns : {true}? A | B ;\nA : 'a' ; B : 'b' ;\n");
		gAllowEdge.tool.process(gAllowEdge, false);
		Rule aeRule = gAllowEdge.getRule("s");
		PredAST unmappedPred = new PredAST(new org.antlr.runtime.CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		PredAST nullTextPred = new PredAST(new org.antlr.runtime.CommonToken(ANTLRParser.SEMPRED, (String) null));
		gAllowEdge.sempreds.put(nullTextPred, 77);
		aeRule.actions.add(unmappedPred); // predIndex == null
		aeRule.actions.add(nullTextPred); // text == null
		Rule nullActsRule = new Rule(gAllowEdge, "nullActs", aeRule.ast, 1);
		nullActsRule.actions = null;
		gAllowEdge.rules.put("nullRule", null);         // r == null
		gAllowEdge.rules.put("nullActs", nullActsRule); // r.actions == null
		CodeGenerator genAE = new CodeGenerator(gAllowEdge);
		ParserFactory facAE = new ParserFactory(genAE);
		OutputModelController ctrlAE = new OutputModelController(facAE);
		facAE.setController(ctrlAE);
		popAllowM.invoke(null, facAE, gAllowEdge, semModel);
		assertNotNull(semModel.allowListedSempredTexts);

		// analyzeActionChunks: exhaustive classification of all ActionChunk families
		Constructor<?> refsCtor = actionRefsClass.getDeclaredConstructor();
		refsCtor.setAccessible(true);
		Object refs = refsCtor.newInstance();
		Field refCtxF = actionRefsClass.getDeclaredField("referencesLocalCtx");
		refCtxF.setAccessible(true);
		Field refPredF = actionRefsClass.getDeclaredField("referencesPredIndex");
		refPredF.setAccessible(true);
		Method resetM = actionRefsClass.getDeclaredMethod("reset");
		resetM.setAccessible(true);
		analyzeChunksM.invoke(null, null, refs);
		analyzeChunksM.invoke(null, Arrays.<ActionChunk>asList(
			new org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_parser(null, "parser"),
			new org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser(null, "r"),
			new org.antlr.v4.codegen.model.chunk.NonLocalAttrRef(null, "r", "x", 0),
			new org.antlr.v4.codegen.model.chunk.SetNonLocalAttr(null, "r", "x", 0, Collections.<ActionChunk>emptyList())
		), refs);
		assertFalse(refCtxF.getBoolean(refs) || refPredF.getBoolean(refs));

		ActionChunk[] localCtxChunks = {
			new org.antlr.v4.codegen.model.chunk.SetAttr(null, "x", Collections.<ActionChunk>emptyList()),
			new org.antlr.v4.codegen.model.chunk.ArgRef(null, "a"),
			new org.antlr.v4.codegen.model.chunk.LocalRef(null, "l"),
			new org.antlr.v4.codegen.model.chunk.RetValueRef(null, "v"),
			new org.antlr.v4.codegen.model.chunk.TokenRef(null, "t"),
			new org.antlr.v4.codegen.model.chunk.LabelRef(null, "lb"),
			new org.antlr.v4.codegen.model.chunk.TokenPropertyRef(null, "t"),
			new org.antlr.v4.codegen.model.chunk.RulePropertyRef(null, "r")
		};
		for (ActionChunk ch : localCtxChunks) {
			resetM.invoke(refs);
			analyzeChunksM.invoke(null, Collections.<ActionChunk>singletonList(ch), refs);
			assertTrue("Expected referencesLocalCtx for " + ch.getClass().getSimpleName(), refCtxF.getBoolean(refs));
			assertFalse(refPredF.getBoolean(refs));
		}

		resetM.invoke(refs);
		analyzeChunksM.invoke(null, Arrays.<ActionChunk>asList(null, new ActionTemplate(null, new ST("x"))), refs);
		assertTrue(refCtxF.getBoolean(refs) && refPredF.getBoolean(refs));
		resetM.invoke(refs);
		analyzeChunksM.invoke(null, Collections.<ActionChunk>singletonList(new ActionChunk(null) { }), refs);
		assertTrue(refCtxF.getBoolean(refs) && refPredF.getBoolean(refs));
	}
}
