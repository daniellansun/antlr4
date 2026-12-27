/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.DispatchMethod;
import org.antlr.v4.codegen.model.ListenerDispatchMethod;
import org.antlr.v4.codegen.model.VisitorDispatchMethod;
import org.antlr.v4.tool.Rule;

import java.util.ArrayList;

/** A StructDecl to handle a '#' label on alt */
public class AltLabelStructDecl extends StructDecl {
	/**
	 * Name of the rule that owns the labeled alternative.
	 */
	public String parentRule;
	/**
	 * Builds an alternative-label context structure.
	 *
	 * <p>The context name is the target alt-label context name, not the
	 * rule context name stored by {@link StructDecl}. {@link #parentRule}
	 * receives {@code r.name} and {@code derivedFromName} receives {@code label}.</p>
	 *
	 * @param factory output-model factory building this declaration
	 * @param r rule that contains the labeled alternative
	 * @param label alternative label without a leading {@code #}
	 */
	public AltLabelStructDecl(OutputModelFactory factory, Rule r, String label)
	{
		super(factory, r);
		this.name = // override name set in super to the label ctx
			factory.getTarget().getAltLabelContextStructName(label);
		this.parentRule = r.name;
		derivedFromName = label;
	}

	/**
	 * Adds listener and visitor dispatch methods for this alt-label context
	 * when the tool is generating those interfaces. Alt-label contexts always
	 * receive enter and exit methods, unlike a rule context that delegates
	 * dispatch to its labeled alternatives.
	 *
	 * @param r rule that owns the labeled alternative
	 */
	@Override
	public void addDispatchMethods(Rule r) {
		dispatchMethods = new ArrayList<DispatchMethod>();
		if ( factory.getGrammar().tool.gen_listener ) {
			dispatchMethods.add(new ListenerDispatchMethod(factory, true));
			dispatchMethods.add(new ListenerDispatchMethod(factory, false));
		}
		if ( factory.getGrammar().tool.gen_visitor ) {
			dispatchMethods.add(new VisitorDispatchMethod(factory));
		}
	}

	/**
	 * Returns a hash code derived from the context {@link #name}.
	 *
	 * @return hash code of the alt-label context name
	 */
	@Override
	public int hashCode() {
		return name.hashCode();
	}

	/**
	 * Returns whether {@code obj} is an alt-label context declaration
	 * with the same {@link #name}.
	 *
	 * @param obj object to compare
	 * @return {@code true} when {@code obj} is an {@code AltLabelStructDecl}
	 * with the same name
	 */
	@Override
	public boolean equals(Object obj) {
		if ( obj == this ) return true;
		if (!(obj instanceof AltLabelStructDecl)) return false;

		return name.equals(((AltLabelStructDecl)obj).name);
	}
}
