/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.v4.tool;

import org.antlr.v4.runtime.misc.Nullable;

import java.io.BufferedWriter;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.file.AccessDeniedException;
import java.nio.file.ClosedFileSystemException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.ReadOnlyFileSystemException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Package-private chroot sandbox containment, symlink/dangling-symlink walk
 * validation, unjailed path resolution, relativization, and NIO exception
 * translation helpers for {@link NioToolFileSystem}.
 */
final class NioSandboxSupport {

	private NioSandboxSupport() {
	}

	/**
	 * Resolves {@code rawPath} inside {@code sandboxRoot} walking every path
	 * component with {@code Files.isSymbolicLink} to reject dangling symlinks,
	 * symlinks escaping {@code sandboxRootReal}, per-segment Windows drive
	 * qualifiers, and symlink write/delete targets.
	 */
	static Path resolveChrooted(Path sandboxRoot,
								Path sandboxRootReal,
								String virtualWorkingDir,
								String rawPath,
								boolean forWriteOrDelete,
								boolean rejectTrailingSep) throws IOException {
		VirtualPathSupport.NormalizedPath np = VirtualPathSupport.normalize(virtualWorkingDir, rawPath);
		if (rejectTrailingSep && np.trailingSeparator) {
			throw new IOException("Path ends with directory separator: " + rawPath);
		}
		List<String> segments = VirtualPathSupport.splitCanonicalSegments(np.canonicalPath);
		Path cur = sandboxRoot;
		int count = segments.size();
		for (int i = 0; i < count; i++) {
			String seg = segments.get(i);
			if (VirtualPathSupport.hasDrivePrefix(seg)) {
				throw new InvalidPathException(rawPath, "Windows drive qualifiers are not permitted in chrooted segment");
			}
			cur = cur.resolve(seg).normalize();
			if (!cur.startsWith(sandboxRoot)) {
				throw new AccessDeniedException(rawPath, null, "Path escapes sandbox root");
			}
			if (Files.isSymbolicLink(cur)) {
				validateSymlinkComponent(cur, sandboxRootReal, rawPath, forWriteOrDelete && i == count - 1);
			}
		}
		if (Files.exists(cur)) {
			Path realTarget = resolveRealOrNormalized(cur);
			if (!realTarget.startsWith(sandboxRootReal)) {
				throw new AccessDeniedException(rawPath, null, "Resolved path escapes sandbox root");
			}
		}
		return cur;
	}

	private static void validateSymlinkComponent(Path link,
												 Path sandboxRootReal,
												 String rawPath,
												 boolean rejectFinalTarget) throws IOException {
		if (rejectFinalTarget) {
			throw new AccessDeniedException(rawPath, null, "Symbolic link target is not allowed in chrooted mode");
		}
		if (!Files.exists(link)) {
			throw new AccessDeniedException(rawPath, null, "Dangling symbolic link is not allowed in chrooted mode");
		}
		Path real = resolveRealOrNormalized(link);
		if (!real.startsWith(sandboxRootReal)) {
			throw new AccessDeniedException(rawPath, null, "Symbolic link escapes sandbox root");
		}
	}

	/** Resolves {@code toRealPath()} when supported by the provider, falling back to normalized absolute path. */
	static Path resolveRealOrNormalized(Path path) throws IOException {
		try {
			return path.toRealPath();
		}
		catch (UnsupportedOperationException ex) {
			return path.toAbsolutePath().normalize();
		}
	}

	/** Converts a child {@link Path} inside {@code sandboxRoot} into a POSIX virtual path starting with {@code "/"}. */
	static String relativizeChrootedChild(Path sandboxRoot, Path child) {
		Path rel = sandboxRoot.relativize(child.toAbsolutePath().normalize());
		String relStr = rel.toString().replace('\\', '/');
		if (relStr.length() > 1 && relStr.endsWith("/")) {
			relStr = relStr.substring(0, relStr.length() - 1);
		}
		return relStr.startsWith("/") ? relStr : "/" + relStr;
	}

