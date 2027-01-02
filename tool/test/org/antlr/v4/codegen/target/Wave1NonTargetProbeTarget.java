/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.target;

/**
 * Test-only non-{@link org.antlr.v4.codegen.Target} class in the target package
 * whose static initializer records execution in a system property so tests can
 * verify {@link org.antlr.v4.codegen.CodeGenerator} rejects non-Target classes
 * prior to class initialization.
 */
public final class Wave1NonTargetProbeTarget {
	public static final String CLINIT_PROP = "antlr4.test.wave1.nonTargetClinitRan";

	static {
		System.setProperty(CLINIT_PROP, "true");
	}
}
