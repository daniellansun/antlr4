/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.test.tool;

import org.antlr.v4.Tool;
import org.antlr.v4.analysis.AnalysisPipeline;
import org.antlr.v4.automata.LexerATNFactory;
import org.antlr.v4.automata.ParserATNFactory;
import org.antlr.v4.semantics.SemanticPipeline;
import org.antlr.v4.tool.Grammar;
import org.antlr.v4.tool.LexerGrammar;
import org.stringtemplate.v4.STGroup;

import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.awt.HeadlessException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Shared test utilities for {@code org.antlr.v4.test.tool} suites:
 * {@link STGroup} static-flag isolation, quiet {@link Tool} execution,
 * temporary directory management, stdout/stderr capture, and dual
 * headless/desktop GUI dialog verification.
 */
public final class ToolTestSupport {

	private ToolTestSupport() {
	}

	/**
	 * Auto-closeable guard that saves and restores {@link STGroup#trackCreationEvents}
	 * and {@link STGroup#verbose} around tests exercising {@code -XdbgST} or ST4 flags.
	 */
	public static final class STFlagGuard implements AutoCloseable {
		private final boolean prevTrack = STGroup.trackCreationEvents;
		private final boolean prevVerbose = STGroup.verbose;

		@Override
		public void close() {
			STGroup.trackCreationEvents = prevTrack;
			STGroup.verbose = prevVerbose;
		}
	}

	public static STFlagGuard guardSTFlags() {
		return new STFlagGuard();
	}

	/**
	 * Snapshots existing {@code antlr-*.log} files in the working directory and
	 * deletes only newly created {@code antlr-*.log} files on {@link #close()},
	 * serialized across both threads and parallel Surefire forks via an
	 * inter-process {@link FileChannel#lock()} lockfile in
	 * {@code target/antlr-xlog.lock}.
	 */
	public static final class AntlrLogGuard implements AutoCloseable {
		private static final ReentrantLock IN_PROCESS_LOCK = new ReentrantLock();
		private static FileChannel sharedLockChannel;
		private static FileLock sharedFileLock;
		private static int holdDepth;

		private final File dir = new File(".");
		private final Set<String> preExisting;
		private boolean closed;

		public AntlrLogGuard() {
			IN_PROCESS_LOCK.lock();
			boolean acquired = false;
			try {
				if (holdDepth == 0) {
					acquireInterProcessLock();
				}
				holdDepth++;
				acquired = true;
				this.preExisting = listLogs(dir);
			}
			catch (IOException e) {
				throw new IllegalStateException("Failed to acquire -Xlog inter-process lockfile", e);
			}
			finally {
				if (!acquired) {
					IN_PROCESS_LOCK.unlock();
				}
			}
		}

		private static void acquireInterProcessLock() throws IOException {
			File lockDir = new File("target");
			if (!lockDir.isDirectory() && new File("tool/target").isDirectory()) {
				lockDir = new File("tool/target");
			}
			Files.createDirectories(lockDir.toPath());
			Path lockPath = new File(lockDir, "antlr-xlog.lock").toPath();
			FileChannel channel = FileChannel.open(
				lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
			FileLock lock = null;
			try {
				lock = channel.lock();
			}
			catch (Throwable t) {
				try {
					channel.close();
				}
				catch (IOException suppressed) {
					t.addSuppressed(suppressed);
				}
				if (t instanceof IOException) {
					throw (IOException) t;
				}
				if (t instanceof RuntimeException) {
					throw (RuntimeException) t;
				}
				if (t instanceof Error) {
					throw (Error) t;
				}
				throw new IOException(t);
			}
			sharedLockChannel = channel;
			sharedFileLock = lock;
		}

		private static void releaseInterProcessLock() {
			FileLock lock = sharedFileLock;
			FileChannel channel = sharedLockChannel;
			sharedFileLock = null;
			sharedLockChannel = null;
			try {
				if (lock != null && lock.isValid()) {
					lock.release();
				}
			}
			catch (IOException ignored) {
				// Closing the channel below also releases any OS file lock.
			}
			finally {
				if (channel != null) {
					try {
						channel.close();
					}
					catch (IOException ignored) {
						// Best-effort cleanup in finally.
					}
				}
			}
		}

		private static Set<String> listLogs(File directory) {
			Set<String> names = new HashSet<String>();
			File[] files = directory.listFiles();
			if (files != null) {
				for (File f : files) {
					String name = f.getName();
					if (name.startsWith("antlr-") && name.endsWith(".log")) {
						names.add(name);
					}
				}
			}
			return names;
		}

		@Override
		public void close() {
			if (closed) {
				return;
			}
			closed = true;
			try {
				File[] files = dir.listFiles();
				if (files != null) {
					for (File f : files) {
						String name = f.getName();
						if (name.startsWith("antlr-") && name.endsWith(".log") && !preExisting.contains(name)) {
							f.delete();
						}
					}
				}
			}
			finally {
				try {
					if (--holdDepth == 0) {
						releaseInterProcessLock();
					}
				}
				finally {
					IN_PROCESS_LOCK.unlock();
				}
			}
		}
	}

	public static AntlrLogGuard guardAntlrLogs() {
		return new AntlrLogGuard();
	}

	public static void withAntlrLogCleanup(ThrowingRunnable body) throws Exception {
		AntlrLogGuard guard = guardAntlrLogs();
		try {
			body.run();
		}
		finally {
			guard.close();
		}
	}

