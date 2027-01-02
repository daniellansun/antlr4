/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.Tool;
import org.antlr.v4.codegen.model.OutputModelObject;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.codegen.target.JavaTargetProvider;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.io.IOException;
import java.io.Writer;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** General controller for code gen.  Can instantiate sub generator(s).
 */
public class CodeGenerator {
	/**
	 * Classpath root of the code-generation template groups.
	 */
	public static final String TEMPLATE_ROOT = "org/antlr/v4/tool/templates/codegen";
	/**
	 * File extension of the generated token-vocabulary file.
	 */
	public static final String VOCAB_FILE_EXTENSION = ".tokens";
	/**
	 * Language used when the grammar does not set {@code language}.
	 */
	public static final String DEFAULT_LANGUAGE = "Java";
	/**
	 * StringTemplate pattern that writes token names and literals as {@code name=type} lines.
	 */
	public static final String vocabFilePattern =
		"<tokens.keys:{t | <t>=<tokens.(t)>\n}>" +
		"<literals.keys:{t | <t>=<literals.(t)>\n}>";

	/**
	 * Grammar being generated.
	 */
	@NotNull
	public final Grammar g;
	/**
	 * Tool that owns this generator and receives its diagnostics.
	 */
	@NotNull
	public final Tool tool;
	/**
	 * Target language name, defaulting to {@link #DEFAULT_LANGUAGE}.
	 */
	@NotNull
	public final String language;

	private Target target;

	/**
	 * Preferred output line width. {@code 72} asks the target for its compact width.
	 */
	public int lineWidth = 72;

	/**
	 * Creates a generator for {@code g} using the grammar's {@code language} option.
	 *
	 * @param g grammar to generate
	 */
	public CodeGenerator(@NotNull Grammar g) {
		this(g.tool, g, g.getOptionString("language"));
	}

	/**
	 * Creates a generator for {@code g}. A null {@code language} becomes {@link #DEFAULT_LANGUAGE}.
	 *
	 * @param tool tool that owns this generator
	 * @param g grammar to generate
	 * @param language target language, or {@code null}
	 */
	public CodeGenerator(@NotNull Tool tool, @NotNull Grammar g, String language) {
		this.g = g;
		this.tool = tool;
		this.language = language != null ? language : DEFAULT_LANGUAGE;
	}

	/**
	 * Returns the target, loading it on first use.
	 *
	 * @return language target, or {@code null} when it cannot be created
	 */
	@Nullable
	public Target getTarget() {
		if (target == null) {
			loadLanguageTarget(language);
		}

		return target;
	}

	/**
	 * Returns the target template group.
	 *
	 * @return templates, or {@code null} when the target cannot be created
	 */
	@Nullable
	public STGroup getTemplates() {
		Target target = getTarget();
		if (target == null) {
			return null;
		}

		return target.getTemplates();
	}

	/**
	 * Weakly caches discovered {@link TargetProvider} implementation classes
	 * per {@link ClassLoader}. Values hold {@link WeakReference}s to break the
	 * strong {@code Entry.value -> TargetProvider -> Class -> ClassLoader}
	 * cycle that would otherwise pin custom classloaders in Metaspace.
	 */
	private static final Map<ClassLoader, Map<String, WeakReference<Class<? extends TargetProvider>>>> TARGET_PROVIDER_CACHE =
		new WeakHashMap<ClassLoader, Map<String, WeakReference<Class<? extends TargetProvider>>>>();

	/**
	 * Loads the {@link Target} for {@code language} from a {@link TargetProvider}
	 * or from {@code org.antlr.v4.codegen.target.<language>Target}.
	 *
	 * @param language target language name
	 */
	protected void loadLanguageTarget(String language) {
		String targetName = "org.antlr.v4.codegen.target." + language + "Target";
		Class<? extends TargetProvider> providerClass = resolveTargetProviderClass(language);
		if (providerClass != null) {
			if (providerClass == JavaTargetProvider.class) {
				target = new JavaTarget(this);
				return;
			}
			if (instantiateTargetFromProvider(providerClass, targetName)) {
				return;
			}
		}
		else if (DEFAULT_LANGUAGE.equals(language)) {
			target = new JavaTarget(this);
			return;
		}
		loadLanguageTargetReflectively(language, targetName);
	}

