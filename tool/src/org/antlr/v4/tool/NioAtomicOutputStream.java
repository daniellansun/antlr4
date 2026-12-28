/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Package-private sibling-temp-file output stream used by
 * {@link NioToolFileSystem} when {@code atomicWrites} is enabled.
 *
 * <p>Stages writes into a sibling temporary file and moves it atomically into
 * place on {@link #close()} (falling back to {@code REPLACE_EXISTING} when the
 * backing store throws {@link AtomicMoveNotSupportedException}). Guards
 * double-{@code close()} idempotency and removes the temp file on any write,
 * flush, close, wrapper, or move failure.</p>
 */
final class NioAtomicOutputStream extends OutputStream {

	private final Path target;
	private final Path tempFile;
	private final OutputStream delegate;
	private boolean closed;
	private boolean failed;

	NioAtomicOutputStream(Path target) throws IOException {
		this.target = target;
		Path parent = target.getParent();
		if (parent == null || !Files.isDirectory(parent)) {
			throw new IOException("Parent directory does not exist: " + target);
		}
		this.tempFile = Files.createTempFile(parent, ".antlr-", ".tmp");
		try {
			this.delegate = Files.newOutputStream(this.tempFile);
		}
		catch (IOException | RuntimeException ex) {
			deleteTempQuietly(ex);
			throw ex;
		}
	}

	NioAtomicOutputStream(Path target, Path tempFile, OutputStream delegate) {
		this.target = target;
		this.tempFile = tempFile;
		this.delegate = delegate;
	}

	void abort() {
		failed = true;
	}

	@Override
	public void write(int b) throws IOException {
		boolean ok = false;
		try {
			delegate.write(b);
			ok = true;
		}
		finally {
			if (!ok) {
				failed = true;
			}
		}
	}

	@Override
	public void write(byte[] b, int off, int len) throws IOException {
		boolean ok = false;
		try {
			delegate.write(b, off, len);
			ok = true;
		}
		finally {
			if (!ok) {
				failed = true;
			}
		}
	}

	@Override
	public void flush() throws IOException {
		boolean ok = false;
		try {
			delegate.flush();
			ok = true;
		}
		finally {
			if (!ok) {
				failed = true;
			}
		}
	}

	@Override
	public void close() throws IOException {
		if (closed) {
			return;
		}
		closed = true;
		IOException closeIoError = null;
		RuntimeException closeRuntimeError = null;
		try {
			delegate.close();
		}
		catch (IOException ex) {
			failed = true;
			closeIoError = ex;
		}
		catch (RuntimeException ex) {
			failed = true;
			closeRuntimeError = ex;
		}
		if (failed) {
			Exception primary = closeIoError != null ? closeIoError : closeRuntimeError;
			deleteTempQuietly(primary);
			if (closeIoError != null) {
				throw closeIoError;
			}
			if (closeRuntimeError != null) {
				throw closeRuntimeError;
			}
			return;
		}
		moveTempToTarget();
	}

	private void moveTempToTarget() throws IOException {
		try {
			if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("Is a directory: " + target);
			}
			moveWithFallback(tempFile, target);
		}
		catch (IOException | RuntimeException ex) {
			deleteTempQuietly(ex);
			throw ex;
		}
	}

	static void moveWithFallback(Path source, Path destination) throws IOException {
		try {
			Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		}
		catch (AtomicMoveNotSupportedException ex) {
			try {
				Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
			}
			catch (IOException | RuntimeException fallbackEx) {
				fallbackEx.addSuppressed(ex);
				throw fallbackEx;
			}
		}
	}

	private void deleteTempQuietly(@Nullable Exception primary) throws IOException {
		try {
			Files.deleteIfExists(tempFile);
		}
		catch (IOException | RuntimeException delEx) {
			if (primary != null) {
				primary.addSuppressed(delEx);
			}
			else if (delEx instanceof IOException) {
				throw (IOException) delEx;
			}
			else {
				throw (RuntimeException) delEx;
			}
		}
	}
}
