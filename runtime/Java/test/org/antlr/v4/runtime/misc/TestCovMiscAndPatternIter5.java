/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.Dependents;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.ListTokenSource;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.RuleDependency;
import org.antlr.v4.runtime.RuleVersion;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.VocabularyImpl;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.LexerATNSimulator;
import org.antlr.v4.runtime.atn.ParserATNSimulator;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.dfa.DFA;
import org.antlr.v4.runtime.tree.pattern.ParseTreePatternMatcher;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Iteration 5 deep line &amp; branch coverage for {@link IntervalSetOps},
 * {@link IntervalSet}, {@link RuleDependencyChecker}, and
 * {@link ParseTreePatternMatcher}.
 */
public class TestCovMiscAndPatternIter5 {

	public static final class RecA extends Parser {
		public static final String[] ruleNames = new String[] { "aRule" };
		public RecA(TokenStream in) { super(in); }
		@RuleVersion(0)
		public void aRule() {}
		@Override public ATN getATN() { return null; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "A.g4"; }
	}

	public static final class RecB extends Parser {
		public static final String[] ruleNames = new String[] { "bRule" };
		public RecB(TokenStream in) { super(in); }
		@RuleVersion(0)
		public void bRule() {}
		@Override public ATN getATN() { return null; }
		@Override public String[] getRuleNames() { return ruleNames; }
		@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
		@Override public String getGrammarFileName() { return "B.g4"; }
	}

	/** Dependent holding two valid @RuleDependency annotations against TWO distinct recognizers. */
	public static final class DualRecognizerDependent {
		@RuleDependency(recognizer = RecA.class, rule = 0, version = 0, dependents = Dependents.SELF)
		public void usesA() {}

		@RuleDependency(recognizer = RecB.class, rule = 0, version = 0, dependents = Dependents.SELF)
		public void usesB() {}
	}

	/** Dependent valid against RecA but mismatched version against RecB. */
	public static final class BadVersionDualDependent {
		@RuleDependency(recognizer = RecA.class, rule = 0, version = 0, dependents = Dependents.SELF)
		public void usesA() {}

		@RuleDependency(recognizer = RecB.class, rule = 0, version = 99, dependents = Dependents.SELF)
		public void usesBadB() {}
	}

	private static final class CustomIntervalsSet extends IntervalSet {
		CustomIntervalsSet(List<Interval> raw) {
			super(raw);
		}
	}

	@Test
	public void testIntervalSetOpsEmptyTailMergeAndSubtractBranches() {
		// 1. IntervalSetOps tail-merge with large other set containing an inverted interval after a valid first interval
		IntervalSet base = IntervalSet.of(1, 5);
		IntervalSet withInverted = new CustomIntervalsSet(Arrays.asList(
			Interval.of(10, 12), Interval.of(20, 15), Interval.of(30, 32)));
		base.addAll(withInverted);
		assertTrue(base.contains(10));
		assertTrue(base.contains(30));

		// 2. IntervalSetOps L47 (equals with a == b and non-ASCII / empty set), L638 & L646 (subtract branches)
		IntervalSet empty = new IntervalSet();
		assertTrue(empty.equals(empty));
		IntervalSet high = IntervalSet.of(300, 310);
		assertTrue(high.equals(high));

		IntervalSet left = new IntervalSet();
		left.add(10, 20);
		left.add(30, 40);
		IntervalSet right = new IntervalSet();
		right.add(15, 25); // startsAfterNonDisjoint(mine) -> L638 / L646!
		right.add(50, 60); // disjoint after mine
		IntervalSet diff = IntervalSet.subtract(left, right);
		assertTrue(diff.contains(10));
		assertFalse(diff.contains(15));
		assertTrue(diff.contains(35));
	}

	@Test
	public void testRuleDependencyCheckerCrossRecognizerFilterL113() {
		// Valid dual-recognizer dependent passes (and second call hits isChecked fast path)
		RuleDependencyChecker.checkDependencies(DualRecognizerDependent.class);
		RuleDependencyChecker.checkDependencies(DualRecognizerDependent.class);

		// Mismatched RecB version on a dual-recognizer dependent must fail cleanly mentioning bRule
		try {
			RuleDependencyChecker.checkDependencies(BadVersionDualDependent.class);
			fail("expected IllegalStateException for mismatched RecB rule version");
		}
		catch (IllegalStateException expected) {
			assertTrue(expected.getMessage().contains("bRule"));
		}
	}

