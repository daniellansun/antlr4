/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool.ast;

import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.runtime.tree.CommonTree;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.Tree;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.parse.GrammarASTAdaptor;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Base node for the AST produced by parsing an ANTLR 4 grammar.
 */
public class GrammarAST extends CommonTree {
	private static final GrammarAST[] EMPTY_GRAMMARAST_ARRAY = new GrammarAST[0];
	/** For error msgs, nice to know which grammar this AST lives in */
	// TODO: try to remove
	/**
	 * Grammar that owns this node. Used when reporting errors.
	 */
	public Grammar g;

	/** If we build an ATN, we make AST node point at left edge of ATN construct */
	public ATNState atnState;

	/**
	 * Replacement text for this node when the token text must not be changed.
	 */
	public String textOverride;

    /**
     * Creates an empty grammar node.
     */
    public GrammarAST() {}
    /**
     * Creates a grammar node anchored at {@code t}.
     *
     * @param t token that anchors this node
     */
    public GrammarAST(Token t) { super(t); }
    /**
     * Copies {@code node}, including its grammar, ATN state, and text override.
     *
     * @param node grammar AST node for this construct
     */
    public GrammarAST(GrammarAST node) {
		super(node);
		this.g = node.g;
		this.atnState = node.atnState;
		this.textOverride = node.textOverride;
	}
    /**
     * Creates a grammar node whose token type is {@code type} and whose text is that type's name.
     *
     * @param type token type or result kind
     */
    public GrammarAST(int type) { super(new CommonToken(type, ANTLRParser.tokenNames[type])); }
    /**
     * Creates a grammar node anchored at {@code t} with token type {@code type}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     */
    public GrammarAST(int type, Token t) {
		this(new CommonToken(t));
		token.setType(type);
	}
    /**
     * Creates a grammar node of type {@code type} with text {@code text}, anchored at {@code t}.
     *
     * @param type token type or result kind
     * @param t token that anchors this node
     * @param text literal action text
     */
    public GrammarAST(int type, Token t, String text) {
		this(new CommonToken(t));
		token.setType(type);
		token.setText(text);
    }

	/**
	 * Returns the child nodes as an array.
	 *
	 * @return the child nodes as an array
	 */
	public GrammarAST[] getChildrenAsArray() {
		return children.toArray(EMPTY_GRAMMARAST_ARRAY);
	}

	/**
	 * Returns every descendant, including this node, whose token type is {@code ttype}.
	 *
	 * @param ttype token type to collect
	 * @return every descendant, including this node, whose token type is {@code ttype}
	 */
	public List<GrammarAST> getNodesWithType(int ttype) {
		return getNodesWithType(IntervalSet.of(ttype));
	}

	/**
	 * Returns the direct children whose token type is {@code type}.
	 *
	 * @param type token type or result kind
	 * @return the direct children whose token type is {@code type}
	 */
	public List<GrammarAST> getAllChildrenWithType(int type) {
		List<GrammarAST> nodes = new ArrayList<GrammarAST>();
		for (int i = 0; children!=null && i < children.size(); i++) {
			Tree t = (Tree) children.get(i);
			if ( t.getType()==type ) {
				nodes.add((GrammarAST)t);
			}
		}
		return nodes;
	}

	/**
	 * Returns every descendant, including this node, whose token type is in {@code types}.
	 *
	 * @param types token types to collect
	 * @return every descendant, including this node, whose token type is in {@code types}
	 */
	public List<GrammarAST> getNodesWithType(IntervalSet types) {
		List<GrammarAST> nodes = new ArrayList<GrammarAST>();
		Deque<GrammarAST> work = new ArrayDeque<GrammarAST>();
		work.add(this);
		while ( !work.isEmpty() ) {
			GrammarAST t = work.poll();
			if ( types==null || types.contains(t.getType()) ) nodes.add(t);
			if ( t.children!=null ) {
				for (int i = 0, n = t.children.size(); i < n; i++) {
					GrammarAST child = (GrammarAST) t.children.get(i);
					if (child != null) {
						work.add(child);
					}
				}
			}
		}
		return nodes;
	}

	/**
	 * Returns matching descendants in preorder.
	 *
	 * @param types token types to collect
	 * @return matching descendants in preorder
	 */
	public List<GrammarAST> getNodesWithTypePreorderDFS(IntervalSet types) {
		ArrayList<GrammarAST> nodes = new ArrayList<GrammarAST>();
		getNodesWithTypePreorderDFS_(nodes, types);
		return nodes;
	}

	/**
	 * Appends this node when its type is in {@code types}, then walks the children in preorder.
	 *
	 * @param nodes nodes to highlight or collect
	 * @param types token types to collect
	 */
	public void getNodesWithTypePreorderDFS_(List<GrammarAST> nodes, IntervalSet types) {
		if ( types.contains(this.getType()) ) nodes.add(this);
		// walk all children of root.
		for (int i= 0; i < getChildCount(); i++) {
			GrammarAST child = (GrammarAST)getChild(i);
			child.getNodesWithTypePreorderDFS_(nodes, types);
		}
	}

	/**
	 * Returns this node or a descendant whose token index is {@code index}.
	 *
	 * @param index token index to find
	 * @return this node or a descendant whose token index is {@code index}
	 */
	public GrammarAST getNodeWithTokenIndex(int index) {
		if ( this.getToken()!=null && this.getToken().getTokenIndex()==index ) {
			return this;
		}
		// walk all children of root.
		for (int i= 0; i < getChildCount(); i++) {
			GrammarAST child = (GrammarAST)getChild(i);
			GrammarAST result = child.getNodeWithTokenIndex(index);
			if ( result!=null ) {
				return result;
			}
		}
		return null;
	}

