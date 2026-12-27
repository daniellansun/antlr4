/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.runtime.misc.MurmurHash;

/**
 * Base codegen AST node for a generated context getter. Getter declarations
 * compare as distinct from labels that share the same name, and two getters
 * compare as different when {@link #getArgType()} differs.
 */
public abstract class ContextGetterDecl extends Decl {
	/**
	 * Stores the getter name. Subclasses record the context type and optionality.
	 *
	 * @param factory output-model factory building this declaration
	 * @param name getter name, usually the element label
	 */
	public ContextGetterDecl(OutputModelFactory factory, String name) {
		super(factory, name);
	}

	/**
	 * Not used for output; just used to distinguish between decl types
	 * to avoid dups. The base implementation assumes no arguments.
	 *
	 * @return argument type text used only for equality, or an empty string
	 */
	public String getArgType() { return ""; }; // assume no args

	/**
	 * Returns a hash code derived from {@link Decl#name} and {@link #getArgType()}.
	 *
	 * @return hash code consistent with {@link #equals(Object)}
	 */
	@Override
	public int hashCode() {
		int hash = MurmurHash.initialize();
		hash = MurmurHash.update(hash, name);
		hash = MurmurHash.update(hash, getArgType());
		hash = MurmurHash.finish(hash, 2);
		return hash;
	}

	/**
	 * Make sure that a getter does not equal a label. X() and X are ok.
	 * OTOH, treat X() with two diff return values as the same.  Treat
	 * two X() with diff args as different.
	 *
	 * @param obj object to compare
	 * @return {@code true} when {@code obj} is a context getter with the same
	 * name and {@link #getArgType()}
	 */
	@Override
	public boolean equals(Object obj) {
		if ( this==obj ) return true;
		// A() and label A are different
		if ( !(obj instanceof ContextGetterDecl) ) return false;
		return
			name.equals(((Decl) obj).name) &&
				getArgType().equals(((ContextGetterDecl) obj).getArgType());
	}
}