	@Test
	public void testParseTreePatternMatcherDirectRecognitionExceptionCatch() {
		final ATN lexAtn = new ATN(ATNType.LEXER, 4);
		TokensStartState m0 = new TokensStartState();
		lexAtn.addState(m0);
		lexAtn.defineDecisionState(m0);
		lexAtn.modeToStartState.add(m0);
		lexAtn.ruleToStartState = new RuleStartState[0];
		lexAtn.ruleToStopState = new RuleStopState[0];
		lexAtn.ruleToTokenType = new int[0];

		final ATN parAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState r0 = new RuleStartState(); r0.ruleIndex = 0;
		RuleStopState stop0 = new RuleStopState(); stop0.ruleIndex = 0;
		r0.stopState = stop0;
		parAtn.addState(r0); parAtn.addState(stop0);
		r0.addTransition(new AtomTransition(stop0, 1));
		parAtn.ruleToStartState = new RuleStartState[] { r0 };
		parAtn.ruleToStopState = new RuleStopState[] { stop0 };

		final Vocabulary vocab = new VocabularyImpl(new String[] { null, "'a'" }, new String[] { null, "A" });
		Lexer lex = new Lexer(CharStreams.fromString("a")) {
			@Override public ATN getATN() { return lexAtn; }
			@Override public String[] getRuleNames() { return new String[0]; }
			@Override public String[] getModeNames() { return new String[] { "DEFAULT_MODE" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String getGrammarFileName() { return "P.g4"; }
		};
		lex.setInterpreter(new LexerATNSimulator(lex, lexAtn));

		Parser par = new Parser(new CommonTokenStream(new ListTokenSource(Collections.<Token>emptyList()))) {
			@Override public ATN getATN() { return parAtn; }
			@Override public ATN getATNWithBypassAlts() { return parAtn; }
			@Override public String[] getRuleNames() { return new String[] { "r0" }; }
			@Override @Deprecated public String[] getTokenNames() { return new String[0]; }
			@Override public Vocabulary getVocabulary() { return vocab; }
			@Override public String getGrammarFileName() { return "P.g4"; }
		};
		par.setInterpreter(new ParserATNSimulator(par, parAtn));

		final RecognitionException boom = new RecognitionException("direct-re", par, par.getInputStream(), null);
		ParseTreePatternMatcher matcher = new ParseTreePatternMatcher(lex, par) {
			@Override
			public List<? extends Token> tokenize(String pattern) {
				Token throwingTok = new CommonToken(1, "a") {
					private static final long serialVersionUID = 1L;
					@Override
					public int getType() {
						throw boom;
					}
				};
				return Collections.singletonList(throwingTok);
			}
		};
		try {
			matcher.compile("a", 0);
			fail("expected direct RecognitionException");
		}
		catch (RecognitionException caught) {
			assertSame(boom, caught); // hits ParseTreePatternMatcher L272-273!
		}
	}

	@Test
	public void testIntervalSetOpsFlexibleHashMapAndRuleDependencyProcessorDeepBranches() throws Exception {
		// 1. IntervalSetOps L360-361 (!hasPrev in tryAppendTailMerge with >= 8 invalid intervals) & L638/L646 (theirs starts before mine)
		IntervalSet base = IntervalSet.of(1, 5);
		List<Interval> manyInvalid = new java.util.ArrayList<Interval>();
		for (int i = 0; i < 10; i++) {
			manyInvalid.add(Interval.of(20, 10));
		}
		base.addAll(new CustomIntervalsSet(manyInvalid)); // >= 8 intervals -> tryAppendTailMerge -> !hasPrev returns true (L361)!
		assertEquals(5, base.size());
		IntervalSet sub = IntervalSet.subtract(IntervalSet.of(10, 20), IntervalSet.of(5, 15)); // theirs starts before mine (L646)!
		assertFalse(sub.contains(15));
		assertTrue(sub.contains(16));

		// 2. FlexibleHashMap.tableSizeFor(cap >= MAXIMUM_CAPACITY) (L153-154)
		Integer maxCap = org.antlr.v4.runtime.RuntimeCoreTestSupport.invokeStatic(
			FlexibleHashMap.class, "tableSizeFor", new Class<?>[] { int.class }, 1 << 30);
		assertEquals(Integer.valueOf(1 << 30), maxCap);

		// 3. RuleDependencyProcessor deep lines & branches:
		//    - L144 (isSameResolvedType with null/ERROR a & b)
		//    - L206-207 (PARENTS parent >= ruleVersions.length continue!), L219 (CHILDREN), L232 (ANCESTORS), L245 (DESCENDANTS)
		//    - L368 (getRuleVersions index < 0 / >= length), L469-470 (getRuleNames catch IllegalArgumentException!)
		//    - L543/546 (findRuleDependencyProperty non-matching @RuleDependency mirror returns null)
		//    - L607 (unknown annotation key), L650 (matchesExpectedDependents null/empty expectedArray)
		// Build a 3-rule ATN: rule 2 -> rule 0 -> rule 2 (mutual recursion between 0 and 2, plus rule 1 -> rule 0)
		// while recognizer declares only 2 rules (RULE_r0=0, RULE_r1=1) so ruleVersions.length == 2 and parent/child/anc/desc bit 2 >= 2!
		ATN gAtn = new ATN(ATNType.PARSER, 4);
		RuleStartState[] starts = new RuleStartState[3];
		RuleStopState[] stops = new RuleStopState[3];
		for (int i = 0; i < 3; i++) {
			starts[i] = new RuleStartState(); starts[i].ruleIndex = i;
			stops[i] = new RuleStopState(); stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			gAtn.addState(starts[i]); gAtn.addState(stops[i]);
		}
		org.antlr.v4.runtime.atn.BasicBlockStartState d0 = new org.antlr.v4.runtime.atn.BasicBlockStartState(); d0.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BlockEndState d0End = new org.antlr.v4.runtime.atn.BlockEndState(); d0End.ruleIndex = 0;
		d0.endState = d0End; d0End.startState = d0;
		org.antlr.v4.runtime.atn.BasicState call0From2 = new org.antlr.v4.runtime.atn.BasicState(); call0From2.ruleIndex = 2;
		org.antlr.v4.runtime.atn.BasicState call2From0 = new org.antlr.v4.runtime.atn.BasicState(); call2From0.ruleIndex = 0;
		org.antlr.v4.runtime.atn.BasicState call0From1 = new org.antlr.v4.runtime.atn.BasicState(); call0From1.ruleIndex = 1;
		org.antlr.v4.runtime.atn.BasicState call1From0 = new org.antlr.v4.runtime.atn.BasicState(); call1From0.ruleIndex = 0;
		gAtn.addState(d0); gAtn.addState(d0End);
		gAtn.addState(call0From2); gAtn.addState(call2From0); gAtn.addState(call0From1); gAtn.addState(call1From0);
		gAtn.defineDecisionState(d0);
		starts[2].addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(call0From2));
		call0From2.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(starts[0], 0, 0, stops[2]));
		starts[0].addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(d0));
		d0.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(call2From0));
		d0.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(call1From0));
		call2From0.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(starts[2], 2, 0, d0End));
		call1From0.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(starts[1], 1, 0, d0End));
		d0End.addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(stops[0]));
		starts[1].addTransition(new org.antlr.v4.runtime.atn.EpsilonTransition(call0From1));
		call0From1.addTransition(new org.antlr.v4.runtime.atn.RuleTransition(starts[0], 0, 0, stops[1]));
		gAtn.ruleToStartState = starts;
		gAtn.ruleToStopState = stops;
		final String serializedAtn = new String(
			org.antlr.v4.runtime.atn.ATNSerializer.getSerializedAsChars(gAtn, Arrays.asList("r0", "r1", "r2")));

		final List<String> diags = new java.util.ArrayList<String>();
		final javax.lang.model.type.DeclaredType recMirror = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.type.DeclaredType.class, "RecMirror", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					return "getKind".equals(m.getName()) ? javax.lang.model.type.TypeKind.DECLARED : org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		final javax.lang.model.type.DeclaredType rdTypeMirror = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.type.DeclaredType.class, "RDMirror", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					return "getKind".equals(m.getName()) ? javax.lang.model.type.TypeKind.DECLARED : org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		final javax.lang.model.type.DeclaredType errMirror = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.type.DeclaredType.class, "ErrMirror", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					return "getKind".equals(m.getName()) ? javax.lang.model.type.TypeKind.ERROR : org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});

		// Build recognizer TypeElement with RULE_r0=0, RULE_r1=1, RULE_neg=-1 (L368), RULE_oob=9 (L368), _serializedATN
		final javax.lang.model.element.VariableElement fR0 = mockRuleField("RULE_r0", Integer.valueOf(0), false);
		final javax.lang.model.element.VariableElement fR1 = mockRuleField("RULE_r1", Integer.valueOf(1), false);
		final javax.lang.model.element.VariableElement fNeg = mockRuleField("RULE_neg", Integer.valueOf(-1), false);
		final javax.lang.model.element.VariableElement fOob = mockRuleField("RULE_oob", Integer.valueOf(9), true);
		final javax.lang.model.element.VariableElement fAtn = mockRuleField("_serializedATN", serializedAtn, false);
		final javax.lang.model.element.TypeElement recTypeEl = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.TypeElement.class, "RecEl", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					if ("asType".equals(m.getName())) return recMirror;
					if ("getKind".equals(m.getName())) return javax.lang.model.element.ElementKind.CLASS;
					if ("getEnclosedElements".equals(m.getName())) return Arrays.<javax.lang.model.element.Element>asList(fR0, fR1, fNeg, fOob, fAtn);
					return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		final javax.lang.model.element.TypeElement rdTypeEl = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.TypeElement.class, "RDEl", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					return "asType".equals(m.getName()) ? rdTypeMirror : org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});

		RuleDependencyProcessor proc = new RuleDependencyProcessor();
		proc.init(new javax.annotation.processing.ProcessingEnvironment() {
			final javax.annotation.processing.Messager msgr = new javax.annotation.processing.Messager() {
				@Override public void printMessage(javax.tools.Diagnostic.Kind k, CharSequence m) { diags.add(k + ":" + m); }
				@Override public void printMessage(javax.tools.Diagnostic.Kind k, CharSequence m, javax.lang.model.element.Element e) { printMessage(k, m); }
				@Override public void printMessage(javax.tools.Diagnostic.Kind k, CharSequence m, javax.lang.model.element.Element e, javax.lang.model.element.AnnotationMirror a) { printMessage(k, m); }
				@Override public void printMessage(javax.tools.Diagnostic.Kind k, CharSequence m, javax.lang.model.element.Element e, javax.lang.model.element.AnnotationMirror a, javax.lang.model.element.AnnotationValue v) { printMessage(k, m); }
			};
			final javax.lang.model.util.Elements elems = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
				javax.lang.model.util.Elements.class, "elems", new java.lang.reflect.InvocationHandler() {
					@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
						if ("getTypeElement".equals(m.getName())) {
							if (RuleDependencyProcessor.RuleDependencyClassName.equals(a[0].toString())) return rdTypeEl;
							return null;
						}
						if ("getAllMembers".equals(m.getName())) return recTypeEl.getEnclosedElements();
						return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
					}
				});
			final javax.lang.model.util.Types types = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
				javax.lang.model.util.Types.class, "types", new java.lang.reflect.InvocationHandler() {
					@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
						if ("asElement".equals(m.getName())) return a[0] == recMirror ? recTypeEl : null;
						if ("isAssignable".equals(m.getName())) return Boolean.TRUE;
						if ("isSameType".equals(m.getName())) return a[0] == a[1];
						return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
					}
				});
			@Override public java.util.Map<String, String> getOptions() { return Collections.emptyMap(); }
			@Override public javax.annotation.processing.Messager getMessager() { return msgr; }
			@Override public javax.annotation.processing.Filer getFiler() { return null; }
			@Override public javax.lang.model.util.Elements getElementUtils() { return elems; }
			@Override public javax.lang.model.util.Types getTypeUtils() { return types; }
			@Override public javax.lang.model.SourceVersion getSourceVersion() { return javax.lang.model.SourceVersion.latestSupported(); }
			@Override public java.util.Locale getLocale() { return java.util.Locale.ROOT; }
		});

		// Hit isSameResolvedType (L144) with null & ERROR mirrors
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.RuntimeCoreTestSupport.invoke(
			proc, RuleDependencyProcessor.class, "isSameResolvedType",
			new Class<?>[] { javax.lang.model.type.TypeMirror.class, javax.lang.model.type.TypeMirror.class },
			null, recMirror));
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.RuntimeCoreTestSupport.invoke(
			proc, RuleDependencyProcessor.class, "isSameResolvedType",
			new Class<?>[] { javax.lang.model.type.TypeMirror.class, javax.lang.model.type.TypeMirror.class },
			recMirror, null));
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.RuntimeCoreTestSupport.invoke(
			proc, RuleDependencyProcessor.class, "isSameResolvedType",
			new Class<?>[] { javax.lang.model.type.TypeMirror.class, javax.lang.model.type.TypeMirror.class },
			errMirror, recMirror));
		assertEquals(Boolean.FALSE, org.antlr.v4.runtime.RuntimeCoreTestSupport.invoke(
			proc, RuleDependencyProcessor.class, "isSameResolvedType",
			new Class<?>[] { javax.lang.model.type.TypeMirror.class, javax.lang.model.type.TypeMirror.class },
			recMirror, errMirror));

		// Build RuleDependency proxy with dependents={PARENTS, CHILDREN, ANCESTORS, DESCENDANTS} on rule 0, version 5 (> 0 -> triggers findRuleDependencyProperty!)
		// Include an unknown key in its AnnotationMirror to hit L607 false & L543/546 mismatch!
		final RuleDependency depAll = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			RuleDependency.class, "DepAll", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					if ("recognizer".equals(m.getName())) throw new javax.lang.model.type.MirroredTypeException(recMirror);
					if ("rule".equals(m.getName())) return Integer.valueOf(0);
					if ("version".equals(m.getName())) return Integer.valueOf(5);
					if ("dependents".equals(m.getName())) {
						return new Dependents[] { Dependents.PARENTS, Dependents.CHILDREN, Dependents.ANCESTORS, Dependents.DESCENDANTS };
					}
					return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		final javax.lang.model.element.ExecutableElement unknownKey = mockExecName("unknownProp");
		final javax.lang.model.element.AnnotationValue dummyVal = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.AnnotationValue.class, "val", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					return "getValue".equals(m.getName()) ? Integer.valueOf(99) : org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		final javax.lang.model.element.AnnotationMirror nonMatchMirror = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.AnnotationMirror.class, "NonMatch", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					if ("getAnnotationType".equals(m.getName())) return rdTypeMirror;
					if ("getElementValues".equals(m.getName())) return Collections.singletonMap(unknownKey, dummyVal);
					return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		final javax.lang.model.element.Element depHost = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.Element.class, "Host", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					if ("getAnnotationMirrors".equals(m.getName())) return Collections.singletonList(nonMatchMirror);
					return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});

		List<Tuple2<RuleDependency, javax.lang.model.element.Element>> depList =
			Collections.singletonList(Tuple.create(depAll, depHost));
		org.antlr.v4.runtime.RuntimeCoreTestSupport.invoke(
			proc, RuleDependencyProcessor.class, "checkDependencies",
			new Class<?>[] { List.class, javax.lang.model.type.TypeMirror.class }, depList, recMirror);
		assertTrue(diags.size() >= 2); // IAE error + version mismatch + out-of-bounds RULE_neg!

		// Hit matchesExpectedDependents (L650) with null & empty dependents() array!
		final RuleDependency depNullArr = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			RuleDependency.class, "DepNullArr", new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					return "dependents".equals(m.getName()) ? null : org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		assertEquals(Boolean.TRUE, org.antlr.v4.runtime.RuntimeCoreTestSupport.invokeStatic(
			RuleDependencyProcessor.class, "matchesExpectedDependents",
			new Class<?>[] { RuleDependency.class, java.util.EnumSet.class },
			depNullArr, java.util.EnumSet.noneOf(Dependents.class)));
	}

	private static javax.lang.model.element.ExecutableElement mockExecName(final String nameStr) {
		final javax.lang.model.element.Name n = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.Name.class, nameStr, new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					if ("contentEquals".equals(m.getName())) return Boolean.valueOf(nameStr.contentEquals((CharSequence) a[0]));
					if ("toString".equals(m.getName())) return nameStr;
					return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		return org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.ExecutableElement.class, nameStr, new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					return "getSimpleName".equals(m.getName()) ? n : org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
	}

	private static javax.lang.model.element.VariableElement mockRuleField(final String fieldName, final Object constVal, final boolean returnZeroFirst) {
		final javax.lang.model.element.Name n = org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.Name.class, fieldName, new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					if ("toString".equals(m.getName())) return fieldName;
					if ("contentEquals".equals(m.getName())) return Boolean.valueOf(fieldName.contentEquals((CharSequence) a[0]));
					return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
		final int[] calls = new int[1];
		return org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy(
			javax.lang.model.element.VariableElement.class, fieldName, new java.lang.reflect.InvocationHandler() {
				@Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
					String mn = m.getName();
					if ("getKind".equals(mn)) return javax.lang.model.element.ElementKind.FIELD;
					if ("getModifiers".equals(mn)) {
						return new java.util.HashSet<javax.lang.model.element.Modifier>(
							Arrays.asList(javax.lang.model.element.Modifier.PUBLIC, javax.lang.model.element.Modifier.STATIC, javax.lang.model.element.Modifier.FINAL));
					}
					if ("getSimpleName".equals(mn)) {
						return n;
					}
					if ("getConstantValue".equals(mn)) {
						if (returnZeroFirst && calls[0]++ == 0) {
							return Integer.valueOf(0);
						}
						return constVal;
					}
					return org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
				}
			});
	}
}
