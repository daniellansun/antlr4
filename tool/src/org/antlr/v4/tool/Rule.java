/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.atn.ATNSimulator;
import org.antlr.v4.runtime.misc.MultiMap;
import org.antlr.v4.runtime.misc.Tuple;
import org.antlr.v4.runtime.misc.Tuple2;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One parser or lexer rule and the actions, labels, and alternatives collected for it.
 */
public class Rule implements AttributeResolver {
	/** Rule refs have a predefined set of attributes as well as
     *  the return values and args.
     *
     *  These must be consistent with ActionTranslator.rulePropToModelMap, ...
     */
	public static final AttributeDict predefinedRulePropertiesDict =
		new AttributeDict(AttributeDict.DictType.PREDEFINED_RULE);
	static {
		predefinedRulePropertiesDict.add(new Attribute("parser"));
		predefinedRulePropertiesDict.add(new Attribute("text"));
		predefinedRulePropertiesDict.add(new Attribute("start"));
		predefinedRulePropertiesDict.add(new Attribute("stop"));
		predefinedRulePropertiesDict.add(new Attribute("ctx"));
	}

	/**
	 * Valid lexer commands of this grammar rule.
	 */
	public static final Set<String> validLexerCommands = new HashSet<String>();
	static {
		// CALLS
		validLexerCommands.add("mode");
		validLexerCommands.add("pushMode");
		validLexerCommands.add("type");
		validLexerCommands.add("channel");

		// ACTIONS
		validLexerCommands.add("popMode");
		validLexerCommands.add("skip");
		validLexerCommands.add("more");
	}

	/**
	 * Name of this grammar rule.
	 */
	public String name;
	private String baseContext;
	/**
	 * Modifiers of this grammar rule.
	 */
	public List<GrammarAST> modifiers;

	/**
	 * AST of this grammar rule.
	 */
	public RuleAST ast;
	/**
	 * Args of this grammar rule.
	 */
	public AttributeDict args;
	/**
	 * Retvals of this grammar rule.
	 */
	public AttributeDict retvals;
	/**
	 * Locals of this grammar rule.
	 */
	public AttributeDict locals;

	/** In which grammar does this rule live? */
	public Grammar g;

	/** If we're in a lexer grammar, we might be in a mode */
	public String mode;

    /** Map a name to an action for this rule like @init {...}.
     *  The code generator will use this to fill holes in the rule template.
     *  I track the AST node for the action in case I need the line number
     *  for errors.
     */
    public Map<String, ActionAST> namedActions =
        new HashMap<String, ActionAST>();

    /** Track exception handlers; points at "catch" node of (catch exception action)
	 *  don't track finally action
	 */
    public List<GrammarAST> exceptions = new ArrayList<GrammarAST>();

	/** Track all executable actions other than named actions like @init
	 *  and catch/finally (not in an alt). Also tracks predicates, rewrite actions.
	 *  We need to examine these actions before code generation so
	 *  that we can detect refs to $rule.attr etc...
	 *
	 *  This tracks per rule; Alternative objs also track per alt.
	 */
	public List<ActionAST> actions = new ArrayList<ActionAST>();

	/**
	 * Finally action of this grammar rule.
	 */
	public ActionAST finallyAction;

	/**
	 * Number of alts of this grammar rule.
	 */
	public int numberOfAlts;

	/**
	 * Nobody calls us.
	 */
	public boolean isStartRule = true; // nobody calls us

	/** 1..n alts */
	public Alternative[] alt;

	/** All rules have unique index 0..n-1 */
	public int index;

	/**
	 * If lexer; 0..n-1 for n actions in a rule.
	 */
	public int actionIndex = -1; // if lexer; 0..n-1 for n actions in a rule

	private boolean caseInsensitive;

	/**
	 * Creates a grammar rule from {@code g}, {@code name}, {@code ast}, {@code numberOfAlts}.
	 *
	 * @param g grammar being processed
	 * @param name the name
	 * @param ast grammar AST to convert or walk
	 * @param numberOfAlts the number of alts
	 */
	public Rule(Grammar g, String name, RuleAST ast, int numberOfAlts) {
		this(g, name, ast, numberOfAlts, null, false);
	}

