/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.automata;

import org.antlr.runtime.CommonToken;
import org.antlr.runtime.Token;
import org.antlr.v4.codegen.CodeGenerator;
import org.antlr.v4.codegen.Target;
import org.antlr.v4.misc.CharSupport;
import org.antlr.v4.misc.EscapeSequenceParsing;
import org.antlr.v4.parse.ANTLRParser;
import org.antlr.v4.runtime.IntStream;
import org.antlr.v4.runtime.Lexer;
import org.antlr.v4.runtime.atn.ATN;
import org.antlr.v4.runtime.atn.ATNState;
import org.antlr.v4.runtime.atn.ActionTransition;
import org.antlr.v4.runtime.atn.AtomTransition;
import org.antlr.v4.runtime.atn.CodePointTransitions;
import org.antlr.v4.runtime.atn.LL1Analyzer;
import org.antlr.v4.runtime.atn.LexerAction;
import org.antlr.v4.runtime.atn.LexerChannelAction;
import org.antlr.v4.runtime.atn.LexerCustomAction;
import org.antlr.v4.runtime.atn.LexerModeAction;
import org.antlr.v4.runtime.atn.LexerMoreAction;
import org.antlr.v4.runtime.atn.LexerPopModeAction;
import org.antlr.v4.runtime.atn.LexerPushModeAction;
import org.antlr.v4.runtime.atn.LexerSkipAction;
import org.antlr.v4.runtime.atn.LexerTypeAction;
import org.antlr.v4.runtime.atn.NotSetTransition;
import org.antlr.v4.runtime.atn.RuleStartState;
import org.antlr.v4.runtime.atn.SetTransition;
import org.antlr.v4.runtime.atn.TokensStartState;
import org.antlr.v4.runtime.atn.Transition;
import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.misc.MurmurHash;
import org.antlr.v4.runtime.misc.NotNull;
import org.antlr.v4.runtime.misc.Nullable;
import org.antlr.v4.runtime.misc.Utils;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.LexerGrammar;
import org.antlr.v4.tool.Rule;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.RangeAST;
import org.antlr.v4.tool.ast.TerminalAST;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the lexer ATN, including character sets, ranges, literals, and lexer commands.
 */
public class LexerATNFactory extends ParserATNFactory {
	@Nullable
	public STGroup codegenTemplates;

	/**
	 * Provides a map of names of predefined constants which are likely to
	 * appear as the argument for lexer commands. These names would be resolved
	 * by the Java compiler for lexer commands that are translated to embedded
	 * actions, but are required during code generation for creating
	 * {@link LexerAction} instances that are usable by a lexer interpreter.
	 */
	public static final Map<String, Integer> COMMON_CONSTANTS = new HashMap<String, Integer>();
	static {
		COMMON_CONSTANTS.put("HIDDEN", Lexer.HIDDEN);
		COMMON_CONSTANTS.put("DEFAULT_TOKEN_CHANNEL", Lexer.DEFAULT_TOKEN_CHANNEL);
		COMMON_CONSTANTS.put("DEFAULT_MODE", Lexer.DEFAULT_MODE);
		COMMON_CONSTANTS.put("SKIP", Lexer.SKIP);
		COMMON_CONSTANTS.put("MORE", Lexer.MORE);
		COMMON_CONSTANTS.put("EOF", Lexer.EOF);
		COMMON_CONSTANTS.put("MAX_CHAR_VALUE", Lexer.MAX_CHAR_VALUE);
		COMMON_CONSTANTS.put("MIN_CHAR_VALUE", Lexer.MIN_CHAR_VALUE);
	}

	private final List<String> ruleCommands = new ArrayList<String>();

	/**
	 * Maps from an action index to a {@link LexerAction} object.
	 */
	protected Map<Integer, LexerAction> indexToActionMap = new HashMap<Integer, LexerAction>();
	/**
	 * Maps from a {@link LexerAction} object to the action index.
	 */
	protected Map<LexerAction, Integer> actionToIndexMap = new HashMap<LexerAction, Integer>();

	private boolean codegenTemplatesLoaded;

	/**
	 * Creates a lexer ATN factory from {@code g}.
	 *
	 * @param g the {@code LexerGrammar} value
	 */
	public LexerATNFactory(LexerGrammar g) {
		super(g);
		String language = g.getOptionString("language");
		if (getClass() != LexerATNFactory.class || (language != null && !"Java".equals(language))) {
			// Load eagerly for subclasses reading public codegenTemplates directly and
			// for non-Java targets so missing-target errors precede lexer command warnings.
			CodeGenerator gen = new CodeGenerator(g.tool, null, language);
			Target target = gen.getTarget();
			codegenTemplates = target != null ? target.getTemplates() : null;
			codegenTemplatesLoaded = true;
		}
	}

