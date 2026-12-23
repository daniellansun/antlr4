/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.mojo.antlr4;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Include-pattern defaults and SHA-256 helpers used by incremental builds.
 */
public class TestMavenPluginIncludesAndChecksums {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void includesDefaultToAllGrammarsAndHonorAnExplicitSet() throws Exception {
		Antlr4Mojo mojo = new Antlr4Mojo();
		assertEquals(Collections.singleton("**/*.g4"), mojo.getIncludesPatterns());

		Set<String> empty = new LinkedHashSet<String>();
		setField(mojo, "includes", empty);
		assertEquals(Collections.singleton("**/*.g4"), mojo.getIncludesPatterns());

		Set<String> custom = new LinkedHashSet<String>();
		custom.add("**/*.g");
		setField(mojo, "includes", custom);
		assertEquals(custom, mojo.getIncludesPatterns());
	}

	@Test
	public void checksumHelpersHashFilesAndStringsConsistently() throws Exception {
		File file = tmp.newFile("sample.g4");
		Files.write(file.toPath(), "grammar T; s:A; A:'a';".getBytes(StandardCharsets.UTF_8));
		String hex = MojoUtils.sha256Hex(file);
		assertEquals(64, hex.length());
		assertEquals(hex, MojoUtils.toHex(MojoUtils.checksum(file)));
		assertEquals(64, MojoUtils.sha256Hex("configuration").length());
		assertTrue(hex.matches("[0-9a-f]+"));
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Field field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}
}
