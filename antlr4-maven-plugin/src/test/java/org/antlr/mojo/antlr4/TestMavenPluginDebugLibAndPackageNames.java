/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.project.MavenProject;
import org.codehaus.plexus.util.xml.Xpp3Dom;
import org.junit.Rule;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Maven plugin configuration paths for missing import libraries, debug
 * includes/excludes, and package-name conversion.
 */
public class TestMavenPluginDebugLibAndPackageNames {
	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Test
	public void missingLibDirectoryYieldsNoImportFiles() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		java.lang.reflect.Field lib = Antlr4Mojo.class.getDeclaredField("libDirectory");
		lib.setAccessible(true);
		lib.set(mojo, new File("/no/such/antlr/imports"));
		java.lang.reflect.Method getImportFiles = Antlr4Mojo.class.getDeclaredMethod("getImportFiles", File.class);
		getImportFiles.setAccessible(true);
		@SuppressWarnings("unchecked")
		java.util.Set<File> imports = (java.util.Set<File>) getImportFiles.invoke(mojo, new File("."));
		assertTrue(imports.isEmpty());
	}

	@Test
	public void includesAndExcludesAreAcceptedByTheMojo() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		MavenProject project = maven.readMavenProject(baseDir);
		MavenSession session = maven.newMavenSession(project);
		Xpp3Dom includes = new Xpp3Dom("includes");
		includes.addChild(TestMavenRuntime.newParameter("include", "**/*.g4"));
		Xpp3Dom excludes = new Xpp3Dom("excludes");
		excludes.addChild(TestMavenRuntime.newParameter("exclude", "**/Skip.g4"));
		MojoExecution exec = maven.newMojoExecution("antlr4", includes, excludes);
		maven.executeMojo(session, project, exec);
		File generated = new File(baseDir, "target/generated-sources/antlr4/test/SimpleParser.java");
		assertTrue(generated.isFile());
	}

	@Test
	public void packageNameConversionRejectsParentTraversalAndDropsEmptySegments() throws Exception {
		Method method = Antlr4Mojo.class.getDeclaredMethod("getPackageName", String.class);
		method.setAccessible(true);
		assertEquals("org.example", method.invoke(null, "org/example"));
		assertEquals("org.example", method.invoke(null, "/org//example/"));
		try {
			method.invoke(null, "org/../example");
			fail();
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof UnsupportedOperationException);
			assertTrue(expected.getCause().getMessage().contains(".."));
		}
	}

	@Test
	public void includesAndExcludesCanBeSetOnAFreshMojo() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		Set<String> includes = new LinkedHashSet<String>();
		includes.add("**/*.g4");
		java.lang.reflect.Field includesField = Antlr4Mojo.class.getDeclaredField("includes");
		includesField.setAccessible(true);
		includesField.set(mojo, includes);
		assertEquals(includes, mojo.getIncludesPatterns());
		assertFalse(mojo.getIncludesPatterns().isEmpty());
		assertEquals(Collections.singleton("**/*.g4"), includes);
	}
}
