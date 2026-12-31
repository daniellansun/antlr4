/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import io.takari.maven.testing.TestMavenRuntime;
import io.takari.maven.testing.TestResources;
import org.junit.Rule;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static io.takari.maven.testing.TestMavenRuntime.newParameter;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Tests for Next-Gen Maven plugin options ({@code flatCst}, {@code perfLint},
 * {@code boundedLl2}, {@code diagAmbiguity}, {@code compileErrorMessages},
 * {@code checkErrorMessages}, {@code requireFullCoverage}, {@code genAst},
 * {@code astSpec}, {@code greenCst}) and SHA-256 spec-file config fingerprinting
 * (both via dedicated parameters and via {@code <arguments>}).
 */
public class TestAntlr4MojoNextGenOptions {

	@Rule
	public final TestResources resources = new TestResources();

	@Rule
	public final TestMavenRuntime maven = new TestMavenRuntime();

	@Test
	public void argsBuilderAndFingerprintCoverAllNextGenFlagsAndArgumentSpecFiles() throws Exception {
		File tmpDir = Files.createTempDirectory("antlr-mojo-ng-fp").toFile();
		try {
			File msgFile = new File(tmpDir, "Demo.messages");
			File astFile = new File(tmpDir, "Demo.ast");
			Files.write(msgFile.toPath(), "r @ match(ID) on *\n\"v1\"\n".getBytes(StandardCharsets.UTF_8));
			Files.write(astFile.toPath(), "sealed r;\n".getBytes(StandardCharsets.UTF_8));

			Antlr4Mojo mojo = new Antlr4Mojo();
			mojo.flatCst = true;
			mojo.perfLint = true;
			mojo.boundedLl2 = true;
			mojo.diagAmbiguity = true;
			mojo.genAst = true;
			mojo.greenCst = true;
			mojo.requireFullCoverage = true;
			mojo.compileErrorMessages = msgFile;
			mojo.checkErrorMessages = msgFile;
			mojo.astSpec = astFile;

			List<String> args = Antlr4MojoArgsBuilder.buildCommandArguments(mojo);
			assertTrue(args.contains("-flat-cst"));
			assertTrue(args.contains("-perf-lint"));
			assertTrue(args.contains("-bounded-ll2"));
			assertTrue(args.contains("-diag-ambiguity"));
			assertTrue(args.contains("-gen-ast"));
			assertTrue(args.contains("-green-cst"));
			assertTrue(args.contains("-require-full-coverage"));
			assertTrue(args.contains("-compile-error-messages"));
			assertTrue(args.contains("-check-error-messages"));
			assertTrue(args.contains("-ast-spec"));

			String fp1 = Antlr4MojoConfigFingerprint.compute(mojo);
			Files.write(msgFile.toPath(), "r @ match(ID) on *\n\"v2\"\n".getBytes(StandardCharsets.UTF_8));
			String fp2 = Antlr4MojoConfigFingerprint.compute(mojo);
			assertNotEquals("Modifying .messages file must invalidate config fingerprint", fp1, fp2);

			Files.write(astFile.toPath(), "inline helper;\n".getBytes(StandardCharsets.UTF_8));
			String fp3 = Antlr4MojoConfigFingerprint.compute(mojo);
			assertNotEquals("Modifying .ast spec file must invalidate config fingerprint", fp2, fp3);

			// Also verify spec files supplied via <arguments> are SHA-256 hashed!
			Antlr4Mojo argMojo = new Antlr4Mojo();
			argMojo.arguments = Arrays.asList(
				"-compile-error-messages", msgFile.getAbsolutePath(),
				"-ast-spec", astFile.getAbsolutePath());
			String argFp1 = Antlr4MojoConfigFingerprint.compute(argMojo);
			Files.write(msgFile.toPath(), "r @ match(ID) on *\n\"v3\"\n".getBytes(StandardCharsets.UTF_8));
			String argFp2 = Antlr4MojoConfigFingerprint.compute(argMojo);
			assertNotEquals("Modifying -compile-error-messages in <arguments> must invalidate fingerprint", argFp1, argFp2);

			Files.write(astFile.toPath(), "sealed stmt;\n".getBytes(StandardCharsets.UTF_8));
			String argFp3 = Antlr4MojoConfigFingerprint.compute(argMojo);
			assertNotEquals("Modifying -ast-spec in <arguments> must invalidate fingerprint", argFp2, argFp3);

			// Toggling flatCst / perfLint individually must change fingerprint
			Antlr4Mojo baseMojo = new Antlr4Mojo();
			String baseFp = Antlr4MojoConfigFingerprint.compute(baseMojo);
			baseMojo.flatCst = true;
			String flatFp = Antlr4MojoConfigFingerprint.compute(baseMojo);
			assertNotEquals(baseFp, flatFp);
			baseMojo.flatCst = false;
			baseMojo.perfLint = true;
			String lintFp = Antlr4MojoConfigFingerprint.compute(baseMojo);
			assertNotEquals(baseFp, lintFp);
			assertNotEquals(flatFp, lintFp);
		}
		finally {
			deleteRecursively(tmpDir);
		}
	}