	private STGroup getCodegenTemplates() {
		if (!codegenTemplatesLoaded) {
			codegenTemplatesLoaded = true;
			if (codegenTemplates == null) {
				String language = g.getOptionString("language");
				CodeGenerator gen = new CodeGenerator(g.tool, null, language);
				Target target = gen.getTarget();
				codegenTemplates = target != null ? target.getTemplates() : null;
			}
		}
		return codegenTemplates;
	}

	/**
	 * Returns the common constants.
	 *
	 * @return the common constants
	 */
	public static Set<String> getCommonConstants() {
		return COMMON_CONSTANTS.keySet();
	}

	@Override
	protected boolean trackEpsilonBlocks() {
		return getClass() != LexerATNFactory.class;
	}

	@Override
	protected boolean trackEpsilonClosureBlocks() {
		return true;
	}

	/**
	 * Creates ATN.
	 *
	 * @return the resulting {@code ATN}
	 */
	@Override
	public ATN createATN() {
		// BUILD ALL START STATES (ONE PER MODE)
		Set<String> modes = ((LexerGrammar) g).modes.keySet();
		for (String modeName : modes) {
			// create s0, start state; implied Tokens rule node
			TokensStartState startState = newState(TokensStartState.class, null);
			atn.defineMode(modeName, startState);
		}

		// INIT ACTION, RULE->TOKEN_TYPE MAP
		atn.ruleToTokenType = new int[g.rules.size()];
		for (Rule r : g.rules.values()) {
			atn.ruleToTokenType[r.index] = g.getTokenType(r.name);
		}

		// CREATE ATN FOR EACH RULE
		_createATN(g.rules.values());

		atn.lexerActions = new LexerAction[indexToActionMap.size()];
		for (Map.Entry<Integer, LexerAction> entry : indexToActionMap.entrySet()) {
			atn.lexerActions[entry.getKey()] = entry.getValue();
		}

		// LINK MODE START STATE TO EACH TOKEN RULE
		for (String modeName : modes) {
			List<Rule> rules = ((LexerGrammar)g).modes.get(modeName);
			TokensStartState startState = atn.modeNameToStartState.get(modeName);
			for (Rule r : rules) {
				if ( !r.isFragment() ) {
					RuleStartState s = atn.ruleToStartState[r.index];
					epsilon(startState, s);
				}
			}
		}

		ATNOptimizer.optimize(g, atn);
		if (!preventEpsilonClosureBlocks.isEmpty()) {
			checkEpsilonClosureBlocks(LL1Analyzer.createSingleThreaded(atn));
		}
		LexerQuantifierSimplifier.simplify(atn);
		return atn;
	}

	/**
	 * Builds the ATN fragment for one rule.
	 *
	 * @param ruleAST rule AST being entered or finished
	 * @param name the name
	 * @param blk ATN fragment for the rule body
	 * @return the resulting {@code Handle}
	 */
	@Override
	public Handle rule(GrammarAST ruleAST, String name, Handle blk) {
		ruleCommands.clear();
		return super.rule(ruleAST, name, blk);
	}

	/**
	 * Builds the ATN fragment for an action.
	 *
	 * @param action action AST from the grammar
	 * @return the resulting {@code Handle}
	 */
	@Override
	public Handle action(ActionAST action) {
		int ruleIndex = currentRule.index;
		int actionIndex = g.lexerActions.get(action);
		LexerCustomAction lexerAction = new LexerCustomAction(ruleIndex, actionIndex);
		return action(action, lexerAction);
	}

	protected int getLexerActionIndex(LexerAction lexerAction) {
		Integer lexerActionIndex = actionToIndexMap.get(lexerAction);
		if (lexerActionIndex == null) {
			lexerActionIndex = actionToIndexMap.size();
			actionToIndexMap.put(lexerAction, lexerActionIndex);
			indexToActionMap.put(lexerActionIndex, lexerAction);
		}

		return lexerActionIndex;
	}

	/**
	 * Builds the ATN fragment for an action.
	 *
	 * @param action action text; a blank string becomes an epsilon edge
	 * @return the resulting {@code Handle}
	 */
	@Override
	public Handle action(String action) {
		if (action.trim().isEmpty()) {
			ATNState left = newState(null);
			ATNState right = newState(null);
			epsilon(left, right);
			return new Handle(left, right);
		}

		// define action AST for this rule as if we had found in grammar
        ActionAST ast =	new ActionAST(new CommonToken(ANTLRParser.ACTION, action));
		currentRule.defineActionInAlt(currentOuterAlt, ast);
		return action(ast);
	}

