/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.codegen.target;

import org.antlr.v4.codegen.CodeGenerator;
import org.stringtemplate.v4.ST;
import org.stringtemplate.v4.STGroup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Test target that asks the code generator for header files and resolves
 * each {@code *Header} template to the Java template of the same model.
 * The Java templates have no separate header group, so this alias is what
 * lets {@code CodeGenPipeline} take the header write path with real output.
 */
public class HdrTarget extends JavaTarget {
	public static final List<String> missingTemplates =
		Collections.synchronizedList(new ArrayList<String>());

	public HdrTarget(CodeGenerator gen) {
		super(gen);
	}

	@Override
	public boolean needsHeader() {
		return true;
	}

	@Override
	protected STGroup loadTemplates() {
		final STGroup javaGroup = super.loadTemplates();
		return new STGroup() {
			@Override
			public ST getInstanceOf(String name) {
				ST st = javaGroup.getInstanceOf(name);
				if (st == null && name.endsWith("Header")) {
					st = javaGroup.getInstanceOf(name.substring(0, name.length() - "Header".length()));
				}
				if (st == null) {
					missingTemplates.add(name);
				}
				return st;
			}

			@Override
			public boolean isDefined(String name) {
				if (javaGroup.isDefined(name)) return true;
				return name.endsWith("Header")
					&& javaGroup.isDefined(name.substring(0, name.length() - "Header".length()));
			}
		};
	}
}
