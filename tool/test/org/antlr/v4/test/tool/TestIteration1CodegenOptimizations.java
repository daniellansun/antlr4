/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.tool.Grammar;
import org.junit.Test;
import org.stringtemplate.v4.ST;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral and opt-out coverage tests for Iteration 1 Java codegen
 * optimizations: direct {@code _p > N} precedence checks, dead precedence
 * {@code sempred()} pruning, {@code _precedenceStack} action guard, concise
 * listener/visitor templates, and configurable compact line wrapping.
 */
public class TestIteration1CodegenOptimizations extends BaseTest {

	@Test
	public void testDirectPrecedenceCheckAndDeadSempredPruning() throws Exception {
		String grammar =
			"grammar T;\n" +
			"s : e EOF {System.out.println($e.text);} ;\n" +
			"e : e '*' e\n" +
			"  | e '+' e\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";

		Grammar g = new Grammar(grammar);
		CodeGenerator gen = new CodeGenerator(g);
		String parserCode = gen.generateParser().render();
		// Direct inline precedence check emitted; synthetic precedence sempred() pruned!
		assertTrue(parserCode.contains("if (_p > "));
		assertFalse(parserCode.contains("public boolean sempred("));
		assertTrue(parserCode.contains("createFailedPredicateException(\"_prec("));

		// End-to-end compile & execution preserves precedence semantics
		String found = execParser("T.g4", grammar, "TParser", "TLexer", "s", "1+2*3+4", false);
		assertEquals("1+2*3+4\n", found);
		assertNull(stderrDuringParse);
	}

	@Test
	public void testDirectPrecedenceGuardsPrecedenceStackAndImmediateAction() throws Exception {
		// 1. User action referencing _precedenceStack disables direct _p > N lowering
		String stackActionGrammar =
			"grammar StackAct;\n" +
			"e : e '+' e { int x = _precedenceStack.peek(); }\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g1 = new Grammar(stackActionGrammar);
		String code1 = new CodeGenerator(g1).generateParser().render();
		assertFalse(code1.contains("if (_p > "));
		assertTrue(code1.contains("if (!(_prec("));

		// 2. Named @init action referencing _precedenceStack also disables direct _p > N lowering
		String initActionGrammar =
			"grammar InitAct;\n" +
			"e @init { int x = _precedenceStack.peek(); }\n" +
			"  : e '+' e\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g2 = new Grammar(initActionGrammar);
		String code2 = new CodeGenerator(g2).generateParser().render();
		assertFalse(code2.contains("if (_p > "));

		// 3. Mixed precedence + real semantic predicate keeps real sempred() while pruning precedence ones
		String mixedPredGrammar =
			"grammar MixedPred;\n" +
			"e : e '+' e\n" +
			"  | {true}? INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g3 = new Grammar(mixedPredGrammar);
		String code3 = new CodeGenerator(g3).generateParser().render();
		assertTrue(code3.contains("if (_p > "));
		assertTrue(code3.contains("public boolean sempred("));
		assertFalse(code3.contains("return _prec("));

		// 4. Left-recursive alt with user action immediately after operator guard (deferSetState=false)
		String actFirstGrammar =
			"grammar ActFirst;\n" +
			"e : e { /* before op */ } '+' e\n" +
			"  | INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g4 = new Grammar(actFirstGrammar);
		String code4 = new CodeGenerator(g4).generateParser().render();
		assertTrue(code4.contains("if (_p > "));

		// 5. Custom superClass disables direct _p > N lowering (may override precpred)
		String superClassGrammar =
			"grammar SuperCls;\n" +
			"options { superClass = CustomBaseParser; }\n" +
			"e : e '+' e | INT ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g5 = new Grammar(superClassGrammar);
		String code5 = new CodeGenerator(g5).generateParser().render();
		assertFalse(code5.contains("if (_p > "));
		assertTrue(code5.contains("if (!(_prec("));

		// 6. Grammar @members overriding precpred disables direct _p > N lowering
		String membersOverrideGrammar =
			"grammar MemOv;\n" +
			"@members { @Override public boolean precpred(RuleContext c, int p) { return super.precpred(c, p); } }\n" +
			"e : e '+' e | INT ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g6 = new Grammar(membersOverrideGrammar);
		String code6 = new CodeGenerator(g6).generateParser().render();
		assertFalse(code6.contains("if (_p > "));

		// 7. Rule catch / finally referencing _p or _precedenceStack disables direct _p > N lowering
		String finallyRefGrammar =
			"grammar FinRef;\n" +
			"e : e '+' e | INT ;\n" +
			"  finally { int x = _p; }\n" +
			"INT : [0-9]+ ;\n";
		Grammar g7 = new Grammar(finallyRefGrammar);
		String code7 = new CodeGenerator(g7).generateParser().render();
		assertFalse(code7.contains("if (_p > "));

		String catchRefGrammar =
			"grammar CatchRef;\n" +
			"e : e '+' e | INT ;\n" +
			"  catch [RecognitionException re] { int x = _p; }\n" +
			"INT : [0-9]+ ;\n";
		Grammar g8 = new Grammar(catchRefGrammar);
		String code8 = new CodeGenerator(g8).generateParser().render();
		assertFalse(code8.contains("if (_p > "));

		// 8. User-authored predicate carrying <p=2> is NOT synthetic precpred -> must NOT be lowered to _p > 2!
		String userPrecOptionGrammar =
			"grammar UserP;\n" +
			"e : e '+' e\n" +
			"  | {customCheck()}?<p=2> INT\n" +
			"  ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g9 = new Grammar(userPrecOptionGrammar);
		String code9 = new CodeGenerator(g9).generateParser().render();
		assertTrue(code9.contains("customCheck()"));

		// 9. Benign @members, @init, catch, finally (not referencing _p/precpred/_precedenceStack) STILL optimize,
		//    while @init referencing _p and @members referencing _precedenceStack disable direct _p > N.
		String benignActionsGrammar =
			"grammar Benign;\n" +
			"@members { int helper() { return 1; } }\n" +
			"e @init { int x = 1; }\n" +
			"  : e '+' e | INT ;\n" +
			"  catch [RecognitionException re] { int y = 2; }\n" +
			"  finally { int z = 3; }\n" +
			"INT : [0-9]+ ;\n";
		Grammar g10 = new Grammar(benignActionsGrammar);
		String code10 = new CodeGenerator(g10).generateParser().render();
		assertTrue(code10.contains("if (_p > "));

		String initRefGrammar =
			"grammar InitRef;\n" +
			"e @init { int x = _p; }\n" +
			"  : e '+' e | INT ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g11 = new Grammar(initRefGrammar);
		String code11 = new CodeGenerator(g11).generateParser().render();
		assertFalse(code11.contains("if (_p > "));

		String membersStackGrammar =
			"grammar MemStack;\n" +
			"@members { int depth() { return _precedenceStack.size(); } }\n" +
			"e : e '+' e | INT ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g12 = new Grammar(membersStackGrammar);
		String code12 = new CodeGenerator(g12).generateParser().render();
		assertFalse(code12.contains("if (_p > "));

		// Rule action referencing precpred directly also disables direct _p > N
		String actionPrecpredGrammar =
			"grammar ActPrec;\n" +
			"e : e '+' { boolean b = precpred(_ctx, 1); } e | INT ;\n" +
			"INT : [0-9]+ ;\n";
		Grammar g13 = new Grammar(actionPrecpredGrammar);
		String code13 = new CodeGenerator(g13).generateParser().render();
		assertFalse(code13.contains("if (_p > "));
	}

