/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.abego.treelayout.TreeForTreeLayout;
import org.antlr.v4.runtime.tree.Tree;

import java.util.Iterator;
import java.util.NoSuchElementException;

/** Adaptor ANTLR trees to {@link TreeForTreeLayout}. */
public class TreeLayoutAdaptor implements TreeForTreeLayout<Tree> {
	private static class AntlrTreeChildrenIterable implements Iterable<Tree> {
		private final Tree tree;

		/**
		 * Creates a antlr tree children iterable from {@code tree}.
		 *
		 * @param tree subtree the walker just entered or left
		 */
		public AntlrTreeChildrenIterable(Tree tree) {
			this.tree = tree;
		}

		/**
		 * Returns an iterator over the children.
		 *
		 * @return an iterator over the children
		 */
		@Override
		public Iterator<Tree> iterator() {
			return new Iterator<Tree>() {
				private int i = 0;

				@Override
				public boolean hasNext() {
					return tree.getChildCount() > i;
				}

				@Override
				public Tree next() {
					if (!hasNext())
						throw new NoSuchElementException();

					return tree.getChild(i++);
				}

				@Override
				public void remove() {
					throw new UnsupportedOperationException();
				}
			};
		}
	}

	private static class AntlrTreeChildrenReverseIterable implements
		Iterable<Tree>
	{
		private final Tree tree;

		/**
		 * Creates a antlr tree children reverse iterable from {@code tree}.
		 *
		 * @param tree subtree the walker just entered or left
		 */
		public AntlrTreeChildrenReverseIterable(Tree tree) {
			this.tree = tree;
		}

		/**
		 * Returns an iterator over the children.
		 *
		 * @return an iterator over the children
		 */
		@Override
		public Iterator<Tree> iterator() {
			return new Iterator<Tree>() {
				private int i = tree.getChildCount();

				@Override
				public boolean hasNext() {
					return i > 0;
				}

				@Override
				public Tree next() {
					if (!hasNext())
						throw new NoSuchElementException();

					return tree.getChild(--i);
				}

				@Override
				public void remove() {
					throw new UnsupportedOperationException();
				}
			};
		}
	}

	private Tree root;

	/**
	 * Creates a tree layout adaptor from {@code root}.
	 *
	 * @param root root of the grammar AST
	 */
	public TreeLayoutAdaptor(Tree root) {
		this.root = root;
	}

	/**
	 * Returns whether leaf.
	 *
	 * @param node grammar AST node for this construct
	 * @return {@code true} when leaf
	 */
	@Override
	public boolean isLeaf(Tree node) {
		return node.getChildCount() == 0;
	}

	/**
	 * Returns whether child of parent.
	 *
	 * @param node grammar AST node for this construct
	 * @param parentNode the parent node
	 * @return {@code true} when child of parent
	 */
	@Override
	public boolean isChildOfParent(Tree node, Tree parentNode) {
		return node.getParent() == parentNode;
	}

	/**
	 * Returns {@code root}.
	 *
	 * @return {@code root}
	 */
	@Override
	public Tree getRoot() {
		return root;
	}

	/**
	 * Returns the last child.
	 *
	 * @param parentNode the parent node
	 * @return the last child
	 */
	@Override
	public Tree getLastChild(Tree parentNode) {
		return parentNode.getChild(parentNode.getChildCount() - 1);
	}

	/**
	 * Returns the first child.
	 *
	 * @param parentNode the parent node
	 * @return the first child
	 */
	@Override
	public Tree getFirstChild(Tree parentNode) {
		return parentNode.getChild(0);
	}

	/**
	 * Returns the children reverse.
	 *
	 * @param node grammar AST node for this construct
	 * @return the children reverse
	 */
	@Override
	public Iterable<Tree> getChildrenReverse(Tree node) {
		return new AntlrTreeChildrenReverseIterable(node);
	}

	/**
	 * Returns the children.
	 *
	 * @param node grammar AST node for this construct
	 * @return the children
	 */
	@Override
	public Iterable<Tree> getChildren(Tree node) {
		return new AntlrTreeChildrenIterable(node);
	}
}
