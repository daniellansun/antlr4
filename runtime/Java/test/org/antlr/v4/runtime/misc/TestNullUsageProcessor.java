/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.antlr.v4.runtime.RuntimeCoreTestSupport;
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
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.antlr.v4.runtime.RuntimeCoreTestSupport.UNHANDLED;
import static org.antlr.v4.runtime.RuntimeCoreTestSupport.proxy;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit and end-to-end {@link JavaCompiler} tests for {@link NullUsageProcessor}
 * covering JDK 8–25 {@link SourceVersion} support, constructors, Java 16+ records,
 * generic overrides, Turkish locale safety, {@code ErrorType} &amp; null guards, and all diagnostic rules.
 */
public class TestNullUsageProcessor {

	@Test
	public void metadataConstantsRoundAndErrorTypeGuards() {
		assertEquals(NotNull.class.getCanonicalName(), NullUsageProcessor.NotNullClassName);
		assertEquals(Nullable.class.getCanonicalName(), NullUsageProcessor.NullableClassName);

		NullUsageProcessor processor = new NullUsageProcessor();
		assertEquals(SourceVersion.latestSupported(), processor.getSupportedSourceVersion());
		Set<String> supported = processor.getSupportedAnnotationTypes();
		assertEquals(2, supported.size());
		assertTrue(supported.contains(NullUsageProcessor.NotNullClassName));
		assertTrue(supported.contains(NullUsageProcessor.NullableClassName));

		MockEnv env = new MockEnv();
		processor.init(env.processingEnv());

		// Short-circuit when processingOver() == true or annotations is empty
		assertFalse(processor.process(Collections.singleton(env.notNullEl), env.roundEnv(true)));
		assertFalse(processor.process(Collections.<TypeElement>emptySet(), env.roundEnv(false)));

		// Null TypeElement guards: both absent, symmetric hideNotNull, and hideNullable
		env.hideNotNull = true;
		env.hideNullable = true;
		assertTrue(processor.process(Collections.singleton(env.notNullEl), env.roundEnv(false)));
		assertTrue(env.messages.isEmpty());

		env.hideNotNull = true;
		env.hideNullable = false;
		assertTrue(processor.process(Collections.singleton(env.nullableEl), env.roundEnv(false)));
		assertTrue(env.messages.isEmpty());

		// OpenJDK javac semantics: isSameType(ErrorType, X) == true and asElement(ErrorType) != null.
		// Verify ErrorType annotation mirrors & ErrorType supertypes never trigger bogus diagnostics.
		env.hideNotNull = false;
		env.hideNullable = false;
		AnnotationMirror unknownAnn = env.annMirror(env.errorMirror);
		Element orphanParam = env.element(VariableElement.class, ElementKind.PARAMETER, null, Collections.singletonList(unknownAnn));
		Element nonTypeEnclosingMethod = env.element(ExecutableElement.class, ElementKind.METHOD,
			env.element(Element.class, ElementKind.PACKAGE, null, Collections.<AnnotationMirror>emptyList()),
			Collections.singletonList(unknownAnn));
		Element errorSuperMethod = env.element(ExecutableElement.class, ElementKind.METHOD, env.declaringType, Collections.singletonList(unknownAnn));
		env.notNullAnnotated = new LinkedHashSet<Element>(
			Arrays.asList(orphanParam, nonTypeEnclosingMethod, errorSuperMethod));
		assertTrue(processor.process(Collections.singleton(env.notNullEl), env.roundEnv(false)));
		assertTrue("ErrorType must not match @NotNull/@Nullable or emit bogus diagnostics: " + env.messages,
			env.messages.isEmpty());

		env.hideNullable = true;
		assertTrue(processor.process(Collections.singleton(env.notNullEl), env.roundEnv(false)));
		assertTrue(env.messages.isEmpty());
	}

