/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.Dependents;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.RuleDependencies;
import org.antlr.v4.runtime.RuleDependency;
import org.antlr.v4.runtime.RuleVersion;
import org.antlr.v4.runtime.TokenStream;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNSerializer;
import org.antlr.v4.runtime.atn.ATNState;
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
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Coverage tests for {@link RuleDependencyChecker} and {@link RuleDependencyProcessor}
 * covering bounds checks, private-class reflection access errors, annotation-type targets,
 * graph relation filtering, and field/method edge cases.
 */
public class TestCovIter1RuntimeMiscRuleDeps {

	@Retention(RetentionPolicy.RUNTIME)
	@interface SampleAnnotation {
	}

	public abstract static class BoundsRecognizer extends Parser {
		public static final String[] ruleNames = { "alpha" };
		public static final int RULE_alpha = 0;
		public static final int RULE_neg = -1;
		public static final int RULE_oob = 99;
		public static final int RULE_ = 0;
		public static final int RULE_Upper = 0;

		BoundsRecognizer(TokenStream input) {
			super(input);
		}

		@RuleVersion(1)
		public void alpha() {
		}
	}

	@RuleDependency(recognizer = BoundsRecognizer.class, rule = -1, version = 1)
	public static class NegativeRuleDependent {
	}

	@RuleDependency(recognizer = BoundsRecognizer.class, rule = 5, version = 1)
	public static class OobRuleDependent {
	}

	@Test
	public void testRuleDependencyCheckerEdgePathsAndCapturedWarnings() {
		// Annotation class skips TYPE getElementDependencies (L196 false branch)
		assertTrue(RuleDependencyChecker.getDependencies(SampleAnnotation.class).isEmpty());

		Logger logger = Logger.getLogger(RuleDependencyChecker.class.getName());
		final List<LogRecord> records = new ArrayList<LogRecord>();
		Handler capture = new Handler() {
			@Override public void publish(LogRecord record) { records.add(record); }
			@Override public void flush() {}
			@Override public void close() {}
		};
		boolean prevUseParent = logger.getUseParentHandlers();
		logger.setUseParentHandlers(false);
		logger.addHandler(capture);
		try {
			// Negative rule index and out-of-bounds rule index on recognizer with negative & oob RULE_* fields
			try {
				RuleDependencyChecker.checkDependencies(NegativeRuleDependent.class);
				fail("expected IllegalStateException for negative rule index");
			}
			catch (IllegalStateException ex) {
				assertTrue(ex.getMessage().contains("unknown rule -1@1"));
			}

			try {
				RuleDependencyChecker.checkDependencies(OobRuleDependent.class);
				fail("expected IllegalStateException for out-of-bounds rule index");
			}
			catch (IllegalStateException ex) {
				assertTrue(ex.getMessage().contains("unknown rule 5@1"));
			}

			boolean sawNegFieldWarning = false;
			boolean sawOobFieldWarning = false;
			for (LogRecord r : records) {
				if (r.getLevel() == Level.WARNING && r.getMessage() != null
						&& r.getMessage().contains("out of bounds")) {
					Object[] params = r.getParameters();
					if (params != null && params.length > 0) {
						int idx = ((Integer) params[0]).intValue();
						if (idx < 0) sawNegFieldWarning = true;
						if (idx > 0) sawOobFieldWarning = true;
					}
				}
			}
			assertTrue("Expected negative RULE_* warning", sawNegFieldWarning);
			assertTrue("Expected out-of-bounds RULE_* warning", sawOobFieldWarning);
		}
		finally {
			logger.removeHandler(capture);
			logger.setUseParentHandlers(prevUseParent);
		}
	}

