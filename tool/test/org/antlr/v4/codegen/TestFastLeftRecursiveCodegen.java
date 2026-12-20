/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.test.tool.BaseTest;
import org.junit.Test;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests opt-in {@link Target#supportsFastLeftRecursiveRule()} gating and
 * {@link JavaLeftRecursiveSafetyAnalyzer} fast left-recursive rule codegen
 * ({@code _setRecStop()} emission and dead {@code _prevctx} elision),
 * verifying conservative fallback across actions, {@code ARG_ACTION}s,
 * {@code <fail={...}>} options, {@code locals}, called rules, custom
 * superclasses, and custom target templates.
 */
public class TestFastLeftRecursiveCodegen extends BaseTest {

	private String generateParser(String grammarText) throws Exception {
		Grammar g = new Grammar(grammarText);
		CodeGenerator gen = new CodeGenerator(g);
		return gen.generateParser().render();
	}

	@Test
	public void testTargetCapabilityGateDefaultsFalseAndJavaTargetTrue() throws Exception {
		Grammar g = new Grammar("grammar T; s : 'a' ;");
		CodeGenerator gen = new CodeGenerator(g);
		Target baseTarget = new Target(gen, "Java") {
			@Override
			protected boolean visibleGrammarSymbolCausesIssueInGeneratedCode(GrammarAST idNode) {
				return false;
			}

			@Override
			public String encodeIntAsCharEscape(int v) {
				return Integer.toString(v);
			}

			@Override
			public String getTargetStringLiteralFromANTLRStringLiteral(CodeGenerator generator, String literal, boolean addQuotes) {
				return literal;
			}

			@Override
			protected void appendUnicodeEscapedCodePoint(int codePoint, StringBuilder sb) {
				sb.append((char) codePoint);
			}
		};
		assertFalse(baseTarget.supportsFastLeftRecursiveRule());
		JavaTarget javaTarget = new JavaTarget(gen);
		assertTrue(javaTarget.supportsFastLeftRecursiveRule());

		CodeGenerator nonFastGen = new CodeGenerator(new Grammar(
			"grammar T;\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n")) {
			@Override
			public Target getTarget() {
				return baseTarget;
			}
		};
		String code = nonFastGen.generateParser().render();
		assertFalse("non-opt-in target must not emit _setRecStop()", code.contains("_setRecStop()"));
		assertTrue("non-opt-in target must keep _prevctx", code.contains("_prevctx"));
	}

	@Test
	public void testCleanLeftRecursiveRuleEmitsFastRecStopAndOmitsDeadPrevCtx() throws Exception {
		String grammar =
			"grammar T;\n" +
			"e : e '*' e\n" +
			"  | e '+' e\n" +
			"  | ID\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String code = generateParser(grammar);
		assertTrue("expected _setRecStop() in clean left-rec rule", code.contains("_setRecStop()"));
		assertFalse("expected dead _prevctx elided", code.contains("_prevctx"));
		assertTrue("expected triggerExitRuleEvent() preserved", code.contains("triggerExitRuleEvent()"));

		String found = execParser("T.g4", grammar, "TParser", "TLexer", "e", "a+b*c", false);
		assertEquals("", found);
	}

	@Test
	public void testConservativeFallbacksForIndividualConstructs() throws Exception {
		// 1. Custom superClass disables _setRecStop()
		assertFalse(generateParser(
			"grammar T;\n" +
			"options { superClass = org.antlr.v4.runtime.Parser; }\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));

		// 2. Grammar @members referencing _input or getInputStream disables _setRecStop()
		assertFalse(generateParser(
			"grammar T;\n" +
			"@members { int peek() { return _input.LA(1); } }\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));
		assertFalse(generateParser(
			"grammar T;\n" +
			"@members { void bump() { getInputStream().consume(); } }\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));

		// 3. Separate rule constructs: @init, alt action, catch, finally, lastConsumed, getTokenStream, called rule
		assertFalse(generateParser(
			"grammar T;\n" +
			"e @init { int x = _input.index(); } : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e '+' e { Object x = lastConsumed; } | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e '+' e { getTokenStream().LA(1); } | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : e '+' e | ID ; finally { int y = _input.index(); }\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));
		assertFalse(generateParser(
			"grammar T;\n" +
			"e : sub | e '+' e ;\n" +
			"sub : ID { _input.LA(1); } ;\n" +
			"ID : [a-z]+ ;\n").contains("_setRecStop()"));

		// 4. Separate _prevctx references: alt action, catch, ARG_ACTION, <fail={...}>, locals
		assertTrue(generateParser(
			"grammar T;\n" +
			"e : e '+' e { Object p = _prevctx; } | ID ;\n" +
			"ID : [a-z]+ ;\n").contains("_prevctx"));
		assertTrue(generateParser(
			"grammar T;\n" +
			"e : e '+' e | ID ; catch [RecognitionException re] { Object q = _prevctx; }\n" +
			"ID : [a-z]+ ;\n").contains("_prevctx"));

		// ARG_ACTION passing _prevctx must keep _prevctx and compile/run cleanly!
		String argPrevCtx =
			"grammar T;\n" +
			"e : e '+' helper[_prevctx] | ID ;\n" +
			"helper[ParserRuleContext p] : ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String argPrevCode = generateParser(argPrevCtx);
		assertTrue("ARG_ACTION referencing _prevctx must retain _prevctx declaration",
			argPrevCode.contains("EContext _prevctx = _localctx;"));
		assertEquals("", execParser("T.g4", argPrevCtx, "TParser", "TLexer", "e", "a+b", false));

		// ARG_ACTION passing _input.LA(1) must disable _setRecStop()
		String argInput =
			"grammar T;\n" +
			"e : e '+' helper[_input.LA(1)] | ID ;\n" +
			"helper[int t] : ID ;\n" +
			"ID : [a-z]+ ;\n";
		assertFalse(generateParser(argInput).contains("_setRecStop()"));

		// Predicate <fail={...}> element option referencing _prevctx must keep _prevctx and compile/run!
		String failOptionPrevCtx =
			"grammar T;\n" +
			"e : e '+' {true}?<fail={String.valueOf(_prevctx)}> e | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String failCode = generateParser(failOptionPrevCtx);
		assertTrue("<fail={...}> referencing _prevctx must retain _prevctx declaration",
			failCode.contains("EContext _prevctx = _localctx;"));
		assertEquals("", execParser("T.g4", failOptionPrevCtx, "TParser", "TLexer", "e", "a+b", false));

		// Rule locals initializer referencing _prevctx must conservatively retain _prevctx declaration
		String localsPrevCtx =
			"grammar T;\n" +
			"e locals [ParserRuleContext p = _prevctx] : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n" +
			"WS : [ \\t\\r\\n]+ -> skip ;\n";
		String localsCode = generateParser(localsPrevCtx);
		assertTrue("locals initializer referencing _prevctx must retain _prevctx declaration",
			localsCode.contains("EContext _prevctx = _localctx;"));

		// 5. Labeled primary alternative and labeled left-recursive operand keep _prevctx
		assertTrue(generateParser(
			"grammar T;\n" +
			"e : e '+' e # Add\n" +
			"  | ID      # Id\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n").contains("_prevctx"));
		assertTrue(generateParser(
			"grammar T;\n" +
			"e : a=e '+' b=e\n" +
			"  | ID\n" +
			"  ;\n" +
			"ID : [a-z]+ ;\n").contains("_prevctx"));
	}

	@Test
	public void testCustomTemplateWithoutOmitPrevCtxParamStaysAtomic() throws Exception {
		Grammar g = new Grammar(
			"grammar T;\n" +
			"e : e '+' e | ID ;\n" +
			"ID : [a-z]+ ;\n");
		CodeGenerator gen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					private STGroup overridden;

					@Override
					public STGroup getTemplates() {
						if (overridden == null) {
							STGroup base = super.getTemplates();
							STGroup child = new STGroupString(
								"recRuleSetPrevCtx() ::= \"if ( _parseListeners!=null ) triggerExitRuleEvent();\\n_prevctx = _localctx;\"\n");
							child.importTemplates(base);
							overridden = child;
						}
						return overridden;
					}
				};
			}
		};
		ST parserSt = gen.generateParser();
		String rendered = parserSt.render();
		assertTrue("custom template emitting _prevctx = _localctx must retain _prevctx declaration",
			rendered.contains("EContext _prevctx = _localctx;"));
		assertTrue(rendered.contains("_prevctx = _localctx;"));
	}
}
