/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.FlatCstRuleEmitter.EmitContext;
import org.antlr.v4.codegen.model.LeftRecursiveRuleFunction;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.RuleFunction;
import org.antlr.v4.tool.Grammar;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;

/**
 * Pure Java 8 ST4-free emitter for compiled incremental {@code GreenCst} public
 * entry wrappers ({@code <rule>Green()} and
 * {@code <rule>Green(IncrementalParseSession)}), delegating private
 * {@code _<rule>_green} workers and companion precedence/LL(2)/outlined helpers
 * to {@link FlatCstRuleEmitter#emitWorkerAndHelpers} ({@code NG11}).
 *
 * <p>Uses fully-qualified runtime type names so no extra {@code import} lines
 * are needed in {@code Java.stg} ({@code 0} Δ LOC) or {@code JavaSplitParser.stg},
 * guaranteeing {@code 0}-byte ST4 parity automatically.</p>
 *
 * @since 4.13.2.25
 */
final class DirectJavaGreenCstEmitter {
	private static final String GREEN_CST = "org.antlr.v4.runtime.tree.green.GreenCst";
	private static final String INC_SESSION = "org.antlr.v4.runtime.incremental.IncrementalParseSession";

	private DirectJavaGreenCstEmitter() {
	}

	static void emitRule(Parser parser, Grammar g, RuleFunction rf, List<String> out) throws IOException {
		boolean isLeftRec = rf instanceof LeftRecursiveRuleFunction;
		out.add(renderPublicEntryNoArg(rf));
		out.add(renderPublicEntrySession(rf, isLeftRec));
		FlatCstRuleEmitter.emitWorkerAndHelpers(new EmitContext(parser, g, rf, isLeftRec, null, true), rf, out);
	}

	private static String renderPublicEntryNoArg(RuleFunction rf) throws IOException {
		StringWriter sw = new StringWriter(160);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		DirectJavaRuleEmitter.emitModifiers(w, rf.modifiers, "public final ");
		w.s(GREEN_CST).s(" ").s(rf.name).ln("Green() throws RecognitionException {")
			.s("\treturn ").s(rf.name).ln("Green(null);")
			.c('}');
		return sw.toString();
	}

	private static String renderPublicEntrySession(RuleFunction rf, boolean isLeftRec) throws IOException {
		StringWriter sw = new StringWriter(280);
		DirectJavaWriter w = new DirectJavaWriter(sw, "\n", -1);
		DirectJavaRuleEmitter.emitModifiers(w, rf.modifiers, "public final ");
		w.s(GREEN_CST).s(" ").s(rf.name).s("Green(").s(INC_SESSION).ln(" _session) throws RecognitionException {")
			.s("\t").s(FlatCstRuleEmitter.GREEN_DRIVER_TYPE).s(" _gc = ")
			.s(FlatCstRuleEmitter.GREEN_DRIVER_TYPE).ln(".begin(this, _session);")
			.ln("\ttry {")
			.s("\t\t_").s(rf.name).s("_green(_gc, getState()");
		if (isLeftRec) {
			w.s(", 0");
		}
		w.ln(");")
			.ln("\t\treturn _gc.finish();")
			.ln("\t}")
			.ln("\tfinally {")
			.ln("\t\t_gc.end();")
			.ln("\t}")
			.c('}');
		return sw.toString();
	}
}
