/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.tree.CommonTree;
import org.antlr.v4.analysis.LeftRecursiveRuleAltInfo;
import org.antlr.v4.codegen.CodegenTestSupport.MinimalTarget;
import org.antlr.v4.codegen.model.*;
import org.antlr.v4.codegen.model.decl.*;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.misc.OrderedHashMap;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.*;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.atn.*;
import org.antlr.v4.runtime.misc.*;
import org.antlr.v4.runtime.tree.*;
import org.antlr.v4.test.tool.BaseTest;
import org.antlr.v4.tool.*;
import org.antlr.v4.tool.ast.*;
import org.junit.Test;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupString;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;

import static org.antlr.v4.codegen.CodegenTestSupport.*;
import static org.junit.Assert.*;

/**
 * Consolidated tests for {@link JavaPrecedenceSwitchOptimizer},
 * {@link JavaLeftRecursiveSafetyAnalyzer}, fast left-recursive codegen, and
 * {@link JavaIdentifierScanner}: target gating, runtime equivalence across
 * prediction modes/listeners/errors, conservative rejection grammars, synthetic
 * ATN/AST guard matrices, and lexical identifier scanning.
 */
public class TestJavaPrecedenceAndLeftRecOptimizers extends BaseTest {

	private static String generateParser(String grammarText, boolean forceAtn) throws Exception {
		Grammar g = new Grammar(grammarText);
		g.tool.force_atn = forceAtn;
		return new CodeGenerator(g).generateParser().render();
	}

	@Test
	public void testDirectPrecedenceSwitchGatingRuntimeEquivalenceAndConservativeRejections() throws Exception {
		String exprBasic = "grammar T; e : e ('*'|'/') e | e ('+'|'-') e | ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		Grammar g = new Grammar(exprBasic);
		CodeGenerator gen = new CodeGenerator(g);
		Target baseTarget = new MinimalTarget(gen, "Java");
		assertFalse(baseTarget.supportsDirectPrecedenceSwitch());
		assertTrue(new JavaTarget(gen).supportsDirectPrecedenceSwitch());

		CodeGenerator nonOptInGen = new CodeGenerator(new Grammar(exprBasic)) {
			@Override public Target getTarget() { return baseTarget; }
		};
		assertFalse(nonOptInGen.generateParser().render().contains("_precSwitch"));
		assertFalse(generateParser(exprBasic, true).contains("_precSwitch"));
		String javaCode = generateParser(exprBasic, false);
		assertTrue(javaCode.contains("_precSwitch") && javaCode.contains("_canDirectPrecSwitch()"));

		// Runtime equivalence across prediction modes, profiling, force_global, custom strategy, errors, and listener trace
		String exprFull =
			"grammar Expr;\ns : e EOF ;\n" +
			"e : <assoc=right> e '^' e | e ('*'|'/') e | e ('+'|'-') e | e ('=='|'!=') e | '(' e ')' | ID ;\n" +
			"ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		assertTrue(generateParser(exprFull, false).contains("_precSwitch"));
		assertTrue(rawGenerateAndBuildRecognizer("Expr.g4", exprFull, "ExprParser", "ExprLexer", false));

		try (URLClassLoader cl = new URLClassLoader(new URL[]{new File(tmpdir).toURI().toURL()}, getClass().getClassLoader())) {
			Constructor<?> lexC = cl.loadClass("ExprLexer").getConstructor(org.antlr.v4.runtime.CharStream.class);
			Constructor<?> parC = cl.loadClass("ExprParser").getConstructor(TokenStream.class);
			Method startM = cl.loadClass("ExprParser").getMethod("s");
			String[] inputs = {
				"a", "a + b * c ^ d ^ e - f / g == h != i", "(a + b) * (c - d) ^ e", "a == b + c * d"
			};
			for (String in : inputs) {
				String ref = parseTree(lexC, parC, startM, in, PredictionMode.LL, false, false, false, null);
				assertEquals(ref, parseTree(lexC, parC, startM, in, PredictionMode.SLL, true, false, false, new BailErrorStrategy()));
				assertEquals(ref, parseTree(lexC, parC, startM, in, PredictionMode.LL, true, false, false, null));
				assertEquals(ref, parseTree(lexC, parC, startM, in, PredictionMode.LL_EXACT_AMBIG_DETECTION, true, false, false, null));
				assertEquals(ref, parseTree(lexC, parC, startM, in, PredictionMode.SLL, false, true, false, null));
				assertEquals(ref, parseTree(lexC, parC, startM, in, PredictionMode.LL, true, false, true, null));
				assertEquals(ref, parseTree(lexC, parC, startM, in, PredictionMode.LL, true, false, false, new DefaultErrorStrategy() {
					@Override public void sync(Parser r) { super.sync(r); }
				}));
			}
			assertEquals(
				parseTree(lexC, parC, startM, "a + * b", PredictionMode.LL, false, false, false, null),
				parseTree(lexC, parC, startM, "a + * b", PredictionMode.LL, true, false, false, null));
			assertEquals(
				parseListenerTrace(lexC, parC, startM, "a + b * c ^ d - e", false),
				parseListenerTrace(lexC, parC, startM, "a + b * c ^ d - e", true));
		}

		// Conservative rejection grammars
		StringBuilder big = new StringBuilder("grammar T;\ne : e ('t0'");
		for (int i = 1; i < 14; i++) big.append("|'t").append(i).append("'");
		big.append(") e | e ('t14'");
		for (int i = 15; i < 26; i++) big.append("|'t").append(i).append("'");
		big.append(") e | ID ;\nID : [a-z]+ ;");

		String zeroPrecSelf =
			"grammar ZeroPrecSelf; s : e EOF ; e : ('x' e) | e '*' e | e '+' e | ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		String[] rejected = {
			"grammar T; e : e '+' e | e '+' '*' e | ID ; ID : [a-z]+ ;",
			"grammar T; s : e '+' EOF ; e : e '*' e | e '+' e | ID ; ID : [a-z]+ ;",
			"grammar T; s : wrap '+' EOF ; wrap : e | ; e : e '*' e | e '+' e | ID ; ID : [a-z]+ ;",
			big.toString(),
			"grammar T; e : e '+' e | ID ; ID : [a-z]+ ;",
			"grammar T; e : e {true}? '*' e | e '+' e | ID ; ID : [a-z]+ ;",
			"grammar T; e : e {int x=1;} '*' e | e '+' e | ID ; ID : [a-z]+ ;",
			"grammar T; e : e op e | e '+' e | ID ; op : '*' ; ID : [a-z]+ ;",
			"grammar T; options { superClass = org.antlr.v4.runtime.Parser; } e : e '*' e | e '+' e | ID ; ID : [a-z]+ ;",
			"grammar T; e : e '*' e {int k = _p;} | e '+' e | ID ; ID : [a-z]+ ;",
			zeroPrecSelf
		};
		for (String badG : rejected) {
			assertFalse("Must reject _precSwitch: " + badG, generateParser(badG, false).contains("_precSwitch"));
		}

