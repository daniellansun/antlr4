/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.target;

import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.codegen.TargetProvider;
import org.antlr.v4.runtime.misc.NotNull;

/**
 * Built-in {@link TargetProvider} for the default {@code Java} code
 * generation target.
 *
 * @since 4.13.2.24
 */
public class JavaTargetProvider implements TargetProvider {
	@NotNull
	@Override
	public String getLanguage() {
		return CodeGenerator.DEFAULT_LANGUAGE;
	}

	@NotNull
	@Override
	public Target createTarget(@NotNull CodeGenerator gen) {
		return new JavaTarget(gen);
	}
}
