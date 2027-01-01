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
	public void testDirectMainStackAndProgrammaticStGroupDebugParity() {
		// 1. Exact 2-frame stack validation
		StackTraceElement frame0 = new StackTraceElement(
			StGroupDebugState.class.getName(), "tryClaimDirectCliMain", "StGroupDebugState.java", 30);
		StackTraceElement mainFrame = new StackTraceElement(
			Tool.class.getName(), "main", "Tool.java", 315);
		StackTraceElement junitFrame = new StackTraceElement(
			getClass().getName(), "testDirectMainStackAndProgrammaticStGroupDebugParity", "Test.java", 40);
		StackTraceElement otherClassFrame = new StackTraceElement(
			"com.example.Launcher", "main", "Launcher.java", 10);
		StackTraceElement otherMethodFrame = new StackTraceElement(
			Tool.class.getName(), "process", "Tool.java", 500);

		assertTrue(StGroupDebugState.isDirectMainStack(new StackTraceElement[]{frame0, mainFrame}));
		assertFalse(StGroupDebugState.isDirectMainStack(new StackTraceElement[]{frame0, mainFrame, junitFrame}));
		assertFalse(StGroupDebugState.isDirectMainStack(new StackTraceElement[]{frame0, otherClassFrame}));
		assertFalse(StGroupDebugState.isDirectMainStack(new StackTraceElement[]{frame0, otherMethodFrame}));
		assertFalse(StGroupDebugState.isDirectMainStack(new StackTraceElement[]{frame0}));
		assertFalse(StGroupDebugState.isDirectMainStack(null));

		// 2. Programmatic Tool never claims CLI main and always reflects STGroup flags
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			STGroup.trackCreationEvents = false;
			STGroup.verbose = false;

			Tool tool = new Tool();
			assertFalse(StGroupDebugState.tryClaimDirectCliMain(null));
			assertFalse(StGroupDebugState.tryClaimDirectCliMain(tool));
			assertFalse(tool.isStGroupDebugActive());

			tool.launch_ST_inspector = true;
			assertFalse(StGroupDebugState.tryClaimDirectCliMain(tool));
			assertTrue(tool.isStGroupDebugActive());
			tool.launch_ST_inspector = false;

			tool.ST_inspector_wait_for_close = true;
			assertFalse(StGroupDebugState.tryClaimDirectCliMain(tool));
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
