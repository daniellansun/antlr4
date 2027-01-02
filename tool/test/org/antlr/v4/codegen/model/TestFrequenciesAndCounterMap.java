/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.misc.MutableInt;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import static org.antlr.v4.codegen.CodegenTestSupport.ast;
import static org.antlr.v4.codegen.CodegenTestSupport.buildGrammar;
import static org.antlr.v4.codegen.CodegenTestSupport.getField;
import static org.antlr.v4.codegen.CodegenTestSupport.newInstance;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link StringIntCounterMap}, {@link DirectElementFrequencies},
 * and {@link ElementFrequenciesVisitor}: null-key/rehash/clip/merge invariants,
 * deep-nesting pool growth, lexer subrule callbacks, accessor suppression, and
 * protected static {@link FrequencySet} combiners.
 */
public class TestFrequenciesAndCounterMap {

	@Test
	public void testStringIntCounterMapOperationsNullKeyRehashClipAndMerge() {
		StringIntCounterMap map = new StringIntCounterMap();
		assertTrue(map.isEmpty() && map.size() == 0 && map.count(null) == 0 && map.count("missing") == 0);

		StringIntCounterMap onlyKey = new StringIntCounterMap();
		onlyKey.increment("k");
		assertFalse(onlyKey.isEmpty());

		// Null key increments past 2 (uncapped) + 20 distinct keys trigger multiple rehashes
		map.increment(null);
		map.increment(null);
		map.increment(null);
		assertTrue(!map.isEmpty() && map.size() == 1 && map.count(null) == 3 && map.count("absent") == 0);
		assertEquals(3, map.toFrequencySet().count(null));
		for (int i = 0; i < 20; i++) {
			String k = "k" + i;
			map.increment(k);
			map.increment(k);
			map.increment(k);
		}
		assertEquals(21, map.size());
		assertEquals(3, map.count("k0"));
		assertEquals(3, map.count("k19"));
		assertEquals(0, map.count("k999"));

		// addAndClipInPlace: clip=2, clip=1 (!uncapped), clip=5/3 (uncapped), child nullCount=0 & key count=0
		StringIntCounterMap child = new StringIntCounterMap();
		child.increment(null);
		child.increment("k0");
		child.increment("newKey");
		map.addAndClipInPlace(child, 2);
		assertEquals(2, map.count(null));
		assertEquals(2, map.count("k0"));
		assertEquals(2, map.count("k19"));
		assertEquals(1, map.count("newKey"));

		map.addAndClipInPlace(new StringIntCounterMap(), 1);
		assertEquals(1, map.count(null));
		assertEquals(1, map.count("k0"));

		StringIntCounterMap m2 = new StringIntCounterMap();
		m2.increment(null);
		m2.increment("x");
		m2.addAndClipInPlace(child, 5);
		assertEquals(2, m2.count(null));
		m2.addAndClipInPlace(child, 3);
		assertEquals(3, m2.count(null));
		m2.addAndClipInPlace(new StringIntCounterMap(), 2); // clipExisting(2) clips nullCount 3 -> 2
		assertEquals(2, m2.count(null));

		StringIntCounterMap destNoNull = new StringIntCounterMap();
		StringIntCounterMap zeroChild = new StringIntCounterMap();
		zeroChild.increment(null);
		zeroChild.increment("z");
		zeroChild.mergeMinInPlace(new StringIntCounterMap()); // nullCount=0 & count("z")=0
		destNoNull.addAndClipInPlace(zeroChild, 2);
		assertEquals(0, destNoNull.count(null));
		assertEquals(0, destNoNull.count("z"));
		StringIntCounterMap oneNull = new StringIntCounterMap();
		oneNull.increment(null);
		destNoNull.addAndClipInPlace(oneNull, 2);
		assertEquals(1, destNoNull.count(null));
		destNoNull.addAndClipInPlace(zeroChild, 1); // clipExisting(1) with nullCount == 1 <= 1
		assertEquals(1, destNoNull.count(null));

		// setAllTo, mergeMaxInPlace (smaller/equal/larger + uncapped), mergeMinInPlace (null/non-null + symmetry)
		map.setAllTo(5);
		assertEquals(5, map.count(null));
		assertEquals(5, map.count("k5"));

		StringIntCounterMap maxChild = new StringIntCounterMap();
		maxChild.increment(null);
		maxChild.setAllTo(7);
		maxChild.increment("k5");
		maxChild.increment("freshMax");
		maxChild.increment("freshMax");
		maxChild.increment("freshMax");
		map.mergeMaxInPlace(maxChild);
		assertEquals(7, map.count(null));
		assertEquals(5, map.count("k5"));
		assertEquals(3, map.count("freshMax"));

		StringIntCounterMap smallMax = new StringIntCounterMap();
		smallMax.increment(null);
		smallMax.increment("k5");
		map.mergeMaxInPlace(smallMax);
		assertEquals(7, map.count(null));
		assertEquals(5, map.count("k5"));
		smallMax.mergeMaxInPlace(oneNull);
		assertEquals(1, smallMax.count(null));
		StringIntCounterMap emptyTarget = new StringIntCounterMap();
		emptyTarget.increment("k");
		emptyTarget.mergeMaxInPlace(oneNull);
		StringIntCounterMap hiChild = new StringIntCounterMap();
		for (int i = 0; i < 3; i++) hiChild.increment("k");
		emptyTarget.mergeMaxInPlace(hiChild);
		assertEquals(1, emptyTarget.count(null));
		assertEquals(3, emptyTarget.count("k"));
		smallMax.mergeMinInPlace(oneNull);
		assertEquals(1, smallMax.count(null));
		FrequencySet<String> fsDirect = new FrequencySet<String>();
		fsDirect.add("x");
		fsDirect.add("x");
		assertEquals(2, fsDirect.count("x"));

		StringIntCounterMap minBase = new StringIntCounterMap();
		minBase.increment(null);
		minBase.increment(null);
		minBase.increment("k");
		minBase.increment("k");
		minBase.increment("onlyInBase");
		StringIntCounterMap minChild = new StringIntCounterMap();
		minChild.increment(null);
		minChild.increment("k");
		minChild.increment("k");
		minChild.increment("k");
		minBase.mergeMinInPlace(minChild);
		assertEquals(1, minBase.count(null));
		assertEquals(2, minBase.count("k"));
		assertEquals(0, minBase.count("onlyInBase"));

		StringIntCounterMap noNull = new StringIntCounterMap();
		noNull.increment("k");
		minBase.mergeMinInPlace(noNull);
		FrequencySet<String> fs = minBase.toFrequencySet();
		assertFalse(fs.containsKey(null) || fs.containsKey("onlyInBase"));
		assertEquals(1, fs.count("k"));

		// Symmetry across alternative order
		StringIntCounterMap ab = new StringIntCounterMap(), ba = new StringIntCounterMap();
		StringIntCounterMap abCopy = new StringIntCounterMap(), baCopy = new StringIntCounterMap();
		ab.increment("A");
		ba.increment("B");
		abCopy.increment("A");
		baCopy.increment("B");
		ab.mergeMinInPlace(ba);
		baCopy.mergeMinInPlace(abCopy);
		assertEquals(ab.toFrequencySet().keySet(), baCopy.toFrequencySet().keySet());

		map.clear();
		assertTrue(map.isEmpty() && map.size() == 0 && map.count(null) == 0);
	}