	protected Handle action(GrammarAST node, LexerAction lexerAction) {
		ATNState left = newState(node);
		ATNState right = newState(node);
		boolean isCtxDependent = false;
		int lexerActionIndex = getLexerActionIndex(lexerAction);
		ActionTransition a =
			new ActionTransition(right, currentRule.index, lexerActionIndex, isCtxDependent);
		left.addTransition(a);
		node.atnState = left;
		Handle h = new Handle(left, right);
		return h;
	}

	/**
	 * Builds the lexer construct alt commands.
	 *
	 * @param alt alternative being built
	 * @param cmds lexer-command fragment to append
	 * @return the resulting {@code Handle}
	 */
	@Override
	public Handle lexerAltCommands(Handle alt, Handle cmds) {
		if (alt == null) {
			return cmds;
		}
		if (cmds == null) {
			return alt;
		}
		Handle h = new Handle(alt.left, cmds.right);
		epsilon(alt.right, cmds.left);
		return h;
	}

	/**
	 * Builds the lexer construct call command.
	 *
	 * @param ID the {@code GrammarAST} value
	 * @param arg argument of a lexer command or rule reference
	 * @return the resulting {@code Handle}
	 */
	@Override
	public Handle lexerCallCommand(GrammarAST ID, GrammarAST arg) {
		LexerAction lexerAction = createLexerAction(ID, arg);
		if (lexerAction != null) {
			return action(ID, lexerAction);
		}

		STGroup templates = getCodegenTemplates();
		if (templates == null) {
			// suppress reporting a single missing template when the target couldn't be loaded
			return epsilon(ID);
		}

		// fall back to standard action generation for the command
		ST cmdST = templates.getInstanceOf("Lexer" +
												  CharSupport.capitalize(ID.getText())+
												  "Command");
		if (cmdST == null) {
			g.tool.errMgr.grammarError(ErrorType.INVALID_LEXER_COMMAND, g.fileName, ID.token, ID.getText());
			return epsilon(ID);
		}

		if (cmdST.impl.formalArguments == null || !cmdST.impl.formalArguments.containsKey("arg")) {
			g.tool.errMgr.grammarError(ErrorType.UNWANTED_LEXER_COMMAND_ARGUMENT, g.fileName, ID.token, ID.getText());
			return epsilon(ID);
		}

		cmdST.add("arg", arg.getText());
		cmdST.add("grammar", arg.g);
		return action(cmdST.render());
	}

	@Override
	public Handle lexerCommand(GrammarAST ID) {
		LexerAction lexerAction = createLexerAction(ID, null);
		if (lexerAction != null) {
			return action(ID, lexerAction);
		}

		STGroup templates = getCodegenTemplates();
		if (templates == null) {
			// suppress reporting a single missing template when the target couldn't be loaded
			return epsilon(ID);
		}

		// fall back to standard action generation for the command
		ST cmdST = templates.getInstanceOf("Lexer" +
				CharSupport.capitalize(ID.getText()) +
				"Command");
		if (cmdST == null) {
			g.tool.errMgr.grammarError(ErrorType.INVALID_LEXER_COMMAND, g.fileName, ID.token, ID.getText());
			return epsilon(ID);
		}

		if (cmdST.impl.formalArguments != null && cmdST.impl.formalArguments.containsKey("arg")) {
			g.tool.errMgr.grammarError(ErrorType.MISSING_LEXER_COMMAND_ARGUMENT, g.fileName, ID.token, ID.getText());
			return epsilon(ID);
		}

		return action(cmdST.render());
	}

	@Override
	public Handle range(GrammarAST a, GrammarAST b) {
		ATNState left = newState(a);
		ATNState right = newState(b);
		int t1 = CharSupport.getCharValueFromGrammarCharLiteral(a.getText());
		int t2 = CharSupport.getCharValueFromGrammarCharLiteral(b.getText());
		// An inverted or out-of-range pair must not become an edge. checkRange
		// reports the diagnostic; a transition here would match input the
		// grammar did not write.
		if (!checkRange(a, b, t1, t2)) {
			return new Handle(left, left);
		}
		checkRangeUnimpliedCharacters(a, t1, t2);
		if (isCurrentRuleCaseInsensitive()) {
			IntervalSet folded = new IntervalSet();
			CaseInsensitiveRangeFolder.foldRange(t1, t2, folded);
			left.addTransition(CaseInsensitiveRangeFolder.createSetOrRangeTransition(right, folded));
		}
		else {
			left.addTransition(CodePointTransitions.createWithCodePointRange(right, t1, t2));
		}
		a.atnState = left;
		b.atnState = left;
		return new Handle(left, right);
	}

