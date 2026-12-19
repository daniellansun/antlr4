/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.runtime.misc.NotNull;

/**
 * Service provider interface for discovering ANTLR 4 code generation
 * {@link Target} implementations via {@link java.util.ServiceLoader}.
 *
 * <p>External target modules may register implementations under
 * {@code META-INF/services/org.antlr.v4.codegen.TargetProvider} (or via a
 * {@code provides org.antlr.v4.codegen.TargetProvider} directive in
 * {@code module-info.java}) without opening internal packages to reflective
 * {@link Class#forName(String)} lookup.</p>
 *
 * @since 4.13.2.24
 */
public interface TargetProvider {
	/**
	 * Returns the grammar {@code language} option value handled by this
	 * provider (for example, {@code "Java"}).
	 *
	 * @return the non-null target language identifier
	 */
	@NotNull
	String getLanguage();

	/**
	 * Creates a {@link Target} bound to the given {@link CodeGenerator}.
	 *
	 * @param gen the owning code generator
	 * @return the newly instantiated target
	 */
	@NotNull
	Target createTarget(@NotNull CodeGenerator gen);
}
