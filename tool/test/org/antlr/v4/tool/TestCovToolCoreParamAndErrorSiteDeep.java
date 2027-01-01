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
		BasicState negRule = new BasicState(); negRule.ruleIndex = -1; g.atn.addState(negRule);
		BasicState oobRule = new BasicState(); oobRule.ruleIndex = 999; g.atn.addState(oobRule);
		int orphanRuleIdx = g.getRule("orphan").index;
		g.indexToRule.set(orphanRuleIdx, null);
		BasicState unreachable = new BasicState(); unreachable.ruleIndex = 0; g.atn.addState(unreachable);
		unreachable.addTransition(new AtomTransition(g.atn.ruleToStopState[0], 1));

		BasicState emptySetHolder = new BasicState(); emptySetHolder.ruleIndex = 0; g.atn.addState(emptySetHolder);
		BasicState emptySetTarget = new BasicState(); emptySetTarget.ruleIndex = 0; g.atn.addState(emptySetTarget);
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
