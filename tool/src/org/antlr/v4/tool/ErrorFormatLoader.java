/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;
import org.stringtemplate.v4.misc.ErrorBuffer;

import java.net.URL;

/**
 * Cold helper isolating StringTemplate {@link STGroupFile} construction and
 * {@link ErrorBuffer} initialization from {@link ErrorManager} so error-free
 * direct-Java tool runs avoid bytecode-verification loading of ST4 classes
 * during {@link org.antlr.v4.Tool} construction.
 */
final class ErrorFormatLoader {
	static final String GROUP_FILE_EXTENSION = ".stg";

	private ErrorFormatLoader() {
	}

	static STGroup loadFormatGroup(ErrorManager mgr, URL url) {
		if (mgr.initSTListener == null) {
			mgr.initSTListener = new ErrorBuffer();
		}
		STGroup group = new STGroupFile(url, "UTF-8", '<', '>');
		group.load();
		return group;
	}

	static boolean hasInitErrors(ErrorManager mgr) {
		return mgr.initSTListener != null && !mgr.initSTListener.errors.isEmpty();
	}
}
