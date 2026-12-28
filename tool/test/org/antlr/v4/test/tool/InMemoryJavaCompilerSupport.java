/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.tool.MemoryToolFileSystem;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Clean-room, zero-disk {@link JavaCompiler} bridge for compiling generated
 * Java sources directly from {@link MemoryToolFileSystem} into in-memory
 * bytecode and executing them in an isolated {@link ClassLoader}.
 *
 * <p>Portable across OpenJDK 8, 17, and 25 with {@code -proc:none} and
 * {@code 0} {@code --add-opens}: overrides JDK 8 {@code isSameFile} and
 * JDK 9+ {@code contains(Location, FileObject)} (deliberately without
 * {@code @Override} for Java 8 compilation), reuses a thread-confined
 * read-only base {@link StandardJavaFileManager} with no-op {@code close()},
 * and intercepts {@code -d}/{@code -cp}/{@code -classpath} in
 * {@code handleOption} so shared base locations are never mutated.</p>
 */
public final class InMemoryJavaCompilerSupport {

	private static final ThreadLocal<StandardJavaFileManager> BASE_FILE_MANAGER =
		new ThreadLocal<StandardJavaFileManager>();

	private InMemoryJavaCompilerSupport() {
	}

	/** Captures stdout and stderr produced by an in-process {@code main(String[])} invocation. */
	public static final class CapturedOutput {
		public final String stdout;
		public final String stderr;

		CapturedOutput(String stdout, String stderr) {
			this.stdout = stdout;
			this.stderr = stderr;
		}
	}

	/** Zero-copy in-memory Java source unit backed directly by a {@link String}. */
	static final class MemoryJavaSourceObject extends SimpleJavaFileObject {
		private final String binaryName;
		private final String sourceCode;

