/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.misc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A generic graph with edges; Each node as a single Object payload.
 *  This is only used to topologically sort a list of file dependencies
 *  at the moment.
 */
public class Graph<T> {

	/**
	 * Vertex in a dependency graph of grammar names.
	 */
	public static class Node<T> {
		/**
		 * Payload of this node.
		 */
		public T payload;
		/**
		 * Points at which nodes?.
		 */
		public List<Node<T>> edges = Collections.emptyList(); // points at which nodes?

		/**
		 * Creates a node from {@code payload}.
		 *
		 * @param payload the payload
		 */
		public Node(T payload) { this.payload = payload; }

		/**
		 * Adds edge.
		 *
		 * @param n the {@code Node} value
		 */
		public void addEdge(Node<T> n) {
			if ( edges==Collections.EMPTY_LIST ) edges = new ArrayList<Node<T>>();
			if ( !edges.contains(n) ) edges.add(n);
		}

		/**
		 * Returns the debug text of this node.
		 *
		 * @return the debug text of this node
		 */
		@Override
		public String toString() { return payload.toString(); }
	}

	/** Map from node payload to node containing it */
	protected Map<T,Node<T>> nodes = new LinkedHashMap<T,Node<T>>();

	/**
	 * Adds edge.
	 *
	 * @param a the {@code T} value
	 * @param b the {@code T} value
	 */
	public void addEdge(T a, T b) {
		//System.out.println("add edge "+a+" to "+b);
		Node<T> a_node = getNode(a);
		Node<T> b_node = getNode(b);
		a_node.addEdge(b_node);
	}

	/**
	 * Returns the node.
	 *
	 * @param a the {@code T} value
	 * @return the node
	 */
	public Node<T> getNode(T a) {
		Node<T> existing = nodes.get(a);
		if ( existing!=null ) return existing;
		Node<T> n = new Node<T>(a);
		nodes.put(a, n);
		return n;
	}

	/** DFS-based topological sort.  A valid sort is the reverse of
	 *  the post-order DFA traversal.  Amazingly simple but true.
	 *  For sorting, I'm not following convention here since ANTLR
	 *  needs the opposite.  Here's what I assume for sorting:
	 *
	 *    If there exists an edge u -&gt; v then u depends on v and v
	 *    must happen before u.
	 *
	 *  So if this gives nonreversed postorder traversal, I get the order
	 *  I want.
	 *
	 * @return the nodes in an order that respects every edge
	 */
	public List<T> sort() {
		int n = nodes.size();
		if (n == 0) {
			return new ArrayList<T>(0);
		}
		Set<Node<T>> visited = new HashSet<Node<T>>(Math.max(4, (n * 4 + 2) / 3));
		ArrayList<T> sorted = new ArrayList<T>(n);
		for (Node<T> node : nodes.values()) {
			if (!visited.contains(node)) {
				DFS(node, visited, sorted);
			}
		}
		return sorted;
	}

	/**
	 * Visits {@code n} and then the nodes it reaches that are not yet in {@code visited}.
	 *
	 * @param n the {@code Node} value
	 * @param visited state numbers already entered on this walk
	 * @param sorted the sorted
	 */
	public void DFS(Node<T> n, Set<Node<T>> visited, ArrayList<T> sorted) {
		if ( visited.contains(n) ) return;
		visited.add(n);
		if ( n.edges!=null ) {
			for (Node<T> target : n.edges) {
				DFS(target, visited, sorted);
			}
		}
		sorted.add(n.payload);
	}
}
