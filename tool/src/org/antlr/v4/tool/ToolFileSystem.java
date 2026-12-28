/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Pluggable filesystem abstraction for {@link org.antlr.v4.Tool}, decoupling
 * grammar loading, {@code import}/{@code tokenVocab} resolution, and artifact
 * generation from host disk I/O.
 *
 * <p>The default CLI {@link org.antlr.v4.Tool} keeps its filesystem field
 * {@code null} and uses direct host disk I/O with zero extra classloads.
 * Callers requiring in-memory generation, IDE/LSP unsaved-buffer overlays,
 * JAR-bundled grammar compilation, or sandboxed I/O can inject an
 * implementation via {@link org.antlr.v4.Tool#Tool(String[], ToolFileSystem)}
 * or {@link org.antlr.v4.Tool#setFileSystem(ToolFileSystem)}.</p>
 *
 * @since 4.13.2.25
 */
public interface ToolFileSystem {

	/**
	 * Returns {@code true} if a regular file or directory exists at {@code path}.
	 * Implementations should return {@code false} (rather than throwing) for
	 * non-filesystem tokens such as {@code "<string>"} or malformed path strings.
	 *
	 * @param path file or directory path to probe
	 * @return {@code true} if an entry exists at {@code path}
	 */
	boolean exists(String path);

	/**
	 * Returns {@code true} if {@code path} exists and is a directory.
	 * Implementations should return {@code false} for malformed path strings.
	 *
	 * @param path directory path to probe
	 * @return {@code true} if {@code path} exists and is a directory
	 */
	boolean isDirectory(String path);

	/**
	 * Idempotently creates {@code path} and any missing parent directories.
	 *
	 * @param path directory path to create
	 * @throws IOException if {@code path} or an ancestor is a regular file,
	 *                     or if the filesystem is read-only
	 */
	void createDirectories(String path) throws IOException;

	/**
	 * Opens {@code path} for reading.
	 *
	 * <p>Implementations MUST throw {@link java.io.FileNotFoundException} when
	 * {@code path} does not exist and {@link IOException} (not
	 * {@code FileNotFoundException}) when {@code path} is a directory.</p>
	 *
	 * @param path file path to open for reading
	 * @return an open input stream positioned at the beginning of the file
	 * @throws IOException if the file does not exist, is a directory, or cannot be opened
	 */
	InputStream openInputStream(String path) throws IOException;

	/**
	 * Opens {@code path} for create/truncate writing.
	 *
	 * @param path file path to open for writing
	 * @return an open output stream that creates or truncates {@code path}
	 * @throws IOException if {@code path} is a directory, its parent is not a
	 *                     directory, or the filesystem is read-only
	 */
	OutputStream openOutputStream(String path) throws IOException;

	/**
	 * Resolves {@code path} against this filesystem's working directory and
	 * normalizes path segments.
	 *
	 * @param path relative or absolute path
	 * @return normalized absolute path string in this filesystem's namespace
	 */
	String toAbsolutePath(String path);

	/**
	 * Opens a {@link Writer} for {@code path} using {@code encoding} (or the
	 * platform/filesystem default charset when {@code encoding} is {@code null}).
	 *
	 * <p>Validates {@code path} and {@code encoding} strictly before calling
	 * {@link #openOutputStream(String)} so invalid charset names throw checked
	 * {@link java.io.UnsupportedEncodingException} without truncating host
	 * files or committing empty virtual artifacts. Implementations such as
	 * {@link MemoryToolFileSystem} and {@link OverlayToolFileSystem} override
	 * this method for zero-copy UTF-8 text writes and abort-safe non-UTF-8
	 * staging.</p>
	 *
	 * @param path     file path to open for character writing
	 * @param encoding charset name, or {@code null} for default charset
	 * @return an open character writer
	 * @throws IOException if {@code encoding} is unsupported or the output cannot be opened
	 */
	default Writer openWriter(String path, @Nullable String encoding) throws IOException {
		Objects.requireNonNull(path, "path");
		Charset charset = (encoding != null) ? VirtualPathSupport.resolveCharset(encoding) : null;
		OutputStream out = openOutputStream(path);
		return VirtualPathSupport.wrapBufferedWriter(path, out, charset);
	}

	/**
	 * Lists canonical direct child paths of directory {@code path} in
	 * deterministic sorted order.
	 *
	 * <p>The default implementation returns an empty list for minimal custom
	 * implementations that do not require directory enumeration.</p>
	 *
	 * @param path directory path to enumerate
	 * @return unmodifiable sorted list of direct child paths
	 * @throws IOException if {@code path} does not exist, is not a directory,
	 *                     or cannot be read
	 */
	default List<String> list(String path) throws IOException {
		return Collections.emptyList();
	}

	/**
	 * Resolves {@code child} against {@code base} (treating {@code null} or
	 * empty {@code base} as {@code "."}).
	 *
	 * @param base  base directory path, or {@code null}
	 * @param child relative or absolute child path
	 * @return resolved path string
	 */
	default String resolve(@Nullable String base, String child) {
		return VirtualPathSupport.resolve(base, child);
	}

	/**
	 * Returns {@code true} if {@code path} is absolute in this filesystem's
	 * namespace.
	 *
	 * @param path path string to test
	 * @return {@code true} when {@code path} is absolute
	 */
	default boolean isAbsolute(String path) {
		return VirtualPathSupport.isAbsolute(path);
	}

	/**
	 * Returns the parent directory path of {@code path}, or {@code null} for
	 * a bare filename or filesystem root.
	 *
	 * @param path path string
	 * @return parent directory path, or {@code null}
	 */
	@Nullable
	default String parent(String path) {
		return VirtualPathSupport.parent(path);
	}

	/**
	 * Returns the leaf file or directory name component of {@code path}.
	 *
	 * @param path path string
	 * @return leaf file or directory name
	 */
	default String fileName(String path) {
		return VirtualPathSupport.fileName(path);
	}
}
