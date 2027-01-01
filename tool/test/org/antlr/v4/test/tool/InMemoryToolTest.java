/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

/**
 * Abstract {@link BaseTest} subclass opting into the zero-disk in-memory
 * {@link org.antlr.v4.tool.OverlayToolFileSystem} and {@code JavaCompiler}
 * execution pipeline.
 *
 * <p>Suites that rely on physical temp-directory files or out-of-process tool
 * layouts should continue extending {@link BaseTest} directly, where
 * {@link BaseTest#useInMemoryPipeline()} defaults to {@code false}.</p>
 */
public abstract class InMemoryToolTest extends BaseTest {

	@Override
	protected boolean useInMemoryPipeline() {
		return true;
	}
}
