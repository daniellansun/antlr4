/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.v4.Tool;
import org.antlr.v4.test.tool.ErrorQueue;
import org.antlr.v4.test.tool.ToolTestSupport;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.ReadOnlyFileSystemException;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral coverage tests for {@link GrammarTransformPipeline},
 * {@link NioAtomicOutputStream}, {@link NioToolFileSystem},
 * {@link NioSandboxSupport}, and {@link ErrorManager}.
 */
public class TestCovToolCorePipelineAndNio {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testGrammarTransformPipelineParamStatesImportsAndLogging() throws Exception {
		File dir = tmp.newFolder("imports");
		// Delegate grammar declaring a parameterized template rule, channels, tokens, actions, modes, options
		File impParam = new File(dir, "ImpParam.g4");
		Files.write(impParam.toPath(), (
			"grammar ImpParam;\n" +
			"options { superClass = Object; }\n" +
			"tokens { IMP_TOK }\n" +
			"channels { IMP_CH }\n" +
			"@members { int impMember = 1; }\n" +
			"tpl<X> : X ;\n" +
			"impRule : ID ;\n" +
			"ID : [a-z]+ ;\n").getBytes(StandardCharsets.UTF_8));

		File rootFile = new File(dir, "RootG.g4");
		Files.write(rootFile.toPath(), (
			"grammar RootG;\n" +
			"import ImpParam;\n" +
			"@members { int rootMember = 2; }\n" +
			"s : tpl<ID> | impRule ;\n").getBytes(StandardCharsets.UTF_8));

		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		tool.libDirectory = dir.getAbsolutePath();
		tool.log = true;

		GrammarRootAST rootAst = tool.parseGrammar(rootFile.getAbsolutePath());
		assertNotNull(rootAst);
		// Force PARAM_UNKNOWN to exercise GrammarTransformPipeline.containsParameterizedConstruct scan
		rootAst.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		Grammar g = tool.createGrammar(rootAst);
		g.fileName = rootFile.getAbsolutePath();
		g.loadImportedGrammars();
		// Also verify PARAM_PRESENT propagation from imported grammar into PARAM_ABSENT root
		rootAst.parameterizedState = GrammarRootAST.PARAM_ABSENT;
		GrammarTransformPipeline pipeline = new GrammarTransformPipeline(g, tool);
		pipeline.process();
		assertEquals(GrammarRootAST.PARAM_PRESENT, rootAst.parameterizedState);
		assertTrue("OPTIONS_IN_DELEGATE warning/error expected",
			tool.errMgr.errorTypes.contains(ErrorType.OPTIONS_IN_DELEGATE));

		// PARAM_UNKNOWN without any parameterized construct returns false from hasParameterizedConstruct
		GrammarRootAST plainAst = tool.parse("Plain.g4", new ANTLRStringStream("grammar Plain; s : 'a';"));
		plainAst.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		Grammar plainG = tool.createGrammar(plainAst);
		new GrammarTransformPipeline(plainG, tool).process();
		assertNotNull(plainG.ast);

		// PARAM_UNKNOWN propagation from imported grammar into PARAM_ABSENT root
		File impUnk = new File(dir, "ImpUnk.g4");
		Files.write(impUnk.toPath(), "grammar ImpUnk; r2 : 'b';".getBytes(StandardCharsets.UTF_8));
		File root2 = new File(dir, "Root2.g4");
		Files.write(root2.toPath(), "grammar Root2; import ImpUnk; s : r2;".getBytes(StandardCharsets.UTF_8));
		GrammarRootAST r2Ast = tool.parseGrammar(root2.getAbsolutePath());
		Grammar g2 = tool.createGrammar(r2Ast);
		g2.fileName = root2.getAbsolutePath();
		g2.loadImportedGrammars();
		r2Ast.parameterizedState = GrammarRootAST.PARAM_ABSENT;
		g2.getAllImportedGrammars().get(0).ast.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		new GrammarTransformPipeline(g2, tool).process();
		assertEquals(GrammarRootAST.PARAM_UNKNOWN, r2Ast.parameterizedState);
	}

