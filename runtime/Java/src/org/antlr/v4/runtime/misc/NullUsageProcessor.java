/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime.misc;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.NoType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A compile-time validator for correct usage of the {@link NotNull} and
 * {@link Nullable} annotations.
 *
 * <p>The validation process checks the following items.</p>
 *
 * <ul>
 * <li><strong>Error</strong>: an element is annotated with both {@link NotNull} and {@link Nullable}.</li>
 * <li><strong>Error</strong>: a method which returns {@code void} is annotated with {@link NotNull} or {@link Nullable}.</li>
 * <li><strong>Error</strong>: an element with a primitive type is annotated with {@link Nullable}.</li>
 * <li><strong>Error</strong>: a parameter is annotated with {@link NotNull}, but the method overrides or implements a method where the parameter is annotated {@link Nullable}.</li>
 * <li><strong>Error</strong>: a method is annotated with {@link Nullable}, but the method overrides or implements a method that is annotated with {@link NotNull}.</li>
 * <li><strong>Warning</strong>: an element with a primitive type is annotated with {@link NotNull}.</li>
 * <li><strong>Warning</strong>: a parameter is annotated with {@link NotNull}, but the method overrides or implements a method where the parameter is not annotated.</li>
 * <li><strong>Warning</strong>: a method is annotated with {@link Nullable}, but the method overrides or implements a method that is not annotated.</li>
 * </ul>
 *
 * <p>In the future, the validation process may be updated to check the following additional items.</p>
 *
 * <ul>
 * <li><strong>Warning</strong>: a parameter is not annotated, but the method overrides or implements a method where the parameter is annotated with {@link NotNull} or {@link Nullable}.</li>
 * <li><strong>Warning</strong>: a method is not annotated, but the method overrides or implements a method that is annotated with {@link NotNull} or {@link Nullable}.</li>
 * </ul>
 *
 * @author Sam Harwell
 */
@SupportedAnnotationTypes({NullUsageProcessor.NotNullClassName, NullUsageProcessor.NullableClassName})
public class NullUsageProcessor extends AbstractProcessor {
	/**
	 * Binary name of the {@code NotNull} annotation this processor checks.
	 */
	public static final String NotNullClassName = "org.antlr.v4.runtime.misc.NotNull";
	/**
	 * Binary name of the {@code Nullable} annotation this processor checks.
	 */
	public static final String NullableClassName = "org.antlr.v4.runtime.misc.Nullable";

	private TypeElement notNullType;
	private TypeElement nullableType;

	/**
	 * Creates a processor. Annotation types are resolved on each active round.
	 */
	public NullUsageProcessor() {
	}

	/**
	 * Returns the newest Java source version supported by the running compiler.
	 *
	 * @return {@link SourceVersion#latestSupported()}
	 */
	@Override
	public SourceVersion getSupportedSourceVersion() {
		return SourceVersion.latestSupported();
	}

	/**
	 * Checks {@code NotNull} and {@code Nullable} uses in this round.
	 * Returns {@code false} when processing is over or {@code annotations} is empty,
	 * and {@code true} on active rounds so these annotations are claimed without
	 * triggering {@code -Xlint:processing} warnings.
	 *
	 * @param annotations annotations requested for this processing round
	 * @param roundEnv environment for the current annotation-processing round
	 * @return {@code true} on active rounds, or {@code false} when no work is performed
	 */
	@Override
	public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
		if (roundEnv.processingOver() || annotations.isEmpty()) {
			return false;
		}

		notNullType = processingEnv.getElementUtils().getTypeElement(NotNullClassName);
		nullableType = processingEnv.getElementUtils().getTypeElement(NullableClassName);
		Set<? extends Element> notNullElements = notNullType != null
			? roundEnv.getElementsAnnotatedWith(notNullType)
			: Collections.<Element>emptySet();
		Set<? extends Element> nullableElements = nullableType != null
			? roundEnv.getElementsAnnotatedWith(nullableType)
			: Collections.<Element>emptySet();

