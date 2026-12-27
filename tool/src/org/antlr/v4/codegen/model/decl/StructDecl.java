/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.model.decl;

import org.antlr.v4.codegen.OutputModelFactory;
import org.antlr.v4.codegen.model.DispatchMethod;
import org.antlr.v4.codegen.model.ListenerDispatchMethod;
import org.antlr.v4.codegen.model.ModelElement;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.model.VisitorDispatchMethod;
import org.antlr.v4.runtime.misc.OrderedHashSet;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.Rule;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** This object models the structure holding all of the parameters,
 *  return values, local variables, and labels associated with a rule.
 */
public class StructDecl extends Decl {
	/**
	 * Rule name or alternative label this structure was derived from.
	 */
	public String derivedFromName; // rule name or label name
	/**
	 * {@code true} when the rule has alternative-specific contexts and the
	 * generated context must provide {@code copyFrom}.
	 */
	public boolean provideCopyFrom;
	/**
	 * Context fields other than getters.
	 */
	@ModelElement public OrderedHashSet<Decl> attrs = new OrderedHashSet<Decl>();
	/**
	 * Getter declarations for labels and lists.
	 */
	@ModelElement public OrderedHashSet<Decl> getters = new OrderedHashSet<Decl>();
	/**
	 * Attributes passed to the context constructor.
	 */
	@ModelElement public Collection<AttributeDecl> ctorAttrs;
	/**
	 * Listener and visitor dispatch methods emitted on this context.
	 */
	@ModelElement public List<? super DispatchMethod> dispatchMethods;
	/**
	 * Interfaces implemented by the generated context.
	 */
	@ModelElement public List<OutputModelObject> interfaces;
	/**
	 * Extra members contributed by target extensions.
	 */
	@ModelElement public List<OutputModelObject> extensionMembers;

	// Track these separately; Go target needs to generate getters/setters
	// Do not make them templates; we only need the Decl object not the ST
	// built from it. Avoids adding args to StructDecl template
	/**
	 * Token-object declarations. Tracked for targets that emit getters
	 * without rendering this set as a template.
	 */
	public OrderedHashSet<Decl> tokenDecls = new OrderedHashSet<Decl>();
	/**
	 * Token-type declarations. Tracked for targets that emit getters
	 * without rendering this set as a template.
	 */
	public OrderedHashSet<Decl> tokenTypeDecls = new OrderedHashSet<Decl>();
	/**
	 * Token-list declarations. Tracked for targets that emit getters
	 * without rendering this set as a template.
	 */
	public OrderedHashSet<Decl> tokenListDecls = new OrderedHashSet<Decl>();
	/**
	 * Single child-context declarations. Tracked for targets that emit getters
	 * without rendering this set as a template.
	 */
	public OrderedHashSet<Decl> ruleContextDecls = new OrderedHashSet<Decl>();
	/**
	 * Child-context list declarations. Tracked for targets that emit getters
	 * without rendering this set as a template.
	 */
	public OrderedHashSet<Decl> ruleContextListDecls = new OrderedHashSet<Decl>();
	/**
	 * Rule argument, return-value, and local attribute declarations.
	 * Tracked for targets that emit getters without rendering this set as a template.
	 */
	public OrderedHashSet<Decl> attributeDecls = new OrderedHashSet<Decl>();

	/**
	 * Creates the context structure for {@code r}, records the rule name,
	 * and adds listener or visitor dispatch methods when the rule has no
	 * alternative-specific contexts.
	 *
	 * @param factory output-model factory building this declaration
	 * @param r rule whose context structure is being modeled
	 */
	public StructDecl(OutputModelFactory factory, Rule r) {
		super(factory, factory.getTarget().getRuleFunctionContextStructName(r));
		addDispatchMethods(r);
		derivedFromName = r.name;
		provideCopyFrom = r.hasAltSpecificContexts();
	}

	/**
	 * Fills {@link #dispatchMethods} with enter and exit listener methods
	 * and a visitor method when those outputs are enabled. Rules with
	 * alternative-specific contexts get no dispatch methods here.
	 *
	 * @param r rule that owns this context
	 */
	public void addDispatchMethods(Rule r) {
		dispatchMethods = new ArrayList<DispatchMethod>();
		if ( !r.hasAltSpecificContexts() ) {
			// no enter/exit for this ruleContext if rule has labels
			if ( factory.getGrammar().tool.gen_listener ) {
				dispatchMethods.add(new ListenerDispatchMethod(factory, true));
				dispatchMethods.add(new ListenerDispatchMethod(factory, false));
			}
			if ( factory.getGrammar().tool.gen_visitor ) {
				dispatchMethods.add(new VisitorDispatchMethod(factory));
			}
		}
	}

	/**
	 * Adds {@code d} to {@link #getters} or {@link #attrs} and to the
	 * token, rule-context, or attribute set that matches its class.
	 * Also sets {@link Decl#ctx} to this structure.
	 *
	 * @param d declaration to add
	 */
	public void addDecl(Decl d) {
		d.ctx = this;

		if ( d instanceof ContextGetterDecl ) getters.add(d);
		else attrs.add(d);

		// add to specific "lists"
		if ( d instanceof TokenTypeDecl ) {
			tokenTypeDecls.add(d);
		}
		else if ( d instanceof TokenListDecl ) {
			tokenListDecls.add(d);
		}
		else if ( d instanceof TokenDecl ) {
			tokenDecls.add(d);
		}
		else if ( d instanceof RuleContextListDecl ) {
			ruleContextListDecls.add(d);
		}
		else if ( d instanceof RuleContextDecl ) {
			ruleContextDecls.add(d);
		}
		else if ( d instanceof AttributeDecl ) {
			attributeDecls.add(d);
		}
	}

	/**
	 * Adds a declaration built from the grammar attribute {@code a}.
	 *
	 * @param a grammar attribute to declare
	 */
	public void addDecl(Attribute a) {
		addDecl(new AttributeDecl(factory, a));
	}

	/**
	 * Adds a declaration for each grammar attribute in {@code attrList}.
	 *
	 * @param attrList attributes to declare
	 */
	public void addDecls(Collection<Attribute> attrList) {
		for (Attribute a : attrList) addDecl(a);
	}

	/**
	 * Appends {@code value} to {@link #interfaces}, creating the list if needed.
	 *
	 * @param value interface model to implement
	 */
	public void implementInterface(OutputModelObject value) {
		if (interfaces == null) {
			interfaces = new ArrayList<OutputModelObject>();
		}

		interfaces.add(value);
	}

	/**
	 * Appends {@code member} to {@link #extensionMembers}, creating the list
	 * if needed.
	 *
	 * @param member extension member to add
	 */
	public void addExtensionMember(OutputModelObject member) {
		if (extensionMembers == null) {
			extensionMembers = new ArrayList<OutputModelObject>();
		}

		extensionMembers.add(member);
	}

	/**
	 * Returns whether this context has no non-getter attributes.
	 *
	 * @return {@code true} when {@link #attrs} is empty
	 */
	public boolean isEmpty() { return attrs.isEmpty(); }
}