	/** Captures {@link System#out} and {@link System#err} and restores them on {@link #close()}. */
	public static final class StdCapture implements AutoCloseable {
		private final PrintStream origOut = System.out;
		private final PrintStream origErr = System.err;
		private final ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
		private final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();

		public StdCapture() {
			try {
				System.setOut(new PrintStream(outBuf, true, "UTF-8"));
				System.setErr(new PrintStream(errBuf, true, "UTF-8"));
			}
			catch (IOException e) {
				throw new RuntimeException(e);
			}
		}

		public String out() { return new String(outBuf.toByteArray(), StandardCharsets.UTF_8); }
		public String err() { return new String(errBuf.toByteArray(), StandardCharsets.UTF_8); }

		@Override
		public void close() {
			System.setOut(origOut);
			System.setErr(origErr);
		}
	}

	public static StdCapture captureStd() {
		return new StdCapture();
	}

	/** Result bundle for a quiet {@link Tool} run. */
	public static final class ToolRun {
		public final Tool tool;
		public final ErrorQueue queue;
		public final String out;
		public final String err;

		public ToolRun(Tool tool, ErrorQueue queue, String out, String err) {
			this.tool = tool;
			this.queue = queue;
			this.out = out;
			this.err = err;
		}
	}

	/** Functional interface for actions that may throw checked exceptions. */
	public interface ThrowingRunnable {
		void run() throws Exception;
	}

	public static void withSTFlags(ThrowingRunnable body) throws Exception {
		STFlagGuard guard = guardSTFlags();
		try {
			body.run();
		}
		finally {
			guard.close();
		}
	}

	public static ToolRun runToolQuiet(String... args) {
		STFlagGuard guard = guardSTFlags();
		try (StdCapture cap = captureStd()) {
			Tool tool = new Tool(args);
			ErrorQueue queue = new ErrorQueue(tool);
			tool.removeListeners();
			tool.addListener(queue);
			tool.processGrammarsOnCommandLine();
			return new ToolRun(tool, queue, cap.out(), cap.err());
		}
		finally {
			guard.close();
		}
	}

	public static Tool newQuietTool(ErrorQueue outQueue, String... args) {
		Tool tool = new Tool(args);
		tool.removeListeners();
		tool.addListener(outQueue != null ? outQueue : new ErrorQueue(tool));
		return tool;
	}

	public static Grammar buildAnalyzedGrammar(String grammarText, ErrorQueue queue) throws Exception {
		Grammar g = grammarText.trim().startsWith("lexer ")
			? new LexerGrammar(grammarText, queue)
			: new Grammar(grammarText, queue);
		if (g.ast != null && !g.ast.hasErrors) {
			new SemanticPipeline(g).process();
			g.atn = g.isLexer()
				? new LexerATNFactory((LexerGrammar) g).createATN()
				: new ParserATNFactory(g).createATN();
			new AnalysisPipeline(g).process();
		}
		return g;
	}

	public static File newTempDir(String prefix) throws IOException {
		return Files.createTempDirectory(prefix).toFile();
	}

	public static File writeUtf8(File dir, String name, String content) throws IOException {
		File target = new File(dir, name);
		File parent = target.getParentFile();
		if (parent != null && !parent.exists()) {
			assertTrue("Failed to create directory: " + parent, parent.mkdirs());
		}
		Files.write(target.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return target;
	}

	public static String readUtf8(File file) throws IOException {
		return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
	}

	public static void deleteRecursively(File f) {
		if (f == null || !f.exists()) {
			return;
		}
		File[] kids = f.listFiles();
		if (kids != null) {
			for (File k : kids) {
				deleteRecursively(k);
			}
		}
		f.delete();
	}

	/**
	 * Runs a GUI dialog opener safely in both headless CI and desktop runs:
	 * asserts {@link HeadlessException} in the cause chain when headless, or
	 * disposes the opened {@link JDialog} on the EDT on non-headless desktops.
	 */
	public static void verifyDialogOpen(Callable<JDialog> opener) throws Exception {
		if (GraphicsEnvironment.isHeadless()) {
			try {
				JDialog dialog = opener.call();
				if (dialog != null) {
					disposeDialog(dialog);
				}
				fail("Expected HeadlessException in headless environment");
			}
			catch (Throwable t) {
				assertTrue("Expected HeadlessException in cause chain, got: " + t, hasCause(t, HeadlessException.class));
			}
		}
		else {
			JDialog dialog = opener.call();
			assertNotNull(dialog);
			disposeDialog(dialog);
		}
	}

	public static void verifyDialogOpen(final java.util.concurrent.Future<JDialog> future) throws Exception {
		verifyDialogOpen(new Callable<JDialog>() {
			@Override public JDialog call() throws Exception { return future.get(); }
		});
	}

	public static void disposeDialog(final JDialog dialog) throws Exception {
		if (dialog == null) {
			return;
		}
		if (SwingUtilities.isEventDispatchThread()) {
			dialog.dispose();
		}
		else {
			SwingUtilities.invokeAndWait(new Runnable() {
				@Override public void run() { dialog.dispose(); }
			});
		}
	}

	public static boolean hasCause(Throwable t, Class<? extends Throwable> target) {
		for (Throwable cur = t; cur != null; cur = cur.getCause()) {
			if (target.isInstance(cur)) {
				return true;
			}
		}
		return false;
	}
}
