/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.parse;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.CharStream;
import org.antlr.runtime.CommonToken;
import org.antlr.runtime.CommonTokenStream;
import org.antlr.runtime.RecognitionException;
import org.antlr.runtime.RecognizerSharedState;
import org.antlr.runtime.Token;
import org.antlr.runtime.TokenSource;
import org.antlr.runtime.TokenStream;
import org.antlr.runtime.tree.CommonTreeNodeStream;
import org.antlr.runtime.tree.TreeNodeStream;
import org.antlr.v4.automata.ATNFactory;
import org.antlr.v4.codegen.OutputModelController;
import org.antlr.v4.codegen.SourceGenTriggers;
import org.antlr.v4.semantics.BlankActionSplitterListener;
import org.antlr.v4.tool.ANTLRMessage;
import org.antlr.v4.tool.ANTLRToolListener;
import org.antlr.v4.tool.ErrorManager;
import org.antlr.v4.tool.ErrorType;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.ast.ActionAST;
import org.antlr.v4.tool.ast.AltAST;
import org.antlr.v4.tool.ast.BlockAST;
import org.antlr.v4.tool.ast.GrammarAST;
import org.antlr.v4.tool.ast.NotAST;
import org.antlr.v4.tool.ast.PredAST;
import org.antlr.v4.tool.ast.RuleAST;
import org.antlr.v4.tool.ast.RuleRefAST;
import org.antlr.v4.tool.ast.SetAST;
import org.antlr.v4.tool.ast.TerminalAST;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared test utilities for ANTLR 3 legacy lexers, parsers, and tree walkers:
 * scripted node/char/token streams, quiet error-capturing recognizer subclasses,
 * concise AST builders, and reflection helpers.
 */
public final class ScriptedTreeTestSupport {

	public static final ANTLRToolListener SILENT = new SilentListener();

	private ScriptedTreeTestSupport() {
	}

	/** No-op {@link ANTLRToolListener} silencing diagnostic output. */
	public static final class SilentListener implements ANTLRToolListener {
		@Override public void info(String msg) { }
		@Override public void error(ANTLRMessage msg) { }
		@Override public void warning(ANTLRMessage msg) { }
	}

	/** Capturing {@link ANTLRToolListener} recording info, error, and warning messages. */
	public static final class CapturingListener implements ANTLRToolListener {
		public final List<String> infos = new ArrayList<String>();
		public final List<ANTLRMessage> errors = new ArrayList<ANTLRMessage>();
		public final List<ANTLRMessage> warnings = new ArrayList<ANTLRMessage>();

		@Override public void info(String msg) { infos.add(msg); }
		@Override public void error(ANTLRMessage msg) { errors.add(msg); }
		@Override public void warning(ANTLRMessage msg) { warnings.add(msg); }
	}

	/**
	 * Scripted {@link CommonTreeNodeStream} emitting an exact sequence of AST
	 * nodes (with {@link CommonTreeNodeStream#eof} explicitly initialized).
	 */
	public static final class ScriptedTreeNodeStream extends CommonTreeNodeStream {
		private final Object[] scriptedNodes;
		private int nextIdx;

		public ScriptedTreeNodeStream(Object... nodes) {
			super(new GrammarASTAdaptor(), new GrammarAST(new CommonToken(Token.INVALID_TOKEN_TYPE, "ROOT")));
			this.eof = new GrammarAST(new CommonToken(Token.EOF, "EOF"));
			this.scriptedNodes = nodes;
			this.nextIdx = 0;
		}

		@Override
		public boolean isEOF(Object o) {
			return o == eof || (o instanceof GrammarAST && ((GrammarAST) o).getType() == Token.EOF);
		}

		@Override
		public Object nextElement() {
			if (nextIdx < scriptedNodes.length) {
				Object next = scriptedNodes[nextIdx++];
				return isEOF(next) ? eof : next;
			}
			return eof;
		}
	}

