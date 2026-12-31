/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.Token;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LabelRef;
import org.antlr.v4.codegen.model.chunk.ListLabelRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.NonLocalAttrRef;
import org.antlr.v4.codegen.model.chunk.QRetValueRef;
import org.antlr.v4.codegen.model.chunk.RetValueRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_ctx;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_start;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_stop;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_text;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.SetNonLocalAttr;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_ctx;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_start;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_stop;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_channel;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_index;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_int;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_line;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_pos;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_text;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef_type;
import org.antlr.v4.codegen.model.chunk.TokenRef;
import org.antlr.v4.codegen.model.decl.StructDecl;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.ActionSplitterListener;
import org.antlr.v4.tool.Attribute;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Translates raw grammar action code into structured output model {@link ActionChunk} trees. */
public class ActionTranslator implements ActionSplitterListener {
	/**
	 * Maps an enclosing-rule property name ({@code start}, {@code stop}, {@code text},
	 * {@code ctx}, {@code parser}) to its output-model class.
	 */
	public static final Map<String, Class<? extends RulePropertyRef>> thisRulePropToModelMap =
		new HashMap<String, Class<? extends RulePropertyRef>>();
	static {
		thisRulePropToModelMap.put("start", ThisRulePropertyRef_start.class);
		thisRulePropToModelMap.put("stop",  ThisRulePropertyRef_stop.class);
		thisRulePropToModelMap.put("text",  ThisRulePropertyRef_text.class);
		thisRulePropToModelMap.put("ctx",   ThisRulePropertyRef_ctx.class);
		thisRulePropToModelMap.put("parser",  ThisRulePropertyRef_parser.class);
	}

	/**
	 * Maps a labeled-rule property name to its output-model class.
	 */
	public static final Map<String, Class<? extends RulePropertyRef>> rulePropToModelMap =
		new HashMap<String, Class<? extends RulePropertyRef>>();
	static {
		rulePropToModelMap.put("start", RulePropertyRef_start.class);
		rulePropToModelMap.put("stop",  RulePropertyRef_stop.class);
		rulePropToModelMap.put("text",  RulePropertyRef_text.class);
		rulePropToModelMap.put("ctx",   RulePropertyRef_ctx.class);
		rulePropToModelMap.put("parser",  RulePropertyRef_parser.class);
	}

	/**
	 * Maps a token property name ({@code text}, {@code type}, {@code line}, {@code index},
	 * {@code pos}, {@code channel}, {@code int}) to its output-model class.
	 */
	public static final Map<String, Class<? extends TokenPropertyRef>> tokenPropToModelMap =
		new HashMap<String, Class<? extends TokenPropertyRef>>();
	static {
		tokenPropToModelMap.put("text",  TokenPropertyRef_text.class);
		tokenPropToModelMap.put("type",  TokenPropertyRef_type.class);
		tokenPropToModelMap.put("line",  TokenPropertyRef_line.class);
		tokenPropToModelMap.put("index", TokenPropertyRef_index.class);
		tokenPropToModelMap.put("pos",   TokenPropertyRef_pos.class);
		tokenPropToModelMap.put("channel", TokenPropertyRef_channel.class);
		tokenPropToModelMap.put("int",   TokenPropertyRef_int.class);
	}

	/**
	 * Code generator that owns the factory.
	 */
	CodeGenerator gen;
	/**
	 * Action node whose text is being translated.
	 */
	ActionAST node;
	/**
	 * Rule function that contains the action.
	 */
	RuleFunction rf;
	/**
	 * Chunks produced while the action splitter walks the action text.
	 */
	List<ActionChunk> chunks = new ArrayList<ActionChunk>();
	/**
	 * Factory used to resolve labels and report errors.
	 */
	OutputModelFactory factory;
	/**
	 * Context that declares attributes visible to the action.
	 */
	StructDecl nodeContext;

	/**
	 * Stores the factory, the action node, and the factory's generator.
	 *
	 * @param factory output-model factory
	 * @param node action being translated
	 */
	public ActionTranslator(OutputModelFactory factory, ActionAST node) {
		this.factory = factory;
		this.node = node;
		this.gen = factory.getGenerator();
	}

	/**
	 * Concatenates the {@code toString} text of {@code chunks}.
	 *
	 * @param chunks action chunks
	 * @return concatenated chunk text
	 */
	public static String toString(List<ActionChunk> chunks) {
		StringBuilder buf = new StringBuilder();
		for (ActionChunk c : chunks) buf.append(c.toString());
		return buf.toString();
	}

