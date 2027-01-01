/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Dependents;
import org.antlr.v4.runtime.RuleDependencies;
import org.antlr.v4.runtime.RuleDependency;
import org.antlr.v4.runtime.RuleVersion;
import org.antlr.v4.runtime.RuntimeCoreTestSupport;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNType;
import org.antlr.v4.runtime.atn.BasicState;
import org.antlr.v4.runtime.atn.EpsilonTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.RuleStopState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.junit.Test;

import javax.annotation.processing.Filer;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.Name;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.MirroredTypeException;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.annotation.AnnotationTypeMismatchException;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.getField;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.invoke;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.invokeStatic;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.newInstance;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Consolidated tests for {@link RuleDependencyProcessor}, covering metadata,
 * {@code RuleRelations}, stubbed mirror edge cases, cyclic graph bounds, and
 * end-to-end {@link JavaCompiler} annotation-processing rounds.
 */
public class TestRuleDependencyProcessor {

	@Test
	public void metadataConstantsAndRuleRelationsGraph() throws Exception {
		assertEquals(RuleDependency.class.getCanonicalName(), RuleDependencyProcessor.RuleDependencyClassName);
		assertEquals(RuleDependencies.class.getCanonicalName(), RuleDependencyProcessor.RuleDependenciesClassName);
		assertEquals(RuleVersion.class.getCanonicalName(), RuleDependencyProcessor.RuleVersionClassName);

		RuleDependencyProcessor proc = new RuleDependencyProcessor();
		assertEquals(SourceVersion.latestSupported(), proc.getSupportedSourceVersion());
		assertTrue(proc.getSupportedAnnotationTypes().contains(RuleDependencyProcessor.RuleDependencyClassName));

		RuleDependencyProcessor.RuleDependencyProperty[] props =
			RuleDependencyProcessor.RuleDependencyProperty.values();
		assertEquals(4, props.length);
		for (String name : new String[] { "RECOGNIZER", "RULE", "VERSION", "DEPENDENTS" }) {
			assertEquals(name, RuleDependencyProcessor.RuleDependencyProperty.valueOf(name).name());
		}

		// RuleRelations graph: 0 -> 1 -> 2 -> 3 and 0 -> 2
		Class<?> rrClass = Class.forName("org.antlr.v4.runtime.misc.RuleDependencyProcessor$RuleRelations");
		Object rel = newInstance(rrClass, new Class<?>[] { int.class }, 4);
		Class<?>[] twoInts = { int.class, int.class };
		assertEquals(Boolean.FALSE, invoke(rel, rrClass, "addRuleInvocation", twoInts, -1, 0));
		assertEquals(Boolean.TRUE, invoke(rel, rrClass, "addRuleInvocation", twoInts, 0, 1));
		assertEquals(Boolean.FALSE, invoke(rel, rrClass, "addRuleInvocation", twoInts, 0, 1));
		assertEquals(Boolean.TRUE, invoke(rel, rrClass, "addRuleInvocation", twoInts, 1, 2));
		assertEquals(Boolean.TRUE, invoke(rel, rrClass, "addRuleInvocation", twoInts, 0, 2));
		assertEquals(Boolean.TRUE, invoke(rel, rrClass, "addRuleInvocation", twoInts, 2, 3));

		BitSet[] parents = (BitSet[]) getField(rel, rrClass, "parents");
		BitSet[] children = (BitSet[]) getField(rel, rrClass, "children");
		assertTrue(parents[1].get(0) && parents[2].get(1) && parents[2].get(0));
		assertTrue(children[0].get(1) && children[0].get(2));

		BitSet anc3 = invoke(rel, rrClass, "getAncestors", new Class<?>[] { int.class }, 3);
		assertTrue(anc3.get(0) && anc3.get(1) && anc3.get(2));
		assertEquals(0, ((BitSet) invoke(rel, rrClass, "getAncestors", new Class<?>[] { int.class }, 0)).cardinality());

		BitSet desc0 = invoke(rel, rrClass, "getDescendants", new Class<?>[] { int.class }, 0);
		assertTrue(desc0.get(1) && desc0.get(2) && desc0.get(3));
		assertEquals(0, ((BitSet) invoke(rel, rrClass, "getDescendants", new Class<?>[] { int.class }, 3)).cardinality());
	}