	/**
	 * Deterministic {@link ANTLRStringStream} supporting either a lookahead flip
	 * at {@code flipPos} or a scripted {@code LA(2)} override sequence.
	 */
	public static final class ScriptedCharStream extends ANTLRStringStream {
		private final int flipPos;
		private final int passReads;
		private final int firstLa1;
		private final int thenLa1;
		private int flipReads;
		private final int[] la2Overrides;
		private int la2Calls;
		private final boolean repeatLastLa2;

		public ScriptedCharStream(String input, int flipPos, int firstLa1, int thenLa1) {
			this(input, flipPos, 1, firstLa1, thenLa1);
		}

		public ScriptedCharStream(String input, int flipPos, int passReads, int firstLa1, int thenLa1) {
			super(input);
			this.flipPos = flipPos;
			this.passReads = passReads;
			this.firstLa1 = firstLa1;
			this.thenLa1 = thenLa1;
			this.la2Overrides = null;
			this.repeatLastLa2 = false;
		}

		public ScriptedCharStream(String input, int[] la2Overrides, boolean repeatLastLa2) {
			super(input);
			this.flipPos = -1;
			this.passReads = 0;
			this.firstLa1 = 0;
			this.thenLa1 = 0;
			this.la2Overrides = la2Overrides;
			this.repeatLastLa2 = repeatLastLa2;
		}

		@Override
		public int LA(int i) {
			if (i == 1 && flipPos >= 0 && index() == flipPos) {
				return flipReads++ < passReads ? firstLa1 : thenLa1;
			}
			if (i == 2 && la2Overrides != null) {
				if (la2Calls < la2Overrides.length) {
					return la2Overrides[la2Calls++];
				}
				if (repeatLastLa2 && la2Overrides.length > 0) {
					return la2Overrides[la2Overrides.length - 1];
				}
			}
			return super.LA(i);
		}
	}

	/** Quiet {@link ANTLRLexer} capturing syntax and grammar errors. */
	public static class QuietAntlrLexer extends ANTLRLexer {
		public final List<String> errors = new ArrayList<String>();
		public final List<ErrorType> grammarErrors = new ArrayList<ErrorType>();
		public boolean[] lexerRuleSequence;
		private int lexerRuleIdx;

		public QuietAntlrLexer(CharStream input) {
			super(input);
			state.tokenStartCharIndex = 0;
		}

		public QuietAntlrLexer(CharStream input, RecognizerSharedState state) {
			super(input, state);
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }

		@Override
		public void grammarError(ErrorType etype, Token token, Object... args) {
			grammarErrors.add(etype);
		}

		@Override
		public boolean inLexerRule() {
			if (lexerRuleSequence != null && lexerRuleSequence.length > 0) {
				int idx = lexerRuleIdx < lexerRuleSequence.length ? lexerRuleIdx++ : lexerRuleSequence.length - 1;
				return lexerRuleSequence[idx];
			}
			return super.inLexerRule();
		}

		public void setBacktracking(int level) { state.backtracking = level; }
		public boolean isFailed() { return state.failed; }
		public int getStateType() { return state.type; }
		public RecognizerSharedState getState() { return state; }
	}

	/** Quiet {@link ANTLRParser} capturing errors and exposing parser state. */
	public static class QuietAntlrParser extends ANTLRParser {
		public final List<String> errors = new ArrayList<String>();
		public final List<ErrorType> grammarErrors = new ArrayList<ErrorType>();

		public QuietAntlrParser(TokenStream input) {
			super(input);
			setTreeAdaptor(new GrammarASTAdaptor());
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
		@Override public void grammarError(ErrorType etype, Token token, Object... args) { grammarErrors.add(etype); }
		public void pushEmptyFollow() { pushFollow(new org.antlr.runtime.BitSet()); }
		public void setBacktracking(int level) { state.backtracking = level; }
		public boolean isFailed() { return state.failed; }
		public RecognizerSharedState getState() { return state; }
	}

	/** Recording {@link BlankActionSplitterListener} logging callback tags. */
	public static final class RecordingSplitterListener extends BlankActionSplitterListener {
		public final List<String> events = new ArrayList<String>();

