/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */
package org.antlr.v4.runtime;

import org.antlr.v4.runtime.misc.Interval;
import org.antlr.v4.runtime.misc.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Useful for rewriting out a buffered input token stream after doing some
 * augmentation or other manipulations on it.
 *
 * <p>
 * You can insert stuff, replace, and delete chunks. Note that the operations
 * are done lazily--only if you convert the buffer to a {@link String} with
 * {@link TokenStream#getText()}. This is very efficient because you are not
 * moving data around all the time. As the buffer of tokens is converted to
 * strings, the {@link #getText()} method(s) scan the input token stream and
 * check to see if there is an operation at the current index. If so, the
 * operation is done and then normal {@link String} rendering continues on the
 * buffer. This is like having multiple Turing machine instruction streams
 * (programs) operating on a single input tape. :)</p>
 *
 * <p>
 * This rewriter makes no modifications to the token stream. It does not ask the
 * stream to fill itself up nor does it advance the input cursor. The token
 * stream {@link TokenStream#index()} will return the same value before and
 * after any {@link #getText()} call.</p>
 *
 * <p>
 * The rewriter only works on tokens that you have in the buffer and ignores the
 * current input cursor. If you are buffering tokens on-demand, calling
 * {@link #getText()} halfway through the input will only do rewrites for those
 * tokens in the first half of the file.</p>
 *
 * <p>
 * Since the operations are done lazily at {@link #getText}-time, operations do
 * not screw up the token index values. That is, an insert operation at token
 * index {@code i} does not change the index values for tokens
 * {@code i}+1..n-1.</p>
 *
 * <p>
 * Because operations never actually alter the buffer, you may always get the
 * original token stream back without undoing anything. Since the instructions
 * are queued up, you can easily simulate transactions and roll back any changes
 * if there is an error just by removing instructions. For example,</p>
 *
 * <pre>
 * CharStream input = new ANTLRFileStream("input");
 * TLexer lex = new TLexer(input);
 * CommonTokenStream tokens = new CommonTokenStream(lex);
 * T parser = new T(tokens);
 * TokenStreamRewriter rewriter = new TokenStreamRewriter(tokens);
 * parser.startRule();
 * </pre>
 *
 * <p>
 * Then in the rules, you can execute (assuming rewriter is visible):</p>
 *
 * <pre>
 * Token t,u;
 * ...
 * rewriter.insertAfter(t, "text to put after t");}
 * rewriter.insertAfter(u, "text after u");}
 * System.out.println(rewriter.getText());
 * </pre>
 *
 * <p>
 * You can also have multiple "instruction streams" and get multiple rewrites
 * from a single pass over the input. Just name the instruction streams and use
 * that name again when printing the buffer. This could be useful for generating
 * a C file and also its header file--all from the same buffer:</p>
 *
 * <pre>
 * rewriter.insertAfter("pass1", t, "text to put after t");}
 * rewriter.insertAfter("pass2", u, "text after u");}
 * System.out.println(rewriter.getText("pass1"));
 * System.out.println(rewriter.getText("pass2"));
 * </pre>
 *
 * <p>
 * If you don't use named rewrite streams, a "default" stream is used as the
 * first example shows.</p>
 */
public class TokenStreamRewriter {
	/**
	 * Name of the rewrite program used when no program name is given.
	 */
	public static final String DEFAULT_PROGRAM_NAME = "default";

	/**
	 * Initial capacity of a newly created rewrite-instruction list.
	 */
	public static final int PROGRAM_INIT_SIZE = 100;

	/**
	 * Instruction index that {@link #deleteProgram(String)} uses to drop every instruction.
	 */
	public static final int MIN_TOKEN_INDEX = 0;

	// Define the rewrite operation hierarchy

	/**
	 * One lazy edit queued against a token index.
	 */
	public static class RewriteOperation {
		protected final TokenStream tokens;
		/** What index into rewrites List are we? */
		protected int instructionIndex;
		/** Token buffer index. */
		protected int index;
		protected Object text;

		protected RewriteOperation(TokenStream tokens, int index) {
			this.tokens = tokens;
			this.index = index;
		}

		protected RewriteOperation(TokenStream tokens, int index, Object text) {
			this.tokens = tokens;
			this.index = index;
			this.text = text;
		}

		/**
		 * Execute the rewrite operation by possibly adding to the buffer.
		 * Return the index of the next token to operate on.
		 * This implementation does not write and returns {@link #index}.
		 *
		 * @param buf buffer that receives rewritten text
		 * @return the next token index to visit
		 */
		public int execute(StringBuilder buf) {
			return index;
		}

		@Override
		public String toString() {
			String opName = getClass().getName();
			int $index = opName.indexOf('$');
			opName = opName.substring($index+1);
			return "<"+opName+"@"+tokens.get(index)+
					":\""+text+"\">";
		}
	}

	static class InsertBeforeOp extends RewriteOperation {
		public InsertBeforeOp(TokenStream tokens, int index, Object text) {
			super(tokens,index,text);
		}

		@Override
		public int execute(StringBuilder buf) {
			buf.append(text);
			if ( tokens.get(index).getType()!=Token.EOF ) {
				buf.append(tokens.get(index).getText());
			}
			return index+1;
		}
	}

	/** Distinguish between insert after/before to do the "insert afters"
	 *  first and then the "insert befores" at same index. Implementation
	 *  of "insert after" is "insert before index+1".
	 */
	static class InsertAfterOp extends InsertBeforeOp {
		public InsertAfterOp(TokenStream tokens, int index, Object text) {
			super(tokens, index + 1, text); // insert after is insert before index+1
		}
	}

	/** I'm going to try replacing range from x..y with (y-x)+1 ReplaceOp
	 *  instructions.
	 */
	static class ReplaceOp extends RewriteOperation {
		protected int lastIndex;
		public ReplaceOp(TokenStream tokens, int from, int to, Object text) {
			super(tokens, from,text);
			lastIndex = to;
		}
		@Override
		public int execute(StringBuilder buf) {
			if ( text!=null ) {
				buf.append(text);
			}
			return lastIndex+1;
		}
		@Override
		public String toString() {
			if ( text==null ) {
				return "<DeleteOp@"+tokens.get(index)+
						".."+tokens.get(lastIndex)+">";
			}
			return "<ReplaceOp@"+tokens.get(index)+
					".."+tokens.get(lastIndex)+":\""+text+"\">";
		}
	}

	/** Our source stream */
	protected final TokenStream tokens;

	/** You may have multiple, named streams of rewrite operations.
	 *  I'm calling these things "programs."
	 *  Maps String (name) &rarr; rewrite (List)
	 */
	protected final Map<String, List<RewriteOperation>> programs;

	/** Map String (program name) &rarr; Integer index */
	protected final Map<String, Integer> lastRewriteTokenIndexes;

	/**
	 * Creates a rewriter for {@code tokens} with an empty default program.
	 *
	 * @param tokens token stream that supplies the original text
	 */
	public TokenStreamRewriter(TokenStream tokens) {
		this.tokens = tokens;
		programs = new HashMap<>(4);
		programs.put(DEFAULT_PROGRAM_NAME,
			new ArrayList<>(PROGRAM_INIT_SIZE));
		lastRewriteTokenIndexes = new HashMap<>(4);
	}

	/**
	 * Returns the token stream passed to the constructor.
	 *
	 * @return the source token stream
	 */
	public final TokenStream getTokenStream() {
		return tokens;
	}

	/**
	 * Rolls the default program back so {@code instructionIndex} is no longer included.
	 *
	 * @param instructionIndex first instruction index to discard
	 */
	public void rollback(int instructionIndex) {
		rollback(DEFAULT_PROGRAM_NAME, instructionIndex);
	}

	/** Rollback the instruction stream for a program so that
	 *  the indicated instruction (via instructionIndex) is no
	 *  longer in the stream. The retained prefix is a copy; later inserts
	 *  do not mutate the discarded tail.
	 *
	 * @param programName rewrite program to roll back
	 * @param instructionIndex first instruction index to discard
	 */
	public void rollback(String programName, int instructionIndex) {
		List<RewriteOperation> is = programs.get(programName);
		if ( is!=null ) {
			int end = instructionIndex < 0 ? 0 : Math.min(instructionIndex, is.size());
			programs.put(programName, new ArrayList<RewriteOperation>(is.subList(0, end)));
		}
	}

	/**
	 * Drops every instruction in the default program.
	 */
	public void deleteProgram() {
		deleteProgram(DEFAULT_PROGRAM_NAME);
	}

	/**
	 * Reset the program so that no instructions exist.
	 *
	 * @param programName rewrite program to clear
	 */
	public void deleteProgram(String programName) {
		rollback(programName, MIN_TOKEN_INDEX);
	}

	/**
	 * Queues {@code text} after {@code t} in the default program.
	 *
	 * @param t token after which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertAfter(Token t, Object text) {
		insertAfter(DEFAULT_PROGRAM_NAME, t, text);
	}

	/**
	 * Queues {@code text} after the token at {@code index} in the default program.
	 *
	 * @param index token index after which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertAfter(int index, Object text) {
		insertAfter(DEFAULT_PROGRAM_NAME, index, text);
	}

	/**
	 * Queues {@code text} after {@code t} in {@code programName}.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param t token after which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertAfter(String programName, Token t, Object text) {
		insertAfter(programName,t.getTokenIndex(), text);
	}

	/**
	 * Queues an insert-after at {@code index} in {@code programName}.
	 * Insert-after is stored as an insert before {@code index + 1}.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param index token index after which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertAfter(String programName, int index, Object text) {
		// to insert after, just insert before next index (even if past end)
		RewriteOperation op = new InsertAfterOp(tokens, index, text);
		List<RewriteOperation> rewrites = getProgram(programName);
		op.instructionIndex = rewrites.size();
		rewrites.add(op);
	}

	/**
	 * Queues {@code text} before {@code t} in the default program.
	 *
	 * @param t token before which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertBefore(Token t, Object text) {
		insertBefore(DEFAULT_PROGRAM_NAME, t, text);
	}

	/**
	 * Queues {@code text} before the token at {@code index} in the default program.
	 *
	 * @param index token index before which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertBefore(int index, Object text) {
		insertBefore(DEFAULT_PROGRAM_NAME, index, text);
	}

	/**
	 * Queues {@code text} before {@code t} in {@code programName}.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param t token before which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertBefore(String programName, Token t, Object text) {
		insertBefore(programName, t.getTokenIndex(), text);
	}

	/**
	 * Queues an insert-before at {@code index} in {@code programName}.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param index token index before which {@code text} is inserted
	 * @param text text to insert
	 */
	public void insertBefore(String programName, int index, Object text) {
		RewriteOperation op = new InsertBeforeOp(tokens,index,text);
		List<RewriteOperation> rewrites = getProgram(programName);
		op.instructionIndex = rewrites.size();
		rewrites.add(op);
	}

	/**
	 * Replaces the single token at {@code index} in the default program.
	 *
	 * @param index token index to replace
	 * @param text replacement text
	 */
	public void replace(int index, Object text) {
		replace(DEFAULT_PROGRAM_NAME, index, index, text);
	}

	/**
	 * Replaces tokens {@code from} through {@code to} in the default program.
	 *
	 * @param from first token index to replace
	 * @param to last token index to replace
	 * @param text replacement text
	 */
	public void replace(int from, int to, Object text) {
		replace(DEFAULT_PROGRAM_NAME, from, to, text);
	}

	/**
	 * Replaces {@code indexT} in the default program.
	 *
	 * @param indexT token to replace
	 * @param text replacement text
	 */
	public void replace(Token indexT, Object text) {
		replace(DEFAULT_PROGRAM_NAME, indexT, indexT, text);
	}

	/**
	 * Replaces the tokens from {@code from} through {@code to} in the default program.
	 *
	 * @param from first token to replace
	 * @param to last token to replace
	 * @param text replacement text
	 */
	public void replace(Token from, Token to, Object text) {
		replace(DEFAULT_PROGRAM_NAME, from, to, text);
	}

	/**
	 * Queues a replacement of tokens {@code from} through {@code to} in {@code programName}.
	 * A {@code null} {@code text} deletes that range.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param from first token index to replace
	 * @param to last token index to replace
	 * @param text replacement text, or {@code null} to delete the range
	 * @throws IllegalArgumentException when {@code from} is greater than {@code to},
	 * either index is negative, or {@code to} is past the last token
	 */
	public void replace(String programName, int from, int to, @Nullable Object text) {
		if ( from > to || from<0 || to<0 || to >= tokens.size() ) {
			throw new IllegalArgumentException("replace: range invalid: "+from+".."+to+"(size="+tokens.size()+")");
		}
		RewriteOperation op = new ReplaceOp(tokens, from, to, text);
		List<RewriteOperation> rewrites = getProgram(programName);
		op.instructionIndex = rewrites.size();
		rewrites.add(op);
	}

	/**
	 * Replaces the tokens from {@code from} through {@code to} in {@code programName}.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param from first token to replace
	 * @param to last token to replace
	 * @param text replacement text, or {@code null} to delete the range
	 */
	public void replace(String programName, Token from, Token to, @Nullable Object text) {
		replace(programName,
				from.getTokenIndex(),
				to.getTokenIndex(),
				text);
	}

	/**
	 * Deletes the token at {@code index} in the default program.
	 *
	 * @param index token index to delete
	 */
	public void delete(int index) {
		delete(DEFAULT_PROGRAM_NAME, index, index);
	}

	/**
	 * Deletes tokens {@code from} through {@code to} in the default program.
	 *
	 * @param from first token index to delete
	 * @param to last token index to delete
	 */
	public void delete(int from, int to) {
		delete(DEFAULT_PROGRAM_NAME, from, to);
	}

	/**
	 * Deletes {@code indexT} in the default program.
	 *
	 * @param indexT token to delete
	 */
	public void delete(Token indexT) {
		delete(DEFAULT_PROGRAM_NAME, indexT, indexT);
	}

	/**
	 * Deletes the tokens from {@code from} through {@code to} in the default program.
	 *
	 * @param from first token to delete
	 * @param to last token to delete
	 */
	public void delete(Token from, Token to) {
		delete(DEFAULT_PROGRAM_NAME, from, to);
	}

	/**
	 * Deletes tokens {@code from} through {@code to} in {@code programName}.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param from first token index to delete
	 * @param to last token index to delete
	 */
	public void delete(String programName, int from, int to) {
		replace(programName,from,to,null);
	}

	/**
	 * Deletes the tokens from {@code from} through {@code to} in {@code programName}.
	 *
	 * @param programName rewrite program that receives the instruction
	 * @param from first token to delete
	 * @param to last token to delete
	 */
	public void delete(String programName, Token from, Token to) {
		replace(programName,from,to,null);
	}

	/**
	 * Returns the last token index already rendered for the default program.
	 *
	 * @return that index, or {@code -1} when the default program has not been rendered
	 */
	public int getLastRewriteTokenIndex() {
		return getLastRewriteTokenIndex(DEFAULT_PROGRAM_NAME);
	}

	/**
	 * Returns the last token index already rendered for {@code programName}.
	 *
	 * @param programName rewrite program to query
	 * @return that index, or {@code -1} when the program has not been rendered
	 */
	protected int getLastRewriteTokenIndex(String programName) {
		Integer I = lastRewriteTokenIndexes.get(programName);
		if ( I==null ) {
			return -1;
		}
		return I;
	}

	protected void setLastRewriteTokenIndex(String programName, int i) {
		lastRewriteTokenIndexes.put(programName, i);
	}

	/**
	 * Returns the instruction list for {@code name}, creating it when absent.
	 *
	 * @param name rewrite program name
	 * @return the instruction list for that program
	 */
	protected List<RewriteOperation> getProgram(String name) {
		List<RewriteOperation> is = programs.get(name);
		if ( is==null ) {
			is = initializeProgram(name);
		}
		return is;
	}

	private List<RewriteOperation> initializeProgram(String name) {
		List<RewriteOperation> is = new ArrayList<>(PROGRAM_INIT_SIZE);
		programs.put(name, is);
		return is;
	}

	/** Return the text from the original tokens altered per the
	 *  instructions given to this rewriter.
	 *
	 * @return the rewritten text of the whole token stream
 	 */
	public String getText() {
		return getText(DEFAULT_PROGRAM_NAME, Interval.of(0,tokens.size()-1));
	}

	/** Return the text from the original tokens altered per the
	 *  instructions given to this rewriter in programName.
	 *
	 * @param programName rewrite program to apply
	 * @return the rewritten text of the whole token stream
	 * @since 4.5
 	 */
	public String getText(String programName) {
		return getText(programName, Interval.of(0,tokens.size()-1));
	}

	/** Return the text associated with the tokens in the interval from the
	 *  original token stream but with the alterations given to this rewriter.
	 *  The interval refers to the indexes in the original token stream.
	 *  We do not alter the token stream in any way, so the indexes
	 *  and intervals are still consistent. Includes any operations done
	 *  to the first and last token in the interval. So, if you did an
	 *  insertBefore on the first token, you would get that insertion.
	 *  The same is true if you do an insertAfter the stop token.
	 *
	 * @param interval original token indexes to render
	 * @return the rewritten text of {@code interval}
 	 */
	public String getText(Interval interval) {
		return getText(DEFAULT_PROGRAM_NAME, interval);
	}

	/**
	 * Returns {@code interval} of the original stream with {@code programName} applied.
	 * Indexes stay those of the original stream. The range is clamped to the buffer.
	 *
	 * @param programName rewrite program to apply
	 * @param interval original token indexes to render
	 * @return the rewritten text of {@code interval}
	 * @throws IllegalArgumentException when queued replace ranges overlap
	 */
	public String getText(String programName, Interval interval) {
		List<RewriteOperation> rewrites = programs.get(programName);
		int start = interval.a;
		int stop = interval.b;

		// ensure start/end are in range
		int tokenCount = tokens.size();
		if ( stop>tokenCount-1 ) stop = tokenCount-1;
		if ( start<0 ) start = 0;

		if ( rewrites==null || rewrites.isEmpty() ) {
			return tokens.getText(interval); // no instructions to execute
		}
		StringBuilder buf = new StringBuilder();

		if (getClass() == TokenStreamRewriter.class) {
			int surviving = reduceRewritesInPlace(rewrites);
			OpIndexMap opMap = new OpIndexMap(surviving, rewrites);
			int i = start;
			while (i <= stop && i < tokenCount) {
				RewriteOperation op = opMap.size > 0 ? opMap.remove(i) : null;
				if (op == null) {
					Token t = tokens.get(i);
					if (t.getType() != Token.EOF) {
						buf.append(t.getText());
					}
					i++;
				}
				else {
					i = op.execute(buf);
				}
			}
			if (stop == tokenCount - 1 && opMap.size > 0) {
				RewriteOperation[] vals = opMap.vals;
				int lastIdx = tokenCount - 1;
				for (int slot = 0; slot < vals.length; slot++) {
					RewriteOperation op = vals[slot];
					if (op != null && op.index >= lastIdx) {
						buf.append(op.text);
					}
				}
			}
			return buf.toString();
		}

		// Subclass fallback: invoke overridable reduceToSingleOperationPerIndex.
		Map<Integer, RewriteOperation> indexToOp = reduceToSingleOperationPerIndex(rewrites);

		// Walk buffer, executing instructions and emitting tokens
		int i = start;
		while ( i <= stop && i < tokenCount ) {
			RewriteOperation op = indexToOp.get(i);
			indexToOp.remove(i); // remove so any left have index size-1
			Token t = tokens.get(i);
			if ( op==null ) {
				// no operation at that index, just dump token
				if ( t.getType()!=Token.EOF ) buf.append(t.getText());
				i++; // move to next token
			}
			else {
				i = op.execute(buf); // execute operation and skip
			}
		}

		// include stuff after end if it's last index in buffer
		// So, if they did an insertAfter(lastValidIndex, "foo"), include
		// foo if end==lastValidIndex.
		if ( stop==tokenCount-1 ) {
			// Scan any remaining operations after last token
			// should be included (they will be inserts).
			for (RewriteOperation op : indexToOp.values()) {
				if ( op.index >= tokenCount-1 ) buf.append(op.text);
			}
		}
		return buf.toString();
	}

	/**
	 * Exact-sized primitive {@code int -> RewriteOperation} open-addressed
	 * table eliminating {@code 2 * N_tokens} {@link Integer} boxings in
	 * {@link #getText(String, Interval)}. Never rehashes after construction;
	 * uses Knuth Algorithm R backward-shift deletion so probe chains remain
	 * tombstone-free and residual scans iterate non-null slots directly.
	 */
	private static final class OpIndexMap {
		final int[] keys;
		final RewriteOperation[] vals;
		final int mask;
		int size;

		OpIndexMap(int expectedCount, List<RewriteOperation> rewrites) {
			int cap = capacityFor(expectedCount);
			this.keys = new int[cap];
			this.vals = new RewriteOperation[cap];
			this.mask = cap - 1;
			for (int i = 0, n = rewrites.size(); i < n; i++) {
				RewriteOperation op = rewrites.get(i);
				if (op == null) {
					continue;
				}
				int key = op.index;
				int slot = mix(key) & mask;
				while (vals[slot] != null) {
					if (keys[slot] == key) {
						throw new Error("should only be one op per index");
					}
					slot = (slot + 1) & mask;
				}
				keys[slot] = key;
				vals[slot] = op;
				size++;
			}
		}

		private static int capacityFor(int count) {
			if (count <= 2) {
				return 4;
			}
			if (count >= (1 << 29)) {
				return 1 << 30;
			}
			int doubled = count << 1;
			return 1 << (32 - Integer.numberOfLeadingZeros(doubled - 1));
		}

		private static int mix(int h) {
			h ^= h >>> 16;
			h *= 0x85EBCA6B;
			h ^= h >>> 13;
			return h;
		}

		@Nullable
		RewriteOperation remove(int key) {
			int slot = mix(key) & mask;
			while (true) {
				RewriteOperation v = vals[slot];
				if (v == null) {
					return null;
				}
				if (keys[slot] == key) {
					size--;
					int hole = slot;
					int cur = (hole + 1) & mask;
					while (vals[cur] != null) {
						int ideal = mix(keys[cur]) & mask;
						if (((cur - ideal) & mask) >= ((cur - hole) & mask)) {
							keys[hole] = keys[cur];
							vals[hole] = vals[cur];
							hole = cur;
						}
						cur = (cur + 1) & mask;
					}
					vals[hole] = null;
					return v;
				}
				slot = (slot + 1) & mask;
			}
		}
	}

	/** We need to combine operations and report invalid operations (like
	 *  overlapping replaces that are not completed nested). Inserts to
	 *  same index need to be combined etc...  Here are the cases:
	 *
	 *  I.i.u I.j.v								leave alone, nonoverlapping
	 *  I.i.u I.i.v								combine: Iivu
	 *
	 *  R.i-j.u R.x-y.v	| i-j in x-y			delete first R
	 *  R.i-j.u R.i-j.v							delete first R
	 *  R.i-j.u R.x-y.v	| x-y in i-j			ERROR
	 *  R.i-j.u R.x-y.v	| boundaries overlap	ERROR
	 *
	 *  Delete special case of replace (text==null):
	 *  D.i-j.u D.x-y.v	| boundaries overlap	combine to max(min)..max(right)
	 *
	 *  I.i.u R.x-y.v | i in (x+1)-y			delete I (since insert before
	 *											we're not deleting i)
	 *  I.i.u R.x-y.v | i not in (x+1)-y		leave alone, nonoverlapping
	 *  R.x-y.v I.i.u | i in x-y				ERROR
	 *  R.x-y.v I.x.u 							R.x-y.uv (combine, delete I)
	 *  R.x-y.v I.i.u | i not in x-y			leave alone, nonoverlapping
	 *
	 *  I.i.u = insert u before op @ index i
	 *  R.x-y.u = replace x-y indexed tokens with u
	 *
	 *  First we need to examine replaces. For any replace op:
	 *
	 * 		1. wipe out any insertions before op within that range.
	 *		2. Drop any replace op before that is contained completely within
	 *	 that range.
	 *		3. Throw exception upon boundary overlap with any previous replace.
	 *
	 *  Then we can deal with inserts:
	 *
	 * 		1. for any inserts to same index, combine even if not adjacent.
	 * 		2. for any prior replace with same left boundary, combine this
	 *	 insert with replace and delete this replace.
	 * 		3. throw exception if index in same range as previous replace
	 *
	 *  Don't actually delete; make op null in list. Easier to walk list.
	 *  Later we can throw as we add to index &rarr; op map.
	 *
	 *  Note that I.2 R.2-2 will wipe out I.2 even though, technically, the
	 *  inserted stuff would be before the replace range. But, if you
	 *  add tokens in front of a method body '{' and then delete the method
	 *  body, I think the stuff before the '{' you added should disappear too.
	 *
	 *  Return a map from token index to operation.
	 *
	 * @param rewrites instruction list; null entries are ignored
	 * @return the surviving operation at each token index
	 * @throws IllegalArgumentException when replace ranges overlap
	 */
	protected Map<Integer, RewriteOperation> reduceToSingleOperationPerIndex(List<RewriteOperation> rewrites) {
		int surviving = reduceRewritesInPlace(rewrites);
		int cap = Math.max(4, (surviving * 4 + 2) / 3);
		Map<Integer, RewriteOperation> m = new HashMap<>(cap);
		for (int i = 0, n = rewrites.size(); i < n; i++) {
			RewriteOperation op = rewrites.get(i);
			if (op == null) continue; // ignore deleted ops
			if (m.get(op.index) != null) {
				throw new Error("should only be one op per index");
			}
			m.put(op.index, op);
		}
		return m;
	}

	private int reduceRewritesInPlace(List<RewriteOperation> rewrites) {
		final boolean directScan = getClass() == TokenStreamRewriter.class;
		final int n = rewrites.size();
		// WALK REPLACES
		for (int i = 0; i < n; i++) {
			RewriteOperation op = rewrites.get(i);
			if ( op==null ) continue;
			if ( !(op instanceof ReplaceOp) ) continue;
			ReplaceOp rop = (ReplaceOp)op;
			if (directScan) {
				for (int j = 0; j < i; j++) {
					RewriteOperation prev = rewrites.get(j);
					if (prev instanceof InsertBeforeOp) {
						applyReplaceOverInsert(rewrites, rop, (InsertBeforeOp) prev);
					}
				}
				for (int j = 0; j < i; j++) {
					RewriteOperation prev = rewrites.get(j);
					if (prev instanceof ReplaceOp) {
						applyReplaceOverReplace(rewrites, rop, (ReplaceOp) prev);
					}
				}
			}
			else {
				for (InsertBeforeOp iop : getKindOfOps(rewrites, InsertBeforeOp.class, i)) {
					applyReplaceOverInsert(rewrites, rop, iop);
				}
				for (ReplaceOp prevRop : getKindOfOps(rewrites, ReplaceOp.class, i)) {
					applyReplaceOverReplace(rewrites, rop, prevRop);
				}
			}
		}

		// WALK INSERTS
		for (int i = 0; i < n; i++) {
			RewriteOperation op = rewrites.get(i);
			if ( op==null ) continue;
			if ( !(op instanceof InsertBeforeOp) ) continue;
			InsertBeforeOp iop = (InsertBeforeOp)op;
			if (directScan) {
				for (int j = 0; j < i; j++) {
					RewriteOperation prev = rewrites.get(j);
					if (prev instanceof InsertBeforeOp) {
						applyInsertOverInsert(rewrites, iop, (InsertBeforeOp) prev);
					}
				}
				for (int j = 0; j < i; j++) {
					RewriteOperation prev = rewrites.get(j);
					if (prev instanceof ReplaceOp) {
						applyInsertOverReplace(rewrites, i, iop, (ReplaceOp) prev);
					}
				}
			}
			else {
				for (InsertBeforeOp prevIop : getKindOfOps(rewrites, InsertBeforeOp.class, i)) {
					applyInsertOverInsert(rewrites, iop, prevIop);
				}
				for (ReplaceOp rop : getKindOfOps(rewrites, ReplaceOp.class, i)) {
					applyInsertOverReplace(rewrites, i, iop, rop);
				}
			}
		}

		int surviving = 0;
		for (int i = 0; i < n; i++) {
			if (rewrites.get(i) != null) {
				surviving++;
			}
		}
		return surviving;
	}

	private static void applyReplaceOverInsert(List<RewriteOperation> rewrites,
											   ReplaceOp rop, InsertBeforeOp iop) {
		if ( iop.index == rop.index ) {
			rewrites.set(iop.instructionIndex, null);
			rop.text = iop.text.toString() + (rop.text!=null?rop.text.toString():"");
		}
		else if ( iop.index > rop.index && iop.index <= rop.lastIndex ) {
			rewrites.set(iop.instructionIndex, null);
		}
	}

	private static void applyReplaceOverReplace(List<RewriteOperation> rewrites,
												ReplaceOp rop, ReplaceOp prevRop) {
		if ( prevRop.index>=rop.index && prevRop.lastIndex <= rop.lastIndex ) {
			rewrites.set(prevRop.instructionIndex, null);
			return;
		}
		boolean disjoint = prevRop.lastIndex<rop.index || prevRop.index > rop.lastIndex;
		if ( prevRop.text==null && rop.text==null && !disjoint ) {
			rewrites.set(prevRop.instructionIndex, null);
			rop.index = Math.min(prevRop.index, rop.index);
			rop.lastIndex = Math.max(prevRop.lastIndex, rop.lastIndex);
		}
		else if ( !disjoint ) {
			throw new IllegalArgumentException("replace op boundaries of "+rop+" overlap with previous "+prevRop);
		}
	}

	private void applyInsertOverInsert(List<RewriteOperation> rewrites,
									   InsertBeforeOp iop, InsertBeforeOp prevIop) {
		if ( prevIop.index==iop.index ) {
			if (prevIop instanceof InsertAfterOp) {
				iop.text = catOpText(prevIop.text, iop.text);
				rewrites.set(prevIop.instructionIndex, null);
			}
			else {
				iop.text = catOpText(iop.text, prevIop.text);
				rewrites.set(prevIop.instructionIndex, null);
			}
		}
	}

	private void applyInsertOverReplace(List<RewriteOperation> rewrites,
										int insertIndex, InsertBeforeOp iop, ReplaceOp rop) {
		if ( iop.index == rop.index ) {
			rop.text = catOpText(iop.text, rop.text);
			rewrites.set(insertIndex, null);
			return;
		}
		if ( iop.index >= rop.index && iop.index <= rop.lastIndex ) {
			throw new IllegalArgumentException("insert op "+iop+" within boundaries of previous "+rop);
		}
	}

	protected String catOpText(Object a, Object b) {
		String x = "";
		String y = "";
		if ( a!=null ) x = a.toString();
		if ( b!=null ) y = b.toString();
		return x+y;
	}

	/**
	 * Get all operations before an index of a particular kind.
	 * Null entries in {@code rewrites} are ignored.
	 *
	 * @param rewrites instruction list to scan
	 * @param kind operation class to collect
	 * @param before exclusive end index in {@code rewrites}
	 * @param <T> operation type
	 * @return the matching operations before {@code before}
	 */
	protected <T extends RewriteOperation> List<? extends T> getKindOfOps(List<? extends RewriteOperation> rewrites, Class<T> kind, int before) {
		List<T> ops = new ArrayList<>();
		for (int i=0; i<before && i<rewrites.size(); i++) {
			RewriteOperation op = rewrites.get(i);
			if ( op==null ) continue; // ignore deleted
			if ( kind.isInstance(op) ) {
				ops.add(kind.cast(op));
			}
		}
		return ops;
	}
}