	/**
	 * Builds a serialized 3-rule cyclic ATN: r0 -> r1, r1 -> r2, r2 -> r0, plus r1 -> r0
	 * so r0 has parents {r1, r2}, children {r1}, ancestors {r0, r1, r2}, descendants {r0, r1, r2}.
	 */
	private static String buildCyclicThreeRuleSerializedAtn() {
		ATN atn = new ATN(ATNType.PARSER, 1);
		RuleStartState[] starts = new RuleStartState[3];
		RuleStopState[] stops = new RuleStopState[3];
		for (int i = 0; i < 3; i++) {
			starts[i] = new RuleStartState();
			starts[i].ruleIndex = i;
			stops[i] = new RuleStopState();
			stops[i].ruleIndex = i;
			starts[i].stopState = stops[i];
			atn.addState(starts[i]);
			atn.addState(stops[i]);
		}
		atn.ruleToStartState = starts;
		atn.ruleToStopState = stops;

		// r0 calls r1
		BasicState f0 = new BasicState();
		f0.ruleIndex = 0;
		atn.addState(f0);
		starts[0].addTransition(new RuleTransition(starts[1], 1, 0, f0));
		f0.addTransition(new EpsilonTransition(stops[0]));

		// r1 calls r2 and r0
		BasicState f1a = new BasicState();
		f1a.ruleIndex = 1;
		BasicState f1b = new BasicState();
		f1b.ruleIndex = 1;
		atn.addState(f1a);
		atn.addState(f1b);
		starts[1].addTransition(new RuleTransition(starts[2], 2, 0, f1a));
		f1a.addTransition(new RuleTransition(starts[0], 0, 0, f1b));
		f1b.addTransition(new EpsilonTransition(stops[1]));

		// r2 calls r0
		BasicState f2 = new BasicState();
		f2.ruleIndex = 2;
		atn.addState(f2);
		starts[2].addTransition(new RuleTransition(starts[0], 0, 0, f2));
		f2.addTransition(new EpsilonTransition(stops[2]));

		return new String(ATNSerializer.getSerializedAsChars(atn, Arrays.asList("r0", "r1", "r2")));
	}