		@Override public void qualifiedAttr(String expr, Token x, Token y) { events.add("Q:" + expr); }
		@Override public void setAttr(String expr, Token x, Token rhs) { events.add("SA:" + expr); }
		@Override public void attr(String expr, Token x) { events.add("A:" + expr); }
		@Override public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) { events.add("SNL:" + expr); }
		@Override public void nonLocalAttr(String expr, Token x, Token y) { events.add("NL:" + expr); }
		@Override public void text(String text) { events.add("T:" + text); }
	}

	/** Quiet {@link ActionSplitter} capturing syntax errors. */
	public static class QuietActionSplitter extends ActionSplitter {
		public final List<String> errors = new ArrayList<String>();

		public QuietActionSplitter(CharStream input, ActionSplitterListener delegate) {
			super(input, delegate);
			state.tokenStartCharIndex = 0;
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
		public void setBacktracking(int level) { state.backtracking = level; }
		public boolean isFailed() { return state.failed; }
		public RecognizerSharedState getState() { return state; }
	}

	/** Quiet {@link GrammarTreeVisitor} capturing errors. */
	public static class QuietGrammarTreeVisitor extends GrammarTreeVisitor {
		public final List<String> errors = new ArrayList<String>();
		private final ErrorManager errMgr;

		public QuietGrammarTreeVisitor(TreeNodeStream input) {
			this(input, null);
		}

		public QuietGrammarTreeVisitor(TreeNodeStream input, ErrorManager errMgr) {
			super(input);
			this.errMgr = errMgr;
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
		@Override public ErrorManager getErrorManager() { return errMgr != null ? errMgr : super.getErrorManager(); }
		public void setBacktracking(int level) { state.backtracking = level; }
		public boolean isFailed() { return state.failed; }
	}

	/** Quiet {@link ATNBuilder} capturing errors. */
	public static class QuietATNBuilder extends ATNBuilder {
		public final List<String> errors = new ArrayList<String>();

		public QuietATNBuilder(TreeNodeStream input, ATNFactory factory) {
			super(input, factory);
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
		public void setBacktracking(int level) { state.backtracking = level; }
		public boolean isFailed() { return state.failed; }
	}

	/** Quiet {@link BlockSetTransformer} capturing errors. */
	public static class QuietBlockSetTransformer extends BlockSetTransformer {
		public final List<String> errors = new ArrayList<String>();

		public QuietBlockSetTransformer(TreeNodeStream input, Grammar g, String ruleName) {
			super(input, g);
			setTreeAdaptor(new GrammarASTAdaptor());
			this.currentRuleName = ruleName;
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
		public RecognizerSharedState getState() { return state; }
	}

	/** Quiet {@link LeftRecursiveRuleWalker} capturing errors, with optional rule priming. */
	public static class QuietLeftRecursiveRuleWalker extends LeftRecursiveRuleWalker {
		public final List<String> errors = new ArrayList<String>();

		public QuietLeftRecursiveRuleWalker(TreeNodeStream input) {
			super(input);
		}

		public QuietLeftRecursiveRuleWalker(TreeNodeStream input, String primedRuleName) throws RecognitionException {
			super(new ScriptedTreeNodeStream(
				new RuleAST(ANTLRParser.RULE), down(), ruleRef(primedRuleName),
				new BlockAST(ANTLRParser.BLOCK), down(),
					new AltAST(ANTLRParser.ALT), down(), term(ANTLRParser.TOKEN_REF, "ID"), up(),
				up(), up()));
			rec_rule();
			setTreeNodeStream(input);
			errors.clear();
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
		public void setBacktracking(int level) { state.backtracking = level; }
		public boolean isFailed() { return state.failed; }
	}

	/** Quiet {@link SourceGenTriggers} capturing errors. */
	public static class QuietSourceGenTriggers extends SourceGenTriggers {
		public final List<String> errors = new ArrayList<String>();

