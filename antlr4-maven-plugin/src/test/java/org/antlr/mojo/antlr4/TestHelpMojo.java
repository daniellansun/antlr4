/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import me.sunlan.antlr4_maven_plugin.HelpMojo;
import org.antlr.mojo.antlr4.MojoTestSupport.CapturingLog;
import org.apache.maven.plugin.MojoExecutionException;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.xml.sax.SAXException;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.List;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import static org.antlr.mojo.antlr4.MojoTestSupport.instantiateHelpMojoWithResource;
import static org.antlr.mojo.antlr4.MojoTestSupport.invokeStatic;
import static org.antlr.mojo.antlr4.MojoTestSupport.join;
import static org.antlr.mojo.antlr4.MojoTestSupport.setField;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Tests for the generated {@link HelpMojo}: goal overview/detail filtering,
 * synthetic XML error handling, deprecation/parameter formatting, and static
 * text-wrapping helpers.
 */
public class TestHelpMojo {

	private static final String XML_HEADER =
		"<plugin><name>n</name><version>1</version><groupId>g</groupId>"
		+ "<artifactId>a</artifactId><description>d</description><goalPrefix>p</goalPrefix>";

	@Test
	public void testRealPluginHelpOverviewDetailGoalFilterQuietLogAndFallbacks() throws Exception {
		CapturingLog overviewLog = new CapturingLog();
		HelpMojo overview = new HelpMojo();
		overview.setLog(overviewLog);
		overview.execute();
		String overviewText = join(overviewLog.infos);
		assertTrue(overviewText.contains("antlr4") && overviewText.contains("help")
			&& overviewText.contains("This plugin has"));

		CapturingLog detailLog = new CapturingLog();
		HelpMojo detail = new HelpMojo();
		detail.setLog(detailLog);
		setField(detail, "detail", true);
		setField(detail, "goal", "antlr4");
		setField(detail, "lineLength", 40);
		setField(detail, "indentSize", 4);
		detail.execute();
		String detailed = join(detailLog.infos);
		assertTrue(detailed.contains("antlr4") && detailed.contains("Available parameters")
			&& !detailed.contains("Display help information"));

		CapturingLog fallbackLog = new CapturingLog();
		HelpMojo fallback = new HelpMojo();
		fallback.setLog(fallbackLog);
		setField(fallback, "lineLength", 0);
		setField(fallback, "indentSize", -1);
		setField(fallback, "goal", "does-not-exist");
		fallback.execute();
		String warns = join(fallbackLog.warns);
		assertTrue(warns.contains("lineLength") && warns.contains("indentSize"));
		String fallbackInfos = join(fallbackLog.infos);
		assertFalse(fallbackInfos.contains("antlr4:antlr4") || fallbackInfos.contains("antlr4:help"));

		CapturingLog silentLog = new CapturingLog(true, false);
		HelpMojo quiet = new HelpMojo();
		quiet.setLog(silentLog);
		setField(quiet, "goal", "");
		quiet.execute();
		assertTrue(silentLog.infos.isEmpty());
	}

	@Test
	public void testSyntheticHelpXmlErrorPaths() throws Exception {
		assertHelpError(null, false, "Could not find plugin descriptor", null);
		assertHelpError(null, true, "simulated-io", null);

		PrintStream prevErr = System.err;
		System.setErr(new PrintStream(new ByteArrayOutputStream()));
		try {
			assertHelpError("<plugin><broken>", false, null, SAXException.class);
		}
		finally {
			System.setErr(prevErr);
		}

		assertHelpError(XML_HEADER + "</plugin>", false, "Could not find mojos", null);
		assertHelpError("<plugin><name>a</name><name>b</name></plugin>", false, "Multiple name", null);
		assertHelpError(XML_HEADER + "<mojos><mojo><goal>g1</goal><description>d1</description>"
			+ "<description>d2</description></mojo></mojos></plugin>", false, "Multiple description", null);
	}

	@Test
	public void testSyntheticHelpXmlRichAndMinimalFormatting() throws Exception {
		String richXml =
			"<plugin><name>MyPlugin g:a:1.0</name><description>Plugin desc</description>"
			+ "<groupId>g</groupId><artifactId>a</artifactId><version>1.0</version><goalPrefix>gp</goalPrefix>"
			+ "<mojos><mojo><goal>legacy</goal><description>Legacy desc</description>"
			+ "<deprecated>Use modern goal instead</deprecated>"
			+ "<configuration><p1 default-value=\"def\">${my.prop}</p1><p2>plainExpr</p2></configuration>"
			+ "<parameters>"
			+ "<parameter><name>p1</name><description>Param one desc</description><deprecated>Old param</deprecated><required>true</required></parameter>"
			+ "<parameter><name>p2</name><description></description><required>false</required></parameter>"
			+ "</parameters></mojo></mojos></plugin>";

		String richDetail = runSyntheticHelp(richXml, true);
		for (String expected : new String[]{
			"MyPlugin g:a:1.0", "This plugin has 1 goal:", "Deprecated. Use modern goal instead",
			"Legacy desc", "Deprecated. Old param", "Required: Yes", "User property: my.prop"
		}) {
			assertTrue("Missing '" + expected + "'", richDetail.contains(expected));
		}
		assertTrue(runSyntheticHelp(richXml, false).contains("Deprecated. Use modern goal instead"));

		String emptyNameXml =
			"<plugin><name></name><description>D</description>"
			+ "<groupId>g</groupId><artifactId>a</artifactId><version>2.0</version><goalPrefix>gp</goalPrefix>"
			+ "<mojos>"
			+ "<mojo><goal>bare</goal><deprecated>Old bare</deprecated>"
			+ "<parameters><parameter><name>x</name><description>dx</description><deprecated></deprecated><required>false</required></parameter></parameters></mojo>"
			+ "<mojo><goal>nodesc</goal><deprecated></deprecated><parameters></parameters></mojo>"
			+ "</mojos></plugin>";
		String emptyOut = runSyntheticHelp(emptyNameXml, true);
		assertTrue(emptyOut.contains("g:a:2.0") && emptyOut.contains("gp:bare") && emptyOut.contains("gp:nodesc"));
	}