	@Test
	public void testDirectElementFrequenciesDeepNestingSentinelAndLexerCallbacks() throws Exception {
		StringBuilder nested = new StringBuilder("grammar DeepFreq; s : ");
		for (int i = 0; i < 20; i++) nested.append('(');
		nested.append("A | B");
		for (int i = 0; i < 20; i++) nested.append(')');
		nested.append(" ; A : 'a' ; B : 'b' ;");
		Grammar g = buildGrammar(nested.toString());
		AltAST alt = (AltAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);

		Tuple2<FrequencySet<String>, FrequencySet<String>> res = DirectElementFrequencies.computeForAlt(g, alt);
		assertEquals(1, res.getItem2().count("A"));
		assertEquals(1, res.getItem2().count("B"));
		assertEquals(0, res.getItem1().count("A"));

		ElementFrequenciesVisitor legacy = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), alt));
		legacy.outerAlternative();
		assertEquals(legacy.getMinFrequencies(), res.getItem1());
		assertEquals(legacy.peekFrequencies(), res.getItem2());

		// Direct callbacks: tokenRef on MIN_SENTINEL, enterElement/exitElement on MIN_SENTINEL,
		// SUPPRESS_ACCESSOR, non-options ruleRef, and lexer subrule callbacks (+, ?, *)
		DirectElementFrequencies def0 = newInstance(DirectElementFrequencies.class, new Class<?>[]{Grammar.class}, g);
		TerminalAST tokA = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A"));
		def0.tokenRef(tokA);
		assertEquals(1, ((StringIntCounterMap[]) getField(def0, "freqStack"))[0].count("A"));

		DirectElementFrequencies def = newInstance(DirectElementFrequencies.class, new Class<?>[]{Grammar.class}, g);
		def.enterElement(alt);
		def.tokenRef(tokA);
		def.exitElement(alt);
		StringIntCounterMap[] fStack = (StringIntCounterMap[]) getField(def, "freqStack");
		StringIntCounterMap[] mStack = (StringIntCounterMap[]) getField(def, "minStack");
		assertEquals(0, ((Integer) getField(def, "top")).intValue());
		assertEquals(1, fStack[0].count("A"));
		assertEquals(1, mStack[0].count("A"));

		RuleRefAST suppressed = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "s"));
		suppressed.setOption(LeftFactoringRuleTransformer.SUPPRESS_ACCESSOR, ast(ANTLRParser.ID, "true"));
		def.ruleRef(suppressed, null);
		assertEquals(0, fStack[0].count("s"));
		def.ruleRef(ast(ANTLRParser.RULE_REF, "s"), null);
		assertEquals(1, fStack[0].count("s"));
		assertEquals(1, mStack[0].count("s"));

		def.enterLexerAlternative(alt);
		def.enterLexerElement(alt);
		def.tokenRef(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "B")));
		int elemTop = ((Integer) getField(def, "top")).intValue();
		fStack = (StringIntCounterMap[]) getField(def, "freqStack");
		mStack = (StringIntCounterMap[]) getField(def, "minStack");
		def.exitLexerSubrule(ast(ANTLRParser.POSITIVE_CLOSURE, "+"));
		assertEquals(2, fStack[elemTop].count("B"));
		assertEquals(1, mStack[elemTop].count("B"));
		def.exitLexerSubrule(ast(ANTLRParser.OPTIONAL, "?"));
		assertEquals(1, mStack[elemTop].count("B"));
		def.exitLexerSubrule(ast(ANTLRParser.CLOSURE, "*"));
		assertEquals(0, mStack[elemTop].count("B"));
		def.exitLexerElement(alt);
		def.exitLexerAlternative(alt);
		assertEquals(2, fStack[0].count("B"));
		assertEquals(0, mStack[0].count("B"));
	}

	@Test
	public void testElementFrequenciesVisitorDeepNestingLexerSuppressionAndStaticCombiners() throws Exception {
		// Null-grammar ctor smoke + deep nesting > 16 levels + MIN_SENTINEL root
		assertNotNull(new ElementFrequenciesVisitor(null, new CommonTreeNodeStream(ast(1, "ROOT"))));
		Grammar g = buildGrammar("grammar EFV; s : A 'anonLit' ; b : 'x' ; A : 'a' ; B : 'b' ;");
		ElementFrequenciesVisitor v = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.ast));

		AltAST alt = new AltAST(new CommonToken(ANTLRParser.ALT, "alt"));
		GrammarAST elem = ast(ANTLRParser.ELEMENT_OPTIONS, "el");
		TerminalAST tok = new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"));
		for (int i = 0; i < 20; i++) {
			v.enterAlternative(alt);
			v.enterElement(elem);
		}
		v.tokenRef(tok);
		for (int i = 0; i < 20; i++) {
			v.exitElement(elem);
			v.exitAlternative(alt);
		}
		assertEquals(1, v.getFrequencyStackSize());
		assertEquals(1, v.peekFrequencies().count("ID"));
		assertEquals(0, v.getMinFrequencies().count("ID"));

		ElementFrequenciesVisitor vSent = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.ast));
		vSent.tokenRef(tok);
		vSent.enterElement(elem);
		vSent.tokenRef(tok);
		vSent.exitElement(elem);
		assertEquals(1, vSent.getMinFrequencies().count("ID"));

		// blockSet with 2 tokens + non-options ruleRef + anonymous/unknown stringRef + SUPPRESS_ACCESSOR
		Grammar setG = buildGrammar("grammar SetF; s : (A | B) ; A:'a'; B:'b';");
		AltAST setAlt = (AltAST) setG.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		ElementFrequenciesVisitor efvSet = new ElementFrequenciesVisitor(
			setG, new CommonTreeNodeStream(new GrammarASTAdaptor(), setAlt));
		efvSet.outerAlternative();
		assertEquals(1, efvSet.peekFrequencies().count("A"));
		assertEquals(0, efvSet.getMinFrequencies().count("A"));

		ElementFrequenciesVisitor efv = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), g.getRule("s").ast));
		efv.ruleRef(ast(ANTLRParser.RULE_REF, "s"), null);
		assertEquals(1, efv.peekFrequencies().count("s"));
		TerminalAST anonStr = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'anonLit'"));
		anonStr.g = g;
		efv.stringRef(anonStr);
		assertEquals(0, efv.peekFrequencies().count("T__0"));
		TerminalAST unkStr = new TerminalAST(new CommonToken(ANTLRParser.STRING_LITERAL, "'neverDefined'"));
		unkStr.g = g;
		efv.stringRef(unkStr);

		RuleRefAST supRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "b"));
		supRef.setOption(LeftFactoringRuleTransformer.SUPPRESS_ACCESSOR, ast(ANTLRParser.ID, "true"));
		efv.enterLexerAlternative(alt);
		int before = efv.peekFrequencies().size();
		efv.ruleRef(supRef, null);
		assertEquals(before, efv.peekFrequencies().size());
		efv.ruleRef(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "b")), null);
		efv.exitLexerAlternative(alt);
		assertTrue(efv.getMinFrequencies().count("b") >= 1);

		// Lexer stringRef + closure/plus/optional subrules
		Grammar lg = new LexerGrammar("lexer grammar L; A : 'a' ;");
		ElementFrequenciesVisitor lv = new ElementFrequenciesVisitor(
			lg, new CommonTreeNodeStream(new GrammarASTAdaptor(), lg.ast));
		TerminalAST aNode = (TerminalAST) lg.ast.getFirstDescendantWithType(ANTLRParser.STRING_LITERAL);
		assertNotNull(aNode);
		GrammarAST closure = ast(ANTLRParser.CLOSURE, "*");
		lv.enterLexerAlternative(closure);
		lv.enterLexerElement(closure);
		lv.stringRef(aNode);
		lv.stringRef(aNode);
		lv.exitLexerElement(closure);
		lv.exitLexerSubrule(closure);
		lv.exitLexerAlternative(closure);
		String litKey = lv.peekFrequencies().keySet().iterator().next();
		assertEquals(2, lv.peekFrequencies().count(litKey));
		assertEquals(0, lv.getMinFrequencies().count(litKey));

		lv.enterLexerAlternative(alt);
		lv.enterLexerElement(alt);
		lv.tokenRef(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		lv.exitLexerSubrule(ast(ANTLRParser.POSITIVE_CLOSURE, "+"));
		assertEquals(2, lv.peekFrequencies().count("A"));
		lv.exitLexerSubrule(ast(ANTLRParser.OPTIONAL, "?"));
		lv.exitLexerElement(alt);
		lv.exitLexerAlternative(alt);

		// Protected static FrequencySet combiners + SENTINEL
		FrequencySet<String> a = new FrequencySet<String>(), b = new FrequencySet<String>();
		a.put("x", new MutableInt(3));
		a.put("y", new MutableInt(1));
		a.put("zero", new MutableInt(0));
		b.put("x", new MutableInt(1));
		b.put("y", new MutableInt(4));
		b.put("z", new MutableInt(2));
		b.put("zeroB", new MutableInt(0));
		FrequencySet<String> max = ElementFrequenciesVisitor.combineMax(a, b);
		assertTrue(max.count("x") == 3 && max.count("y") == 4 && max.count("z") == 2);
		FrequencySet<String> min = ElementFrequenciesVisitor.combineMin(a, b);
		assertTrue(min.count("x") == 1 && min.count("y") == 1 && min.containsKey("z") && min.count("z") == 0
			&& !min.containsKey("zero") && !min.containsKey("zeroB"));
		FrequencySet<String> clipped = ElementFrequenciesVisitor.combineAndClip(a, b, 2);
		assertTrue(clipped.count("x") == 2 && clipped.count("y") == 2 && clipped.count("z") == 2
			&& !clipped.containsKey("zero") && !clipped.containsKey("zeroB"));
		@SuppressWarnings("unchecked")
		FrequencySet<String> sentinel = (FrequencySet<String>) getField(efv, "SENTINEL");
		assertEquals(3, ElementFrequenciesVisitor.combineMin(a, sentinel).count("x"));
	}

	public static final class CustomTokPropRef extends org.antlr.v4.codegen.model.chunk.TokenPropertyRef {
		public CustomTokPropRef(org.antlr.v4.codegen.model.decl.StructDecl ctx, String label) { super(ctx, label); }
	}

	public static final class CustomRulePropRef extends org.antlr.v4.codegen.model.chunk.RulePropertyRef {
		public CustomRulePropRef(org.antlr.v4.codegen.model.decl.StructDecl ctx, String label) { super(ctx, label); }
	}

	@Test
	public void testRuleFunctionFallbackActionTranslatorControllerParserFactoryAndSerializedAtnEdges() throws Exception {
		// 1. StringIntCounterMap.addAndClipInPlace with hasNullKey && nullCount <= clip vs > clip
		StringIntCounterMap mNull = new StringIntCounterMap();
		mNull.increment(null);
		mNull.addAndClipInPlace(new StringIntCounterMap(), 2);
		assertEquals(1, mNull.count(null));

		// 2. RuleFunction: collectNonPredRefsBfs with PredAST parent & null child + LegacyElementFrequenciesFallback normal return
		Grammar rfG = buildGrammar("grammar RfFallback; s : x=A { int k = $x.text.length(); } ; r : A ; A : 'a' ;");
		org.antlr.v4.codegen.CodeGenerator rfGen = new org.antlr.v4.codegen.CodeGenerator(rfG);
		org.antlr.v4.codegen.OutputModelController rfCtrl = org.antlr.v4.codegen.CodegenTestSupport.createController(rfGen, false);
		org.antlr.v4.codegen.ParserFactory rfPf = (org.antlr.v4.codegen.ParserFactory) rfCtrl.delegate;
		org.antlr.v4.tool.Rule sRule = rfG.getRule("s");
		RuleFunction rf = new RuleFunction(rfPf, sRule);

		// PredAST ancestor in collectNonPredRefsBfs -> returns immediately without collecting refs
		AltAST predChildAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		predChildAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		org.antlr.v4.tool.ast.PredAST predParent = new org.antlr.v4.tool.ast.PredAST(new CommonToken(ANTLRParser.SEMPRED, "{true}?"));
		predParent.addChild(predChildAlt);
		assertTrue(rf.getDeclsForAllElements(java.util.Collections.singletonList(predChildAlt)).isEmpty());

		// Null child in AltAST inside collectNonPredRefsBfs -> safely skipped
		AltAST nullChildAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		java.util.List<Object> rawKids = new java.util.ArrayList<Object>();
		rawKids.add(null);
		rawKids.add(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		org.antlr.v4.codegen.CodegenTestSupport.setField(nullChildAlt, "children", rawKids);
		java.util.List<GrammarAST> collected = new java.util.ArrayList<GrammarAST>();
		org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(RuleFunction.class, "collectNonPredRefsBfs",
			new Class<?>[]{AltAST.class, java.util.Deque.class, java.util.List.class},
			nullChildAlt, new java.util.ArrayDeque<GrammarAST>(), collected);
		assertEquals(1, collected.size());

		// RANGE with non-TerminalAST STRING_LITERAL triggers DirectGrammarAstWalker.UnsupportedAstShape,
		// falling back to LegacyElementFrequenciesFallback which succeeds normally (RuleFunction L649)
		AltAST fallbackAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		fallbackAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		fallbackAlt.addChild(ast(ANTLRParser.RANGE, "..",
			ast(ANTLRParser.STRING_LITERAL, "'a'"), ast(ANTLRParser.STRING_LITERAL, "'z'")));
		Tuple2<FrequencySet<String>, FrequencySet<String>> fbRes = rf.getElementFrequenciesForAlt(fallbackAlt);
		assertEquals(1, fbRes.getItem1().count("A"));
		assertEquals(1, fbRes.getItem2().count("A"));

		// 3. ActionTranslator: unclosed '{' (L171) + reflective custom property fallback (L374-375, L411-412, L436-437)
		org.antlr.v4.tool.ast.ActionAST actNode = new org.antlr.v4.tool.ast.ActionAST(new CommonToken(ANTLRParser.ACTION, "{ unclosed"));
		actNode.resolver = sRule.alt[1];
		java.util.List<org.antlr.v4.codegen.model.chunk.ActionChunk> unclosed =
			org.antlr.v4.codegen.ActionTranslator.translateAction(rfPf, rf, new CommonToken(ANTLRParser.ACTION, "{ unclosed"), actNode);
		assertFalse(unclosed.isEmpty());

		Grammar trG = buildGrammar(
			"grammar TrCust; s : x=A y=sub { $x.text; $text; $y.text; } ; sub : A ; A : 'a' ;");
		Class<? extends org.antlr.v4.codegen.model.chunk.TokenPropertyRef> origTokText =
			org.antlr.v4.codegen.ActionTranslator.tokenPropToModelMap.put("text", CustomTokPropRef.class);
		Class<? extends org.antlr.v4.codegen.model.chunk.RulePropertyRef> origThisText =
			org.antlr.v4.codegen.ActionTranslator.thisRulePropToModelMap.put("text", CustomRulePropRef.class);
		Class<? extends org.antlr.v4.codegen.model.chunk.RulePropertyRef> origRuleText =
			org.antlr.v4.codegen.ActionTranslator.rulePropToModelMap.put("text", CustomRulePropRef.class);
		try {
			org.antlr.v4.codegen.OutputModelController trCtrl =
				org.antlr.v4.codegen.CodegenTestSupport.createController(new org.antlr.v4.codegen.CodeGenerator(trG), false);
			ParserFile trModel = (ParserFile) trCtrl.buildParserOutputModel(false);
			org.antlr.v4.codegen.ParserFactory trPf = (org.antlr.v4.codegen.ParserFactory) trCtrl.delegate;
			RuleFunction trRf = trModel.parser.funcs.get(0);
			org.antlr.v4.tool.ast.ActionAST a = trG.getRule("s").actions.get(0);
			java.util.List<org.antlr.v4.codegen.model.chunk.ActionChunk> chunks =
				org.antlr.v4.codegen.ActionTranslator.translateAction(trPf, trRf, a.token, a);
			int customCount = 0;
			for (org.antlr.v4.codegen.model.chunk.ActionChunk ch : chunks) {
				if (ch instanceof CustomTokPropRef || ch instanceof CustomRulePropRef) customCount++;
			}
			assertEquals(3, customCount);
		}
		finally {
			org.antlr.v4.codegen.ActionTranslator.tokenPropToModelMap.put("text", origTokText);
			org.antlr.v4.codegen.ActionTranslator.thisRulePropToModelMap.put("text", origThisText);
			org.antlr.v4.codegen.ActionTranslator.rulePropToModelMap.put("text", origRuleText);
		}

		// 4. ParserFactory: null/non-quantifier ebnfRoot & needsImplicitLabel edges
		assertNull(rfPf.getLL1EBNFBlock(null, java.util.Collections.<CodeBlockForAlt>emptyList()));
		assertNull(rfPf.getLL1EBNFBlock(ast(ANTLRParser.ID, "x"), java.util.Collections.<CodeBlockForAlt>emptyList()));
		assertNull(rfPf.getComplexEBNFBlock(null, java.util.Collections.<CodeBlockForAlt>emptyList()));
		assertNull(rfPf.getComplexEBNFBlock(ast(ANTLRParser.ID, "x"), java.util.Collections.<CodeBlockForAlt>emptyList()));

		// 5. SerializedATN: non-compact target encoding -1 + empty raw array edge
		org.antlr.v4.codegen.CodeGenerator nonCompactGen = new org.antlr.v4.codegen.CodeGenerator(rfG) {
			@Override public org.antlr.v4.codegen.Target getTarget() {
				return new org.antlr.v4.codegen.CodegenTestSupport.ConfigurableJavaTarget(this)
					.set(org.antlr.v4.codegen.CodegenTestSupport.TargetFlag.EXACT_UTF8_ATN_SEGMENTS, false);
			}
		};
		org.antlr.v4.codegen.ParserFactory ncPf = new org.antlr.v4.codegen.ParserFactory(nonCompactGen);
		org.antlr.v4.runtime.atn.ATN smallAtn = new org.antlr.v4.runtime.atn.ATN(
			org.antlr.v4.runtime.atn.ATNType.PARSER, 1);
		org.antlr.v4.runtime.atn.RuleStartState rs = new org.antlr.v4.runtime.atn.RuleStartState();
		org.antlr.v4.runtime.atn.RuleStopState re = new org.antlr.v4.runtime.atn.RuleStopState();
		rs.stopState = re;
		rs.ruleIndex = 0;
		re.ruleIndex = 0;
		rs.addTransition(new org.antlr.v4.runtime.atn.AtomTransition(re, org.antlr.v4.runtime.Token.EOF));
		smallAtn.addState(rs);
		smallAtn.addState(re);
		smallAtn.ruleToStartState = new org.antlr.v4.runtime.atn.RuleStartState[] { rs };
		smallAtn.ruleToStopState = new org.antlr.v4.runtime.atn.RuleStopState[] { re };
		SerializedATN ncSatn = new SerializedATN(ncPf, smallAtn, java.util.Collections.singletonList("s"));
		assertFalse(ncSatn.serialized.isEmpty());
		SerializedATN cSatn = new SerializedATN(rfPf, smallAtn, java.util.Collections.singletonList("s"));
		for (int i = 0; i < cSatn.serialized.size(); i++) {
			assertNotNull(cSatn.serialized.get(i));
		}
		// Direct buildExactUtf8Segments on empty raw array
		@SuppressWarnings("unchecked")
		java.util.List<String[]> emptySegs = (java.util.List<String[]>) org.antlr.v4.codegen.CodegenTestSupport.invokeStatic(
			SerializedATN.class, "buildExactUtf8Segments",
			new Class<?>[]{int[].class, org.antlr.v4.codegen.Target.class},
			new int[0], rfGen.getTarget());
		assertEquals(1, emptySegs.size());

		// 6. DefaultOutputModelFactory @after & @finally, OutputModelController left-rec & lexer action/sempred branches
		Grammar hooksG = buildGrammar(
			"grammar HooksG;\n" +
			"a @after { int x = 1; } : A ;\n" +
			"b : A ; finally { int y = 2; }\n" +
			"c : A ; catch [RecognitionException e] { }\n" +
			"e @init { int z = 0; } : e '+' e # Add | A # Atom ;\n" +
			"eFin : eFin '+' eFin # AddF | A # AtomF ; finally { int q = 0; }\n" +
			"A : 'a' ;");
		org.antlr.v4.codegen.OutputModelController hooksCtrl =
			org.antlr.v4.codegen.CodegenTestSupport.createController(new org.antlr.v4.codegen.CodeGenerator(hooksG), false);
		ParserFile hooksPf = (ParserFile) hooksCtrl.buildParserOutputModel(false);
		assertEquals(5, hooksPf.parser.funcs.size());
	}
}