	@Override
	public Handle set(GrammarAST associatedAST, List<GrammarAST> alts, boolean invert) {
		ATNState left = newState(associatedAST);
		ATNState right = newState(associatedAST);
		IntervalSet set = new IntervalSet();
		boolean caseInsensitive = isCurrentRuleCaseInsensitive();
		for (GrammarAST t : alts) {
			if ( t.getType()==ANTLRParser.RANGE ) {
				int a = CharSupport.getCharValueFromGrammarCharLiteral(t.getChild(0).getText());
				int b = CharSupport.getCharValueFromGrammarCharLiteral(t.getChild(1).getText());
				if (checkRange((GrammarAST) t.getChild(0), (GrammarAST) t.getChild(1), a, b)) {
					checkRangeUnimpliedCharacters(t, a, b);
					addRangeToSet(associatedAST, set, a, b, caseInsensitive);
				}
			}
			else if ( t.getType()==ANTLRParser.LEXER_CHAR_SET ) {
				set.addAll(getSetFromCharSetLiteral(t));
			}
			else if ( t.getType()==ANTLRParser.STRING_LITERAL ) {
				int c = CharSupport.getCharValueFromGrammarCharLiteral(t.getText());
				if ( c != -1 ) {
					addCodePointToSet(associatedAST, set, c, caseInsensitive);
				}
				else {
					g.tool.errMgr.grammarError(ErrorType.INVALID_LITERAL_IN_LEXER_SET,
											   g.fileName, t.getToken(), t.getText());
				}
			}
			else if ( t.getType()==ANTLRParser.TOKEN_REF ) {
				g.tool.errMgr.grammarError(ErrorType.UNSUPPORTED_REFERENCE_IN_LEXER_SET,
										   g.fileName, t.getToken(), t.getText());
			}
		}
		if ( invert ) {
			left.addTransition(new NotSetTransition(right, set));
		}
		else {
			left.addTransition(CaseInsensitiveRangeFolder.createSetOrRangeTransition(right, set));
		}
		associatedAST.atnState = left;
		return new Handle(left, right);
	}

	private static boolean containsOutOfRangeExtendedEscape(String literal) {
		int from = 0;
		while (from < literal.length()) {
			int start = literal.indexOf("\\u{", from);
			if (start < 0) return false;
			int end = literal.indexOf('}', start + 3);
			if (end < 0) return false;
			try {
				int value = Integer.parseInt(literal.substring(start + 3, end), 16);
				if (value > Lexer.MAX_CHAR_VALUE) return true;
			}
			catch (NumberFormatException ignored) {
				// The grammar lexer reports a non-hex body itself.
			}
			from = end + 1;
		}
		return false;
	}

	protected boolean checkRange(GrammarAST leftNode, GrammarAST rightNode, int leftValue, int rightValue) {
		boolean result = true;
		if (leftValue == -1) {
			result = false;
			g.tool.errMgr.grammarError(ErrorType.INVALID_LITERAL_IN_LEXER_SET,
					g.fileName, leftNode.getToken(), leftNode.getText());
		}
		if (rightValue == -1) {
			result = false;
			g.tool.errMgr.grammarError(ErrorType.INVALID_LITERAL_IN_LEXER_SET,
					g.fileName, rightNode.getToken(), rightNode.getText());
		}
		if (result && (leftValue > Lexer.MAX_CHAR_VALUE || rightValue > Lexer.MAX_CHAR_VALUE)) {
			result = false;
			g.tool.errMgr.grammarError(ErrorType.INVALID_LITERAL_IN_LEXER_SET,
					g.fileName, leftNode.getToken(), leftNode.getText() + ".." + rightNode.getText());
		}
		if (!result) return result;

		if (rightValue < leftValue) {
			g.tool.errMgr.grammarError(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED,
					g.fileName, leftNode.parent.getToken(), leftNode.getText() + ".." + rightNode.getText());
			return false;
		}
		return result;
	}

