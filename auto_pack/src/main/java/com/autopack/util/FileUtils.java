package com.autopack.util;

import org.apache.commons.io.FilenameUtils;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 文件操作工具类
 */
public class FileUtils {

    /**
     * 把文件原样复制到输出流，同时计算 MD5，避免为求摘要再完整读一遍大制品。
     *
     * @return MD5 哈希值（32位小写十六进制），与 {@link #calculateMD5FromBytes(byte[])} 一致
     */
    public static String copyWithMD5(java.nio.file.Path file, java.io.OutputStream output) throws IOException {
        MessageDigest md;
        try { md = MessageDigest.getInstance("MD5"); } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        try (InputStream is = java.nio.file.Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = is.read(buffer)) > 0) {
                md.update(buffer, 0, read);
                output.write(buffer, 0, read);
            }
        }
        return bytesToHex(md.digest());
    }

    /**
     * 计算字节数组的 MD5
     *
     * @param bytes 字节数组
     * @return MD5 哈希值（32位小写十六进制）
     */
    public static String calculateMD5FromBytes(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(bytes);
            return bytesToHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Failed to calculate MD5", e);
        }
    }

    /**
     * 字节数组转十六进制字符串
     */
    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * 获取不带扩展名的文件名
     */
    public static String getFileNameWithoutExtension(String fileName) {
        return FilenameUtils.getBaseName(fileName);
    }
}
