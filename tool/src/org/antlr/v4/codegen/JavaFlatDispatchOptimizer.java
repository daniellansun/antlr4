/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.Action;
import org.antlr.v4.codegen.model.FlatActionCase;
import org.antlr.v4.codegen.model.FlatSempredCase;
import org.antlr.v4.codegen.model.FlatSempredHelper;
import org.antlr.v4.codegen.model.Lexer;
import org.antlr.v4.codegen.model.Recognizer;
import org.antlr.v4.codegen.model.RuleActionFunction;
import org.antlr.v4.codegen.model.RuleSempredFunction;
import org.antlr.v4.codegen.model.chunk.ActionChunk;
import org.antlr.v4.codegen.model.chunk.ActionText;
import org.antlr.v4.codegen.model.chunk.ArgRef;
import org.antlr.v4.codegen.model.chunk.LabelRef;
import org.antlr.v4.codegen.model.chunk.LocalRef;
import org.antlr.v4.codegen.model.chunk.NonLocalAttrRef;
import org.antlr.v4.codegen.model.chunk.RetValueRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef;
import org.antlr.v4.codegen.model.chunk.RulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.SetAttr;
import org.antlr.v4.codegen.model.chunk.SetNonLocalAttr;
import org.antlr.v4.codegen.model.chunk.ThisRulePropertyRef_parser;
import org.antlr.v4.codegen.model.chunk.TokenPropertyRef;
import org.antlr.v4.codegen.model.chunk.TokenRef;
import org.antlr.v4.codegen.target.JavaTarget;
import org.antlr.v4.runtime.atn.PredicateAllowListMatcher;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.PredAST;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Flat {@code action()} / {@code sempred()} dispatch optimizer and allow-listed
 * pure semantic predicate metadata builder extracted from
 * {@link JavaOutputModelOptimizer}.
 */
final class JavaFlatDispatchOptimizer {

	private JavaFlatDispatchOptimizer() {
	}

	static void populateFlatActions(OutputModelFactory factory, Lexer lexer) {
		if (!factory.getTarget().supportsFlatActionAndSempredDispatch()
				|| lexer.actionFuncs == null || lexer.actionFuncs.isEmpty()) {
			return;
		}
		TreeMap<Integer, FlatActionCase> byIndex = new TreeMap<Integer, FlatActionCase>();
		for (RuleActionFunction raf : lexer.actionFuncs.values()) {
			for (Map.Entry<Integer, Action> entry : raf.actions.entrySet()) {
				Integer idx = entry.getKey();
				if (idx == null || byIndex.containsKey(idx)) {
					return;
				}
				byIndex.put(idx, new FlatActionCase(factory, idx, entry.getValue()));
			}
		}
		if (!byIndex.isEmpty()) {
			lexer.flatActions = new ArrayList<FlatActionCase>(byIndex.values());
		}
	}

	static void populateFlatSempreds(OutputModelFactory factory, Grammar g, Recognizer recog, boolean isLexer) {
		if (!isLexer) {
			populateAllowListedSempredTexts(factory, g, recog);
		}
		if (!factory.getTarget().supportsFlatActionAndSempredDispatch()
				|| recog.sempredFuncs == null || recog.sempredFuncs.isEmpty()) {
			return;
		}
		TreeMap<Integer, FlatSempredCase> byIndex = new TreeMap<Integer, FlatSempredCase>();
		TreeMap<Integer, FlatSempredHelper> helpersByIndex = new TreeMap<Integer, FlatSempredHelper>();
		OutputModelController.ActionRefs refs = new OutputModelController.ActionRefs();
		for (RuleSempredFunction rsf : recog.sempredFuncs.values()) {
			for (Map.Entry<Integer, Action> entry : rsf.actions.entrySet()) {
				Integer idx = entry.getKey();
				if (idx == null || byIndex.containsKey(idx)) {
					return;
				}
				Action act = entry.getValue();
				refs.reset();
				if (!isLexer && act != null) {
					analyzeActionChunks(act.chunks, refs);
				}
				boolean needsTypedCtx = refs.referencesLocalCtx;
				if (needsTypedCtx && refs.referencesPredIndex) {
					return;
				}
				String helperCtxType = needsTypedCtx ? rsf.ctxType : "RuleContext";
				byIndex.put(idx, new FlatSempredCase(factory, idx, helperCtxType, needsTypedCtx, needsTypedCtx, needsTypedCtx ? null : act));
				if (needsTypedCtx) {
					helpersByIndex.put(idx, new FlatSempredHelper(factory, idx, helperCtxType, act));
				}
			}
		}
		if (!byIndex.isEmpty()) {
			recog.flatSempreds = new ArrayList<FlatSempredCase>(byIndex.values());
			if (!helpersByIndex.isEmpty()) {
				recog.flatSempredHelpers = new ArrayList<FlatSempredHelper>(helpersByIndex.values());
			}
		}
	}