	private static Name mockName(final String text) {
		return (Name) Proxy.newProxyInstance(
			Name.class.getClassLoader(),
			new Class<?>[]{Name.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("contentEquals".equals(n)) return text.contentEquals((CharSequence) args[0]);
					if ("toString".equals(n)) return text;
					if ("length".equals(n)) return text.length();
					if ("charAt".equals(n)) return text.charAt((Integer) args[0]);
					if ("subSequence".equals(n)) return text.subSequence((Integer) args[0], (Integer) args[1]);
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return text.hashCode();
					return null;
				}
			});
	}

	private static DeclaredType mockTypeMirror(final String label) {
		return (DeclaredType) Proxy.newProxyInstance(
			DeclaredType.class.getClassLoader(),
			new Class<?>[]{DeclaredType.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("toString".equals(n)) return label;
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static TypeElement mockTypeElement(final String label, final TypeMirror asType) {
		return (TypeElement) Proxy.newProxyInstance(
			TypeElement.class.getClassLoader(),
			new Class<?>[]{TypeElement.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("asType".equals(n)) return asType;
					if ("toString".equals(n)) return label;
					if ("getSimpleName".equals(n)) return mockName(label);
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static VariableElement mockField(final String name, final boolean isStatic, final Object constVal) {
		final Set<Modifier> mods = isStatic
			? EnumSet.of(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
			: EnumSet.of(Modifier.PUBLIC);
		return (VariableElement) Proxy.newProxyInstance(
			VariableElement.class.getClassLoader(),
			new Class<?>[]{VariableElement.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("getKind".equals(n)) return ElementKind.FIELD;
					if ("getModifiers".equals(n)) return mods;
					if ("getConstantValue".equals(n)) return constVal;
					if ("getSimpleName".equals(n)) return mockName(name);
					if ("toString".equals(n)) return name;
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static ExecutableElement mockMethod(final String name, final List<AnnotationMirror> mirrors,
												final RuleVersion ruleVersion) {
		return (ExecutableElement) Proxy.newProxyInstance(
			ExecutableElement.class.getClassLoader(),
			new Class<?>[]{ExecutableElement.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("getKind".equals(n)) return ElementKind.METHOD;
					if ("getSimpleName".equals(n)) return mockName(name);
					if ("getAnnotationMirrors".equals(n)) return mirrors;
					if ("getAnnotation".equals(n) && args[0] == RuleVersion.class) return ruleVersion;
					if ("toString".equals(n)) return name + "()";
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static AnnotationMirror mockAnnotationMirror(final DeclaredType type,
														 final Map<ExecutableElement, AnnotationValue> values) {
		return (AnnotationMirror) Proxy.newProxyInstance(
			AnnotationMirror.class.getClassLoader(),
			new Class<?>[]{AnnotationMirror.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("getAnnotationType".equals(n)) return type;
					if ("getElementValues".equals(n)) return values;
					if ("toString".equals(n)) return "@" + type;
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static AnnotationValue mockAnnotationValue(final Object val) {
		return (AnnotationValue) Proxy.newProxyInstance(
			AnnotationValue.class.getClassLoader(),
			new Class<?>[]{AnnotationValue.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					if ("getValue".equals(method.getName())) return val;
					if ("toString".equals(method.getName())) return String.valueOf(val);
					if ("equals".equals(method.getName())) return proxy == args[0];
					if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static RuleVersion mockRuleVersion(final int value) {
		return (RuleVersion) Proxy.newProxyInstance(
			RuleVersion.class.getClassLoader(),
			new Class<?>[]{RuleVersion.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					if ("value".equals(method.getName())) return value;
					if ("annotationType".equals(method.getName())) return RuleVersion.class;
					if ("equals".equals(method.getName())) return proxy == args[0];
					if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static RuleDependency mockRuleDependency(final TypeMirror recType, final int rule,
													 final int version, final Dependents... deps) {
		return (RuleDependency) Proxy.newProxyInstance(
			RuleDependency.class.getClassLoader(),
			new Class<?>[]{RuleDependency.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("recognizer".equals(n)) throw new MirroredTypeException(recType);
					if ("rule".equals(n)) return rule;
					if ("version".equals(n)) return version;
					if ("dependents".equals(n)) return deps;
					if ("annotationType".equals(n)) return RuleDependency.class;
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private static Element mockAnnotatedElement(final String label, final RuleDependency dep,
												final List<AnnotationMirror> mirrors) {
		return (Element) Proxy.newProxyInstance(
			Element.class.getClassLoader(),
			new Class<?>[]{Element.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("getAnnotation".equals(n) && args[0] == RuleDependency.class) return dep;
					if ("getAnnotation".equals(n) && args[0] == RuleDependencies.class) return null;
					if ("getAnnotationMirrors".equals(n)) return mirrors;
					if ("toString".equals(n)) return label;
					if ("equals".equals(n)) return proxy == args[0];
					if ("hashCode".equals(n)) return System.identityHashCode(proxy);
					return null;
				}
			});
	}

	private List<String> runProcessorScenario(final List<Element> recMembers,
											  final List<Element> annotatedElements,
											  final DeclaredType recType,
											  final DeclaredType ruleDepType,
											  final DeclaredType ruleDepsType,
											  final DeclaredType ruleVerType) {
		final List<String> messages = new ArrayList<String>();
		final TypeElement recTypeEl = mockTypeElement("Rec", recType);
		final TypeElement ruleDepTypeEl = mockTypeElement("RuleDependency", ruleDepType);
		final TypeElement ruleDepsTypeEl = mockTypeElement("RuleDependencies", ruleDepsType);
		final TypeElement ruleVerTypeEl = mockTypeElement("RuleVersion", ruleVerType);

		final Elements elementsUtil = (Elements) Proxy.newProxyInstance(
			Elements.class.getClassLoader(),
			new Class<?>[]{Elements.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("getAllMembers".equals(n)) return recMembers;
					if ("getTypeElement".equals(n)) {
						String name = args[0].toString();
						if (RuleDependencyProcessor.RuleDependencyClassName.equals(name)) return ruleDepTypeEl;
						if (RuleDependencyProcessor.RuleDependenciesClassName.equals(name)) return ruleDepsTypeEl;
						if (RuleDependencyProcessor.RuleVersionClassName.equals(name)) return ruleVerTypeEl;
						return null;
					}
					return null;
				}
			});

		final Types typesUtil = (Types) Proxy.newProxyInstance(
			Types.class.getClassLoader(),
			new Class<?>[]{Types.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					String n = method.getName();
					if ("asElement".equals(n)) return recTypeEl;
					if ("isSameType".equals(n)) return args[0] == args[1];
					if ("isAssignable".equals(n)) return args[0] == args[1];
					return false;
				}
			});

		final Messager messager = new Messager() {
			@Override public void printMessage(Diagnostic.Kind k, CharSequence m) { messages.add(k + ":" + m); }
			@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e) { messages.add(k + ":" + m); }
			@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e, AnnotationMirror a) { messages.add(k + ":" + m); }
			@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e, AnnotationMirror a, AnnotationValue v) { messages.add(k + ":" + m); }
		};

		ProcessingEnvironment env = new ProcessingEnvironment() {
			@Override public Map<String, String> getOptions() { return Collections.emptyMap(); }
			@Override public Messager getMessager() { return messager; }
			@Override public Filer getFiler() { return null; }
			@Override public Elements getElementUtils() { return elementsUtil; }
			@Override public Types getTypeUtils() { return typesUtil; }
			@Override public SourceVersion getSourceVersion() { return SourceVersion.RELEASE_8; }
			@Override public Locale getLocale() { return Locale.US; }
		};

		RoundEnvironment roundEnv = (RoundEnvironment) Proxy.newProxyInstance(
			RoundEnvironment.class.getClassLoader(),
			new Class<?>[]{RoundEnvironment.class},
			new InvocationHandler() {
				@Override
				public Object invoke(Object proxy, Method method, Object[] args) {
					if ("getElementsAnnotatedWith".equals(method.getName())) {
						if (args[0] == RuleDependency.class) {
							return new HashSet<Element>(annotatedElements);
						}
						return Collections.emptySet();
					}
					return false;
				}
			});

		RuleDependencyProcessor proc = new RuleDependencyProcessor();
		proc.init(env);
		assertTrue(proc.process(Collections.<TypeElement>emptySet(), roundEnv));
		return messages;
	}

	@Test
	public void testRuleDependencyProcessorGraphBoundsAndFieldMethodEdges() {
		String atnStr = buildCyclicThreeRuleSerializedAtn();
		DeclaredType recType = mockTypeMirror("FakeRec");
		DeclaredType ruleDepType = mockTypeMirror("RuleDependency");
		DeclaredType ruleDepsType = mockTypeMirror("RuleDependencies");
		DeclaredType ruleVerType = mockTypeMirror("RuleVersion");
		DeclaredType otherAnnType = mockTypeMirror("OtherAnnotation");

		AnnotationMirror verMirror = mockAnnotationMirror(ruleVerType, Collections.<ExecutableElement, AnnotationValue>emptyMap());
		AnnotationMirror otherMirror = mockAnnotationMirror(otherAnnType, Collections.<ExecutableElement, AnnotationValue>emptyMap());

		// Scenario A: 3-rule cyclic ATN, but recognizer only declares RULE_r0 = 0 (so parents/children/ancestors/descendants
		// include indices 1 and 2 >= ruleVersions.length -> covers L175-176, L188, L201, L214),
		// plus RULE_ (empty), RULE_Upper (uppercase), RULE_neg = -1, non-annotated method with same name (L370),
		// static final String not named _serializedATN, non-static _serializedATN, static int _serializedATN (L642).
		List<Element> partialMembers = Arrays.<Element>asList(
			mockField("RULE_", true, 0),
			mockField("RULE_Upper", true, 0),
			mockField("RULE_neg", true, -1),
			mockField("RULE_r0", true, 0),
			mockField("OTHER_STR", true, "ignored"),
			mockField("_serializedATN", false, "nonstatic"),
			mockField("_serializedATN", true, 123),
			mockField("_serializedATN", true, atnStr),
			// Method matching name "r0" WITHOUT @RuleVersion (L370 contentEquals true, hasRuleVersion false)
			mockMethod("r0", Collections.<AnnotationMirror>emptyList(), null),
			mockMethod("r0", Collections.singletonList(verMirror), mockRuleVersion(1))
		);

		RuleDependency depAll = mockRuleDependency(recType, 0, 1,
			Dependents.PARENTS, Dependents.CHILDREN, Dependents.ANCESTORS, Dependents.DESCENDANTS);
		RuleDependency depNeg = mockRuleDependency(recType, -1, 1, Dependents.SELF);
		RuleDependency depOob = mockRuleDependency(recType, 5, 1, Dependents.SELF);

		Map<ExecutableElement, AnnotationValue> depMap = new LinkedHashMap<ExecutableElement, AnnotationValue>();
		depMap.put(mockMethod("recognizer", Collections.<AnnotationMirror>emptyList(), null), mockAnnotationValue(recType));
		depMap.put(mockMethod("rule", Collections.<AnnotationMirror>emptyList(), null), mockAnnotationValue(-1));
		depMap.put(mockMethod("version", Collections.<AnnotationMirror>emptyList(), null), mockAnnotationValue(1));
		AnnotationMirror depMirror = mockAnnotationMirror(ruleDepType, depMap);

		// Element carries otherMirror BEFORE depMirror -> covers L479 else-if false!
		Element elAll = mockAnnotatedElement("elAll", depAll, Collections.<AnnotationMirror>emptyList());
		Element elNeg = mockAnnotatedElement("elNeg", depNeg, Arrays.asList(otherMirror, depMirror));
		Element elOob = mockAnnotatedElement("elOob", depOob, Collections.<AnnotationMirror>emptyList());

		List<String> msgsA = runProcessorScenario(partialMembers, Arrays.asList(elAll, elNeg, elOob),
			recType, ruleDepType, ruleDepsType, ruleVerType);
		boolean sawNegErr = false;
		boolean sawOobErr = false;
		boolean sawNegFieldErr = false;
		for (String m : msgsA) {
			if (m.contains("unknown rule -1@1")) sawNegErr = true;
			if (m.contains("unknown rule 5@1")) sawOobErr = true;
			if (m.contains("Rule index -1")) sawNegFieldErr = true;
		}
		assertTrue("Expected unknown rule -1 error", sawNegErr);
		assertTrue("Expected unknown rule 5 error", sawOobErr);
		assertTrue("Expected out-of-bounds field index -1 error", sawNegFieldErr);

		// Scenario B: All 3 rules declared so PARENTS marks r1/r2 in checked, then CHILDREN/ANCESTORS/DESCENDANTS
		// hit checked.get(...) == true (L188, L201, L214), and also test unimplemented dependent warning!
		List<Element> fullMembers = Arrays.<Element>asList(
			mockField("RULE_r0", true, 0),
			mockField("RULE_r1", true, 1),
			mockField("RULE_r2", true, 2),
			mockField("_serializedATN", true, atnStr),
			mockMethod("r0", Collections.singletonList(verMirror), mockRuleVersion(1)),
			mockMethod("r1", Collections.singletonList(verMirror), mockRuleVersion(1)),
			mockMethod("r2", Collections.singletonList(verMirror), mockRuleVersion(1))
		);
		RuleDependency depCycle = mockRuleDependency(recType, 0, 1,
			Dependents.PARENTS, Dependents.CHILDREN, Dependents.ANCESTORS,
			Dependents.DESCENDANTS, Dependents.SIBLINGS);
		Element elCycle = mockAnnotatedElement("elCycle", depCycle, Collections.<AnnotationMirror>emptyList());

		List<String> msgsB = runProcessorScenario(fullMembers, Collections.singletonList(elCycle),
			recType, ruleDepType, ruleDepsType, ruleVerType);
		boolean sawUnimplWarn = false;
		for (String m : msgsB) {
			if (m.contains("WARNING:Cannot validate the following dependents")) {
				sawUnimplWarn = true;
			}
		}
		assertTrue("Expected unimplemented SIBLINGS warning", sawUnimplWarn);
		assertFalse(msgsB.isEmpty());
	}
}
