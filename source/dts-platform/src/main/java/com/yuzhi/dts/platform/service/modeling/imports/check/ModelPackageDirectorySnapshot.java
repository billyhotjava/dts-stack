package com.yuzhi.dts.platform.service.modeling.imports.check;

import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import com.yuzhi.dts.platform.service.modeling.imports.converter.PackageContractInventory;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService.ArchiveInspectionException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Bounded, reproducible source snapshot. The checked bytes are the bytes later written by the packer. */
final class ModelPackageDirectorySnapshot {
    record Snapshot(byte[] zip, Map<String,Object> contract, Set<String> entries) {}
    private ModelPackageDirectorySnapshot() {}

    static Snapshot capture(Path directory,ModelImportLimits limits) throws IOException {
        Path root=directory.toAbsolutePath().normalize();
        if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)) throw new IOException("打包输入必须是工程目录");
        byte[] contractBytes=null;
        Path contractPath=root.resolve(PackageContractInventory.FILE_NAME);
        if(Files.isRegularFile(contractPath,LinkOption.NOFOLLOW_LINKS)) {
            try(var input=Files.newInputStream(contractPath)) { contractBytes=input.readNBytes(PackageContractInventory.MAX_BYTES+1); }
        }
        Map<String,Object> contract=PackageContractInventory.read(contractBytes);
        List<String> forbidden=forbiddenEntries(contract);
        if(forbidden(PackageContractInventory.FILE_NAME,forbidden)) throw new IOException("清单不能禁止 package-contract.yml 自身");
        List<Path> files=new ArrayList<>();
        long maxEntries=limits.get(Limit.ARCHIVE_ENTRIES),maxScanned=maxEntries*4;
        Files.walkFileTree(root,new SimpleFileVisitor<>() {
            private long scanned;
            private void budget() throws IOException {
                if(++scanned>maxScanned) throw tooLarge("工程扫描超过 "+maxScanned+" 个目录/文件，请缩小工程范围");
            }
            @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs) throws IOException {
                budget();
                if(!dir.equals(root) && forbidden(name(root,dir)+"/",forbidden)) return FileVisitResult.SKIP_SUBTREE;
                if(root.relativize(dir).getNameCount()>64) throw tooLarge("工程目录层级超过 64");
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) throws IOException {
                budget();
                String relative=name(root,file);
                if(!attrs.isRegularFile() || relative.equals(PackageContractInventory.FILE_NAME) || forbidden(relative,forbidden)) return FileVisitResult.CONTINUE;
                if(files.size()>=maxEntries) throw tooLarge("工程文件数超过 "+Limit.ARCHIVE_ENTRIES.property());
                files.add(file);return FileVisitResult.CONTINUE;
            }
        });
        if(contractBytes!=null) files.add(contractPath);
        if(files.size()>maxEntries) throw tooLarge("工程文件数超过 "+Limit.ARCHIVE_ENTRIES.property());
        files.sort(Comparator.comparing(path -> name(root,path)));
        BoundedBuffer bytes=new BoundedBuffer(limits.get(Limit.ARCHIVE_BYTES));
        long expanded=0;
        try(var zip=new ZipOutputStream(bytes,StandardCharsets.UTF_8)) {
            for(Path file:files) {
                byte[] content;
                if(file.equals(contractPath)) content=contractBytes;
                else try(var input=Files.newInputStream(file)) { content=input.readNBytes(Math.toIntExact(limits.get(Limit.ARCHIVE_ENTRY_BYTES)+1)); }
                if(content.length>limits.get(Limit.ARCHIVE_ENTRY_BYTES)) throw tooLarge("工程文件超过 "+Limit.ARCHIVE_ENTRY_BYTES.property());
                expanded+=content.length;
                if(expanded>limits.get(Limit.ARCHIVE_EXPANDED_BYTES)) throw tooLarge("工程总大小超过 "+Limit.ARCHIVE_EXPANDED_BYTES.property());
                ZipEntry entry=new ZipEntry(name(root,file));entry.setTime(0);zip.putNextEntry(entry);zip.write(content);zip.closeEntry();
            }
        }
        return new Snapshot(bytes.bytes(),contract,Set.copyOf(files.stream().map(path -> name(root,path)).toList()));
    }

    private static String name(Path root,Path path) { return root.relativize(path).toString().replace('\\','/'); }

    private static final Set<String> DBT_RESOURCE_DIRS=Set.of("models","seeds","snapshots","macros","tests","analyses");

    static boolean forbidden(String name,List<String> declared) {
        String[] segments=name.split("/");
        // logs/ directories are run output, except inside dbt resource folders where models/logs/ is a business subject.
        boolean resource=segments.length>1 && DBT_RESOURCE_DIRS.contains(segments[0].toLowerCase(Locale.ROOT));
        for(int i=0;i<segments.length-1;i++) if(!resource && segments[i].equalsIgnoreCase("logs")) return true;
        for(String segment:segments) {
            String lower=segment.toLowerCase(Locale.ROOT);
            if(segment.startsWith(".") || lower.equals("profiles.yml")
                || lower.equals("profiles.yaml") || lower.equals("run_results.json")) return true;
        }
        return declared.stream().anyMatch(entry -> entry.endsWith("/")?name.startsWith(entry):name.equals(entry));
    }

    private static List<String> forbiddenEntries(Map<String,Object> contract) throws IOException {
        if(contract==null || !contract.containsKey("forbiddenEntries")) return List.of();
        if(!(contract.get("forbiddenEntries") instanceof List<?> entries) || entries.size()>200) throw new IOException("forbiddenEntries 必须为最多 200 项的相对路径列表");
        List<String> result=new ArrayList<>();
        for(Object value:entries) {
            if(!(value instanceof String entry) || entry.isBlank() || entry.length()>512 || entry.startsWith("/")
                || entry.contains("\\") || Arrays.asList(entry.split("/")).contains("..")) throw new IOException("forbiddenEntries 仅接受工程内相对路径");
            result.add(entry);
        }
        return result;
    }

    private static ArchiveInspectionException tooLarge(String message) {
        return new ArchiveInspectionException("MODEL_IMPORT_ARCHIVE_TOO_LARGE", message);
    }

    static final class BoundedBuffer extends OutputStream {
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final long limit;
        BoundedBuffer(long limit) { this.limit=limit; }
        @Override public void write(int value) throws IOException {
            ensure(1);bytes.write(value);
        }
        @Override public void write(byte[] value,int offset,int count) throws IOException {
            ensure(count);bytes.write(value,offset,count);
        }
        private void ensure(int count) throws IOException {
            if((long)bytes.size()+count>limit) throw tooLarge("ZIP 大小超过 "+Limit.ARCHIVE_BYTES.property());
        }
        byte[] bytes() { return bytes.toByteArray(); }
    }
}
