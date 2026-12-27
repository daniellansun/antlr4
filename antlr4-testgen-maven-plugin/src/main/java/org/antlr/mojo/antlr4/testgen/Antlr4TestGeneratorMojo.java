/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4.testgen;

import org.antlr.v4.testgen.TestGenerator;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

import java.io.File;

/**
 * Maven mojo that generates ANTLR 4 runtime tests from descriptor files during {@code generate-test-sources}.
 */
@Mojo(
	name = "antlr4.testgen",
	defaultPhase = LifecyclePhase.GENERATE_TEST_SOURCES,
	requiresDependencyResolution = ResolutionScope.TEST,
	requiresProject = true)
public class Antlr4TestGeneratorMojo extends AbstractMojo {

	// This project uses UTF-8, but the plugin might be used in another project
	// which is not. Always load templates with UTF-8, but write using the
	// specified encoding.
	/**
	 * Character encoding used when writing generated tests. Templates are always read as UTF-8.
	 */
	@Parameter(property = "project.build.sourceEncoding")
	private String encoding;

	/**
	 * Maven project whose test compile root receives the generated sources.
	 */
	@Parameter(property = "project", readonly = true)
	private MavenProject project;

	/**
	 * Directory of StringTemplate files for the target runtime.
	 */
	@Parameter(property = "runtimeTemplates", required = true)
	private File runtimeTemplates;

	/**
	 * Directory where generated test sources are written.
	 */
	@Parameter(defaultValue = "${project.build.directory}/generated-test-sources/antlr4-tests")
	private File outputDirectory;

	/**
	 * When {@code true}, ask the test generator to keep parse-tree visualization enabled.
	 */
	@Parameter
	private boolean visualize;

	/**
	 * Generates runtime tests and adds {@code outputDirectory} as a test compile source root.
	 *
	 * @throws MojoExecutionException when test generation fails
	 * @throws MojoFailureException when the mojo should fail the build without a stack trace
	 */
	@Override
	public void execute() throws MojoExecutionException, MojoFailureException {
		TestGenerator testGenerator = new MavenTestGenerator(encoding, runtimeTemplates, outputDirectory, visualize);
		testGenerator.execute();

		if (project != null) {
			project.addTestCompileSourceRoot(outputDirectory.getPath());
		}
	}

	private class MavenTestGenerator extends TestGenerator {

		/**
		 * Creates a maven test generator from {@code encoding}, {@code runtimeTemplates}, {@code outputDirectory}, {@code visualize}.
		 *
		 * @param encoding character encoding for generated tests
		 * @param runtimeTemplates directory of runtime test templates
		 * @param outputDirectory directory of generated sources
		 * @param visualize whether generated tests keep parse-tree visualization
		 */
		public MavenTestGenerator(String encoding, File runtimeTemplates, File outputDirectory, boolean visualize) {
			super(encoding, runtimeTemplates, outputDirectory, visualize);
		}

		/**
		 * Reports {@code message} as a warning.
		 *
		 * @param message text to log
		 */
		@Override
		protected void warn(String message) {
			getLog().warn(message);
		}

		/**
		 * Reports {@code message} as an error.
		 *
		 * @param message text to log
		 * @param throwable failure associated with {@code message}
		 */
		@Override
		protected void error(String message, Throwable throwable) {
			getLog().error(message, throwable);
		}

	}
}