	/**
	 * Returns the outermost alternative that contains this node, or {@code null} when there is none.
	 *
	 * @return the outermost alternative that contains this node, or {@code null} when there is none
	 */
	public AltAST getOutermostAltNode() {
		if ( this instanceof AltAST && parent.parent instanceof RuleAST ) {
			return (AltAST)this;
		}
		if ( parent!=null ) return ((GrammarAST)parent).getOutermostAltNode();
		return null;
	}

	/** Walk ancestors of this node until we find ALT with
	 *  alt!=null or leftRecursiveAltInfo!=null. Then grab label if any.
	 *  If not a rule element, just returns null.
	 *
	 * @return the alt label
	 */
	public String getAltLabel() {
		List<? extends Tree> ancestors = this.getAncestors();
		if ( ancestors==null ) return null;
		for (int i=ancestors.size()-1; i>=0; i--) {
			GrammarAST p = (GrammarAST)ancestors.get(i);
			if ( p.getType()== ANTLRParser.ALT ) {
				AltAST a = (AltAST)p;
				if ( a.altLabel!=null ) return a.altLabel.getText();
				if ( a.leftRecursiveAltInfo!=null ) {
					return a.leftRecursiveAltInfo.altLabel;
				}
			}
		}
		return null;
	}

	/**
	 * Removes child {@code t} and returns whether it was present.
	 *
	 * @param t child node to remove
	 * @return {@code true} when {@code t} was a child of this node
	 */
	public boolean deleteChild(org.antlr.runtime.tree.Tree t) {
		for (Object c : children) {
			if (c == t) {
				deleteChild(t.getChildIndex());
				return true;
			}
		}
		return false;
	}

    // TODO: move to basetree when i settle on how runtime works
    // TODO: don't include this node!!
	// TODO: reuse other method
    /**
     * Returns this node or the first descendant whose token type is {@code type}.
     *
     * @param type token type or result kind
     * @return this node or the first descendant whose token type is {@code type}
     */
    public CommonTree getFirstDescendantWithType(int type) {
        if ( getType()==type ) return this;
        if ( children==null ) return null;
        for (Object c : children) {
            GrammarAST t = (GrammarAST)c;
            if ( t.getType()==type ) return t;
            CommonTree d = t.getFirstDescendantWithType(type);
            if ( d!=null ) return d;
        }
        return null;
    }

	// TODO: don't include this node!!
	/**
	 * Returns this node or the first descendant whose token type is in {@code types}.
	 *
	 * @param types token types to collect
	 * @return this node or the first descendant whose token type is in {@code types}
	 */
	public CommonTree getFirstDescendantWithType(org.antlr.runtime.BitSet types) {
		if ( types.member(getType()) ) return this;
		if ( children==null ) return null;
		for (Object c : children) {
			GrammarAST t = (GrammarAST)c;
			if ( types.member(t.getType()) ) return t;
			CommonTree d = t.getFirstDescendantWithType(types);
			if ( d!=null ) return d;
		}
		return null;
	}

	/**
	 * Sets the token type of this node.
	 *
	 * @param type token type or result kind
	 */
	public void setType(int type) {
		token.setType(type);
	}
//
//	@Override
//	public String getText() {
//		if ( textOverride!=null ) return textOverride;
//        if ( token!=null ) {
//            return token.getText();
//        }
//        return "";
//	}

	/**
	 * Sets the token text of this node.
	 *
	 * @param text literal action text
	 */
	public void setText(String text) {
//		textOverride = text; // don't alt tokens as others might see
		token.setText(text); // we delete surrounding tree, so ok to alter
	}

//	@Override
//	public boolean equals(Object obj) {
//		return super.equals(obj);
//	}

	/**
	 * Returns a copy of this grammar AST node.
	 *
	 * @return a copy of this grammar AST node
	 */
	@Override
    public GrammarAST dupNode() {
        return new GrammarAST(this);
    }

	/**
	 * Returns a deep copy of this tree using a {@link org.antlr.v4.parse.GrammarASTAdaptor}.
	 *
	 * @return a deep copy of this tree using a {@link org.antlr.v4.parse.GrammarASTAdaptor}
	 */
	public GrammarAST dupTree() {
		GrammarAST t = this;
		CharStream input = this.token.getInputStream();
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor(input);
		return (GrammarAST)adaptor.dupTree(t);
	}

	/**
	 * Returns the token text of this tree in preorder, separated by spaces.
	 *
	 * @return the token text of this tree in preorder, separated by spaces
	 */
	public String toTokenString() {
		CharStream input = this.token.getInputStream();
		GrammarASTAdaptor adaptor = new GrammarASTAdaptor(input);
		CommonTreeNodeStream nodes =
			new CommonTreeNodeStream(adaptor, this);
		StringBuilder buf = new StringBuilder();
		GrammarAST o = (GrammarAST)nodes.LT(1);
		int type = adaptor.getType(o);
		while ( type!=Token.EOF ) {
			buf.append(" ");
			buf.append(o.getText());
			nodes.consume();
			o = (GrammarAST)nodes.LT(1);
			type = adaptor.getType(o);
		}
		return buf.toString();
	}

	/**
	 * Visits this grammar AST node.
	 *
	 * @param v visitor that receives this node
	 * @return the value returned by the visitor
	 */
	public Object visit(GrammarASTVisitor v) { return v.visit(this); }
}
