/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.target;

import org.antlr.v4.codegen.CodeGenerator;

/**
 * Test-only {@link JavaTarget} subclass whose constructor throws a
 * {@link LinkageError} to verify {@link CodeGenerator} converts target linkage
 * failures into a {@code CANNOT_CREATE_TARGET_GENERATOR} tool diagnostic.
 */
public class Wave1LinkageErrTarget extends JavaTarget {
	public Wave1LinkageErrTarget(CodeGenerator gen) {
		super(gen);
		throw new NoClassDefFoundError("simulated missing target dependency");
	}
}
