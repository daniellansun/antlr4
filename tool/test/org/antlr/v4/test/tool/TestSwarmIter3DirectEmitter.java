/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.unicode.UnicodeData;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.stringtemplate.v4.STGroup;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Golden byte-for-byte differential parity tests comparing
 * {@code DirectJavaCodeEmitter} against StringTemplate 4 ({@code Java.stg} /
 * {@code JavaSplitParser.stg}), eligibility guard tests, and {@code U1}
 * {@link UnicodeData} warm-hit / lazy {@code missingCache} verification.
 */
public class TestSwarmIter3DirectEmitter {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testFullFeatureMatrixByteIdentityMonolithicAndSplit() throws Exception {
		String grammar =
			"grammar KitchenSink;\n" +
			"options { TokenLabelType = CommonToken; }\n" +
			"@header { /* hdr */ }\n" +
			"@members { int count = 0; boolean ok() { return true; } }\n" +
			"start[int a, String b] returns [int r] locals [int loc = 1]\n" +
			"@init { $loc = $a; }\n" +
			"@after { $r = $loc + $a; }\n" +
			"  : t=ID ts+=ID* sub=item[1] subs+=item[2]+ e=expr\n" +
			"    { $r = $t.text.length() + $t.type + $t.line + $t.pos + $t.channel + $t.index + $t.int;\n" +
			"      count += ($sub.start != null && $sub.stop != null && $sub.text != null && $sub.ctx != null && $sub.parser != null) ? 1 : 0;\n" +
			"      count += ($start != null && $stop != null && $text != null && $ctx != null && $parser != null) ? 1 : 0;\n" +
			"      $loc = $sub.val; }\n" +
			"    notset=~(SEMI | COMMA) any=. EOF\n" +
			"  ;\n" +
			"catch[RuntimeException ex] { throw ex; }\n" +
			"finally { count++; }\n" +
			"item[int x] returns [int val]\n" +
			"  : {ok()}? ID { $val = $x + $start::a; $start::loc = 3; }\n" +
			"  | {ok()}?<fail='fixed msg'> INT { $val = 2; }\n" +
			"  | {ok()}?<fail={\"dyn \" + $x}> ('+' | '-' | '*') { $val = 3; }\n" +
			"  ;\n" +
			"expr\n" +
			"  : a=expr op=('*' | '/') b=expr  # MulDiv\n" +
			"  | a=expr op=('+' | '-') b=expr  # AddSub\n" +
			"  | '(' expr ')'                  # Parens\n" +
			"  | ID                            # IdExpr\n" +
			"  | INT                           # IntExpr\n" +
			"  ;\n" +
			"nongreedy\n" +
			"  : ID+? INT*? (SEMI | COMMA)?? EOF\n" +
			"  ;\n" +
			"SEMI  : ';' ;\n" +
			"COMMA : ',' ;\n" +
			"ID    : [a-zA-Z_][a-zA-Z0-9_]* ;\n" +
			"INT   : [0-9]+ ;\n" +
			"WS    : [ \\t\\r\\n]+ -> skip ;\n";

		File gFile = writeGrammar("KitchenSink.g4", grammar);
		assertByteIdenticalVsSt4(gFile, false, "-package", "org.example.gen", "-listener", "-visitor");
		assertByteIdenticalVsSt4(gFile, true, "-package", "org.example.gen", "-listener", "-visitor");
	}

	@Test
	public void testLexerModesChannelsActionsSempredsAndSplitTokenVocabByteIdentity() throws Exception {
		String lexerGrammar =
			"lexer grammar ModeLex;\n" +
			"channels { COMMENTS, DIRECTIVES }\n" +
			"@header { /* lex hdr */ }\n" +
			"@members { int depth = 0; boolean pred() { return depth >= 0; } }\n" +
			"OPEN  : '{' { depth++; } -> pushMode(INNER) ;\n" +
			"ID    : {pred()}? [a-z]+ ;\n" +
			"CMT   : '//' ~[\\r\\n]* -> channel(COMMENTS) ;\n" +
			"WS    : [ \\t\\r\\n]+ -> skip ;\n" +
			"mode INNER;\n" +
			"CLOSE : '}' { depth--; } -> popMode ;\n" +
			"WORD  : [a-z0-9]+ ;\n" +
			"IWS   : [ \\t]+ -> skip ;\n";

		File lexFile = writeGrammar("ModeLex.g4", lexerGrammar);
		assertByteIdenticalVsSt4(lexFile, false, "-package", "org.example.lex");

		// Generate ModeLex.tokens first, then verify split parser grammar with tokenVocab
		File tokDir = tmp.newFolder("tokdir");
		runTool(lexFile, tokDir, false, false, "-package", "org.example.lex");

		String parserGrammar =
			"parser grammar ModePar;\n" +
			"options { tokenVocab = ModeLex; contextSuperClass = org.antlr.v4.runtime.ParserRuleContext; }\n" +
			"doc : (ID | OPEN WORD* CLOSE)+ EOF ;\n";
		File parFile = writeGrammar("ModePar.g4", parserGrammar);
		assertByteIdenticalVsSt4(parFile, false, "-lib", tokDir.getAbsolutePath(), "-listener", "-visitor");
		assertByteIdenticalVsSt4(parFile, true, "-lib", tokDir.getAbsolutePath(), "-listener", "-visitor");
	}