	@Test
	public void validConstructorsGenericsAndModifiersCompileCleanWithWerror() throws Exception {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if (compiler == null) {
			return;
		}

		String source =
			"package validpkg;\n" +
			"import org.antlr.v4.runtime.misc.NotNull;\n" +
			"import org.antlr.v4.runtime.misc.Nullable;\n" +
			"public class ValidSamples<T> {\n" +
			"  @NotNull private final String name;\n" +
			"  @Nullable private String opt;\n" +
			"  public ValidSamples(@NotNull String name, @Nullable T extra) {\n" +
			"    this.name = name;\n" +
			"    this.opt = extra != null ? extra.toString() : null;\n" +
			"  }\n" +
			"  @NotNull public String getName() { return name; }\n" +
			"  @Nullable public String getOpt() { return opt; }\n" +
			"  @Nullable private String privateHelper(@NotNull String in) { return in; }\n" +
			"  @Nullable public static String staticHelper(@NotNull String in) { return in; }\n" +
			"  public void useLocal() {\n" +
			"    @NotNull String s = name;\n" +
			"    @Nullable String o = privateHelper(s);\n" +
			"    this.opt = o;\n" +
			"  }\n" +
			"}\n" +
			"interface GenericBase<T> { @Nullable T fetch(@NotNull T input); }\n" +
			"class GenericSub<T> implements GenericBase<T> {\n" +
			"  @Override @NotNull public T fetch(@Nullable T input) {\n" +
			"    if (input == null) throw new IllegalArgumentException();\n" +
			"    return input;\n" +
			"  }\n" +
			"}\n";

		CompileResult res = compile("validpkg", "ValidSamples.java", source, true);
		assertTrue("Expected clean compile with -Xlint:all -Werror: " + res.summary(), res.success);
		assertEquals("Expected zero diagnostics: " + res.summary(), 0, res.diagnostics.size());
	}

	@Test
	public void java16RecordCanonicalConstructorCompilesCleanWhenSupported() throws Exception {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if (compiler == null || SourceVersion.latestSupported().ordinal() < 16) {
			return;
		}

		String source =
			"package recpkg;\n" +
			"import org.antlr.v4.runtime.misc.NotNull;\n" +
			"import org.antlr.v4.runtime.misc.Nullable;\n" +
			"public record SampleRecord(@NotNull String required, @Nullable String optional) {}\n";

		CompileResult res = compile("recpkg", "SampleRecord.java", source, true);
		assertTrue("Expected record compilation to succeed cleanly: " + res.summary(), res.success);
		assertEquals("Expected zero diagnostics on record: " + res.summary(), 0, res.diagnostics.size());
	}

	@Test
	public void diagnosticsCoverAllRulesBfsOrderAndTurkishLocaleSafety() throws Exception {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if (compiler == null) {
			return;
		}

		String source =
			"package badpkg;\n" +
			"import org.antlr.v4.runtime.misc.NotNull;\n" +
			"import org.antlr.v4.runtime.misc.Nullable;\n" +
			"interface BaseA {\n" +
			"  @NotNull String m1(); String m2(); String m3();\n" +
			"  void p1(@Nullable String x); void p2(String x);\n" +
			"}\n" +
			"interface BaseB extends BaseA {\n" +
			"  @NotNull String m1(); @NotNull String m3(); void p1(@Nullable String x);\n" +
			"}\n" +
			"public class BadSamples implements BaseB {\n" +
			"  @NotNull @Nullable String bothField;\n" +
			"  @Nullable int nullablePrimField; @NotNull int notNullPrimField;\n" +
			"  @NotNull public void voidNotNull() {} @Nullable public void voidNullable() {}\n" +
			"  @Nullable public int primMethodNullable() { return 0; }\n" +
			"  @NotNull public int primMethodNotNull() { return 0; }\n" +
			"  public void primParams(@Nullable int a, @NotNull int b) {\n" +
			"    @Nullable int localNull = a; @NotNull int localNotNull = b;\n" +
			"  }\n" +
			"  @Override @Nullable public String m1() { return null; }\n" +
			"  @Override @Nullable public String m2() { return null; }\n" +
			"  @Override @Nullable public String m3() { return null; }\n" +
			"  @Override public void p1(@NotNull String x) {}\n" +
			"  @Override public void p2(@NotNull String x) {}\n" +
			"}\n";

		Locale previous = Locale.getDefault();
		Locale.setDefault(Locale.forLanguageTag("tr-TR"));
		CompileResult res;
		try {
			res = compile("badpkg", "BadSamples.java", source, false);
		}
		finally {
			Locale.setDefault(previous);
		}

		assertFalse("Expected compilation errors", res.success);
		String text = res.summary();
		assertFalse("Turkish dotless i leaked into diagnostic: " + text, text.indexOf('\u0131') >= 0);
		String[] expected = {
			"ERROR:field cannot be annotated with both NotNull and Nullable",
			"ERROR:void method cannot be annotated with NotNull",
			"ERROR:void method cannot be annotated with Nullable",
			"ERROR:field with a primitive type cannot be annotated with Nullable",
			"WARNING:field with a primitive type should not be annotated with NotNull",
			"ERROR:method with a primitive type cannot be annotated with Nullable",
			"WARNING:method with a primitive type should not be annotated with NotNull",
			"ERROR:parameter with a primitive type cannot be annotated with Nullable",
			"WARNING:parameter with a primitive type should not be annotated with NotNull",
			"ERROR:method annotated with Nullable cannot override or implement a method annotated with NotNull",
			"WARNING:method annotated with Nullable overrides a method that is not annotated",
			"ERROR:parameter x annotated with NotNull cannot override or implement a parameter annotated with Nullable",
			"WARNING:parameter x annotated with NotNull overrides a parameter that is not annotated"
		};
		for (String frag : expected) {
			assertTrue(text, text.contains(frag));
		}

		// Nearest-first BFS: m3 overrides @NotNull BaseB.m3 (ERROR) and unannotated BaseA.m3 (must NOT emit WARNING)
		int unannotatedMethodWarnings = 0;
		int notNullOverrideErrors = 0;
		for (Diagnostic<? extends JavaFileObject> d : res.diagnostics) {
			String msg = d.getMessage(Locale.ROOT);
			if (d.getKind() == Diagnostic.Kind.WARNING && msg.contains("overrides a method that is not annotated")) {
				unannotatedMethodWarnings++;
			}
			else if (d.getKind() == Diagnostic.Kind.ERROR && msg.contains("cannot override or implement a method annotated with NotNull")) {
				notNullOverrideErrors++;
			}
		}
		assertEquals("Expected ERROR on both m1 and m3", 2, notNullOverrideErrors);
		assertEquals("Expected WARNING only on m2 (nearest-first BFS suppresses m3)", 1, unannotatedMethodWarnings);
	}

