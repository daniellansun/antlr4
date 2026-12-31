/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen;

import org.antlr.v4.codegen.model.DirectLL2Switch;
import org.antlr.v4.codegen.model.Parser;
import org.antlr.v4.codegen.model.StarBlock;

import java.io.IOException;

/**
 * Package-private direct-Java emission helper for opt-in bounded strong-{@code SLL(2)}
 * {@link StarBlock} loops and parameterized-state {@link DirectLL2Switch} helpers
 * ({@code NG4}), keeping {@link DirectJavaChoiceEmitter} strictly at {@code <= 0}
 * delta LOC.
 */
final class DirectJavaLl2ChoiceSupport {

	private DirectJavaLl2ChoiceSupport() {
	}

	static void emitStarBlockLl2(DirectJavaWriter w, Parser parser, StarBlock c,
								 String tokenLabelType, JavaChildEmitter children) throws IOException {
		String helper = c.directLl2.helperName;
		w.s("_alt = ").s(helper).s("(").i(c.stateNumber).ln(");")
			.s("while (_alt==").i(c.continueAlt).ln(") {");
		if (c.iteration != null && !c.iteration.isEmpty()) {
			w.push("\t");
			DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "iteration", c.iteration, false, children);
			w.pop().nl();
		}
		DirectJavaOpEmitter.emitOpList(w, parser, tokenLabelType, "alts", c.alts, false, children);
		w.nl().s("\t_alt = ").s(helper).s("(").i(c.loopBackStateNumber).ln(");").c('}');
	}

	static void emitDirectLl2Switch(DirectJavaWriter w, DirectLL2Switch s) throws IOException {
		if (s.parameterizedState) {
			w.s("private int ").s(s.helperName).ln("(int _s) {")
				.ln("\tif (_canDirectPrecSwitch()) {")
				.ln("\t\tswitch (_syncLa(_s)) {");
		}
		else {
			w.s("private int ").s(s.helperName).ln("() {")
				.ln("\tif (_canDirectPrecSwitch()) {")
				.s("\t\tswitch (_syncLa(").i(s.stateNumber).ln(")) {");
		}
		if (s.directCases != null && !s.directCases.isEmpty()) {
			for (int i = 0, n = s.directCases.size(); i < n; i++) {
				w.s("\t\t");
				DirectJavaOpEmitter.emitDirectLl2Case(w, s.directCases.get(i));
				w.nl();
			}
		}
		for (int i = 0, n = s.collisionArms.size(); i < n; i++) {
			DirectLL2Switch.CollisionArm arm = s.collisionArms.get(i);
			w.s("\t\tcase ").s(arm.tokenName).ln(":")
				.ln("\t\t\tswitch (_input.LA(2)) {");
			for (int j = 0, m = arm.innerCases.size(); j < m; j++) {
				w.s("\t\t\t");
				DirectJavaOpEmitter.emitDirectLl2Case(w, arm.innerCases.get(j));
				w.nl();
			}
			w.ln("\t\t\t}")
				.ln("\t\t\tbreak;");
		}
		w.ln("\t\t}")
			.s("\t\treturn _adaptivePredict(").i(s.decision).ln(");")
			.ln("\t}");
		if (s.parameterizedState) {
			w.s("\treturn _syncPredict(_s, ").i(s.decision).ln(");").c('}');
		}
		else {
			w.s("\treturn _syncPredict(").i(s.stateNumber).s(", ").i(s.decision).ln(");").c('}');
		}
	}
}