	/**
	 * Populates {@link Recognizer#allowListedSempredTexts} strictly for Java
	 * parser grammars containing at least one semantic predicate matching the
	 * runtime's closed allow-list (including resolved grammar token symbols,
	 * channel constants, and read-only {@code _input.LT(k)} queries), avoiding
	 * any generated code overhead for grammars without allow-listed predicates.
	 * Preserves original source text in {@code getSempredText(int, int)} for
	 * ABI parity.
	 *
	 * @param factory the active output-model factory
	 * @param g the source grammar, or {@code null}
	 * @param recog the recognizer output model to populate
	 */
	static void populateAllowListedSempredTexts(OutputModelFactory factory, Grammar g, Recognizer recog) {
		Target target = factory.getTarget();
		// C3 target isolation: non-Java targets never emit getSempredText and
		// inherit Recognizer.getSempredText(...) == null, keeping cross-stage
		// predicate deduplication disabled for non-Java recognizers.
		if (!(target instanceof JavaTarget)) {
			return;
		}
		if (g == null || g.sempreds == null || g.sempreds.isEmpty()) {
			return;
		}
		Map<String, Integer> symbolicTokens = buildSymbolicTokenMap(g);
		Map<String, Integer> channels = buildChannelMap(g);
		Set<String> qualifiers = buildAllowedQualifiers(g);
		String tokenVocab = g.getOptionString("tokenVocab");

		TreeMap<Integer, Recognizer.SempredTextEntry> entries = new TreeMap<Integer, Recognizer.SempredTextEntry>();
		for (Rule r : g.rules.values()) {
			if (r == null || r.actions == null) {
				continue;
			}
			for (ActionAST a : r.actions) {
				if (a instanceof PredAST) {
					PredAST p = (PredAST) a;
					Integer predIndex = g.sempreds.get(p);
					String text = p.getText();
					if (predIndex != null && text != null
							&& PredicateAllowListMatcher.isAllowListed(text, symbolicTokens, channels, qualifiers, tokenVocab)) {
						String lit = target.getTargetStringLiteralFromString(text, true);
						entries.put(predIndex, new Recognizer.SempredTextEntry(r.index, predIndex, lit));
					}
				}
			}
		}
		if (!entries.isEmpty()) {
			recog.allowListedSempredTexts = new ArrayList<Recognizer.SempredTextEntry>(entries.values());
		}
	}

	private static Map<String, Integer> buildSymbolicTokenMap(Grammar g) {
		Map<String, Integer> map = new HashMap<String, Integer>();
		if (g.tokenNameToTypeMap != null) {
			for (Map.Entry<String, Integer> e : g.tokenNameToTypeMap.entrySet()) {
				String key = e.getKey();
				Integer val = e.getValue();
				if (key != null && !key.isEmpty() && val != null && isValidJavaIdentifier(key)) {
					map.put(key, val);
				}
			}
		}
		return map;
	}

