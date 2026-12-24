/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Clean-room in-process harness for end-to-end grammar generation, strict
 * {@code javac} compilation, and isolated execution of generated recognizers
 * and custom driver classes.
 */
final class EndToEndHarnessSupport {

	private EndToEndHarnessSupport() {
	}

	/**
	 * Writes UTF-8 text to {@code dir/fileName}, creating parent directories as needed.
	 *
	 * @param dir      target directory
	 * @param fileName relative file name inside {@code dir}
	 * @param content  UTF-8 file content
	 * @return the created {@link File}
	 * @throws IOException if writing fails
	 */
	static File writeUtf8(File dir, String fileName, String content) throws IOException {
		File target = new File(dir, fileName);
		File parent = target.getParentFile();
		if (parent != null && !parent.exists()) {
			assertTrue("Failed to create directory: " + parent, parent.mkdirs());
		}
		Files.write(target.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return target;
	}

	/**
	 * Runs {@link Tool} with output and library directories pinned to {@code workDir}
	 * and asserts zero errors.
	 *
	 * @param workDir   working directory containing grammar files and receiving outputs
	 * @param extraArgs additional CLI arguments and grammar file names relative to {@code workDir}
	 * @return the collected {@link ErrorQueue} for optional warning inspection
	 */
	static ErrorQueue runTool(File workDir, String... extraArgs) {
		List<String> args = new ArrayList<String>();
		args.add("-o");
		args.add(workDir.getAbsolutePath());
		args.add("-lib");
		args.add(workDir.getAbsolutePath());
		for (String arg : extraArgs) {
			if (arg.endsWith(".g4") && !new File(arg).isAbsolute()) {
				args.add(new File(workDir, arg).getAbsolutePath());
			}
			else {
				args.add(arg);
			}
		}
		Tool tool = new Tool(args.toArray(new String[args.size()]));
		ErrorQueue equeue = new ErrorQueue(tool);
		tool.addListener(equeue);
		tool.processGrammarsOnCommandLine();
		assertTrue(
			"Unexpected ANTLR Tool errors: " + equeue.errors,
			equeue.errors.isEmpty()
		);
		return equeue;
	}

	/**
	 * Compiles every {@code .java} file under {@code workDir} with strict
	 * {@code -Xlint:all -Xlint:-serial -Xlint:-options -Werror} diagnostics.
	 *
	 * @param workDir   directory containing generated and custom Java sources
	 * @param classpath parent test classpath
	 * @throws IOException if file-manager operations fail
	 */
	static void compileAllStrict(File workDir, String classpath) throws IOException {
		List<File> sources = new ArrayList<File>();
		collectJavaFiles(workDir, sources);
		Collections.sort(sources, new Comparator<File>() {
			@Override
			public int compare(File a, File b) {
				return a.getAbsolutePath().compareTo(b.getAbsolutePath());
			}
		});
		assertTrue("No Java source files found in " + workDir, !sources.isEmpty());

		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull("JDK JavaCompiler is required to run end-to-end tests", compiler);
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		StandardJavaFileManager fileManager =
			compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8);
		try {
			Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromFiles(sources);
			List<String> options = Arrays.asList(
				"-g",
				"-proc:none",
				"-Xlint:all",
				"-Xlint:-serial",
				"-Xlint:-options",
				"-Werror",
				"-d", workDir.getAbsolutePath(),
				"-cp", workDir.getAbsolutePath() + File.pathSeparator + classpath
			);
			Boolean ok = compiler.getTask(null, fileManager, diagnostics, options, null, units).call();
			if (!Boolean.TRUE.equals(ok)) {
				StringBuilder msg = new StringBuilder("Strict javac compilation failed:\n");
				for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
					msg.append(d).append('\n');
				}
				throw new AssertionError(msg.toString());
			}
		}
		finally {
			fileManager.close();
		}
	}

	/**
	 * Loads {@code driverClassName} from an isolated {@link URLClassLoader} rooted at
	 * {@code workDir} and invokes {@code public static String run(String input)}.
	 *
	 * @param workDir         directory containing compiled {@code .class} files
	 * @param driverClassName binary name of the driver class
	 * @param input           test input string passed to {@code run(String)}
	 * @return string result returned by {@code run(String)}
	 * @throws Exception if reflection or driver execution throws
	 */
	static String runDriver(File workDir, String driverClassName, String input) throws Exception {
		URL[] urls = new URL[] { workDir.toURI().toURL() };
		URLClassLoader loader = new URLClassLoader(urls, EndToEndHarnessSupport.class.getClassLoader());
		try {
			Class<?> driver = Class.forName(driverClassName, true, loader);
			Method run = driver.getMethod("run", String.class);
			return (String) run.invoke(null, input);
		}
		catch (InvocationTargetException ite) {
			Throwable cause = ite.getCause();
			if (cause instanceof Exception) {
				throw (Exception) cause;
			}
			if (cause instanceof Error) {
				throw (Error) cause;
			}
			throw new RuntimeException(cause);
		}
		finally {
			loader.close();
		}
	}

	private static void collectJavaFiles(File dir, List<File> out) {
		File[] entries = dir.listFiles();
		if (entries == null) {
			return;
		}
		for (File entry : entries) {
			if (entry.isDirectory()) {
				collectJavaFiles(entry, out);
			}
			else if (entry.getName().endsWith(".java")) {
				out.add(entry);
			}
		}
	}
}
