/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.gui;

import javax.swing.JFileChooser;
import javax.swing.JOptionPane;

import java.io.File;

/**
 * File chooser that asks before replacing an existing file.
 *
 * @author Sam Harwell
 */
@SuppressWarnings("serial")
public class JFileChooserConfirmOverwrite extends JFileChooser {

	/**
	 * Creates a chooser that selects a single file.
	 */
	public JFileChooserConfirmOverwrite() {
		setMultiSelectionEnabled(false);
	}

	/**
	 * Asks before replacing an existing file, and approves the selection only when the user confirms or the file is new.
	 */
	@Override
	public void approveSelection() {
		File selectedFile = getSelectedFile();

		if (selectedFile.exists()) {
			int answer = JOptionPane.showConfirmDialog(this,
													   "Overwrite existing file?",
													   "Overwrite?",
													   JOptionPane.YES_NO_OPTION);
			if (answer != JOptionPane.YES_OPTION) {
				// do not call super.approveSelection
				return;
			}
		}

		super.approveSelection();
	}

}
