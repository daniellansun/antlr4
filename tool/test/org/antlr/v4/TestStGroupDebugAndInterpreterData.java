/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4;

import org.antlr.v4.tool.Grammar;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.STGroup;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link StGroupDebugState} / {@link Tool#isStGroupDebugActive()}
 * ({@code C5.2}) and {@link InterpreterDataGenerator#write(Tool, Grammar)}
 * multi-chunk streaming parity ({@code C6}).
 */
public class TestStGroupDebugAndInterpreterData {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testCliAndProgrammaticStGroupDebugParity() throws Exception {
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			STGroup.trackCreationEvents = false;
			STGroup.verbose = false;

			// 1. Programmatic Tool reflects both Tool inspector flags and STGroup static flags
			Tool tool = new Tool();
			assertFalse(tool.isStGroupDebugActive());

			tool.launch_ST_inspector = true;
			assertTrue(tool.isStGroupDebugActive());
			tool.launch_ST_inspector = false;

			tool.ST_inspector_wait_for_close = true;
			assertTrue(tool.isStGroupDebugActive());
			tool.ST_inspector_wait_for_close = false;

			STGroup.verbose = true;
			assertTrue(tool.isStGroupDebugActive());
			STGroup.verbose = false;

			STGroup.trackCreationEvents = true;
			assertTrue(tool.isStGroupDebugActive());
			STGroup.trackCreationEvents = false;

			Tool dbgTool = new Tool(new String[]{"-XdbgST"});
			assertTrue(dbgTool.launch_ST_inspector);
			assertTrue(STGroup.trackCreationEvents);
			assertTrue(dbgTool.isStGroupDebugActive());

			// 2. CLI-marked Tool (Tool.main specification) checks solely Tool inspector flags without loading STGroup
			STGroup.verbose = true;
			Tool cliTool = new Tool();
			java.lang.reflect.Field cliMainField = Tool.class.getDeclaredField("cliMain");
			cliMainField.setAccessible(true);
			cliMainField.setBoolean(cliTool, true);
			assertFalse("CLI main tool must rely solely on Tool inspector flags", cliTool.isStGroupDebugActive());
			cliTool.launch_ST_inspector = true;
			assertTrue("CLI main tool must still honor -XdbgST", cliTool.isStGroupDebugActive());
			cliTool.launch_ST_inspector = false;
			cliTool.ST_inspector_wait_for_close = true;
			assertTrue("CLI main tool must still honor -XdbgSTWait", cliTool.isStGroupDebugActive());
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}
	}

	@Test
	public void testInterpreterDataChunkedWriteMatchesGenerateByteForByte() throws Exception {
		File javaG4 = new File("tool/test/org/antlr/v4/test/tool/Java.g4");
		if (!javaG4.isFile()) {
			javaG4 = new File("test/org/antlr/v4/test/tool/Java.g4");
		}
		assertTrue("Java.g4 test grammar must exist", javaG4.isFile());

		File outDir = tmp.newFolder("interp_out");
		Tool tool = new Tool(new String[]{"-Xexact-output-dir", "-o", outDir.getAbsolutePath()});
		Grammar g = tool.loadGrammar(javaG4.getAbsolutePath());
		String expected = Tool.generateInterpreterData(g);
		assertTrue("Java.g4 .interp must span multiple 8192-char write chunks", expected.length() > 16384);

		InterpreterDataGenerator.write(tool, g);
		File written = new File(outDir, g.name + ".interp");
		assertTrue(written.isFile());
		String actual = new String(Files.readAllBytes(written.toPath()), StandardCharsets.UTF_8);
		assertEquals("Chunked InterpreterDataGenerator.write must match Tool.generateInterpreterData byte-for-byte",
			expected, actual);
	}
}
