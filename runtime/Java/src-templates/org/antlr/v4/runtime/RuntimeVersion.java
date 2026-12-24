/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Build-generated compile-time version constant populated from Maven
 * {@code project.version} via {@code templating-maven-plugin}.
 *
 * <p>Referenced by {@link RuntimeMetaData#VERSION} so that {@code VERSION}
 * remains a JLS &sect;4.12.4 compile-time constant ({@code ConstantValue})
 * without hardcoding version strings in tracked Java source files.</p>
 */
final class RuntimeVersion {
	@NotNull
	static final String VERSION = "${project.version}";

	private RuntimeVersion() {
	}
}
