/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.v4.Tool;
import org.antlr.v4.analysis.LeftFactoringRuleTransformer;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.ParserFactory;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.AltLabelStructDecl;
import org.antlr.v4.codegen.model.decl.CodeBlock;
import org.antlr.v4.codegen.model.decl.ContextGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextRuleGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenGetterDecl;
import org.antlr.v4.codegen.model.decl.ContextTokenListIndexedGetterDecl;
import org.antlr.v4.codegen.model.decl.Decl;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.codegen.model.decl.TokenDecl;
import org.antlr.v4.codegen.model.decl.TokenTypeDecl;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.misc.FrequencySet;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Package-scoped unit tests covering edge branches across
 * {@code org.antlr.v4.codegen.model} and {@code org.antlr.v4.codegen.model.decl}:
 * {@link RuleFunction}, {@link DirectElementFrequencies},
 * {@link ElementFrequenciesVisitor}, {@link StringIntCounterMap},
 * {@link Recognizer}, {@link Choice}, {@link LL1AltBlock},
 * {@link LL1StarBlockSingleAlt}, {@link LL1OptionalBlockSingleAlt},
 * {@link FlatActionCase}, {@link SerializedATN}, {@link SrcOp}, {@link Action},
 * {@link CodeBlock}, {@link StructDecl}, {@link AltLabelStructDecl},
 * {@link ContextGetterDecl}, {@link Decl}, {@link ListenerFile},
 * {@link VisitorFile}, and {@link OutputFile}.
 */
public class TestCovIter1CodegenModelCoverage {