	@Test
	public void getDependenciesAndRecognizerTypeReflection() throws Exception {
		MockProcEnv env = new MockProcEnv();
		RuleDependencyProcessor proc = env.initProcessor();

		RoundEnvironment emptyRound = env.roundEnv(Collections.<Element>emptySet(), Collections.<Element>emptySet(), true);
		assertFalse(proc.process(Collections.singleton(env.ruleDepEl), emptyRound));
		assertFalse(proc.process(Collections.<TypeElement>emptySet(),
			env.roundEnv(Collections.<Element>emptySet(), Collections.<Element>emptySet(), false)));
		assertTrue(RuleDependencyProcessor.getDependencies(emptyRound).isEmpty());

		// Non-TypeElement / null recognizer guard (unresolved ErrorType)
		env.returnNullRecognizerElement = true;
		Element errorRecEl = env.element("errRec", env.ruleDep(env.recType, 0, 1, Dependents.SELF),
			null, Collections.<AnnotationMirror>emptyList());
		assertTrue(proc.process(Collections.singleton(env.ruleDepEl),
			env.roundEnv(Collections.singleton(errorRecEl), Collections.<Element>emptySet(), false)));
		assertEquals(0, ((String[]) invoke(proc, RuleDependencyProcessor.class, "getRuleNames",
			new Class<?>[] { TypeMirror.class }, env.recType)).length);
		assertEquals(1, ((int[]) invoke(proc, RuleDependencyProcessor.class, "getRuleVersions",
			new Class<?>[] { TypeMirror.class, String[].class }, env.recType, new String[] { "a" })).length);
		assertNull(invoke(proc, RuleDependencyProcessor.class, "getRuleMethod",
			new Class<?>[] { TypeMirror.class, String.class }, env.recType, "a"));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "getSerializedATN",
			new Class<?>[] { TypeMirror.class }, env.recType));
		env.returnNullRecognizerElement = false;

		RuleDependency singleDep = DependentSample.class.getDeclaredField("single").getAnnotation(RuleDependency.class);
		RuleDependencies multiDeps = DependentSample.class.getDeclaredField("multi").getAnnotation(RuleDependencies.class);
		RoundEnvironment populated = env.roundEnv(
			Collections.singleton(env.element("single", singleDep, null, Collections.<AnnotationMirror>emptyList())),
			Collections.singleton(env.element("multi", null, multiDeps, Collections.<AnnotationMirror>emptyList())),
			false);
		List<Tuple2<RuleDependency, Element>> found = RuleDependencyProcessor.getDependencies(populated);
		assertEquals(2, found.size());
		assertEquals(0, found.get(0).getItem1().rule());

		RoundEnvironment nullAnn = env.roundEnv(
			Collections.singleton(env.element("n1", null, null, Collections.<AnnotationMirror>emptyList())),
			new HashSet<Element>(Arrays.asList(
				env.element("n2", null, null, Collections.<AnnotationMirror>emptyList()),
				env.element("n3", null, env.nullRuleDependencies(), Collections.<AnnotationMirror>emptyList()))),
			false);
		assertTrue(RuleDependencyProcessor.getDependencies(nullAnn).isEmpty());

		try {
			invokeStatic(RuleDependencyProcessor.class, "getRecognizerType",
				new Class<?>[] { RuleDependency.class }, singleDep);
			fail("expected UnsupportedOperationException");
		}
		catch (UnsupportedOperationException expected) {
			assertNotNull(expected);
		}
	}

	@Test
	public void stubbedMirrorsAndMalformedProperties() throws Exception {
		MockProcEnv env = new MockProcEnv();
		RuleDependencyProcessor proc = env.initProcessor();
		Class<?>[] checkSig = { List.class, TypeMirror.class };
		Class<?>[] findSig = { Tuple2.class, RuleDependencyProcessor.RuleDependencyProperty.class };
		Class<?>[] innerSig = { Tuple2.class, AnnotationMirror.class, RuleDependencyProcessor.RuleDependencyProperty.class };

		invoke(proc, RuleDependencyProcessor.class, "checkDependencies", checkSig,
			Collections.singletonList(env.depTuple(env.otherType, 0, 0, Dependents.SELF)), env.recType);

		env.messages.clear();
		invoke(proc, RuleDependencyProcessor.class, "checkDependencies", checkSig,
			Collections.singletonList(env.depTuple(env.recType, 99, 0, Dependents.SELF)), env.recType);
		assertTrue(containsMsg(env.messages, "unknown rule"));

		env.messages.clear();
		env.installBasicRules(buildWideInvocationAtn(), 0, false);
		env.members.add(env.field("RULE_f", true, Integer.valueOf(5)));
		invoke(proc, RuleDependencyProcessor.class, "checkDependencies", checkSig,
			Collections.singletonList(env.depTuple(env.recType, 0, 0, Dependents.PARENTS, Dependents.CHILDREN)),
			env.recType);

		env.messages.clear();
		env.installBasicRules(null, 0, false);
		invoke(proc, RuleDependencyProcessor.class, "checkDependencies", checkSig,
			Collections.singletonList(env.depTuple(env.recType, 0, 5, Dependents.SELF)), env.recType);
		assertTrue(containsMsg(env.messages, "maximum dependency version"));

		env.messages.clear();
		env.installBasicRules(null, 2, false);
		invoke(proc, RuleDependencyProcessor.class, "checkDependencies", checkSig,
			Collections.singletonList(env.depTuple(env.recType, 0, 0, Dependents.SELF)), env.recType);
		assertTrue(containsMsg(env.messages, "has version"));

		env.messages.clear();
		env.installBasicRules(null, 0, false);
		invoke(proc, RuleDependencyProcessor.class, "checkDependencies", checkSig,
			Collections.singletonList(env.depTuple(env.recType, 0, 0, Dependents.SIBLINGS)), env.recType);
		assertTrue(containsMsg(env.messages, "Cannot validate"));

		env.messages.clear();
		invoke(proc, RuleDependencyProcessor.class, "checkDependencies", checkSig,
			Collections.singletonList(env.mismatchingDepTuple()), env.recType);
		assertTrue(containsMsg(env.messages, "Could not validate"));

		// getRuleVersions with null @RuleVersion value + throwing getAnnotation
		env.messages.clear();
		env.members = Arrays.<Element>asList(
			env.field("RULE_a", true, 0),
			env.field("RULE_b", true, 1),
			env.method("a", Collections.singletonList(env.mirror(env.ruleVerType, null)), null, false),
			env.method("b", Collections.singletonList(env.mirror(env.ruleVerType, null)), null, true));
		invoke(proc, RuleDependencyProcessor.class, "getRuleVersions",
			new Class<?>[] { TypeMirror.class, String[].class }, env.recType, new String[] { "a", "b" });
		assertTrue(containsMsg(env.messages, "Exception occurred"));

		// hasRuleVersionAnnotation: missing RuleVersion type, then non-RuleVersion mirror
		env.hideRuleVersion = true;
		assertFalse((Boolean) invoke(proc, RuleDependencyProcessor.class, "hasRuleVersionAnnotation",
			new Class<?>[] { ExecutableElement.class },
			env.method("a", Collections.singletonList(env.mirror(env.ruleVerType, null)), null, false)));
		env.hideRuleVersion = false;
		assertFalse((Boolean) invoke(proc, RuleDependencyProcessor.class, "hasRuleVersionAnnotation",
			new Class<?>[] { ExecutableElement.class },
			env.method("a", Collections.singletonList(env.mirror(env.ruleDepType, null)), null, false)));

		// Outer container & inner findRuleDependencyProperty malformed + ECJ AnnotationValue wrapper cases
		Tuple2<RuleDependency, Element> dep = env.depTuple(env.recType, 1, 1, Dependents.SELF, Dependents.PARENTS);
		AnnotationMirror ecjNested = env.namedMirror(env.ruleDepType, "recognizer", env.recType, "rule", 1, "version", 1);
		AnnotationMirror ecjContainer = env.namedMirror(env.ruleDepsType, "value", Collections.singletonList(env.annVal(ecjNested)));
		assertNotNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", findSig,
			Tuple.create(dep.getItem1(), env.element("ecj", null, null, Collections.singletonList(ecjContainer))),
			RuleDependencyProcessor.RuleDependencyProperty.RULE));

		// OpenJDK javac semantics: isSameType(ErrorType, X) == true and asElement(ErrorType) != null
		assertNull(invoke(proc, RuleDependencyProcessor.class, "asTypeElement", new Class<?>[] { TypeMirror.class }, env.errorType));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "asTypeElement", new Class<?>[] { TypeMirror.class }, new Object[] { null }));
		assertFalse((Boolean) invoke(proc, RuleDependencyProcessor.class, "hasRuleVersionAnnotation",
			new Class<?>[] { ExecutableElement.class },
			env.method("a", Collections.singletonList(env.mirror(env.errorType, null)), null, false)));
		env.messages.clear();
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", findSig,
			Tuple.create(dep.getItem1(), env.element("errAnn", null, null, Collections.singletonList(env.mirror(env.errorType, null)))),
			RuleDependencyProcessor.RuleDependencyProperty.RULE));
		assertTrue("ErrorType annotation mirror must not match @RuleDependency: " + env.messages, env.messages.isEmpty());

		Object[][] outerCases = {
			{ "value", env.annVal("nope"), "Expected array" },
			{ "value", env.annVal(Collections.singletonList("x")), "Expected RuleDependency annotation mirror" },
			{ "other", env.annVal(1), "Unexpected annotation property" },
			{ "value", env.annVal(Collections.singletonList(env.namedMirror(env.ruleDepType, "rule", "bad"))), null }
		};
		for (Object[] c : outerCases) {
			env.messages.clear();
			AnnotationMirror container = env.namedMirror(env.ruleDepsType, (String) c[0], c[1]);
			Tuple2<RuleDependency, Element> wrapped = Tuple.create(dep.getItem1(),
				env.element("w", null, null, Collections.singletonList(container)));
			assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", findSig,
				wrapped, RuleDependencyProcessor.RuleDependencyProperty.RULE));
			if (c[2] != null) {
				assertTrue("Missing " + c[2] + " in " + env.messages, containsMsg(env.messages, (String) c[2]));
			}
		}

		// Null TypeElement guards for RuleDependency / RuleDependencies
		env.hideRuleDependencyTypes = true;
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", findSig,
			Tuple.create(dep.getItem1(), env.element("w", null, null, Collections.singletonList(env.mirror(env.ruleDepType, null)))),
			RuleDependencyProcessor.RuleDependencyProperty.RULE));
		env.hideRuleDependencyTypes = false;

		RuleDependencyProcessor.RuleDependencyProperty RULE = RuleDependencyProcessor.RuleDependencyProperty.RULE;
		RuleDependencyProcessor.RuleDependencyProperty REC = RuleDependencyProcessor.RuleDependencyProperty.RECOGNIZER;
		RuleDependencyProcessor.RuleDependencyProperty VER = RuleDependencyProcessor.RuleDependencyProperty.VERSION;
		RuleDependencyProcessor.RuleDependencyProperty DEPS = RuleDependencyProcessor.RuleDependencyProperty.DEPENDENTS;
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "rule", "no"), RULE));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "recognizer", "no"), REC));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "recognizer", env.otherType), REC));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "recognizer", env.errorType), REC));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "version", "no"), VER));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "version", 9), VER));
		assertNotNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "recognizer", env.recType), REC));

		// Dependents member matching, empty dependents={}, disambiguation, and malformed values
		Tuple2<RuleDependency, Element> emptyDep = env.depTuple(env.recType, 1, 1);
		AnnotationMirror emptyDepsMirror = env.namedMirror(env.ruleDepType,
			"recognizer", env.recType, "rule", 1, "version", 1, "dependents", Collections.emptyList());
		assertNotNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			emptyDep, emptyDepsMirror, DEPS));
		Tuple2<RuleDependency, Element> siblingsDep = env.depTuple(env.recType, 1, 1, Dependents.SIBLINGS);
		AnnotationMirror siblingsMirror = env.namedMirror(env.ruleDepType,
			"recognizer", env.recType, "rule", 1, "version", 1,
			"dependents", Collections.singletonList(env.annVal(env.field("SIBLINGS", true, null))));
		AnnotationMirror parentsMirror = env.namedMirror(env.ruleDepType,
			"recognizer", env.recType, "rule", 1, "version", 1,
			"dependents", Collections.singletonList(env.annVal(env.field("PARENTS", true, null))));
		assertNotNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			siblingsDep, siblingsMirror, DEPS));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			siblingsDep, parentsMirror, DEPS));
		// Malformed dependents values: non-list, non-VariableElement, unknown enum constant
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			siblingsDep, env.namedMirror(env.ruleDepType, "recognizer", env.recType, "rule", 1, "version", 1, "dependents", "bad"), DEPS));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			siblingsDep, env.namedMirror(env.ruleDepType, "recognizer", env.recType, "rule", 1, "version", 1, "dependents", Collections.singletonList("bad")), DEPS));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			siblingsDep, env.namedMirror(env.ruleDepType, "recognizer", env.recType, "rule", 1, "version", 1, "dependents", Collections.singletonList(env.annVal(env.field("UNKNOWN_DEP", true, null)))), DEPS));
		// Omitted dependents matches default {SELF, PARENTS} and returns null for DEPENDENTS (allowing RULE fallback)
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "recognizer", env.recType, "rule", 1, "version", 1), DEPS));

		env.messages.clear();
		AnnotationMirror emptyMirror = env.mirror(env.ruleDepType, null);
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig, dep, emptyMirror, VER));
		assertTrue(containsMsg(env.messages, "recognizer()") && containsMsg(env.messages, "rule()")
			&& containsMsg(env.messages, "version()"));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig, dep, emptyMirror, REC));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig, dep, emptyMirror, RULE));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "recognizer", env.recType, "version", 1), VER));
		assertNull(invoke(proc, RuleDependencyProcessor.class, "findRuleDependencyProperty", innerSig,
			dep, env.namedMirror(env.ruleDepType, "recognizer", env.recType, "rule", 1), VER));
	}

	@Test
	public void cyclicGraphBoundsAndFieldMethodEdges() {
		String cyclicAtn = buildCyclicThreeRuleSerializedAtn();
		MockProcEnv env = new MockProcEnv();
		AnnotationMirror verMirror = env.mirror(env.ruleVerType, null);
		AnnotationMirror otherMirror = env.mirror(env.otherAnnType, null);

		// Scenario A: only RULE_r0 declared so relation indices >= ruleVersions.length
		env.members = Arrays.<Element>asList(
			env.field("RULE_", true, 0),
			env.field("RULE_Upper", true, 0),
			env.field("RULE_neg", true, -1),
			env.field("RULE_r0", true, 0),
			env.field("OTHER_STR", true, "ignored"),
			env.field("_serializedATN", false, "nonstatic"),
			env.field("_serializedATN", true, 123),
			env.field("_serializedATN", true, cyclicAtn),
			env.method("r0", Collections.<AnnotationMirror>emptyList(), null, false),
			env.method("r0", Collections.singletonList(verMirror), env.ruleVersion(1), false));

		AnnotationMirror depMirror = env.namedMirror(env.ruleDepType,
			"recognizer", env.recType, "rule", -1, "version", 1);
		Set<Element> elsA = new HashSet<Element>(Arrays.asList(
			env.element("elAll", env.ruleDep(env.recType, 0, 1,
				Dependents.PARENTS, Dependents.CHILDREN, Dependents.ANCESTORS, Dependents.DESCENDANTS),
				null, Collections.<AnnotationMirror>emptyList()),
			env.element("elNeg", env.ruleDep(env.recType, -1, 1, Dependents.SELF, Dependents.PARENTS),
				null, Arrays.asList(otherMirror, depMirror)),
			env.element("elOob", env.ruleDep(env.recType, 5, 1, Dependents.SELF),
				null, Collections.<AnnotationMirror>emptyList())));

		RuleDependencyProcessor proc = env.initProcessor();
		assertTrue(proc.process(Collections.singleton(env.ruleDepEl),
			env.roundEnv(elsA, Collections.<Element>emptySet(), false)));
		assertTrue(containsMsg(env.messages, "unknown rule -1@1"));
		assertTrue(containsMsg(env.messages, "unknown rule 5@1"));
		assertTrue(containsMsg(env.messages, "Rule index -1"));

		// Scenario B: all 3 rules declared -> checked.get(...) == true + SIBLINGS warning
		env.messages.clear();
		env.members = Arrays.<Element>asList(
			env.field("RULE_r0", true, 0),
			env.field("RULE_r1", true, 1),
			env.field("RULE_r2", true, 2),
			env.field("_serializedATN", true, cyclicAtn),
			env.method("r0", Collections.singletonList(verMirror), env.ruleVersion(1), false),
			env.method("r1", Collections.singletonList(verMirror), env.ruleVersion(1), false),
			env.method("r2", Collections.singletonList(verMirror), env.ruleVersion(1), false));
		Element elCycle = env.element("elCycle", env.ruleDep(env.recType, 0, 1,
			Dependents.PARENTS, Dependents.CHILDREN, Dependents.ANCESTORS, Dependents.DESCENDANTS, Dependents.SIBLINGS),
			null, Collections.<AnnotationMirror>emptyList());
		assertTrue(proc.process(Collections.singleton(env.ruleDepEl),
			env.roundEnv(Collections.singleton(elCycle), Collections.<Element>emptySet(), false)));
		assertTrue(containsMsg(env.messages, "WARNING:Cannot validate the following dependents"));
	}

	@Test
	public void annotationProcessorEndToEndViaJavaCompiler() throws Exception {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if (compiler == null) {
			return;
		}
		ATN atn = RuntimeCoreTestSupport.buildChainInvocationAtn(3);
		String serLiteral = toJavaStringLiteral(ATNSerializer.getSerializedAsString(atn, Arrays.asList("a", "b", "c")));

		File tmp = Files.createTempDirectory("rdp-e2e").toFile();
		try {
			File out = new File(tmp, "classes");
			Files.createDirectories(out.toPath());

			File pkg1 = new File(tmp, "src/proc");
			Files.createDirectories(pkg1.toPath());
			File pJava = new File(pkg1, "P.java");
			File uJava = new File(pkg1, "U.java");
			writeFile(pJava,
				"package proc;\nimport org.antlr.v4.runtime.*;\nimport org.antlr.v4.runtime.atn.*;\n" +
				"public class P extends Recognizer<Token, ATNSimulator> {\n" +
				"  public static final int RULE_a = 0, RULE_b = 1, RULE_c = 2, RULE_Bad = 3, RULE_a$variant = 0, RULE_d = 3, RULE_neg = -1;\n" +
				"  public static final String[] ruleNames = {\"a\",\"b\",\"c\",\"d\"};\n" +
				"  public static final String _serializedATN = " + serLiteral + ";\n" +
				"  @RuleVersion(1) public void a() {}\n" +
				"  @RuleVersion(2) public void b() {}\n" +
				"  @RuleVersion(0) public void c() {}\n" +
				"  public void notARule() {}\n" +
				"  public String[] getTokenNames() { return new String[0]; }\n" +
				"  public String[] getRuleNames() { return ruleNames; }\n" +
				"  public String getGrammarFileName() { return \"P.g4\"; }\n" +
				"  public IntStream getInputStream() { return null; }\n" +
				"}\n");
			writeFile(uJava,
				"package proc;\nimport org.antlr.v4.runtime.*;\npublic class U {\n" +
				"  @RuleDependency(recognizer=P.class, rule=0, version=2, dependents={Dependents.SELF,Dependents.CHILDREN,\n" +
				"    Dependents.PARENTS,Dependents.ANCESTORS,Dependents.DESCENDANTS,Dependents.SIBLINGS}) int full;\n" +
				"  @RuleDependency(recognizer=P.class, rule=99, version=0) int unknown;\n" +
				"  @RuleDependency(recognizer=P.class, rule=1, version=0, dependents={Dependents.SELF,Dependents.PARENTS,\n" +
				"    Dependents.CHILDREN,Dependents.ANCESTORS,Dependents.DESCENDANTS}) int lowVer;\n" +
				"  @RuleDependency(recognizer=P.class, rule=2, version=5) int highDec;\n" +
				"  @RuleDependency(recognizer=P.class, rule=1, version=0, dependents={Dependents.PARENTS}) int parMis;\n" +
				"  @RuleDependency(recognizer=P.class, rule=2, version=0, dependents={Dependents.ANCESTORS}) int ancOnly;\n" +
				"  @RuleDependency(recognizer=P.class, rule=0, version=0, dependents={Dependents.DESCENDANTS}) int descOnly;\n" +
				"  @RuleDependency(recognizer=P.class, rule=0, version=0, dependents={Dependents.CHILDREN}) int chOnly;\n" +
				"  @RuleDependencies({@RuleDependency(recognizer=P.class, rule=0, version=2), @RuleDependency(recognizer=P.class, rule=77, version=1)}) int multi;\n" +
				"  @RuleDependencies({@RuleDependency(recognizer=P.class, rule=0, version=2, dependents={Dependents.SELF}),\n" +
				"    @RuleDependency(recognizer=P.class, rule=0, version=2, dependents={Dependents.SIBLINGS})}) int disambigDeps;\n" +
				"  @RuleDependency(recognizer=P.class, rule=0, version=2, dependents={Dependents.CHILDREN,Dependents.DESCENDANTS}) int okCh;\n" +
				"}\n");

			File pkg2 = new File(tmp, "src/proc2");
			Files.createDirectories(pkg2.toPath());
			File qJava = new File(pkg2, "Q.java");
			writeFile(qJava,
				"package proc2;\nimport org.antlr.v4.runtime.*;\nimport org.antlr.v4.runtime.atn.*;\n" +
				"public class Q extends Recognizer<Token, ATNSimulator> {\n" +
				"  public static final int RULE_r = 0;\n" +
				"  public static final String[] ruleNames = {\"r\"};\n" +
				"  @RuleVersion(0) public void r() {}\n" +
				"  public String[] getTokenNames() { return new String[0]; }\n" +
				"  public String[] getRuleNames() { return ruleNames; }\n" +
				"  public String getGrammarFileName() { return \"Q.g4\"; }\n" +
				"  public IntStream getInputStream() { return null; }\n" +
				"}\n" +
				"class QUser { @RuleDependency(recognizer=Q.class, rule=0, version=0) int x; }\n");

			File pkg3 = new File(tmp, "src/ok");
			Files.createDirectories(pkg3.toPath());
			File rJava = new File(pkg3, "R.java");
			writeFile(rJava,
				"package ok;\nimport org.antlr.v4.runtime.*;\nimport org.antlr.v4.runtime.atn.*;\n" +
				"class R extends Recognizer<Token, ATNSimulator> {\n" +
				"  public static final int RULE_a = 0, RULE_b = 1, RULE_c = 2;\n" +
				"  public static final String[] ruleNames = {\"a\",\"b\",\"c\"};\n" +
				"  public static final String _serializedATN = " + serLiteral + ";\n" +
				"  @RuleVersion(1) public void a() {}\n" +
				"  @RuleVersion(2) public void b() {}\n" +
				"  @RuleVersion(0) public void c() {}\n" +
				"  @SuppressWarnings(\"deprecation\") @Override public String[] getTokenNames() { return new String[0]; }\n" +
				"  @Override public String[] getRuleNames() { return ruleNames; }\n" +
				"  @Override public String getGrammarFileName() { return \"R.g4\"; }\n" +
				"  @Override public IntStream getInputStream() { return null; }\n" +
				"}\n" +
				"class User {\n" +
				"  @RuleDependency(recognizer=R.class, rule=0, version=2, dependents={Dependents.SELF,Dependents.CHILDREN,\n" +
				"    Dependents.DESCENDANTS,Dependents.PARENTS,Dependents.ANCESTORS}) int ok;\n" +
				"  @RuleDependencies({@RuleDependency(recognizer=R.class, rule=2, version=2)}) int multiOk;\n" +
				"}\n");

			List<String> opts = Arrays.asList("-classpath", buildClasspath(), "-d", out.getAbsolutePath(),
				"-processor", RuleDependencyProcessor.class.getName(), "-proc:only");
			List<String> strictOpts = Arrays.asList("-classpath", buildClasspath(), "-d", out.getAbsolutePath(),
				"-processor", RuleDependencyProcessor.class.getName(), "-Xlint:all", "-Werror");
			DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<JavaFileObject>();
			try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags, null, StandardCharsets.UTF_8)) {
				StringWriter sw = new StringWriter();
				assertNotNull(compiler.getTask(sw, fm, diags, opts, null, fm.getJavaFileObjects(pJava, uJava)).call());
				String all = diagText(diags) + sw;
				assertTrue(all, all.contains("unknown rule"));
				assertTrue(all, all.contains("version mismatch") || all.contains("expected"));
				assertTrue(all, all.contains("SIBLINGS") || all.contains("Cannot validate"));
				int siblingWarnings = 0;
				for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
					if (d.getKind() == Diagnostic.Kind.WARNING && d.getMessage(Locale.ROOT).contains("Cannot validate the following dependents")) {
						siblingWarnings++;
					}
				}
				assertEquals("Expected exact SIBLINGS warnings for both full and disambigDeps", 2, siblingWarnings);

				diags = new DiagnosticCollector<JavaFileObject>();
				Boolean qOk = compiler.getTask(new StringWriter(), fm, diags, opts, null, fm.getJavaFileObjects(qJava)).call();
				assertEquals(Boolean.FALSE, qOk);
				assertTrue(diagText(diags), diagText(diags).contains("Could not retrieve serialized ATN from grammar."));

				// Verify -Xlint:all -Werror and Locale.ROOT ASCII digit formatting under Arabic-Indic default locale
				Locale prevLocale = Locale.getDefault();
				Locale.setDefault(Locale.forLanguageTag("ar-SA-u-nu-arab"));
				try {
					diags = new DiagnosticCollector<JavaFileObject>();
					Boolean ok = compiler.getTask(new StringWriter(), fm, diags, strictOpts, null, fm.getJavaFileObjects(rJava)).call();
					String rDiag = diagText(diags);
					assertEquals("Expected clean -Xlint:all -Werror compile on rJava: " + rDiag, Boolean.TRUE, ok);
					assertTrue("Expected ASCII digit formatting under Arabic-Indic locale: " + rDiag,
						rDiag.contains("Validating 2 dependencies"));
					for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
						assertTrue("unexpected error/warning on rJava: " + d,
							d.getKind() != Diagnostic.Kind.ERROR && d.getKind() != Diagnostic.Kind.WARNING);
					}
				}
				finally {
					Locale.setDefault(prevLocale);
				}
			}
		}
		finally {
			RuntimeCoreTestSupport.deleteRecursively(tmp.toPath());
		}
	}

	private static boolean containsMsg(List<String> messages, String fragment) {
		for (String m : messages) {
			if (m.contains(fragment)) {
				return true;
			}
		}
		return false;
	}

	private static ATN buildWideInvocationAtn() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState[] starts = new RuleStartState[6];
		RuleStopState[] stops = new RuleStopState[6];
		for (int i = 0; i < 6; i++) {
			starts[i] = new RuleStartState();
			stops[i] = new RuleStopState();
			starts[i].ruleIndex = i;
			stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			atn.addState(starts[i]);
			atn.addState(stops[i]);
			if (i != 0 && i != 5) {
				starts[i].addTransition(new EpsilonTransition(stops[i]));
			}
		}
		addRuleCall(atn, starts, stops, 0, 5);
		addRuleCall(atn, starts, stops, 5, 0);
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		atn.clearDFA();
		return atn;
	}

	private static void addRuleCall(ATN atn, RuleStartState[] starts, RuleStopState[] stops, int from, int to) {
		BasicState call = new BasicState();
		BasicState follow = new BasicState();
		call.ruleIndex = from;
		follow.ruleIndex = from;
		atn.addState(call);
		atn.addState(follow);
		starts[from].addTransition(new EpsilonTransition(call));
		call.addTransition(new RuleTransition(starts[to], to, 0, follow));
		follow.addTransition(new EpsilonTransition(stops[from]));
	}

	private static String buildCyclicThreeRuleSerializedAtn() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState[] starts = new RuleStartState[3];
		RuleStopState[] stops = new RuleStopState[3];
		for (int i = 0; i < 3; i++) {
			starts[i] = new RuleStartState();
			stops[i] = new RuleStopState();
			starts[i].ruleIndex = i;
			stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			atn.addState(starts[i]);
			atn.addState(stops[i]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;
		addRuleCall(atn, starts, stops, 0, 1);
		BasicState f1a = new BasicState();
		BasicState f1b = new BasicState();
		f1a.ruleIndex = 1;
		f1b.ruleIndex = 1;
		atn.addState(f1a);
		atn.addState(f1b);
		starts[1].addTransition(new RuleTransition(starts[2], 2, 0, f1a));
		f1a.addTransition(new RuleTransition(starts[0], 0, 0, f1b));
		f1b.addTransition(new EpsilonTransition(stops[1]));
		addRuleCall(atn, starts, stops, 2, 0);
		return new String(ATNSerializer.getSerializedAsChars(atn, Arrays.asList("r0", "r1", "r2")));
	}

	private static String toJavaStringLiteral(String s) {
		StringBuilder sb = new StringBuilder(s.length() * 6 + 2).append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\n') sb.append("\\n");
			else if (c == '\r') sb.append("\\r");
			else if (c == '\"') sb.append("\\\"");
			else if (c == '\\') sb.append("\\\\");
			else if (c < 0x20 || c > 0x7e) sb.append(String.format("\\u%04x", (int) c));
			else sb.append(c);
		}
		return sb.append('"').toString();
	}

	private static String buildClasspath() {
		StringBuilder cp = new StringBuilder();
		File classes = new File("target/classes");
		if (!classes.isDirectory()) {
			classes = new File("runtime/Java/target/classes");
		}
		if (classes.isDirectory()) {
			cp.append(classes.getAbsolutePath()).append(File.pathSeparator);
		}
		String sys = System.getProperty("java.class.path");
		if (sys != null) {
			cp.append(sys);
		}
		return cp.toString();
	}

	private static String diagText(DiagnosticCollector<JavaFileObject> diags) {
		StringBuilder sb = new StringBuilder();
		for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
			sb.append(d.getKind()).append(':').append(d.getMessage(null)).append('\n');
		}
		return sb.toString();
	}

	private static void writeFile(File f, String content) throws IOException {
		Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
	}

	static class DependentSample {
		@RuleDependency(recognizer = TestRuleDependencyChecker.FakeRecognizer.class, rule = 0, version = 1,
			dependents = { Dependents.SELF, Dependents.CHILDREN, Dependents.PARENTS,
				Dependents.ANCESTORS, Dependents.DESCENDANTS, Dependents.SIBLINGS })
		int single;
		@RuleDependencies({ @RuleDependency(recognizer = TestRuleDependencyChecker.FakeRecognizer.class, rule = 1, version = 0) })
		int multi;
	}

	/** Compact proxy-based annotation-processing environment for mirror/bounds unit tests. */
	private static final class MockProcEnv {
		final List<String> messages = new ArrayList<String>();
		final DeclaredType recType = declared("Rec", TypeKind.DECLARED);
		final DeclaredType otherType = declared("Other", TypeKind.DECLARED);
		final DeclaredType ruleDepType = declared("RuleDependency", TypeKind.DECLARED);
		final DeclaredType ruleDepsType = declared("RuleDependencies", TypeKind.DECLARED);
		final DeclaredType ruleVerType = declared("RuleVersion", TypeKind.DECLARED);
		final DeclaredType otherAnnType = declared("OtherAnnotation", TypeKind.DECLARED);
		final DeclaredType errorType = declared("ErrorType", TypeKind.ERROR);
		final TypeElement recEl = typeEl("Rec", recType);
		final TypeElement ruleDepEl = typeEl("RuleDependency", ruleDepType);
		final TypeElement ruleDepsEl = typeEl("RuleDependencies", ruleDepsType);
		final TypeElement ruleVerEl = typeEl("RuleVersion", ruleVerType);
		boolean hideRuleVersion;
		boolean hideRuleDependencyTypes;
		boolean returnNullRecognizerElement;
		List<Element> members = new ArrayList<Element>();

		RuleDependencyProcessor initProcessor() {
			RuleDependencyProcessor p = new RuleDependencyProcessor();
			p.init(processingEnv());
			return p;
		}

		void installBasicRules(ATN atn, int version, boolean nullVersion) {
			members = new ArrayList<Element>();
			members.add(field("RULE_a", true, 0));
			if (atn != null) {
				members.add(field("_serializedATN", true,
					ATNSerializer.getSerializedAsString(atn, Arrays.asList("a", "b", "c", "d", "e", "f"))));
			}
			members.add(method("a", Collections.singletonList(mirror(ruleVerType, null)),
				nullVersion ? null : ruleVersion(version), false));
		}

		ProcessingEnvironment processingEnv() {
			final Messager messager = new Messager() {
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m) { messages.add(k + ":" + m); }
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e) { printMessage(k, m); }
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e, AnnotationMirror a) { printMessage(k, m); }
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e, AnnotationMirror a, AnnotationValue v) { printMessage(k, m); }
			};
			final Elements elements = proxy(Elements.class, "elements", new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("getAllMembers".equals(m.getName())) return members;
					if ("getTypeElement".equals(m.getName())) {
						String name = a[0].toString();
						if (RuleDependencyProcessor.RuleDependencyClassName.equals(name)) return hideRuleDependencyTypes ? null : ruleDepEl;
						if (RuleDependencyProcessor.RuleDependenciesClassName.equals(name)) return hideRuleDependencyTypes ? null : ruleDepsEl;
						if (RuleDependencyProcessor.RuleVersionClassName.equals(name)) return hideRuleVersion ? null : ruleVerEl;
						return null;
					}
					return UNHANDLED;
				}
			});
			final Types types = proxy(Types.class, "types", new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("isSameType".equals(m.getName())) {
						TypeMirror t1 = (TypeMirror) a[0];
						TypeMirror t2 = (TypeMirror) a[1];
						// Mirror OpenJDK SameTypeVisitor.visitErrorType returning true for ErrorType
						if (t1.getKind() == TypeKind.ERROR || t2.getKind() == TypeKind.ERROR) return Boolean.TRUE;
						return t1 == t2;
					}
					if ("isAssignable".equals(m.getName())) return a[0] == a[1];
					// Mirror OpenJDK JavacTypes.asElement(ErrorType) returning non-null ClassSymbol
					if ("asElement".equals(m.getName())) return returnNullRecognizerElement ? null : recEl;
					return UNHANDLED;
				}
			});
			return new ProcessingEnvironment() {
				@Override public Map<String, String> getOptions() { return Collections.emptyMap(); }
				@Override public Messager getMessager() { return messager; }
				@Override public Filer getFiler() { return null; }
				@Override public Elements getElementUtils() { return elements; }
				@Override public Types getTypeUtils() { return types; }
				@Override public SourceVersion getSourceVersion() { return SourceVersion.RELEASE_8; }
				@Override public Locale getLocale() { return Locale.US; }
			};
		}

		RoundEnvironment roundEnv(final Set<Element> depEls, final Set<Element> depsEls, final boolean over) {
			return proxy(RoundEnvironment.class, "round", new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("processingOver".equals(m.getName())) return over;
					if ("getRootElements".equals(m.getName())) return Collections.emptySet();
					if ("getElementsAnnotatedWith".equals(m.getName())) {
						if (a[0] == RuleDependency.class) return depEls;
						if (a[0] == RuleDependencies.class) return depsEls;
						return Collections.emptySet();
					}
					return UNHANDLED;
				}
			});
		}

		Name name(final String text) {
			return proxy(Name.class, text, new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("contentEquals".equals(m.getName())) return text.contentEquals((CharSequence) a[0]);
					if ("length".equals(m.getName())) return text.length();
					if ("charAt".equals(m.getName())) return text.charAt((Integer) a[0]);
					if ("subSequence".equals(m.getName())) return text.subSequence((Integer) a[0], (Integer) a[1]);
					return UNHANDLED;
				}
			});
		}

		DeclaredType declared(String label, final TypeKind kind) {
			return proxy(DeclaredType.class, label, new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					return "getKind".equals(m.getName()) ? kind : UNHANDLED;
				}
			});
		}

		TypeElement typeEl(final String label, final DeclaredType type) {
			return proxy(TypeElement.class, label, new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("asType".equals(m.getName())) return type;
					if ("getSimpleName".equals(m.getName())) return name(label);
					if ("getKind".equals(m.getName())) return ElementKind.ANNOTATION_TYPE;
					return UNHANDLED;
				}
			});
		}

		VariableElement field(final String n, final boolean stat, final Object constant) {
			final Set<Modifier> mods = stat
				? EnumSet.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
				: EnumSet.of(Modifier.PUBLIC);
			return proxy(VariableElement.class, n, new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					String mn = m.getName();
					if ("getKind".equals(mn)) return ElementKind.FIELD;
					if ("getModifiers".equals(mn)) return mods;
					if ("getConstantValue".equals(mn)) return constant;
					if ("getSimpleName".equals(mn)) return name(n);
					if ("getAnnotationMirrors".equals(mn) || "getEnclosedElements".equals(mn)) return Collections.emptyList();
					if ("getAnnotationsByType".equals(mn)) return Array.newInstance((Class<?>) a[0], 0);
					return UNHANDLED;
				}
			});
		}

		ExecutableElement method(final String n, final List<AnnotationMirror> mirrors,
				final RuleVersion ver, final boolean explode) {
			return proxy(ExecutableElement.class, n, new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					String mn = m.getName();
					if ("getKind".equals(mn)) return ElementKind.METHOD;
					if ("getSimpleName".equals(mn)) return name(n);
					if ("getAnnotationMirrors".equals(mn)) return mirrors;
					if ("getAnnotation".equals(mn)) {
						if (explode) throw new IllegalArgumentException("boom");
						return a[0] == RuleVersion.class ? ver : null;
					}
					if ("getModifiers".equals(mn)) return Collections.emptySet();
					if ("getEnclosedElements".equals(mn)) return Collections.emptyList();
					if ("getAnnotationsByType".equals(mn)) return Array.newInstance((Class<?>) a[0], 0);
					return UNHANDLED;
				}
			});
		}

		Element element(final String label, final RuleDependency dep, final RuleDependencies deps,
				final List<AnnotationMirror> mirrors) {
			return proxy(Element.class, label, new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					String mn = m.getName();
					if ("getKind".equals(mn)) return ElementKind.FIELD;
					if ("getSimpleName".equals(mn)) return name(label);
					if ("getAnnotation".equals(mn)) {
						if (a[0] == RuleDependency.class) return dep;
						if (a[0] == RuleDependencies.class) return deps;
						return null;
					}
					if ("getAnnotationMirrors".equals(mn)) return mirrors;
					if ("getModifiers".equals(mn)) return Collections.emptySet();
					if ("getEnclosedElements".equals(mn)) return Collections.emptyList();
					if ("getAnnotationsByType".equals(mn)) return Array.newInstance((Class<?>) a[0], 0);
					return UNHANDLED;
				}
			});
		}

		AnnotationValue annVal(final Object v) {
			if (v instanceof AnnotationValue) {
				return (AnnotationValue) v;
			}
			return proxy(AnnotationValue.class, String.valueOf(v), new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					return "getValue".equals(m.getName()) ? v : UNHANDLED;
				}
			});
		}

		AnnotationMirror mirror(final DeclaredType type, final Map<ExecutableElement, AnnotationValue> vals) {
			final Map<ExecutableElement, AnnotationValue> map = vals != null
				? vals : Collections.<ExecutableElement, AnnotationValue>emptyMap();
			return proxy(AnnotationMirror.class, "@" + type, new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("getAnnotationType".equals(m.getName())) return type;
					if ("getElementValues".equals(m.getName())) return map;
					return UNHANDLED;
				}
			});
		}

		AnnotationMirror namedMirror(DeclaredType type, Object... kvPairs) {
			Map<ExecutableElement, AnnotationValue> map = new LinkedHashMap<ExecutableElement, AnnotationValue>();
			for (int i = 0; i < kvPairs.length; i += 2) {
				map.put(method((String) kvPairs[i], Collections.<AnnotationMirror>emptyList(), null, false),
					annVal(kvPairs[i + 1]));
			}
			return mirror(type, map);
		}

		RuleVersion ruleVersion(final int val) {
			return proxy(RuleVersion.class, "@RuleVersion(" + val + ")", new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("value".equals(m.getName())) return val;
					if ("annotationType".equals(m.getName())) return RuleVersion.class;
					return UNHANDLED;
				}
			});
		}

		RuleDependency ruleDep(final TypeMirror type, final int rule, final int ver, final Dependents... deps) {
			return proxy(RuleDependency.class, "dep", new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					String mn = m.getName();
					if ("recognizer".equals(mn)) throw new MirroredTypeException(type);
					if ("rule".equals(mn)) return rule;
					if ("version".equals(mn)) return ver;
					if ("dependents".equals(mn)) return deps;
					if ("annotationType".equals(mn)) return RuleDependency.class;
					return UNHANDLED;
				}
			});
		}

		Tuple2<RuleDependency, Element> depTuple(TypeMirror type, int rule, int ver, Dependents... deps) {
			return Tuple.create(ruleDep(type, rule, ver, deps),
				element("depEl", null, null, Collections.<AnnotationMirror>emptyList()));
		}

		Tuple2<RuleDependency, Element> mismatchingDepTuple() {
			final Method rm;
			try {
				rm = RuleDependency.class.getDeclaredMethod("rule");
			} catch (NoSuchMethodException e) {
				throw new AssertionError(e);
			}
			RuleDependency bad = proxy(RuleDependency.class, "bad", new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					String mn = m.getName();
					if ("recognizer".equals(mn)) throw new MirroredTypeException(recType);
					if ("rule".equals(mn) || "version".equals(mn) || "dependents".equals(mn)) {
						throw new AnnotationTypeMismatchException(rm, "bad");
					}
					if ("annotationType".equals(mn)) return RuleDependency.class;
					return UNHANDLED;
				}
			});
			return Tuple.create(bad, element("badEl", null, null, Collections.<AnnotationMirror>emptyList()));
		}

		RuleDependencies nullRuleDependencies() {
			return proxy(RuleDependencies.class, "nullDeps", new InvocationHandler() {
				@Override
				public Object invoke(Object p, Method m, Object[] a) {
					if ("value".equals(m.getName())) return null;
					if ("annotationType".equals(m.getName())) return RuleDependencies.class;
					return UNHANDLED;
				}
			});
		}
	}
}