	private static Map<String, Integer> buildChannelMap(Grammar g) {
		Map<String, Integer> map = new HashMap<String, Integer>();
		if (g.channelNameToValueMap != null) {
			map.putAll(g.channelNameToValueMap);
		}
		if (g.implicitLexer != null && g.implicitLexer.channelNameToValueMap != null) {
			map.putAll(g.implicitLexer.channelNameToValueMap);
		}
		return map;
	}

	private static Set<String> buildAllowedQualifiers(Grammar g) {
		Set<String> qualifiers = new HashSet<String>();
		if (g.name != null && !g.name.isEmpty()) {
			qualifiers.add(g.name);
		}
		String recogName = g.getRecognizerName();
		if (recogName != null && !recogName.isEmpty()) {
			qualifiers.add(recogName);
		}
		String tokenVocab = g.getOptionString("tokenVocab");
		if (tokenVocab != null && !tokenVocab.isEmpty()) {
			qualifiers.add(tokenVocab);
		}
		if (g.implicitLexer != null) {
			String lexName = g.implicitLexer.getRecognizerName();
			if (lexName != null && !lexName.isEmpty()) {
				qualifiers.add(lexName);
			}
		}
		return qualifiers;
	}

	private static boolean isValidJavaIdentifier(String name) {
		if (!Character.isJavaIdentifierStart(name.charAt(0))) {
			return false;
		}
		for (int i = 1, n = name.length(); i < n; i++) {
			if (!Character.isJavaIdentifierPart(name.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Exhaustively classifies all 31 {@link ActionChunk} subclasses to
	 * determine whether a semantic predicate references raw parser context
	 * identifiers (requiring a typed context helper) or {@code predIndex}
	 * (prohibiting outlining without a {@code predIndex} parameter).
	 *
	 * @param chunks action chunks belonging to the semantic predicate, or {@code null}
	 * @param refs accumulator updated with discovered context and {@code predIndex} references
	 */
	static void analyzeActionChunks(List<ActionChunk> chunks, OutputModelController.ActionRefs refs) {
		if (chunks == null) {
			return;
		}
		for (ActionChunk chunk : chunks) {
			if (chunk == null) {
				continue;
			}
			if (chunk instanceof ActionText) {
				String text = ((ActionText) chunk).text;
				if (!refs.referencesLocalCtx && JavaIdentifierScanner.referencesParserContext(text, true)) {
					refs.referencesLocalCtx = true;
				}
				if (!refs.referencesPredIndex && JavaIdentifierScanner.containsIdentifier(text, "predIndex")) {
					refs.referencesPredIndex = true;
				}
			}
			else if (chunk instanceof ThisRulePropertyRef_parser
					|| chunk instanceof RulePropertyRef_parser
					|| chunk instanceof NonLocalAttrRef) {
				// Generates `this` or `getInvokingContext(...)`: never touches _localctx or predIndex.
			}
			else if (chunk instanceof SetNonLocalAttr) {
				// Must be checked BEFORE SetAttr (SetNonLocalAttr extends SetAttr).
				analyzeActionChunks(((SetNonLocalAttr) chunk).rhsChunks, refs);
			}
			else if (chunk instanceof SetAttr) {
				refs.referencesLocalCtx = true;
				analyzeActionChunks(((SetAttr) chunk).rhsChunks, refs);
			}
			else if (chunk instanceof ArgRef
					|| chunk instanceof LocalRef
					|| chunk instanceof RetValueRef
					|| chunk instanceof TokenRef
					|| chunk instanceof LabelRef
					|| chunk instanceof TokenPropertyRef
					|| chunk instanceof RulePropertyRef) {
				refs.referencesLocalCtx = true;
			}
			else {
				// ActionTemplate or unrecognized custom ActionChunk: conservatively require typed ctx and disallow outlining.
				refs.referencesLocalCtx = true;
				refs.referencesPredIndex = true;
			}
		}
	}
}
