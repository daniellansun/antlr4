/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.unicode.UnicodeDataTemplateController;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TestUnicodeDataCoverage {

	@Test
	public void testUnicodeDataTemplateControllerGetProperties() {
		Map<String, Object> props = UnicodeDataTemplateController.getProperties();
		assertNotNull(props);
		assertTrue(props.containsKey("propertyCodePointRanges"));
		assertTrue(props.containsKey("propertyAliases"));
	}

	@Test
	@SuppressWarnings("unchecked")
	public void aliasChunksPreserveEveryAliasInOrder() {
		Map<String, Object> props = UnicodeDataTemplateController.getProperties();
		Map<String, String> aliases = (Map<String, String>) props.get("propertyAliases");
		List<Map<String, String>> chunks = (List<Map<String, String>>) props.get("propertyAliasChunks");
		assertNotNull(aliases);
		assertNotNull(chunks);
		assertFalse(chunks.isEmpty());

		Map<String, String> rebuilt = new LinkedHashMap<String, String>();
		for (int i = 0; i < chunks.size(); i++) {
			Map<String, String> chunk = chunks.get(i);
			assertFalse(chunk.isEmpty());
			if (i < chunks.size() - 1) {
				assertEquals(UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK, chunk.size());
			}
			else {
				assertTrue(chunk.size() <= UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK);
			}
			rebuilt.putAll(chunk);
		}
		assertEquals(new ArrayList<Map.Entry<String, String>>(aliases.entrySet()),
			new ArrayList<Map.Entry<String, String>>(rebuilt.entrySet()));
	}

	@Test
	@SuppressWarnings("unchecked")
	public void aliasChunkBoundaryOmitsEmptyTrailingChunk() throws Exception {
		java.lang.reflect.Method chunkMethod = UnicodeDataTemplateController.class.getDeclaredMethod(
			"chunkPropertyAliases", Map.class);
		chunkMethod.setAccessible(true);

		List<Map<String, String>> emptyChunks =
			(List<Map<String, String>>) chunkMethod.invoke(null, new LinkedHashMap<String, String>());
		assertTrue("Empty alias map must yield no chunks", emptyChunks.isEmpty());

		Map<String, String> exact = new LinkedHashMap<String, String>();
		for (int i = 0; i < UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK; i++) {
			exact.put("k" + i, "v" + i);
		}
		List<Map<String, String>> exactChunks =
			(List<Map<String, String>>) chunkMethod.invoke(null, exact);
		assertEquals(1, exactChunks.size());
		assertEquals(UnicodeDataTemplateController.ALIAS_INITIALIZER_CHUNK, exactChunks.get(0).size());
	}
}
