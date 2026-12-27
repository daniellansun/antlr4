/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.SrcOp;

/** Base output model node for generated local or context variable declarations. */
public class Decl extends SrcOp {
	/**
	 * Target name of the declaration.
	 */
	public String name;
	/**
	 * Full declaration text copied from a grammar action, or {@code null}
	 * when the declaration is synthesized from a label.
	 */
	public String decl; 	// whole thing if copied from action
	/**
	 * {@code true} when this declaration is a local variable rather than a
	 * field of a rule-context structure.
	 */
	public boolean isLocal; // if local var (not in RuleContext struct)
	/**
	 * Context structure that contains this declaration. Set by
	 * {@link StructDecl#addDecl(Decl)}.
	 */
	public StructDecl ctx;  // which context contains us? set by addDecl

	/**
	 * Stores {@code name} and the full declaration text.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name target name of the declaration
	 * @param decl full declaration text copied from a grammar action
	 */
	public Decl(OutputModelFactory factory, String name, String decl) {
		this(factory, name);
		this.decl = decl;
	}

	/**
	 * Stores {@code name} and leaves {@link #decl} unset.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name target name of the declaration
	 */
	public Decl(OutputModelFactory factory, String name) {
		super(factory);
		this.name = name;
	}

	/**
	 * Returns a hash code derived from {@link #name}.
	 *
	 * @return hash code of the declaration name
	 */
	@Override
	public int hashCode() {
		return name.hashCode();
	}

	/**
	 * If same name, can't redefine, unless it's a getter.
	 * A label and a context getter with the same name are not equal.
	 *
	 * @param obj object to compare
	 * @return {@code true} when {@code obj} is a non-getter {@link Decl}
	 * with the same {@link #name}
	 */
	@Override
	public boolean equals(Object obj) {
		if ( this==obj ) return true;
		if ( !(obj instanceof Decl) ) return false;
		// A() and label A are different
		if ( obj instanceof ContextGetterDecl ) return false;
		return name.equals(((Decl) obj).name);
	}
}
