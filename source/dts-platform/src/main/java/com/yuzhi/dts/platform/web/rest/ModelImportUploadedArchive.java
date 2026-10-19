package com.yuzhi.dts.platform.web.rest;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import org.springframework.web.multipart.MultipartFile;

/** Immutable uploaded bytes supplied to the same ZIP extractor after a worker restart. */
final class ModelImportUploadedArchive implements MultipartFile {
    private final byte[] bytes;
    ModelImportUploadedArchive(byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("An uploaded ZIP is required");
        this.bytes = bytes;
    }
    public String getName() { return "archive"; }
    public String getOriginalFilename() { return "archive.zip"; }
    public String getContentType() { return "application/zip"; }
    public boolean isEmpty() { return bytes.length == 0; }
    public long getSize() { return bytes.length; }
    public byte[] getBytes() { return bytes.clone(); }
    public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
    public void transferTo(File target) throws IOException { Files.write(target.toPath(), bytes); }
}
