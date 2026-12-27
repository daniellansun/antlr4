/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.chunk;

import org.antlr.v4.codegen.model.decl.StructDecl;

/**
 * Codegen AST node for {@code $ctx} on the enclosing rule.
 * The constructor stores {@code ctx} and {@code label} on {@link RulePropertyRef}.
 * This class does not write source text.
 */
public class ThisRulePropertyRef_ctx extends RulePropertyRef {
    /**
     * Stores the enclosing context and the label supplied for this property.
     *
     * @param ctx context of the action that contains the reference
     * @param label label passed by the action translator for this property
     */
    public ThisRulePropertyRef_ctx(StructDecl ctx, String label) {
        super(ctx, label);
    }
}