	static String resolveUnjailed(FileSystem fileSystem, @Nullable String base, String child) {
		Objects.requireNonNull(child, "child");
		if (child.isEmpty()) {
			return (base == null || base.isEmpty()) ? "." : base;
		}
		Path childPath = fileSystem.getPath(child);
		if (childPath.isAbsolute() || base == null || base.isEmpty() || ".".equals(base)) {
			return childPath.toString();
		}
		return fileSystem.getPath(base).resolve(childPath).toString();
	}

	@Nullable
	static String parentUnjailed(FileSystem fileSystem, String path) {
		Objects.requireNonNull(path, "path");
		Path p = fileSystem.getPath(path).getParent();
		return p != null ? p.toString() : null;
	}

	static String fileNameUnjailed(FileSystem fileSystem, String path) {
		Objects.requireNonNull(path, "path");
		Path name = fileSystem.getPath(path).getFileName();
		return name != null ? name.toString() : "";
	}

	static Path resolveUnjailedPath(FileSystem fileSystem, Path workingDirectory, String rawPath) {
		Path parsed = fileSystem.getPath(rawPath);
		Path resolved = parsed.isAbsolute() ? parsed : workingDirectory.resolve(parsed);
		return resolved.normalize();
	}

	static boolean endsWithNonRootSeparator(String path) {
		int len = path.length();
		if (len <= 1) {
			return false;
		}
		char last = path.charAt(len - 1);
		return last == '/' || last == '\\';
	}

	static List<String> listDirectory(Path dir, @Nullable Path sandboxRoot, String rawPath) throws IOException {
		if (!Files.exists(dir)) {
			throw new NoSuchFileException(rawPath);
		}
		if (!Files.isDirectory(dir)) {
			throw new IOException("Not a directory: " + rawPath);
		}
		List<String> result = new ArrayList<String>();
		try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
			for (Path child : ds) {
				result.add(sandboxRoot != null
					? relativizeChrootedChild(sandboxRoot, child)
					: child.toString());
			}
		}
		Collections.sort(result);
		return Collections.unmodifiableList(result);
	}

	static FileNotFoundException wrapNotFound(String path, NoSuchFileException ex) {
		FileNotFoundException fnfe = new FileNotFoundException(path);
		fnfe.initCause(ex);
		return fnfe;
	}

	static AccessDeniedException wrapReadOnly(String path, ReadOnlyFileSystemException ex) {
		AccessDeniedException ade = new AccessDeniedException(path, null, "Backing FileSystem is read-only");
		ade.initCause(ex);
		return ade;
	}

	static IOException wrapClosed(String path, ClosedFileSystemException ex) {
		return new IOException("Backing FileSystem is closed: " + path, ex);
	}

	/** Opens a ZIP/JAR {@link FileSystem} without using the global URI map, translating ProviderNotFoundException to IOException. */
	static FileSystem openZipFileSystem(Path jarPath) throws IOException {
		try {
			return java.nio.file.FileSystems.newFileSystem(jarPath, (ClassLoader) null);
		}
		catch (java.nio.file.ProviderNotFoundException ex) {
			throw new IOException("Not a valid ZIP/JAR archive: " + jarPath, ex);
		}
	}

	/**
	 * Wraps {@code out} in an {@link OutputStreamWriter} and {@link BufferedWriter},
	 * aborting {@link NioAtomicOutputStream} instances on secondary wrapper failure.
	 */
	static Writer wrapWriter(String path, OutputStream out, @Nullable Charset charset) {
		try {
			OutputStreamWriter osw = (charset != null)
				? new OutputStreamWriter(out, charset)
				: new OutputStreamWriter(out);
			return new BufferedWriter(osw, VirtualPathSupport.textBufferSize(path));
		}
		catch (RuntimeException ex) {
			if (out instanceof NioAtomicOutputStream) {
				((NioAtomicOutputStream) out).abort();
			}
			try {
				out.close();
			}
			catch (Exception closeEx) {
				ex.addSuppressed(closeEx);
			}
			throw ex;
		}
	}
}