	/**
	 * Constructs a rule with an explicit lexer mode and case-insensitivity flag.
	 *
	 * @param g owning grammar
	 * @param name rule name
	 * @param ast rule AST node
	 * @param numberOfAlts number of outer alternatives
	 * @param lexerMode lexer mode name, or {@code null} for parser rules
	 * @param caseInsensitive whether case-insensitive matching applies to this lexer rule
	 * @since 4.13.2.25
	 */
	public Rule(Grammar g, String name, RuleAST ast, int numberOfAlts, String lexerMode, boolean caseInsensitive) {
		this.g = g;
		this.name = name;
		this.ast = ast;
		this.numberOfAlts = numberOfAlts;
		this.mode = lexerMode;
		this.caseInsensitive = caseInsensitive;
		alt = new Alternative[numberOfAlts+1]; // 1..n
		for (int i=1; i<=numberOfAlts; i++) alt[i] = new Alternative(this, i);
	}

	/**
	 * Returns whether case-insensitive matching is active for this lexer rule.
	 *
	 * @return {@code true} if case-insensitive matching is enabled for this rule
	 * @since 4.13.2.25
	 */
	public boolean isCaseInsensitive() {
		return caseInsensitive;
	}

	/**
	 * Sets whether case-insensitive matching is active for this lexer rule.
	 *
	 * @param caseInsensitive {@code true} to enable case-insensitive matching
	 * @since 4.13.2.25
	 */
	public void setCaseInsensitive(boolean caseInsensitive) {
		this.caseInsensitive = caseInsensitive;
	}

	/**
	 * Returns the base context.
	 *
	 * @return the base context
	 */
	public String getBaseContext() {
		if (baseContext != null && !baseContext.isEmpty()) {
			return baseContext;
		}

		String optionBaseContext = ast.getOptionString("baseContext");
		if (optionBaseContext != null && !optionBaseContext.isEmpty()) {
			return optionBaseContext;
		}

		int variantDelimiter = name.indexOf(ATNSimulator.RULE_VARIANT_DELIMITER);
		if (variantDelimiter >= 0) {
			return name.substring(0, variantDelimiter);
		}

		return name;
	}

	/**
	 * Sets {@code baseContext}.
	 *
	 * @param baseContext the base context
	 */
	public void setBaseContext(String baseContext) {
		this.baseContext = baseContext;
	}

	/**
	 * Defines action in alt.
	 *
	 * @param currentAlt the current alt
	 * @param actionAST the action AST
	 */
	public void defineActionInAlt(int currentAlt, ActionAST actionAST) {
		actions.add(actionAST);
		alt[currentAlt].actions.add(actionAST);
		if ( g.isLexer() ) {
			defineLexerAction(actionAST);
		}
	}

	/** Lexer actions are numbered across rules 0..n-1
	 *
	 * @param actionAST the action AST
	 */
	public void defineLexerAction(ActionAST actionAST) {
		actionIndex = g.lexerActions.size();
		if (g.lexerActions.get(actionAST) == null) {
			g.lexerActions.put(actionAST, actionIndex);
		}
	}

	/**
	 * Defines predicate in alt.
	 *
	 * @param currentAlt the current alt
	 * @param predAST the pred AST
	 */
	public void definePredicateInAlt(int currentAlt, PredAST predAST) {
		actions.add(predAST);
		alt[currentAlt].actions.add(predAST);
		if (g.sempreds.get(predAST) == null) {
			g.sempreds.put(predAST, g.sempreds.size());
		}
	}

	/**
	 * Resolves retval or property.
	 *
	 * @param y right-hand name in the attribute expression
	 * @return the resulting {@code Attribute}
	 */
	public Attribute resolveRetvalOrProperty(String y) {
		if ( retvals!=null ) {
			Attribute a = retvals.get(y);
			if ( a!=null ) return a;
		}
		AttributeDict d = getPredefinedScope(LabelType.RULE_LABEL);
		return d.get(y);
	}

	/**
	 * Returns the token refs.
	 *
	 * @return the token refs
	 */
	public Set<String> getTokenRefs() {
        Set<String> refs = new HashSet<String>();
		for (int i=1; i<=numberOfAlts; i++) {
			refs.addAll(alt[i].tokenRefs.keySet());
		}
		return refs;
    }

    /**
     * Returns the element label names.
     *
     * @return the element label names
     */
    public Set<String> getElementLabelNames() {
        Set<String> refs = new HashSet<String>();
        for (int i=1; i<=numberOfAlts; i++) {
            refs.addAll(alt[i].labelDefs.keySet());
        }
		if ( refs.isEmpty() ) return null;
        return refs;
    }

