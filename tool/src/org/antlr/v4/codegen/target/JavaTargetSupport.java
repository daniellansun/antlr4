/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.target;

import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.PrecompiledSTGroup;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.GrammarAST;
import org.stringtemplate.v4.NumberRenderer;
import org.stringtemplate.v4.STGroup;
import org.stringtemplate.v4.STGroupFile;

import java.lang.ref.SoftReference;

/**
 * Cold StringTemplate 4 template loader and invalid-option diagnostic helper
 * extracted from {@link JavaTarget} ({@code NG0}) so {@link JavaTarget} stays
 * well below 1,000 LOC while default DirectJava Cold-Tool runs load zero extra
 * classes.
 */
final class JavaTargetSupport {

	private static final String JAVA_TEMPLATES_BIN =
		CodeGenerator.TEMPLATE_ROOT + "/Java/Java" + STGroup.GROUP_FILE_EXTENSION + ".bin";
	private static final String JAVA_SPLIT_TEMPLATES_BIN =
		CodeGenerator.TEMPLATE_ROOT + "/Java/JavaSplitParser" + STGroup.GROUP_FILE_EXTENSION + ".bin";

	private JavaTargetSupport() {
	}

	static STGroup loadJavaTemplates(
		JavaTarget target,
		ThreadLocal<SoftReference<STGroup>> cache)
	{
		boolean isBaseJava = target.getClass() == JavaTarget.class;
		boolean debugTemplates = STGroup.trackCreationEvents || STGroup.verbose;
		if (isBaseJava && !debugTemplates) {
			SoftReference<STGroup> ref = cache.get();
			STGroup cached = ref != null ? ref.get() : null;
			if (cached != null) {
				cached.setListener(target.createTemplateErrorListenerBridge());
				return cached;
			}
			PrecompiledSTGroup precompiled = PrecompiledSTGroup.loadResource(JAVA_TEMPLATES_BIN);
			if (precompiled != null) {
				precompiled.registerRenderer(Integer.class, new NumberRenderer());
				precompiled.registerRenderer(String.class, new JavaTarget.JavaStringRenderer(), true);
				precompiled.setListener(target.createTemplateErrorListenerBridge());
				cache.set(new SoftReference<STGroup>(precompiled));
				return precompiled;
			}
		}
		STGroup result = target.loadSuperTemplatesBridge();
		result.registerRenderer(String.class, new JavaTarget.JavaStringRenderer(), true);
		if (isBaseJava) {
			PrecompiledSTGroup.registerFastAdaptor(result);
			if (!debugTemplates) {
				cache.set(new SoftReference<STGroup>(result));
			}
		}
		return result;
	}

	static STGroup loadSplitTemplates(JavaTarget target, ThreadLocal<SoftReference<STGroup>> cache) {
		boolean isBaseJava = target.getClass() == JavaTarget.class;
		boolean debugTemplates = STGroup.trackCreationEvents || STGroup.verbose;
		if (isBaseJava && !debugTemplates) {
			SoftReference<STGroup> ref = cache.get();
			STGroup cached = ref != null ? ref.get() : null;
			if (cached != null) {
				return cached;
			}
		}
		STGroup base = target.getTemplates();
		STGroup split = null;
		if (isBaseJava && !debugTemplates) {
			split = PrecompiledSTGroup.loadResource(JAVA_SPLIT_TEMPLATES_BIN);
		}
		if (split == null) {
			split = new STGroupFile(
				CodeGenerator.TEMPLATE_ROOT + "/Java/JavaSplitParser" + STGroup.GROUP_FILE_EXTENSION);
			if (isBaseJava) {
				PrecompiledSTGroup.registerFastAdaptor(split);
			}
		}
		split.setListener(base.getListener());
		split.registerRenderer(Integer.class, new NumberRenderer());
		split.registerRenderer(String.class, new JavaTarget.JavaStringRenderer(), true);
		split.importTemplates(base);
		split.load();
		if (isBaseJava && !debugTemplates) {
			cache.set(new SoftReference<STGroup>(split));
		}
		return split;
	}

	static void reportInvalidAccessLevel(JavaTarget target, Grammar g, String accessLevel) {
		if (g == null || g.tool == null) {
			return;
		}
		GrammarAST optionAST = (g.ast != null) ? g.ast.getOptionAST("accessLevel") : null;
		boolean fromCmdLine = g.ast != null && g.ast.cmdLineOptions != null
			&& g.ast.cmdLineOptions.containsKey("accessLevel");
		if (!fromCmdLine && optionAST != null && optionAST.getToken() != null) {
			g.tool.errMgr.grammarError(ErrorType.INVALID_TARGET_OPTION_VALUE,
				g.fileName, optionAST.getToken(),
				"accessLevel", accessLevel, target.getLanguage());
		}
		else {
			g.tool.errMgr.toolError(ErrorType.INVALID_TARGET_OPTION_VALUE,
				"accessLevel", accessLevel, target.getLanguage());
		}
	}
}