	/** For a lexer, a string is a sequence of char to match.  That is,
	 *  "fog" is treated as 'f' 'o' 'g' not as a single transition in
	 *  the DFA.  Machine== o-'f'-&gt;o-'o'-&gt;o-'g'-&gt;o and has n+1 states
	 *  for n characters.
	 */
	@Override
	public Handle stringLiteral(TerminalAST stringLiteralAST) {
		String chars = stringLiteralAST.getText();
		ATNState left = newState(stringLiteralAST);
		ATNState right;
		String s = CharSupport.getStringFromGrammarStringLiteral(chars);
		if (s == null) {
			// The grammar lexer already reports a bad short escape. An
			// extended escape past U+10FFFF is accepted by that lexer and
			// would otherwise disappear with no diagnostic.
			if (containsOutOfRangeExtendedEscape(chars)) {
				g.tool.errMgr.grammarError(ErrorType.INVALID_ESCAPE_SEQUENCE,
						g.fileName, stringLiteralAST.getToken(), chars);
			}
			return new Handle(left, left);
		}
		if (s.isEmpty()) {
			return new Handle(left, left);
		}

		int n = s.length();
		ATNState prev = left;
		right = null;
		boolean caseInsensitive = isCurrentRuleCaseInsensitive();
		for (int i = 0; i < n; ) {
			right = newState(stringLiteralAST);
			int codePoint = s.codePointAt(i);
			Transition transition = caseInsensitive
				? CaseInsensitiveRangeFolder.createCaseInsensitiveCodePointTransition(right, codePoint)
				: CodePointTransitions.createWithCodePoint(right, codePoint);
			prev.addTransition(transition);
			prev = right;
			i += Character.charCount(codePoint);
		}
		stringLiteralAST.atnState = left;
		return new Handle(left, right);
	}

	/** [Aa\t \u1234a-z\]\p{Letter}\-] char sets */
	@Override
	public Handle charSetLiteral(GrammarAST charSetAST) {
		ATNState left = newState(charSetAST);
		ATNState right = newState(charSetAST);
		IntervalSet set = getSetFromCharSetLiteral(charSetAST);
		left.addTransition(new SetTransition(right, set));
		charSetAST.atnState = left;
		return new Handle(left, right);
	}

	private static class CharSetParseState {
		enum Mode {
			/**
			 * No pending range endpoint, including after a finished range.
			 */
			NONE,
			/**
			 * The error constant.
			 */
			ERROR,
			/**
			 * The previous character-set atom was a code point, so a following range is possible.
			 */
			PREV_CODE_POINT,
			/**
			 * The previous character-set atom was a Unicode property.
			 */
			PREV_PROPERTY
		}

		public static final CharSetParseState NONE = new CharSetParseState(Mode.NONE, false, -1, IntervalSet.EMPTY_SET);
		public static final CharSetParseState ERROR = new CharSetParseState(Mode.ERROR, false, -1, IntervalSet.EMPTY_SET);

		public final Mode mode;
		public final boolean inRange;
		public final int prevCodePoint;
		public final IntervalSet prevProperty;

		public CharSetParseState(
				Mode mode,
				boolean inRange,
				int prevCodePoint,
				IntervalSet prevProperty) {
			this.mode = mode;
			this.inRange = inRange;
			this.prevCodePoint = prevCodePoint;
			this.prevProperty = prevProperty;
		}

		@Override
		public String toString() {
			return String.format(
					"%s mode=%s inRange=%s prevCodePoint=%d prevProperty=%s",
					super.toString(),
					mode,
					inRange,
					prevCodePoint,
					prevProperty);
		}

		@Override
		public boolean equals(Object other) {
			if (!(other instanceof CharSetParseState)) {
				return false;
			}
			CharSetParseState that = (CharSetParseState) other;
			if (this == that) {
				return true;
			}
			return Utils.equals(this.mode, that.mode) &&
				Utils.equals(this.inRange, that.inRange) &&
				Utils.equals(this.prevCodePoint, that.prevCodePoint) &&
				Utils.equals(this.prevProperty, that.prevProperty);
		}

		@Override
		public int hashCode() {
			int hash = MurmurHash.initialize();
			hash = MurmurHash.update(hash, mode);
			hash = MurmurHash.update(hash, inRange);
			hash = MurmurHash.update(hash, prevCodePoint);
			hash = MurmurHash.update(hash, prevProperty);
			return MurmurHash.finish(hash, 4);
		}
	}

