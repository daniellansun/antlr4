/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.gui.TreeViewer;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ErrorNodeImpl;
import org.antlr.v4.runtime.tree.TerminalNodeImpl;
import org.antlr.v4.runtime.tree.Tree;
import org.junit.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import javax.swing.JPanel;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Draws a parse tree into an off-screen image. No window is opened, so the
 * test still runs when {@code java.awt.headless} is true.
 */
public class TestTreeViewerHeadlessPaint {

	@Test
	public void paintsEdgesBoxesHighlightsAndErrorNodesOffscreen() {
		CommonToken start = new CommonToken(1, "rule\nname");
		start.setTokenIndex(0);
		CommonToken stop = new CommonToken(1, "end");
		stop.setTokenIndex(4);
		ParserRuleContext root = new ParserRuleContext() {
			@Override
			public int getRuleIndex() {
				return 0;
			}
		};
		root.start = start;
		root.stop = stop;

		TerminalNodeImpl leaf = new TerminalNodeImpl(new CommonToken(2, "ID"));
		root.addChild(leaf);

		ErrorNodeImpl error = new ErrorNodeImpl(new CommonToken(Token.INVALID_TYPE, "<missing>"));
		root.addChild(error);

		ParserRuleContext failed = new ParserRuleContext() {
			@Override
			public int getRuleIndex() {
				return 1;
			}
		};
		CommonToken failedStart = new CommonToken(3, "z");
		failedStart.setTokenIndex(5);
		CommonToken failedStop = new CommonToken(3, "z");
		failedStop.setTokenIndex(1);
		failed.start = failedStart;
		failed.stop = failedStop;
		failed.exception = new RecognitionException("matched nothing", null, null, failed);
		root.addChild(failed);

		TreeViewer viewer = new TreeViewer(Arrays.asList("r", "id"), root);
		viewer.setBoxColor(Color.WHITE);
		viewer.setBorderColor(Color.BLACK);
		viewer.setTextColor(Color.BLUE);
		viewer.setHighlightedBoxColor(Color.YELLOW);
		viewer.setUseCurvedEdges(true);
		viewer.addHighlightedNodes(Collections.<Tree>singletonList(leaf));
		viewer.setFontName("Dialog");
		viewer.setFontSize(12);
		viewer.setScale(1.5);
		assertEquals(1.5, viewer.getScale(), 0.001);
		viewer.setScale(0);
		assertEquals(1.0, viewer.getScale(), 0.001);
		viewer.setScale(1.25);
		JPanel parent = new JPanel();
		parent.add(viewer);
		viewer.setScale(1.1);
		assertTrue(viewer.getParent() == parent);

		assertTrue(viewer.getPreferredSize().width > 0);
		assertTrue(viewer.getPreferredSize().height > 0);
		int width = Math.max(20, viewer.getPreferredSize().width);
		int height = Math.max(20, viewer.getPreferredSize().height);
		viewer.setSize(width, height);
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = image.createGraphics();
		int white = Color.WHITE.getRGB();
		graphics.setColor(Color.WHITE);
		graphics.fillRect(0, 0, width, height);
		viewer.paint(graphics);
		graphics.dispose();
		int ink = 0;
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				if (image.getRGB(x, y) != white) ink++;
			}
		}
		assertTrue("curved, highlighted tree should paint non-white pixels, ink=" + ink, ink > 20);

		viewer.removeHighlightedNodes(Collections.<Tree>singletonList(leaf));
		viewer.removeHighlightedNodes(Collections.<Tree>singletonList(root));
		viewer.setUseCurvedEdges(false);
		viewer.setBoxColor(null);
		viewer.setBorderColor(null);
		Graphics2D again = image.createGraphics();
		viewer.paint(again);
		again.dispose();

		viewer.setTree(null);
		Graphics2D empty = image.createGraphics();
		viewer.paint(empty);
		empty.dispose();
		assertTrue(viewer.getTreeTextProvider().getText(root).length() > 0);
		assertTrue(viewer.getTreeTextProvider().getText(leaf).contains("ID"));
	}
}
