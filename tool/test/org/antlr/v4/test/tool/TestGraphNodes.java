/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.runtime.atn.PredictionContext;
import org.antlr.v4.runtime.atn.PredictionContextCache;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class TestGraphNodes {
	PredictionContextCache contextCache;

	@Before
	public void setUp() {
		contextCache = new PredictionContextCache();
	}

	public boolean rootIsWildcard() { return true; }
	public boolean fullCtx() { return false; }

	private void assertJoin(PredictionContext left, PredictionContext right, String... bodyLines) {
		StringBuilder expected = new StringBuilder("digraph G {\nrankdir=LR;\n");
		for (String line : bodyLines) {
			expected.append("  ").append(line).append('\n');
		}
		expected.append("}\n");
		assertEquals(expected.toString(), toDOTString(contextCache.join(left, right)));
	}

	private PredictionContext s(boolean full, int state) {
		return createSingleton(full ? PredictionContext.EMPTY_FULL : PredictionContext.EMPTY_LOCAL, state);
	}

	private PredictionContext chain(boolean full, int... states) {
		PredictionContext cur = full ? PredictionContext.EMPTY_FULL : PredictionContext.EMPTY_LOCAL;
		for (int i = states.length - 1; i >= 0; i--) {
			cur = createSingleton(cur, states[i]);
		}
		return cur;
	}

	@Test
	public void testEmptyAndSingletonJoins() {
		assertJoin(PredictionContext.EMPTY_LOCAL, PredictionContext.EMPTY_LOCAL, "s0[label=\"*\"];");
		assertJoin(PredictionContext.EMPTY_FULL, PredictionContext.EMPTY_FULL, "s0[label=\"$\"];");
		assertJoin(s(false, 9), PredictionContext.EMPTY_LOCAL, "s0[label=\"*\"];");
		assertJoin(PredictionContext.EMPTY_LOCAL, s(false, 9), "s0[label=\"*\"];");

		String[] xEmptyFull = {
			"s0[shape=record, label=\"<p0>|<p1>$\"];",
			"s1[label=\"$\"];",
			"s0:p0->s1[label=\"9\"];"
		};
		assertJoin(s(true, 9), PredictionContext.EMPTY_FULL, xEmptyFull);
		assertJoin(PredictionContext.EMPTY_FULL, s(true, 9), xEmptyFull);

		String[] aOnly = { "s0[label=\"0\"];", "s1[label=\"*\"];", "s0->s1[label=\"1\"];" };
		assertJoin(s(false, 1), s(false, 1), aOnly);
		assertJoin(s(false, 1), chain(false, 1, 9), aOnly);
		assertJoin(chain(false, 1, 9), s(false, 1), aOnly);

		String[] aFullX = {
			"s0[label=\"0\"];",
			"s1[shape=record, label=\"<p0>|<p1>$\"];",
			"s2[label=\"$\"];",
			"s0->s1[label=\"1\"];",
			"s1:p0->s2[label=\"9\"];"
		};
		assertJoin(s(true, 1), chain(true, 1, 9), aFullX);
		assertJoin(chain(true, 1, 9), s(true, 1), aFullX);

		PredictionContext right = contextCache.join(PredictionContext.EMPTY_FULL, s(true, 8));
		assertJoin(createSingleton(right, 8), right,
			"s0[shape=record, label=\"<p0>|<p1>$\"];",
			"s1[shape=record, label=\"<p0>|<p1>$\"];",
			"s2[label=\"$\"];",
			"s0:p0->s1[label=\"8\"];",
			"s1:p0->s2[label=\"8\"];");

		assertJoin(s(false, 1), s(false, 2),
			"s0[shape=record, label=\"<p0>|<p1>\"];",
			"s1[label=\"*\"];",
			"s0:p0->s1[label=\"1\"];",
			"s0:p1->s1[label=\"2\"];");

		PredictionContext sharedX = s(false, 9);
		String[] axSame = { "s0[label=\"0\"];", "s1[label=\"1\"];", "s2[label=\"*\"];", "s0->s1[label=\"1\"];", "s1->s2[label=\"9\"];" };
		assertJoin(createSingleton(sharedX, 1), createSingleton(sharedX, 1), axSame);
		assertJoin(chain(false, 1, 9), chain(false, 1, 9), axSame);

		assertJoin(chain(false, 1, 2, 9), chain(false, 1, 2, 9),
			"s0[label=\"0\"];", "s1[label=\"1\"];", "s2[label=\"2\"];", "s3[label=\"*\"];",
			"s0->s1[label=\"1\"];", "s1->s2[label=\"2\"];", "s2->s3[label=\"9\"];");

		assertJoin(chain(false, 1, 2, 9), chain(false, 1, 3, 9),
			"s0[label=\"0\"];", "s1[shape=record, label=\"<p0>|<p1>\"];", "s2[label=\"2\"];", "s3[label=\"*\"];",
			"s0->s1[label=\"1\"];", "s1:p0->s2[label=\"2\"];", "s1:p1->s2[label=\"3\"];", "s2->s3[label=\"9\"];");

		String[] axBx = {
			"s0[shape=record, label=\"<p0>|<p1>\"];", "s1[label=\"1\"];", "s2[label=\"*\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s1[label=\"2\"];", "s1->s2[label=\"9\"];"
		};
		assertJoin(createSingleton(sharedX, 1), createSingleton(sharedX, 2), axBx);
		assertJoin(chain(false, 1, 9), chain(false, 2, 9), axBx);

		assertJoin(chain(false, 1, 9), chain(false, 2, 10),
			"s0[shape=record, label=\"<p0>|<p1>\"];", "s2[label=\"2\"];", "s3[label=\"*\"];", "s1[label=\"1\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s2->s3[label=\"10\"];", "s1->s3[label=\"9\"];");

		assertJoin(s(false, 1), chain(false, 2, 9),
			"s0[shape=record, label=\"<p0>|<p1>\"];", "s2[label=\"2\"];", "s1[label=\"*\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s2->s1[label=\"9\"];");

		assertJoin(s(true, 1), chain(true, 2, 9),
			"s0[shape=record, label=\"<p0>|<p1>\"];", "s2[label=\"2\"];", "s1[label=\"$\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s2->s1[label=\"9\"];");

		assertJoin(chain(false, 1, 5, 9), chain(false, 2, 6, 9),
			"s0[shape=record, label=\"<p0>|<p1>\"];", "s2[label=\"2\"];", "s3[label=\"3\"];", "s4[label=\"*\"];", "s1[label=\"1\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s2->s3[label=\"6\"];", "s3->s4[label=\"9\"];", "s1->s3[label=\"5\"];");
	}

	@Test
	public void testArrayJoins() {
		assertJoin(array(PredictionContext.EMPTY_FULL), array(PredictionContext.EMPTY_FULL), "s0[label=\"$\"];");

		String[] abc = {
			"s0[shape=record, label=\"<p0>|<p1>|<p2>\"];", "s1[label=\"*\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s1[label=\"2\"];", "s0:p2->s1[label=\"3\"];"
		};
		assertJoin(array(s(false, 1), s(false, 2)), array(s(false, 3)), abc);
		assertJoin(array(s(false, 1)), array(s(false, 2), s(false, 3)), abc);
		assertJoin(array(s(false, 1), s(false, 3)), array(s(false, 2)), abc);

		assertJoin(array(s(false, 1)), array(s(false, 1)), "s0[label=\"0\"];", "s1[label=\"*\"];", "s0->s1[label=\"1\"];");

		String[] ab = {
			"s0[shape=record, label=\"<p0>|<p1>\"];", "s1[label=\"*\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s1[label=\"2\"];"
		};
		assertJoin(array(s(false, 1), s(false, 2)), array(s(false, 1)), ab);
		assertJoin(array(s(false, 1), s(false, 2)), array(s(false, 2)), ab);

		assertJoin(array(chain(false, 1, 9)), array(chain(false, 2, 10)),
			"s0[shape=record, label=\"<p0>|<p1>\"];", "s2[label=\"2\"];", "s3[label=\"*\"];", "s1[label=\"1\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s2->s3[label=\"10\"];", "s1->s3[label=\"9\"];");

		assertJoin(array(chain(false, 1, 9)), array(chain(false, 1, 10)),
			"s0[label=\"0\"];", "s1[shape=record, label=\"<p0>|<p1>\"];", "s2[label=\"*\"];",
			"s0->s1[label=\"1\"];", "s1:p0->s2[label=\"9\"];", "s1:p1->s2[label=\"10\"];");

		assertJoin(array(chain(false, 1, 9), s(false, 3)), array(chain(false, 1, 10), s(false, 4)),
			"s0[shape=record, label=\"<p0>|<p1>|<p2>\"];", "s2[label=\"*\"];", "s1[shape=record, label=\"<p0>|<p1>\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"3\"];", "s0:p2->s2[label=\"4\"];",
			"s1:p0->s2[label=\"9\"];", "s1:p1->s2[label=\"10\"];");

		assertJoin(array(chain(false, 1, 6), chain(false, 2, 7)), array(chain(false, 3, 8), chain(false, 4, 9)),
			"s0[shape=record, label=\"<p0>|<p1>|<p2>|<p3>\"];",
			"s4[label=\"4\"];", "s5[label=\"*\"];", "s3[label=\"3\"];", "s2[label=\"2\"];", "s1[label=\"1\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s0:p2->s3[label=\"3\"];", "s0:p3->s4[label=\"4\"];",
			"s4->s5[label=\"9\"];", "s3->s5[label=\"8\"];", "s2->s5[label=\"7\"];", "s1->s5[label=\"6\"];");

		assertJoin(array(chain(false, 1, 6), chain(false, 2, 7)), array(chain(false, 2, 7), chain(false, 4, 9)),
			"s0[shape=record, label=\"<p0>|<p1>|<p2>\"];",
			"s3[label=\"3\"];", "s4[label=\"*\"];", "s2[label=\"2\"];", "s1[label=\"1\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s0:p2->s3[label=\"4\"];",
			"s3->s4[label=\"9\"];", "s2->s4[label=\"7\"];", "s1->s4[label=\"6\"];");

		assertJoin(array(chain(false, 1, 6), chain(false, 2, 7)), array(chain(false, 2, 8), chain(false, 4, 9)),
			"s0[shape=record, label=\"<p0>|<p1>|<p2>\"];",
			"s3[label=\"3\"];", "s4[label=\"*\"];", "s2[shape=record, label=\"<p0>|<p1>\"];", "s1[label=\"1\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s0:p2->s3[label=\"4\"];",
			"s3->s4[label=\"9\"];", "s2:p0->s4[label=\"7\"];", "s2:p1->s4[label=\"8\"];", "s1->s4[label=\"6\"];");

		assertJoin(array(chain(false, 1, 6), chain(false, 2, 7)), array(chain(false, 2, 7), chain(false, 4, 6)),
			"s0[shape=record, label=\"<p0>|<p1>|<p2>\"];",
			"s2[label=\"2\"];", "s3[label=\"*\"];", "s1[label=\"1\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s2[label=\"2\"];", "s0:p2->s1[label=\"4\"];",
			"s2->s3[label=\"7\"];", "s1->s3[label=\"6\"];");

		assertJoin(array(chain(false, 1, 6), chain(false, 2, 6)), array(chain(false, 3, 6), chain(false, 4, 6)),
			"s0[shape=record, label=\"<p0>|<p1>|<p2>|<p3>\"];", "s1[label=\"1\"];", "s2[label=\"*\"];",
			"s0:p0->s1[label=\"1\"];", "s0:p1->s1[label=\"2\"];", "s0:p2->s1[label=\"3\"];", "s0:p3->s1[label=\"4\"];",
			"s1->s2[label=\"6\"];");
	}

	public PredictionContext createSingleton(PredictionContext parent, int payload) {
		return contextCache.getChild(parent, payload);
	}

	public PredictionContext array(PredictionContext... nodes) {
		PredictionContext result = nodes[0];
		for (int i = 1; i < nodes.length; i++) {
			result = contextCache.join(result, nodes[i]);
		}
		return result;
	}

	private static String toDOTString(PredictionContext context) {
		StringBuilder nodes = new StringBuilder();
		StringBuilder edges = new StringBuilder();
		Map<PredictionContext, PredictionContext> visited = new IdentityHashMap<PredictionContext, PredictionContext>();
		Map<PredictionContext, Integer> contextIds = new IdentityHashMap<PredictionContext, Integer>();
		Deque<PredictionContext> workList = new ArrayDeque<PredictionContext>();
		visited.put(context, context);
		contextIds.put(context, 0);
		workList.add(context);
		while (!workList.isEmpty()) {
			PredictionContext current = workList.pop();
			nodes.append("  s").append(contextIds.get(current)).append('[');
			if (current.size() > 1) {
				nodes.append("shape=record, ");
			}
			nodes.append("label=\"");
			if (current.isEmpty()) {
				nodes.append(PredictionContext.isEmptyLocal(current) ? '*' : '$');
			}
			else if (current.size() > 1) {
				for (int i = 0; i < current.size(); i++) {
					if (i > 0) {
						nodes.append('|');
					}
					nodes.append("<p").append(i).append('>');
					int rs = current.getReturnState(i);
					if (rs == PredictionContext.EMPTY_FULL_STATE_KEY) {
						nodes.append('$');
					}
					else if (rs == PredictionContext.EMPTY_LOCAL_STATE_KEY) {
						nodes.append('*');
					}
				}
			}
			else {
				nodes.append(contextIds.get(current));
			}
			nodes.append("\"];\n");

			for (int i = 0; i < current.size(); i++) {
				int rs = current.getReturnState(i);
				if (rs == PredictionContext.EMPTY_FULL_STATE_KEY || rs == PredictionContext.EMPTY_LOCAL_STATE_KEY) {
					continue;
				}
				PredictionContext parent = current.getParent(i);
				if (visited.put(parent, parent) == null) {
					contextIds.put(parent, contextIds.size());
					workList.push(parent);
				}
				edges.append("  s").append(contextIds.get(current));
				if (current.size() > 1) {
					edges.append(":p").append(i);
				}
				edges.append("->s").append(contextIds.get(parent))
					.append("[label=\"").append(rs).append("\"];\n");
			}
		}
		return "digraph G {\nrankdir=LR;\n" + nodes + edges + "}\n";
	}
}
