/*
 * Copyright (c) 2012 The ANTLR Project. All rights reserved.
 * Use of this file is governed by the BSD-3-Clause license that
 * can be found in the LICENSE.txt file in the project root.
 */

package org.antlr.mojo.antlr4;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * File-digest and source-path utilities for {@link Antlr4Mojo}.
 */
class MojoUtils {
    private static final String DIGEST_ALGORITHM = "SHA-256";
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private MojoUtils() {
    }

    /**
     * Creates the SHA-256 digest for the given file.
     *
     * @param file the file to hash
     * @return the raw SHA-256 digest bytes
     * @throws IOException if reading the file or initializing SHA-256 fails
     */
    public static byte[] checksum(File file) throws IOException {
        return checksum(file, newSha256Digest(file.toString()), new byte[8192]);
    }

    /**
     * Computes the SHA-256 digest of {@code file} using caller-owned reusable
     * {@code digest} and {@code buffer} instances (strictly instance-scoped by
     * the caller; never shared across threads).
     *
     * @param file the file to hash
     * @param digest caller-owned SHA-256 {@link MessageDigest} instance
     * @param buffer caller-owned read buffer
     * @return the raw SHA-256 digest bytes
     * @throws IOException if reading the file fails
     */
    static byte[] checksum(File file, MessageDigest digest, byte[] buffer) throws IOException {
        digest.reset();
        try (InputStream in = Files.newInputStream(file.toPath())) {
            int n;
            while ((n = in.read(buffer)) != -1) {
                digest.update(buffer, 0, n);
            }
            return digest.digest();
        }
        finally {
            digest.reset();
        }
    }

    /**
     * Computes the lowercase hexadecimal SHA-256 digest for the given file.
     *
     * @param file the file to hash
     * @return the 64-character lowercase hex SHA-256 digest
     * @throws IOException if reading the file or initializing SHA-256 fails
     */
    public static String sha256Hex(File file) throws IOException {
        return toHex(checksum(file));
    }

    /**
     * Computes the lowercase hexadecimal SHA-256 digest for {@code file} using
     * caller-owned reusable {@code digest} and {@code buffer} instances.
     *
     * @param file the file to hash
     * @param digest caller-owned SHA-256 {@link MessageDigest} instance
     * @param buffer caller-owned read buffer
     * @return the 64-character lowercase hex SHA-256 digest
     * @throws IOException if reading the file fails
     */
    static String sha256Hex(File file, MessageDigest digest, byte[] buffer) throws IOException {
        return toHex(checksum(file, digest, buffer));
    }

    /**
     * Computes the lowercase hexadecimal SHA-256 digest for a UTF-8 string.
     *
     * @param value the string to hash
     * @return the 64-character lowercase hex SHA-256 digest
     * @throws IOException if initializing SHA-256 fails
     */
    public static String sha256Hex(String value) throws IOException {
        MessageDigest digest = newSha256Digest("configuration");
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        return toHex(digest.digest());
    }

    /**
     * Encodes a byte array into a lowercase hexadecimal string.
     *
     * @param bytes the raw digest bytes
     * @return the lowercase hexadecimal representation
     */
    public static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX_DIGITS[v >>> 4];
            out[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
        }
        return new String(out);
    }

    static MessageDigest newSha256Digest(String target) throws IOException {
        try {
            return MessageDigest.getInstance(DIGEST_ALGORITHM);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IOException("Could not create SHA-256 checksum for " + target, ex);
        }
    }

    /**
     * Given the source directory File object and the full PATH to a grammar, produce the
     * path to the named grammar file in relative terms to the {@code sourceDirectory}.
     * This will then allow ANTLR to produce output relative to the base of the output
     * directory and reflect the input organization of the grammar files.
     *
     * @param sourceDirectory the source directory {@link File} object
     * @param grammarFile the full path to the input grammar file
     * @return the path to the grammar file relative to the source directory
     */
    public static String findSourceSubdir(File sourceDirectory, File grammarFile) {
        String srcPath = sourceDirectory.getPath() + File.separator;
        String path = grammarFile.getPath();

        if (!path.startsWith(srcPath)) {
            throw new IllegalArgumentException("expected " + path +
                " to be prefixed with " + sourceDirectory);
        }

        String parent = new File(path.substring(srcPath.length())).getParent();
        return parent == null ? "" : parent + File.separator;
    }

    /**
     * Returns the absolute, normalized path of {@code file}.
     *
     * @param file file whose path or digest is required
     * @return the absolute, normalized path of {@code file}
     */
    static Path normalizedPath(File file) {
        return file.toPath().toAbsolutePath().normalize();
    }

    /**
     * Returns the absolute, normalized path of {@code file}, or an empty string when {@code file} is {@code null}.
     *
     * @param file file whose path or digest is required
     * @return the absolute, normalized path of {@code file}, or an empty string when {@code file} is {@code null}
     */
    static String normalizedPathString(File file) {
        return file != null ? normalizedPath(file).toString() : "";
    }
}