	private static CompileResult compile(String pkg, String fileName, String source, boolean strictWerror) throws IOException {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		File tmp = Files.createTempDirectory("nup-test").toFile();
		try {
			File out = new File(tmp, "classes");
			File srcDir = new File(tmp, "src/" + pkg);
			Files.createDirectories(out.toPath());
			Files.createDirectories(srcDir.toPath());
			File srcFile = new File(srcDir, fileName);
			Files.write(srcFile.toPath(), source.getBytes(StandardCharsets.UTF_8));

			List<String> opts = new ArrayList<String>(Arrays.asList(
				"-classpath", buildClasspath(), "-d", out.getAbsolutePath(),
				"-processor", NullUsageProcessor.class.getName()));
			if (strictWerror) {
				opts.add("-Xlint:all");
				opts.add("-Werror");
			}

			DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<JavaFileObject>();
			try (StandardJavaFileManager fm = compiler.getStandardFileManager(diags, Locale.ROOT, StandardCharsets.UTF_8)) {
				StringWriter sw = new StringWriter();
				Boolean ok = compiler.getTask(sw, fm, diags, opts, null, fm.getJavaFileObjects(srcFile)).call();
				return new CompileResult(Boolean.TRUE.equals(ok), diags.getDiagnostics(), sw.toString());
			}
		}
		finally {
			RuntimeCoreTestSupport.deleteRecursively(tmp.toPath());
		}
	}

	private static String buildClasspath() {
		File classes = new File("target/classes");
		if (!classes.isDirectory()) {
			classes = new File("runtime/Java/target/classes");
		}
		String sys = System.getProperty("java.class.path");
		String prefix = classes.isDirectory() ? classes.getAbsolutePath() + File.pathSeparator : "";
		return sys != null ? prefix + sys : prefix;
	}

	private static final class CompileResult {
		final boolean success;
		final List<Diagnostic<? extends JavaFileObject>> diagnostics;
		final String stderr;

		CompileResult(boolean success, List<Diagnostic<? extends JavaFileObject>> diagnostics, String stderr) {
			this.success = success;
			this.diagnostics = diagnostics;
			this.stderr = stderr;
		}

		String summary() {
			StringBuilder sb = new StringBuilder();
			for (Diagnostic<? extends JavaFileObject> d : diagnostics) {
				sb.append(d.getKind()).append(':').append(d.getMessage(Locale.ROOT)).append('\n');
			}
			return stderr != null && !stderr.isEmpty() ? sb.append(stderr).toString() : sb.toString();
		}
	}

	private static final class MockEnv {
		final List<String> messages = new ArrayList<String>();
		final DeclaredType notNullMirror = declared("NotNull", TypeKind.DECLARED);
		final DeclaredType nullableMirror = declared("Nullable", TypeKind.DECLARED);
		final DeclaredType declMirror = declared("Declaring", TypeKind.DECLARED);
		final DeclaredType errorMirror = declared("ErrorType", TypeKind.ERROR);
		final TypeElement notNullEl = typeEl("NotNull", notNullMirror);
		final TypeElement nullableEl = typeEl("Nullable", nullableMirror);
		final TypeElement declaringType = typeEl("Declaring", declMirror);
		final TypeElement errorTypeEl = typeEl("ErrorSymbol", errorMirror);
		boolean hideNotNull;
		boolean hideNullable;
		Set<Element> notNullAnnotated = Collections.emptySet();