	/**
	 * Strips one pair of surrounding braces from the action token and
	 * translates the remaining text.
	 *
	 * @param factory output-model factory
	 * @param rf rule that contains the action
	 * @param tokenWithinAction token holding the raw action text
	 * @param node action node used to resolve attributes
	 * @return translated chunks
	 */
	public static List<ActionChunk> translateAction(OutputModelFactory factory,
													RuleFunction rf,
													Token tokenWithinAction,
													ActionAST node)
	{
		String action = tokenWithinAction.getText();
		if ( action!=null && action.length()>0 && action.charAt(0)=='{' ) {
			int firstCurly = action.indexOf('{');
			int lastCurly = action.lastIndexOf('}');
			if ( firstCurly>=0 && lastCurly>=0 ) {
				action = action.substring(firstCurly+1, lastCurly); // trim {...}
			}
		}
		return translateActionChunk(factory, rf, action, node);
	}

	/**
	 * Translates {@code action} into chunks. Text with no {@code $} becomes
	 * one literal chunk. Otherwise an action splitter fills a new translator.
	 *
	 * @param factory output-model factory
	 * @param rf rule that contains the action, or {@code null}
	 * @param action action text, or {@code null}
	 * @param node action node used to resolve attributes
	 * @return translated chunks, empty when {@code action} is empty
	 */
	public static List<ActionChunk> translateActionChunk(OutputModelFactory factory,
														 RuleFunction rf,
														 String action,
														 ActionAST node)
	{
		if (factory.getGrammar().tool.log) {
			factory.getGrammar().tool.log("action-translator", "translate " + action);
		}
		StructDecl nodeContext = null;
		if ( rf!=null ) {
			String altLabel = node.getAltLabel();
			nodeContext = rf.getEffectiveRuleContext(factory.getController());
			if ( altLabel!=null ) {
				nodeContext = rf.getEffectiveAltLabelContexts(factory.getController()).get(altLabel);
			}
		}
		if (action == null || action.isEmpty()) {
			return new ArrayList<ActionChunk>(0);
		}
		if (action.indexOf('$') < 0) {
			List<ActionChunk> single = new ArrayList<ActionChunk>(1);
			single.add(new ActionText(nodeContext, action));
			return single;
		}
		Token tokenWithinAction = node.token;
		ActionTranslator translator = new ActionTranslator(factory, node);
		translator.rf = rf;
		translator.nodeContext = nodeContext;
		ANTLRStringStream in = new ANTLRStringStream(action);
		in.setLine(tokenWithinAction.getLine());
		in.setCharPositionInLine(tokenWithinAction.getCharPositionInLine());
		ActionSplitter trigger = new ActionSplitter(in, translator);
		// forces eval, triggers listener methods
		trigger.getActionTokens();
		return translator.chunks;
	}

	/**
	 * Appends the chunk for a simple {@code $x} reference: argument, return
	 * value, local, predefined property, token, label, list label, or rule.
	 *
	 * @param expr matched attribute text
	 * @param x attribute name token
	 */
	@Override
	public void attr(String expr, Token x) {
		if (gen.g.tool.log) gen.g.tool.log("action-translator", "attr "+x);
		Attribute a = node.resolver.resolveToAttribute(x.getText(), node);
		if ( a!=null ) {
			switch ( a.dict.type ) {
				case ARG: chunks.add(new ArgRef(nodeContext,x.getText())); break;
				case RET: chunks.add(new RetValueRef(rf.getEffectiveRuleContext(factory.getController()), x.getText())); break;
				case LOCAL: chunks.add(new LocalRef(nodeContext,x.getText())); break;
				case PREDEFINED_RULE: chunks.add(getRulePropertyRef(x));	break;
			}
		}
		if ( node.resolver.resolvesToToken(x.getText(), node) ) {
			chunks.add(new TokenRef(nodeContext,getTokenLabel(x.getText()))); // $label
			return;
		}
		if ( node.resolver.resolvesToLabel(x.getText(), node) ) {
			chunks.add(new LabelRef(nodeContext,getTokenLabel(x.getText()))); // $x for x=ID etc...
			return;
		}
		if ( node.resolver.resolvesToListLabel(x.getText(), node) ) {
			chunks.add(new ListLabelRef(nodeContext,x.getText())); // $ids for ids+=ID etc...
			return;
		}
		Rule r = factory.getGrammar().getRule(x.getText());
		if ( r!=null ) {
			chunks.add(new LabelRef(nodeContext,getRuleLabel(x.getText()))); // $r for r rule ref
		}
	}