		public QuietSourceGenTriggers(TreeNodeStream input, OutputModelController controller) {
			super(input, controller);
		}

		@Override public void emitErrorMessage(String msg) { errors.add(msg); }
		public void setBacktracking(int level) { state.backtracking = level; }
		public boolean isFailed() { return state.failed; }
	}

	// ---- AST & stream builders ----

	public static GrammarAST tok(int type) { return new GrammarAST(new CommonToken(type, "T" + type)); }
	public static GrammarAST node(int type, String text) { return new GrammarAST(new CommonToken(type, text)); }
	public static TerminalAST term(int type, String text) { return new TerminalAST(new CommonToken(type, text)); }
	public static TerminalAST term(int type) { return new TerminalAST(new CommonToken(type, "T" + type)); }
	public static ActionAST act() { return new ActionAST(new CommonToken(ANTLRParser.ACTION, "{}")); }
	public static ActionAST act(String text) { return new ActionAST(new CommonToken(ANTLRParser.ACTION, text)); }
	public static PredAST pred(String text) { return new PredAST(new CommonToken(ANTLRParser.SEMPRED, text)); }
	public static RuleRefAST ruleRef(String name) { return new RuleRefAST(new CommonToken(ANTLRParser.RULE_REF, name)); }
	public static GrammarAST down() { return new GrammarAST(new CommonToken(Token.DOWN, "DOWN")); }
	public static GrammarAST up() { return new GrammarAST(new CommonToken(Token.UP, "UP")); }
	public static GrammarAST eof() { return new GrammarAST(new CommonToken(Token.EOF, "EOF")); }

	public static GrammarAST tree(int type, String text, GrammarAST... children) {
		GrammarAST root = new GrammarAST(new CommonToken(type, text));
		for (GrammarAST c : children) {
			root.addChild(c);
		}
		return root;
	}

	public static AltAST alt(GrammarAST... children) {
		AltAST a = new AltAST(new CommonToken(ANTLRParser.ALT, "ALT"));
		for (GrammarAST c : children) {
			a.addChild(c);
		}
		return a;
	}

	public static BlockAST block(GrammarAST... children) {
		BlockAST b = new BlockAST(new CommonToken(ANTLRParser.BLOCK, "BLOCK"));
		for (GrammarAST c : children) {
			b.addChild(c);
		}
		return b;
	}

	public static SetAST set(GrammarAST... children) {
		SetAST s = new SetAST(ANTLRParser.SET, new CommonToken(ANTLRParser.SET, "SET"), "SET");
		for (GrammarAST c : children) {
			s.addChild(c);
		}
		return s;
	}

	public static NotAST not(GrammarAST child) {
		NotAST n = new NotAST(ANTLRParser.NOT, new CommonToken(ANTLRParser.NOT, "~"));
		if (child != null) {
			n.addChild(child);
		}
		return n;
	}

	public static GrammarAST nilWrap(GrammarAST child) {
		GrammarAST nilRoot = new GrammarASTAdaptor().nil();
		nilRoot.addChild(child);
		return child;
	}

	/** Builds an {@code ^(ELEMENT_OPTIONS ...)} AST containing all 5 option value shapes. */
	public static GrammarAST elemOptsAll() {
		return tree(ANTLRParser.ELEMENT_OPTIONS, "ELEMENT_OPTIONS",
			node(ANTLRParser.ID, "flag"),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k1"), node(ANTLRParser.ID, "v1")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k2"), term(ANTLRParser.STRING_LITERAL, "'s'")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k3"), act("{x}")),
			tree(ANTLRParser.ASSIGN, "=", node(ANTLRParser.ID, "k4"), node(ANTLRParser.INT, "42")));
	}

	public static CommonTreeNodeStream streamOf(GrammarAST root) {
		return new CommonTreeNodeStream(new GrammarASTAdaptor(), root);
	}

	public static ScriptedTreeNodeStream nodesOf(Object... nodes) {
		return new ScriptedTreeNodeStream(nodes);
	}

