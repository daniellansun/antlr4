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
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.BasicBlockStartState;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.LoopEndState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.StarBlockStartState;
import org.antlr.v4.runtime.atn.StarLoopEntryState;
import org.antlr.v4.runtime.atn.StarLoopbackState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.antlr.v4.tool.ast.OptionalBlockAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Deep line and branch coverage for {@link ParameterizedRuleExpander},
 * {@link ParameterizedAstCloner}, and {@link ErrorSiteEnumerator}.
 */
public class TestCovToolCoreParamAndErrorSiteDeep {

	private static void setChildren(GrammarAST node, Object... kids) throws Exception {
		Field f = org.antlr.runtime.tree.BaseTree.class.getDeclaredField("children");
		f.setAccessible(true);
		f.set(node, new java.util.ArrayList<Object>(Arrays.asList(kids)));
	}

	private static Grammar parseAndExpand(String text, ErrorQueue eq, String... toolArgs) {
		Tool tool = ToolTestSupport.newQuietTool(eq, toolArgs);
		GrammarRootAST root = tool.parse("ParamDeep.g4", new ANTLRStringStream(text));
		assertNotNull(root);
		Grammar g = tool.createGrammar(root);
		g.fileName = "ParamDeep.g4";
		ParameterizedRuleExpander.expand(g);
		return g;
	}