	@Test
	public void mojoGeneratesFlatCstGreenCstAstAndRebuildsOnSpecContentChange() throws Exception {
		File basedir = resources.getBasedir("importTokens");
		File srcDir = new File(basedir, "src/main/antlr4/test");
		File[] existing = srcDir.listFiles();
		if (existing != null) {
			for (File f : existing) {
				if (f.isFile()) {
					assertTrue(f.delete());
				}
			}
		}
		File grammar = new File(srcDir, "NextGenCalc.g4");
		Files.write(grammar.toPath(), (
			"grammar NextGenCalc;\n"
			+ "prog : stmts+=stmt+ EOF ;\n"
			+ "stmt : name=ID '=' value=INT ';' ;\n"
			+ "ID : [a-z]+ ;\n"
			+ "INT : [0-9]+ ;\n"
			+ "WS : [ \\t\\r\\n]+ -> channel(HIDDEN) ;\n"
		).getBytes(StandardCharsets.UTF_8));

		File msgSpec = new File(basedir, "NextGenCalc.messages");
		Files.write(msgSpec.toPath(), (
			"stmt @ match('=') on *\n\"Missing '=' v1\"\n"
		).getBytes(StandardCharsets.UTF_8));

		File astSpec = new File(basedir, "NextGenCalc.ast");
		Files.write(astSpec.toPath(), (
			"sealed stmt;\n"
		).getBytes(StandardCharsets.UTF_8));

		File genDir = new File(basedir, "target/generated-sources/antlr4/test");
		File parserFile = new File(genDir, "NextGenCalcParser.java");
		File errMsgFile = new File(genDir, "NextGenCalcErrorMessages.java");
		File astJava = new File(genDir, "NextGenCalcAst.java");
		File projJava = new File(genDir, "NextGenCalcAstProjector.java");

		// 1. Default run emits none of the opt-in artifacts
		maven.executeMojo(basedir, "antlr4");
		assertTrue(parserFile.isFile());
		String defSrc = new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8);
		assertFalse(defSrc.contains("progFlat("));
		assertFalse(defSrc.contains("progGreen("));
		assertFalse(errMsgFile.exists());
		assertFalse(astJava.exists());

		// 2. Enable flatCst, perfLint, greenCst, genAst, astSpec, compileErrorMessages
		maven.executeMojo(basedir, "antlr4",
			newParameter("flatCst", "true"),
			newParameter("perfLint", "true"),
			newParameter("greenCst", "true"),
			newParameter("genAst", "true"),
			newParameter("astSpec", astSpec.getAbsolutePath()),
			newParameter("compileErrorMessages", msgSpec.getAbsolutePath()));
		assertTrue(errMsgFile.isFile());
		assertTrue(astJava.isFile());
		assertTrue(projJava.isFile());
		String optSrc = new String(Files.readAllBytes(parserFile.toPath()), StandardCharsets.UTF_8);
		assertTrue(optSrc.contains("progFlat("));
		assertTrue(optSrc.contains("progGreen("));
		String msgSrc1 = new String(Files.readAllBytes(errMsgFile.toPath()), StandardCharsets.UTF_8);
		assertTrue(msgSrc1.contains("Missing '=' v1"));

		// 3. Edit .messages content without touching .g4 -> SHA-256 fingerprint triggers rebuild!
		Files.write(msgSpec.toPath(), (
			"stmt @ match('=') on *\n\"Missing '=' v2\"\n"
		).getBytes(StandardCharsets.UTF_8));
		maven.executeMojo(basedir, "antlr4",
			newParameter("flatCst", "true"),
			newParameter("perfLint", "true"),
			newParameter("greenCst", "true"),
			newParameter("genAst", "true"),
			newParameter("astSpec", astSpec.getAbsolutePath()),
			newParameter("compileErrorMessages", msgSpec.getAbsolutePath()));
		String msgSrc2 = new String(Files.readAllBytes(errMsgFile.toPath()), StandardCharsets.UTF_8);
		assertTrue("Expected regenerated ErrorMessages with updated v2 text", msgSrc2.contains("Missing '=' v2"));
		assertEquals("Expected exact message update", false, msgSrc2.contains("Missing '=' v1"));
	}

	private static void deleteRecursively(File f) {
		if (f == null || !f.exists()) {
			return;
		}
		if (f.isDirectory()) {
			File[] children = f.listFiles();
			if (children != null) {
				for (File c : children) {
					deleteRecursively(c);
				}
			}
		}
		f.delete();
	}
}
