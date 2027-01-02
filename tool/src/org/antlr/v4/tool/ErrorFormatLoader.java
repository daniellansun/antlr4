/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;
import org.stringtemplate.v4.STGroupString;
import org.stringtemplate.v4.misc.ErrorBuffer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Cold helper isolating StringTemplate {@link STGroupFile} construction and
 * {@link ErrorBuffer} initialization from {@link ErrorManager} so error-free
 * direct-Java tool runs avoid bytecode-verification loading of ST4 classes
 * during {@link org.antlr.v4.Tool} construction.
 */
final class ErrorFormatLoader {
	static final String GROUP_FILE_EXTENSION = ".stg";
	private static final int MAX_FORMAT_BYTES = 1 << 20;

	private ErrorFormatLoader() {
	}

	static STGroup loadFormatGroup(ErrorManager mgr, URL url) {
		ErrorBuffer listener = new ErrorBuffer();
		mgr.initSTListener = listener;
		STGroup group;
		String protocol = url.getProtocol();
		if ("file".equals(protocol) || "jar".equals(protocol)) {
			group = new STGroupFile(url, "UTF-8", '<', '>');
		}
		else {
			try {
				group = new STGroupString(url.toString(), readUtf8(url), '<', '>');
			}
			catch (IOException e) {
				STGroup failed = new STGroup('<', '>');
				failed.setListener(listener);
				failed.errMgr.IOError(null, org.stringtemplate.v4.misc.ErrorType.CANT_LOAD_GROUP_FILE, e, url.toString());
				return failed;
			}
		}
		group.setListener(listener);
		group.load();
		return group;
	}

	private static String readUtf8(URL url) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(512);
		byte[] buf = new byte[4096];
		int total = 0;
		try (InputStream in = url.openStream()) {
			int n;
			while ((n = in.read(buf)) >= 0) {
				total += n;
				if (total > MAX_FORMAT_BYTES) {
					throw new IOException("Message format file exceeds " + MAX_FORMAT_BYTES + " bytes: " + url);
				}
				out.write(buf, 0, n);
			}
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	static boolean hasInitErrors(ErrorManager mgr) {
		return mgr.initSTListener != null && !mgr.initSTListener.errors.isEmpty();
	}
}