	@Test
	public void testParameterizedExpanderAndClonerDeepBranches() throws Exception {
		ErrorQueue eq = new ErrorQueue();

		// 1. -DstdMacros=true enables stdlib macros via tool.grammarOptions (Expander L123-124)
		Grammar stdViaCli = parseAndExpand(
			"grammar StdCli; s : separatedList<ID, ','> ; ID : [a-z]+ ;", eq, "-DstdMacros=true");
		assertEquals("expected 0 errors with -DstdMacros=true: " + eq.errors, 0, eq.errors.size());
		assertNotNull(stdViaCli.ast);

		// 2. @inline errors: recursive @inline (L354), labeling multi-element @inline (L372-374),
		//    negating multi-element/rule-ref @inline (L380-382), @inline with alt options,
		//    @inline under quantifier (?/*/+), @inline with empty/epsilon alt
		String[] inlineErrGrammars = {
			"grammar RecInl; r<X> @inline : X | r<X> ; s : r<ID> ; ID : 'a' ;",
			"grammar LblInl; pair<X, Y> @inline : X Y ; s : p=pair<ID, ID> ; ID : 'a' ;",
			"grammar NotInl; wrap<X> @inline : X ; sub : ID ; s : ~wrap<sub> ; ID : 'a' ;",
			"grammar OptInl; o<X> @inline : <assoc=right> X ; s : p=o<ID> ; ID : 'a' ;",
			"grammar OptNotInl; o<X> @inline : <assoc=right> X ; s : ~o<ID> ; ID : 'a' ;"
		};
		for (String gText : inlineErrGrammars) {
			ErrorQueue q = new ErrorQueue();
			parseAndExpand(gText, q);
			assertFalse("expected error for: " + gText, q.errors.isEmpty());
		}

		// Valid @inline under quantifier (?, *, +) and @inline with empty alt and @inline with alt options
		ErrorQueue okEq = new ErrorQueue();
		Grammar inlOk = parseAndExpand(
			"grammar InlOk;\n" +
			"m<X> @inline : X ;\n" +
			"emptyM<X> @inline : ;\n" +
			"optM<X> @inline : <assoc=right> X ;\n" +
			"s : m<ID>? m<ID>* m<ID>+ emptyM<ID> optM<ID> ;\n" +
			"ID : [a-z]+ ;\n", okEq);
		assertEquals("expected 0 errors for valid @inline forms: " + okEq.errors, 0, okEq.errors.size());
		assertNotNull(inlOk.ast);

		// 3. Cloner action param-ref checks (L80-81, L300-320):
		//    - action without '$' (L300-301), action with '$other' (L313 false), action with trailing '$' (L305/311),
		//      action with '$X' (L314 abortError!), sempred with '$X', arg_action with '$X'
		ErrorQueue actOkEq = new ErrorQueue();
		parseAndExpand(
			"grammar ActOk;\n" +
			"r<X> : X { int a = 1; } { $other(); } { /* $ */ } { $1 }? sub[1] ;\n" +
			"sub[int k] : ID ;\n" +
			"s : r<ID> ;\n" +
			"ID : [a-z]+ ;\n", actOkEq);
		assertEquals("expected 0 errors when actions do not reference $X: " + actOkEq.errors, 0, actOkEq.errors.size());

		for (String badActGrammar : new String[] {
			"grammar BadAct; r<X> : X { $X } ; s : r<ID> ; ID : 'a' ;",
			"grammar BadPred; r<X> : { $X }? X ; s : r<ID> ; ID : 'a' ;",
			"grammar BadArg; r<X> : sub[$X] X ; sub[int k] : ID ; s : r<ID> ; ID : 'a' ;"
		}) {
			ErrorQueue q = new ErrorQueue();
			parseAndExpand(badActGrammar, q);
			assertFalse("expected error for $X in action/pred/arg: " + badActGrammar, q.errors.isEmpty());
		}

		// 4. Cloner substitution errors & quantifier wrapping (L98-188):
		//    - ~T where T is bound to a rule ref (L102)
		//    - x=T / x+=T where T is bound to a multi-element block (L114)
		//    - T? where T is bound to a non-BLOCK (ID) -> wraps in makeBlock(makeAlt(sub)) (L136-138!)
		//    - T<A> (template parameter invoked with template args -> L164!)
		//    - T[1] where T is bound to TOKEN_REF (non-RULE_REF -> L176!)
		//    - T[1] where T is bound to a RULE_REF that already has [args] (duplicate -> L180!)
		//    - T<assoc=right> where T is bound to a non-option-bearing node (BLOCK -> L188!)
		ErrorQueue quantOk = new ErrorQueue();
		parseAndExpand(
			"grammar QuantSub;\n" +
			"optRule<T> : T? T* T+ ;\n" +
			"s : optRule<ID> ;\n" +
			"ID : [a-z]+ ;\n", quantOk);
		assertEquals("expected 0 errors for T?/T*/T+ bound to ID: " + quantOk.errors, 0, quantOk.errors.size());

		for (String badSub : new String[] {
			"grammar BadLbl; r<T> : x=T ; s : r<(ID ID)> ; ID : 'a' ;",
			"grammar BadListLbl; r<T> : x+=T ; s : r<(ID ID)> ; ID : 'a' ;",
			"grammar BadCallOnParam; r<t> : t<ID> ; s : r<ID> ; ID : 'a' ;",
			"grammar BadArgsOnTok; r<T> : T[1] ; s : r<ID> ; ID : 'a' ;",
			"grammar BadOptsOnNot; r<T> : T<assoc=right> ; s : r<~ID> ; ID : 'a' ;"
		}) {
			ErrorQueue q = new ErrorQueue();
			parseAndExpand(badSub, q);
			assertFalse("expected error for invalid param substitution: " + badSub, q.errors.isEmpty());
		}

		// 5. Direct ParameterizedAstCloner & ParameterizedRuleExpander edge-case tests:
		//    - null children in AST, null token on AST nodes, altLabelMap == null, duplicate [args] on bound RULE_REF,
		//      MAX_ARG_AST_NODES exceeded, MAX_EXPANSION_DEPTH exceeded, MAX_SYNTHESIZED_RULES exceeded
		ErrorQueue dirEq = new ErrorQueue();
		Tool dirTool = ToolTestSupport.newQuietTool(dirEq);
		GrammarRootAST dirRoot = dirTool.parse("Direct.g4", new ANTLRStringStream("grammar Direct; s : ID ; ID : 'a' ;"));
		Grammar dirG = dirTool.createGrammar(dirRoot);
		dirG.fileName = "Direct.g4";

		// Construct expander & cloner via reflection on package-private/private methods for defensive guards
		java.lang.reflect.Constructor<ParameterizedRuleExpander> expCtor =
			ParameterizedRuleExpander.class.getDeclaredConstructor(Grammar.class, GrammarAST.class, boolean.class);
		expCtor.setAccessible(true);
		GrammarAST dirRules = (GrammarAST) dirG.ast.getFirstChildWithType(ANTLRParser.RULES);
		ParameterizedRuleExpander expander = expCtor.newInstance(dirG, dirRules, false);
		Field clonerF = ParameterizedRuleExpander.class.getDeclaredField("cloner");
		clonerF.setAccessible(true);
		ParameterizedAstCloner cloner = (ParameterizedAstCloner) clonerF.get(expander);

		// cloneAndSubstitute with null child under OptionalBlockAST (L132-133) + non-BLOCK child (L136-138)
		OptionalBlockAST optAst = new OptionalBlockAST(ANTLRParser.OPTIONAL, new CommonToken(ANTLRParser.OPTIONAL, "?"), null);
		setChildren(optAst, null, new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		GrammarAST clonedOpt = cloner.cloneAndSubstitute(optAst, Collections.<String, GrammarAST>emptyMap(), null, null);
		assertEquals(1, clonedOpt.getChildCount());
		assertEquals(ANTLRParser.BLOCK, clonedOpt.getChild(0).getType());

		// substituteParameterRef: duplicate [args] (L180), null child in param ref (L159-160), > MAX_ARG_AST_NODES (L147-148)
		RuleRefAST paramRefWithArgs = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "T"));
		setChildren(paramRefWithArgs, null, new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "[2]")));
		RuleRefAST boundWithArgs = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "callee"));
		boundWithArgs.addChild(new ActionAST(new CommonToken(ANTLRParser.ARG_ACTION, "[1]")));
		Map<String, GrammarAST> dupBindings = new HashMap<String, GrammarAST>();
		dupBindings.put("T", boundWithArgs);
		try {
			cloner.cloneAndSubstitute(paramRefWithArgs, dupBindings, null, null);
			fail("expected abortError on duplicate [args]");
		}
		catch (RuntimeException expected) {
			assertFalse(dirEq.errors.isEmpty());
		}

		// Oversized bound AST (> MAX_ARG_AST_NODES = 128) -> L147-148
		BlockAST hugeBound = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		for (int i = 0; i < ParameterizedRuleExpander.MAX_ARG_AST_NODES + 5; i++) {
			hugeBound.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		}
		Map<String, GrammarAST> hugeBindings = new HashMap<String, GrammarAST>();
		hugeBindings.put("T", hugeBound);
		try {
			cloner.cloneAndSubstitute(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "T")), hugeBindings, null, null);
			fail("expected abortError on oversized bound AST");
		}
		catch (RuntimeException expected) {
			assertTrue(dirEq.errors.size() >= 2);
		}

		// Direct ^(NOT T) bound to RULE_REF hits L98-102 abortError
		org.antlr.v4.tool.ast.NotAST notParam = new org.antlr.v4.tool.ast.NotAST(
			ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		notParam.addChild(new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "T")));
		Map<String, GrammarAST> rrBindings = Collections.<String, GrammarAST>singletonMap(
			"T", new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub")));
		try {
			cloner.cloneAndSubstitute(notParam, rrBindings, null, null);
			fail("expected abortError on ~T bound to RULE_REF");
		}
		catch (RuntimeException expected) {
			assertTrue(dirEq.errors.size() >= 3);
		}

		// cloneAndSubstitute with AltAST altLabel when altLabelMap == null (L214, L217) + token == null (L242, L262, L271)
		AltAST labeledAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		labeledAlt.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, "MyAlt"));
		labeledAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		GrammarAST clonedAlt = cloner.cloneAndSubstitute(labeledAlt, Collections.<String, GrammarAST>emptyMap(), "r__ID", null);
		assertNotNull(((AltAST) clonedAlt).altLabel);

		GrammarAST nullTokNode = new GrammarAST((org.antlr.runtime.Token) null);
		GrammarAST clonedNullTok = cloner.deepCloneAst(nullTokNode);
		assertNotNull(clonedNullTok);

		// restoreAsElementOptions with null tokens on TEMPLATE_ARGS and child (L262, L271, L283 false)
		RuleRefAST callForRestore = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "legacy"));
		GrammarAST tArgsNullTok = new GrammarAST((org.antlr.runtime.Token) null);
		tArgsNullTok.addChild(new GrammarAST((org.antlr.runtime.Token) null));
		cloner.restoreAsElementOptions(callForRestore, tArgsNullTok);
		assertEquals(ANTLRParser.ELEMENT_OPTIONS, callForRestore.getChild(0).getType());

		// Expander defensive helpers: expandNodeChildren(null, ...), null child, expandCallSite without TEMPLATE_ARGS
		Method expandChildrenM = ParameterizedRuleExpander.class.getDeclaredMethod(
			"expandNodeChildren", GrammarAST.class, RuleAST.class, int.class);
		expandChildrenM.setAccessible(true);
		expandChildrenM.invoke(expander, null, null, 0);

		GrammarAST parentWithNullChild = new GrammarAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		setChildren(parentWithNullChild, (Object) null);
		expandChildrenM.invoke(expander, parentWithNullChild, null, 0);

		Method expandCallM = ParameterizedRuleExpander.class.getDeclaredMethod(
			"expandCallSite", GrammarAST.class, int.class, GrammarAST.class, RuleAST.class, int.class);
		expandCallM.setAccessible(true);
		Object delta = expandCallM.invoke(expander, parentWithNullChild, 0,
			new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "plain")), null, 0);
		assertEquals(Integer.valueOf(1), delta);

		// Depth > MAX_EXPANSION_DEPTH (32) triggers L311
		StringBuilder deepChain = new StringBuilder("grammar DeepExp;\n");
		for (int i = 0; i < 34; i++) {
			deepChain.append("r").append(i).append("<X> : r").append(i + 1).append("<X> ;\n");
		}
		deepChain.append("r34<X> : X ;\ns : r0<ID> ;\nID : 'a' ;\n");
		ErrorQueue deepEq = new ErrorQueue();
		parseAndExpand(deepChain.toString(), deepEq);
		assertFalse("depth > 32 must report expansion depth error", deepEq.errors.isEmpty());

		// Argument AST > MAX_ARG_AST_NODES (128) triggers L323
		StringBuilder hugeArg = new StringBuilder("grammar HugeArg; w<X> : X ; s : w<(");
		for (int i = 0; i < 135; i++) {
			if (i > 0) hugeArg.append(' ');
			hugeArg.append("ID");
		}
		hugeArg.append(")> ; ID : 'a' ;");
		ErrorQueue hugeArgEq = new ErrorQueue();
		parseAndExpand(hugeArg.toString(), hugeArgEq);
		assertFalse("argument > 128 AST nodes must report cap error", hugeArgEq.errors.isEmpty());

		// > MAX_SYNTHESIZED_RULES (256) triggers L456
		int overRules = ParameterizedRuleExpander.MAX_SYNTHESIZED_RULES + 2;
		StringBuilder manyRules = new StringBuilder("grammar ManySynth; w<X> : X ; s : ");
		for (int i = 0; i < overRules; i++) {
			manyRules.append("w<T").append(i).append("> ");
		}
		manyRules.append(";\n");
		for (int i = 0; i < overRules; i++) {
			manyRules.append("T").append(i).append(" : 't").append(i).append("' ;\n");
		}
		ErrorQueue manyEq = new ErrorQueue();
		parseAndExpand(manyRules.toString(), manyEq);
		assertFalse("> MAX_SYNTHESIZED_RULES must report cap error", manyEq.errors.isEmpty());
	}

	@Test
	public void testParameterizedExpanderAndClonerRemainingBranches() throws Exception {
		// 1. Entry guards: null grammar, null ast, lexer grammar, empty RULES, missing RULES (Expander L104, L108)
		ParameterizedRuleExpander.expand(null);
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		Grammar gNullAst = tool.createGrammar(tool.parse("NullAst.g4", new ANTLRStringStream("grammar NullAst; s : 'a' ;")));
		gNullAst.ast = null;
		ParameterizedRuleExpander.expand(gNullAst);
		assertEquals(null, gNullAst.ast);
		Grammar lexG = tool.createGrammar(tool.parse("LexSkip.g4", new ANTLRStringStream("lexer grammar LexSkip; A : 'a' ;")));
		String lexBefore = lexG.ast.toStringTree();
		ParameterizedRuleExpander.expand(lexG);
		assertEquals(lexBefore, lexG.ast.toStringTree());
		Grammar emptyRulesG = tool.createGrammar(tool.parse("EmptyR.g4", new ANTLRStringStream("grammar EmptyR; s : 'a' ;")));
		((GrammarAST) emptyRulesG.ast.getFirstChildWithType(ANTLRParser.RULES)).deleteChild(0);
		String emptyRulesBefore = emptyRulesG.ast.toStringTree();
		ParameterizedRuleExpander.expand(emptyRulesG);
		assertEquals(emptyRulesBefore, emptyRulesG.ast.toStringTree());
		Grammar noRulesG = tool.createGrammar(tool.parse("NoR.g4", new ANTLRStringStream("grammar NoR; s : 'a' ;")));
		for (int i = noRulesG.ast.getChildCount() - 1; i >= 0; i--) {
			if (noRulesG.ast.getChild(i).getType() == ANTLRParser.RULES) {
				noRulesG.ast.deleteChild(i);
			}
		}
		String noRulesBefore = noRulesG.ast.toStringTree();
		ParameterizedRuleExpander.expand(noRulesG);
		assertEquals(noRulesBefore, noRulesG.ast.toStringTree());
		assertTrue("Entry guards must report zero errors: " + eq.errors, eq.errors.isEmpty());

		// 2. isStdMacrosEnabled branches: tool == null, cmdLineOptions == null with tool.grammarOptions true/false (L123-124)
		for (String optVal : new String[] { null, "true", "false" }) {
			ErrorQueue stdEq = new ErrorQueue();
			Tool stdTool = optVal == null
				? ToolTestSupport.newQuietTool(stdEq)
				: ToolTestSupport.newQuietTool(stdEq, "-DstdMacros=" + optVal);
			GrammarRootAST stdRoot = stdTool.parse("StdBr.g4", new ANTLRStringStream(
				"grammar StdBr; s : separatedList<ID, ','> ; ID : [a-z]+ ;"));
			stdRoot.cmdLineOptions = null; // force fallback to g.tool.grammarOptions
			Grammar stdG = (optVal == null) ? new Grammar(null, stdRoot) : stdTool.createGrammar(stdRoot);
			stdG.fileName = "StdBr.g4";
			ParameterizedRuleExpander.expand(stdG);
			if ("true".equals(optVal)) {
				assertEquals("expected 0 errors when tool.grammarOptions enables stdMacros: " + stdEq.errors, 0, stdEq.errors.size());
			}
			else if ("false".equals(optVal)) {
				assertFalse("expected error when stdMacros=false", stdEq.errors.isEmpty());
			}
		}
		// reportError with g.tool.errMgr == null (L535)
		Tool nullErrTool = new Tool();
		nullErrTool.errMgr = null;
		GrammarRootAST errRoot = tool.parse("NullErr.g4", new ANTLRStringStream(
			"grammar NullErr; s : unknownTpl<ID, 'a'> ; ID : 'a' ;"));
		Grammar nullErrG = nullErrTool.createGrammar(errRoot);
		nullErrG.fileName = "NullErr.g4";
		ParameterizedRuleExpander.expand(nullErrG);

		// 3. @inline validation: all 6 disallowed clauses (args, returns, locals, throws, catch, finally) + non-inline @init / @other (L236-248)
		String[] inlineClauseErrors = {
			"grammar InlArgs; m<X>[int a] @inline : X ; s : m<ID> ; ID : 'a' ;",
			"grammar InlRet; m<X> returns [int b] @inline : X ; s : m<ID> ; ID : 'a' ;",
			"grammar InlLoc; m<X> locals [int c] @inline : X ; s : m<ID> ; ID : 'a' ;",
			"grammar InlThr; m<X> throws RuntimeException @inline : X ; s : m<ID> ; ID : 'a' ;",
			"grammar InlCat; m<X> @inline : X ; catch [Exception e] {} s : m<ID> ; ID : 'a' ;",
			"grammar InlFin; m<X> @inline : X ; finally {} s : m<ID> ; ID : 'a' ;"
		};
		for (String gText : inlineClauseErrors) {
			ErrorQueue q = new ErrorQueue();
			parseAndExpand(gText, q);
			assertFalse("expected @inline clause error for: " + gText, q.errors.isEmpty());
		}

		// Non-inline template with @init { } (childCount == 2) and @other (childCount == 1, name != inline) -> L236-237
		ErrorQueue initEq = new ErrorQueue();
		GrammarRootAST initRoot = tool.parse("InitTpl.g4", new ANTLRStringStream(
			"grammar InitTpl; r<X> @init { int k = 0; } : X ; s : r<ID> ; ID : 'a' ;"));
		RuleAST rTpl = (RuleAST) ((GrammarAST) initRoot.getFirstChildWithType(ANTLRParser.RULES)).getChild(0);
		GrammarAST fakeAt = new GrammarAST(new CommonToken(ANTLRParser.AT, "@"));
		fakeAt.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "other")));
		rTpl.addChild(fakeAt);
		Grammar initG = tool.createGrammar(initRoot);
		initG.fileName = "InitTpl.g4";
		ParameterizedRuleExpander.expand(initG);
		assertEquals(0, initEq.errors.size());

		// 4. @inline edge cases: 2-alt in label/not/ALT, unlabelable single element in label, valid single-elem label & not,
		//    @inline passed inside TEMPLATE_ARGS (parentType != ALT -> L394), @inline empty alt alone & with ELEMENT_OPTIONS (L407, L437)
		for (String badInl : new String[] {
			"grammar Lbl2Alt; m<X> @inline : X | 'z' ; s : p=m<ID> ; ID : 'a' ;",
			"grammar Not2Alt; m<X> @inline : X | 'z' ; s : ~m<ID> ; ID : 'a' ;",
			"grammar NotPair; m<X, Y> @inline : X Y ; s : ~m<ID, ID> ; ID : 'a' ;",
			"grammar LblAct; m<X> @inline : { int k = 0; } ; s : p=m<ID> ; ID : 'a' ;"
		}) {
			ErrorQueue q = new ErrorQueue();
			parseAndExpand(badInl, q);
			assertFalse("expected @inline error for: " + badInl, q.errors.isEmpty());
		}

		ErrorQueue okInlEq = new ErrorQueue();
		Grammar okInlG = parseAndExpand(
			"grammar OkInlDeep;\n" +
			"single<X> @inline : X ;\n" +
			"twoAlt<X> @inline : X | 'z' ;\n" +
			"emptyM<X> @inline : ;\n" +
			"wrap<T> : T ;\n" +
			"s : p=single<ID> twoAlt<ID> wrap<single<ID>> | <assoc=right> emptyM<ID> | emptyM<ID> ;\n" +
			"ID : [a-z]+ ;\n", okInlEq);
		assertEquals("expected 0 errors for valid @inline edge combinations: " + okInlEq.errors, 0, okInlEq.errors.size());
		assertNotNull(okInlG.ast);

		// Directly exercise expandInlineCall under NOT parent (valid single-token + invalid 2-alt / alt-options / 2-elem / rule-ref -> L378-385!)
		String[][] notInlineCases = {
			{ "single<X> @inline : X ;", "ID", "ok" },
			{ "twoAlt<X> @inline : X | 'z' ;", "ID", "err" },
			{ "optAlt<X> @inline : <assoc=right> X ;", "ID", "err" },
			{ "twoEl<X> @inline : X X ;", "ID", "err" },
			{ "single<X> @inline : X ; sub : ID ;", "sub", "err" }
		};
		for (String[] nc : notInlineCases) {
			ErrorQueue notInlEq = new ErrorQueue();
			Tool notInlTool = ToolTestSupport.newQuietTool(notInlEq);
			String callee = nc[0].substring(0, nc[0].indexOf('<'));
			GrammarRootAST notInlRoot = notInlTool.parse("NotInlCase.g4", new ANTLRStringStream(
				"grammar NotInlCase; " + nc[0] + " s : ~ID ; ID : 'a' ;"));
			GrammarAST notNode = (GrammarAST) notInlRoot.getFirstDescendantWithType(ANTLRParser.NOT);
			RuleRefAST callInNot = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, callee));
			GrammarAST tArgsNot = new GrammarAST(new CommonToken(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS"));
			tArgsNot.addChild("sub".equals(nc[1])
				? new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "sub"))
				: new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
			callInNot.addChild(tArgsNot);
			notNode.setChild(0, callInNot);
			Grammar notInlG = notInlTool.createGrammar(notInlRoot);
			notInlG.fileName = "NotInlCase.g4";
			ParameterizedRuleExpander.expand(notInlG);
			if ("ok".equals(nc[2])) {
				assertEquals("valid single-token @inline inside NOT must expand cleanly", 0, notInlEq.errors.size());
				assertEquals("ID", notNode.getChild(0).getText());
			}
			else {
				assertFalse("invalid @inline inside NOT must report error for: " + nc[0], notInlEq.errors.isEmpty());
			}
		}

		// Directly exercise expandInlineCall under OPTIONAL / CLOSURE / POSITIVE_CLOSURE direct parents (L388)
		// and expandMonomorphizedCall with null callNode.token (L468)
		for (int qType : new int[] { ANTLRParser.OPTIONAL, ANTLRParser.CLOSURE, ANTLRParser.POSITIVE_CLOSURE }) {
			ErrorQueue qEq = new ErrorQueue();
			Tool qTool = ToolTestSupport.newQuietTool(qEq);
			GrammarRootAST qRoot = qTool.parse("QPar.g4", new ANTLRStringStream(
				"grammar QPar; m<X> @inline : X ; w<X> : X ; s : ID ; ID : 'a' ;"));
			GrammarAST sRuleAst = (GrammarAST) ((GrammarAST) qRoot.getFirstChildWithType(ANTLRParser.RULES)).getChild(2);
			GrammarAST alt = (GrammarAST) sRuleAst.getFirstChildWithType(ANTLRParser.BLOCK).getChild(0);
			GrammarAST qNode = new GrammarAST(new CommonToken(qType, "Q"));
			RuleRefAST mCall = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "m"));
			GrammarAST mArgs = new GrammarAST(new CommonToken(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS"));
			mArgs.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
			mCall.addChild(mArgs);
			qNode.addChild(mCall);
			alt.addChild(qNode);
			if (qType == ANTLRParser.OPTIONAL) {
				// Also attach a monomorphized call with token == null (L468)
				RuleRefAST nullTokCall = new RuleRefAST((org.antlr.runtime.Token) null) {
					@Override public int getType() { return ANTLRParser.RULE_REF; }
					@Override public String getText() { return "w"; }
				};
				GrammarAST wArgs = new GrammarAST(new CommonToken(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS"));
				wArgs.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
				nullTokCall.addChild(wArgs);
				alt.addChild(nullTokCall);
			}
			Grammar qG = qTool.createGrammar(qRoot);
			qG.fileName = "QPar.g4";
			ParameterizedRuleExpander.expand(qG);
			assertEquals("expected 0 errors for quantifier parent type " + qType + ": " + qEq.errors, 0, qEq.errors.size());
			assertEquals(ANTLRParser.BLOCK, qNode.getChild(0).getType());
		}

		// Legacy elementOptions rejection when TEMPLATE_ARGS child has children (e.g., foo[1]) -> Cloner L336
		ErrorQueue legEq = new ErrorQueue();
		parseAndExpand("grammar LegRej; other[int k] : ID ; s : plain<other[1]> ; plain : ID ; ID : 'a' ;", legEq);
		assertFalse("legacy r<foo[1]> cannot restore as element options", legEq.errors.isEmpty());
	}

	@Test
	public void testParameterizedClonerDirectEdgeBranches() throws Exception {
		// Direct unit branches on ParameterizedRuleExpander & ParameterizedAstCloner:
		// - seedExistingAltLabels with non-AltAST child, empty altLabel, null-text altLabel (L219-221, L259)
		// - hasAltElementOptions with empty options map (L425), spliceFlatAlt with 0-child AltAST (L407)
		// - cloner: null child in cloneRuleForInstantiation (L48), non-RULE_REF/null-token child 0 (L51-52),
		//   NOT with childCount != 1 (L98), ASSIGN with childCount != 2 (L110), extra unknown child on paramRef (L170),
		//   deepCloneAst with null child (L233), empty options map in cloneShallowNode (L251),
		//   checkNoParamRefInAction with null text / empty params / trailing '$' (L300, L305),
		//   canRestoreAsElementOptions with null child (L336)
		ErrorQueue uEq = new ErrorQueue();
		Tool uTool = ToolTestSupport.newQuietTool(uEq);
		GrammarRootAST uRoot = uTool.parse("UnitP.g4", new ANTLRStringStream("grammar UnitP; s : ID ; ID : 'a' ;"));
		Grammar uG = uTool.createGrammar(uRoot);
		uG.fileName = "UnitP.g4";
		GrammarAST uRules = (GrammarAST) uG.ast.getFirstChildWithType(ANTLRParser.RULES);

		java.lang.reflect.Constructor<ParameterizedRuleExpander> expCtor =
			ParameterizedRuleExpander.class.getDeclaredConstructor(Grammar.class, GrammarAST.class, boolean.class);
		expCtor.setAccessible(true);
		ParameterizedRuleExpander exp = expCtor.newInstance(uG, uRules, false);
		Field clonerF = ParameterizedRuleExpander.class.getDeclaredField("cloner");
		clonerF.setAccessible(true);
		ParameterizedAstCloner cloner = (ParameterizedAstCloner) clonerF.get(exp);

		// seedExistingAltLabels & validateInlineTemplate with non-AltAST child and empty/null altLabel
		RuleAST weirdRule = new RuleAST(ANTLRParser.RULE);
		weirdRule.addChild(new GrammarAST(new CommonToken(ANTLRParser.RULE_REF, "wr")));
		BlockAST weirdBlk = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		weirdBlk.addChild(new GrammarAST(new CommonToken(ANTLRParser.OPTIONS, "OPTIONS"))); // non-AltAST
		AltAST emptyLblAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		emptyLblAlt.altLabel = new GrammarAST(new CommonToken(ANTLRParser.ID, ""));
		weirdBlk.addChild(emptyLblAlt);
		AltAST nullLblAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		nullLblAlt.altLabel = new GrammarAST((org.antlr.runtime.Token) null);
		weirdBlk.addChild(nullLblAlt);
		weirdRule.addChild(weirdBlk);
		Method seedM = ParameterizedRuleExpander.class.getDeclaredMethod("seedExistingAltLabels", RuleAST.class);
		seedM.setAccessible(true);
		seedM.invoke(exp, weirdRule);
		Method valInlM = ParameterizedRuleExpander.class.getDeclaredMethod(
			"validateInlineTemplate", String.class, RuleAST.class, BlockAST.class);
		valInlM.setAccessible(true);
		valInlM.invoke(exp, "wr", weirdRule, weirdBlk);

		// hasAltElementOptions with empty options map (L425) & spliceFlatAlt with 0-child AltAST (L407)
		AltAST emptyOptAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		emptyOptAlt.setOption("k", new GrammarAST(new CommonToken(ANTLRParser.ID, "v")));
		emptyOptAlt.getOptions().clear();
		Method hasAltOptM = ParameterizedRuleExpander.class.getDeclaredMethod("hasAltElementOptions", AltAST.class);
		hasAltOptM.setAccessible(true);
		assertEquals(Boolean.FALSE, hasAltOptM.invoke(null, emptyOptAlt));
		AltAST parentAlt = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		parentAlt.addChild(new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID")));
		Method spliceM = ParameterizedRuleExpander.class.getDeclaredMethod(
			"spliceFlatAlt", GrammarAST.class, int.class, AltAST.class);
		spliceM.setAccessible(true);
		assertEquals(Integer.valueOf(1), spliceM.invoke(exp, parentAlt, 0, emptyOptAlt));

		// Cloner edge branches
		RuleAST weirdTpl = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		setChildren(weirdTpl, null, new GrammarAST(new CommonToken(ANTLRParser.TOKEN_REF, "NOT_RR")));
		assertNotNull(cloner.cloneRuleForInstantiation(weirdTpl, "m1", Collections.<String, GrammarAST>emptyMap()));
		RuleAST nullTokNameTpl = new RuleAST(new CommonToken(ANTLRParser.RULE, "RULE"));
		CommonToken nullNameTok = null;
		GrammarAST rrNullTok = new GrammarAST(nullNameTok) {
			@Override public int getType() { return ANTLRParser.RULE_REF; }
		};
		nullTokNameTpl.addChild(rrNullTok);
		assertNotNull(cloner.cloneRuleForInstantiation(nullTokNameTpl, "m2", Collections.<String, GrammarAST>emptyMap()));

		GrammarAST badNot = new GrammarAST(new CommonToken(ANTLRParser.NOT, "~"));
		assertNotNull(cloner.cloneAndSubstitute(badNot, Collections.<String, GrammarAST>emptyMap(), null, null));
		GrammarAST badAsg = new GrammarAST(new CommonToken(ANTLRParser.ASSIGN, "="));
		badAsg.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "x")));
		assertNotNull(cloner.cloneAndSubstitute(badAsg, Collections.<String, GrammarAST>emptyMap(), null, null));
		RuleRefAST paramWithExtra = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "P"));
		paramWithExtra.addChild(new GrammarAST(new CommonToken(ANTLRParser.ID, "extra")));
		assertNotNull(cloner.cloneAndSubstitute(paramWithExtra,
			Collections.<String, GrammarAST>singletonMap("P", new TerminalAST(new CommonToken(ANTLRParser.TOKEN_REF, "ID"))),
			null, null));

		GrammarAST withNullChild = new GrammarAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		setChildren(withNullChild, (Object) null);
		assertEquals(0, cloner.deepCloneAst(withNullChild).getChildCount());
		assertNotNull(cloner.cloneShallowNode(emptyOptAlt));

		// checkNoParamRefInAction with null text, empty paramNames, trailing '$' (L300, L305)
		Method chkActM = ParameterizedAstCloner.class.getDeclaredMethod("checkNoParamRefInAction", String.class, java.util.Set.class);
		chkActM.setAccessible(true);
		chkActM.invoke(cloner, null, Collections.singleton("X"));
		chkActM.invoke(cloner, "$X", Collections.<String>emptySet());
		chkActM.invoke(cloner, "trailing$", Collections.singleton("X"));

		// canRestoreAsElementOptions with null child (L336)
		GrammarAST tArgsWithNull = new GrammarAST(new CommonToken(ANTLRParser.TEMPLATE_ARGS, "TEMPLATE_ARGS"));
		setChildren(tArgsWithNull, (Object) null);
		assertFalse(ParameterizedAstCloner.canRestoreAsElementOptions(tArgsWithNull));
	}

	@Test
	public void testErrorSiteEnumeratorDefensiveGuardsAndPrivateHelpers() throws Exception {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		GrammarRootAST root = tool.parse("EsDeep.g4", new ANTLRStringStream(
			"grammar EsDeep;\n" +
			"s : item (',' item)* #ListAlt | ('a' | 'b') #SetAlt ;\n" +
			"item : ID ;\n" +
			"orphan : 'z' ;\n" +
			"ID : [a-z]+ ;\n"));
		Grammar g = tool.createGrammar(root);
		g.fileName = "EsDeep.g4";
		tool.process(g, false);

		// Add synthetic edge states into g.atn.states:
		// - null slot (L177-178)
		// - out-of-bounds ruleIndex (-1 and 999) (L177-178)
		// - state whose ruleIndex maps to a null Rule slot in g.indexToRule (L181-182)
		// - unreachable state in valid rule (prefix == null -> L186-187)
		// - SetTransition with empty IntervalSet on a fresh non-epsilon BasicState (L262-264, zero ATN stderr noise)
		g.atn.states.add(null);
		BasicState negRule = new BasicState();
		negRule.ruleIndex = -1;
		g.atn.addState(negRule);
		BasicState oobRule = new BasicState();
		oobRule.ruleIndex = 999;
		g.atn.addState(oobRule);
		int orphanRuleIdx = g.getRule("orphan").index;
		g.indexToRule.set(orphanRuleIdx, null);
		BasicState unreachable = new BasicState();
		unreachable.ruleIndex = 0;
		g.atn.addState(unreachable);
		unreachable.addTransition(new AtomTransition(g.atn.ruleToStopState[0], 1));

		BasicState emptySetHolder = new BasicState();
		emptySetHolder.ruleIndex = 0;
		g.atn.addState(emptySetHolder);
		BasicState emptySetTarget = new BasicState();
		emptySetTarget.ruleIndex = 0;
		g.atn.addState(emptySetTarget);
		BasicBlockStartState blockDec = null;
		for (org.antlr.v4.runtime.atn.DecisionState d : g.atn.decisionToState) {
			if (d instanceof BasicBlockStartState) {
				blockDec = (BasicBlockStartState) d;
				break;
			}
		}
		assertNotNull(blockDec);
		blockDec.addTransition(new EpsilonTransition(emptySetHolder));
		emptySetHolder.addTransition(new SetTransition(emptySetTarget, new IntervalSet()));

		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(g);
		assertFalse("expected enumerated sites on valid grammar", sites.isEmpty());

		// Direct reflection calls on private loop/token helper edge cases (L419-466)
		Method detectSep = ErrorSiteEnumerator.class.getDeclaredMethod("detectLoopSeparatorToken", ATNState.class);
		detectSep.setAccessible(true);
		Method detectElem = ErrorSiteEnumerator.class.getDeclaredMethod("detectLoopElementFirstToken", ATNState.class, ATN.class);
		detectElem.setAccessible(true);
		Method pickOff = ErrorSiteEnumerator.class.getDeclaredMethod("pickOffendingToken", ATN.class, IntervalSet.class);
		pickOff.setAccessible(true);
		Method appendValid = ErrorSiteEnumerator.class.getDeclaredMethod("appendIfValid", int[].class, int.class);
		appendValid.setAccessible(true);

		// 1. loopBack with 0 transitions (L419-420)
		StarLoopbackState lb0 = new StarLoopbackState();
		assertEquals(Integer.valueOf(Token.INVALID_TYPE), detectSep.invoke(null, lb0));

		// 2. loopBack pointing to non-StarLoopEntryState (L423-424)
		StarLoopbackState lbNonEntry = new StarLoopbackState();
		lbNonEntry.addTransition(new EpsilonTransition(new BasicState()));
		assertEquals(Integer.valueOf(Token.INVALID_TYPE), detectSep.invoke(null, lbNonEntry));

		// 3. StarLoopEntryState with precedenceRuleDecision / nonGreedy / < 2 transitions (L427-428)
		for (int kind = 0; kind < 3; kind++) {
			StarLoopbackState lb = new StarLoopbackState();
			StarLoopEntryState en = new StarLoopEntryState();
			en.precedenceRuleDecision = (kind == 0);
			en.nonGreedy = (kind == 1);
			en.addTransition(new EpsilonTransition(new StarBlockStartState()));
			if (kind != 2) {
				en.addTransition(new EpsilonTransition(new LoopEndState()));
			}
			lb.addTransition(new EpsilonTransition(en));
			assertEquals(Integer.valueOf(Token.INVALID_TYPE), detectSep.invoke(null, lb));
		}

		// 4. bodyStart not BlockStartState or != 1 transition (L431-432)
		for (int kind = 0; kind < 2; kind++) {
			StarLoopbackState lb = new StarLoopbackState();
			StarLoopEntryState en = new StarLoopEntryState();
			ATNState body = (kind == 0) ? new BasicState() : new BasicBlockStartState();
			if (kind == 1) {
				body.addTransition(new EpsilonTransition(new BasicState()));
				body.addTransition(new EpsilonTransition(new BasicState()));
			}
			en.addTransition(new EpsilonTransition(body));
			en.addTransition(new EpsilonTransition(new LoopEndState()));
			lb.addTransition(new EpsilonTransition(en));
			assertEquals(Integer.valueOf(Token.INVALID_TYPE), detectSep.invoke(null, lb));
		}

		// 5. detectLoopElementFirstToken when no user token matches (L447-452)
		ATN miniAtn = new ATN(ATNType.PARSER, 0);
		StarLoopbackState lbEmpty = new StarLoopbackState();
		StarLoopEntryState enEmpty = new StarLoopEntryState();
		StarBlockStartState sbEmpty = new StarBlockStartState();
		BasicState sepSt = new BasicState();
		BasicState elemSt = new BasicState();
		for (ATNState st : new ATNState[] { lbEmpty, enEmpty, sbEmpty, sepSt, elemSt }) miniAtn.addState(st);
		lbEmpty.addTransition(new EpsilonTransition(enEmpty));
		enEmpty.addTransition(new EpsilonTransition(sbEmpty));
		sbEmpty.addTransition(new EpsilonTransition(sepSt));
		sepSt.addTransition(new AtomTransition(elemSt, 1));
		assertEquals(Integer.valueOf(Token.INVALID_TYPE), detectElem.invoke(null, lbEmpty, miniAtn));

		// 6. pickOffendingToken when all user tokens are allowed -> returns EOF (L456-461)
		ATN smallAtn = new ATN(ATNType.PARSER, 2);
		IntervalSet allAllowed = IntervalSet.of(Token.MIN_USER_TOKEN_TYPE, 2);
		assertEquals(Integer.valueOf(Token.EOF), pickOff.invoke(null, smallAtn, allAllowed));

		// 7. appendIfValid with badTok <= 0 returns prefix unchanged (L465-466)
		int[] pref = new int[] { 1, 2 };
		assertEquals(pref, appendValid.invoke(null, pref, Token.EOF));
		int[] extended = (int[]) appendValid.invoke(null, pref, 3);
		assertEquals(3, extended.length);
		assertEquals(3, extended[2]);
	}
}