	@Test
	public void testNioAtomicOutputStreamAndSandboxEdgeCases() throws Exception {
		File dir = tmp.newFolder("atomic");
		Path missingParentTarget = new File(dir, "no_such_dir/out.txt").toPath();
		try {
			new NioAtomicOutputStream(missingParentTarget);
			fail("expected IOException for nonexistent parent");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("Parent directory does not exist"));
		}

		// Target is a directory -> moveTempToTarget throws IOException and removes tempFile
		Path subDir = Files.createDirectory(dir.toPath().resolve("targetDir"));
		NioAtomicOutputStream toDir = new NioAtomicOutputStream(subDir);
		toDir.write('x');
		try {
			toDir.close();
			fail("expected IOException when target is a directory");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("Is a directory"));
		}
		// Second close() is idempotent no-op
		toDir.close();

		// Delegate throwing IOException on write(int), write(byte[]), flush(), close(), and RuntimeException on close()
		Path target = dir.toPath().resolve("out.txt");
		Path temp1 = Files.createTempFile(dir.toPath(), "t1-", ".tmp");
		NioAtomicOutputStream s1 = new NioAtomicOutputStream(target, temp1, new OutputStream() {
			@Override
			public void write(int b) throws IOException {
				throw new IOException("write1 fail");
			}
		});
		try {
			s1.write(1);
			fail("expected IOException");
		}
		catch (IOException expected) {
			assertEquals("write1 fail", expected.getMessage());
		}
		s1.close();
		assertFalse("temp file must be deleted after failed write", Files.exists(temp1));

		Path temp2 = Files.createTempFile(dir.toPath(), "t2-", ".tmp");
		NioAtomicOutputStream s2 = new NioAtomicOutputStream(target, temp2, new OutputStream() {
			@Override
			public void write(int b) {
			}

			@Override
			public void write(byte[] b, int off, int len) throws IOException {
				throw new IOException("writeArr fail");
			}

			@Override
			public void flush() throws IOException {
				throw new IOException("flush fail");
			}

			@Override
			public void close() throws IOException {
				throw new IOException("closeIo fail");
			}
		});
		try {
			s2.write(new byte[] { 1, 2 }, 0, 2);
			fail("expected IOException");
		}
		catch (IOException expected) {
			assertEquals("writeArr fail", expected.getMessage());
		}
		try {
			s2.flush();
			fail("expected IOException");
		}
		catch (IOException expected) {
			assertEquals("flush fail", expected.getMessage());
		}
		try {
			s2.close();
			fail("expected close IOException");
		}
		catch (IOException expected) {
			assertEquals("closeIo fail", expected.getMessage());
		}
		assertFalse(Files.exists(temp2));

		Path temp3 = Files.createTempFile(dir.toPath(), "t3-", ".tmp");
		NioAtomicOutputStream s3 = new NioAtomicOutputStream(target, temp3, new OutputStream() {
			@Override
			public void write(int b) {
			}

			@Override
			public void close() {
				throw new IllegalStateException("closeRuntime fail");
			}
		});
		try {
			s3.close();
			fail("expected RuntimeException");
		}
		catch (IllegalStateException expected) {
			assertEquals("closeRuntime fail", expected.getMessage());
		}
		assertFalse(Files.exists(temp3));

		// deleteTempQuietly failure when tempFile is a non-empty directory (both with and without primary error)
		Path nonEmptyTempDir = Files.createDirectory(dir.toPath().resolve("nonEmptyTmp"));
		Files.write(nonEmptyTempDir.resolve("child.txt"), "hi".getBytes(StandardCharsets.UTF_8));
		NioAtomicOutputStream s4 = new NioAtomicOutputStream(target, nonEmptyTempDir, new ByteArrayOutputStream());
		s4.abort();
		try {
			s4.close();
			fail("expected IOException deleting non-empty directory");
		}
		catch (IOException expected) {
			assertNotNull(expected);
		}

		// moveWithFallback across FileSystem boundary (host -> ZipFileSystem) triggers AtomicMoveNotSupportedException fallback!
		Path zipFile = dir.toPath().resolve("test.zip");
		try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipFile))) {
			zos.putNextEntry(new ZipEntry("a.txt"));
			zos.write("hello".getBytes(StandardCharsets.UTF_8));
			zos.closeEntry();
		}
		try (FileSystem zfs = FileSystems.newFileSystem(URI.create("jar:" + zipFile.toUri()), Collections.<String, Object>emptyMap())) {
			Path srcHost = Files.createTempFile(dir.toPath(), "mv-", ".tmp");
			Files.write(srcHost, "moved".getBytes(StandardCharsets.UTF_8));
			Path dstZip = zfs.getPath("/moved.txt");
			NioAtomicOutputStream.moveWithFallback(srcHost, dstZip);
			assertTrue(Files.exists(dstZip));
			assertFalse(Files.exists(srcHost));
		}

		// NioSandboxSupport & NioToolFileSystem edge cases
		assertEquals(".", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), null, ""));
		assertEquals("base", NioSandboxSupport.resolveUnjailed(FileSystems.getDefault(), "base", ""));
		assertNull(NioSandboxSupport.parentUnjailed(FileSystems.getDefault(), "single"));
		assertEquals("", NioSandboxSupport.fileNameUnjailed(FileSystems.getDefault(), "/"));
		assertFalse(NioSandboxSupport.endsWithNonRootSeparator("/"));
		assertTrue(NioSandboxSupport.endsWithNonRootSeparator("a\\"));
		assertTrue(NioSandboxSupport.relativizeChrootedChild(dir.toPath(), dir.toPath().resolve("sub")).equals("/sub"));
		try {
			NioSandboxSupport.resolveChrooted(dir.toPath(), dir.toPath().toRealPath(), "/", "C:foo", false, false);
			fail("expected InvalidPathException for drive qualifier");
		}
		catch (InvalidPathException expected) {
			assertTrue(expected.getMessage().contains("Windows drive"));
		}

		// Not a valid ZIP archive -> ProviderNotFoundException translated to IOException
		Path badZip = dir.toPath().resolve("not_a_zip.txt");
		Files.write(badZip, "plain text".getBytes(StandardCharsets.UTF_8));
		try {
			NioToolFileSystem.openZipArchive(badZip);
			fail("expected IOException for invalid zip archive");
		}
		catch (IOException expected) {
			assertNotNull(expected);
		}

		// Closed ZipFileSystem operations hit ClosedFileSystemException translation
		NioToolFileSystem zipToolFs = NioToolFileSystem.openZipArchive(zipFile);
		List<String> zipEntries = zipToolFs.list("/");
		assertFalse(zipEntries.isEmpty());
		zipToolFs.close();
		zipToolFs.close(); // idempotent
		try {
			zipToolFs.openInputStream("/a.txt");
			fail("expected IOException on closed ZipFileSystem");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("closed"));
		}
		try {
			zipToolFs.list("/");
			fail("expected IOException on closed ZipFileSystem");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("closed"));
		}

		// NioToolFileSystem: workingDirectory FileSystem mismatch -> IllegalArgumentException
		try (FileSystem zfs2 = FileSystems.newFileSystem(URI.create("jar:" + zipFile.toUri()), Collections.<String, Object>emptyMap())) {
			try {
				NioToolFileSystem.of(FileSystems.getDefault(), zfs2.getPath("/"));
				fail("expected IllegalArgumentException for mismatched FileSystem");
			}
			catch (IllegalArgumentException expected) {
				assertTrue(expected.getMessage().contains("different FileSystem"));
			}
		}

		// NioToolFileSystem chrooted: non-directory root, atomic writes, delete
		try {
			NioToolFileSystem.chrooted(badZip);
			fail("expected IOException for non-directory sandbox root");
		}
		catch (IOException expected) {
			assertTrue(expected.getMessage().contains("not an existing directory"));
		}
		try (NioToolFileSystem chroot = NioToolFileSystem.chrooted(dir.toPath(), false, true)) {
			try (Writer w = chroot.openWriter("/w.txt", null)) {
				w.write("ok");
			}
			assertTrue(chroot.exists("/w.txt"));
			chroot.delete("/w.txt");
			assertFalse(chroot.exists("/w.txt"));
		}

		// NioSandboxSupport exception wrapper parity
		assertTrue(NioSandboxSupport.wrapNotFound("p", new NoSuchFileException("p")).getCause() instanceof NoSuchFileException);
		assertTrue(NioSandboxSupport.wrapReadOnly("p", new ReadOnlyFileSystemException()) instanceof AccessDeniedException);
	}

	@Test
	public void testErrorManagerFormatsPanicAndVfsDisplayFileName() throws IOException {
		ErrorQueue eq = new ErrorQueue();
		Tool tool = ToolTestSupport.newQuietTool(eq);
		ErrorManager errMgr = tool.errMgr;

		// Same format short-circuit
		errMgr.setFormat("antlr");
		errMgr.setFormat("antlr");

		// Unknown format falls back cleanly to default "antlr" (capture System.err)
		ToolTestSupport.StdCapture cap = new ToolTestSupport.StdCapture();
		try {
			errMgr.setFormat("nonexistent_format_xyz");
			assertTrue(cap.err().contains("no such message format file"));

			// rawError(msg, throwable)
			ErrorManager.rawError("raw test", new RuntimeException("boom"));
			assertTrue(cap.err().contains("raw test"));

			// panic(ErrorType, args...) throws Error (both default multi-line & single-line "gnu" format)
			errMgr.setFormat("gnu");
			try {
				errMgr.panic(ErrorType.INTERNAL_ERROR, "panic detail\nline2");
				fail("expected Error from panic()");
			}
			catch (Error expected) {
				assertEquals("ANTLR ErrorManager panic", expected.getMessage());
			}
			assertTrue(cap.err().replace("\r", "").contains("panic detail line2"));
			assertFalse(cap.err().contains("panic detail\nline2"));

			// Custom incomplete .stg format via TCCL exercises verifyFormat() missing location/message/report + fallback to antlr
			ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
			try {
				final byte[] emptyStg = "wantsSingleLineMessage() ::= \"false\"\n".getBytes(StandardCharsets.UTF_8);
				ClassLoader cl = new ClassLoader(prevCl) {
					@Override
					public URL getResource(String name) {
						if ("org/antlr/v4/tool/templates/messages/formats/incomplete_cov.stg".equals(name)) {
							try {
								return new URL("memory", "localhost", 0, "/incomplete_cov.stg", new URLStreamHandler() {
									@Override
									protected URLConnection openConnection(URL u) {
										return new URLConnection(u) {
											@Override public void connect() {}
											@Override public InputStream getInputStream() {
												return new ByteArrayInputStream(emptyStg);
											}
										};
									}
								});
							}
							catch (IOException e) {
								throw new RuntimeException(e);
							}
						}
						return super.getResource(name);
					}
				};
				Thread.currentThread().setContextClassLoader(cl);
				errMgr.setFormat("incomplete_cov");
				assertTrue(cap.err().contains("Format template 'location' not found"));
				assertTrue(cap.err().contains("Format template 'message' not found"));
				assertTrue(cap.err().contains("Format template 'report' not found"));
			}
			finally {
				Thread.currentThread().setContextClassLoader(prevCl);
			}
		}
		finally {
			cap.close();
		}

		// ERROR_ONE_OFF deduplication: emitting twice increments errors only once
		int errsBefore = errMgr.errors;
		errMgr.emit(ErrorType.WARNING_TREATED_AS_ERROR, new ToolMessage(ErrorType.WARNING_TREATED_AS_ERROR));
		errMgr.emit(ErrorType.WARNING_TREATED_AS_ERROR, new ToolMessage(ErrorType.WARNING_TREATED_AS_ERROR));
		assertEquals(errsBefore + 1, errMgr.errors);

		// VFS fileName resolution including valid path & IllegalArgumentException catch (ErrorManager.java:129)
		MemoryToolFileSystem mem = MemoryToolFileSystem.builder().build();
		mem.createDirectories("/dir");
		try (Writer w = mem.openWriter("/dir/Test.g4", "UTF-8")) {
			w.write("grammar Test; s : 'a';");
		}
		ToolFileSystem throwingFs = new ToolFileSystem() {
			@Override public String toAbsolutePath(String p) { return mem.toAbsolutePath(p); }
			@Override public String resolve(String b, String c) { return mem.resolve(b, c); }
			@Override public String parent(String p) { return mem.parent(p); }
			@Override public String fileName(String p) { return mem.fileName(p); }
			@Override public boolean isAbsolute(String p) { return mem.isAbsolute(p); }
			@Override public boolean exists(String p) {
				if ("<string>".equals(p)) {
					throw new IllegalArgumentException("synthetic non-path");
				}
				return mem.exists(p);
			}
			@Override public boolean isDirectory(String p) { return mem.isDirectory(p); }
			@Override public void createDirectories(String p) throws IOException { mem.createDirectories(p); }
			@Override public InputStream openInputStream(String p) throws IOException { return mem.openInputStream(p); }
			@Override public OutputStream openOutputStream(String p) throws IOException { return mem.openOutputStream(p); }
			@Override public Writer openWriter(String p, String enc) throws IOException { return mem.openWriter(p, enc); }
			@Override public List<String> list(String p) throws IOException { return mem.list(p); }
		};
		Tool vfsTool = new Tool(null, throwingFs);
		String renderedVfs = vfsTool.errMgr.getMessageTemplate(
			new GrammarSemanticsMessage(ErrorType.INTERNAL_ERROR, "/dir/Test.g4", null, "msg")).render();
		assertTrue(renderedVfs.contains("Test.g4"));
		String renderedNonPath = vfsTool.errMgr.getMessageTemplate(
			new GrammarSemanticsMessage(ErrorType.INTERNAL_ERROR, "<string>", null, "msg")).render();
		assertTrue(renderedNonPath.contains("<string>"));
		assertNotNull(vfsTool.errMgr.getLocationFormat());
		assertNotNull(vfsTool.errMgr.getMessageFormat());
		assertNotNull(vfsTool.errMgr.getReportFormat(ErrorSeverity.WARNING));
	}

	@Test
	public void testErrorManagerCorruptMissingFormatAndTransformPipelineModeMerge() throws Exception {
		// 1. ErrorManager remaining lines & branches:
		//    - L183: getLoadedFormat() when format == null && !pendingDefaultAntlrFormat
		//    - L376: setFormat(null) + repeat setFormat("gnu") when format != null
		//    - L403: resolveFormatResource with TCCL == null
		//    - L412-415: corrupt .stg syntax triggers ErrorFormatLoader.hasInitErrors -> rawError + panic()
		//    - L187-189: missing default antlr.stg via child-first ClassLoader
		Tool emTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		ErrorManager freshEm = new ErrorManager(emTool);
		try {
			freshEm.getLocationFormat(); // format == null && pendingDefaultAntlrFormat == false (L183)
			fail("expected NullPointerException on uninitialized ErrorManager");
		}
		catch (NullPointerException expected) {
			assertNotNull(expected);
		}
		freshEm.setFormat("gnu");
		freshEm.setFormat("gnu"); // format != null short-circuit on L376

		ClassLoader prevCl = Thread.currentThread().getContextClassLoader();
		ToolTestSupport.StdCapture cap = new ToolTestSupport.StdCapture();
		try {
			freshEm.setFormat(null); // L376 formatName == null
			Thread.currentThread().setContextClassLoader(null); // L403 cl == null
			freshEm.setFormat("vs2005");
			assertNotNull(freshEm.getLocationFormat());

			// Corrupt STG syntax triggers L412-415
			final byte[] corruptStg = "location(file) ::= <<unterminated".getBytes(StandardCharsets.UTF_8);
			ClassLoader badStgCl = new ClassLoader(prevCl) {
				@Override
				public URL getResource(String name) {
					if ("org/antlr/v4/tool/templates/messages/formats/corrupt_cov.stg".equals(name)) {
						try {
							return new URL("memory", "localhost", 0, "/corrupt_cov.stg", new URLStreamHandler() {
								@Override
								protected URLConnection openConnection(URL u) {
									return new URLConnection(u) {
										@Override public void connect() {}
										@Override public InputStream getInputStream() {
											return new ByteArrayInputStream(corruptStg);
										}
									};
								}
							});
						}
						catch (IOException e) {
							throw new RuntimeException(e);
						}
					}
					return super.getResource(name);
				}
			};
			Thread.currentThread().setContextClassLoader(badStgCl);
			try {
				freshEm.setFormat("corrupt_cov");
				fail("expected ANTLR ErrorManager panic on corrupt_cov.stg");
			}
			catch (Error expected) {
				assertEquals("ANTLR ErrorManager panic", expected.getMessage());
			}
			assertTrue(cap.err().contains("ANTLR installation corrupted"));
			assertTrue(ErrorFormatLoader.hasInitErrors(freshEm));

			// Child-first ClassLoader hiding default antlr.stg hits L187-189
			Thread.currentThread().setContextClassLoader(null);
			ClassLoader missingAntlrCl = new ClassLoader(ErrorManager.class.getClassLoader()) {
				@Override
				protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
					if ("org.antlr.v4.tool.ErrorManager".equals(name)) {
						try (InputStream in = getParent().getResourceAsStream("org/antlr/v4/tool/ErrorManager.class")) {
							ByteArrayOutputStream baos = new ByteArrayOutputStream();
							byte[] buf = new byte[4096];
							int r;
							while ((r = in.read(buf)) >= 0) baos.write(buf, 0, r);
							byte[] bytes = baos.toByteArray();
							Class<?> c = defineClass(name, bytes, 0, bytes.length,
								ErrorManager.class.getProtectionDomain());
							if (resolve) resolveClass(c);
							return c;
						}
						catch (IOException e) {
							throw new ClassNotFoundException(name, e);
						}
					}
					return super.loadClass(name, resolve);
				}

				@Override
				public URL getResource(String name) {
					if ("org/antlr/v4/tool/templates/messages/formats/antlr.stg".equals(name)) {
						return null;
					}
					return super.getResource(name);
				}
			};
			Class<?> emCls = missingAntlrCl.loadClass("org.antlr.v4.tool.ErrorManager");
			Object isolatedEm = emCls.getConstructor(Tool.class).newInstance(emTool);
			emCls.getMethod("setFormat", String.class).invoke(isolatedEm, "antlr");
			try {
				emCls.getMethod("getLocationFormat").invoke(isolatedEm);
				fail("expected panic when antlr.stg is missing");
			}
			catch (java.lang.reflect.InvocationTargetException expected) {
				assertTrue(expected.getCause() instanceof Error);
				assertTrue(cap.err().contains("cannot find ANTLR messages format file"));
			}
		}
		finally {
			Thread.currentThread().setContextClassLoader(prevCl);
			cap.close();
		}

		// 2. GrammarTransformPipeline: imported modes merged into existing root mode (L401)
		//    plus TEMPLATE_ARGS-only PARAM_UNKNOWN (L90) and empty RULES extractImplicitLexer (L554)
		File mDir = tmp.newFolder("impModes");
		File impLex = new File(mDir, "ImpM.g4");
		Files.write(impLex.toPath(), (
			"lexer grammar ImpM;\n" +
			"A : 'a' ;\n" +
			"mode M1;\n" +
			"M1_IMP : 'x' ;\n" +
			"mode M2;\n" +
			"M2_IMP : 'y' ;\n").getBytes(StandardCharsets.UTF_8));
		File rootLex = new File(mDir, "RootM.g4");
		Files.write(rootLex.toPath(), (
			"lexer grammar RootM;\n" +
			"import ImpM;\n" +
			"B : 'b' ;\n" +
			"mode M0;\n" +
			"M0_R : '0' ;\n" +
			"mode M1;\n" +
			"M1_R : '1' ;\n").getBytes(StandardCharsets.UTF_8));
		Tool mTool = ToolTestSupport.newQuietTool(new ErrorQueue());
		mTool.libDirectory = mDir.getAbsolutePath();
		Grammar mG = mTool.loadGrammar(rootLex.getAbsolutePath());
		assertNotNull(mG.ast);

		// PARAM_UNKNOWN with TEMPLATE_ARGS only (no RULE_PARAMS -> L90) and empty RULES (L85, L554)
		GrammarRootAST callOnlyAst = mTool.parse("CallOnly.g4", new ANTLRStringStream(
			"grammar CallOnly; options { stdMacros = true; } s : separatedList<ID, ','> ; ID : [a-z]+ ;"));
		callOnlyAst.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		Grammar callOnlyG = mTool.createGrammar(callOnlyAst);
		new GrammarTransformPipeline(callOnlyG, mTool).process();
		assertNotNull(callOnlyG.ast);

		GrammarRootAST emptyRulesAst = mTool.parse("EmptyComb.g4", new ANTLRStringStream("grammar EmptyComb; s : 'a' ;"));
		((org.antlr.v4.tool.ast.GrammarAST) emptyRulesAst.getFirstChildWithType(org.antlr.v4.parse.ANTLRParser.RULES)).deleteChild(0);
		emptyRulesAst.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		Grammar emptyCombG = mTool.createGrammar(emptyRulesAst);
		GrammarTransformPipeline emptyPipe = new GrammarTransformPipeline(emptyCombG, mTool);
		emptyPipe.process();
		assertNull(emptyPipe.extractImplicitLexer(emptyCombG));

		// PARAM_UNKNOWN when RULES child is missing altogether (L85) & PARAM_UNKNOWN import into PARAM_PRESENT root (L287)
		GrammarRootAST noRulesAst = mTool.parse("NoRulesC.g4", new ANTLRStringStream("grammar NoRulesC; s : 'a' ;"));
		for (int i = noRulesAst.getChildCount() - 1; i >= 0; i--) {
			if (noRulesAst.getChild(i).getType() == org.antlr.v4.parse.ANTLRParser.RULES) {
				noRulesAst.deleteChild(i);
			}
		}
		noRulesAst.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		new GrammarTransformPipeline(mTool.createGrammar(noRulesAst), mTool).process();
		File impU2 = new File(mDir, "ImpU2.g4");
		Files.write(impU2.toPath(), "grammar ImpU2; r2 : 'q' ;".getBytes(StandardCharsets.UTF_8));
		File rootP2 = new File(mDir, "RootP2.g4");
		Files.write(rootP2.toPath(), "grammar RootP2; import ImpU2; t<X> : X ; s : t<'a'> | r2 ;".getBytes(StandardCharsets.UTF_8));
		GrammarRootAST rp2Ast = mTool.parseGrammar(rootP2.getAbsolutePath());
		Grammar rp2G = mTool.createGrammar(rp2Ast);
		rp2G.fileName = rootP2.getAbsolutePath();
		rp2G.loadImportedGrammars();
		rp2Ast.parameterizedState = GrammarRootAST.PARAM_PRESENT;
		rp2G.getAllImportedGrammars().get(0).ast.parameterizedState = GrammarRootAST.PARAM_UNKNOWN;
		new GrammarTransformPipeline(rp2G, mTool).process();
		assertEquals(GrammarRootAST.PARAM_PRESENT, rp2Ast.parameterizedState);
	}
}