	@Test
	public void testDirectElementFrequenciesDeepNestingPoolGrowthAndLexerCallbacks() throws Exception {
		// Deeply nested groups (> 16 levels) exercise freqStack/minStack growth (L80-84) and freePool growth (L72-73).
		StringBuilder nested = new StringBuilder("grammar DeepFreq; s : ");
		for (int i = 0; i < 20; i++) {
			nested.append('(');
		}
		nested.append("A | B");
		for (int i = 0; i < 20; i++) {
			nested.append(')');
		}
		nested.append(" ; A : 'a' ; B : 'b' ;");
		Grammar g = buildGrammar(nested.toString());
		AltAST alt = (AltAST) g.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		Tuple2<FrequencySet<String>, FrequencySet<String>> res = DirectElementFrequencies.computeForAlt(g, alt);
		assertNotNull(res);
		assertEquals(1, res.getItem2().count("A"));
		assertEquals(1, res.getItem2().count("B"));
		assertEquals(0, res.getItem1().count("A"));

		// Verify parity with ElementFrequenciesVisitor
		ElementFrequenciesVisitor legacy = new ElementFrequenciesVisitor(
			g, new CommonTreeNodeStream(new GrammarASTAdaptor(), alt));
		legacy.outerAlternative();
		assertEquals(legacy.getMinFrequencies(), res.getItem1());
		assertEquals(legacy.peekFrequencies(), res.getItem2());

		// Direct callback coverage: MIN_SENTINEL in popAddAndClipPair (L118-123),
		// SUPPRESS_ACCESSOR in ruleRef (L147-148), and lexer callbacks (L208-236)
		Constructor<DirectElementFrequencies> ctor = DirectElementFrequencies.class.getDeclaredConstructor(Grammar.class);
		ctor.setAccessible(true);
		DirectElementFrequencies def = ctor.newInstance(g);
		java.lang.reflect.Field freqStackField = DirectElementFrequencies.class.getDeclaredField("freqStack");
		java.lang.reflect.Field minStackField = DirectElementFrequencies.class.getDeclaredField("minStack");
		java.lang.reflect.Field topField = DirectElementFrequencies.class.getDeclaredField("top");
		freqStackField.setAccessible(true);
		minStackField.setAccessible(true);
		topField.setAccessible(true);

		// Calling enterElement/exitElement when minStack[0] == MIN_SENTINEL hits L118-123
		def.enterElement(alt);
		def.tokenRef(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "A")));
		def.exitElement(alt);
		StringIntCounterMap[] fStack = (StringIntCounterMap[]) freqStackField.get(def);
		StringIntCounterMap[] mStack = (StringIntCounterMap[]) minStackField.get(def);
		assertEquals(0, topField.getInt(def));
		assertEquals(1, fStack[0].count("A"));
		assertEquals(1, mStack[0].count("A"));

		// ruleRef with SUPPRESS_ACCESSOR=true returns early without incrementing "s" (L147-148)
		RuleRefAST suppressedRef = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "s"));
		suppressedRef.setOption(LeftFactoringRuleTransformer.SUPPRESS_ACCESSOR,
			new GrammarAST(new CommonToken(ANTLRParser.ID, "true")));
		def.ruleRef(suppressedRef, null);
		assertEquals("SUPPRESS_ACCESSOR must suppress frequency count", 0, fStack[0].count("s"));
		assertEquals("SUPPRESS_ACCESSOR must suppress min count", 0, mStack[0].count("s"));

		// ruleRef with non-GrammarASTWithOptions AST increments both freq and min stacks
		def.ruleRef(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "s")), null);
		assertEquals(1, fStack[0].count("s"));
		assertEquals(1, mStack[0].count("s"));

		// Lexer callbacks (enter/exitLexerAlternative, enter/exitLexerElement, exitLexerSubrule for +, ?, *)
		def.enterLexerAlternative(alt);
		def.enterLexerElement(alt);
		def.tokenRef(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "B")));
		int elemTop = topField.getInt(def);
		fStack = (StringIntCounterMap[]) freqStackField.get(def);
		mStack = (StringIntCounterMap[]) minStackField.get(def);
		assertEquals(1, fStack[elemTop].count("B"));
		assertEquals(1, mStack[elemTop].count("B"));
		// POSITIVE_CLOSURE (+) sets freq to 2 while keeping min at 1
		def.exitLexerSubrule(new GrammarAST(new CommonToken(ANTLRParser.POSITIVE_CLOSURE, "+")));
		assertEquals(2, fStack[elemTop].count("B"));
		assertEquals(1, mStack[elemTop].count("B"));
		// OPTIONAL (?) leaves freq at 2 and min unchanged in exitLexerSubrule
		def.exitLexerSubrule(new GrammarAST(new CommonToken(ANTLRParser.OPTIONAL, "?")));
		assertEquals(2, fStack[elemTop].count("B"));
		assertEquals(1, mStack[elemTop].count("B"));
		// CLOSURE (*) sets freq to 2 and clears min to 0
		def.exitLexerSubrule(new GrammarAST(new CommonToken(ANTLRParser.CLOSURE, "*")));
		assertEquals(2, fStack[elemTop].count("B"));
		assertEquals(0, mStack[elemTop].count("B"));
		def.exitLexerElement(alt);
		def.exitLexerAlternative(alt);
		assertEquals(0, topField.getInt(def));
		assertEquals(2, fStack[0].count("B"));
		assertEquals(0, mStack[0].count("B"));

		// ElementFrequenciesVisitor.combineMin with SENTINEL as second arg (L194-195) & blockSet with 2 tokens (L322-324)
		Grammar setG = buildGrammar("grammar SetFreq; s : (A | B) ; A : 'a' ; B : 'b' ;");
		AltAST setAlt = (AltAST) setG.getRule("s").ast.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
		ElementFrequenciesVisitor efv = new ElementFrequenciesVisitor(
			setG, new CommonTreeNodeStream(new GrammarASTAdaptor(), setAlt));
		efv.outerAlternative();
		assertEquals(1, efv.peekFrequencies().count("A"));
		assertEquals(0, efv.getMinFrequencies().count("A"));
		FrequencySet<String> nonEmpty = new FrequencySet<String>();
		nonEmpty.add("A");
		java.lang.reflect.Field sentField = ElementFrequenciesVisitor.class.getDeclaredField("SENTINEL");
		sentField.setAccessible(true);
		@SuppressWarnings("unchecked")
		FrequencySet<String> sentinel = (FrequencySet<String>) sentField.get(null);
		FrequencySet<String> minWithSent = ElementFrequenciesVisitor.combineMin(nonEmpty, sentinel);
		assertEquals(1, minWithSent.count("A"));
	}

	@Test
	public void testStringIntCounterMapAllNullKeyClipMergeAndOverflowBranches() {
		StringIntCounterMap m1 = new StringIntCounterMap();
		assertTrue(m1.isEmpty());
		// Null key present makes isEmpty() false
		m1.increment(null);
		assertFalse(m1.isEmpty());
		m1.increment(null);
		m1.increment(null); // nullCount == 3 (> 2 -> uncapped)
		assertEquals(3, m1.count(null));

		// toFrequencySet includes null key when nullCount > 0 (L266-268)
		FrequencySet<String> fs = m1.toFrequencySet();
		assertEquals(3, fs.count(null));

		// addAndClipInPlace with clip=2 (clips nullCount) and clip=5 (uncapped=true)
		StringIntCounterMap child = new StringIntCounterMap();
		child.increment(null);
		child.increment("a");
		child.increment("b");
		m1.addAndClipInPlace(child, 2);
		assertEquals(2, m1.count(null));
		assertEquals(1, m1.count("a"));

		// addAndClipInPlace with clip=5 sets uncapped=true (L187) and clipExisting with clip=3 sets uncapped=true (L203)
		StringIntCounterMap m2 = new StringIntCounterMap();
		m2.increment(null);
		m2.increment("x");
		m2.addAndClipInPlace(child, 5);
		assertEquals(2, m2.count(null));
		m2.addAndClipInPlace(child, 3);
		assertEquals(3, m2.count(null));

		// mergeMaxInPlace with child having nullCount > 2 and key count > 2 overwriting existing smaller count (L211, L226-227)
		StringIntCounterMap big = new StringIntCounterMap();
		big.increment(null);
		big.increment(null);
		big.increment(null);
		big.increment("k");
		big.increment("k");
		big.increment("k");

		StringIntCounterMap target = new StringIntCounterMap();
		target.increment("k");
		target.mergeMaxInPlace(big);
		assertEquals(3, target.count(null));
		assertEquals(3, target.count("k"));
		// Merge smaller into larger (false branch of otherCount > counts[slot])
		StringIntCounterMap small = new StringIntCounterMap();
		small.increment(null);
		small.increment("k");
		target.mergeMaxInPlace(small);
		assertEquals(3, target.count("k"));

		// mergeMinInPlace with null keys (child has null vs child lacks null; child smaller vs larger)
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

		// Merge with child having NO null key -> nullCount drops to 0
		StringIntCounterMap noNull = new StringIntCounterMap();
		noNull.increment("k");
		minBase.mergeMinInPlace(noNull);
		assertEquals(0, minBase.count(null));
		assertEquals(1, minBase.count("k"));
		// Now nullCount==0 and onlyInBase==0 are omitted by toFrequencySet()
		FrequencySet<String> cleaned = minBase.toFrequencySet();
		assertEquals(0, cleaned.count(null));
		assertEquals(0, cleaned.count("onlyInBase"));
		assertEquals(1, cleaned.count("k"));
	}

	@Test
	public void testRuleFunctionEdgeBranchesModifiersFallbackAndOverloads() throws Exception {
		Grammar g = buildGrammar(
			"grammar RfCov;\n" +
			"start[int a] returns [int r] locals [int loc] : sub A B ;\n" +
			"sub : A # LblA | B # LblB ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		final List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
		g.tool.removeListeners();
		g.tool.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { errs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});

		// 1. Rule with modifiers (L135-137) + target with supportsOverloadedMethods() == false (L418, L428)
		Rule startRule = g.getRule("start");
		startRule.modifiers = Collections.singletonList(new GrammarAST(new CommonToken(ANTLRParser.PUBLIC, "public")));
		CodeGenerator noOverloadGen = new CodeGenerator(g) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					@Override public boolean supportsOverloadedMethods() { return false; }
				};
			}
		};
		ParserFactory noOvPf = new ParserFactory(noOverloadGen);
		OutputModelController noOvCtrl = new OutputModelController(noOvPf);
		noOvPf.setController(noOvCtrl);
		RuleFunction startRf = new RuleFunction(noOvPf, startRule);
		assertEquals(Collections.singletonList("public"), startRf.modifiers);

		// getDeclForAltElement with RULE_VARIANT_DELIMITER ("$lf$") and supportsOverloadedMethods == false (L408-409, L418, L428)
		GrammarAST startBlk = (GrammarAST) startRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		GrammarAST ruleRefAst = (GrammarAST) startBlk.getFirstDescendantWithType(ANTLRParser.RULE_REF);
		GrammarAST tokRefAst = (GrammarAST) startBlk.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);
		List<Decl> ruleListDecls = startRf.getDeclForAltElement(ruleRefAst, "sub" + ATNSimulator.RULE_VARIANT_DELIMITER + "1", true, false);
		assertEquals(1, ruleListDecls.size());
		List<Decl> tokListDecls = startRf.getDeclForAltElement(tokRefAst, "A" + ATNSimulator.RULE_VARIANT_DELIMITER + "1", true, false);
		assertEquals(1, tokListDecls.size());

		// 2. getEffectiveRuleContext / getEffectiveAltLabelContexts (L187-192, L201-206)
		Rule subRule = g.getRule("sub");
		final RuleFunction selfMissing = new RuleFunction(noOvPf, subRule);
		selfMissing.ruleCtx = null;
		selfMissing.altLabelCtxs = null;
		// When controller.rule returns a different RuleFunction with valid contexts, delegates cleanly
		assertNotNull(selfMissing.getEffectiveRuleContext(noOvCtrl));
		assertNotNull(selfMissing.getEffectiveAltLabelContexts(noOvCtrl));
		// When controller.rule returns `this`, throws IllegalStateException (L188, L202)
		OutputModelController selfCtrl = new OutputModelController(noOvPf) {
			@Override public RuleFunction rule(Rule r) { return selfMissing; }
		};
		try {
			selfMissing.getEffectiveRuleContext(selfCtrl);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("effective context"));
		}
		try {
			selfMissing.getEffectiveAltLabelContexts(selfCtrl);
			fail("Expected IllegalStateException");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("effective context"));
		}
		// Custom baseContext rule with args -> throws UnsupportedOperationException (L170-171)
		Grammar bcG = buildGrammar("grammar BcCov; base : A ; derived options { baseContext = base; } : A ; A : 'a' ;");
		Rule derived = bcG.getRule("derived");
		derived.args = startRule.args;
		CodeGenerator bcGen = new CodeGenerator(bcG);
		ParserFactory bcPf = new ParserFactory(bcGen);
		bcPf.setController(new OutputModelController(bcPf));
		try {
			new RuleFunction(bcPf, derived);
			fail("Expected UnsupportedOperationException for customized fields on custom baseContext");
		}
		catch (UnsupportedOperationException expected) {
			assertTrue(expected.getMessage().contains("customized fields"));
		}

		// 3. SUPPRESS_ACCESSOR on ruleRef -> altCount == 0 -> suppress.add(refLabelName) (L292-294, L316-317)
		RuleRefAST supRef = (RuleRefAST) ruleRefAst.dupNode();
		supRef.setOption(LeftFactoringRuleTransformer.SUPPRESS_ACCESSOR,
			new GrammarAST(new CommonToken(ANTLRParser.ID, "true")));
		AltAST supAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		supAlt.addChild(supRef);
		assertTrue(startRf.getDeclsForAllElements(Collections.singletonList(supAlt)).isEmpty());

		// 4. getElementFrequenciesForAlt fallback to LegacyElementFrequenciesFallback on malformed AST (L380-401)
		AltAST malformedAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		malformedAlt.addChild(new GrammarAST(new CommonToken(ANTLRParser.INT, "99"))); // unknown element type
		java.io.PrintStream prevErr = System.err;
		System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream()));
		try {
			Tuple2<FrequencySet<String>, FrequencySet<String>> fbRes = startRf.getElementFrequenciesForAlt(malformedAlt);
			assertNotNull(fbRes);
			// Non-ALT node falls back to LegacyElementFrequenciesFallback and returns empty frequency pair cleanly
			AltAST emptyAlt = new AltAST(new CommonToken(ANTLRParser.INT, "0"));
			Tuple2<FrequencySet<String>, FrequencySet<String>> emptyRes = startRf.getElementFrequenciesForAlt(emptyAlt);
			assertNotNull(emptyRes);
			assertTrue(emptyRes.getItem1().isEmpty());
			assertTrue(emptyRes.getItem2().isEmpty());
		}
		finally {
			System.setErr(prevErr);
		}
	}

	@Test
	public void testRecognizerPackingChoiceFlatActionSerializedAtnAndDeclModels() throws Exception {
		Grammar g = buildGrammar(
			"grammar ModCov;\n" +
			"@header { /* hdr */ }\n" +
			"s : A # AltOne | B # AltTwo ;\n" +
			"optR : (A)? (A B)? ;\n" +
			"starR : (A)* (A B)* ;\n" +
			"A : 'a' ; B : 'b' ;\n");
		CodeGenerator gen = new CodeGenerator(g);
		ParserFactory factory = new ParserFactory(gen);
		OutputModelController ctrl = new OutputModelController(factory);
		factory.setController(ctrl);
		ctrl.buildParserOutputModel(false);
		Rule sRule = g.getRule("s");
		RuleFunction sRf = factory.rule(sRule);
		ctrl.currentRule.push(sRf);

		// 1. Recognizer.packTargetStringLiterals & containsNulEscape edge cases (L198-275)
		Method packMethod = Recognizer.class.getDeclaredMethod("packTargetStringLiterals", List.class, int.class);
		packMethod.setAccessible(true);
		assertEquals("\"\"", packMethod.invoke(null, null, 80));
		assertEquals("\"\"", packMethod.invoke(null, Collections.emptyList(), 80));
		assertNull(packMethod.invoke(null, Collections.<String>singletonList(null), 80));
		assertNull(packMethod.invoke(null, Collections.singletonList("x"), 80)); // length < 2
		assertNull(packMethod.invoke(null, Collections.singletonList("ab"), 80)); // no quotes
		assertNull(packMethod.invoke(null, Collections.singletonList("\"\""), 80)); // empty inner
		assertNull(packMethod.invoke(null, Collections.singletonList("\"a\0b\""), 80)); // raw NUL (L257-258)
		assertNull(packMethod.invoke(null, Collections.singletonList("\"a\\0b\""), 80)); // octal \0 (L262-263)
		assertNull(packMethod.invoke(null, Collections.singletonList("\"a\\uuuu0000b\""), 80)); // multi-u \u0000 (L267-273)
		assertNotNull(packMethod.invoke(null, Collections.singletonList("\"a\\u0041b\\n\""), 80)); // safe unicode & escape
		// Over-20000-char literal triggers size guard (L232)
		char[] huge = new char[20005];
		Arrays.fill(huge, 'a');
		assertNull(packMethod.invoke(null, Collections.singletonList("\"" + new String(huge) + "\""), 80));

		// 2. FlatActionCase edge cases (null action, empty chunks, newline, CR, // comment, non-compact target)
		assertFalse(new FlatActionCase(factory, 0, null).singleLine);
		Action emptyAct = new Action(factory, (ActionAST) null);
		emptyAct.chunks = Collections.emptyList();
		assertFalse(new FlatActionCase(factory, 0, emptyAct).singleLine);
		Action crAct = new Action(factory, (ActionAST) null);
		crAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "a();\rb();"));
		assertFalse(new FlatActionCase(factory, 0, crAct).singleLine);
		Action commentAct = new Action(factory, (ActionAST) null);
		commentAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, "a(); // c"));
		assertFalse(new FlatActionCase(factory, 0, commentAct).singleLine);
		Action nullTextAct = new Action(factory, (ActionAST) null);
		nullTextAct.chunks = Collections.<ActionChunk>singletonList(new ActionText(null, null));
		assertFalse(new FlatActionCase(factory, 0, nullTextAct).singleLine);

		// 3. AltLabelStructDecl equals & hashCode (L43, L48-51)
		AltLabelStructDecl a1 = new AltLabelStructDecl(factory, sRule, "AltOne");
		AltLabelStructDecl a2 = new AltLabelStructDecl(factory, sRule, "AltOne");
		AltLabelStructDecl a3 = new AltLabelStructDecl(factory, sRule, "AltTwo");
		assertEquals(a1.hashCode(), a2.hashCode());
		assertTrue(a1.equals(a1));
		assertTrue(a1.equals(a2));
		assertFalse(a1.equals(a3));
		assertFalse(a1.equals("not-a-struct"));

		// 4. StructDecl (TokenTypeDecl + addExtensionMember + implementInterface + isEmpty)
		StructDecl sd = new StructDecl(factory, sRule);
		assertTrue(sd.isEmpty());
		sd.addDecl(new TokenTypeDecl(factory, "_la"));
		assertFalse(sd.isEmpty());
		sd.addExtensionMember(new Action(factory, (ActionAST) null));
		assertEquals(1, sd.extensionMembers.size());
		sd.implementInterface(new Action(factory, (ActionAST) null));
		sd.implementInterface(new Action(factory, (ActionAST) null));
		assertEquals(2, sd.interfaces.size());

		// 5. ContextGetterDecl & Decl equals edge branches (exact equality across arg types and names)
		ContextTokenGetterDecl tg1 = new ContextTokenGetterDecl(factory, "A", false);
		ContextTokenGetterDecl tg2 = new ContextTokenGetterDecl(factory, "A", false);
		ContextTokenGetterDecl tgDiffName = new ContextTokenGetterDecl(factory, "B", false);
		ContextTokenListIndexedGetterDecl tgIndexed = new ContextTokenListIndexedGetterDecl(factory, "A");
		ContextRuleGetterDecl rg1 = new ContextRuleGetterDecl(factory, "A", "AContext", false);
		TokenDecl td = new TokenDecl(factory, "A");
		assertTrue(tg1.equals(tg1));
		assertTrue(tg1.equals(tg2));
		assertTrue("Same name and empty arg type compare equal in ContextGetterDecl", tg1.equals(rg1));
		assertFalse("Different arg type ('int' vs '') must not compare equal", tg1.equals(tgIndexed));
		assertFalse("Different name must not compare equal", tg1.equals(tgDiffName));
		assertFalse(tg1.equals("str"));
		assertFalse(tg1.equals(td));
		assertFalse(td.equals("str"));
		assertFalse(td.equals(tg1));

		// 6. CodeBlock addLocalDecl / addPreambleOp / addOp / insertOp / addOps when lists start null vs non-null
		CodeBlock cb = new CodeBlock(factory);
		cb.addLocalDecl(td);
		cb.addLocalDecl(new TokenDecl(factory, "B"));
		cb.addPreambleOp(new CaptureNextToken(factory, "p1"));
		cb.addPreambleOp(new CaptureNextToken(factory, "p2"));
		cb.addOp(new CaptureNextToken(factory, "o1"));
		cb.insertOp(0, new CaptureNextToken(factory, "o0"));
		cb.addOps(Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "o2")));
		assertEquals(3, cb.ops.size());
		CodeBlock cb2 = new CodeBlock(factory);
		cb2.insertOp(0, new CaptureNextToken(factory, "first"));
		CodeBlock cb3 = new CodeBlock(factory);
		cb3.addOps(Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "bulk")));
		assertEquals(1, cb2.ops.size());
		assertEquals(1, cb3.ops.size());

		// 7. SrcOp.getOuterMostAltCodeBlock & getContextName edge paths (L39-40, L55-56)
		CodeBlockForOuterMostAlt oa = new CodeBlockForOuterMostAlt(factory, sRule.alt[1]);
		oa.altLabel = "AltOne";
		assertSame(oa, oa.getOuterMostAltCodeBlock());
		assertEquals("AltOne", oa.getContextName());
		oa.altLabel = null;
		assertEquals("s", oa.getContextName());

		// 8. Action(factory, ctx, String) with rf != null (L43-45) and rf == null (L48-50)
		Action withRfAction = new Action(factory, sRf.ruleCtx, "int y = 2;");
		assertEquals(1, withRfAction.chunks.size());
		ctrl.currentRule.clear();
		Action noRfAction = new Action(factory, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int x = 1; }")));
		assertNotNull(noRfAction.chunks);
		assertEquals(1, noRfAction.chunks.size());
		Action noRfStrAction = new Action(factory, sRf.ruleCtx, "int z = 3;");
		assertEquals(1, noRfStrAction.chunks.size());

		// 9. Choice.extractSingleTokenMatch edge branches (null alts, multi alts, block with locals/preamble/empty ops/2 ops)
		assertNull(Choice.extractSingleTokenMatch(null));
		assertNull(Choice.extractSingleTokenMatch(Arrays.asList(new CodeBlockForAlt(factory), new CodeBlockForAlt(factory))));
		CodeBlockForAlt blkWithLoc = new CodeBlockForAlt(factory);
		blkWithLoc.addLocalDecl(td);
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(blkWithLoc)));
		CodeBlockForAlt blkWithPre = new CodeBlockForAlt(factory);
		blkWithPre.addPreambleOp(new CaptureNextToken(factory, "p"));
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(blkWithPre)));
		CodeBlockForAlt blkEmptyOps = new CodeBlockForAlt(factory);
		blkEmptyOps.ops = Collections.emptyList();
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(blkEmptyOps)));
		CodeBlockForAlt blkOnlyNull = new CodeBlockForAlt(factory);
		blkOnlyNull.ops = Collections.<SrcOp>singletonList(null);
		assertNull(Choice.extractSingleTokenMatch(Collections.singletonList(blkOnlyNull)));

		// 10. LL1AltBlock.maybeBuildCompactAltTests edge cases (null altLookSets, nil set, >3 alts -> L63-92)
		ctrl.currentRule.push(sRf);
		GrammarAST blkAst = (GrammarAST) sRule.ast.getFirstChildWithType(ANTLRParser.BLOCK);
		LL1AltBlock ll1Alt = new LL1AltBlock(factory, blkAst,
			Arrays.asList(new CodeBlockForAlt(factory), new CodeBlockForAlt(factory)));
		ll1Alt.altTests = null;
		ll1Alt.maybeBuildCompactAltTests(factory, blkAst, null, 2);
		assertNull(ll1Alt.altTests);
		ll1Alt.maybeBuildCompactAltTests(factory, blkAst, new IntervalSet[]{new IntervalSet(), IntervalSet.of(1)}, 2);
		assertNull(ll1Alt.altTests);
		ll1Alt.maybeBuildCompactAltTests(factory, blkAst, new IntervalSet[]{IntervalSet.of(1), IntervalSet.of(2)}, 4);
		assertNull(ll1Alt.altTests);

		// 11. LL1StarBlockSingleAlt / LL1OptionalBlockSingleAlt / OptionalBlock / StarBlock edge cases
		GrammarAST starAst = (GrammarAST) g.getRule("starR").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		LL1StarBlockSingleAlt ll1Star = new LL1StarBlockSingleAlt(factory, starAst, Collections.singletonList(new CodeBlockForAlt(factory)));
		ll1Star.iteration = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "it"));
		assertNull(ll1Star.getFusedIterSyncLaVar());
		ll1Star.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(factory, "pr"));
		assertNull(ll1Star.getFusedSyncLaVar());

		// 12. OutputFile.normalizeGrammarFileName(null), ListenerFile/VisitorFile genPackage & scoped header
		assertNull(OutputFile.normalizeGrammarFileName(null));
		assertEquals("a/b/T.g4", OutputFile.normalizeGrammarFileName("a\\b\\T.g4"));
		g.tool.genPackage = "org.example.pkg";
		ListenerFile lf = new ListenerFile(factory, "ModCovListener.java");
		VisitorFile vf = new VisitorFile(factory, "ModCovVisitor.java");
		assertEquals("org.example.pkg", lf.genPackage);
		assertEquals("org.example.pkg", vf.genPackage);
		assertNotNull(lf.header);
		assertNotNull(vf.header);
		// Scoped @parser::header must be omitted from ListenerFile and VisitorFile (ast.getScope() != null)
		Grammar scopedG = buildGrammar("grammar ScopedHdr; @parser::header { /* parser-only */ } s : A ; A : 'a' ;");
		CodeGenerator scopedGen = new CodeGenerator(scopedG);
		ParserFactory scopedPf = new ParserFactory(scopedGen);
		scopedPf.setController(new OutputModelController(scopedPf));
		assertNull(new ListenerFile(scopedPf, "ScopedHdrListener.java").header);
		assertNull(new VisitorFile(scopedPf, "ScopedHdrVisitor.java").header);

		// 13. SerializedATN.buildExactUtf8Segments covering 0 (2B), 0x41 (1B), 0x100 (2B), 0x1000 (3B), -1 (0xFFFF, 3B), and >65535 split
		Method buildSegs = SerializedATN.class.getDeclaredMethod("buildExactUtf8Segments", int[].class, List.class);
		buildSegs.setAccessible(true);
		int[] raw = new int[23000];
		List<String> enc = new ArrayList<String>(raw.length);
		for (int i = 0; i < raw.length; i++) {
			int v = (i == 0) ? 0 : (i == 1 ? 0x41 : (i == 2 ? 0x100 : (i == 3 ? -1 : 0x1000)));
			raw[i] = v;
			enc.add("x");
		}
		@SuppressWarnings("unchecked")
		List<String[]> segs = (List<String[]>) buildSegs.invoke(null, raw, enc);
		assertTrue("Expected >1 UTF-8 segment for >65535 bytes", segs.size() >= 2);
		// Empty raw array hits lines.isEmpty() at L69
		@SuppressWarnings("unchecked")
		List<String[]> emptySegs = (List<String[]>) buildSegs.invoke(null, new int[0], Collections.<String>emptyList());
		assertEquals(1, emptySegs.size());
	}

	private static Grammar buildGrammar(String grammarText) throws Exception {
		Tool tool = new Tool();
		Grammar g = tool.createGrammar(tool.parseGrammarFromString(grammarText));
		g.fileName = g.name + ".g4";
		tool.process(g, false);
		assertEquals("Unexpected grammar errors for " + g.name, 0, tool.getNumErrors());
		return g;
	}
}
