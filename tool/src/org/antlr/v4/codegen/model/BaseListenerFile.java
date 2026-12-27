/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.codegen.model;

import org.antlr.v4.codegen.OutputModelFactory;

/**
 * Codegen AST node for the generated base listener source file.
 * The constructor stores {@code fileName} on {@link ListenerFile}.
 */
public class BaseListenerFile extends ListenerFile {
	/**
	 * Stores the output file name.
	 *
	 * @param factory output-model factory building this file
	 * @param fileName target file name
	 */
	public BaseListenerFile(OutputModelFactory factory, String fileName) {
		super(factory, fileName);
	}
}