	public IntervalSet getSetFromCharSetLiteral(GrammarAST charSetAST) {
		String chars = charSetAST.getText();
		chars = chars.substring(1, chars.length() - 1);
		IntervalSet set = new IntervalSet();

		if (chars.length() == 0) {
			g.tool.errMgr.grammarError(ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED,
					g.fileName, charSetAST.getToken(), "[]");
			return set;
		}

		CharSetParseState state = CharSetParseState.NONE;

		int n = chars.length();
		for (int i = 0; i < n; ) {
			if (state.mode == CharSetParseState.Mode.ERROR) {
				return new IntervalSet();
			}
			int c = chars.codePointAt(i);
			int offset = Character.charCount(c);
			if (c == '\\') {
				EscapeSequenceParsing.Result escapeParseResult =
					EscapeSequenceParsing.parseEscape(chars, i);
				EscapeSequenceParsing.Result.Type escType = escapeParseResult.type;
				if (escType == EscapeSequenceParsing.Result.Type.CODE_POINT) {
					state = applyPrevStateAndMoveToCodePoint(charSetAST, set, state, escapeParseResult.codePoint);
				}
				else if (escType == EscapeSequenceParsing.Result.Type.PROPERTY) {
					state = applyPrevStateAndMoveToProperty(charSetAST, set, state, escapeParseResult.propertyIntervalSet);
				}
				else {
					String invalid = chars.substring(escapeParseResult.startOffset,
					                                 escapeParseResult.startOffset+escapeParseResult.parseLength);
					g.tool.errMgr.grammarError(ErrorType.INVALID_ESCAPE_SEQUENCE,
					                           g.fileName, charSetAST.getToken(), invalid);
					state = CharSetParseState.ERROR;
				}
				offset = escapeParseResult.parseLength;
			}
			// '-' is a range operator only when a real left endpoint is pending.
			// After a finished range the state is NONE and prevCodePoint is -1;
			// treating '-' as a range then widens the set through EOF.
			else if (c == '-' && !state.inRange && i != 0 && i != n - 1
					&& (state.mode == CharSetParseState.Mode.PREV_CODE_POINT
						|| state.mode == CharSetParseState.Mode.PREV_PROPERTY)) {
				if (state.mode == CharSetParseState.Mode.PREV_PROPERTY) {
					g.tool.errMgr.grammarError(ErrorType.UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE,
							g.fileName, charSetAST.getToken(), charSetAST.getText());
					state = CharSetParseState.ERROR;
				}
				else {
					state = new CharSetParseState(state.mode, true, state.prevCodePoint, state.prevProperty);
				}
			}
			else {
				state = applyPrevStateAndMoveToCodePoint(charSetAST, set, state, c);
			}
			i += offset;
		}
		if (state.mode == CharSetParseState.Mode.ERROR) {
			return new IntervalSet();
		}
		// Whether or not we were in a range, we'll add the last code point found to the set.
		applyPrevState(charSetAST, set, state);
		return set;
	}

	private CharSetParseState applyPrevStateAndMoveToCodePoint(
			GrammarAST charSetAST,
			IntervalSet set,
			CharSetParseState state,
			int codePoint) {
		if (state.inRange) {
			if (state.prevCodePoint > codePoint) {
				g.tool.errMgr.grammarError(
						ErrorType.EMPTY_STRINGS_AND_SETS_NOT_ALLOWED,
						g.fileName,
						charSetAST.getToken(),
						CharSupport.getRangeEscapedString(state.prevCodePoint, codePoint));
			}
			else {
				checkRangeUnimpliedCharacters(charSetAST, state.prevCodePoint, codePoint);
				addRangeToSet(charSetAST, set, state.prevCodePoint, codePoint, isCurrentRuleCaseInsensitive());
			}
			state = CharSetParseState.NONE;
		}
		else {
			applyPrevState(charSetAST, set, state);
			state = new CharSetParseState(
					CharSetParseState.Mode.PREV_CODE_POINT,
					false,
					codePoint,
					IntervalSet.EMPTY_SET);
		}
		return state;
	}

	private CharSetParseState applyPrevStateAndMoveToProperty(
			GrammarAST charSetAST,
			IntervalSet set,
			CharSetParseState state,
			IntervalSet property) {
		if (state.inRange) {
			g.tool.errMgr.grammarError(ErrorType.UNICODE_PROPERTY_NOT_ALLOWED_IN_RANGE,
						   g.fileName, charSetAST.getToken(), charSetAST.getText());
			return CharSetParseState.ERROR;
		}
		else {
			applyPrevState(charSetAST, set, state);
			state = new CharSetParseState(
					CharSetParseState.Mode.PREV_PROPERTY,
					false,
					-1,
					property);
		}
		return state;
	}

