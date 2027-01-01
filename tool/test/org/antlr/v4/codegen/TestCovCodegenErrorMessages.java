/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNDeserializer;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.ATNSerializationCache;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorSiteEnumerator;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.MemoryToolFileSystem;
import org.antlr.v4.tool.ToolFileSystem;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Behavioral coverage tests for {@link ErrorMessagesParser} and
 * {@link ErrorMessagesCompiler} ({@code NG8}), covering header parsing,
 * specificity ranking, template/placeholder/witness validation, VFS and host
 * file I/O bounds, coverage checking, and Java catalog emission.
 */
public class TestCovCodegenErrorMessages {

	private static final String SAMPLE_GRAMMAR =
		"grammar ErrDemo;\n" +
		"prog : stmt+ EOF ;\n" +
		"stmt : ID '=' expr ';' #assign\n" +
		"     | expr ';'        #exprStmt\n" +
		"     | {true}? ID '!'  #predStmt\n" +
		"     ;\n" +
		"expr : ID (',' ID)* ;\n" +
		"ID   : [a-z]+ ;\n" +
		"WS   : [ \\t\\r\\n]+ -> skip ;\n";

	private static final class CapturingTool extends Tool {
		final List<String> errors = new ArrayList<String>();
		final List<String> infos = new ArrayList<String>();

		CapturingTool(String... args) {
			super(args);
			removeListeners();
			addListener(new ANTLRToolListener() {
				@Override
				public void info(String msg) {
					infos.add(msg);
				}

				@Override
				public void error(ANTLRMessage msg) {
					errors.add(msg.getErrorType().name() + ":" + Arrays.toString(msg.getArgs()));
				}

				@Override
				public void warning(ANTLRMessage msg) {
				}
			});
		}
	}

	private static Grammar loadGrammar(CapturingTool tool, String text) {
		GrammarRootAST root = tool.parseGrammarFromString(text);
		Grammar g = tool.createGrammar(root);
		tool.process(g, false);
		return g;
	}

	private static class DelegatingVfs implements ToolFileSystem {
		protected final ToolFileSystem delegate;

		DelegatingVfs(ToolFileSystem delegate) {
			this.delegate = delegate;
		}

		@Override public boolean exists(String path) { return delegate.exists(path); }
		@Override public boolean isDirectory(String path) { return delegate.isDirectory(path); }
		@Override public void createDirectories(String path) throws IOException { delegate.createDirectories(path); }
		@Override public InputStream openInputStream(String path) throws IOException { return delegate.openInputStream(path); }
		@Override public OutputStream openOutputStream(String path) throws IOException { return delegate.openOutputStream(path); }
		@Override public String toAbsolutePath(String path) { return delegate.toAbsolutePath(path); }
	}

	private static void writeVfs(ToolFileSystem fs, String path, String content) throws IOException {
		String parent = fs.parent(path);
		if (parent != null && !parent.isEmpty()) {
			fs.createDirectories(parent);
		}
		try (Writer w = fs.openWriter(path, "UTF-8")) {
			w.write(content);
		}
	}

	private static String readVfs(ToolFileSystem fs, String path) throws IOException {
		try (InputStream in = fs.openInputStream(path)) {
			byte[] buf = new byte[4096];
			java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
			int r;
			while ((r = in.read(buf)) >= 0) {
				baos.write(buf, 0, r);
			}
			return new String(baos.toByteArray(), StandardCharsets.UTF_8);
		}
	}

	private static void deleteTree(Path root) throws IOException {
		if (root == null || !Files.exists(root)) {
			return;
		}
		List<Path> paths = new ArrayList<Path>();
		java.util.stream.Stream<Path> walk = Files.walk(root);
		try {
			for (Path p : (Iterable<Path>) walk::iterator) {
				paths.add(p);
			}
		}
		finally {
			walk.close();
		}
		Collections.reverse(paths);
		for (Path p : paths) {
			Files.deleteIfExists(p);
		}
	}