		assertTrue(generateParser("grammar PrimStar; e : ID* | e '*' e | e '+' e ; ID : [a-z]+ ;", false)
			.contains("_precSwitch"));

		// Verify zero-prec self-loopback parses cleanly with DiagnosticErrorListener
		eraseTempDir();
		assertTrue(rawGenerateAndBuildRecognizer("ZeroPrecSelf.g4", zeroPrecSelf, "ZeroPrecSelfParser", "ZeroPrecSelfLexer", false));
		try (URLClassLoader zcl = new URLClassLoader(new URL[]{new File(tmpdir).toURI().toURL()}, getClass().getClassLoader())) {
			Lexer lex = (Lexer) zcl.loadClass("ZeroPrecSelfLexer")
				.getConstructor(org.antlr.v4.runtime.CharStream.class).newInstance(CharStreams.fromString("x a + b * c"));
			Parser p = (Parser) zcl.loadClass("ZeroPrecSelfParser")
				.getConstructor(TokenStream.class).newInstance(new CommonTokenStream(lex));
			p.removeErrorListeners();
			p.addErrorListener(new DiagnosticErrorListener(false));
			ParserRuleContext ctx = (ParserRuleContext) zcl.loadClass("ZeroPrecSelfParser").getMethod("s").invoke(p);
			assertEquals("(s (e x (e (e a) + (e (e b) * (e c)))) <EOF>)", ctx.toStringTree(p));
		}

