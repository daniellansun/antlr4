/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.tool.ast.GrammarAST;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;

/** Track the attributes within retval, arg lists etc...
 *  <p>
 *  Each rule has potentially 3 scopes: return values,
 *  parameters, and an implicitly-named scope (i.e., a scope defined in a rule).
 *  Implicitly-defined scopes are named after the rule; rules and scopes then
 *  must live in the same name space--no collisions allowed.
 */
public class AttributeDict {
    /**
     * Name of this attribute dictionary.
     */
    public String name;
    /**
     * AST of this attribute dictionary.
     */
    public GrammarAST ast;
	/**
	 * Type of this attribute dictionary.
	 */
	public DictType type;

    /** All {@link Token} scopes (token labels) share the same fixed scope of
     *  of predefined attributes.  I keep this out of the {@link Token}
     *  interface to avoid a runtime type leakage.
     */
    public static final AttributeDict predefinedTokenDict = new AttributeDict(DictType.TOKEN);
    static {
        predefinedTokenDict.add(new Attribute("text"));
        predefinedTokenDict.add(new Attribute("type"));
        predefinedTokenDict.add(new Attribute("line"));
        predefinedTokenDict.add(new Attribute("index"));
        predefinedTokenDict.add(new Attribute("pos"));
        predefinedTokenDict.add(new Attribute("channel"));
        predefinedTokenDict.add(new Attribute("int"));
    }

    /**
     * Which predefined or user-declared attribute scope a dictionary represents.
     */
    public enum DictType {
        /**
         * Arguments declared on a rule.
         */
        ARG, 
            /**
             * Return values declared on a rule.
             */
            RET, 
            /**
             * Locals declared on a rule.
             */
            LOCAL, 
            /**
             * Attributes of a token label.
             */
            TOKEN,
		/**
		 * Predefined properties of a parser rule reference.
		 */
		PREDEFINED_RULE, 
		    /**
		     * Predefined properties of a lexer rule.
		     */
		    PREDEFINED_LEXER_RULE,
    }

    /** The list of {@link Attribute} objects. */
	@NotNull
    public final LinkedHashMap<String, Attribute> attributes =
        new LinkedHashMap<String, Attribute>();

	/**
	 * Creates an empty attribute dictionary.
	 */
	public AttributeDict() {}
	/**
	 * Creates a attribute dictionary of token type {@code type}.
	 *
	 * @param type token type or result kind
	 */
	public AttributeDict(DictType type) { this.type = type; }

	/**
	 * Add.
	 *
	 * @param a the {@code Attribute} value
	 * @return the resulting {@code Attribute}
	 */
	public Attribute add(Attribute a) { a.dict = this; return attributes.put(a.name, a); }
    /**
     * Get.
     *
     * @param name the name
     * @return the resulting {@code Attribute}
     */
    public Attribute get(String name) { return attributes.get(name); }

    /**
     * Returns {@code name}.
     *
     * @return {@code name}
     */
    public String getName() {
        return name;
    }

    /**
     * Size.
     *
     * @return the resulting {@code int}
     */
    public int size() { return attributes.size(); }

    /** Return the set of keys that collide from
     *  {@code this} and {@code other}.
     *
     * @param other value to compare with
     * @return the set of keys that collide from {@code this} and {@code other}
     */
	@NotNull
    public Set<String> intersection(@Nullable AttributeDict other) {
        if ( other==null || other.size()==0 || size()==0 ) {
            return Collections.emptySet();
        }

		Set<String> result = new HashSet<String>(attributes.keySet());
		result.retainAll(other.attributes.keySet());
		return result;
    }

    /**
     * Returns the debug text of this attribute dictionary.
     *
     * @return the debug text of this attribute dictionary
     */
    @Override
    public String toString() {
        return getName()+":"+attributes;
    }
}
