/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.ExceptionClause;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.SrcOp;
import org.antlr.v4.codegen.model.decl.Decl;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * ST4-free abstraction for emitting child model elements from single-author
 * Java codegen emitters ({@link DirectJavaRuleEmitter},
 * {@link DirectJavaOuterAltEmitter}, {@link DirectJavaChoiceEmitter}).
 *
 * <p>Cold {@link DirectJavaCodeEmitter} passes {@code null} and dispatches
 * statically with zero StringTemplate or {@code JavaChildEmitter} classloading;
 * the cold ST4 fallback path extends this class in {@link St4JavaFragmentBridge}
 * to splice already-walked child {@code ST} instances directly into
 * {@code Java.stg} fragments so custom {@code Target} overrides, extensions,
 * and {@code STViz} remain 100% functional.</p>
 */
abstract class JavaChildEmitter {
	JavaChildEmitter() {
	}

	abstract void emitNamedAction(DirectJavaWriter w, Map<String, Action> namedActions, String key) throws IOException;

	abstract void emitDecls(DirectJavaWriter w, String attrName, Collection<? extends Decl> decls,
							String sep, boolean leadingSep) throws IOException;

	abstract void emitOpList(DirectJavaWriter w, String attrName, List<? extends SrcOp> ops,
							 boolean separateWithNewline) throws IOException;

	abstract void emitOpAt(DirectJavaWriter w, String attrName, List<? extends SrcOp> ops, int index)
		throws IOException;

	abstract void emitSingleOp(DirectJavaWriter w, String attrName, SrcOp op) throws IOException;

	abstract void emitExceptions(DirectJavaWriter w, List<ExceptionClause> exceptions) throws IOException;

	abstract void emitFinallyAction(DirectJavaWriter w, Action finallyAction) throws IOException;

	abstract void emitOutlinedHelpers(DirectJavaWriter w, RuleFunction rf, boolean trailingNewline) throws IOException;

	abstract void emitCompactCases(DirectJavaWriter w, String[] ttypes) throws IOException;
}
