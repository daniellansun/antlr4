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
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.RuleTransition;
import org.antlr.v4.runtime.atn.Transition;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.MirroredTypeException;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;

import java.lang.annotation.AnnotationTypeMismatchException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A compile-time validator for rule dependencies.
 *
 * @see RuleDependency
 * @see RuleDependencies
 * @author Sam Harwell
 */
@SupportedAnnotationTypes({RuleDependencyProcessor.RuleDependencyClassName, RuleDependencyProcessor.RuleDependenciesClassName, RuleDependencyProcessor.RuleVersionClassName})
public class RuleDependencyProcessor extends AbstractProcessor {
	/**
	 * Canonical name of {@link RuleDependency}.
	 */
	public static final String RuleDependencyClassName = "org.antlr.v4.runtime.RuleDependency";
	/**
	 * Canonical name of {@link RuleDependencies}.
	 */
	public static final String RuleDependenciesClassName = "org.antlr.v4.runtime.RuleDependencies";
	/**
	 * Canonical name of {@link RuleVersion}.
	 */
	public static final String RuleVersionClassName = "org.antlr.v4.runtime.RuleVersion";

	private static final Set<Dependents> DEFAULT_DEPENDENTS = Collections.unmodifiableSet(EnumSet.of(Dependents.SELF, Dependents.PARENTS));

	/**
	 * Creates a processor for service discovery.
	 */
	public RuleDependencyProcessor() {
	}

	/**
	 * Returns the newest source version supported by the running compiler.
	 *
	 * @return {@link SourceVersion#latestSupported()}
	 */
	@Override
	public SourceVersion getSupportedSourceVersion() {
		return SourceVersion.latestSupported();
	}

	/**
	 * Validates {@link RuleDependency} annotations found in this round.
	 * Returns {@code false} when processing is over or {@code annotations} is empty,
	 * and {@code true} on active rounds so these annotations are claimed without
	 * triggering {@code -Xlint:processing} warnings.
	 *
	 * @param annotations annotations requested for this round
	 * @param roundEnv round that contains the annotated elements
	 * @return {@code true} on active rounds, or {@code false} when no work is performed
	 */
	@Override
	public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
		if (roundEnv.processingOver() || annotations.isEmpty()) {
			return false;
		}

		List<Tuple2<RuleDependency, Element>> dependencies = getDependencies(roundEnv);
		Map<TypeElement, Tuple2<TypeMirror, List<Tuple2<RuleDependency, Element>>>> recognizerDependencies
			= new LinkedHashMap<TypeElement, Tuple2<TypeMirror, List<Tuple2<RuleDependency, Element>>>>();
		for (Tuple2<RuleDependency, Element> dependency : dependencies) {
			TypeMirror recognizerType = getRecognizerType(dependency.getItem1());
			TypeElement recognizerElement = asTypeElement(recognizerType);
			if (recognizerElement == null) {
				continue;
			}

			Tuple2<TypeMirror, List<Tuple2<RuleDependency, Element>>> bucket = recognizerDependencies.get(recognizerElement);
			if (bucket == null) {
				List<Tuple2<RuleDependency, Element>> list = new ArrayList<Tuple2<RuleDependency, Element>>();
				bucket = Tuple.create(recognizerType, list);
				recognizerDependencies.put(recognizerElement, bucket);
			}
			bucket.getItem2().add(dependency);
		}

		for (Map.Entry<TypeElement, Tuple2<TypeMirror, List<Tuple2<RuleDependency, Element>>>> entry : recognizerDependencies.entrySet()) {
			TypeMirror recognizerType = entry.getValue().getItem1();
			List<Tuple2<RuleDependency, Element>> list = entry.getValue().getItem2();
			processingEnv.getMessager().printMessage(Diagnostic.Kind.NOTE,
				String.format(Locale.ROOT, "ANTLR 4: Validating %d dependencies on rules in %s.", list.size(), recognizerType.toString()));
			checkDependencies(list, recognizerType);
		}