	/**
	 * Appends the chunk for {@code $x.y}. A predefined left-hand side is
	 * emitted as that attribute plus a literal {@code .y}.
	 *
	 * @param expr matched qualified text
	 * @param x left-hand name
	 * @param y member name
	 */
	@Override
	public void qualifiedAttr(String expr, Token x, Token y) {
		if (gen.g.tool.log) gen.g.tool.log("action-translator", "qattr "+x+"."+y);
		if ( node.resolver.resolveToAttribute(x.getText(), node)!=null ) {
			// must be a member access to a predefined attribute like $ctx.foo
			attr(expr, x);
			chunks.add(new ActionText(nodeContext, "."+y.getText()));
			return;
		}
		Attribute a = node.resolver.resolveToAttribute(x.getText(), y.getText(), node);
		if ( a==null ) {
			// Added in response to https://github.com/antlr/antlr4/issues/1211
			gen.g.tool.errMgr.grammarError(ErrorType.UNKNOWN_SIMPLE_ATTRIBUTE,
			                               gen.g.fileName, x,
			                               x.getText(),
			                               "rule");
			return;
		}
		switch ( a.dict.type ) {
			case ARG: chunks.add(new ArgRef(nodeContext,y.getText())); break; // has to be current rule
			case RET:
				chunks.add(new QRetValueRef(nodeContext, getRuleLabel(x.getText()), y.getText()));
				break;
			case PREDEFINED_RULE:
				chunks.add(getRulePropertyRef(x, y));
				break;
			case TOKEN:
				chunks.add(getTokenPropertyRef(x, y));
				break;
		}
	}

	/**
	 * Appends an assignment of the translated {@code rhs} to attribute {@code x}.
	 *
	 * @param expr matched assignment text
	 * @param x attribute being assigned
	 * @param rhs right-hand side token
	 */
	@Override
	public void setAttr(String expr, Token x, Token rhs) {
		if (gen.g.tool.log) gen.g.tool.log("action-translator", "setAttr "+x+" "+rhs);
		List<ActionChunk> rhsChunks = translateActionChunk(factory,rf,rhs.getText(),node);
		SetAttr s = new SetAttr(nodeContext, x.getText(), rhsChunks);
		chunks.add(s);
	}

	/**
	 * Appends a reference to attribute {@code y} of rule {@code x}.
	 *
	 * @param expr matched non-local text
	 * @param x rule name
	 * @param y attribute name
	 */
	@Override
	public void nonLocalAttr(String expr, Token x, Token y) {
		if (gen.g.tool.log) gen.g.tool.log("action-translator", "nonLocalAttr "+x+"::"+y);
		Rule r = factory.getGrammar().getRule(x.getText());
		chunks.add(new NonLocalAttrRef(nodeContext, x.getText(), y.getText(), r.index));
	}

