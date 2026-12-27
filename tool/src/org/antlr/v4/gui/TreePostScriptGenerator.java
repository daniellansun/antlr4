/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.gui;

import org.abego.treelayout.Configuration;
import org.abego.treelayout.NodeExtentProvider;
import org.abego.treelayout.TreeForTreeLayout;
import org.abego.treelayout.TreeLayout;
import org.abego.treelayout.util.DefaultConfiguration;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.runtime.tree.ErrorNode;
import org.antlr.v4.runtime.tree.Tree;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.util.List;

/**
 * Lays out a parse tree and writes it as PostScript.
 */
public class TreePostScriptGenerator {
	/**
	 * Supplies node width and height to the tree layouter.
	 */
	public class VariableExtentProvide implements NodeExtentProvider<Tree> {
		/**
		 * Returns the width.
		 *
		 * @param tree subtree the walker just entered or left
		 * @return the width
		 */
		@Override
		public double getWidth(Tree tree) {
			String s = getText(tree);
			return doc.getWidth(s) + nodeWidthPadding*2;
		}

		/**
		 * Returns the height.
		 *
		 * @param tree subtree the walker just entered or left
		 * @return the height
		 */
		@Override
		public double getHeight(Tree tree) {
			String s = getText(tree);
			double h =
				doc.getLineHeight() + nodeHeightPaddingAbove + nodeHeightPaddingBelow;
			String[] lines = s.split("\n");
			return h * lines.length;
		}
	}

	/**
	 * Gap between levels of this tree post script generator.
	 */
	protected double gapBetweenLevels = 17;
	/**
	 * Gap between nodes of this tree post script generator.
	 */
	protected double gapBetweenNodes = 7;
	/**
	 * Added to left/right.
	 */
	protected int nodeWidthPadding = 1;  // added to left/right
	/**
	 * Node height padding above of this tree post script generator.
	 */
	protected int nodeHeightPaddingAbove = 0;
	/**
	 * Node height padding below of this tree post script generator.
	 */
	protected int nodeHeightPaddingBelow = 5;

	/**
	 * Root of this tree post script generator.
	 */
	protected Tree root;
	/**
	 * Tree text provider of this tree post script generator.
	 */
	protected TreeTextProvider treeTextProvider;
	/**
	 * Tree layout of this tree post script generator.
	 */
	protected TreeLayout<Tree> treeLayout;

	/**
	 * Doc of this tree post script generator.
	 */
	protected PostScriptDocument doc;

	/**
	 * Creates a tree post script generator from {@code ruleNames}, {@code root}.
	 *
	 * @param ruleNames the rule names
	 * @param root root of the grammar AST
	 */
	public TreePostScriptGenerator(@Nullable List<String> ruleNames, Tree root) {
		this(ruleNames, root, PostScriptDocument.DEFAULT_FONT, 11);
	}

	/**
	 * Creates a tree post script generator from {@code ruleNames}, {@code root}, {@code fontName}, {@code fontSize}.
	 *
	 * @param ruleNames the rule names
	 * @param root root of the grammar AST
	 * @param fontName font family name to measure
	 * @param fontSize font size in points
	 */
	public TreePostScriptGenerator(@Nullable List<String> ruleNames, Tree root,
								   String fontName, int fontSize)
	{
		this.root = root;
		setTreeTextProvider(new TreeViewer.DefaultTreeTextProvider(ruleNames));
		doc = new PostScriptDocument(fontName, fontSize);
		boolean compareNodeIdentities = true;
		this.treeLayout =
			new TreeLayout<Tree>(getTreeLayoutAdaptor(root),
								 new VariableExtentProvide(),
								 new DefaultConfiguration<Tree>(gapBetweenLevels,
																gapBetweenNodes,
																Configuration.Location.Bottom),
                                 compareNodeIdentities);
	}

	/** Get an adaptor for root that indicates how to walk ANTLR trees.
	 *  Override to change the adapter from the default of {@link TreeLayoutAdaptor}
	 *
	 * @param root root of the grammar AST
	 * @return the tree layout adaptor
	 */
	public TreeForTreeLayout<Tree> getTreeLayoutAdaptor(Tree root) {
		return new TreeLayoutAdaptor(root);
	}

	/**
	 * Returns the PS.
	 *
	 * @return the PS
	 */
	public String getPS() {
		// generate the edges and boxes (with text)
		generateEdges(getTree().getRoot());
		for (Tree node : treeLayout.getNodeBounds().keySet()) {
			generateNode(node);
		}

		Dimension size = treeLayout.getBounds().getBounds().getSize();
		doc.boundingBox(size.width, size.height);
		doc.close();
		return doc.getPS();
	}

	/**
	 * Generates edges.
	 *
	 * @param parent the parent
	 */
	protected void generateEdges(Tree parent) {
		if (!getTree().isLeaf(parent)) {
			Rectangle2D.Double parentBounds = getBoundsOfNode(parent);
//			System.out.println("%% parent("+getText(parent)+")="+parentBounds);
			double x1 = parentBounds.getCenterX();
			double y1 = parentBounds.y;
			for (Tree child : getChildren(parent)) {
				Rectangle2D.Double childBounds = getBoundsOfNode(child);
//				System.out.println("%% child("+getText(child)+")="+childBounds);
				double x2 = childBounds.getCenterX();
				double y2 = childBounds.getMaxY();
				doc.line(x1, y1, x2, y2);
				generateEdges(child);
			}
		}
	}

	/**
	 * Generates node.
	 *
	 * @param t the {@code Tree} value
	 */
	protected void generateNode(Tree t) {
		// draw the text on top of the box (possibly multiple lines)
		String[] lines = getText(t).split("\n");
		Rectangle2D.Double box = getBoundsOfNode(t);
		// for debugging, turn this on to see boundingbox of nodes
		//doc.rect(box.x, box.y, box.width, box.height);
		// make error nodes from parse tree red by default
		if ( t instanceof ErrorNode ) {
			doc.highlight(box.x, box.y, box.width, box.height);
		}
		double x = box.x+nodeWidthPadding;
		double y = box.y+nodeHeightPaddingBelow;
		for (String line : lines) {
			doc.text(line, x, y);
			y += doc.getLineHeight();
		}
	}

	/**
	 * Returns the tree.
	 *
	 * @return the tree
	 */
	protected TreeForTreeLayout<Tree> getTree() {
		return treeLayout.getTree();
	}

	/**
	 * Returns the children.
	 *
	 * @param parent the parent
	 * @return the children
	 */
	protected Iterable<Tree> getChildren(Tree parent) {
		return getTree().getChildren(parent);
	}

	/**
	 * Returns the bounds of node.
	 *
	 * @param node grammar AST node for this construct
	 * @return the bounds of node
	 */
	protected Rectangle2D.Double getBoundsOfNode(Tree node) {
		return treeLayout.getNodeBounds().get(node);
	}

	/**
	 * Returns the text.
	 *
	 * @param tree subtree the walker just entered or left
	 * @return the text
	 */
	protected String getText(Tree tree) {
		String s = treeTextProvider.getText(tree);
		s = Utils.escapeWhitespace(s, false);
		return s;
	}

	/**
	 * Returns {@code treeTextProvider}.
	 *
	 * @return {@code treeTextProvider}
	 */
	public TreeTextProvider getTreeTextProvider() {
		return treeTextProvider;
	}

	/**
	 * Sets {@code treeTextProvider}.
	 *
	 * @param treeTextProvider the tree text provider
	 */
	public void setTreeTextProvider(TreeTextProvider treeTextProvider) {
		this.treeTextProvider = treeTextProvider;
	}

}
