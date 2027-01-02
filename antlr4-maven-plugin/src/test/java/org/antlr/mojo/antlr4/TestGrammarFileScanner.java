/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.antlr.mojo.antlr4.MojoTestSupport.writeUtf8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Cross-OS unit tests for {@link GrammarFileScanner}: Ant-style glob parity
 * (<code>**&#47;*.g4</code>, {@code imports/**}, {@code *.g4}, {@code *.tokens},
 * {@code sub/*.g4}), {@code '/'} and {@code '\'} separator normalization,
 * strictly case-sensitive cross-OS matching, exclude precedence, empty include
 * defaults, deterministic ordering, valid symlink following, and fail-fast
 * {@link IOException} propagation on unreadable directories, broken symlinks,
 * and symlink cycles.
 */
public class TestGrammarFileScanner {

	@Rule
	public final TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testGlobParityAcrossPosixAndWindowsSeparators() {
		// **/*.g4 matches root-level AND nested files across / and \ separators (strictly case-sensitive)
		for (String pattern : new String[] { "**/*.g4", "**\\*.g4", "./**/*.g4", "**/**/**/*.g4" }) {
			assertTrue(pattern + " -> Foo.g4", GrammarFileScanner.matches(pattern, "Foo.g4"));
			assertTrue(pattern + " -> sub/Foo.g4", GrammarFileScanner.matches(pattern, "sub/Foo.g4"));
			assertTrue(pattern + " -> a/b/c/Foo.g4", GrammarFileScanner.matches(pattern, "a/b/c/Foo.g4"));
			assertTrue(pattern + " -> sub\\Foo.g4", GrammarFileScanner.matches(pattern, "sub\\Foo.g4"));
			assertTrue(pattern + " -> a\\b\\c\\Foo.g4", GrammarFileScanner.matches(pattern, "a\\b\\c\\Foo.g4"));
			assertTrue(pattern + " -> a/Foo.g4/Bar.g4", GrammarFileScanner.matches(pattern, "a/Foo.g4/Bar.g4"));
			assertFalse(pattern + " -> Foo.G4", GrammarFileScanner.matches(pattern, "Foo.G4"));
			assertFalse(pattern + " -> sub/Foo.G4", GrammarFileScanner.matches(pattern, "sub/Foo.G4"));
			assertFalse(pattern + " -> sub\\Foo.G4", GrammarFileScanner.matches(pattern, "sub\\Foo.G4"));
			assertFalse(pattern + " -> Foo.txt", GrammarFileScanner.matches(pattern, "Foo.txt"));
			assertFalse(pattern + " -> a/Foo.g4/Bar.txt", GrammarFileScanner.matches(pattern, "a/Foo.g4/Bar.txt"));
		}

		// imports/** and trailing-slash imports/ match direct children and nested subdirs only
		for (String pattern : new String[] { "imports/**", "imports/", "imports\\**", "imports\\", "/imports/**" }) {
			assertTrue(pattern + " -> imports/Base.g4", GrammarFileScanner.matches(pattern, "imports/Base.g4"));
			assertTrue(pattern + " -> imports\\Base.g4", GrammarFileScanner.matches(pattern, "imports\\Base.g4"));
			assertTrue(pattern + " -> imports/sub/Deep.g4", GrammarFileScanner.matches(pattern, "imports/sub/Deep.g4"));
			assertTrue(pattern + " -> imports\\sub\\Deep.tokens", GrammarFileScanner.matches(pattern, "imports\\sub\\Deep.tokens"));
			assertFalse(pattern + " -> imports2/Base.g4", GrammarFileScanner.matches(pattern, "imports2/Base.g4"));
			assertFalse(pattern + " -> sub/imports/Base.g4", GrammarFileScanner.matches(pattern, "sub/imports/Base.g4"));
			assertFalse(pattern + " -> imports.g4", GrammarFileScanner.matches(pattern, "imports.g4"));
		}

		// *.g4 and *.tokens match root-level files only and are strictly case-sensitive
		assertTrue(GrammarFileScanner.matches("*.g4", "Root.g4"));
		assertFalse(GrammarFileScanner.matches("*.g4", "Foo.G4"));
		assertTrue(GrammarFileScanner.matches("*.G4", "Foo.G4"));
		assertFalse(GrammarFileScanner.matches("*.G4", "Foo.g4"));
		assertFalse(GrammarFileScanner.matches("*.g4", "sub/Root.g4"));
		assertFalse(GrammarFileScanner.matches("*.g4", "sub\\Root.g4"));
		assertTrue(GrammarFileScanner.matches("*.tokens", "SimpleLexer.tokens"));
		assertFalse(GrammarFileScanner.matches("*.tokens", "SimpleLexer.TOKENS"));
		assertFalse(GrammarFileScanner.matches("*.tokens", "imports/SimpleLexer.tokens"));
		assertFalse(GrammarFileScanner.matches("*.tokens", "imports\\SimpleLexer.tokens"));

		// sub/*.g4 matches direct children of sub only (strictly case-sensitive)
		for (String pattern : new String[] { "sub/*.g4", "sub\\*.g4" }) {
			assertTrue(GrammarFileScanner.matches(pattern, "sub/Only.g4"));
			assertTrue(GrammarFileScanner.matches(pattern, "sub\\Only.g4"));
			assertFalse(GrammarFileScanner.matches(pattern, "sub/Foo.G4"));
			assertFalse(GrammarFileScanner.matches(pattern, "SUB/Only.g4"));
			assertFalse(GrammarFileScanner.matches(pattern, "Only.g4"));
			assertFalse(GrammarFileScanner.matches(pattern, "sub/deep/Only.g4"));
		}

		// Multi-level ** globs, ?, multiple *, and literal regex metacharacters
		assertTrue(GrammarFileScanner.matches("**/ignored/**", "ignored/A.g4"));
		assertTrue(GrammarFileScanner.matches("**/ignored/**", "a/ignored/A.g4"));
		assertTrue(GrammarFileScanner.matches("**/ignored/**", "a\\b\\ignored\\c\\d\\A.g4"));
		assertFalse(GrammarFileScanner.matches("**/ignored/**", "a/ignored_other/A.g4"));
		assertTrue(GrammarFileScanner.matches("a/**/b/*.g4", "a/b/X.g4"));
		assertTrue(GrammarFileScanner.matches("a/**/b/*.g4", "a/x/y/b/X.g4"));
		assertFalse(GrammarFileScanner.matches("a/**/b/*.g4", "a/b/z/X.g4"));
		assertTrue(GrammarFileScanner.matches("**/a/c/**/b.g4", "a/x/a/c/b.g4"));
		assertTrue(GrammarFileScanner.matches("a?c.g4", "abc.g4"));
		assertFalse(GrammarFileScanner.matches("a?c.g4", "ac.g4"));
		assertTrue(GrammarFileScanner.matches("a*b*c.g4", "aXXbYYc.g4"));
		assertFalse(GrammarFileScanner.matches("a*b*c.g4", "aXXbYYd.g4"));
		assertTrue(GrammarFileScanner.matches("foo+bar(1).[v2]$^.g4", "foo+bar(1).[v2]$^.g4"));
		assertTrue(GrammarFileScanner.matches("/", "any/file.g4"));
		assertTrue(GrammarFileScanner.matches("imports/**/", "imports/Base.g4"));
		assertFalse(GrammarFileScanner.matches(".", "Foo.g4"));
		assertFalse(GrammarFileScanner.matches("./.", "Foo.g4"));
		assertFalse(GrammarFileScanner.matches("Foo.g4", "."));
		assertTrue(GrammarFileScanner.matches("a/**", "a"));
		assertFalse(GrammarFileScanner.matches("a/**/b", "a"));
		assertTrue(GrammarFileScanner.matches("Foo*", "Foo"));
		assertTrue(GrammarFileScanner.matches("Foo**", "Foo"));
		assertFalse(GrammarFileScanner.matches("Foo*bar", "Foo"));
		assertFalse(GrammarFileScanner.matches(null, "Foo.g4"));
		assertFalse(GrammarFileScanner.matches("", "Foo.g4"));
		assertFalse(GrammarFileScanner.matches("**/*.g4", null));
		assertFalse(GrammarFileScanner.matches("**/*.g4", ""));
	}

	@Test
	public void testScanIncludesExcludesPrecedenceDefaultsAndDeterministicOrder() throws Exception {
		File root = tmp.newFolder("scan-root");
		writeUtf8(new File(root, "ZRoot.g4"), "grammar ZRoot; s : 'z';");
		writeUtf8(new File(root, "ARoot.g4"), "grammar ARoot; s : 'a';");
		writeUtf8(new File(root, "Foo.G4"), "grammar Foo; s : 'f';");
		writeUtf8(new File(root, "Root.tokens"), "A=1\n");
		writeUtf8(new File(root, "README.txt"), "readme");
		writeUtf8(new File(root, "sub/BSub.g4"), "grammar BSub; s : 'b';");
		writeUtf8(new File(root, "sub/ASub.g4"), "grammar ASub; s : 'a';");
		writeUtf8(new File(root, "sub/Sub.tokens"), "B=2\n");
		writeUtf8(new File(root, "sub/deep/Deep.g4"), "grammar Deep; s : 'd';");
		writeUtf8(new File(root, "sub/deep/Skip.g4"), "grammar Skip; s : 's';");
		writeUtf8(new File(root, "imports/Base.g4"), "grammar Base; b : 'b';");
		writeUtf8(new File(root, "imports/Base.tokens"), "C=3\n");
		writeUtf8(new File(root, "imports/nested/NestedBase.g4"), "grammar NestedBase; n : 'n';");
		writeUtf8(new File(root, "imports2/KeepMe.g4"), "grammar KeepMe; k : 'k';");
		writeUtf8(new File(root, "a/ignored/No.g4"), "grammar No; x : 'x';");
		writeUtf8(new File(root, "ignored/TopNo.g4"), "grammar TopNo; x : 'x';");

		// 1. Standard grammar scan: **/*.g4 excluding imports/**, **/Skip.g4, **/ignored/** (Foo.G4 excluded by case)
		Set<String> excludes = new LinkedHashSet<String>(Arrays.asList("imports/**", "**/Skip.g4", "**/ignored/**"));
		Set<File> grammars = GrammarFileScanner.scan(root, Collections.singleton("**/*.g4"), excludes);
		assertEquals(
			Arrays.asList(
				"ARoot.g4",
				"ZRoot.g4",
				"imports2/KeepMe.g4",
				"sub/ASub.g4",
				"sub/BSub.g4",
				"sub/deep/Deep.g4"),
			relativePaths(root, grammars));
		for (File grammar : grammars) {
			assertNotNull(MojoUtils.findSourceSubdir(root, grammar));
		}

		// 1b. Case-sensitive root-level *.g4 vs *.G4 contract on disk
		assertEquals(
			Arrays.asList("ARoot.g4", "ZRoot.g4"),
			relativePaths(root, GrammarFileScanner.scan(root, Collections.singleton("*.g4"), excludes)));
		assertEquals(
			Collections.singletonList("Foo.G4"),
			relativePaths(root, GrammarFileScanner.scan(root, Collections.singleton("*.G4"), excludes)));

		// 2. Import directory scan: *.g4 and *.tokens at root level only
		File importsDir = new File(root, "imports");
		Set<String> importIncludes = new LinkedHashSet<String>(Arrays.asList("*.g4", "*.tokens"));
		Set<File> imports = GrammarFileScanner.scan(importsDir, importIncludes, Collections.<String>emptySet());
		assertEquals(Arrays.asList("Base.g4", "Base.tokens"), relativePaths(importsDir, imports));

		// 3. Single-level sub/*.g4 (both '/' and '\' patterns)
		Set<File> subPosix = GrammarFileScanner.scan(root, Collections.singleton("sub/*.g4"), null);
		assertEquals(Arrays.asList("sub/ASub.g4", "sub/BSub.g4"), relativePaths(root, subPosix));
		Set<File> subWin = GrammarFileScanner.scan(
			root, Collections.singleton("sub\\*.g4"), Collections.singleton("sub\\B*.g4"));
		assertEquals(Collections.singletonList("sub/ASub.g4"), relativePaths(root, subWin));

		// 4. Excludes strictly override explicit includes
		Set<String> exactIncludes = new LinkedHashSet<String>(Arrays.asList("imports/Base.g4", "ARoot.g4"));
		Set<File> overridden = GrammarFileScanner.scan(root, exactIncludes, Collections.singleton("imports/**"));
		assertEquals(Collections.singletonList("ARoot.g4"), relativePaths(root, overridden));

		// 5. Empty or null includes defaults to all files minus excludes
		Set<File> allViaNull = GrammarFileScanner.scan(root, null, Collections.singleton("imports/**"));
		Set<File> allViaEmpty = GrammarFileScanner.scan(
			root, Collections.<String>emptySet(), Collections.singleton("imports/**"));
		assertEquals(relativePaths(root, allViaNull), relativePaths(root, allViaEmpty));
		assertEquals(13, allViaNull.size());
		assertFalse(relativePaths(root, allViaNull).contains("imports/Base.g4"));

		// 6. Non-empty includes containing only empty/null entries matches nothing
		Set<String> blankIncludes = new LinkedHashSet<String>(Arrays.asList("", null));
		assertTrue(GrammarFileScanner.scan(root, blankIncludes, null).isEmpty());
	}

	@Test
	public void testScanMissingEmptyNonDirRelativeBaseAndValidSymlinks() throws Exception {
		assertTrue(GrammarFileScanner.scan(null, Collections.singleton("**/*.g4"), null).isEmpty());
		assertTrue(GrammarFileScanner.scan(
			new File(tmp.getRoot(), "does-not-exist"), Collections.singleton("**/*.g4"), null).isEmpty());
		File regularFile = tmp.newFile("plain.g4");
		assertTrue(GrammarFileScanner.scan(regularFile, Collections.singleton("**/*.g4"), null).isEmpty());
		File emptyDir = tmp.newFolder("empty-dir");
		assertTrue(GrammarFileScanner.scan(emptyDir, Collections.singleton("**/*.g4"), null).isEmpty());

		// Relative baseDir preserves prefix contract required by MojoUtils.findSourceSubdir
		File relBaseTarget = tmp.newFolder("rel-base");
		writeUtf8(new File(relBaseTarget, "pkg/Rel.g4"), "grammar Rel; r : 'r';");
		try {
			Path relPath = Paths.get("").toAbsolutePath().relativize(relBaseTarget.toPath().toAbsolutePath());
			File relBase = relPath.toFile();
			Set<File> relFiles = GrammarFileScanner.scan(relBase, Collections.singleton("**/*.g4"), null);
			assertEquals(1, relFiles.size());
			File found = relFiles.iterator().next();
			assertEquals("pkg" + File.separator, MojoUtils.findSourceSubdir(relBase, found));
		}
		catch (IllegalArgumentException differentWindowsRoots) {
			// Different drive roots on Windows cannot be relativized; covered by absolute tests above.
		}

		// Valid file and directory symlinks are followed cleanly
		File symRoot = tmp.newFolder("sym-valid");
		File externalTarget = writeUtf8(new File(tmp.getRoot(), "External.g4"), "grammar External; e : 'e';");
		File externalDir = tmp.newFolder("external-dir");
		writeUtf8(new File(externalDir, "FromDirLink.g4"), "grammar FromDirLink; d : 'd';");
		Path validFileLink = new File(symRoot, "Linked.g4").toPath();
		Path validDirLink = new File(symRoot, "linked-dir").toPath();
		try {
			boolean symlinksSupported = false;
			try {
				Files.createSymbolicLink(validFileLink, externalTarget.toPath());
				Files.createSymbolicLink(validDirLink, externalDir.toPath());
				symlinksSupported = true;
			}
			catch (UnsupportedOperationException | IOException ignored) {
				// Filesystem or OS privilege policy does not allow symlink creation
			}
			if (symlinksSupported) {
				Set<File> symFiles = GrammarFileScanner.scan(symRoot, Collections.singleton("**/*.g4"), null);
				assertEquals(
					Arrays.asList("Linked.g4", "linked-dir/FromDirLink.g4"),
					relativePaths(symRoot, symFiles));
			}
		}
		finally {
			Files.deleteIfExists(validDirLink);
			Files.deleteIfExists(validFileLink);
		}
	}

	@Test
	public void testScanFailsFastOnUnreadableDirectoriesBrokenSymlinksAndCycles() throws Exception {
		// 1. Unreadable root directory propagates IOException instead of returning empty set
		File unreadableDir = tmp.newFolder("unreadable-dir");
		writeUtf8(new File(unreadableDir, "Hidden.g4"), "grammar Hidden; h : 'h';");
		try {
			if (unreadableDir.setReadable(false) && unreadableDir.setExecutable(false)
					&& !Files.isReadable(unreadableDir.toPath())) {
				assertThrows(IOException.class,
					() -> GrammarFileScanner.scan(unreadableDir, Collections.singleton("**/*.g4"), null));
			}
		}
		finally {
			unreadableDir.setExecutable(true);
			unreadableDir.setReadable(true);
		}

		// 2. Unreadable subdirectory beside a readable grammar fails fast instead of returning a partial set
		File partialRoot = tmp.newFolder("partial-unreadable-root");
		writeUtf8(new File(partialRoot, "Good.g4"), "grammar Good; g : 'g';");
		File blockedSub = new File(partialRoot, "blocked");
		writeUtf8(new File(blockedSub, "HiddenSub.g4"), "grammar HiddenSub; h : 'h';");
		try {
			if (blockedSub.setReadable(false) && blockedSub.setExecutable(false)
					&& !Files.isReadable(blockedSub.toPath())) {
				assertThrows(IOException.class,
					() -> GrammarFileScanner.scan(partialRoot, Collections.singleton("**/*.g4"), null));
			}
		}
		finally {
			blockedSub.setExecutable(true);
			blockedSub.setReadable(true);
		}

		// 3. Broken symlink fails fast with NoSuchFileException (IOException)
		File brokenRoot = tmp.newFolder("sym-broken");
		writeUtf8(new File(brokenRoot, "Good.g4"), "grammar Good; g : 'g';");
		Path brokenLink = new File(brokenRoot, "Broken.g4").toPath();
		boolean brokenLinkCreated = false;
		try {
			Files.createSymbolicLink(brokenLink, new File(tmp.getRoot(), "no-such-target.g4").toPath());
			brokenLinkCreated = true;
		}
		catch (UnsupportedOperationException | IOException ignored) {
			// Filesystem or OS privilege policy does not allow symlink creation
		}
		if (brokenLinkCreated) {
			try {
				IOException brokenEx = assertThrows(IOException.class,
					() -> GrammarFileScanner.scan(brokenRoot, Collections.singleton("**/*.g4"), null));
				assertTrue("Expected NoSuchFileException for dangling symlink, got: " + brokenEx,
					brokenEx instanceof NoSuchFileException);
			}
			finally {
				Files.deleteIfExists(brokenLink);
			}
		}

		// 4. Symlink cycle fails fast with FileSystemLoopException
		File cycleRoot = tmp.newFolder("sym-cycle");
		writeUtf8(new File(cycleRoot, "Good.g4"), "grammar Good; g : 'g';");
		Path cycleLink = new File(cycleRoot, "loop").toPath();
		boolean cycleLinkCreated = false;
		try {
			Files.createSymbolicLink(cycleLink, cycleRoot.toPath());
			cycleLinkCreated = true;
		}
		catch (UnsupportedOperationException | IOException ignored) {
			// Filesystem or OS privilege policy does not allow symlink creation
		}
		if (cycleLinkCreated) {
			try {
				FileSystemLoopException loopEx = assertThrows(FileSystemLoopException.class,
					() -> GrammarFileScanner.scan(cycleRoot, Collections.singleton("**/*.g4"), null));
				assertNotNull(loopEx.getFile());
			}
			finally {
				Files.deleteIfExists(cycleLink);
			}
		}
	}

	private static List<String> relativePaths(File root, Set<File> files) {
		Path rootPath = root.toPath().toAbsolutePath().normalize();
		List<String> result = new ArrayList<String>(files.size());
		for (File file : files) {
			Path rel = rootPath.relativize(file.toPath().toAbsolutePath().normalize());
			result.add(rel.toString().replace('\\', '/'));
		}
		return result;
	}
}