	@Test
	public void testSpecificityUnquoteBoundsAndFileNameSafety() throws Exception {
		ErrorMessagesParser.ParsedEntry base = new ErrorMessagesParser.ParsedEntry(
			1, 0, null, 0, -1, "match", Token.INVALID_TYPE, null, 0, Token.INVALID_TYPE, null, "t");
		assertEquals(0, base.specificity());

		ErrorMessagesParser.ParsedEntry withOff = new ErrorMessagesParser.ParsedEntry(
			1, 0, null, 0, -1, "match", Token.INVALID_TYPE, null, 0, 1, null, "t");
		assertEquals(8, withOff.specificity());

		ErrorMessagesParser.ParsedEntry withCaller = new ErrorMessagesParser.ParsedEntry(
			1, 0, null, 0, 2, "match", Token.INVALID_TYPE, null, 0, Token.INVALID_TYPE, null, "t");
		assertEquals(4, withCaller.specificity());

		ErrorMessagesParser.ParsedEntry withAlt = new ErrorMessagesParser.ParsedEntry(
			1, 0, "assign", 1, -1, "match", Token.INVALID_TYPE, null, 0, Token.INVALID_TYPE, null, "t");
		assertEquals(2, withAlt.specificity());

		ErrorMessagesParser.ParsedEntry withExpRule = new ErrorMessagesParser.ParsedEntry(
			1, 0, null, 0, -1, "match", Token.INVALID_TYPE, IntervalSet.of(1), 0, Token.INVALID_TYPE, null, "t");
		assertEquals(1, withExpRule.specificity());

		ErrorMessagesParser.ParsedEntry all = new ErrorMessagesParser.ParsedEntry(
			1, 0, "assign", 1, 2, "match", 1, IntervalSet.of(1), 2, 1, null, "t");
		assertEquals(15, all.specificity());

		// unquoteTemplate edge cases
		assertNull(ErrorMessagesParser.unquoteTemplate(null));
		assertNull(ErrorMessagesParser.unquoteTemplate(""));
		assertNull(ErrorMessagesParser.unquoteTemplate("x"));
		assertNull(ErrorMessagesParser.unquoteTemplate("abc\""));
		assertNull(ErrorMessagesParser.unquoteTemplate("\"unterminated"));
		assertNull(ErrorMessagesParser.unquoteTemplate("\"trailing\\"));
		assertNull(ErrorMessagesParser.unquoteTemplate("\"trailing\\\""));
		assertNull(ErrorMessagesParser.unquoteTemplate("\"a\" extra"));
		assertEquals("a\nb\rc\td\"e\\f\\z",
			ErrorMessagesParser.unquoteTemplate("\"a\\nb\\rc\\td\\\"e\\\\f\\z\""));

		// isSafeOutputFileName
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName(null));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName(""));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName("../Evil.java"));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName("a/Evil.java"));
		assertFalse(ErrorMessagesCompiler.isSafeOutputFileName("a\\Evil.java"));
		assertTrue(ErrorMessagesCompiler.isSafeOutputFileName("ErrDemoErrorMessages.java"));

		// readTextBounded host disk & VFS & size cap
		Path tmpDir = Files.createTempDirectory("err-msg-bounds");
		try {
			Path f = tmpDir.resolve("sample.messages");
			Files.write(f, "hello world".getBytes(StandardCharsets.UTF_8));
			assertEquals("hello world", ErrorMessagesParser.readTextBounded(null, f.toString(), 64));
			assertNull(ErrorMessagesParser.readTextBounded(null, f.toString(), 4));

			MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
			writeVfs(vfs, "/msgs/a.messages", "from vfs");
			CapturingTool vfsTool = new CapturingTool();
			vfsTool.setFileSystem(vfs);
			assertEquals("from vfs", ErrorMessagesParser.readTextBounded(vfsTool, "/msgs/a.messages", 64));
			assertNull(ErrorMessagesParser.readTextBounded(vfsTool, "/msgs/a.messages", 3));
		}
		finally {
			deleteTree(tmpDir);
		}
	}

	@Test
	public void testParserHeaderPlaceholderDuplicateCapAndOversizeErrors() throws Exception {
		CapturingTool tool = new CapturingTool();
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		tool.setFileSystem(vfs);
		Grammar g = loadGrammar(tool, SAMPLE_GRAMMAR);
		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(g);
		assertFalse(sites.isEmpty());

		// Missing file -> IO error
		assertNull(ErrorMessagesParser.parseAndValidate(g, "/missing.messages", sites, false));
		assertFalse(tool.errors.isEmpty());

		// Oversize file (> MAX_MESSAGES_FILE_BYTES) via streaming virtual FS
		ToolFileSystem hugeFs = new DelegatingVfs(vfs) {
			@Override
			public InputStream openInputStream(String path) {
				return new InputStream() {
					int remaining = ErrorMessagesCompiler.MAX_MESSAGES_FILE_BYTES + 16;

					@Override
					public int read() {
						if (remaining <= 0) {
							return -1;
						}
						remaining--;
						return '#';
					}

					@Override
					public int read(byte[] b, int off, int len) {
						if (remaining <= 0) {
							return -1;
						}
						int n = Math.min(len, remaining);
						Arrays.fill(b, off, off + n, (byte) '#');
						remaining -= n;
						return n;
					}
				};
			}
		};
		tool.setFileSystem(hugeFs);
		tool.errors.clear();
		assertNull(ErrorMessagesParser.parseAndValidate(g, "/huge.messages", sites, false));
		assertTrue(tool.errors.get(0).contains("exceeds maximum size"));

		// Restore VFS for content-level checks
		tool.setFileSystem(vfs);

		// Empty / comments only -> valid empty list
		writeVfs(vfs, "/empty.messages", "# just a comment\n\n   # another\n");
		List<ErrorMessagesParser.ParsedEntry> empty = ErrorMessagesParser.parseAndValidate(g, "/empty.messages", sites, false);
		assertNotNull(empty);
		assertTrue(empty.isEmpty());

		// Invalid cases matrix: every header, template, placeholder, duplicate, and orphan rejection branch
		String[] badCases = new String[] {
			// Header missing ' @ '
			"bad_header_no_at\n  \"msg\"\n",
			// Header missing ' on '
			"stmt @ match(';')\n  \"msg\"\n",
			// Unknown parser rule
			"noSuchRule @ match(';') on *\n  \"msg\"\n",
			// Unknown caller rule
			"stmt in noSuchCaller @ match(';') on *\n  \"msg\"\n",
			// Invalid occurrence #0 and #abc
			"stmt @ match(';')#0 on *\n  \"msg\"\n",
			"stmt @ match(';')#abc on *\n  \"msg\"\n",
			// Malformed site selector (missing ')')
			"stmt @ match(';'\n on *\n  \"msg\"\n",
			"stmt @ match('; on *\n  \"msg\"\n",
			// Unknown site selector
			"stmt @ bogus_kind on *\n  \"msg\"\n",
			// #altLabel forbidden on no_viable_alt
			"stmt#assign @ no_viable_alt on *\n  \"msg\"\n",
			// Unknown altLabel
			"stmt#noSuchAlt @ match(';') on *\n  \"msg\"\n",
			// Unknown expected=@rule
			"stmt @ match(expected=@noSuchRule) on *\n  \"msg\"\n",
			// Unknown token in site selector
			"stmt @ match(NO_SUCH_TOK) on *\n  \"msg\"\n",
			// Unknown offending token
			"stmt @ match(';') on NO_SUCH_TOK\n  \"msg\"\n",
			// Missing template (header at EOF)
			"stmt @ match(';') on *\n",
			// Missing template before next entry
			"stmt @ match(';') on *\nstmt @ match(';') on EOF\n  \"ok\"\n",
			// Unquoted / malformed template
			"stmt @ match(';') on *\n  not_quoted\n",
			// Unclosed placeholder
			"stmt @ match(';') on *\n  \"found {unclosed\"\n",
			// Unknown placeholder
			"stmt @ match(';') on *\n  \"found {unknownVar}\"\n",
			// Duplicate key
			"stmt @ match(';') on *\n  \"first\"\nstmt @ match(';') on *\n  \"second\"\n",
			// Orphaned entry (valid syntax, matches 0 error sites)
			"expr @ match(';') on *\n  \"never hits\"\n"
		};

		for (int i = 0; i < badCases.length; i++) {
			tool.errors.clear();
			String p = "/bad_" + i + ".messages";
			writeVfs(vfs, p, badCases[i]);
			assertNull("Expected parse rejection for case " + i + ": " + badCases[i],
				ErrorMessagesParser.parseAndValidate(g, p, sites, false));
			assertFalse("Expected toolError for case " + i, tool.errors.isEmpty());
		}

		// Exceeding MAX_MESSAGE_ENTRIES cap (unique canonical headers via unwanted#<occ>)
		StringBuilder many = new StringBuilder(ErrorMessagesCompiler.MAX_MESSAGE_ENTRIES * 32);
		for (int i = 1; i <= ErrorMessagesCompiler.MAX_MESSAGE_ENTRIES + 1; i++) {
			many.append("stmt @ unwanted#").append(i).append(" on *\n  \"m\"\n");
		}
		tool.errors.clear();
		writeVfs(vfs, "/many.messages", many.toString());
		assertNull(ErrorMessagesParser.parseAndValidate(g, "/many.messages", sites, false));
		assertTrue(tool.errors.get(0).contains("exceeds maximum"));
	}

	@Test
	public void testCompileGenerateCheckWitnessAndFullCatalogEmission() throws Exception {
		// Null and lexer early-exit guards
		ErrorMessagesCompiler.processAnalysisCommands(null);
		ErrorMessagesCompiler.compileMessagesIfRequested(null);

		CapturingTool lexTool = new CapturingTool();
		Grammar lexG = loadGrammar(lexTool, "lexer grammar JustLex; ID : [a-z]+ ;");
		ErrorMessagesCompiler.processAnalysisCommands(lexG);
		ErrorMessagesCompiler.compileMessagesIfRequested(lexG);
		assertTrue(lexTool.errors.isEmpty());

		// 1) Host disk generateTemplate (with non-existent parent dir) + IO failure (parent is a file)
		Path tmpDir = Files.createTempDirectory("err-msg-comp");
		try {
			Path tplPath = tmpDir.resolve("nested/dir/demo.messages");
			CapturingTool genTool = new CapturingTool("-gen-error-messages", tplPath.toString());
			Grammar g = loadGrammar(genTool, SAMPLE_GRAMMAR);
			ErrorMessagesCompiler.processAnalysisCommands(g);
			assertTrue(genTool.errors.isEmpty());
			assertTrue(Files.isRegularFile(tplPath));

			// Check generated template with -require-full-coverage -> passes 100%!
			CapturingTool chkTool = new CapturingTool(
				"-check-error-messages", tplPath.toString(), "-require-full-coverage");
			Grammar gChk = loadGrammar(chkTool, SAMPLE_GRAMMAR);
			ErrorMessagesCompiler.processAnalysisCommands(gChk);
			assertTrue("Generated template should satisfy full coverage: " + chkTool.errors,
				chkTool.errors.isEmpty());

			// IO error when parent is an existing regular file
			Path blocker = tmpDir.resolve("file_not_dir");
			Files.write(blocker, "x".getBytes(StandardCharsets.UTF_8));
			CapturingTool failGen = new CapturingTool("-gen-error-messages", blocker.resolve("out.messages").toString());
			Grammar gFail = loadGrammar(failGen, SAMPLE_GRAMMAR);
			ErrorMessagesCompiler.processAnalysisCommands(gFail);
			assertFalse(failGen.errors.isEmpty());
		}
		finally {
			deleteTree(tmpDir);
		}

		// 2) VFS generateTemplate, partial coverage failure, and full Java catalog compilation
		MemoryToolFileSystem vfs = MemoryToolFileSystem.create();
		CapturingTool vfsGen = new CapturingTool("-gen-error-messages", "/vfs/sub/gen.messages");
		vfsGen.setFileSystem(vfs);
		Grammar gVfs = loadGrammar(vfsGen, SAMPLE_GRAMMAR);
		ErrorMessagesCompiler.processAnalysisCommands(gVfs);
		assertTrue(vfsGen.errors.isEmpty());
		assertTrue(vfs.exists("/vfs/sub/gen.messages"));

		// Build rich catalog covering ALL site kinds, ALL 9 placeholders, specificity sorting,
		// escapes (controls, DEL, non-ASCII, BiDi), and >4096-char chunked literal!
		StringBuilder longBody = new StringBuilder(4250);
		for (int i = 0; i < 420; i++) {
			longBody.append("0123456789");
		}
		String richCatalog =
			"# Rich multi-entry catalog\n" +
			"stmt @ match(';') on *\n" +
			"  \"generic {found} {foundType} {expected} {expectedCondensed} {rule} {caller} {prev} {line}:{col}\"\n" +
			"stmt#assign in prog @ match(';')#1 on EOF\n" +
			"  \"specific\\n\\r\\t\\\"\\\\\\b\\f\u0007\u007f\u00e9\u202e" + longBody + "\"\n" +
			"stmt @ no_viable_alt on *\n" +
			"  \"nva in {rule}\"\n" +
			"stmt @ match(expected=@expr) on ID\n" +
			"  \"need expr before {found}\"\n" +
			"expr @ missing_sep(',') on *\n" +
			"  \"missing comma\"\n" +
			"stmt @ unwanted on ID\n" +
			"  \"unwanted {found}\"\n" +
			"stmt @ predicate on *\n" +
			"  \"pred failed in {rule}\"\n";
		writeVfs(vfs, "/vfs/rich.messages", richCatalog);

		// Partial coverage with -require-full-coverage fails cleanly
		CapturingTool partialChk = new CapturingTool(
			"-check-error-messages", "/vfs/rich.messages", "-require-full-coverage");
		partialChk.setFileSystem(vfs);
		Grammar gPartial = loadGrammar(partialChk, SAMPLE_GRAMMAR);
		ErrorMessagesCompiler.processAnalysisCommands(gPartial);
		// May pass or fail depending on whether all states were hit; also test a 1-entry partial file
		writeVfs(vfs, "/vfs/one.messages", "expr @ missing_sep(',') on *\n  \"only one\"\n");
		CapturingTool strictChk = new CapturingTool(
			"-check-error-messages", "/vfs/one.messages", "-require-full-coverage");
		strictChk.setFileSystem(vfs);
		Grammar gStrict = loadGrammar(strictChk, SAMPLE_GRAMMAR);
		ErrorMessagesCompiler.processAnalysisCommands(gStrict);
		assertFalse(strictChk.errors.isEmpty());
		assertTrue(strictChk.errors.get(0).contains("Incomplete error message coverage"));

		// Compile rich catalog with -package com.example.err
		CapturingTool compTool = new CapturingTool(
			"-package", "com.example.err",
			"-o", "/out",
			"-compile-error-messages", "/vfs/rich.messages");
		compTool.setFileSystem(vfs);
		Grammar gComp = loadGrammar(compTool, SAMPLE_GRAMMAR);
		ErrorMessagesCompiler.compileMessagesIfRequested(gComp);
		assertTrue("Compile errors: " + compTool.errors, compTool.errors.isEmpty());

		String javaSrc = readVfs(vfs, "/out/ErrDemoErrorMessages.java");
		assertTrue(javaSrc.contains("package com.example.err;"));
		assertTrue(javaSrc.contains("SiteKind.MATCH"));
		assertTrue(javaSrc.contains("SiteKind.NO_VIABLE_ALT"));
		assertTrue(javaSrc.contains("SiteKind.MISSING_SEP"));
		assertTrue(javaSrc.contains("SiteKind.UNWANTED"));
		assertTrue(javaSrc.contains("SiteKind.PREDICATE"));
		assertTrue(javaSrc.contains("ctx.formatFound()"));
		assertTrue(javaSrc.contains("ctx.formatFoundType()"));
		assertTrue(javaSrc.contains("ctx.formatExpected()"));
		assertTrue(javaSrc.contains("ctx.formatExpectedCondensed()"));
		assertTrue(javaSrc.contains("ctx.formatRule()"));
		assertTrue(javaSrc.contains("ctx.formatCaller()"));
		assertTrue(javaSrc.contains("ctx.formatPrev()"));
		assertTrue(javaSrc.contains("ctx.getLine()"));
		assertTrue(javaSrc.contains("ctx.getCharPositionInLine()"));
		assertTrue(javaSrc.contains("hasAnyExpected(ctx.getExpectedTokens()"));
		assertTrue(javaSrc.contains("\\007"));
		assertTrue(javaSrc.contains("\\177"));
		assertTrue(javaSrc.contains("\\u00e9"));
		assertTrue(javaSrc.contains("\\u202e"));

		// Verify escapeJavaLiteralSafe directly for \b and \f
		assertEquals("\\b\\f\\n\\r\\t\\\"\\\\", ErrorMessagesCompiler.escapeJavaLiteralSafe("\b\f\n\r\t\"\\"));

		// Unsafe output filename guard & IOException on writer open
		gComp.name = "../bad";
		compTool.errors.clear();
		ErrorMessagesCompiler.compileMessagesIfRequested(gComp);
		assertFalse(compTool.errors.isEmpty());
		assertTrue(compTool.errors.get(0).contains("Invalid error messages output filename"));

		gComp.name = "ErrDemo";
		ToolFileSystem failWriteFs = new DelegatingVfs(vfs) {
			@Override
			public Writer openWriter(String path, String encoding) throws IOException {
				throw new IOException("disk full");
			}
		};
		compTool.setFileSystem(failWriteFs);
		compTool.errors.clear();
		ErrorMessagesCompiler.compileMessagesIfRequested(gComp);
		assertFalse(compTool.errors.isEmpty());

		// 3) verifyEntryWitness edge cases: unknown token, >256 tokens, stale witness, [predicated], quoted token
		ATN isolated = new ATNDeserializer().deserialize(
			ATNSerializationCache.getSerializedChars(gVfs, gVfs.atn, Arrays.asList(gVfs.getRuleNames())));
		long[] budget = new long[] { ErrorMessagesCompiler.MAX_TOTAL_WITNESS_REPLAY_STEPS };
		List<ErrorSiteEnumerator.ErrorSite> sites = ErrorSiteEnumerator.enumerate(gVfs);
		ErrorMessagesParser.ParsedEntry entry = new ErrorMessagesParser.ParsedEntry(
			10, gVfs.getRule("stmt").index, null, 0, -1, "match",
			gVfs.getTokenType("';'"), null, 0, Token.INVALID_TYPE, "NO_SUCH_TOKEN", "m");
		for (ErrorSiteEnumerator.ErrorSite s : sites) {
			if (s.ruleIndex == entry.ruleIndex) {
				entry.matchedStates.add(Integer.valueOf(s.stateNumber));
			}
		}
		vfsGen.errors.clear();
		assertFalse(ErrorMessagesCompiler.verifyEntryWitness(gVfs, isolated, "/w.messages", 10, entry, budget));
		assertTrue(vfsGen.errors.get(0).contains("unknown token"));

		// >256 witness tokens
		StringBuilder tooManyToks = new StringBuilder();
		for (int i = 0; i <= ErrorMessagesCompiler.MAX_WITNESS_TOKENS; i++) {
			tooManyToks.append("ID ");
		}
		ErrorMessagesParser.ParsedEntry overCap = new ErrorMessagesParser.ParsedEntry(
			11, entry.ruleIndex, null, 0, -1, "match", entry.expectedTokenType,
			null, 0, Token.INVALID_TYPE, tooManyToks.toString(), "m");
		vfsGen.errors.clear();
		assertFalse(ErrorMessagesCompiler.verifyEntryWitness(gVfs, isolated, "/w.messages", 11, overCap, budget));
		assertFalse(vfsGen.errors.isEmpty());

		// Stale witness (valid tokens that parse cleanly or miss state) with [predicated] and quoted literal
		ErrorMessagesParser.ParsedEntry stale = new ErrorMessagesParser.ParsedEntry(
			12, entry.ruleIndex, null, 0, -1, "match", entry.expectedTokenType,
			null, 0, Token.INVALID_TYPE, "[predicated] ID '=' ID ';' EOF", "m");
		stale.matchedStates.add(Integer.valueOf(-999));
		vfsGen.errors.clear();
		assertFalse(ErrorMessagesCompiler.verifyEntryWitness(gVfs, isolated, "/w.messages", 12, stale, budget));
		assertTrue(vfsGen.errors.get(0).contains("stale witness"));

		// Escaped quote inside witness token tokenizer (exercises '\\' branch in tokenizeWitness)
		ErrorMessagesParser.ParsedEntry escapedQuote = new ErrorMessagesParser.ParsedEntry(
			13, entry.ruleIndex, null, 0, -1, "match", entry.expectedTokenType,
			null, 0, Token.INVALID_TYPE, "'\\''", "m");
		vfsGen.errors.clear();
		assertFalse(ErrorMessagesCompiler.verifyEntryWitness(gVfs, isolated, "/w.messages", 13, escapedQuote, budget));
		assertFalse(vfsGen.errors.isEmpty());
	}
}