		return true;
	}

	@Nullable
	private TypeElement asTypeElement(@Nullable TypeMirror type) {
		if (type == null || type.getKind() == TypeKind.ERROR) {
			return null;
		}
		Element element = processingEnv.getTypeUtils().asElement(type);
		return element instanceof TypeElement ? (TypeElement)element : null;
	}

	private boolean isSameResolvedType(@Nullable TypeMirror a, @Nullable TypeMirror b) {
		return a != null && b != null
			&& a.getKind() != TypeKind.ERROR && b.getKind() != TypeKind.ERROR
			&& processingEnv.getTypeUtils().isSameType(a, b);
	}

	private static TypeMirror getRecognizerType(RuleDependency dependency) {
		try {
			dependency.recognizer();
			String message = String.format(Locale.ROOT, "Expected %s to get the %s.", MirroredTypeException.class.getSimpleName(), TypeMirror.class.getSimpleName());
			throw new UnsupportedOperationException(message);
		}
		catch (MirroredTypeException ex) {
			return ex.getTypeMirror();
		}
	}

	private void checkDependencies(List<Tuple2<RuleDependency, Element>> dependencies, TypeMirror recognizerType) {
		String[] ruleNames = getRuleNames(recognizerType);
		int[] ruleVersions = getRuleVersions(recognizerType, ruleNames);
		RuleRelations relations = extractRuleRelations(recognizerType);

		for (Tuple2<RuleDependency, Element> dependency : dependencies) {
			try {
				if (!processingEnv.getTypeUtils().isAssignable(getRecognizerType(dependency.getItem1()), recognizerType)) {
					continue;
				}

				// this is the rule in the dependency set with the highest version number
				int effectiveRule = dependency.getItem1().rule();
				if (effectiveRule < 0 || effectiveRule >= ruleVersions.length) {
					Tuple2<AnnotationMirror, AnnotationValue> ruleReferenceElement = findRuleDependencyProperty(dependency, RuleDependencyProperty.RULE);
					String message = String.format(Locale.ROOT, "Rule dependency on unknown rule %d@%d in %s",
												   dependency.getItem1().rule(),
												   dependency.getItem1().version(),
												   getRecognizerType(dependency.getItem1()).toString());

					if (ruleReferenceElement != null) {
						processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message,
													  dependency.getItem2(), ruleReferenceElement.getItem1(), ruleReferenceElement.getItem2());
					}
					else {
						processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message,
													  dependency.getItem2());
					}

					continue;
				}

				EnumSet<Dependents> dependents = EnumSet.of(Dependents.SELF, dependency.getItem1().dependents());
				reportUnimplementedDependents(dependency, dependents);

				BitSet checked = new BitSet();

				int highestRequiredDependency = checkDependencyVersion(dependency, ruleNames, ruleVersions, effectiveRule, null);

				// Segmented Java output stores _serializedATN as Utils.join(...),
				// which is not a compile-time constant. extractRuleRelations
				// already reported that. SELF is checked above and the declared
				// version is compared below; only the graph walks need relations.
				if (relations != null && dependents.contains(Dependents.PARENTS)) {
					BitSet parents = relations.parents[dependency.getItem1().rule()];
					for (int parent = parents.nextSetBit(0); parent >= 0; parent = parents.nextSetBit(parent + 1)) {
						if (parent < 0 || parent >= ruleVersions.length || checked.get(parent)) {
							continue;
						}

						checked.set(parent);
						int required = checkDependencyVersion(dependency, ruleNames, ruleVersions, parent, "parent");
						highestRequiredDependency = Math.max(highestRequiredDependency, required);
					}
				}

				if (relations != null && dependents.contains(Dependents.CHILDREN)) {
					BitSet children = relations.children[dependency.getItem1().rule()];
					for (int child = children.nextSetBit(0); child >= 0; child = children.nextSetBit(child + 1)) {
						if (child < 0 || child >= ruleVersions.length || checked.get(child)) {
							continue;
						}

						checked.set(child);
						int required = checkDependencyVersion(dependency, ruleNames, ruleVersions, child, "child");
						highestRequiredDependency = Math.max(highestRequiredDependency, required);
					}
				}

				if (relations != null && dependents.contains(Dependents.ANCESTORS)) {
					BitSet ancestors = relations.getAncestors(dependency.getItem1().rule());
					for (int ancestor = ancestors.nextSetBit(0); ancestor >= 0; ancestor = ancestors.nextSetBit(ancestor + 1)) {
						if (ancestor < 0 || ancestor >= ruleVersions.length || checked.get(ancestor)) {
							continue;
						}

						checked.set(ancestor);
						int required = checkDependencyVersion(dependency, ruleNames, ruleVersions, ancestor, "ancestor");
						highestRequiredDependency = Math.max(highestRequiredDependency, required);
					}
				}

				if (relations != null && dependents.contains(Dependents.DESCENDANTS)) {
					BitSet descendants = relations.getDescendants(dependency.getItem1().rule());
					for (int descendant = descendants.nextSetBit(0); descendant >= 0; descendant = descendants.nextSetBit(descendant + 1)) {
						if (descendant < 0 || descendant >= ruleVersions.length || checked.get(descendant)) {
							continue;
						}

						checked.set(descendant);
						int required = checkDependencyVersion(dependency, ruleNames, ruleVersions, descendant, "descendant");
						highestRequiredDependency = Math.max(highestRequiredDependency, required);
					}
				}

				int declaredVersion = dependency.getItem1().version();
				if (declaredVersion > highestRequiredDependency) {
					Tuple2<AnnotationMirror, AnnotationValue> versionElement = findRuleDependencyProperty(dependency, RuleDependencyProperty.VERSION);
					String message = String.format(Locale.ROOT, "Rule dependency version mismatch: %s has maximum dependency version %d (expected %d) in %s",
												   ruleNames[dependency.getItem1().rule()],
												   highestRequiredDependency,
												   declaredVersion,
												   getRecognizerType(dependency.getItem1()).toString());

					if (versionElement != null) {
						processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message,
														  dependency.getItem2(), versionElement.getItem1(), versionElement.getItem2());
					}
					else {
						processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message,
														  dependency.getItem2());
					}
				}
			}
			catch (AnnotationTypeMismatchException ex) {
				processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING,
														 String.format(Locale.ROOT, "Could not validate rule dependencies for element %s", dependency.getItem2().toString()),
														 dependency.getItem2());
			}
		}
	}

	private static final Set<Dependents> IMPLEMENTED_DEPENDENTS = EnumSet.of(Dependents.SELF, Dependents.PARENTS, Dependents.CHILDREN, Dependents.ANCESTORS, Dependents.DESCENDANTS);

	private void reportUnimplementedDependents(Tuple2<RuleDependency, Element> dependency, EnumSet<Dependents> dependents) {
		EnumSet<Dependents> unimplemented = dependents.clone();
		unimplemented.removeAll(IMPLEMENTED_DEPENDENTS);
		if (!unimplemented.isEmpty()) {
			Tuple2<AnnotationMirror, AnnotationValue> dependentsElement = findRuleDependencyProperty(dependency, RuleDependencyProperty.DEPENDENTS);
			if (dependentsElement == null) {
				dependentsElement = findRuleDependencyProperty(dependency, RuleDependencyProperty.RULE);
			}

			String message = String.format(Locale.ROOT, "Cannot validate the following dependents of rule %d: %s",
										   dependency.getItem1().rule(),
										   unimplemented);

			if (dependentsElement != null) {
				processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, message,
											  dependency.getItem2(), dependentsElement.getItem1(), dependentsElement.getItem2());
			}
			else {
				processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, message,
											  dependency.getItem2());
			}
		}
	}

	private int checkDependencyVersion(Tuple2<RuleDependency, Element> dependency, String[] ruleNames, int[] ruleVersions, int relatedRule, String relation) {
		String ruleName = ruleNames[dependency.getItem1().rule()];
		String path;
		if (relation == null) {
			path = ruleName;
		}
		else {
			String mismatchedRuleName = ruleNames[relatedRule];
			path = String.format(Locale.ROOT, "rule %s (%s of %s)", mismatchedRuleName, relation, ruleName);
		}

		int declaredVersion = dependency.getItem1().version();
		int actualVersion = ruleVersions[relatedRule];
		if (actualVersion > declaredVersion) {
			Tuple2<AnnotationMirror, AnnotationValue> versionElement = findRuleDependencyProperty(dependency, RuleDependencyProperty.VERSION);
			String message = String.format(Locale.ROOT, "Rule dependency version mismatch: %s has version %d (expected <= %d) in %s",
										   path,
										   actualVersion,
										   declaredVersion,
										   getRecognizerType(dependency.getItem1()).toString());

			if (versionElement != null) {
				processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message,
												  dependency.getItem2(), versionElement.getItem1(), versionElement.getItem2());
			}
			else {
				processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message,
												  dependency.getItem2());
			}
		}

		return actualVersion;
	}

	private int[] getRuleVersions(TypeMirror recognizerClass, String[] ruleNames) {
		int[] versions = new int[ruleNames.length];
		TypeElement recognizerElement = asTypeElement(recognizerClass);
		if (recognizerElement == null) {
			return versions;
		}

		List<? extends Element> elements = processingEnv.getElementUtils().getAllMembers(recognizerElement);
		for (Element element : elements) {
			if (element.getKind() != ElementKind.FIELD) {
				continue;
			}

			VariableElement field = (VariableElement)element;
			boolean isStatic = element.getModifiers().contains(Modifier.STATIC);
			Object constantValue = field.getConstantValue();
			boolean isInteger = constantValue instanceof Integer;
			String name = field.getSimpleName().toString();
			if (isStatic && isInteger && name.startsWith("RULE_")) {
				try {
					name = name.substring("RULE_".length());
					if (name.isEmpty() || !Character.isLowerCase(name.charAt(0))) {
						continue;
					}

					int index = (Integer)constantValue;
					if (index < 0 || index >= versions.length) {
						String message = String.format(Locale.ROOT, "Rule index %d for rule '%s' out of bounds for recognizer %s.", index, name, recognizerClass.toString());
						processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, element);
						continue;
					}

					if (name.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER) >= 0) {
						// ignore left-factored pseudo-rules
						continue;
					}

					ExecutableElement ruleMethod = getRuleMethod(recognizerClass, name);
					if (ruleMethod == null) {
						String message = String.format(Locale.ROOT, "Could not find rule method for rule '%s' in recognizer %s.", name, recognizerClass.toString());
						processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, element);
						continue;
					}

					RuleVersion ruleVersion = ruleMethod.getAnnotation(RuleVersion.class);
					int version = ruleVersion != null ? ruleVersion.value() : 0;
					versions[index] = version;
				} catch (IllegalArgumentException ex) {
					processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "Exception occurred while validating rule dependencies.", element);
				}
			}
		}

		return versions;
	}

	private ExecutableElement getRuleMethod(TypeMirror recognizerClass, String name) {
		TypeElement recognizerElement = asTypeElement(recognizerClass);
		if (recognizerElement == null) {
			return null;
		}

		List<? extends Element> elements = processingEnv.getElementUtils().getAllMembers(recognizerElement);
		for (Element element : elements) {
			if (element.getKind() != ElementKind.METHOD) {
				continue;
			}

			ExecutableElement method = (ExecutableElement)element;
			if (method.getSimpleName().contentEquals(name) && hasRuleVersionAnnotation(method)) {
				return method;
			}
		}

		return null;
	}

	private boolean hasRuleVersionAnnotation(ExecutableElement method) {
		TypeElement ruleVersionAnnotationElement = processingEnv.getElementUtils().getTypeElement(RuleVersionClassName);
		if (ruleVersionAnnotationElement == null) {
			return false;
		}

		for (AnnotationMirror annotation : method.getAnnotationMirrors()) {
			if (isSameResolvedType(annotation.getAnnotationType(), ruleVersionAnnotationElement.asType())) {
				return true;
			}
		}

		return false;
	}

	private String[] getRuleNames(TypeMirror recognizerClass) {
		TypeElement recognizerElement = asTypeElement(recognizerClass);
		if (recognizerElement == null) {
			return new String[0];
		}

		List<String> result = new ArrayList<String>();
		List<? extends Element> elements = processingEnv.getElementUtils().getAllMembers(recognizerElement);
		for (Element element : elements) {
			if (element.getKind() != ElementKind.FIELD) {
				continue;
			}

			VariableElement field = (VariableElement)element;
			boolean isStatic = element.getModifiers().contains(Modifier.STATIC);
			Object constantValue = field.getConstantValue();
			boolean isInteger = constantValue instanceof Integer;
			String name = field.getSimpleName().toString();
			if (isStatic && isInteger && name.startsWith("RULE_")) {
				try {
					name = name.substring("RULE_".length());
					if (name.isEmpty() || !Character.isLowerCase(name.charAt(0))) {
						continue;
					}

					int index = (Integer)constantValue;
					if (index < 0) {
						continue;
					}

					while (result.size() <= index) {
						result.add("");
					}

					result.set(index, name);
				} catch (IllegalArgumentException ex) {
					processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "Exception occurred while validating rule dependencies.", element);
				}
			}
		}

		return result.toArray(new String[0]);
	}

	/**
	 * Collects {@link RuleDependency} annotations and the elements of
	 * {@link RuleDependencies} annotations in {@code roundEnv}.
	 *
	 * @param roundEnv round to scan
	 * @return each dependency paired with the element that declared it
	 */
	public static List<Tuple2<RuleDependency, Element>> getDependencies(RoundEnvironment roundEnv) {
		List<Tuple2<RuleDependency, Element>> result = new ArrayList<Tuple2<RuleDependency, Element>>();
		Set<? extends Element> elements = roundEnv.getElementsAnnotatedWith(RuleDependency.class);
		for (Element element : elements) {
			RuleDependency dependency = element.getAnnotation(RuleDependency.class);
			if (dependency == null) {
				continue;
			}

			result.add(Tuple.create(dependency, element));
		}

		elements = roundEnv.getElementsAnnotatedWith(RuleDependencies.class);
		for (Element element : elements) {
			RuleDependencies dependencies = element.getAnnotation(RuleDependencies.class);
			if (dependencies == null || dependencies.value() == null) {
				continue;
			}

			for (RuleDependency dependency : dependencies.value()) {
				result.add(Tuple.create(dependency, element));
			}
		}

		return result;
	}

	/**
	 * Element of a {@link RuleDependency} annotation that this processor reads.
	 */
	public enum RuleDependencyProperty {
		/**
		 * The {@code recognizer} element.
		 */
		RECOGNIZER,
		/**
		 * The {@code rule} element.
		 */
		RULE,
		/**
		 * The {@code version} element.
		 */
		VERSION,
		/**
		 * The {@code dependents} element.
		 */
		DEPENDENTS,
	}

	@Nullable
	private Tuple2<AnnotationMirror, AnnotationValue> findRuleDependencyProperty(@NotNull Tuple2<RuleDependency, Element> dependency, @NotNull RuleDependencyProperty property) {
		TypeElement ruleDependencyTypeElement = processingEnv.getElementUtils().getTypeElement(RuleDependencyClassName);
		TypeElement ruleDependenciesTypeElement = processingEnv.getElementUtils().getTypeElement(RuleDependenciesClassName);
		List<? extends AnnotationMirror> mirrors = dependency.getItem2().getAnnotationMirrors();
		for (AnnotationMirror annotationMirror : mirrors) {
			if (ruleDependencyTypeElement != null
					&& isSameResolvedType(ruleDependencyTypeElement.asType(), annotationMirror.getAnnotationType())) {
				AnnotationValue element = findRuleDependencyProperty(dependency, annotationMirror, property);
				if (element != null) {
					return Tuple.create(annotationMirror, element);
				}
			}
			else if (ruleDependenciesTypeElement != null
					&& isSameResolvedType(ruleDependenciesTypeElement.asType(), annotationMirror.getAnnotationType())) {
				Map<? extends ExecutableElement, ? extends AnnotationValue> values = annotationMirror.getElementValues();
				for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> value : values.entrySet()) {
					if (value.getKey().getSimpleName().contentEquals("value")) {
						AnnotationValue annotationValue = value.getValue();
						if (!(annotationValue.getValue() instanceof List)) {
							processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Expected array of RuleDependency annotations for annotation property 'value()'.", dependency.getItem2(), annotationMirror, annotationValue);
							break;
						}

						List<?> annotationValueList = (List<?>)annotationValue.getValue();
						for (Object obj : annotationValueList) {
							Object raw = obj instanceof AnnotationValue ? ((AnnotationValue)obj).getValue() : obj;
							if (!(raw instanceof AnnotationMirror)) {
								processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Expected RuleDependency annotation mirror for element of property 'value()'.", dependency.getItem2(), annotationMirror, annotationValue);
								break;
							}

							AnnotationMirror nested = (AnnotationMirror)raw;
							AnnotationValue element = findRuleDependencyProperty(dependency, nested, property);
							if (element != null) {
								return Tuple.create(nested, element);
							}
						}
					}
					else {
						processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, String.format(Locale.ROOT, "Unexpected annotation property %s.", value.getKey().toString()), dependency.getItem2(), annotationMirror, value.getValue());
					}
				}
			}
		}

		return null;
	}

	@Nullable
	private AnnotationValue findRuleDependencyProperty(@NotNull Tuple2<RuleDependency, Element> dependency, @NotNull AnnotationMirror annotationMirror, @NotNull RuleDependencyProperty property) {
		AnnotationValue recognizerValue = null;
		AnnotationValue ruleValue = null;
		AnnotationValue versionValue = null;
		AnnotationValue dependentsValue = null;
		EnumSet<Dependents> mirrorDependents = null;

		Map<? extends ExecutableElement, ? extends AnnotationValue> values = annotationMirror.getElementValues();
		for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> value : values.entrySet()) {
			AnnotationValue annotationValue = value.getValue();
			boolean matched = true;
			if (value.getKey().getSimpleName().contentEquals("rule")) {
				ruleValue = annotationValue;
				matched = matchesIntProperty(dependency.getItem2(), annotationMirror, annotationValue, "rule", dependency.getItem1().rule());
			}
			else if (value.getKey().getSimpleName().contentEquals("recognizer")) {
				recognizerValue = annotationValue;
				matched = matchesRecognizerProperty(dependency, annotationMirror, annotationValue);
			}
			else if (value.getKey().getSimpleName().contentEquals("version")) {
				versionValue = annotationValue;
				matched = matchesIntProperty(dependency.getItem2(), annotationMirror, annotationValue, "version", dependency.getItem1().version());
			}
			else if (value.getKey().getSimpleName().contentEquals("dependents")) {
				dependentsValue = annotationValue;
				mirrorDependents = parseDependentsAnnotationValue(dependency.getItem2(), annotationMirror, annotationValue);
				matched = mirrorDependents != null;
			}
			if (!matched) {
				return null;
			}
		}

		if (!matchesExpectedDependents(dependency.getItem1(), mirrorDependents)) {
			return null;
		}

		return selectMatchedPropertyValue(dependency, annotationMirror, property,
			recognizerValue, ruleValue, versionValue, dependentsValue);
	}

	private boolean matchesIntProperty(Element element, AnnotationMirror annotationMirror, AnnotationValue annotationValue, String propertyName, int expectedValue) {
		if (!(annotationValue.getValue() instanceof Integer)) {
			processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING,
				String.format(Locale.ROOT, "Expected int constant for annotation property '%s()'.", propertyName),
				element, annotationMirror, annotationValue);
			return false;
		}

		return (Integer)annotationValue.getValue() == expectedValue;
	}

	private boolean matchesRecognizerProperty(Tuple2<RuleDependency, Element> dependency, AnnotationMirror annotationMirror, AnnotationValue annotationValue) {
		if (!(annotationValue.getValue() instanceof TypeMirror)) {
			processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Expected Class constant for annotation property 'recognizer()'.", dependency.getItem2(), annotationMirror, annotationValue);
			return false;
		}

		TypeMirror annotationRecognizer = (TypeMirror)annotationValue.getValue();
		TypeMirror expectedRecognizer = getRecognizerType(dependency.getItem1());
		return isSameResolvedType(expectedRecognizer, annotationRecognizer);
	}

	private static boolean matchesExpectedDependents(RuleDependency dependency, @Nullable EnumSet<Dependents> mirrorDependents) {
		Set<Dependents> actualDependents = mirrorDependents != null ? mirrorDependents : DEFAULT_DEPENDENTS;
		Dependents[] expectedArray = dependency.dependents();
		EnumSet<Dependents> expectedDependents = (expectedArray == null || expectedArray.length == 0)
			? EnumSet.noneOf(Dependents.class)
			: EnumSet.copyOf(Arrays.asList(expectedArray));
		return expectedDependents.equals(actualDependents);
	}

	@Nullable
	private AnnotationValue selectMatchedPropertyValue(
			Tuple2<RuleDependency, Element> dependency,
			AnnotationMirror annotationMirror,
			RuleDependencyProperty property,
			@Nullable AnnotationValue recognizerValue,
			@Nullable AnnotationValue ruleValue,
			@Nullable AnnotationValue versionValue,
			@Nullable AnnotationValue dependentsValue) {
		if (recognizerValue == null) {
			processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Could not find 'recognizer()' element in annotation.", dependency.getItem2(), annotationMirror);
		}
		if (property == RuleDependencyProperty.RECOGNIZER) {
			return recognizerValue;
		}
		if (ruleValue == null) {
			processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Could not find 'rule()' element in annotation.", dependency.getItem2(), annotationMirror);
		}
		if (property == RuleDependencyProperty.RULE) {
			return recognizerValue != null ? ruleValue : null;
		}
		if (versionValue == null) {
			processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Could not find 'version()' element in annotation.", dependency.getItem2(), annotationMirror);
		}
		if (recognizerValue == null || ruleValue == null || versionValue == null) {
			return null;
		}
		return property == RuleDependencyProperty.VERSION ? versionValue : dependentsValue;
	}

	@Nullable
	private EnumSet<Dependents> parseDependentsAnnotationValue(Element element, AnnotationMirror annotationMirror, AnnotationValue annotationValue) {
		if (!(annotationValue.getValue() instanceof List)) {
			processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Expected array of Dependents enum constants for annotation property 'dependents()'.", element, annotationMirror, annotationValue);
			return null;
		}

		EnumSet<Dependents> result = EnumSet.noneOf(Dependents.class);
		List<?> items = (List<?>)annotationValue.getValue();
		for (Object item : items) {
			Object raw = item instanceof AnnotationValue ? ((AnnotationValue)item).getValue() : item;
			if (!(raw instanceof VariableElement)) {
				processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, "Expected Dependents enum constant for element of property 'dependents()'.", element, annotationMirror, annotationValue);
				return null;
			}

			String enumName = ((VariableElement)raw).getSimpleName().toString();
			try {
				result.add(Dependents.valueOf(enumName));
			}
			catch (IllegalArgumentException ex) {
				processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING,
					String.format(Locale.ROOT, "Unknown Dependents enum constant '%s' for annotation property 'dependents()'.", enumName),
					element, annotationMirror, annotationValue);
				return null;
			}
		}

		return result;
	}

	private RuleRelations extractRuleRelations(TypeMirror recognizer) {
		String serializedATN = getSerializedATN(recognizer);
		if (serializedATN == null) {
			return null;
		}

		ATN atn = new ATNDeserializer().deserialize(serializedATN.toCharArray());
		RuleRelations relations = new RuleRelations(atn.ruleToStartState.length);
		for (ATNState state : atn.states) {
			if (!state.epsilonOnlyTransitions) {
				continue;
			}

			for (Transition transition : state.getTransitions()) {
				if (transition.getSerializationType() != Transition.RULE) {
					continue;
				}

				RuleTransition ruleTransition = (RuleTransition)transition;
				relations.addRuleInvocation(state.ruleIndex, ruleTransition.target.ruleIndex);
			}
		}

		return relations;
	}

	private String getSerializedATN(TypeMirror recognizerClass) {
		TypeElement recognizerElement = asTypeElement(recognizerClass);
		if (recognizerElement == null) {
			return null;
		}

		List<? extends Element> elements = processingEnv.getElementUtils().getAllMembers(recognizerElement);
		for (Element element : elements) {
			if (element.getKind() != ElementKind.FIELD) {
				continue;
			}

			VariableElement field = (VariableElement)element;
			boolean isStatic = element.getModifiers().contains(Modifier.STATIC);
			Object constantValue = field.getConstantValue();
			boolean isString = constantValue instanceof String;
			String name = field.getSimpleName().toString();
			if (isStatic && isString && name.equals("_serializedATN")) {
				return (String)constantValue;
			}
		}

		processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "Could not retrieve serialized ATN from grammar.");
		return null;
	}

	private static final class RuleRelations {
		private final BitSet[] parents;
		private final BitSet[] children;

		/**
		 * Creates empty parent and child sets for {@code ruleCount} rules.
		 *
		 * @param ruleCount number of rules in the recognizer
		 */
		public RuleRelations(int ruleCount) {
			parents = new BitSet[ruleCount];
			for (int i = 0; i < ruleCount; i++) {
				parents[i] = new BitSet();
			}

			children = new BitSet[ruleCount];
			for (int i = 0; i < ruleCount; i++) {
				children[i] = new BitSet();
			}
		}

		/**
		 * Records that rule {@code caller} invokes rule {@code callee}.
		 * A negative caller is the tokens rule and is ignored.
		 * A repeated edge is ignored.
		 *
		 * @param caller invoking rule index
		 * @param callee invoked rule index
		 * @return {@code true} when the edge was newly recorded
		 */
		public boolean addRuleInvocation(int caller, int callee) {
			if (caller < 0) {
				// tokens rule
				return false;
			}

			if (children[caller].get(callee)) {
				// already added
				return false;
			}

			children[caller].set(callee);
			parents[callee].set(caller);
			return true;
		}

		/**
		 * Returns every rule that can reach {@code rule}, not including {@code rule} itself.
		 *
		 * @param rule rule index
		 * @return those ancestor rule indexes
		 */
		public BitSet getAncestors(int rule) {
			BitSet ancestors = new BitSet();
			ancestors.or(parents[rule]);
			while (true) {
				int cardinality = ancestors.cardinality();
				for (int i = ancestors.nextSetBit(0); i >= 0; i = ancestors.nextSetBit(i + 1)) {
					ancestors.or(parents[i]);
				}

				if (ancestors.cardinality() == cardinality) {
					// nothing changed
					break;
				}
			}

			return ancestors;
		}

		/**
		 * Returns every rule reachable from {@code rule}, not including {@code rule} itself.
		 *
		 * @param rule rule index
		 * @return those descendant rule indexes
		 */
		public BitSet getDescendants(int rule) {
			BitSet descendants = new BitSet();
			descendants.or(children[rule]);
			while (true) {
				int cardinality = descendants.cardinality();
				for (int i = descendants.nextSetBit(0); i >= 0; i = descendants.nextSetBit(i + 1)) {
					descendants.or(children[i]);
				}

				if (descendants.cardinality() == cardinality) {
					// nothing changed
					break;
				}
			}

			return descendants;
		}
	}
}