	public static CommonTokenStream tokenStream(final Token... tokens) {
		return new CommonTokenStream(new TokenSource() {
			private int idx;

			@Override
			public Token nextToken() {
				return idx < tokens.length ? tokens[idx++] : new CommonToken(Token.EOF);
			}

			@Override
			public String getSourceName() {
				return "scripted";
			}
		});
	}

	public static CommonTokenStream tokenStream(int... types) {
		Token[] tokens = new Token[types.length];
		for (int i = 0; i < types.length; i++) {
			tokens[i] = new CommonToken(types[i], "T" + types[i]);
		}
		return tokenStream(tokens);
	}

	public static CommonTokenStream lexGrammar(String text) {
		return new CommonTokenStream(new QuietAntlrLexer(new ANTLRStringStream(text)));
	}

	// ---- Reflection helpers ----

	public static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
		Class<?> cls = target instanceof Class<?> ? (Class<?>) target : target.getClass();
		Method m = findMethod(cls, name, types);
		m.setAccessible(true);
		return m.invoke(target instanceof Class<?> ? null : target, args);
	}

	public static Object invokeNoArg(Object target, String name) throws Exception {
		return invoke(target, name, new Class<?>[0]);
	}

	public static Object getField(Object target, String name) throws Exception {
		Class<?> cls = target instanceof Class<?> ? (Class<?>) target : target.getClass();
		Field f = findField(cls, name);
		f.setAccessible(true);
		return f.get(target instanceof Class<?> ? null : target);
	}

	public static void setField(Object target, String name, Object value) throws Exception {
		Class<?> cls = target instanceof Class<?> ? (Class<?>) target : target.getClass();
		Field f = findField(cls, name);
		f.setAccessible(true);
		f.set(target instanceof Class<?> ? null : target, value);
	}

	private static Method findMethod(Class<?> cls, String name, Class<?>[] types) throws NoSuchMethodException {
		for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
			try {
				return c.getDeclaredMethod(name, types);
			}
			catch (NoSuchMethodException ignored) {
			}
		}
		throw new NoSuchMethodException(cls.getName() + "." + name);
	}

	private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
		for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
			try {
				return c.getDeclaredField(name);
			}
			catch (NoSuchFieldException ignored) {
			}
		}
		throw new NoSuchFieldException(cls.getName() + "." + name);
	}

	/**
	 * Invokes {@code getDescription()} on every generated ANTLR 3 inner {@code DFA*} class
	 * declared on {@code owner}'s class hierarchy and asserts each returns a non-null description.
	 *
	 * @param owner ANTLR 3 recognizer instance declaring or inheriting {@code DFA*} inner classes
	 * @return number of DFA descriptions verified (asserted {@code > 0})
	 */
	public static int invokeDfaDescriptions(Object owner) throws Exception {
		int count = 0;
		for (Class<?> cls = owner.getClass(); cls != null && cls != Object.class; cls = cls.getSuperclass()) {
			for (Class<?> inner : cls.getDeclaredClasses()) {
				if (!inner.getSimpleName().startsWith("DFA")) {
					continue;
				}
				java.lang.reflect.Constructor<?> ctor = inner.getDeclaredConstructors()[0];
				ctor.setAccessible(true);
				Class<?>[] paramTypes = ctor.getParameterTypes();
				Object[] args = new Object[paramTypes.length];
				if (paramTypes.length >= 1) {
					args[0] = owner;
				}
				if (paramTypes.length == 2 && org.antlr.runtime.BaseRecognizer.class.isAssignableFrom(paramTypes[1])) {
					args[1] = (org.antlr.runtime.BaseRecognizer) owner;
				}
				Object dfa = ctor.newInstance(args);
				Object desc = inner.getMethod("getDescription").invoke(dfa);
				org.junit.Assert.assertNotNull("Expected non-null DFA description on " + inner.getName(), desc);
				count++;
			}
		}
		org.junit.Assert.assertTrue("Expected at least one DFA* inner class on " + owner.getClass().getName(), count > 0);
		return count;
	}
}