	private boolean instantiateTargetFromProvider(Class<? extends TargetProvider> providerClass, String targetName) {
		try {
			TargetProvider provider = providerClass.getDeclaredConstructor().newInstance();
			Target created = provider.createTarget(this);
			if (created != null) {
				target = created;
				return true;
			}
			return false;
		}
		catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
			tool.errMgr.toolError(ErrorType.CANNOT_CREATE_TARGET_GENERATOR, ex, targetName);
			return true;
		}
	}

	private static boolean isValidTargetLanguageName(String language) {
		if (language == null || language.isEmpty() || language.length() > 128) {
			return false;
		}
		char first = language.charAt(0);
		if (!((first >= 'A' && first <= 'Z') || (first >= 'a' && first <= 'z') || first == '_')) {
			return false;
		}
		for (int i = 1, n = language.length(); i < n; i++) {
			char ch = language.charAt(i);
			if (!((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
					|| (ch >= '0' && ch <= '9') || ch == '_')) {
				return false;
			}
		}
		return true;
	}

	private void loadLanguageTargetReflectively(String language, String targetName) {
		if (!isValidTargetLanguageName(language)) {
			tool.errMgr.toolError(ErrorType.CANNOT_CREATE_TARGET_GENERATOR,
						 new IllegalArgumentException("Invalid target language identifier: " + language),
						 targetName);
			return;
		}
		try {
			Class<?> raw = loadTargetClassUninit(targetName);
			if (!Target.class.isAssignableFrom(raw)) {
				throw new ClassCastException(targetName + " does not extend " + Target.class.getName());
			}
			Class<? extends Target> c = Class.forName(targetName, true, raw.getClassLoader()).asSubclass(Target.class);
			Constructor<? extends Target> ctor = c.getConstructor(CodeGenerator.class);
			target = ctor.newInstance(this);
		}
		catch (ClassNotFoundException | IllegalAccessException | InstantiationException | InvocationTargetException |
			   NoSuchMethodException | ClassCastException | LinkageError ex) {
			tool.errMgr.toolError(ErrorType.CANNOT_CREATE_TARGET_GENERATOR,
						 ex,
						 targetName);
		}
	}

	private static Class<?> loadTargetClassUninit(String targetName) throws ClassNotFoundException {
		ClassLoader tccl = Thread.currentThread().getContextClassLoader();
		ClassLoader own = CodeGenerator.class.getClassLoader();
		if (tccl != null && tccl != own) {
			try {
				return Class.forName(targetName, false, tccl);
			}
			catch (ClassNotFoundException ignored) {
				// Fall back to CodeGenerator's defining class loader.
			}
		}
		return Class.forName(targetName, false, own);
	}

	@Nullable
	private static Class<? extends TargetProvider> resolveTargetProviderClass(String language) {
		ClassLoader cl = Thread.currentThread().getContextClassLoader();
		if (cl == null) {
			cl = CodeGenerator.class.getClassLoader();
		}
		Map<String, WeakReference<Class<? extends TargetProvider>>> providers = getTargetProviders(cl);
		WeakReference<Class<? extends TargetProvider>> ref = providers.get(language);
		if (ref == null) {
			return null;
		}
		Class<? extends TargetProvider> providerClass = ref.get();
		if (providerClass != null) {
			return providerClass;
		}
		// WeakReference cleared concurrently (unreachable under normal ClassLoader liveness): rediscover once.
		Map<String, WeakReference<Class<? extends TargetProvider>>> refreshed = discoverTargetProviders(cl);
		if (cl != null) {
			synchronized (TARGET_PROVIDER_CACHE) {
				TARGET_PROVIDER_CACHE.put(cl, refreshed);
			}
		}
		WeakReference<Class<? extends TargetProvider>> refreshedRef = refreshed.get(language);
		return refreshedRef != null ? refreshedRef.get() : null;
	}

	private static Map<String, WeakReference<Class<? extends TargetProvider>>> getTargetProviders(@Nullable ClassLoader cl) {
		if (cl == null) {
			return discoverTargetProviders(null);
		}
		synchronized (TARGET_PROVIDER_CACHE) {
			Map<String, WeakReference<Class<? extends TargetProvider>>> cached = TARGET_PROVIDER_CACHE.get(cl);
			if (cached != null) {
				return cached;
			}
		}
		Map<String, WeakReference<Class<? extends TargetProvider>>> discovered = discoverTargetProviders(cl);
		synchronized (TARGET_PROVIDER_CACHE) {
			Map<String, WeakReference<Class<? extends TargetProvider>>> existing = TARGET_PROVIDER_CACHE.get(cl);
			if (existing != null) {
				return existing;
			}
			TARGET_PROVIDER_CACHE.put(cl, discovered);
			return discovered;
		}
	}

	private static Map<String, WeakReference<Class<? extends TargetProvider>>> discoverTargetProviders(@Nullable ClassLoader cl) {
		return TargetProviderDiscovery.discover(cl);
	}

	static void registerProvider(Map<String, WeakReference<Class<? extends TargetProvider>>> providers,
								 @Nullable TargetProvider provider) {
		if (provider == null) {
			return;
		}
		String lang = provider.getLanguage();
		if (lang == null) {
			return;
		}
		WeakReference<Class<? extends TargetProvider>> existingRef = providers.get(lang);
		Class<? extends TargetProvider> existing = existingRef != null ? existingRef.get() : null;
		if (existing == null || existing == JavaTargetProvider.class) {
			providers.put(lang, new WeakReference<Class<? extends TargetProvider>>(provider.getClass()));
		}
	}

	// CREATE TEMPLATES BY WALKING MODEL

	private OutputModelController createController() {
		OutputModelFactory factory = new ParserFactory(this);
		OutputModelController controller = new OutputModelController(factory);
		factory.setController(controller);
		return controller;
	}

	/**
	 * Returns a fresh parser controller for a split-parser model build.
	 *
	 * @return controller whose factory is a {@link ParserFactory}
	 */
	OutputModelController createControllerForSplit() {
		return createController();
	}

	private ST walk(OutputModelObject outputModel, boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		OutputModelWalker walker = new OutputModelWalker(tool, target.getTemplates());
		return walker.walk(outputModel, header);
	}

	/**
	 * Generates the lexer source template.
	 *
	 * @return populated lexer template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateLexer() { return generateLexer(false); }
	/**
	 * Generates the lexer header or source template.
	 *
	 * @param header {@code true} for the header view
	 * @return populated lexer template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateLexer(boolean header) { return walk(createController().buildLexerOutputModel(header), header); }

	/**
	 * Generates the monolithic parser source template.
	 *
	 * @return populated parser template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateParser() { return generateParser(false); }
	/**
	 * Generates the parser header or monolithic source template.
	 *
	 * @param header {@code true} for the header view
	 * @return populated parser template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateParser(boolean header) { return walk(createController().buildParserOutputModel(header), header); }

	/**
	 * Generates the parser template for the requested {@link SourceType}.
	 *
	 * @param sourceType monolithic, header, or split-parser flavor
	 * @return populated StringTemplate instance
	 * @since 4.13.2.25
	 */
	public ST generateParser(SourceType sourceType) {
		if (sourceType == SourceType.HEADER) {
			return generateParser(true);
		}
		if (sourceType == null || sourceType == SourceType.SOURCE) {
			return generateParser(false);
		}
		Target activeTarget = getTarget();
		if (activeTarget == null || !activeTarget.supportsSplitParser()) {
			throw new UnsupportedOperationException(
				"Target " + (activeTarget != null ? activeTarget.getLanguage() : "<none>") + " does not support -split-parser.");
		}
		OutputModelObject model = createController().buildParserOutputModel(sourceType);
		return SplitParserCodeGenSupport.walk(this, model, sourceType);
	}

	/**
	 * Generates the listener source template.
	 *
	 * @return populated listener template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateListener() { return generateListener(false); }
	/**
	 * Generates the listener header or source template.
	 *
	 * @param header {@code true} for the header view
	 * @return populated listener template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateListener(boolean header) { return walk(createController().buildListenerOutputModel(header), header); }

	/**
	 * Generates the base-listener source template.
	 *
	 * @return populated base-listener template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateBaseListener() { return generateBaseListener(false); }
	/**
	 * Generates the base-listener header or source template.
	 *
	 * @param header {@code true} for the header view
	 * @return populated base-listener template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateBaseListener(boolean header) { return walk(createController().buildBaseListenerOutputModel(header), header); }

	/**
	 * Generates the visitor source template.
	 *
	 * @return populated visitor template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateVisitor() { return generateVisitor(false); }
	/**
	 * Generates the visitor header or source template.
	 *
	 * @param header {@code true} for the header view
	 * @return populated visitor template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateVisitor(boolean header) { return walk(createController().buildVisitorOutputModel(header), header); }

	/**
	 * Generates the base-visitor source template.
	 *
	 * @return populated base-visitor template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateBaseVisitor() { return generateBaseVisitor(false); }
	/**
	 * Generates the base-visitor header or source template.
	 *
	 * @param header {@code true} for the header view
	 * @return populated base-visitor template
	 * @throws UnsupportedOperationException when no target is available
	 */
	public ST generateBaseVisitor(boolean header) { return walk(createController().buildBaseVisitorOutputModel(header), header); }

	/**
	 * Generate a token vocab file with all the token names/types.  For example:
	 * ID=7
	 * FOR=8
	 * 'for'=8
	 *
	 * This is independent of the target language; used by antlr internally.
	 *
	 * @return vocabulary template of user token names and literals
	 */
	ST getTokenVocabOutput() {
		ST vocabFileST = new ST(vocabFilePattern);
		Map<String, Integer> tokens = new LinkedHashMap<String, Integer>();
		// make constants for the token names
		for (String t : g.tokenNameToTypeMap.keySet()) {
			int tokenType = g.tokenNameToTypeMap.get(t);
			if ( tokenType>=Token.MIN_USER_TOKEN_TYPE) {
				tokens.put(t, tokenType);
			}
		}
		vocabFileST.add("tokens", tokens);

		// now dump the strings
		Map<String, Integer> literals = new LinkedHashMap<String, Integer>();
		for (String literal : g.stringLiteralToTypeMap.keySet()) {
			int tokenType = g.stringLiteralToTypeMap.get(literal);
			if ( tokenType>=Token.MIN_USER_TOKEN_TYPE) {
				literals.put(literal, tokenType);
			}
		}
		vocabFileST.add("literals", literals);

		return vocabFileST;
	}

	/**
	 * Writes a header or monolithic recognizer template.
	 *
	 * @param outputFileST rendered recognizer template
	 * @param header {@code true} for a header file
	 */
	public void writeRecognizer(ST outputFileST, boolean header) {
		writeRecognizer(outputFileST, header ? SourceType.HEADER : SourceType.SOURCE);
	}

	/**
	 * Writes a generated recognizer template for {@code sourceType} to disk.
	 *
	 * @param outputFileST rendered template
	 * @param sourceType monolithic, header, or split-parser flavor
	 * @since 4.13.2.25
	 */
	public void writeRecognizer(ST outputFileST, SourceType sourceType) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		target.genFile(g, outputFileST, getRecognizerFileName(sourceType));
	}

	/**
	 * Writes a listener template to the listener file name.
	 *
	 * @param outputFileST rendered listener template
	 * @param header {@code true} for a header file
	 * @throws UnsupportedOperationException when no target is available
	 */
	public void writeListener(ST outputFileST, boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		target.genFile(g, outputFileST, getListenerFileName(header));
	}

	/**
	 * Writes a base-listener template.
	 *
	 * @param outputFileST rendered base-listener template
	 * @param header {@code true} for a header file
	 * @throws UnsupportedOperationException when no target is available
	 */
	public void writeBaseListener(ST outputFileST, boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		target.genFile(g, outputFileST, getBaseListenerFileName(header));
	}

	/**
	 * Writes a visitor template.
	 *
	 * @param outputFileST rendered visitor template
	 * @param header {@code true} for a header file
	 * @throws UnsupportedOperationException when no target is available
	 */
	public void writeVisitor(ST outputFileST, boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		target.genFile(g, outputFileST, getVisitorFileName(header));
	}

	/**
	 * Writes a base-visitor template.
	 *
	 * @param outputFileST rendered base-visitor template
	 * @param header {@code true} for a header file
	 * @throws UnsupportedOperationException when no target is available
	 */
	public void writeBaseVisitor(ST outputFileST, boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		target.genFile(g, outputFileST, getBaseVisitorFileName(header));
	}

	/**
	 * Writes the {@code .tokens} file. An exact Java {@link CodeGenerator}
	 * writes it directly; other targets render {@link #getTokenVocabOutput}.
	 *
	 * @throws UnsupportedOperationException when no target is available
	 */
	public void writeVocabFile() {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		// write out the vocab interchange file; used by antlr,
		// does not change per target
		String fileName = getVocabFileName();
		if ( fileName!=null ) {
			if (getClass() == CodeGenerator.class
					&& target.getClass() == org.antlr.v4.codegen.target.JavaTarget.class) {
				writeVocabFileDirect(fileName);
			}
			else {
				ST tokenVocabSerialization = getTokenVocabOutput();
				target.genFile(g, tokenVocabSerialization, fileName);
			}
		}
	}

	private void writeVocabFileDirect(String fileName) {
		String nl = System.lineSeparator();
		StringBuilder sb = new StringBuilder(1024);
		for (Map.Entry<String, Integer> entry : g.tokenNameToTypeMap.entrySet()) {
			int tokenType = entry.getValue().intValue();
			if (tokenType >= Token.MIN_USER_TOKEN_TYPE) {
				sb.append(entry.getKey()).append('=').append(tokenType).append(nl);
			}
		}
		for (Map.Entry<String, Integer> entry : g.stringLiteralToTypeMap.entrySet()) {
			int tokenType = entry.getValue().intValue();
			if (tokenType >= Token.MIN_USER_TOKEN_TYPE) {
				sb.append(entry.getKey()).append('=').append(tokenType).append(nl);
			}
		}
		try (Writer w = tool.getOutputFileWriter(g, fileName)) {
			w.write(sb.toString());
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE, ioe, fileName);
		}
	}

	/**
	 * Renders {@code code} to {@code fileName} with the active line width.
	 * An I/O failure is reported and not rethrown.
	 *
	 * @param code template to render
	 * @param fileName output file name
	 */
	public void write(ST code, String fileName) {
		try {
			Target target = getTarget();
			int effectiveWidth = (lineWidth == 72 && target != null) ? target.getCompactLineWidth() : lineWidth;
			String rendered = FastAutoIndentWriter.render(code, effectiveWidth);
			try (Writer w = tool.getOutputFileWriter(g, fileName)) {
				w.write(rendered);
			}
		}
		catch (IOException ioe) {
			tool.errMgr.toolError(ErrorType.CANNOT_WRITE_FILE,
								  ioe,
								  fileName);
		}
	}

	/**
	 * Returns the monolithic recognizer source file name.
	 *
	 * @return recognizer file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getRecognizerFileName() { return getRecognizerFileName(false); }
	/**
	 * Returns the listener source file name.
	 *
	 * @return listener file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getListenerFileName() { return getListenerFileName(false); }
	/**
	 * Returns the visitor source file name.
	 *
	 * @return visitor file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getVisitorFileName() { return getVisitorFileName(false); }
	/**
	 * Returns the base-listener source file name.
	 *
	 * @return base-listener file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getBaseListenerFileName() { return getBaseListenerFileName(false); }
	/**
	 * Returns the base-visitor source file name.
	 *
	 * @return base-visitor file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getBaseVisitorFileName() { return getBaseVisitorFileName(false); }

	/**
	 * Returns the header or monolithic recognizer file name.
	 *
	 * @param header {@code true} for a header file
	 * @return recognizer file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getRecognizerFileName(boolean header) {
		return getRecognizerFileName(header ? SourceType.HEADER : SourceType.SOURCE);
	}

	/**
	 * Returns the output filename for the given recognizer {@link SourceType}.
	 *
	 * @param sourceType monolithic, header, or split-parser flavor
	 * @return generated file name
	 * @since 4.13.2.25
	 */
	public String getRecognizerFileName(SourceType sourceType) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		return SplitParserCodeGenSupport.getFileName(target, g, sourceType);
	}

	/**
	 * Returns the listener file name for the header or source view.
	 *
	 * @param header {@code true} for a header file
	 * @return listener file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getListenerFileName(boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		return target.getListenerFileName(header);
	}

	/**
	 * Returns the visitor file name for the header or source view.
	 *
	 * @param header {@code true} for a header file
	 * @return visitor file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getVisitorFileName(boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		return target.getVisitorFileName(header);
	}

	/**
	 * Returns the base-listener file name for the header or source view.
	 *
	 * @param header {@code true} for a header file
	 * @return base-listener file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getBaseListenerFileName(boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		return target.getBaseListenerFileName(header);
	}

	/**
	 * Returns the base-visitor file name for the header or source view.
	 *
	 * @param header {@code true} for a header file
	 * @return base-visitor file name
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getBaseVisitorFileName(boolean header) {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		return target.getBaseVisitorFileName(header);
	}

	/**
	 * Returns the vocabulary file name for this grammar.
	 * The name is always {@code <grammar>.tokens}; callers skip the write when they have nothing to emit.
	 *
	 * @return vocabulary file name
	 */
	public String getVocabFileName() {
		return g.name+VOCAB_FILE_EXTENSION;
	}

	/**
	 * Returns the header file name from the target's {@code headerFileExtension} template.
	 *
	 * @return header file name, or {@code null} when the target has no header extension
	 * @throws UnsupportedOperationException when no target is available
	 */
	public String getHeaderFileName() {
		Target target = getTarget();
		if (target == null) {
			throw new UnsupportedOperationException("Cannot generate code without a target.");
		}

		ST extST = target.getTemplates().getInstanceOf("headerFileExtension");
		if ( extST==null ) return null;
		String recognizerName = g.getRecognizerName();
		return recognizerName+extST.render();
	}
}