		if (notNullType != null && nullableType != null && !notNullElements.isEmpty() && !nullableElements.isEmpty()) {
			Set<Element> intersection = new LinkedHashSet<Element>(notNullElements);
			intersection.retainAll(nullableElements);
			for (Element element : intersection) {
				String error = String.format(Locale.ROOT, "%s cannot be annotated with both %s and %s",
					element.getKind().toString().replace('_', ' ').toLowerCase(Locale.ROOT),
					notNullType.getSimpleName(), nullableType.getSimpleName());
				processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, error, element);
			}
		}

		checkVoidMethodAnnotations(notNullElements, notNullType);
		checkVoidMethodAnnotations(nullableElements, nullableType);

		checkPrimitiveTypeAnnotations(nullableElements, Diagnostic.Kind.ERROR, nullableType);
		checkPrimitiveTypeAnnotations(notNullElements, Diagnostic.Kind.WARNING, notNullType);

		Set<ExecutableElement> methods = new LinkedHashSet<ExecutableElement>();
		addAnnotatedMethods(notNullElements, methods);
		addAnnotatedMethods(nullableElements, methods);

		for (ExecutableElement method : methods) {
			checkOverriddenMethods(method);
		}

		return true;
	}

	private void checkVoidMethodAnnotations(Set<? extends Element> elements, TypeElement annotationType) {
		if (annotationType == null) {
			return;
		}

		for (Element element : elements) {
			if (element.getKind() != ElementKind.METHOD) {
				continue;
			}

			ExecutableElement executableElement = (ExecutableElement)element;
			TypeMirror returnType = executableElement.getReturnType();
			if (returnType instanceof NoType && returnType.getKind() == TypeKind.VOID) {
				String error = String.format(Locale.ROOT, "void method cannot be annotated with %s", annotationType.getSimpleName());
				processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, error, element, getAnnotationMirror(element, annotationType));
			}
		}
	}

	private void checkPrimitiveTypeAnnotations(Set<? extends Element> elements, Diagnostic.Kind kind, TypeElement annotationType) {
		if (annotationType == null) {
			return;
		}

		for (Element element : elements) {
			TypeMirror typeToCheck;
			switch (element.getKind()) {
			case FIELD:
			case PARAMETER:
			case LOCAL_VARIABLE:
				// checking variable type
				VariableElement variableElement = (VariableElement)element;
				typeToCheck = variableElement.asType();
				break;

			case METHOD:
				// checking return type
				ExecutableElement executableElement = (ExecutableElement)element;
				typeToCheck = executableElement.getReturnType();
				break;

			default:
				continue;
			}

			if (typeToCheck instanceof PrimitiveType && typeToCheck.getKind().isPrimitive()) {
				String error = String.format(Locale.ROOT, "%s with a primitive type %s be annotated with %s",
					element.getKind().toString().replace('_', ' ').toLowerCase(Locale.ROOT),
					kind == Diagnostic.Kind.ERROR ? "cannot" : "should not",
					annotationType.getSimpleName());
				processingEnv.getMessager().printMessage(kind, error, element, getAnnotationMirror(element, annotationType));
			}
		}
	}

	private void addAnnotatedMethods(Set<? extends Element> elements, Set<ExecutableElement> methods) {
		for (Element element : elements) {
			ExecutableElement method;
			switch (element.getKind()) {
			case PARAMETER:
				Element enclosing = element.getEnclosingElement();
				if (enclosing == null || enclosing.getKind() != ElementKind.METHOD) {
					continue;
				}
				method = (ExecutableElement)enclosing;
				break;

			case METHOD:
				method = (ExecutableElement)element;
				break;

			default:
				continue;
			}

			Set<Modifier> modifiers = method.getModifiers();
			if (modifiers.contains(Modifier.PRIVATE) || modifiers.contains(Modifier.STATIC)) {
				continue;
			}

			methods.add(method);
		}
	}

	private void checkOverriddenMethods(ExecutableElement method) {
		Element enclosing = method.getEnclosingElement();
		if (!(enclosing instanceof TypeElement)) {
			return;
		}

		TypeElement declaringType = (TypeElement)enclosing;
		Set<Element> errorElements = new HashSet<Element>();
		Set<Element> warnedElements = new HashSet<Element>();
		for (TypeElement supertype : getAllSupertypes(declaringType.asType())) {
			for (Element element : supertype.getEnclosedElements()) {
				if (element.getKind() == ElementKind.METHOD
						&& processingEnv.getElementUtils().overrides(method, (ExecutableElement)element, declaringType)) {
					checkOverriddenMethod(method, (ExecutableElement)element, errorElements, warnedElements);
					break;
				}
			}
		}
	}

	private List<TypeElement> getAllSupertypes(TypeMirror type) {
		if (type == null || type.getKind() == TypeKind.ERROR) {
			return Collections.emptyList();
		}

		Set<TypeElement> supertypes = new LinkedHashSet<TypeElement>();
		Deque<TypeMirror> worklist = new ArrayDeque<TypeMirror>();
		worklist.add(type);
		while (!worklist.isEmpty()) {
			TypeMirror current = worklist.poll();
			for (TypeMirror supertypeMirror : processingEnv.getTypeUtils().directSupertypes(current)) {
				if (supertypeMirror == null || supertypeMirror.getKind() == TypeKind.ERROR) {
					continue;
				}
				Element supertypeElement = processingEnv.getTypeUtils().asElement(supertypeMirror);
				if (supertypeElement instanceof TypeElement && supertypes.add((TypeElement)supertypeElement)) {
					worklist.add(supertypeMirror);
				}
			}
		}

		return new ArrayList<TypeElement>(supertypes);
	}

	private void checkOverriddenMethod(ExecutableElement overrider, ExecutableElement overridden, Set<Element> errorElements, Set<Element> warnedElements) {
		// check method annotation
		if (isNullable(overrider) && isNotNull(overridden) && errorElements.add(overrider)) {
			String error = String.format(Locale.ROOT, "method annotated with %s cannot override or implement a method annotated with %s",
				nullableType.getSimpleName(), notNullType.getSimpleName());
			processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, error, overrider, getNullableAnnotationMirror(overrider));
		}
		else if (isNullable(overrider) && !(isNullable(overridden) || isNotNull(overridden)) && !errorElements.contains(overrider) && warnedElements.add(overrider)) {
			String error = String.format(Locale.ROOT, "method annotated with %s overrides a method that is not annotated",
				nullableType.getSimpleName());
			processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, error, overrider, getNullableAnnotationMirror(overrider));
		}

		List<? extends VariableElement> overriderParameters = overrider.getParameters();
		List<? extends VariableElement> overriddenParameters = overridden.getParameters();
		int paramCount = Math.min(overriderParameters.size(), overriddenParameters.size());
		for (int i = 0; i < paramCount; i++) {
			VariableElement overriderParam = overriderParameters.get(i);
			VariableElement overriddenParam = overriddenParameters.get(i);
			if (isNotNull(overriderParam) && isNullable(overriddenParam) && errorElements.add(overriderParam)) {
				String error = String.format(Locale.ROOT, "parameter %s annotated with %s cannot override or implement a parameter annotated with %s",
					overriderParam.getSimpleName(), notNullType.getSimpleName(), nullableType.getSimpleName());
				processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, error, overriderParam, getNotNullAnnotationMirror(overriderParam));
			}
			else if (isNotNull(overriderParam) && !(isNullable(overriddenParam) || isNotNull(overriddenParam)) && !errorElements.contains(overriderParam) && warnedElements.add(overriderParam)) {
				String error = String.format(Locale.ROOT, "parameter %s annotated with %s overrides a parameter that is not annotated",
					overriderParam.getSimpleName(), notNullType.getSimpleName());
				processingEnv.getMessager().printMessage(Diagnostic.Kind.WARNING, error, overriderParam, getNotNullAnnotationMirror(overriderParam));
			}
		}
	}

	private boolean isNotNull(Element element) {
		return getNotNullAnnotationMirror(element) != null;
	}

	private boolean isNullable(Element element) {
		return getNullableAnnotationMirror(element) != null;
	}

	private AnnotationMirror getNotNullAnnotationMirror(Element element) {
		return getAnnotationMirror(element, notNullType);
	}

	private AnnotationMirror getNullableAnnotationMirror(Element element) {
		return getAnnotationMirror(element, nullableType);
	}

	private AnnotationMirror getAnnotationMirror(Element element, TypeElement annotationType) {
		if (annotationType == null) {
			return null;
		}

		TypeMirror targetType = annotationType.asType();
		if (targetType == null || targetType.getKind() == TypeKind.ERROR) {
			return null;
		}

		for (AnnotationMirror annotationMirror : element.getAnnotationMirrors()) {
			TypeMirror mirrorType = annotationMirror.getAnnotationType();
			if (mirrorType != null && mirrorType.getKind() != TypeKind.ERROR
					&& processingEnv.getTypeUtils().isSameType(mirrorType, targetType)) {
				return annotationMirror;
			}
		}

		return null;
	}
}
