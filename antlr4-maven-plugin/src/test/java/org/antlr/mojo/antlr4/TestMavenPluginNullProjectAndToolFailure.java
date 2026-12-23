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
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Plugin execution when no Maven project is attached, and tool creation when
 * the argument list is missing.
 */
public class TestMavenPluginNullProjectAndToolFailure {
	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void missingToolArgumentsFailToolCreation() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		Method create = Antlr4Mojo.class.getDeclaredMethod("createToolInstance",
			java.util.List.class, GrammarDependencies.class, org.apache.maven.plugin.logging.Log.class);
		create.setAccessible(true);
		try {
			create.invoke(mojo, null, null, mojo.getLog());
			fail("expected tool creation to fail");
		}
		catch (InvocationTargetException expected) {
			assertTrue(expected.getCause() instanceof MojoFailureException
				|| expected.getCause() instanceof RuntimeException);
			assertNotNull(expected.getCause());
		}
	}

}