    /**
     * Returns the element label defs.
     *
     * @return the element label defs
     */
    public MultiMap<String, LabelElementPair> getElementLabelDefs() {
        MultiMap<String, LabelElementPair> defs =
            new MultiMap<String, LabelElementPair>();
        for (int i=1; i<=numberOfAlts; i++) {
            for (List<LabelElementPair> pairs : alt[i].labelDefs.values()) {
                for (LabelElementPair p : pairs) {
                    defs.map(p.label.getText(), p);
                }
            }
        }
        return defs;
    }

	/**
	 * Returns whether alt specific contexts is present.
	 *
	 * @return {@code true} when alt specific contexts is present
	 */
	public boolean hasAltSpecificContexts() {
		return getAltLabels()!=null;
	}

	/** Used for recursive rules (subclass), which have 1 alt, but many original alts
	 *
	 * @return {@code numberOfAlts}
	 */
	public int getOriginalNumberOfAlts() {
		return numberOfAlts;
	}

	/**
	 * Get {@code #} labels. The keys of the map are the labels applied to outer
	 * alternatives of a lexer rule, and the values are collections of pairs
	 * (alternative number and {@link AltAST}) identifying the alternatives with
	 * this label. Unlabeled alternatives are not included in the result.
	 *
	 * @return the alt labels
	 */
	public Map<String, List<Tuple2<Integer, AltAST>>> getAltLabels() {
		Map<String, List<Tuple2<Integer, AltAST>>> labels = new LinkedHashMap<String, List<Tuple2<Integer, AltAST>>>();
		for (int i=1; i<=numberOfAlts; i++) {
			GrammarAST altLabel = alt[i].ast.altLabel;
			if ( altLabel!=null ) {
				List<Tuple2<Integer, AltAST>> list = org.antlr.v4.misc.Utils.getOrCreateList(labels, altLabel.getText());
				list.add(Tuple.create(i, alt[i].ast));
			}
		}
		if ( labels.isEmpty() ) return null;
		return labels;
	}

	/**
	 * Returns the unlabeled alt AS ts.
	 *
	 * @return the unlabeled alt AS ts
	 */
	public List<AltAST> getUnlabeledAltASTs() {
		List<AltAST> alts = new ArrayList<AltAST>();
		for (int i=1; i<=numberOfAlts; i++) {
			GrammarAST altLabel = alt[i].ast.altLabel;
			if ( altLabel==null ) alts.add(alt[i].ast);
		}
		if ( alts.isEmpty() ) return null;
		return alts;
	}

	/**  $x		Attribute: rule arguments, return values, predefined rule prop.
	 *
	 * @param x left-hand name in the attribute expression
	 * @param node grammar AST node for this construct
	 * @return the resulting {@code Attribute}
	 */
	@Override
	public Attribute resolveToAttribute(String x, ActionAST node) {
		if ( args!=null ) {
			Attribute a = args.get(x);   	if ( a!=null ) return a;
		}
		if ( retvals!=null ) {
			Attribute a = retvals.get(x);	if ( a!=null ) return a;
		}
		if ( locals!=null ) {
			Attribute a = locals.get(x);	if ( a!=null ) return a;
		}
		AttributeDict properties = getPredefinedScope(LabelType.RULE_LABEL);
		return properties.get(x);
	}

	/** $x.y	Attribute: x is surrounding rule, label ref (in any alts)
	 *
	 * @param x left-hand name in the attribute expression
	 * @param y right-hand name in the attribute expression
	 * @param node grammar AST node for this construct
	 * @return the resulting {@code Attribute}
	 */
	@Override
	public Attribute resolveToAttribute(String x, String y, ActionAST node) {
		LabelElementPair anyLabelDef = getAnyLabelDef(x);
		if ( anyLabelDef!=null ) {
			if ( anyLabelDef.type==LabelType.RULE_LABEL ) {
				return g.getRule(anyLabelDef.element.getText()).resolveRetvalOrProperty(y);
			}
			else {
				AttributeDict scope = getPredefinedScope(anyLabelDef.type);
				if (scope == null) {
					return null;
				}

				return scope.get(y);
			}
		}
		return null;

	}

