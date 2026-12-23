/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.v4.gui.GraphicsSupport;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.swing.JPanel;
import java.awt.Dimension;
import java.io.File;

import static org.junit.Assert.assertTrue;

/**
 * Non-interactive image export through {@link GraphicsSupport}.
 */
public class TestGraphicsSupportHeadlessSave {
	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void saveImageWritesAPngFile() throws Exception {
		JPanel panel = new JPanel();
		panel.setPreferredSize(new Dimension(40, 20));
		panel.setSize(40, 20);
		File out = new File(tmp.getRoot(), "panel.png");
		GraphicsSupport.saveImage(panel, out.getAbsolutePath());
		assertTrue(out.isFile());
		assertTrue(out.length() > 0);
	}
}
