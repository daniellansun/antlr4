/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.stringtemplate.v4.STErrorListener;
import org.stringtemplate.v4.STGroupFile;
import org.stringtemplate.v4.compiler.CompiledST;
import org.stringtemplate.v4.misc.STMessage;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Build-time generator compiling ANTLR 4's core {@code .stg} StringTemplate 4
 * group files into compact {@code .stg.bin} bytecode payloads consumed by
 * {@link PrecompiledSTGroup} at runtime.
 *
 * <p>Invoked during Maven {@code process-classes} right beside
 * {@link org.antlr.v4.unicode.UnicodeDataBinaryGenerator}; fails the build
 * immediately if any template contains syntax errors or unsupported features.</p>
 *
 * @since 4.13.2.25
 */
public final class PrecompiledSTGroupGenerator {

	/**
	 * Subclass exposing {@code protected} {@link STGroupFile#templates} and
	 * {@link STGroupFile#dictionaries} cleanly without reflection.
	 */
	private static final class InspectableSTGroupFile extends STGroupFile {
		InspectableSTGroupFile(String fileName) {
			super(fileName);
		}

		Map<String, CompiledST> getTemplatesMap() {
			return templates;
		}

		Map<String, Map<String, Object>> getDictionariesMap() {
			return dictionaries;
		}
	}

	private PrecompiledSTGroupGenerator() {
	}

	/**
	 * Compiles each {@code <resourcePath>} argument into {@code <outputDir>/<resourcePath>.bin}.
	 *
	 * @param args {@code <outputDir> <resourcePath1> [<resourcePath2> ...]}
	 * @throws IOException if compilation or writing fails
	 * @since 4.13.2.25
	 */
	public static void main(String[] args) throws IOException {
		if (args.length < 2) {
			throw new IllegalArgumentException(
				"Usage: PrecompiledSTGroupGenerator <outputDir> <stgResourcePath>...");
		}
		File outDir = new File(args[0]);
		synchronized (org.stringtemplate.v4.compiler.Compiler.subtemplateCount) {
			int savedSubtemplateCount = org.stringtemplate.v4.compiler.Compiler.subtemplateCount.getAndSet(0);
			try {
				for (int i = 1; i < args.length; i++) {
					String resourcePath = args[i];
					compileOne(outDir, resourcePath);
				}
			}
			finally {
				int after = org.stringtemplate.v4.compiler.Compiler.subtemplateCount.get();
				org.stringtemplate.v4.compiler.Compiler.subtemplateCount.set(Math.max(savedSubtemplateCount, after));
			}
		}
	}

	static void compileOne(File outDir, String resourcePath) throws IOException {
		final List<String> errors = new ArrayList<String>();
		InspectableSTGroupFile group = new InspectableSTGroupFile(resourcePath);
		group.setListener(new STErrorListener() {
			@Override public void compileTimeError(STMessage msg) { errors.add(msg.toString()); }
			@Override public void runTimeError(STMessage msg) { errors.add(msg.toString()); }
			@Override public void IOError(STMessage msg) { errors.add(msg.toString()); }
			@Override public void internalError(STMessage msg) { errors.add(msg.toString()); }
		});
		group.load();
		if (!errors.isEmpty()) {
			throw new IOException("Errors compiling ST4 template group " + resourcePath + ": " + errors);
		}
		ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
		try (DataOutputStream dos = new DataOutputStream(baos)) {
			PrecompiledSTGroup.writeGroup(
				group.getName(),
				group.getFileName(),
				group.delimiterStartChar,
				group.delimiterStopChar,
				group.getTemplatesMap(),
				group.getDictionariesMap(),
				dos);
			dos.flush();
		}
		byte[] bytes = baos.toByteArray();
		File outFile = new File(outDir, resourcePath + ".bin");
		Path outPath = outFile.toPath();
		if (Files.isRegularFile(outPath)
				&& Files.size(outPath) == bytes.length
				&& Arrays.equals(Files.readAllBytes(outPath), bytes)) {
			return;
		}
		File parent = outFile.getParentFile();
		if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
			throw new IOException("Failed to create output directory: " + parent);
		}
		Files.write(outPath, bytes);
	}
}