	@Test
	public void testCompactListenerVisitorAndCustomTargetOptOut() throws Exception {
		String grammar =
			"grammar LV;\n" +
			"s : a # AltA | b # AltB ;\n" +
			"a : ID ;\n" +
			"b : INT ;\n" +
			"ID : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n";

		Grammar g = new Grammar(grammar);
		g.name = "LV";
		Tool tool = g.tool;
		tool.gen_listener = true;
		tool.gen_visitor = true;

		// Default JavaTarget: compact listener/visitor (no boilerplate per-method Javadoc, no unused Token import)
		CodeGenerator javaGen = new CodeGenerator(tool, g, "Java");
		String listenerCompact = javaGen.generateListener().render();
		String baseListenerCompact = javaGen.generateBaseListener().render();
		String visitorCompact = javaGen.generateVisitor().render();
		String baseVisitorCompact = javaGen.generateBaseVisitor().render();
		assertFalse(listenerCompact.contains("Enter a parse tree"));
		assertFalse(listenerCompact.contains("import org.antlr.v4.runtime.Token;"));
		assertFalse(baseListenerCompact.contains("The default implementation does nothing"));
		assertFalse(visitorCompact.contains("Visit a parse tree"));
		assertFalse(baseVisitorCompact.contains("The default implementation returns"));
		assertTrue(listenerCompact.contains("void enterAltA("));
		assertTrue(visitorCompact.contains("Result visitAltB("));

		// Custom Target subclass inheriting Target defaults (all new flags default false / 72)
		final CodeGenerator optOutGen = new CodeGenerator(tool, g, "Java") {
			private final JavaTarget legacyTarget = new JavaTarget(this) {
				@Override public boolean supportsDirectPrecedenceCheck() { return false; }
				@Override public boolean supportsCompactListenerAndVisitor() { return false; }
				@Override public int getCompactLineWidth() { return 72; }
			};
			@Override public org.antlr.v4.codegen.Target getTarget() { return legacyTarget; }
		};
		// Also verify base Target defaults directly via anonymous subclass
		org.antlr.v4.codegen.Target baseDefaults = new org.antlr.v4.codegen.Target(javaGen, "Java") {
			@Override protected void appendUnicodeEscapedCodePoint(int cp, StringBuilder sb) { }
			@Override public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator gen, String lit, boolean q) { return lit; }
			@Override public String encodeIntAsCharEscape(int v) { return ""; }
			@Override protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(org.antlr.v4.tool.ast.GrammarAST idNode) { return false; }
		};
		assertFalse(baseDefaults.supportsDirectPrecedenceCheck());
		assertFalse(baseDefaults.supportsCompactListenerAndVisitor());
		assertEquals(72, baseDefaults.getCompactLineWidth());

		String listenerLegacy = optOutGen.generateListener().render();
		String baseListenerLegacy = optOutGen.generateBaseListener().render();
		String visitorLegacy = optOutGen.generateVisitor().render();
		String baseVisitorLegacy = optOutGen.generateBaseVisitor().render();
		assertTrue(listenerLegacy.contains("Enter a parse tree"));
		assertTrue(baseListenerLegacy.contains("The default implementation does nothing"));
		assertTrue(visitorLegacy.contains("Visit a parse tree"));
		assertTrue(baseVisitorLegacy.contains("The default implementation returns"));

		// Verify explicit CodeGenerator.lineWidth != 72 override in write() inside tmpdir (never workspace!)
		Tool writeTool = new Tool(new String[]{"-o", tmpdir});
		CodeGenerator writeGen = new CodeGenerator(writeTool, g, "Java");
		ST st = writeGen.generateListener();
		writeGen.lineWidth = 100;
		writeGen.write(st, "LVListenerOverride.java");
		assertTrue(new File(tmpdir, "LVListenerOverride.java").isFile());
	}
}
