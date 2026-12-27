/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.decl.StructDecl;

/**
 * Package-private {@link ActionText} specialization representing a synthetic
 * left-recursive or rule-postamble template snippet constructed directly for
 * {@link DirectJavaCodeEmitter} without instantiating StringTemplate 4
 * {@link org.stringtemplate.v4.ST} objects.
 *
 * <p>{@link JavaOutputModelOptimizer} treats instances of this class
 * identically to {@link org.antlr.v4.codegen.model.chunk.ActionTemplate} so
 * optimizer decisions remain 100% byte-identical to the ST4 path.</p>
 */
final class DirectJavaTemplateText extends ActionText {
	/**
	 * Stores the synthetic template text as literal action text.
	 *
	 * @param ctx context that scopes the snippet
	 * @param text synthetic source text
	 */
	DirectJavaTemplateText(StructDecl ctx, String text) {
		super(ctx, text);
	}
}