		// PrecCase & DirectPrecSwitch unmodifiability
		StarBlock.PrecCase pc = new StarBlock.PrecCase(Collections.singletonList("PLUS"), 1, 1);
		assertThrows(UnsupportedOperationException.class, () -> pc.tokenNames.add("MINUS"));
		StarBlock.DirectPrecSwitch dps = new StarBlock.DirectPrecSwitch(0, 1, 2, 3, Collections.singletonList(pc));
		assertThrows(UnsupportedOperationException.class, () -> dps.cases.add(pc));
	}

	@Test
	public void testPrecedenceSwitchSyntheticAtnGraphHelpers() throws Exception {
		// Synthetic ATN graph helpers: inspectUnambiguousPrefixPrec, isDirectSelfLoopback, isDirectRuleStopLoopEnd,
		// reachesOnlyTargetPureEpsilon, computeExternalFollow
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStartState r1Start = addState(atn, new RuleStartState(), 1);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		RuleStopState r1Stop = addState(atn, new RuleStopState(), 1);
		r0Start.stopState = r0Stop;
		r1Start.stopState = r1Stop;
		atn.ruleToStartState = new RuleStartState[]{r0Start, r1Start};
		atn.ruleToStopState = new RuleStopState[]{r0Stop, r1Stop};

		BasicState dead = addState(atn, new BasicState(), 0);
		BasicState noPrec = addState(atn, new BasicState(), 0, new AtomTransition(r0Stop, 1));
		BasicState tokAfter = addState(atn, new BasicState(), 0, new AtomTransition(r0Stop, 1));
		BasicState zeroPrec = addState(atn, new BasicState(), 0, new PrecedencePredicateTransition(tokAfter, 0));
		BasicState nest2 = addState(atn, new BasicState(), 0, new PrecedencePredicateTransition(tokAfter, 3));
		BasicState nest1 = addState(atn, new BasicState(), 0, new PrecedencePredicateTransition(nest2, 2));
		BasicState b1 = addState(atn, new BasicState(), 0, new AtomTransition(r0Stop, 1));
		BasicState b2 = addState(atn, new BasicState(), 0, new AtomTransition(r0Stop, 2));
		BasicState fork = addState(atn, new BasicState(), 0,
			new PrecedencePredicateTransition(b1, 2), new PrecedencePredicateTransition(b2, 3));
		BasicState predSt = addState(atn, new BasicState(), 0, new PredicateTransition(tokAfter, 0, 0, false));
		BasicState cycA = addState(atn, new BasicState(), 0);
		BasicState cycB = addState(atn, new BasicState(), 0, new EpsilonTransition(cycA));
		cycA.addTransition(new EpsilonTransition(cycB));
		BasicState dJoin = addState(atn, new BasicState(), 0, new AtomTransition(r0Stop, 1));
		BasicState dMid1 = addState(atn, new BasicState(), 0, new PrecedencePredicateTransition(dJoin, 4));
		BasicState dMid2 = addState(atn, new BasicState(), 0, new EpsilonTransition(dJoin));
		BasicState dStart = addState(atn, new BasicState(), 0,
			new PrecedencePredicateTransition(dMid1, 4), new PrecedencePredicateTransition(dMid2, 4));
		BasicState convJoin = addState(atn, new BasicState(), 0, new AtomTransition(r0Stop, 1));
		BasicState convStart = addState(atn, new BasicState(), 0,
			new PrecedencePredicateTransition(convJoin, 2), new PrecedencePredicateTransition(convJoin, 3));

		for (ATNState bad : new ATNState[]{r0Stop, dead, noPrec, zeroPrec, nest1, fork, predSt, cycA, convStart}) {
			assertEquals(-1, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(bad, atn));
		}
		assertEquals(4, JavaPrecedenceSwitchOptimizer.inspectUnambiguousPrefixPrec(dStart, atn));

		StarLoopEntryState loopEntry = addState(atn, new StarLoopEntryState(), 0);
		BasicState nonEpsLoop = addState(atn, new BasicState(), 0, new AtomTransition(loopEntry, 1));
		BasicState actMid = addState(atn, new BasicState(), 0, new EpsilonTransition(loopEntry));
		BasicState actLoop = addState(atn, new BasicState(), 0,
			new ActionTransition(actMid, 0, 0, false), new EpsilonTransition(actMid));
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(r0Stop, loopEntry, atn)
			|| JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(dead, loopEntry, atn)
			|| JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(nonEpsLoop, loopEntry, atn)
			|| JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(cycA, loopEntry, atn));
		assertTrue(JavaPrecedenceSwitchOptimizer.isDirectSelfLoopback(actLoop, loopEntry, atn));

		LoopEndState les0 = addState(atn, new LoopEndState(), 0);
		LoopEndState lesAtom = addState(atn, new LoopEndState(), 0, new AtomTransition(r0Stop, 1));
		lesAtom.epsilonOnlyTransitions = true;
		LoopEndState lesBadTgt = addState(atn, new LoopEndState(), 0, new EpsilonTransition(dead));
		lesBadTgt.epsilonOnlyTransitions = true;
		LoopEndState goodLoopEnd = addState(atn, new LoopEndState(), 0, new EpsilonTransition(r0Stop));
		goodLoopEnd.epsilonOnlyTransitions = true;
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(dead)
			|| JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(les0)
			|| JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(lesAtom)
			|| JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(lesBadTgt));
		assertTrue(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(goodLoopEnd));

		BasicState epsMid2 = addState(atn, new BasicState(), 0, new EpsilonTransition(loopEntry));
		BasicState epsMid1 = addState(atn, new BasicState(), 0,
			new EpsilonTransition(epsMid2), new EpsilonTransition(epsMid2));
		assertFalse(JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(dead, r0Stop, atn)
			|| JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(r0Stop, dead, atn)
			|| JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(nonEpsLoop, loopEntry, atn)
			|| JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(cycA, loopEntry, atn));
		assertTrue(JavaPrecedenceSwitchOptimizer.reachesOnlyTargetPureEpsilon(epsMid1, loopEntry, atn));

		atn.states.add(null);
		BasicState f1 = addState(atn, new BasicState(), 1, new AtomTransition(r1Stop, 5));
		addState(atn, new BasicState(), 1, new RuleTransition(r0Start, 0, 0, f1));
		BasicState f2 = addState(atn, new BasicState(), 1, new EpsilonTransition(r1Stop));
		addState(atn, new BasicState(), 1, new RuleTransition(r0Start, 0, 0, f2));
		addState(atn, new BasicState(), 0, new RuleTransition(r0Start, 0, 2, actLoop));
		BasicState zf = addState(atn, new BasicState(), 0, new AtomTransition(loopEntry, 6));
		addState(atn, new BasicState(), 0, new RuleTransition(r0Start, 0, 0, zf));
		Grammar followG = new Grammar("grammar G; a : 'x' ; b : a ;");
		IntervalSet ext = JavaPrecedenceSwitchOptimizer.computeExternalFollow(atn, followG.getRule("a"), loopEntry, new LL1Analyzer(atn));
		assertTrue(ext.contains(5) && ext.contains(6) && !ext.contains(-2));
	}

	@Test
	public void testPrecedenceSwitchStructuralAndLookaheadGuardBranches() throws Exception {
		// All structural guards of optimize() / findEligibleStar() / extractEligibleInnerAlt()
		ATN atn = new ATN(ATNType.PARSER, 10);
		RuleStartState r0Start = addState(atn, new RuleStartState(), 0);
		RuleStopState r0Stop = addState(atn, new RuleStopState(), 0);
		r0Start.stopState = r0Stop;
		atn.ruleToStartState = new RuleStartState[]{r0Start};
		atn.ruleToStopState = new RuleStopState[]{r0Stop};
		BasicState dead = addState(atn, new BasicState(), 0);
		LoopEndState goodLoopEnd = addState(atn, new LoopEndState(), 0, new EpsilonTransition(r0Stop));
		goodLoopEnd.epsilonOnlyTransitions = true;

		Grammar g = buildGrammar("grammar PrecSwAll;\ne : e '+' e | e '*' e | A ;\ns : (A)* ;\nsNG : (A)*? ;\naltR : A A | B B ;\nA:'a'; B:'b';");
		CodeGenerator cg = new CodeGenerator(g);
		OutputModelController ctrl = createController(cg, false);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
		ParserFile model = (ParserFile) ctrl.buildParserOutputModel(false);
		LeftRecursiveRule lrRule = (LeftRecursiveRule) g.getRule("e");
		LeftRecursiveRuleFunction realLrf = (LeftRecursiveRuleFunction) model.parser.funcs.get(0);
		assertNotNull(realLrf.directPrecSwitch);
		StarBlock realStar = null;
		for (SrcOp op : ((CodeBlockForOuterMostAlt) realLrf.code.get(0)).ops) {
			if (op instanceof StarBlock) {
				realStar = (StarBlock) op;
				break;
			}
		}
		assertNotNull(realStar);
		LL1Analyzer ll1 = new LL1Analyzer(g.atn);
		GrammarAST sStarAst = (GrammarAST) g.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST sNgAst = (GrammarAST) g.getRule("sNG").ast.getFirstDescendantWithType(ANTLRParser.CLOSURE);
		GrammarAST altBlkAst = (GrammarAST) g.getRule("altR").ast.getFirstChildWithType(ANTLRParser.BLOCK);
		TerminalAST tokA = (TerminalAST) g.getRule("s").ast.getFirstDescendantWithType(ANTLRParser.TOKEN_REF);

		LeftRecursiveRuleFunction fn = new LeftRecursiveRuleFunction(pf, lrRule);
		List<List<SrcOp>> badCodes = Arrays.<List<SrcOp>>asList(
			null, Collections.<SrcOp>emptyList(), Collections.<SrcOp>singletonList(new SrcOp(pf) { }));
		for (List<SrcOp> badCode : badCodes) {
			fn.code = badCode;
			assertNotOptimized(fn, g, cg.getTarget(), ll1);
		}
		CodeBlockForOuterMostAlt outer = new CodeBlockForOuterMostAlt(pf, lrRule.alt[1]);
		fn.code = Collections.<SrcOp>singletonList(outer);
		outer.ops = null;
		assertNotOptimized(fn, g, cg.getTarget(), ll1);
		outer.ops = Collections.emptyList();
		assertNotOptimized(fn, g, cg.getTarget(), ll1);

		// findEligibleStar & isDirectRuleStopLoopEnd guards
		LoopEndState zeroTrEnd = new LoopEndState();
		zeroTrEnd.epsilonOnlyTransitions = true;
		assertFalse(JavaPrecedenceSwitchOptimizer.isDirectRuleStopLoopEnd(zeroTrEnd));
		CodeBlockForAlt singleA = new CodeBlockForAlt(pf);
		singleA.addOp(new MatchToken(pf, tokA));
		StarBlock sbSingle = new StarBlock(pf, sStarAst, Collections.singletonList(singleA));
		assertNotNull(sbSingle.getSingleTokenMatch());
		StarBlock sbNg = new StarBlock(pf, sNgAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		assertEquals(2, sbNg.continueAlt);
		StarBlock sbLbl = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		sbLbl.label = new TokenDecl(pf, "l");
		StarBlock sbPre = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		sbPre.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		StarBlock sbNullAlts = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		sbNullAlts.preamble = Collections.emptyList();
		sbNullAlts.alts = null;
		StarBlock sbTwoAlts = new StarBlock(pf, realStar.ast, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		sbTwoAlts.preamble = null;
		StarBlock sbBadState = new StarBlock(pf, realStar.ast, Collections.singletonList(new CodeBlockForAlt(pf)));
		GrammarAST nonStarAst = ast(ANTLRParser.CLOSURE, "*");
		nonStarAst.atnState = new BasicState();
		sbBadState.ast = nonStarAst;
		for (StarBlock badSb : Arrays.asList(sbSingle, sbNg, sbLbl, sbPre, sbNullAlts, sbTwoAlts, sbBadState)) {
			outer.ops = Collections.<SrcOp>singletonList(badSb);
			assertNotOptimized(fn, g, cg.getTarget(), ll1);
		}

		// extractEligibleInnerAlt guards with realStar.ast
		CodeBlockForAlt wLoc = new CodeBlockForAlt(pf);
		wLoc.addLocalDecl(new TokenDecl(pf, "l"));
		CodeBlockForAlt wPre = new CodeBlockForAlt(pf);
		wPre.addPreambleOp(new CaptureNextToken(pf, "p"));
		CodeBlockForAlt wNullOps = new CodeBlockForAlt(pf);
		wNullOps.locals = new OrderedHashSet<Decl>();
		wNullOps.preamble = Collections.emptyList();
		wNullOps.ops = null;
		CodeBlockForAlt wNonAlt = new CodeBlockForAlt(pf);
		wNonAlt.ops = Collections.<SrcOp>singletonList(new SrcOp(pf) { });
		LL1AltBlock inLl1 = new LL1AltBlock(pf, altBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		AltBlock inDef = new AltBlock(pf, altBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inDef.deferredRule = realLrf;
		AltBlock inDefLr = new AltBlock(pf, altBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inDefLr.deferredLeftRecRule = realLrf;
		AltBlock inLbl = new AltBlock(pf, altBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inLbl.label = new TokenDecl(pf, "x");
		AltBlock inPre = new AltBlock(pf, altBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inPre.preamble = Collections.<SrcOp>singletonList(new CaptureNextToken(pf, "p"));
		AltBlock inNull = new AltBlock(pf, altBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		inNull.preamble = Collections.emptyList();
		inNull.alts = null;
		AltBlock inOne = new AltBlock(pf, altBlkAst, Collections.singletonList(new CodeBlockForAlt(pf)));
		inOne.preamble = null;
		AltBlock inBadSt = new AltBlock(pf, altBlkAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		GrammarAST nonBlkAst = ast(ANTLRParser.BLOCK, "BLOCK");
		nonBlkAst.atnState = new BasicState();
		inBadSt.ast = nonBlkAst;
		List<CodeBlockForAlt> badInners = Arrays.asList(
			wLoc, wPre, wNullOps, wNonAlt, wrap(pf, inLl1), wrap(pf, inDef), wrap(pf, inDefLr),
			wrap(pf, inLbl), wrap(pf, inPre), wrap(pf, inNull), wrap(pf, inOne), wrap(pf, inBadSt));
		for (CodeBlockForAlt w : badInners) {
			outer.ops = Collections.<SrcOp>singletonList(new StarBlock(pf, realStar.ast, Collections.singletonList(w)));
			assertNotOptimized(fn, g, cg.getTarget(), ll1);
		}

		// Synthetic StarLoopEntryState ruleIndex/nonGreedy/transitions/inner decision/pure-epsilon + LL1 LOOK guards
		StarLoopEntryState slState = new StarLoopEntryState();
		slState.stateNumber = 0;
		slState.ruleIndex = lrRule.index;
		slState.loopBackState = new StarLoopbackState();
		slState.loopBackState.stateNumber = 1;
		GrammarAST synStarAst = new GrammarAST(1);
		synStarAst.atnState = slState;
		CodeBlockForAlt cba = new CodeBlockForAlt(pf);
		outer.ops = Collections.<SrcOp>singletonList(new StarBlock(pf, synStarAst, Collections.singletonList(cba)));
		slState.ruleIndex = 99;
		assertNotOptimized(fn, g, cg.getTarget(), ll1);
		slState.ruleIndex = lrRule.index;
		slState.nonGreedy = true;
		assertNotOptimized(fn, g, cg.getTarget(), ll1);
		slState.nonGreedy = false;
		assertNotOptimized(fn, g, cg.getTarget(), ll1); // 0 transitions
		slState.addTransition(new EpsilonTransition(dead));
		slState.addTransition(new EpsilonTransition(dead));
		assertNotOptimized(fn, g, cg.getTarget(), ll1); // exit not goodLoopEnd
		slState.setTransition(1, new EpsilonTransition(goodLoopEnd));
		ATN origAtn = g.atn;
		try {
			g.atn = atn;
			LL1Analyzer synLl1 = new LL1Analyzer(atn);
			BasicBlockStartState bbs = addState(atn, new BasicBlockStartState(), 0);
			bbs.decision = 0;
			GrammarAST synAltAst = new GrammarAST(1);
			synAltAst.atnState = bbs;
			AltBlock synInner = new AltBlock(pf, synAltAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
			cba.ops = Collections.<SrcOp>singletonList(synInner);
			assertNotOptimized(fn, g, cg.getTarget(), synLl1); // 0 transitions on bbs
			bbs.addTransition(new EpsilonTransition(dead));
			bbs.addTransition(new EpsilonTransition(dead));
			synInner.decision = -1;
			assertNotOptimized(fn, g, cg.getTarget(), synLl1);
			synInner.decision = 0;
			assertNotOptimized(fn, g, cg.getTarget(), synLl1); // starState(0) -> dead
			slState.setTransition(0, new EpsilonTransition(bbs));
			assertNotOptimized(fn, g, cg.getTarget(), synLl1); // nullable/empty first set
		}
		finally {
			g.atn = origAtn;
		}

		// Forced LL1 LOOK returning nil / EPSILON / EOF on realStar
		StarLoopEntryState realStarSt = (StarLoopEntryState) realStar.ast.atnState;
		ATNState t0 = realStarSt.transition(0).target;
		BlockStartState innerBlkSt = t0 instanceof BlockStartState
			? (BlockStartState) t0 : (BlockStartState) t0.transition(0).target;
		GrammarAST synInAst = ast(ANTLRParser.BLOCK, "BLOCK");
		synInAst.atnState = innerBlkSt;
		AltBlock synIn = new AltBlock(pf, synInAst, Arrays.asList(new CodeBlockForAlt(pf), new CodeBlockForAlt(pf)));
		outer.ops = Collections.<SrcOp>singletonList(new StarBlock(pf, realStar.ast, Collections.singletonList(wrap(pf, synIn))));
		List<IntervalSet> forcedLooks = Arrays.asList(
			new IntervalSet(), IntervalSet.of(Token.EPSILON), IntervalSet.of(Token.EOF));
		for (final IntervalSet forced : forcedLooks) {
			LL1Analyzer fakeLl1 = new LL1Analyzer(g.atn) {
				@Override
				public IntervalSet LOOK(ATNState s, org.antlr.v4.runtime.atn.PredictionContext ctx) {
					return forced;
				}
			};
			assertNotOptimized(fn, g, cg.getTarget(), fakeLl1);
		}
	}

	@Test
	public void testFastLeftRecursiveCodegenSafetyAnalyzerAndIdentifierScanner() throws Exception {
		// 1. Target capability gate & clean left-recursive rule execution
		Grammar gateG = new Grammar("grammar T; e : e '*' e | e '+' e | ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;");
		CodeGenerator gateGen = new CodeGenerator(gateG);
		Target baseTarget = new MinimalTarget(gateGen, "Java");
		assertFalse(baseTarget.supportsFastLeftRecursiveRule());
		assertTrue(new JavaTarget(gateGen).supportsFastLeftRecursiveRule());
		String baseCode = new CodeGenerator(gateG) {
			@Override public Target getTarget() { return baseTarget; }
		}.generateParser().render();
		assertTrue(!baseCode.contains("_setRecStop()") && baseCode.contains("_prevctx"));

		String cleanG = "grammar T; e : e '*' e | e '+' e | ID ; ID : [a-z]+ ; WS : [ \\t\\r\\n]+ -> skip ;";
		String cleanCode = generateParser(cleanG, false);
		assertTrue(cleanCode.contains("_setRecStop()")
			&& !cleanCode.contains("_prevctx")
			&& cleanCode.contains("triggerExitRuleEvent()"));
		assertEquals("", execParser("T.g4", cleanG, "TParser", "TLexer", "e", "a+b*c", false));

		// Conservative _setRecStop() fallbacks
		for (String noFast : new String[]{
			"grammar T; options { superClass = org.antlr.v4.runtime.Parser; } e : e '+' e | ID ; ID:[a-z]+;",
			"grammar T; @members { int peek() { return _input.LA(1); } } e : e '+' e | ID ; ID:[a-z]+;",
			"grammar T; @members { void bump() { getInputStream().consume(); } } e : e '+' e | ID ; ID:[a-z]+;",
			"grammar T; e @init { int x = _input.index(); } : e '+' e | ID ; ID:[a-z]+;",
			"grammar T; e : e '+' e { Object x = lastConsumed; } | ID ; ID:[a-z]+;",
			"grammar T; e : e '+' e { getTokenStream().LA(1); } | ID ; ID:[a-z]+;",
			"grammar T; e : e '+' e | ID ; finally { int y = _input.index(); } ID:[a-z]+;",
			"grammar T; e : sub | e '+' e ; sub : ID { _input.LA(1); } ; ID:[a-z]+;",
			"grammar T; e : e '+' helper[_input.LA(1)] | ID ; helper[int t] : ID ; ID:[a-z]+;"
		}) {
			assertFalse(generateParser(noFast, false).contains("_setRecStop()"));
		}

		// Conservative _prevctx retention + execution on ARG_ACTION & <fail={...}>
		for (String keepPrev : new String[]{
			"grammar T; e : e '+' e { Object p = _prevctx; } | ID ; ID:[a-z]+;",
			"grammar T; e : e '+' e | ID ; catch [RecognitionException re] { Object q = _prevctx; } ID:[a-z]+;",
			"grammar T; e locals [ParserRuleContext p = _prevctx] : e '+' e | ID ; ID:[a-z]+;",
			"grammar T; e : e '+' e # Add | ID # Id ; ID:[a-z]+;",
			"grammar T; e : a=e '+' b=e | ID ; ID:[a-z]+;"
		}) {
			assertTrue(generateParser(keepPrev, false).contains("_prevctx"));
		}
		String argPrev =
			"grammar T; e : e '+' helper[_prevctx] | ID ; helper[ParserRuleContext p] : ID ; ID:[a-z]+; WS:[ \\t\\r\\n]+ -> skip;";
		assertTrue(generateParser(argPrev, false).contains("EContext _prevctx = _localctx;"));
		assertEquals("", execParser("T.g4", argPrev, "TParser", "TLexer", "e", "a+b", false));
		String failPrev =
			"grammar T; e : e '+' {true}?<fail={String.valueOf(_prevctx)}> e | ID ; ID:[a-z]+; WS:[ \\t\\r\\n]+ -> skip;";
		assertTrue(generateParser(failPrev, false).contains("EContext _prevctx = _localctx;"));
		assertEquals("", execParser("T.g4", failPrev, "TParser", "TLexer", "e", "a+b", false));

		// Custom template without omitPrevCtx stays atomic
		CodeGenerator customPrevGen = new CodeGenerator(new Grammar("grammar T; e : e '+' e | ID ; ID:[a-z]+;")) {
			@Override
			public Target getTarget() {
				return new JavaTarget(this) {
					private STGroup over;
					@Override
					public STGroup getTemplates() {
						if (over == null) {
							STGroup c = new STGroupString(
								"recRuleSetPrevCtx() ::= \"if ( _parseListeners!=null ) triggerExitRuleEvent();\\n_prevctx = _localctx;\"\n");
							c.importTemplates(super.getTemplates());
							over = c;
						}
						return over;
					}
				};
			}
		};
		String customRendered = customPrevGen.generateParser().render();
		assertTrue(customRendered.contains("EContext _prevctx = _localctx;")
			&& customRendered.contains("_prevctx = _localctx;"));

		// 2. JavaLeftRecursiveSafetyAnalyzer direct unit matrix
		Grammar g = buildGrammar("grammar LrSaf; e : e '+' e | A ; r[int a] returns [int ret] locals [int loc = 1] : A ; A:'a';");
		OutputModelController ctrl = createController(new CodeGenerator(g), false);
		ParserFactory pf = (ParserFactory) ctrl.delegate;
		JavaLeftRecursiveSafetyAnalyzer an = new JavaLeftRecursiveSafetyAnalyzer(ctrl);
		assertFalse(an.canUseFastRecStop(null));
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(ast(ANTLRParser.TOKEN_REF, "A")));

		BasicState bsPrec = new BasicState();
		bsPrec.addTransition(new PrecedencePredicateTransition(new BasicState(), 3));
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(
			new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_prec(2)}?"))));
		PredAST pNoT = new PredAST(new CommonToken(ANTLRParser.SEMPRED, "{_prec(2)}?"));
		pNoT.atnState = new BasicState();
		assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(pNoT));
		for (String txt : new String[]{"{_prec(3)}?", "{precpred(_ctx, 3)}?"}) {
			PredAST p = new PredAST(new CommonToken(ANTLRParser.SEMPRED, txt));
			p.atnState = bsPrec;
			assertTrue(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(p));
		}
		for (String txt : new String[]{"{customPred()}?", null}) {
			PredAST p = new PredAST(new CommonToken(ANTLRParser.SEMPRED, txt));
			p.atnState = bsPrec;
			assertFalse(JavaLeftRecursiveSafetyAnalyzer.isSyntheticPrecedencePred(p));
		}

		// astMentionsAny / dictMentionsAny / ruleMentionsAny
		String[] blocked = {"_prevctx", "_input"};
		Class<?>[] astA = {GrammarAST.class, String[].class};
		Class<?>[] dictA = {AttributeDict.class, String[].class};
		Class<?>[] ruleA = {Rule.class, String[].class};
		assertFalse((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "astMentionsAny", astA, null, blocked));
		assertTrue((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "astMentionsAny",
			astA, ast(ANTLRParser.ARG_ACTION, "_prevctx"), blocked));
		assertFalse((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "astMentionsAny",
			astA, ast(ANTLRParser.ARG_ACTION, "1+2"), blocked));
		assertTrue((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "astMentionsAny",
			astA, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ _input.LA(1); }")), blocked));
		assertFalse((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "astMentionsAny",
			astA, new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ int x=1; }")), blocked));

		RuleRefAST rrOpt = new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, "r"));
		rrOpt.setOption("k1", ast(ANTLRParser.ID, "safe"));
		rrOpt.setOption("nullOpt", null);
		rrOpt.addChild(new CommonTree(new CommonToken(ANTLRParser.ID, "plain")));
		assertFalse((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "astMentionsAny", astA, rrOpt, blocked));
		rrOpt.setOption("k2", ast(ANTLRParser.ID, "outer", new ActionAST(new CommonToken(ANTLRParser.ACTION, "{ _prevctx }"))));
		assertTrue((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "astMentionsAny", astA, rrOpt, blocked));

		AttributeDict dDecl = new AttributeDict(AttributeDict.DictType.LOCAL);
		dDecl.add(new Attribute("x", "int _prevctx"));
		AttributeDict dInit = new AttributeDict(AttributeDict.DictType.LOCAL);
		Attribute ai = new Attribute("y", "int y");
		ai.initValue = "_input.index()";
		dInit.add(ai);
		AttributeDict dNull = new AttributeDict(AttributeDict.DictType.LOCAL);
		dNull.attributes.put("nullA", null);
		assertTrue((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "dictMentionsAny", dictA, dDecl, blocked));
		assertTrue((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "dictMentionsAny", dictA, dInit, blocked));
		assertFalse((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "dictMentionsAny", dictA, dNull, blocked));

		Rule r = g.getRule("r");
		List<ActionAST> oActs = r.actions;
		Map<String, ActionAST> oNamed = r.namedActions;
		List<GrammarAST> oEx = r.exceptions;
		AttributeDict oArgs = r.args;
		AttributeDict oRets = r.retvals;
		try {
			r.actions = null;
			r.namedActions = null;
			r.exceptions = null;
			assertFalse((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "ruleMentionsAny", ruleA, r, blocked));
			r.exceptions = Arrays.<GrammarAST>asList(
				null, ast(ANTLRParser.CATCH, "catch", ast(ANTLRParser.ARG_ACTION, "Exception e")));
			assertFalse((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "ruleMentionsAny", ruleA, r, blocked));
			r.args = dDecl;
			assertTrue((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "ruleMentionsAny", ruleA, r, blocked));
			r.args = oArgs;
			r.retvals = dInit;
			assertTrue((Boolean) invokeStatic(JavaLeftRecursiveSafetyAnalyzer.class, "ruleMentionsAny", ruleA, r, blocked));
		}
		finally {
			r.actions = oActs;
			r.namedActions = oNamed;
			r.exceptions = oEx;
			r.args = oArgs;
			r.retvals = oRets;
		}

		// Null collections/entries in grammar & LeftRecursiveRule
		LeftRecursiveRule lrr = (LeftRecursiveRule) g.getRule("e");
		LeftRecursiveRuleFunction lrf = new LeftRecursiveRuleFunction(pf, lrr);
		LeftRecursiveRuleAltInfo opInfo = lrr.recOpAlts.getElement(0);
		String origLbl = opInfo.leftRecursiveRuleRefLabel;
		opInfo.leftRecursiveRuleRefLabel = "lhs";
		try {
			assertFalse(an.canOmitPrevCtx(lrr, lrf));
		}
		finally {
			opInfo.leftRecursiveRuleRefLabel = origLbl;
		}

		Map<String, ActionAST> oGN = g.namedActions;
		List<ActionAST> oLA = lrr.actions;
		Map<String, ActionAST> oLN = lrr.namedActions;
		List<Tuple2<GrammarAST, String>> oLL = lrr.leftRecursiveRuleRefLabels;
		List<LeftRecursiveRuleAltInfo> oPrim = lrr.recPrimaryAlts;
		OrderedHashMap<Integer, LeftRecursiveRuleAltInfo> oOps = lrr.recOpAlts;
		try {
			g.namedActions = null;
			assertTrue(new JavaLeftRecursiveSafetyAnalyzer(ctrl).canUseFastRecStop(lrr));
			g.namedActions = Collections.<String, ActionAST>singletonMap("k", null);
			lrr.actions = Collections.<ActionAST>singletonList(null);
			lrr.namedActions = Collections.<String, ActionAST>singletonMap("c", null);
			lrr.leftRecursiveRuleRefLabels = null;
			g.rules.put("__null__", null);
			assertTrue(new JavaLeftRecursiveSafetyAnalyzer(ctrl).canUseFastRecStop(lrr) && an.canOmitPrevCtx(lrr, lrf));
			g.rules.remove("__null__");
			lrr.recPrimaryAlts = null;
			assertTrue(an.canOmitPrevCtx(lrr, lrf));
			lrr.recPrimaryAlts = Collections.<LeftRecursiveRuleAltInfo>singletonList(null);
			assertTrue(an.canOmitPrevCtx(lrr, lrf));
			lrr.recOpAlts = null;
			assertTrue(an.canOmitPrevCtx(lrr, lrf));
			lrr.recOpAlts = new OrderedHashMap<Integer, LeftRecursiveRuleAltInfo>();
			lrr.recOpAlts.put(1, null);
			assertTrue(an.canOmitPrevCtx(lrr, lrf));
		}
		finally {
			g.namedActions = oGN;
			lrr.actions = oLA;
			lrr.namedActions = oLN;
			lrr.leftRecursiveRuleRefLabels = oLL;
			lrr.recPrimaryAlts = oPrim;
			lrr.recOpAlts = oOps;
		}

		OrderedHashMap<String, Rule> oRules = g.rules;
		try {
			g.rules = null;
			assertTrue(new JavaLeftRecursiveSafetyAnalyzer(ctrl).canUseFastRecStop(lrr));
		}
		finally {
			g.rules = oRules;
		}
		Grammar gInp = buildGrammar("grammar InpRef; u : u '+' u | A ; h : A { _input.LA(1); } ; A:'a';");
		assertFalse(new JavaLeftRecursiveSafetyAnalyzer(createController(new CodeGenerator(gInp), false))
			.canUseFastRecStop((LeftRecursiveRule) gInp.getRule("u")));
		JavaLeftRecursiveSafetyAnalyzer nullGAn = new JavaLeftRecursiveSafetyAnalyzer(
			new OutputModelController(new ParserFactory(new CodeGenerator(g.tool, null, "Java"))));
		assertFalse(nullGAn.canUseDirectPrecedence(lrr) || nullGAn.canUseFastRecStop(lrr));

		// 3. JavaIdentifierScanner lexical edge branches
		for (String hit : new String[]{
			"// comment \\u000A _prevctx", "/* _prevctx \\u0041 */", "\"\"\" _prevctx \"\"\"",
			"\"\\u0022 _prevctx\"", "\"\\u0027 _prevctx\"", "\"\\u005c _prevctx\"",
			"\"\\u000a _prevctx\"", "\"\\uuuu000d _prevctx\"", "\"\\u\"", "\"\\u"
		}) {
			assertTrue("Expected true for " + hit, JavaIdentifierScanner.containsIdentifier(hit, "_prevctx"));
		}
		for (String miss : new String[]{
			"// comment \\n _prevctx\\", "/* _prevctx * a \\ */", "/* _prevctx *", "/* trailing \\",
			"\"\"", "\"a\"", "\"\"a", "\"\\u0041 _prevctx\"", "String s = \"\\\"_prevctx\\n\";"
		}) {
			assertFalse("Expected false for " + miss, JavaIdentifierScanner.containsIdentifier(miss, "_prevctx"));
		}
	}

	private static CodeBlockForAlt wrap(ParserFactory pf, SrcOp op) {
		CodeBlockForAlt c = new CodeBlockForAlt(pf);
		c.addOp(op);
		return c;
	}

	private static void assertNotOptimized(LeftRecursiveRuleFunction fn, Grammar g, Target t, LL1Analyzer ll1) {
		fn.directPrecSwitch = null;
		JavaPrecedenceSwitchOptimizer.optimize(fn, g, t, ll1);
		assertNull(fn.directPrecSwitch);
	}

	private static <T extends ATNState> T addState(ATN atn, T st, int ruleIdx, Transition... transitions) {
		st.ruleIndex = ruleIdx;
		atn.addState(st);
		for (Transition tr : transitions) st.addTransition(tr);
		return st;
	}

	private static String parseTree(Constructor<?> lexC, Constructor<?> parC, Method startM, String input,
									PredictionMode mode, boolean optLl1, boolean profile, boolean forceGlobal,
									ANTLRErrorStrategy customHandler) throws Exception {
		Lexer lex = (Lexer) lexC.newInstance(CharStreams.fromString(input));
		lex.removeErrorListeners();
		Parser p = (Parser) parC.newInstance(new CommonTokenStream(lex));
		p.removeErrorListeners();
		if (profile) p.setProfile(true);
		if (customHandler != null) p.setErrorHandler(customHandler);
		p.getInterpreter().setPredictionMode(mode);
		p.getInterpreter().optimize_ll1 = optLl1;
		p.getInterpreter().force_global_context = forceGlobal;
		ParserRuleContext ctx = (ParserRuleContext) startM.invoke(p);
		return ctx.toStringTree(p) + "|errs=" + p.getNumberOfSyntaxErrors();
	}

	private static String parseListenerTrace(Constructor<?> lexC, Constructor<?> parC, Method startM,
											 String input, boolean optLl1) throws Exception {
		Lexer lex = (Lexer) lexC.newInstance(CharStreams.fromString(input));
		lex.removeErrorListeners();
		final Parser p = (Parser) parC.newInstance(new CommonTokenStream(lex));
		p.removeErrorListeners();
		p.getInterpreter().optimize_ll1 = optLl1;
		final StringBuilder trace = new StringBuilder();
		p.addParseListener(new ParseTreeListener() {
			@Override public void visitTerminal(TerminalNode n) {
				trace.append("T:").append(n.getText()).append('@').append(p.getState()).append(';');
			}
			@Override public void visitErrorNode(ErrorNode n) {
				trace.append("E:").append(n.getText()).append('@').append(p.getState()).append(';');
			}
			@Override public void enterEveryRule(ParserRuleContext c) {
				trace.append("IN:").append(c.getRuleIndex()).append('@').append(p.getState()).append(';');
			}
			@Override public void exitEveryRule(ParserRuleContext c) {
				trace.append("OUT:").append(c.getRuleIndex()).append('@').append(p.getState()).append(';');
			}
		});
		return ((ParserRuleContext) startM.invoke(p)).toStringTree(p) + "|" + trace;
	}
}