	/**
	 * Appends an assignment to attribute {@code y} of rule {@code x}.
	 *
	 * @param expr matched assignment text
	 * @param x rule name
	 * @param y attribute name
	 * @param rhs right-hand side token
	 */
	@Override
	public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) {
		if (gen.g.tool.log) gen.g.tool.log("action-translator", "setNonLocalAttr "+x+"::"+y+"="+rhs);
		Rule r = factory.getGrammar().getRule(x.getText());
		List<ActionChunk> rhsChunks = translateActionChunk(factory,rf,rhs.getText(),node);
		SetNonLocalAttr s = new SetNonLocalAttr(nodeContext, x.getText(), y.getText(), r.index, rhsChunks);
		chunks.add(s);
	}

	/**
	 * Appends literal action text.
	 *
	 * @param text untranslated source text
	 */
	@Override
	public void text(String text) {
		chunks.add(new ActionText(nodeContext,text));
	}

	/**
	 * Builds the token-property chunk for {@code $x.y}, or returns {@code null}
	 * and reports an internal error when the property class cannot be constructed.
	 *
	 * @param x token label
	 * @param y property name
	 * @return property chunk, or {@code null}
	 */
	TokenPropertyRef getTokenPropertyRef(Token x, Token y) {
		try {
			Class<? extends TokenPropertyRef> c = tokenPropToModelMap.get(y.getText());
			String label = getTokenLabel(x.getText());
			TokenPropertyRef direct = instantiateBuiltInTokenPropRef(c, nodeContext, label);
			if (direct != null) {
				return direct;
			}
			Constructor<? extends TokenPropertyRef> ctor = c.getConstructor(StructDecl.class, String.class);
			return ctor.newInstance(nodeContext, label);
		}
		catch (Exception e) {
			factory.getGrammar().tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, e);
		}
		return null;
	}

	private static TokenPropertyRef instantiateBuiltInTokenPropRef(
		Class<? extends TokenPropertyRef> c, StructDecl ctx, String label)
	{
		if (c == TokenPropertyRef_text.class) { return new TokenPropertyRef_text(ctx, label); }
		if (c == TokenPropertyRef_type.class) { return new TokenPropertyRef_type(ctx, label); }
		if (c == TokenPropertyRef_line.class) { return new TokenPropertyRef_line(ctx, label); }
		if (c == TokenPropertyRef_index.class) { return new TokenPropertyRef_index(ctx, label); }
		if (c == TokenPropertyRef_pos.class) { return new TokenPropertyRef_pos(ctx, label); }
		if (c == TokenPropertyRef_channel.class) { return new TokenPropertyRef_channel(ctx, label); }
		if (c == TokenPropertyRef_int.class) { return new TokenPropertyRef_int(ctx, label); }
		return null;
	}

	// $text
	/**
	 * Builds the enclosing-rule property chunk for {@code $prop}.
	 *
	 * @param prop property name
	 * @return property chunk, or {@code null} when construction fails
	 */
	RulePropertyRef getRulePropertyRef(Token prop) {
		try {
			Class<? extends RulePropertyRef> c = thisRulePropToModelMap.get(prop.getText());
			String label = getRuleLabel(prop.getText());
			RulePropertyRef direct = instantiateBuiltInRulePropRef(c, nodeContext, label);
			if (direct != null) {
				return direct;
			}
			Constructor<? extends RulePropertyRef> ctor = c.getConstructor(StructDecl.class, String.class);
			return ctor.newInstance(nodeContext, label);
		}
		catch (Exception e) {
			factory.getGrammar().tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, e);
		}
		return null;
	}

	/**
	 * Builds the labeled-rule property chunk for {@code $x.prop}.
	 *
	 * @param x rule label
	 * @param prop property name
	 * @return property chunk, or {@code null} when construction fails
	 */
	RulePropertyRef getRulePropertyRef(Token x, Token prop) {
		Grammar g = factory.getGrammar();
		try {
			Class<? extends RulePropertyRef> c = rulePropToModelMap.get(prop.getText());
			String label = getRuleLabel(x.getText());
			RulePropertyRef direct = instantiateBuiltInRulePropRef(c, nodeContext, label);
			if (direct != null) {
				return direct;
			}
			Constructor<? extends RulePropertyRef> ctor = c.getConstructor(StructDecl.class, String.class);
			return ctor.newInstance(nodeContext, label);
		}
		catch (Exception e) {
			g.tool.errMgr.toolError(ErrorType.INTERNAL_ERROR, e, prop.getText());
		}
		return null;
	}

	private static RulePropertyRef instantiateBuiltInRulePropRef(
		Class<? extends RulePropertyRef> c, StructDecl ctx, String label)
	{
		if (c == ThisRulePropertyRef_start.class) { return new ThisRulePropertyRef_start(ctx, label); }
		if (c == ThisRulePropertyRef_stop.class) { return new ThisRulePropertyRef_stop(ctx, label); }
		if (c == ThisRulePropertyRef_text.class) { return new ThisRulePropertyRef_text(ctx, label); }
		if (c == ThisRulePropertyRef_ctx.class) { return new ThisRulePropertyRef_ctx(ctx, label); }
		if (c == ThisRulePropertyRef_parser.class) { return new ThisRulePropertyRef_parser(ctx, label); }
		if (c == RulePropertyRef_start.class) { return new RulePropertyRef_start(ctx, label); }
		if (c == RulePropertyRef_stop.class) { return new RulePropertyRef_stop(ctx, label); }
		if (c == RulePropertyRef_text.class) { return new RulePropertyRef_text(ctx, label); }
		if (c == RulePropertyRef_ctx.class) { return new RulePropertyRef_ctx(ctx, label); }
		if (c == RulePropertyRef_parser.class) { return new RulePropertyRef_parser(ctx, label); }
		return null;
	}

	/**
	 * Returns {@code x} when it is an explicit label, otherwise the target's implicit token label.
	 *
	 * @param x token name or label
	 * @return label used in generated code
	 */
	public String getTokenLabel(String x) {
		if ( node.resolver.resolvesToLabel(x, node) ) return x;
		return factory.getTarget().getImplicitTokenLabel(x);
	}

	/**
	 * Returns {@code x} when it is an explicit label, otherwise the target's implicit rule label.
	 *
	 * @param x rule name or label
	 * @return label used in generated code
	 */
	public String getRuleLabel(String x) {
		if ( node.resolver.resolvesToLabel(x, node) ) return x;
		return factory.getTarget().getImplicitRuleLabel(x);
	}

}
