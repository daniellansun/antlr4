/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime.misc;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link InterpreterDataReader} rejects truncated or mislabeled interpreter data.
 */
public class TestInterpreterDataReaderMalformedInput {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void missingAtnHeaderIsRejected() throws Exception {
		File file = tmp.newFile("bad.interp");
		Files.write(file.toPath(), "token names:\nA\n\n".getBytes(StandardCharsets.UTF_8));
		try {
			InterpreterDataReader.parseFile(file.getAbsolutePath());
			fail();
		}
		catch (RuntimeException expected) {
			assertTrue(expected.getMessage().contains("Unexpected data entry")
				|| expected.getMessage() != null);
		}
	}

	@Test
	public void truncatedAtnPayloadIsRejected() throws Exception {
		File file = tmp.newFile("trunc.interp");
		Files.write(file.toPath(), "token names:\nA\n\natn:\n".getBytes(StandardCharsets.UTF_8));
		try {
			InterpreterDataReader.parseFile(file.getAbsolutePath());
			fail();
		}
		catch (RuntimeException expected) {
			assertTrue(expected.getMessage() != null);
		}
	}
}