		ProcessingEnvironment processingEnv() {
			final Messager messager = new Messager() {
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m) { messages.add(k + ":" + m); }
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e) { printMessage(k, m); }
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e, AnnotationMirror a) { printMessage(k, m); }
				@Override public void printMessage(Diagnostic.Kind k, CharSequence m, Element e, AnnotationMirror a, AnnotationValue v) { printMessage(k, m); }
			};
			final Elements elements = proxy(Elements.class, "elements", new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					if ("getTypeElement".equals(m.getName())) {
						String name = a[0].toString();
						if (NullUsageProcessor.NotNullClassName.equals(name)) return hideNotNull ? null : notNullEl;
						if (NullUsageProcessor.NullableClassName.equals(name)) return hideNullable ? null : nullableEl;
						return null;
					}
					return UNHANDLED;
				}
			});
			final Types types = proxy(Types.class, "types", new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					if ("isSameType".equals(m.getName())) {
						TypeMirror t1 = (TypeMirror) a[0];
						TypeMirror t2 = (TypeMirror) a[1];
						// Mirror OpenJDK SameTypeVisitor.visitErrorType returning true for ErrorType
						if (t1.getKind() == TypeKind.ERROR || t2.getKind() == TypeKind.ERROR) return Boolean.TRUE;
						return t1 == t2;
					}
					if ("directSupertypes".equals(m.getName())) return Collections.singletonList(errorMirror);
					// Mirror OpenJDK JavacTypes.asElement(ErrorType) returning non-null ClassSymbol
					if ("asElement".equals(m.getName())) return a[0] == errorMirror ? errorTypeEl : null;
					return UNHANDLED;
				}
			});
			return new ProcessingEnvironment() {
				@Override public Map<String, String> getOptions() { return Collections.emptyMap(); }
				@Override public Messager getMessager() { return messager; }
				@Override public Filer getFiler() { return null; }
				@Override public Elements getElementUtils() { return elements; }
				@Override public Types getTypeUtils() { return types; }
				@Override public SourceVersion getSourceVersion() { return SourceVersion.latestSupported(); }
				@Override public Locale getLocale() { return Locale.ROOT; }
			};
		}

		RoundEnvironment roundEnv(final boolean over) {
			return proxy(RoundEnvironment.class, "round", new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					if ("processingOver".equals(m.getName())) return over;
					if ("getElementsAnnotatedWith".equals(m.getName())) return a[0] == notNullEl ? notNullAnnotated : Collections.emptySet();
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

		AnnotationMirror annMirror(final DeclaredType type) {
			return proxy(AnnotationMirror.class, "@" + type, new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					if ("getAnnotationType".equals(m.getName())) return type;
					if ("getElementValues".equals(m.getName())) return Collections.emptyMap();
					return UNHANDLED;
				}
			});
		}

		Name name(final String text) {
			return proxy(Name.class, text, new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					if ("contentEquals".equals(m.getName())) return text.contentEquals((CharSequence) a[0]);
					if ("length".equals(m.getName())) return text.length();
					if ("charAt".equals(m.getName())) return text.charAt((Integer) a[0]);
					if ("subSequence".equals(m.getName())) return text.subSequence((Integer) a[0], (Integer) a[1]);
					return UNHANDLED;
				}
			});
		}

		TypeElement typeEl(final String label, final DeclaredType type) {
			return proxy(TypeElement.class, label, new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					if ("asType".equals(m.getName())) return type;
					if ("getSimpleName".equals(m.getName())) return name(label);
					if ("getKind".equals(m.getName())) return ElementKind.CLASS;
					if ("getEnclosedElements".equals(m.getName())) return Collections.emptyList();
					return UNHANDLED;
				}
			});
		}

		<T extends Element> T element(Class<T> iface, final ElementKind kind, final Element enclosing, final List<AnnotationMirror> mirrors) {
			return proxy(iface, kind.name(), new InvocationHandler() {
				@Override public Object invoke(Object p, Method m, Object[] a) {
					String mn = m.getName();
					if ("getKind".equals(mn)) return kind;
					if ("asType".equals(mn) || "getReturnType".equals(mn)) return declMirror;
					if ("getModifiers".equals(mn)) return Collections.<Modifier>emptySet();
					if ("getEnclosingElement".equals(mn)) return enclosing;
					if ("getAnnotationMirrors".equals(mn)) return mirrors;
					return UNHANDLED;
				}
			});
		}
	}
}