		MemoryJavaSourceObject(String binaryName, String sourceCode) {
			super(URI.create("mem:///" + binaryName.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
			this.binaryName = binaryName;
			this.sourceCode = sourceCode;
		}

		String getBinaryName() {
			return binaryName;
		}

		@Override
		public CharSequence getCharContent(boolean ignoreEncodingErrors) {
			return sourceCode;
		}
	}

	/** In-memory compiled {@code .class} file object backed by an unsynchronized {@link ByteArrayOutputStream}. */
	static final class MemoryClassFileObject extends SimpleJavaFileObject {
		private final String binaryName;
		private final ByteArrayOutputStream bytes = new ByteArrayOutputStream(4096);
		private byte[] materialized;

		MemoryClassFileObject(String binaryName) {
			super(URI.create("mem:///" + binaryName.replace('.', '/') + Kind.CLASS.extension), Kind.CLASS);
			this.binaryName = binaryName;
		}

		MemoryClassFileObject(String binaryName, byte[] existingBytes) {
			super(URI.create("mem:///" + binaryName.replace('.', '/') + Kind.CLASS.extension), Kind.CLASS);
			this.binaryName = binaryName;
			this.materialized = existingBytes;
		}

		String getBinaryName() {
			return binaryName;
		}

		byte[] getBytes() {
			if (materialized == null) {
				materialized = bytes.toByteArray();
			}
			return materialized;
		}

		@Override
		public OutputStream openOutputStream() {
			materialized = null;
			bytes.reset();
			return bytes;
		}

		@Override
		public InputStream openInputStream() {
			return new ByteArrayInputStream(getBytes());
		}
	}

	/**
	 * Cross-JDK forwarding file manager storing compiled classes in RAM while
	 * keeping the thread-confined base {@link StandardJavaFileManager} strictly
	 * read-only and unclosed.
	 */
	static final class MemoryJavaFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
		private final Map<String, MemoryClassFileObject> classes;

		MemoryJavaFileManager(StandardJavaFileManager base, Map<String, MemoryClassFileObject> classes) {
			super(base);
			this.classes = classes;
		}

		@Override
		public boolean hasLocation(Location location) {
			return location == StandardLocation.CLASS_OUTPUT || super.hasLocation(location);
		}

		@Override
		public boolean handleOption(String current, Iterator<String> remaining) {
			// Prevent per-compilation -d / -cp / -classpath / --class-path from mutating the shared thread-confined base manager.
			if ("-d".equals(current) || "-cp".equals(current)
				|| "-classpath".equals(current) || "--class-path".equals(current)) {
				if (remaining.hasNext()) {
					remaining.next();
				}
				return true;
			}
			if (current.startsWith("--class-path=")) {
				return true;
			}
			return super.handleOption(current, remaining);
		}

		@Override
		public JavaFileObject getJavaFileForOutput(Location location, String className,
												   JavaFileObject.Kind kind, FileObject sibling) {
			MemoryClassFileObject obj = new MemoryClassFileObject(className);
			classes.put(className, obj);
			return obj;
		}

		@Override
		public JavaFileObject getJavaFileForInput(Location location, String className,
												  JavaFileObject.Kind kind) throws IOException {
			if (kind == JavaFileObject.Kind.CLASS
				&& (location == StandardLocation.CLASS_OUTPUT || location == StandardLocation.CLASS_PATH)) {
				MemoryClassFileObject obj = classes.get(className);
				if (obj != null) {
					return obj;
				}
			}
			return super.getJavaFileForInput(location, className, kind);
		}

		@Override
		public Iterable<JavaFileObject> list(Location location, String packageName,
											 Set<JavaFileObject.Kind> kinds, boolean recurse) throws IOException {
			List<JavaFileObject> result = new ArrayList<JavaFileObject>();
			if (kinds.contains(JavaFileObject.Kind.CLASS)
				&& (location == StandardLocation.CLASS_OUTPUT || location == StandardLocation.CLASS_PATH)) {
				String prefix = packageName.isEmpty() ? "" : packageName + ".";
				for (Map.Entry<String, MemoryClassFileObject> entry : classes.entrySet()) {
					String name = entry.getKey();
					if (matchesPackage(name, prefix, recurse)) {
						result.add(entry.getValue());
					}
				}
			}
			if (location != StandardLocation.CLASS_OUTPUT) {
				for (JavaFileObject fo : super.list(location, packageName, kinds, recurse)) {
					result.add(fo);
				}
			}
			return result;
		}

		@Override
		public String inferBinaryName(Location location, JavaFileObject file) {
			if (file instanceof MemoryClassFileObject) {
				return ((MemoryClassFileObject) file).getBinaryName();
			}
			if (file instanceof MemoryJavaSourceObject) {
				return ((MemoryJavaSourceObject) file).getBinaryName();
			}
			return super.inferBinaryName(location, file);
		}

		@Override
		public boolean isSameFile(FileObject a, FileObject b) {
			if (a instanceof MemoryClassFileObject || b instanceof MemoryClassFileObject
				|| a instanceof MemoryJavaSourceObject || b instanceof MemoryJavaSourceObject) {
				return a.toUri().equals(b.toUri());
			}
			return super.isSameFile(a, b);
		}

		/**
		 * Overrides JDK 9+ {@code ForwardingJavaFileManager.contains(Location, FileObject)}
		 * deliberately without {@code @Override} so this class compiles cleanly on JDK 8
		 * while preventing JDK 17/25 {@code JavacFileManager.contains} from invoking
		 * {@code asPath(fo)} on in-memory {@link SimpleJavaFileObject} instances.
		 */
		public boolean contains(Location location, FileObject fo) throws IOException {
			if (fo instanceof MemoryClassFileObject) {
				return (location == StandardLocation.CLASS_OUTPUT || location == StandardLocation.CLASS_PATH)
					&& classes.containsKey(((MemoryClassFileObject) fo).getBinaryName());
			}
			if (fo instanceof MemoryJavaSourceObject) {
				return location == StandardLocation.SOURCE_PATH;
			}
			return false;
		}

		@Override
		public void close() {
			// No-op: never close the thread-confined reusable base StandardJavaFileManager.
		}

		private static boolean matchesPackage(String binaryName, String prefix, boolean recurse) {
			if (!binaryName.startsWith(prefix)) {
				return false;
			}
			if (recurse) {
				return true;
			}
			return binaryName.indexOf('.', prefix.length()) < 0;
		}
	}

	/** Isolated in-memory {@link ClassLoader} defining classes directly from {@code byte[]}. */
	public static final class MemoryClassLoader extends ClassLoader {
		private final Map<String, byte[]> classBytes;

		public MemoryClassLoader(Map<String, byte[]> classBytes, ClassLoader parent) {
			super(parent);
			this.classBytes = classBytes;
		}

		@Override
		protected Class<?> findClass(String name) throws ClassNotFoundException {
			byte[] bytes = classBytes.get(name);
			if (bytes == null) {
				throw new ClassNotFoundException(name);
			}
			return defineClass(name, bytes, 0, bytes.length);
		}
	}

	/**
	 * Compiles all {@code .java} files listed in {@code sourcePaths} directly
	 * from {@code fs} into {@code classStore} (preserving previously compiled
	 * classes in {@code classStore} for multi-pass compilation).
	 */
	public static boolean compile(MemoryToolFileSystem fs,
								  List<String> sourcePaths,
								  Map<String, byte[]> classStore,
								  List<String> options,
								  List<String> diagnosticOut) throws IOException {
		Map<String, String> sources = new LinkedHashMap<String, String>();
		for (int i = 0; i < sourcePaths.size(); i++) {
			String path = sourcePaths.get(i);
			sources.put(pathToBinaryName(path), fs.readText(path));
		}
		return compileSources(sources, classStore, options, diagnosticOut);
	}