	@Test
	public void testLeftRecursiveListLabelsAndAllowListedSempredsByteIdentity() throws Exception {
		String grammar =
			"grammar LrAndPred;\n" +
			"prog : e EOF ;\n" +
			"e : xs+=e ',' xs+=e # CommaList\n" +
			"  | e '+' e         # Plus\n" +
			"  | {_input.LA(1) == ID}? ID # GuardedId\n" +
			"  | INT             # Num\n" +
			"  ;\n" +
			"ID  : [a-z]+ ;\n" +
			"INT : [0-9]+ ;\n" +
			"WS  : [ \\t\\r\\n]+ -> skip ;\n";

		File gFile = writeGrammar("LrAndPred.g4", grammar);
		assertByteIdenticalVsSt4(gFile, false, "-listener", "-visitor");
		assertByteIdenticalVsSt4(gFile, true, "-listener", "-visitor");
	}

	@Test
	public void testEligibilityGuardsRejectDebugAndCustomSubclasses() throws Exception {
		Class<?> emitterClass = Class.forName("org.antlr.v4.codegen.DirectJavaCodeEmitter");
		Method isEligible = emitterClass.getDeclaredMethod("isEligible", CodeGenerator.class);
		isEligible.setAccessible(true);

		Grammar g = new Grammar("grammar GuardG; s : 'a' ;");
		CodeGenerator baseGen = new CodeGenerator(g);
		boolean prevTrack = STGroup.trackCreationEvents;
		boolean prevVerbose = STGroup.verbose;
		try {
			STGroup.trackCreationEvents = false;
			STGroup.verbose = false;
			assertTrue((Boolean) isEligible.invoke(null, baseGen));

			STGroup.trackCreationEvents = true;
			assertFalse((Boolean) isEligible.invoke(null, baseGen));
			STGroup.trackCreationEvents = false;

			STGroup.verbose = true;
			assertFalse((Boolean) isEligible.invoke(null, baseGen));
			STGroup.verbose = false;

			g.tool.launch_ST_inspector = true;
			assertFalse((Boolean) isEligible.invoke(null, baseGen));
			g.tool.launch_ST_inspector = false;

			CodeGenerator subGen = new CodeGenerator(g) { };
			assertFalse((Boolean) isEligible.invoke(null, subGen));

			CodeGenerator customTargetGen = new CodeGenerator(g) {
				private final JavaTarget custom = new JavaTarget(this) { };
				@Override public JavaTarget getTarget() { return custom; }
			};
			assertFalse((Boolean) isEligible.invoke(null, customTargetGen));
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
			g.tool.launch_ST_inspector = false;
		}
	}

	@Test
	public void testUnicodeDataPositiveFastPathAndSeparateLazyMissingCache() {
		IntervalSet lu = UnicodeData.getPropertyCodePoints("Lu");
		assertNotNull(lu);
		assertSame(lu, UnicodeData.getPropertyCodePoints("Lu"));
		assertSame(lu, UnicodeData.getPropertyCodePoints("lu"));

		assertNull(UnicodeData.getPropertyCodePoints(null));
		assertNull(UnicodeData.getPropertyCodePoints(""));
		assertNull(UnicodeData.getPropertyCodePoints("Iter3UnknownProp_ABC"));
		assertNull(UnicodeData.getPropertyCodePoints("Iter3UnknownProp_ABC"));
		assertNull(UnicodeData.getPropertyCodePoints("iter3unknownprop_abc"));
		assertNull(UnicodeData.getPropertyCodePoints("NonAscii_\u00F1"));
		assertNull(UnicodeData.getPropertyCodePoints("NonAscii_\u00F1"));
	}

	private File writeGrammar(String fileName, String content) throws Exception {
		File dir = tmp.newFolder("g_" + fileName.replace('.', '_'));
		File file = new File(dir, fileName);
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return file;
	}

	private void assertByteIdenticalVsSt4(File gFile, boolean split, String... extraArgs) throws Exception {
		File st4Dir = tmp.newFolder("st4_" + (split ? "split_" : "mono_") + gFile.getName());
		File directDir = tmp.newFolder("dir_" + (split ? "split_" : "mono_") + gFile.getName());
		runTool(gFile, st4Dir, true, split, extraArgs);
		runTool(gFile, directDir, false, split, extraArgs);

		Map<String, String> expected = readAllFiles(st4Dir);
		Map<String, String> actual = readAllFiles(directDir);
		assertEquals("Generated file set mismatch (split=" + split + ") for " + gFile.getName(),
			expected.keySet(), actual.keySet());
		for (Map.Entry<String, String> entry : expected.entrySet()) {
			assertEquals("Byte diff in " + entry.getKey() + " (split=" + split + ")",
				entry.getValue(), actual.get(entry.getKey()));
		}
	}

	private static void runTool(File gFile, File outDir, boolean forceSt4, boolean split, String... extraArgs) {
		boolean prevTrack = STGroup.trackCreationEvents;
		STGroup.trackCreationEvents = forceSt4;
		try {
			int baseLen = extraArgs.length + (split ? 4 : 3);
			String[] args = new String[baseLen];
			int idx = 0;
			args[idx++] = "-o";
			args[idx++] = outDir.getAbsolutePath();
			if (split) {
				args[idx++] = "-split-parser";
			}
			for (String a : extraArgs) {
				args[idx++] = a;
			}
			args[idx] = gFile.getAbsolutePath();
			Tool tool = new Tool(args);
			tool.processGrammarsOnCommandLine();
			assertEquals("Unexpected tool errors (forceSt4=" + forceSt4 + ", split=" + split + ") for " + gFile.getName(),
				0, tool.getNumErrors());
		}
		finally {
			STGroup.trackCreationEvents = prevTrack;
		}
	}

	private static Map<String, String> readAllFiles(File dir) throws Exception {
		Map<String, String> map = new TreeMap<String, String>();
		File[] files = dir.listFiles();
		assertNotNull(files);
		Arrays.sort(files);
		for (File f : files) {
			if (f.isFile()) {
				map.put(f.getName(), new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
			}
		}
		return map;
	}
}