	@Test
	public void testHelpFormattingStaticHelpers() throws Exception {
		Class<?>[] strArg = new Class<?>[]{String.class};
		assertFalse((Boolean) invokeStatic(HelpMojo.class, "isNotEmpty", strArg, new Object[]{null}));
		assertFalse((Boolean) invokeStatic(HelpMojo.class, "isNotEmpty", strArg, ""));
		assertTrue((Boolean) invokeStatic(HelpMojo.class, "isNotEmpty", strArg, "a"));

		for (String nonProp : new String[]{null, "plain", "${unclosed", "${a}${b}"}) {
			assertNull(invokeStatic(HelpMojo.class, "getPropertyFromExpression", strArg, new Object[]{nonProp}));
		}
		assertEquals("ok.prop", invokeStatic(HelpMojo.class, "getPropertyFromExpression", strArg, "${ok.prop}"));

		assertEquals(0, invokeStatic(HelpMojo.class, "getIndentLevel", strArg, "plain"));
		assertEquals(2, invokeStatic(HelpMojo.class, "getIndentLevel", strArg, "\t\tbody"));
		assertTrue(((Integer) invokeStatic(HelpMojo.class, "getIndentLevel", strArg, "\tbody\tmore")).intValue() >= 1);

		@SuppressWarnings("unchecked")
		List<String> lines = (List<String>) invokeStatic(HelpMojo.class, "toLines",
			new Class<?>[]{String.class, int.class, int.class, int.class},
			"word\twith\u00A0nbsp and a long description that should wrap", 1, 2, 20);
		assertTrue(!lines.isEmpty() && lines.get(0) != null);
	}

	/** Public test factory throwing {@link ParserConfigurationException} from {@code newDocumentBuilder()}. */
	public static final class FailingDocumentBuilderFactory extends DocumentBuilderFactory {
		@Override public DocumentBuilder newDocumentBuilder() throws ParserConfigurationException {
			throw new ParserConfigurationException("synthetic-pce");
		}
		@Override public void setAttribute(String name, Object value) { }
		@Override public Object getAttribute(String name) { return null; }
		@Override public void setFeature(String name, boolean value) { }
		@Override public boolean getFeature(String name) { return false; }
	}

	@Test
	public void testHelpMojoWrapsParserConfigurationException() {
		String key = "javax.xml.parsers.DocumentBuilderFactory";
		String prev = System.getProperty(key);
		System.setProperty(key, FailingDocumentBuilderFactory.class.getName());
		try {
			final HelpMojo help = new HelpMojo();
			help.setLog(new CapturingLog());
			MojoExecutionException ex = assertThrows(MojoExecutionException.class, new ThrowingRunnable() {
				@Override public void run() throws Throwable { help.execute(); }
			});
			assertTrue(ex.getCause() instanceof ParserConfigurationException);
			assertTrue(ex.getMessage().contains("synthetic-pce"));
		}
		finally {
			if (prev == null) {
				System.clearProperty(key);
			}
			else {
				System.setProperty(key, prev);
			}
		}
	}

	private static String runSyntheticHelp(String xml, boolean detail) throws Exception {
		CapturingLog log = new CapturingLog();
		HelpMojo help = instantiateHelpMojoWithResource(xml, false);
		help.setLog(log);
		setField(help, "detail", detail);
		help.execute();
		return join(log.infos);
	}

	private static void assertHelpError(String xml, boolean failIo, String expectedMessage,
										Class<? extends Throwable> expectedCause) throws Exception {
		final HelpMojo help = instantiateHelpMojoWithResource(xml, failIo);
		help.setLog(new CapturingLog());
		MojoExecutionException ex = assertThrows(MojoExecutionException.class, new ThrowingRunnable() {
			@Override public void run() throws Throwable { help.execute(); }
		});
		if (expectedMessage != null) assertTrue(ex.getMessage().contains(expectedMessage));
		if (expectedCause != null) assertTrue(expectedCause.isInstance(ex.getCause()));
	}
}
