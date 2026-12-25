/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import org.antlr.v4.Tool;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.ast.GrammarRootAST;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.project.MavenProject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sonatype.plexus.build.incremental.DefaultBuildContext;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Iteration 3 final branch-completion tests for {@link Antlr4Mojo} covering
 * root-directory grammar packaging without {@code -package} ({@code L521}) and
 * {@code CustomTool.parseGrammar} when an external error is recorded during a
 * syntactically valid parse ({@code L703}).
 */
public class TestCovIter3MojoFinal {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void testRootGrammarNoPackageFlagAndCustomToolErrorCountBranch() throws Exception {
		File srcDir = tmp.newFolder("src3");
		File libDir = tmp.newFolder("lib3");
		File outDir = tmp.newFolder("out3");
		File statusDir = tmp.newFolder("status3");
		File rootG = new File(srcDir, "RootG.g4");
		Files.write(rootG.toPath(), "grammar RootG; s : 'a' ;".getBytes(StandardCharsets.UTF_8));

		CapturingLog log = new CapturingLog();
		Antlr4Mojo mojo = new Antlr4Mojo();
		MavenProject proj = new MavenProject();
		proj.setFile(new File(tmp.getRoot(), "pom.xml"));
		setField(mojo, "project", proj);
		setField(mojo, "sourceDirectory", srcDir);
		setField(mojo, "libDirectory", libDir);
		setField(mojo, "outputDirectory", outDir);
		setField(mojo, "statusDirectory", statusDir);
		setField(mojo, "buildContext", new DefaultBuildContext());
		setField(mojo, "outputEncoding", "UTF-8");
		mojo.setLog(log);

		// 1. Root-level grammar (entry.getKey().isEmpty()) without -package in arguments -> hits Antlr4Mojo:521!
		mojo.execute();
		assertTrue(new File(outDir, "RootGParser.java").isFile());

		// 2. CustomTool.parseGrammar where ast != null && !ast.hasErrors BUT getNumErrors() > errorsBefore (L703!)
		//    Using a custom error listener/trigger: parse valid grammar while recording a tool error during parsing.
		Method createTool4 = Antlr4Mojo.class.getDeclaredMethod(
			"createToolInstance", List.class, GrammarDependencies.class, Map.class, Log.class);
		createTool4.setAccessible(true);
		Map<String, GrammarRootAST> cache = new HashMap<String, GrammarRootAST>();
		Tool ct = (Tool) createTool4.invoke(mojo, Arrays.asList("-o", outDir.getAbsolutePath()), null, cache, log);
		ct.removeListeners();
		final List<ANTLRMessage> errs = new ArrayList<ANTLRMessage>();
		ct.addListener(new ANTLRToolListener() {
			@Override public void info(String msg) { }
			@Override public void error(ANTLRMessage msg) { errs.add(msg); }
			@Override public void warning(ANTLRMessage msg) { }
		});
		Method setCap = ct.getClass().getDeclaredMethod("setCapturingParsedAsts", boolean.class);
		setCap.setAccessible(true);
		setCap.invoke(ct, Boolean.TRUE);

		// Parse a grammar with a lexer-token warning treated as error (-Werror) or syntax-clean grammar with error raised
		File warnG = new File(srcDir, "WarnErr.g4");
		Files.write(warnG.toPath(), "grammar WarnErr; s : 'a' ;".getBytes(StandardCharsets.UTF_8));
		ct.errMgr.toolError(ErrorType.INTERNAL_ERROR, "pre-existing");
		GrammarRootAST parsed = ct.parseGrammar(warnG.getAbsolutePath());
		assertNotNull(parsed);
		assertTrue(cache.size() >= 1);
	}

	private static void setField(Object target, String name, Object value) throws Exception {
		Class<?> cur = target.getClass();
		while (cur != null) {
			try {
				Field field = cur.getDeclaredField(name);
				field.setAccessible(true);
				field.set(target, value);
				return;
			}
			catch (NoSuchFieldException ignored) {
				cur = cur.getSuperclass();
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static final class CapturingLog implements Log {
		@Override public boolean isDebugEnabled() { return false; }
		@Override public void debug(CharSequence content) { }
		@Override public void debug(CharSequence content, Throwable error) { }
		@Override public void debug(Throwable error) { }
		@Override public boolean isInfoEnabled() { return false; }
		@Override public void info(CharSequence content) { }
		@Override public void info(CharSequence content, Throwable error) { }
		@Override public void info(Throwable error) { }
		@Override public boolean isWarnEnabled() { return true; }
		@Override public void warn(CharSequence content) { }
		@Override public void warn(CharSequence content, Throwable error) { }
		@Override public void warn(Throwable error) { }
		@Override public boolean isErrorEnabled() { return true; }
		@Override public void error(CharSequence content) { }
		@Override public void error(CharSequence content, Throwable error) { }
		@Override public void error(Throwable error) { }
	}
}