	/**
	 * Returns whether to label resolves in this scope.
	 *
	 * @param x left-hand name in the attribute expression
	 * @param node grammar AST node for this construct
	 * @return {@code true} when to label resolves in this scope
	 */
	@Override
	public boolean resolvesToLabel(String x, ActionAST node) {
		LabelElementPair anyLabelDef = getAnyLabelDef(x);
		return anyLabelDef!=null &&
			   (anyLabelDef.type==LabelType.RULE_LABEL ||
				anyLabelDef.type==LabelType.TOKEN_LABEL);
	}

	/**
	 * Returns whether to list label resolves in this scope.
	 *
	 * @param x left-hand name in the attribute expression
	 * @param node grammar AST node for this construct
	 * @return {@code true} when to list label resolves in this scope
	 */
	@Override
	public boolean resolvesToListLabel(String x, ActionAST node) {
		LabelElementPair anyLabelDef = getAnyLabelDef(x);
		return anyLabelDef!=null &&
			   (anyLabelDef.type==LabelType.RULE_LIST_LABEL ||
				anyLabelDef.type==LabelType.TOKEN_LIST_LABEL);
	}

	/**
	 * Returns whether to token resolves in this scope.
	 *
	 * @param x left-hand name in the attribute expression
	 * @param node grammar AST node for this construct
	 * @return {@code true} when to token resolves in this scope
	 */
	@Override
	public boolean resolvesToToken(String x, ActionAST node) {
		LabelElementPair anyLabelDef = getAnyLabelDef(x);
		if ( anyLabelDef!=null && anyLabelDef.type==LabelType.TOKEN_LABEL ) return true;
		return false;
	}

	/**
	 * Returns whether to attribute dict resolves in this scope.
	 *
	 * @param x left-hand name in the attribute expression
	 * @param node grammar AST node for this construct
	 * @return {@code true} when to attribute dict resolves in this scope
	 */
	@Override
	public boolean resolvesToAttributeDict(String x, ActionAST node) {
		if ( resolvesToToken(x, node) ) return true;
		return false;
	}

	/**
	 * Resolves to rule.
	 *
	 * @param x left-hand name in the attribute expression
	 * @return the resulting {@code Rule}
	 */
	public Rule resolveToRule(String x) {
		if ( x.equals(this.name) ) return this;
		LabelElementPair anyLabelDef = getAnyLabelDef(x);
		if ( anyLabelDef!=null && anyLabelDef.type==LabelType.RULE_LABEL ) {
			return g.getRule(anyLabelDef.element.getText());
		}
		return g.getRule(x);
	}

	/**
	 * Returns the any label def.
	 *
	 * @param x left-hand name in the attribute expression
	 * @return the any label def
	 */
	public LabelElementPair getAnyLabelDef(String x) {
		List<LabelElementPair> labels = getElementLabelDefs().get(x);
		if ( labels!=null ) return labels.get(0);
		return null;
	}

    /**
     * Returns the predefined scope.
     *
     * @param ltype the ltype
     * @return the predefined scope
     */
    public AttributeDict getPredefinedScope(LabelType ltype) {
        String grammarLabelKey = g.getTypeString() + ":" + ltype;
        return Grammar.grammarAndLabelRefTypeToScope.get(grammarLabelKey);
    }

	/**
	 * Returns whether fragment.
	 *
	 * @return {@code true} when fragment
	 */
	public boolean isFragment() {
		if ( modifiers==null ) return false;
		for (GrammarAST a : modifiers) {
			if ( a.getText().equals("fragment") ) return true;
		}
		return false;
	}

	/**
	 * Returns a hash code for this grammar rule.
	 *
	 * @return a hash code for this grammar rule
	 */
	@Override
	public int hashCode() { return name.hashCode(); }

	/**
	 * Returns whether {@code o} is equal to this grammar rule.
	 *
	 * @param obj the obj
	 * @return {@code true} when {@code o} is equal to this grammar rule
	 */
	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}

		if (!(obj instanceof Rule)) {
			return false;
		}

		return name.equals(((Rule)obj).name);
	}

	/**
	 * Returns the debug text of this grammar rule.
	 *
	 * @return the debug text of this grammar rule
	 */
	@Override
    public String toString() {
		StringBuilder buf = new StringBuilder();
		buf.append("Rule{name=").append(name);
		if ( args!=null ) buf.append(", args=").append(args);
		if ( retvals!=null ) buf.append(", retvals=").append(retvals);
		buf.append("}");
		return buf.toString();
    }
}