	private void applyPrevState(GrammarAST charSetAST, IntervalSet set, CharSetParseState state) {
		if (state.mode == CharSetParseState.Mode.PREV_CODE_POINT) {
			addCodePointToSet(charSetAST, set, state.prevCodePoint, isCurrentRuleCaseInsensitive());
		}
		else if (state.mode == CharSetParseState.Mode.PREV_PROPERTY) {
			set.addAll(state.prevProperty);
		}
	}

	private boolean isCurrentRuleCaseInsensitive() {
		return currentRule != null && currentRule.isCaseInsensitive();
	}

	private void checkRangeUnimpliedCharacters(GrammarAST ast, int from, int to) {
		String unimplied = CaseInsensitiveRangeFolder.findUnimpliedCharacters(from, to);
		if (unimplied != null) {
			g.tool.errMgr.grammarError(
				ErrorType.RANGE_PROBABLY_CONTAINS_NOT_IMPLIED_CHARACTERS,
				g.fileName,
				ast.getToken(),
				CharSupport.getANTLRCharLiteralForChar(from),
				CharSupport.getANTLRCharLiteralForChar(to),
				unimplied);
		}
	}

	private void addRangeToSet(GrammarAST ast, IntervalSet set, int a, int b, boolean caseInsensitive) {
		if (!caseInsensitive) {
			checkSetCollision(ast, set, a, b);
			set.add(a, b);
		}
		else if (CaseInsensitiveRangeFolder.addFoldedRangeCheckingOverlap(set, a, b)) {
			reportSetCollision(ast, a, b);
		}
	}

	private void addCodePointToSet(GrammarAST ast, IntervalSet set, int cp, boolean caseInsensitive) {
		if (!caseInsensitive) {
			checkSetCollision(ast, set, cp);
			set.add(cp);
		}
		else if (CaseInsensitiveRangeFolder.addFoldedCodePointCheckingOverlap(set, cp)) {
			reportSetCollision(ast, cp, cp);
		}
	}

	protected void checkSetCollision(GrammarAST ast, IntervalSet set, int el) {
		checkSetCollision(ast, set, el, el);
	}

	protected void checkSetCollision(GrammarAST ast, IntervalSet set, int a, int b) {
		if (CaseInsensitiveRangeFolder.hasIntervalOverlap(set, a, b)) {
			reportSetCollision(ast, a, b);
		}
	}

	private void reportSetCollision(GrammarAST ast, int a, int b) {
		g.tool.errMgr.grammarError(ErrorType.CHARACTERS_COLLISION_IN_SET, g.fileName, ast.getToken(),
			CharSupport.getRangeEscapedString(a, b), CaseInsensitiveRangeFolder.formatSetCollisionText(ast));
	}

	@Override
	public Handle tokenRef(TerminalAST node) {
		// Ref to EOF in lexer yields char transition on -1
		if ( node.getText().equals("EOF") ) {
			ATNState left = newState(node);
			ATNState right = newState(node);
			left.addTransition(new AtomTransition(right, IntStream.EOF));
			return new Handle(left, right);
		}
		return _ruleRef(node);
	}

	@Nullable
	private LexerAction createLexerAction(@NotNull GrammarAST ID, @Nullable GrammarAST arg) {
		String command = ID.getText();
		checkCommands(command, ID.getToken());

		if ("skip".equals(command) && arg == null) {
			return LexerSkipAction.INSTANCE;
		}
		else if ("more".equals(command) && arg == null) {
			return LexerMoreAction.INSTANCE;
		}
		else if ("popMode".equals(command) && arg == null) {
			return LexerPopModeAction.INSTANCE;
		}
		else if ("mode".equals(command) && arg != null) {
			String modeName = arg.getText();
			Integer mode = getModeConstantValue(modeName, arg.getToken());
			if (mode == null) {
				return null;
			}

			return new LexerModeAction(mode);
		}
		else if ("pushMode".equals(command) && arg != null) {
			String modeName = arg.getText();
			Integer mode = getModeConstantValue(modeName, arg.getToken());
			if (mode == null) {
				return null;
			}

			return new LexerPushModeAction(mode);
		}
		else if ("type".equals(command) && arg != null) {
			String typeName = arg.getText();
			Integer type = getTokenConstantValue(typeName, arg.getToken());
			if (type == null) {
				return null;
			}

			return new LexerTypeAction(type);
		}
		else if ("channel".equals(command) && arg != null) {
			String channelName = arg.getText();
			Integer channel = getChannelConstantValue(channelName, arg.getToken());
			if (channel == null) {
				return null;
			}

			return new LexerChannelAction(channel);
		}
		else {
			return null;
		}
	}

