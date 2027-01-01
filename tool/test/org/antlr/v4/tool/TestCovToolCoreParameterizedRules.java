/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CommonToken;
import org.antlr.v4.Tool;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.PlusBlockAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.StarBlockAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behavioral coverage tests for {@link ParamRuleMangler},
 * {@link ParameterizedAstCloner}, {@link ParameterizedRuleExpander}, and
 * {@link ParameterizedStdMacros}.
 */
public class TestCovToolCoreParameterizedRules {

	private static Grammar parseAndExpand(String grammarText, ErrorQueue eq, Map<String, String> toolOpts) {
		Tool tool = ToolTestSupport.newQuietTool(eq);
		if (toolOpts != null) {
			tool.grammarOptions = toolOpts;
		}
		GrammarRootAST root = tool.parse("ParamTest.g4", new ANTLRStringStream(grammarText));
		assertNotNull("grammar should parse", root);
		if (toolOpts != null) {
			root.cmdLineOptions = toolOpts;
		}
		Grammar g = tool.createGrammar(root);
		g.fileName = "ParamTest.g4";
		GrammarTransformPipeline pipeline = new GrammarTransformPipeline(g, tool);
		pipeline.process();
		return g;
	}

	private static boolean hasErrorContaining(ErrorQueue eq, String needle) {
		for (ANTLRMessage m : eq.errors) {
			if (m.getArgs() != null) {
				for (Object a : m.getArgs()) {
					if (a != null && a.toString().contains(needle)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static GrammarAST tokAst(int type, String text) {
		return new GrammarAST(new CommonToken(type, text));
	}

	private static RuleAST findRule(Grammar g, String name) {
		GrammarAST rules = (GrammarAST) g.ast.getFirstChildWithType(ANTLRParser.RULES);
		if (rules == null) {
			return null;
		}
		for (int i = 0; i < rules.getChildCount(); i++) {
			GrammarAST c = (GrammarAST) rules.getChild(i);
			if (c instanceof RuleAST && c.getChildCount() > 0 && name.equals(c.getChild(0).getText())) {
				return (RuleAST) c;
			}
		}
		return null;
	}

	@Test
	public void testParamRuleManglerSignaturesCollisionsAndHashing() {
		// FNV-1a zero-padding ("s0" produces 15 hex digits before left-padding to 16)
		String padded = ParamRuleMangler.fnv1aHex64("s0");
		assertEquals(16, padded.length());
		assertEquals("08d8fe07b578cf96", padded);
		assertEquals(16, ParamRuleMangler.fnv1aHex64("regular_input").length());

		// Canonical signature across all AST node kinds, null node, children, and escaped chars
		GrammarAST ruleRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "a|b,c(d)\\e"));
		GrammarAST tokRef = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		GrammarAST strLit = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "','"));
		NotAST notNode = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		notNode.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		BlockAST blkNode = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "X")));
		alt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "Y")));
		blkNode.addChild(alt);
		GrammarAST otherNode = new GrammarAST(new CommonToken(ANTLRParser.WILDCARD, null));
		GrammarAST nullTextRule = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, null));

		String sig = ParamRuleMangler.canonicalSignature(
			Arrays.<GrammarAST>asList(null, ruleRef, tokRef, strLit, notNode, blkNode, otherNode, nullTextRule));
		assertTrue(sig.startsWith("Z|R:a\\|b\\,c\\(d\\)\\\\e|T:ID|S:'\\,'|N(T:A)|B("));
		assertTrue(sig.contains("K" + ANTLRParser.WILDCARD + ":"));
		assertTrue(sig.endsWith("|R:"));

		// Mangler readable names, non-alnum sanitization, literal fallback, truncation, collision & salting
		Set<String> occupied = new HashSet<String>();
		ParamRuleMangler mangler = new ParamRuleMangler(occupied);

		GrammarAST badIdent = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "a-b_1Z"));
		GrammarAST emptyIdent = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, ""));
		GrammarAST nullIdent = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, null));
		GrammarAST alphaLit = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'ab9Z!'"));
		GrammarAST punctLit = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'++'"));
		GrammarAST nullLit = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, null));
		List<GrammarAST> mixedArgs = Arrays.<GrammarAST>asList(
			null, badIdent, emptyIdent, nullIdent, alphaLit, punctLit, nullLit, notNode, blkNode, otherNode);
		String m1 = mangler.mangleRuleName("tpl", mixedArgs, "sig1");
		assertTrue("mangled name must stay within cap", m1.length() <= ParamRuleMangler.MAX_MANGLED_NAME_LEN);
		assertFalse("must not contain '$'", m1.contains("$"));
		assertTrue(occupied.contains(m1));

		// Short readable name with pre-occupied candidate + pre-occupied first hash to trigger salt loop
		String shortSig = ParamRuleMangler.canonicalSignature(Collections.singletonList(tokRef));
		occupied.add("r__ID");
		String firstHash = ParamRuleMangler.fnv1aHex64("r#" + shortSig);
		occupied.add("r__ID_h" + firstHash);
		String salted = mangler.mangleRuleName("r", Collections.singletonList(tokRef), shortSig);
		assertTrue(salted.startsWith("r__ID_h"));
		assertFalse(salted.equals("r__ID_h" + firstHash));
		assertTrue(occupied.contains(salted));

		// Alt-label mangling: normal, > 80 char truncation, collision & salting
		String lbl1 = mangler.mangleAltLabel("ruleA", "First");
		assertEquals("ruleA__First", lbl1);
		String lblDup = mangler.mangleAltLabel("ruleA", "First");
		assertTrue(lblDup.startsWith("ruleA__First_h"));
		String lblSalt = mangler.mangleAltLabel("ruleA", "First");
		assertFalse(lblDup.equals(lblSalt));
		String longRule = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_extra_padding_name";
		String lblLong = mangler.mangleAltLabel(longRule, "LongLabelName");
		assertTrue(lblLong.length() <= ParamRuleMangler.MAX_MANGLED_NAME_LEN);
		assertTrue(lblLong.contains("_h"));
	}

	@Test
	public void testAstClonerStaticPredicatesAndBytecodeEstimator() {
		// clearTokenSpanDeep null safety
		ParameterizedAstCloner.clearTokenSpanDeep(null);

		// canRestoreAsElementOptions
		GrammarAST tArgs = tokAst(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS");
		tArgs.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "foo")));
		tArgs.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "BAR")));
		assertTrue(ParameterizedAstCloner.canRestoreAsElementOptions(tArgs));

		GrammarAST tArgsWithChild = tokAst(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS");
		RuleRefAST nested = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "foo"));
		nested.addChild(tokAst(ANTLRParser.ID, "x"));
		tArgsWithChild.addChild(nested);
		assertFalse(ParameterizedAstCloner.canRestoreAsElementOptions(tArgsWithChild));

		GrammarAST tArgsLit = tokAst(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS");
		tArgsLit.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'x'")));
		assertFalse(ParameterizedAstCloner.canRestoreAsElementOptions(tArgsLit));

		// isValidNotOperand: null, TOKEN_REF, STRING_LITERAL, SET, valid/invalid BLOCK, other
		assertFalse(ParameterizedAstCloner.isValidNotOperand(null));
		assertTrue(ParameterizedAstCloner.isValidNotOperand(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"))));
		assertTrue(ParameterizedAstCloner.isValidNotOperand(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"))));
		assertTrue(ParameterizedAstCloner.isValidNotOperand(new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET")));
		assertFalse(ParameterizedAstCloner.isValidNotOperand(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"))));

		BlockAST emptyBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		assertFalse(ParameterizedAstCloner.isValidNotOperand(emptyBlk));

		BlockAST nonAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		nonAltBlk.addChild(tokAst(ANTLRParser.ID, "x"));
		assertFalse(ParameterizedAstCloner.isValidNotOperand(nonAltBlk));

		BlockAST multiElemBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST twoElemAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		twoElemAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		twoElemAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "B")));
		multiElemBlk.addChild(twoElemAlt);
		assertFalse(ParameterizedAstCloner.isValidNotOperand(multiElemBlk));

		BlockAST ruleAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST ruleAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		ruleAlt.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")));
		ruleAltBlk.addChild(ruleAlt);
		assertFalse(ParameterizedAstCloner.isValidNotOperand(ruleAltBlk));

		BlockAST validNotBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		for (GrammarAST elem : Arrays.<GrammarAST>asList(
				new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")),
				new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'b'")),
				new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET"))) {
			AltAST a = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
			a.addChild(elem);
			validNotBlk.addChild(a);
		}
		assertTrue(ParameterizedAstCloner.isValidNotOperand(validNotBlk));

		// isLabelableSingleElement
		assertFalse(ParameterizedAstCloner.isLabelableSingleElement(null));
		assertTrue(ParameterizedAstCloner.isLabelableSingleElement(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"))));
		assertTrue(ParameterizedAstCloner.isLabelableSingleElement(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'a'"))));
		assertTrue(ParameterizedAstCloner.isLabelableSingleElement(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"))));
		assertTrue(ParameterizedAstCloner.isLabelableSingleElement(new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET")));
		assertTrue(ParameterizedAstCloner.isLabelableSingleElement(tokAst(ANTLRParser.WILDCARD, ".")));
		assertFalse(ParameterizedAstCloner.isLabelableSingleElement(validNotBlk));

		// countAstNodes null & limit cap
		assertEquals(0, ParameterizedAstCloner.countAstNodes(null, 10));
		assertEquals(3, ParameterizedAstCloner.countAstNodes(validNotBlk, 3));

		// estimateRuleBytecode covering every switch arm + null + single-alt vs multi-alt block
		assertEquals(54, ParameterizedAstCloner.estimateRuleBytecode(null));
		BlockAST multiBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		AltAST alt1 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		alt1.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		alt1.addChild(new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'b'")));
		alt1.addChild(tokAst(ANTLRParser.WILDCARD, "."));
		alt1.addChild(new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET"));
		alt1.addChild(new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~")));
		alt1.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r")));
		alt1.addChild(new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null));
		alt1.addChild(new StarBlockAST(ANTLRParser.CLOSURE, new CommonToken(ANTLRParser.CLOSURE, "*"), null));
		alt1.addChild(new PlusBlockAST(ANTLRParser.POSITIVE_CLOSURE, new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+"), null));
		alt1.addChild(new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")));
		alt1.addChild(new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?")));
		AltAST alt2 = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		BlockAST singleAltBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		singleAltBlk.addChild(new AltAST(new CommonToken(ANTLRParser.ALT, "ALT")));
		alt2.addChild(singleAltBlk);
		multiBlk.addChild(alt1);
		multiBlk.addChild(alt2);
		// 54 + (18 + 2*6) + 3*12 + 2*14 + 20 + 3*22 + 2*40 = 54 + 30 + 36 + 28 + 20 + 66 + 80 = 314
		assertEquals(314, ParameterizedAstCloner.estimateRuleBytecode(multiBlk));
	}

	@Test
	public void testEndToEndParameterizedExpansionValidationAndLegacyOptions() {
		// 1. Null / lexer / empty RULES / non-parameterized quick exits
		ParameterizedRuleExpander.expand(null);
		ErrorQueue eq0 = new ErrorQueue();
		Grammar lexG = parseAndExpand("lexer grammar L; A : 'a';", eq0, null);
		ParameterizedRuleExpander.expand(lexG);
		assertEquals(0, eq0.errors.size());

		// 2. Successful monomorphization with alt labels, negated param, labeled param, quantifier wrapping,
		//    [args], <elementOptions>, merging elementOptions, stdMacros via tool.grammarOptions, and legacy r<opt>
		String okGrammar =
			"grammar OkParam;\n" +
			"start\n" +
			"  : list<item>\n" +
			"  | list<item>\n" +
			"  | negated<ID>\n" +
			"  | labeled<item>\n" +
			"  | quant<('a' | 'b')>\n" +
			"  | quant<ID>\n" +
			"  | callWithArg<takeArg>\n" +
			"  | withOpts<ID>\n" +
			"  | delimited<'(', item, ')'>\n" +
			"  | separatedList<',', item>\n" +
			"  | separatedNonEmptyList<',', item>\n" +
			"  | optTrailingList<',', item>\n" +
			"  | optTrailingNonEmptyList<',', item>\n" +
			"  | plain<foo>\n" +
			"  | plain<foo, bar>\n" +
			"  ;\n" +
			"list<X> : X (',' X)* # Items | X # SingleItem ;\n" +
			"negated<T> : ~T ;\n" +
			"labeled<E> : a=E b+=E ;\n" +
			"quant<Q> : Q? Q* Q+ ;\n" +
			"callWithArg<r> : r[1] ;\n" +
			"withOpts<T> : T<tokenIndex=1> ;\n" +
			"takeArg[int x] : ID ;\n" +
			"item : ID # MyExistingLabel ;\n" +
			"plain : ID ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eqOk = new ErrorQueue();
		Grammar gOk = parseAndExpand(okGrammar, eqOk, Collections.singletonMap("stdMacros", "true"));
		assertEquals("expected zero errors: " + eqOk.errors, 0, eqOk.errors.size());
		assertNull("template declaration must be removed", findRule(gOk, "list"));
		assertNotNull("synthesized list__item must exist", findRule(gOk, "list__item"));
		assertNotNull("synthesized negated__ID must exist", findRule(gOk, "negated__ID"));
		assertNotNull("synthesized callWithArg__takeArg must exist", findRule(gOk, "callWithArg__takeArg"));

		// 3. Stdlib hint when stdMacros=false and unknown template with non-restorable arg
		ErrorQueue eqNoStd = new ErrorQueue();
		parseAndExpand(
			"grammar NoStd;\n" +
			"start : separatedList<',', ID> | unknown<'a'> ;\n" +
			"ID : [a-z]+ ;\n", eqNoStd, null);
		assertTrue(hasErrorContaining(eqNoStd, "stdMacros = true"));
		assertTrue(hasErrorContaining(eqNoStd, "does not declare template parameters"));

		// 4. Duplicate parameter, arity mismatch, @inline validation errors (returns/locals/throws/catch/finally/rule action/#altLabel)
		ErrorQueue eqVal = new ErrorQueue();
		parseAndExpand(
			"grammar BadDecl;\n" +
			"start : dup<ID> | badInline<ID> | badInlineAct<ID> | badInlineLbl<ID> ;\n" +
			"dup<X, X> : X ;\n" +
			"badInline<X> returns [int r] throws MyEx locals [int l] @inline : X ; catch [Exception e] {} finally {}\n" +
			"badInlineAct<X> @inline @init {} : X ;\n" +
			"badInlineLbl<X> options { inline = true; } : X # Lbl ;\n" +
			"ID : [a-z]+ ;\n", eqVal, null);
		assertTrue(hasErrorContaining(eqVal, "duplicate template parameter 'X'"));
		assertTrue(hasErrorContaining(eqVal, "expects 2 argument(s) but got 1"));
		assertTrue(hasErrorContaining(eqVal, "cannot declare args, returns, locals, throws, or exception handlers"));
		assertTrue(hasErrorContaining(eqVal, "cannot declare rule actions"));
		assertTrue(hasErrorContaining(eqVal, "cannot declare #altLabel"));
	}

	@Test
	public void testSubstitutionErrorsInlineContextsAndResourceCaps() {
		// 1. $P in ACTION / SEMPRED / ARG_ACTION, invalid ~P, invalid label x=P, P<args>, P[args] on non-rule,
		//    duplicate P[args], P<opts> on non-option-bearing node
		String[] errorCases = {
			"grammar E1; s : f<ID>; f<P> : ID { int v = $P; $other; $ }; ID : 'a';",
			"grammar E3; s : f<('a' | 'b')>; f<P> : x=P; ID : 'a';",
			"grammar E4; s : f<ID>; f<p> : p<ID>; ID : 'a';",
			"grammar E5; s : f<ID>; f<p> : p[1]; ID : 'a';",
			"grammar E6; s : f<~ID>; f<P> : P<assoc=left>; ID : 'a';",
			"grammar E7; s : rec<ID>; rec<P> @inline : rec<P>; ID : 'a';",
			"grammar E8; s : x=pair<ID>; pair<P> @inline : P P; ID : 'a';",
			"grammar E10; s : m<ID>[1]; m<P> @inline : P; ID : 'a';"
		};
		String[] expectedSnippets = {
			"cannot be referenced inside raw target actions",
			"labeled template parameter must resolve to a single token, rule, or set",
			"cannot itself be invoked with template arguments",
			"with [args] must resolve to a parser rule reference",
			"with <elementOptions> must resolve to an option-bearing element",
			"cannot be recursive",
			"cannot label multi-element @inline expansion",
			"cannot carry [args] or <elementOptions>"
		};
		for (int i = 0; i < errorCases.length; i++) {
			ErrorQueue eq = new ErrorQueue();
			parseAndExpand(errorCases[i], eq, null);
			assertTrue("case " + i + " expected '" + expectedSnippets[i] + "', got " + eq.errors,
				hasErrorContaining(eq, expectedSnippets[i]));
		}

		// 2. Valid @inline under ASSIGN, PLUS_ASSIGN, NOT, quantifier (?, *, +),
		//    empty/epsilon @inline with sibling vs alone vs with alt options, multi-alt @inline
		String inlineGrammar =
			"grammar InlineAll;\n" +
			"options { stdMacros = true; }\n" +
			"start\n" +
			"  : a=one<ID> b+=one<ID> one<ID>? one<ID>* one<ID>+\n" +
			"  | emptyM<ID> ID\n" +
			"  | emptyM<ID>\n" +
			"  | <assoc=left> emptyM<ID>\n" +
			"  | multi<ID>\n" +
			"  | optAlt<ID>\n" +
			"  ;\n" +
			"one<X> @inline : X ;\n" +
			"emptyM<X> @inline : ;\n" +
			"multi<X> @inline : X | 'k' ;\n" +
			"optAlt<X> @inline : <fail='msg'> X ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eqInl = new ErrorQueue();
		Grammar gInl = parseAndExpand(inlineGrammar, eqInl, null);
		assertEquals("expected zero errors: " + eqInl.errors, 0, eqInl.errors.size());
		assertNull(findRule(gInl, "one"));
		assertNull(findRule(gInl, "emptyM"));

		// 3. MAX_EXPANSION_DEPTH cap (17 chained @inline macros)
		StringBuilder depthG = new StringBuilder("grammar Deep;\ns : m0<ID>;\n");
		for (int i = 0; i < 17; i++) {
			depthG.append("m").append(i).append("<X> @inline : m").append(i + 1).append("<X>;\n");
		}
		depthG.append("m17<X> @inline : X;\nID : 'a';\n");
		ErrorQueue eqDepth = new ErrorQueue();
		parseAndExpand(depthG.toString(), eqDepth, null);
		assertTrue(hasErrorContaining(eqDepth, "exceeded maximum depth"));

		// 4. MAX_ARG_AST_NODES (> 64 AST nodes in a single template argument)
		StringBuilder bigArg = new StringBuilder("grammar BigArg;\ns : m<(");
		for (int i = 0; i < 40; i++) {
			if (i > 0) bigArg.append(" | ");
			bigArg.append("ID");
		}
		bigArg.append(")>;\nm<X> : X;\nID : 'a';\n");
		ErrorQueue eqBigArg = new ErrorQueue();
		parseAndExpand(bigArg.toString(), eqBigArg, null);
		assertTrue(hasErrorContaining(eqBigArg, "exceeds maximum AST node cap"));

		// 5. MAX_INLINE_CALLER_BYTECODE (> 4500 B estimated caller bytecode)
		StringBuilder hugeInline = new StringBuilder("grammar HugeInline;\ns : ");
		for (int i = 0; i < 40; i++) {
			hugeInline.append("ten<ID> ");
		}
		hugeInline.append(";\nten<X> @inline : X X X X X X X X X X ;\nID : 'a';\n");
		ErrorQueue eqHuge = new ErrorQueue();
		parseAndExpand(hugeInline.toString(), eqHuge, null);
		assertTrue(hasErrorContaining(eqHuge, "exceeding limit " + ParameterizedRuleExpander.MAX_INLINE_CALLER_BYTECODE));

		// 6. MAX_SYNTHESIZED_RULES (> 256 distinct instantiations)
		StringBuilder manyRules = new StringBuilder("grammar ManyRules;\ns : ");
		for (int i = 0; i < 260; i++) {
			if (i > 0) manyRules.append(" | ");
			manyRules.append("wrap<t").append(i).append(">");
		}
		manyRules.append(";\nwrap<X> : X;\n");
		for (int i = 0; i < 260; i++) {
			manyRules.append("t").append(i).append(" : ID;\n");
		}
		manyRules.append("ID : 'a';\n");
		ErrorQueue eqMany = new ErrorQueue();
		parseAndExpand(manyRules.toString(), eqMany, null);
		assertTrue(hasErrorContaining(eqMany, "exceeded maximum synthesized rules cap"));
	}

	@Test
	public void testDirectClonerAndExpanderDefensiveEdgeCases() {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("Edge.g4", new ANTLRStringStream("grammar Edge; s : ID; ID : 'a';"));
		Grammar g = tool.createGrammar(root);
		g.fileName = "Edge.g4";

		// Synthetic AST exercising: lexer rule with RULE_PARAMS, template rule with no BLOCK,
		// duplicate ARG_ACTION on bound RULE_REF, restoreAsElementOptions with existing ELEMENT_OPTIONS & null tokens,
		// cloneRuleForInstantiation with null token on name node, cloneShallowNode with null option value,
		// and oversize bound AST inside substituteParameterRef.
		GrammarAST rulesNode = (GrammarAST) g.ast.getFirstChildWithType(ANTLRParser.RULES);
		RuleAST lexParamRule = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		lexParamRule.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "BADLEX")));
		GrammarAST lexParams = tokAst(ANTLRParser.RULE_PARAMS, "RULE_PARAMS");
		lexParams.addChild(tokAst(ANTLRParser.ID, "P"));
		lexParamRule.addChild(lexParams);
		rulesNode.addChild(lexParamRule);

		RuleAST noBlockTpl = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		noBlockTpl.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "noBlock")));
		GrammarAST nbParams = tokAst(ANTLRParser.RULE_PARAMS, "RULE_PARAMS");
		nbParams.addChild(tokAst(ANTLRParser.ID, "P"));
		noBlockTpl.addChild(nbParams);
		rulesNode.addChild(noBlockTpl);

		// Add call site with duplicate ARG_ACTION bound via synthetic RuleAST
		RuleAST dupArgTpl = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		dupArgTpl.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "dupArg")));
		GrammarAST daParams = tokAst(ANTLRParser.RULE_PARAMS, "RULE_PARAMS");
		daParams.addChild(tokAst(ANTLRParser.ID, "R"));
		dupArgTpl.addChild(daParams);
		BlockAST daBlk = ParameterizedStdMacros.makeBlock(g, ParameterizedStdMacros.makeAlt(g,
			new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "R"))));
		((GrammarAST) daBlk.getChild(0).getChild(0)).addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "1")));
		dupArgTpl.addChild(daBlk);
		rulesNode.addChild(dupArgTpl);

		// Call dupArg<boundWithArg> where boundWithArg already carries ARG_ACTION
		RuleAST sRule = findRule(g, "s");
		AltAST sAlt = (AltAST) sRule.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		RuleRefAST callDup = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "dupArg"));
		GrammarAST tArgs = tokAst(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS");
		RuleRefAST boundWithArg = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "target"));
		boundWithArg.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "2")));
		tArgs.addChild(boundWithArg);
		callDup.addChild(tArgs);
		sAlt.addChild(callDup);

		ParameterizedRuleExpander.expand(g);
		assertTrue(hasErrorContaining(eq, "lexer rule 'BADLEX' cannot declare template parameters"));
		assertTrue(hasErrorContaining(eq, "cannot carry duplicate [args]"));

		// Legacy element option restoration merging into existing ELEMENT_OPTIONS and null tokens
		GrammarRootAST root2 = tool.parse("OptMerge.g4", new ANTLRStringStream("grammar OptMerge; s : r; r : ID; ID : 'a';"));
		Grammar g2 = tool.createGrammar(root2);
		RuleAST s2 = findRule(g2, "s");
		RuleRefAST rCall = (RuleRefAST) s2.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(0);
		GrammarAST tArgsNullTok = new GrammarAST((org.antlr.runtime.Token) null);
		tArgsNullTok.token = new CommonToken(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS");
		GrammarAST childRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "optA"));
		tArgsNullTok.addChild(childRef);
		GrammarAST existingOpts = tokAst(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		existingOpts.addChild(tokAst(ANTLRParser.ID, "optB"));
		rCall.addChild(tArgsNullTok);
		rCall.addChild(existingOpts);
		ParameterizedRuleExpander.expand(g2);
		assertNull(rCall.getFirstChildWithType(ANTLRParser.TEMPLATE_ARGS));
		GrammarAST mergedOpts = (GrammarAST) rCall.getFirstChildWithType(ANTLRParser.ELEMENT_OPTIONS);
		assertNotNull(mergedOpts);
		assertEquals(2, mergedOpts.getChildCount());

		// Direct tests on cloneAndSubstitute for:
		// 1) ^(NOT P) valid (TOKEN_REF) and invalid (RULE_REF)
		// 2) merging ELEMENT_OPTIONS when bound TerminalAST already has ELEMENT_OPTIONS & null option value
		// 3) oversized bound AST (> MAX_ARG_AST_NODES) inside substituteParameterRef
		// 4) mangleSharedAltLabel with cached duplicate label and null altLabelMap
		ErrorQueue eq3 = new ErrorQueue();
		Tool tool3 = ToolTestSupport.newQuietTool(eq3);
		GrammarRootAST root3 = tool3.parse("NotMerge.g4", new ANTLRStringStream(
			"grammar NotMerge;\n" +
			"s : f<ID> | g<ID> ;\n" +
			"f<T> : T<tokenIndex=1> ;\n" +
			"g<T> : T ;\n" +
			"ID : 'a' ;\n"));
		Grammar g3 = tool3.createGrammar(root3);
		// Attach existing ELEMENT_OPTIONS and null option to ID argument of f<ID>
		RuleAST s3 = findRule(g3, "s");
		GrammarAST fCall = (GrammarAST) s3.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(0);
		TerminalAST boundId = (TerminalAST) fCall.getFirstChildWithType(ANTLRParser.TEMPLATE_ARGS).getChild(0);
		GrammarAST preOpts = tokAst(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS");
		GrammarAST kv = tokAst(ANTLRParser.ASSIGN, "=");
		kv.addChild(tokAst(ANTLRParser.ID, "assoc"));
		kv.addChild(tokAst(ANTLRParser.ID, "right"));
		preOpts.addChild(kv);
		boundId.addChild(preOpts);
		boundId.setOption("assoc", tokAst(ANTLRParser.ID, "right"));
		boundId.setOption("emptyOpt", null);
		// Replace body of g<T> with direct ^(NOT T)
		RuleAST gRule = findRule(g3, "g");
		AltAST gAlt = (AltAST) gRule.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		NotAST directNot = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		directNot.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "T")));
		gAlt.setChild(0, directNot);
		ParameterizedRuleExpander.expand(g3);
		assertEquals("expected zero errors on valid direct NOT + option merge: " + eq3.errors, 0, eq3.errors.size());
		RuleAST synthF = findRule(g3, "f__ID");
		assertNotNull(synthF);
		GrammarAST mergedTerm = (GrammarAST) synthF.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0).getChild(0);
		GrammarAST mergedElemOpts = (GrammarAST) mergedTerm.getFirstChildWithType(ANTLRParser.ELEMENT_OPTIONS);
		assertNotNull(mergedElemOpts);
		assertEquals(2, mergedElemOpts.getChildCount());

		// Direct ^(NOT P) bound to RULE_REF must fail with invalid '~P' error
		ErrorQueue eq4 = new ErrorQueue();
		Tool tool4 = ToolTestSupport.newQuietTool(eq4);
		GrammarRootAST root4 = tool4.parse("BadNot.g4", new ANTLRStringStream(
			"grammar BadNot; s : g<subr>; g<T> : T; subr : ID; ID : 'a';"));
		Grammar g4 = tool4.createGrammar(root4);
		RuleAST g4Rule = findRule(g4, "g");
		AltAST g4Alt = (AltAST) g4Rule.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		NotAST badNot = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		badNot.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "T")));
		g4Alt.setChild(0, badNot);
		ParameterizedRuleExpander.expand(g4);
		assertTrue(hasErrorContaining(eq4, "negated template parameter must resolve to a token or token set"));

		// Direct ^(NOT one<ID>) valid @inline and ^(NOT pair<ID>) invalid @inline
		ErrorQueue eqNotInlOk = new ErrorQueue();
		Tool tNotOk = ToolTestSupport.newQuietTool(eqNotInlOk);
		GrammarRootAST rNotOk = tNotOk.parse("NotInlOk.g4", new ANTLRStringStream(
			"grammar NotInlOk; s : one<ID>; one<P> @inline : P; ID : 'a';"));
		Grammar gNotOk = tNotOk.createGrammar(rNotOk);
		AltAST sNotOkAlt = (AltAST) findRule(gNotOk, "s").getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		GrammarAST oneCall = (GrammarAST) sNotOkAlt.getChild(0);
		NotAST wrapOne = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		wrapOne.addChild(oneCall);
		sNotOkAlt.setChild(0, wrapOne);
		ParameterizedRuleExpander.expand(gNotOk);
		assertEquals("valid @inline under NOT must succeed: " + eqNotInlOk.errors, 0, eqNotInlOk.errors.size());
		assertEquals(ANTLRParser.TOKEN_REF, wrapOne.getChild(0).getType());

		ErrorQueue eqNotInlBad = new ErrorQueue();
		Tool tNotBad = ToolTestSupport.newQuietTool(eqNotInlBad);
		GrammarRootAST rNotBad = tNotBad.parse("NotInlBad.g4", new ANTLRStringStream(
			"grammar NotInlBad; s : pair<ID>; pair<P> @inline : P P; ID : 'a';"));
		Grammar gNotBad = tNotBad.createGrammar(rNotBad);
		AltAST sNotBadAlt = (AltAST) findRule(gNotBad, "s").getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		GrammarAST pairCall = (GrammarAST) sNotBadAlt.getChild(0);
		NotAST wrapPair = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		wrapPair.addChild(pairCall);
		sNotBadAlt.setChild(0, wrapPair);
		ParameterizedRuleExpander.expand(gNotBad);
		assertTrue(hasErrorContaining(eqNotInlBad, "cannot negate multi-element or rule-ref @inline expansion"));

		// Direct helper checks
		assertFalse(ParameterizedRuleExpander.hasChildOfType(rCall, ANTLRParser.TEMPLATE_ARGS));
		assertEquals(-1, ParameterizedRuleExpander.indexOfChild(rCall, tArgsNullTok));
		assertTrue(ParameterizedRuleExpander.indexOfChild(rCall, mergedOpts) >= 0);
	}

	@Test
	public void testElementOptionsAndOptionsBlocksInsideTemplatesPreservedAndSynthesizedNodeCap() {
		// Regression test for ParameterizedAstCloner bugfix: <assoc=right> and options { k=1; }
		// inside both monomorphized templates and @inline macros must be cloned verbatim,
		// not mistaken for rule-element labels (ASSIGN).
		String optGrammar =
			"grammar TplOptions;\n" +
			"start : expr<ID> | inlineOpt<ID> ;\n" +
			"expr<X>\n" +
			"  : <assoc=right> X '^' X\n" +
			"  | (options { k = 1; } : X)\n" +
			"  | X<assoc=right>\n" +
			"  ;\n" +
			"inlineOpt<X> @inline : <assoc=right> X ;\n" +
			"ID : [a-z]+ ;\n";
		ErrorQueue eqOpt = new ErrorQueue();
		Grammar gOpt = parseAndExpand(optGrammar, eqOpt, null);
		assertEquals("options and elementOptions inside templates must expand with zero errors: " + eqOpt.errors,
			0, eqOpt.errors.size());
		RuleAST synthExpr = findRule(gOpt, "expr__ID");
		assertNotNull("synthesized expr__ID rule must exist", synthExpr);
		assertTrue("synthesized rule must retain ELEMENT_OPTIONS",
			!synthExpr.getNodesWithType(ANTLRParser.ELEMENT_OPTIONS).isEmpty());
		assertTrue("synthesized rule must retain OPTIONS",
			!synthExpr.getNodesWithType(ANTLRParser.OPTIONS).isEmpty());

		// Also verify SEMPRED and ARG_ACTION parameter-reference rejection ($P),
		// @inline call with <elementOptions>, empty RULES quick exit, and MAX_SYNTHESIZED_AST_NODES cap
		ErrorQueue eqSem = new ErrorQueue();
		parseAndExpand("grammar SemParam; s : f<ID>; f<P> : {$P != null}? ID; ID : 'a';", eqSem, null);
		assertTrue(hasErrorContaining(eqSem, "cannot be referenced inside raw target actions"));

		ErrorQueue eqInlOpt = new ErrorQueue();
		parseAndExpand("grammar InlOpt; s : m<ID><assoc=left>; m<P> @inline : P; ID : 'a';", eqInlOpt, null);
		assertTrue(hasErrorContaining(eqInlOpt, "cannot carry [args] or <elementOptions>"));

		// Exceed MAX_SYNTHESIZED_AST_NODES (16,384) via 12-level doubling @inline macro expansion (2^12 * 8 > 16,384)
		StringBuilder bomb = new StringBuilder("grammar AstBomb;\ns : b0<ID>;\n");
		for (int i = 0; i < 12; i++) {
			bomb.append("b").append(i).append("<X> @inline : b").append(i + 1)
				.append("<X> b").append(i + 1).append("<X>;\n");
		}
		bomb.append("b12<X> @inline : X X X X;\nID : 'a';\n");
		ErrorQueue eqBomb = new ErrorQueue();
		parseAndExpand(bomb.toString(), eqBomb, null);
		assertTrue("expected AST node cap abort: " + eqBomb.errors,
			hasErrorContaining(eqBomb, "exceeded maximum AST node cap"));

		// Empty RULES quick exit & non-parameterized grammar quick exit
		ErrorQueue eqEmpty = new ErrorQueue();
		Tool tEmpty = ToolTestSupport.newQuietTool(eqEmpty);
		GrammarRootAST rPlain = tEmpty.parse("PlainR.g4", new ANTLRStringStream("grammar PlainR; s : ID; ID : 'a';"));
		ParameterizedRuleExpander.expand(tEmpty.createGrammar(rPlain));
		GrammarRootAST rEmpty = tEmpty.parse("EmptyR.g4", new ANTLRStringStream("grammar EmptyR; s : ID; ID : 'a';"));
		Grammar gEmpty = tEmpty.createGrammar(rEmpty);
		GrammarAST rulesNode = (GrammarAST) gEmpty.ast.getFirstChildWithType(ANTLRParser.RULES);
		while (rulesNode.getChildCount() > 0) {
			rulesNode.deleteChild(0);
		}
		ParameterizedRuleExpander.expand(gEmpty);
		assertEquals(0, eqEmpty.errors.size());

		// Direct OPTIONAL -> @inline call (exercises quantifier wrap branch in expandInlineCall)
		// plus monomorphized template invoking @inline macro (exercises templateRuleAsts skip in checkInlineBytecodeBudgets)
		ErrorQueue eqQ = new ErrorQueue();
		Tool tQ = ToolTestSupport.newQuietTool(eqQ);
		GrammarRootAST rQ = tQ.parse("QInline.g4", new ANTLRStringStream(
			"grammar QInline;\n" +
			"s : one<ID> | wrap<ID> ;\n" +
			"wrap<X> : one<X> ;\n" +
			"one<P> @inline : P ;\n" +
			"ID : 'a' ;\n"));
		Grammar gQ = tQ.createGrammar(rQ);
		AltAST sAlt = (AltAST) findRule(gQ, "s").getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		GrammarAST directCall = (GrammarAST) sAlt.getChild(0);
		OptionalBlockAST optWrap = new OptionalBlockAST(
			ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null);
		optWrap.addChild(directCall);
		sAlt.setChild(0, optWrap);
		ParameterizedRuleExpander.expand(gQ);
		assertEquals("expected zero errors: " + eqQ.errors, 0, eqQ.errors.size());
		assertEquals(ANTLRParser.BLOCK, optWrap.getChild(0).getType());
	}
}