	/**
	 * Compiles {@code sourcesByBinaryName} into {@code classStore} using the
	 * system {@link JavaCompiler} with {@code -proc:none} and zero host disk I/O.
	 */
	public static boolean compileSources(Map<String, String> sourcesByBinaryName,
										 Map<String, byte[]> classStore,
										 List<String> options,
										 List<String> diagnosticOut) {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if (compiler == null) {
			throw new IllegalStateException("JDK JavaCompiler is required for in-memory compilation");
		}
		StandardJavaFileManager base = getBaseFileManager(compiler);
		Map<String, MemoryClassFileObject> activeClasses = new LinkedHashMap<String, MemoryClassFileObject>();
		for (Map.Entry<String, byte[]> entry : classStore.entrySet()) {
			activeClasses.put(entry.getKey(), new MemoryClassFileObject(entry.getKey(), entry.getValue()));
		}
		List<JavaFileObject> units = new ArrayList<JavaFileObject>(sourcesByBinaryName.size());
		for (Map.Entry<String, String> entry : sourcesByBinaryName.entrySet()) {
			units.add(new MemoryJavaSourceObject(entry.getKey(), entry.getValue()));
		}
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		MemoryJavaFileManager fm = new MemoryJavaFileManager(base, activeClasses);
		List<String> effectiveOptions = new ArrayList<String>(options.size() + 1);
		if (!options.contains("-proc:none")) {
			effectiveOptions.add("-proc:none");
		}
		for (int i = 0; i < options.size(); i++) {
			String opt = options.get(i);
			if ("-d".equals(opt) && i + 1 < options.size()) {
				i++;
				continue;
			}
			effectiveOptions.add(opt);
		}
		Boolean ok = compiler.getTask(null, fm, diagnostics, effectiveOptions, null, units).call();
		if (diagnosticOut != null) {
			for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
				diagnosticOut.add(d.toString());
			}
		}
		if (Boolean.TRUE.equals(ok)) {
			for (Map.Entry<String, MemoryClassFileObject> entry : activeClasses.entrySet()) {
				classStore.put(entry.getKey(), entry.getValue().getBytes());
			}
			return true;
		}
		return false;
	}

	/** Creates an isolated {@link MemoryClassLoader} backed by {@code classStore}. */
	public static MemoryClassLoader newClassLoader(Map<String, byte[]> classStore, ClassLoader parent) {
		return new MemoryClassLoader(Collections.unmodifiableMap(new LinkedHashMap<String, byte[]>(classStore)), parent);
	}

	/**
	 * Invokes {@code className.main(args)} in-process, capturing UTF-8 stdout
	 * and stderr without spawning threads.
	 *
	 * <p><strong>Concurrency restriction:</strong> temporarily reassigns JVM-global
	 * {@link System#out} and {@link System#err}; callers MUST invoke this method
	 * strictly single-threaded (never concurrently across test threads).</p>
	 */
	public static CapturedOutput runMainCaptured(ClassLoader loader, String className, String[] args)
			throws Exception {
		Method mainMethod = loader.loadClass(className).getDeclaredMethod("main", String[].class);
		ByteArrayOutputStream outBuf = new ByteArrayOutputStream(1024);
		ByteArrayOutputStream errBuf = new ByteArrayOutputStream(256);
		PrintStream origOut = System.out;
		PrintStream origErr = System.err;
		PrintStream capOut = new PrintStream(outBuf, false, "UTF-8");
		PrintStream capErr = new PrintStream(errBuf, false, "UTF-8");
		System.setOut(capOut);
		System.setErr(capErr);
		try {
			mainMethod.invoke(null, (Object) args);
			capOut.flush();
			capErr.flush();
		}
		finally {
			System.setErr(origErr);
			System.setOut(origOut);
		}
		return new CapturedOutput(
			new String(outBuf.toByteArray(), StandardCharsets.UTF_8),
			new String(errBuf.toByteArray(), StandardCharsets.UTF_8));
	}

	private static StandardJavaFileManager getBaseFileManager(JavaCompiler compiler) {
		StandardJavaFileManager base = BASE_FILE_MANAGER.get();
		if (base == null) {
			base = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8);
			BASE_FILE_MANAGER.set(base);
		}
		return base;
	}

	private static String pathToBinaryName(String virtualPath) {
		String p = virtualPath.replace('\\', '/');
		while (p.startsWith("/")) {
			p = p.substring(1);
		}
		if (p.endsWith(".java")) {
			p = p.substring(0, p.length() - 5);
		}
		return p.replace('/', '.');
	}
}
