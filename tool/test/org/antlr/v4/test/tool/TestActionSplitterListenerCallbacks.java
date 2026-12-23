/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.test.tool;

import org.antlr.runtime.ANTLRStringStream;
import org.antlr.runtime.Token;
import org.antlr.v4.parse.ActionSplitter;
import org.antlr.v4.parse.ActionSplitterListener;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@link ActionSplitter} callbacks for attributes, assignments, comments, and
 * escaped text.
 */
public class TestActionSplitterListenerCallbacks {

	@Test
	public void splitterReportsEveryAttributeFormAndPreservesText() {
		RecordingListener listener = new RecordingListener();
		ActionSplitter splitter = new ActionSplitter(new ANTLRStringStream(
			"/*c*/ // line\n" +
			"$s::x = 1;\n" +
			"$s::y;\n" +
			"$ctx.foo;\n" +
			"$text = \"a\";\n" +
			"$start;\n" +
			"plain \\$ text"), listener);
		assertFalse(splitter.getActionTokens().isEmpty());
		assertTrue(listener.events.contains("setNonLocal:$s::x = 1;"));
		assertTrue(listener.events.contains("nonLocal:$s::y"));
		assertTrue(listener.events.contains("qualified:$ctx.foo"));
		assertTrue(listener.events.contains("set:$text = \"a\";"));
		assertTrue(listener.events.contains("attr:$start"));
		assertTrue(join(listener.texts).contains("plain"));
		assertTrue(join(listener.texts).contains("$"));
	}

	private static String join(List<String> parts) {
		StringBuilder buf = new StringBuilder();
		for (String part : parts) {
			buf.append(part);
		}
		return buf.toString();
	}

	private static final class RecordingListener implements ActionSplitterListener {
		final List<String> events = new ArrayList<String>();
		final List<String> texts = new ArrayList<String>();

		@Override public void qualifiedAttr(String expr, Token x, Token y) { events.add("qualified:" + expr); }
		@Override public void setAttr(String expr, Token x, Token rhs) { events.add("set:" + expr); }
		@Override public void attr(String expr, Token x) { events.add("attr:" + expr); }
		@Override public void setNonLocalAttr(String expr, Token x, Token y, Token rhs) { events.add("setNonLocal:" + expr); }
		@Override public void nonLocalAttr(String expr, Token x, Token y) { events.add("nonLocal:" + expr); }
		@Override public void text(String text) { texts.add(text); }
	}
}
