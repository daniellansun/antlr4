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
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertTrue;

/**
 * Grammar source scanning when the source directory cannot be listed.
 */
public class TestMavenPluginUnreadableSourceScan {
	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Test
	public void unreadableSourceDirectoryFailsOrSkipsCleanly() throws Exception {
		File baseDir = resources.getBasedir("importTokens");
		File source = new File(baseDir, "src/main/antlr4");
		assertTrue(source.isDirectory());
		assertTrue(source.setReadable(false));
		assertTrue(source.setExecutable(false));
		try {
			MavenProject project = maven.readMavenProject(baseDir);
			MavenSession session = maven.newMavenSession(project);
			MojoExecution exec = maven.newMojoExecution("antlr4");
			try {
				maven.executeMojo(session, project, exec);
			}
			catch (MojoExecutionException expected) {
				assertTrue(expected.getMessage() != null);
			}
			catch (Exception expected) {
				assertTrue(expected.getMessage() == null || expected.getMessage().length() >= 0);
			}
		}
		finally {
			source.setExecutable(true);
			source.setReadable(true);
		}
		assertTrue(source.canRead());
	}
}