	private void checkCommands(String command, Token commandToken) {
		// Command combinations list: https://github.com/antlr/antlr4/issues/1388#issuecomment-263344701
		if (!command.equals("pushMode") && !command.equals("popMode")) {
			if (ruleCommands.contains(command)) {
				g.tool.errMgr.grammarError(ErrorType.DUPLICATED_COMMAND, g.fileName, commandToken, command);
			}

			String firstCommand = null;

            switch (command) {
                case "skip":
                    if (ruleCommands.contains("more")) {
                        firstCommand = "more";
                    } else if (ruleCommands.contains("type")) {
                        firstCommand = "type";
                    } else if (ruleCommands.contains("channel")) {
                        firstCommand = "channel";
                    }
                    break;
                case "more":
                    if (ruleCommands.contains("skip")) {
                        firstCommand = "skip";
                    } else if (ruleCommands.contains("type")) {
                        firstCommand = "type";
                    } else if (ruleCommands.contains("channel")) {
                        firstCommand = "channel";
                    }
                    break;
                case "type":
                case "channel":
                    if (ruleCommands.contains("more")) {
                        firstCommand = "more";
                    } else if (ruleCommands.contains("skip")) {
                        firstCommand = "skip";
                    }
                    break;
            }

			if (firstCommand != null) {
				g.tool.errMgr.grammarError(ErrorType.INCOMPATIBLE_COMMANDS, g.fileName, commandToken, firstCommand, command);
			}
		}

		ruleCommands.add(command);
	}

	@Nullable
	private Integer getModeConstantValue(@Nullable String modeName, @Nullable Token token) {
		if (modeName == null) {
			return null;
		}

		if (modeName.equals("DEFAULT_MODE")) {
			return Lexer.DEFAULT_MODE;
		}
		if (COMMON_CONSTANTS.containsKey(modeName)) {
			g.tool.errMgr.grammarError(ErrorType.MODE_CONFLICTS_WITH_COMMON_CONSTANTS, g.fileName, token, token.getText());
			return null;
		}

		List<String> modeNames = new ArrayList<String>(((LexerGrammar)g).modes.keySet());
		int mode = modeNames.indexOf(modeName);
		if (mode >= 0) {
			return mode;
		}

		try {
			return Integer.parseInt(modeName);
		} catch (NumberFormatException ex) {
			g.tool.errMgr.grammarError(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_MODE_NAME, g.fileName, token, token.getText());
			return null;
		}
	}

	@Nullable
	private Integer getTokenConstantValue(@Nullable String tokenName, @Nullable Token token) {
		if (tokenName == null) {
			return null;
		}

		if (tokenName.equals("EOF")) {
			return Lexer.EOF;
		}
		if (COMMON_CONSTANTS.containsKey(tokenName)) {
			g.tool.errMgr.grammarError(ErrorType.TOKEN_CONFLICTS_WITH_COMMON_CONSTANTS, g.fileName, token, token.getText());
			return null;
		}

		int tokenType = g.getTokenType(tokenName);
		if (tokenType != org.antlr.v4.runtime.Token.INVALID_TYPE) {
			return tokenType;
		}

		try {
			return Integer.parseInt(tokenName);
		} catch (NumberFormatException ex) {
			g.tool.errMgr.grammarError(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_TOKEN_NAME, g.fileName, token, token.getText());
			return null;
		}
	}

	@Nullable
	private Integer getChannelConstantValue(@Nullable String channelName, @Nullable Token token) {
		if (channelName == null) {
			return null;
		}

		if (channelName.equals("HIDDEN")) {
			return Lexer.HIDDEN;
		}
		if (channelName.equals("DEFAULT_TOKEN_CHANNEL")) {
			return Lexer.DEFAULT_TOKEN_CHANNEL;
		}
		if (COMMON_CONSTANTS.containsKey(channelName)) {
			g.tool.errMgr.grammarError(ErrorType.CHANNEL_CONFLICTS_WITH_COMMON_CONSTANTS, g.fileName, token, token.getText());
			return null;
		}

		int channelValue = g.getChannelValue(channelName);
		if (channelValue >= org.antlr.v4.runtime.Token.MIN_USER_CHANNEL_VALUE) {
			return channelValue;
		}

		try {
			return Integer.parseInt(channelName);
		} catch (NumberFormatException ex) {
			g.tool.errMgr.grammarError(ErrorType.CONSTANT_VALUE_IS_NOT_A_RECOGNIZED_CHANNEL_NAME, g.fileName, token, token.getText());
			return null;
		}
	}
}
