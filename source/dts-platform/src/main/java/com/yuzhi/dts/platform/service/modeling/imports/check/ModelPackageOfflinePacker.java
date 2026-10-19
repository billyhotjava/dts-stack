package com.yuzhi.dts.platform.service.modeling.imports.check;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits.Limit;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.converter.DbtModelArchiveInspectService;
import com.yuzhi.dts.platform.service.modeling.imports.converter.PackageContractInventory;
import com.yuzhi.dts.platform.service.modeling.imports.converter.SafeZipExtractor;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck.Finding;
import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck.PackResult;
import com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck.Report;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/** Packs a validated immutable snapshot; it never edits the source project or overwrites a delivery file. */
final class ModelPackageOfflinePacker {
    private ModelPackageOfflinePacker() {}

    static PackResult pack(Path project, Path output, ModelImportLimits limits) throws IOException {
        return pack(project, output, limits, null);
    }

    static PackResult pack(Path project,Path output,ModelImportLimits limits,JsonNode kit) throws IOException {
        Path root=project.toAbsolutePath().normalize(),destination=output.toAbsolutePath().normalize();
        if(Files.exists(destination,LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(destination.toString());
        if(destination.startsWith(root)) throw new IOException("输出 ZIP 必须位于工程目录之外");
        if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(root.resolve("dbt_project.yml"),LinkOption.NOFOLLOW_LINKS)) {
            return failed(project,output,"MODEL_IMPORT_PACK_PROJECT_REQUIRED","请指定包含 dbt_project.yml 的工程根目录");
        }
        ModelPackageDirectorySnapshot.Snapshot snapshot=ModelPackageDirectorySnapshot.capture(root,limits);
        if(!snapshot.entries().contains("dbt_project.yml")) return failed(project,output,"MODEL_IMPORT_PACK_PROJECT_REQUIRED","打包策略排除了 dbt_project.yml");
        if(!snapshot.entries().contains("target/manifest.json")) return failed(project,output,"MODEL_IMPORT_PACK_MANIFEST_REQUIRED","缺少 target/manifest.json，请先生成 dbt 离线产物");
        var evaluated=ModelPackageOfflineCheck.withKit(ModelPackageOfflineCheck.evaluate(snapshot.zip(),project,limits),project,kit);
        if(evaluated.report().errors()>0) return new PackResult(evaluated.report(),output.toString(),null,0);
        ModelPackage modelPackage=evaluated.modelPackage();
        JsonNode manifest=new ObjectMapper().readTree(entry(snapshot.zip(),"target/manifest.json",limits.get(Limit.MANIFEST_BYTES)));
        Map<String,Object> contract=snapshot.contract()==null?new LinkedHashMap<>():new LinkedHashMap<>(snapshot.contract());
        if(snapshot.contract()==null) {
            contract.put("version",1);
            Map<String,Object> description=new LinkedHashMap<>();
            description.put("name",modelPackage.packageId());
            description.put("dbtProject",modelPackage.dbt().projectName());
            description.put("deliveryMode","SOURCE_AND_OFFLINE_ARTIFACTS");
            description.put("rootEntry","dbt_project.yml");
            contract.put("package",description);
            contract.put("inventory",PackageContractInventory.inventory(manifest,modelPackage));
            contract.put("requiredEntries",List.of("dbt_project.yml","target/manifest.json","package-contract.yml"));
            contract.put("forbiddenEntries",List.of("profiles.yml",".env","logs/","target/run_results.json"));
        }
        contract.put("checkedBy",new TreeMap<>(com.yuzhi.dts.platform.service.modeling.imports.contract.ModelImportToolIdentity.checkedBy()));
        DumperOptions options=new DumperOptions();options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);options.setAllowUnicode(true);
        byte[] contractBytes=new Yaml(options).dump(contract).getBytes(StandardCharsets.UTF_8);
        if(contractBytes.length>PackageContractInventory.MAX_BYTES) throw new IOException("生成清单超过 128 KiB");
        byte[] archive=withContract(snapshot.zip(),contractBytes,limits);
        // Validate source parity even for a pre-existing legacy contract without a deliveryMode marker.
        try(SafeZipExtractor.ExtractedArchive extracted=new SafeZipExtractor(limits).extract(
            new ModelPackageOfflineCheck.BytesMultipartFile("packed.zip",archive))) {
            PackageContractInventory.validatePackedSource(extracted.root(),manifest,modelPackage,limits);
            modelPackage = new DbtModelArchiveInspectService(new ObjectMapper(), new SafeZipExtractor(limits), limits)
                .inspect(new ModelPackageOfflineCheck.BytesMultipartFile("packed.zip", archive));
        } catch(DbtModelArchiveInspectService.ArchiveInspectionException failure) {
            return new PackResult(ModelPackageOfflineCheck.failure(project,failure),output.toString(),null,0);
        } catch(SafeZipExtractor.ArchiveException failure) {
            return failed(project,output,"MODEL_IMPORT_ARCHIVE_"+failure.code(),failure.getMessage());
        }
        List<Finding> findings=new ArrayList<>(evaluated.report().findings().stream()
            .filter(finding -> !"MODEL_IMPORT_CHECKER_VERSION_MISMATCH".equals(finding.code())).toList());
        if(!snapshot.entries().contains("target/catalog.json")) findings.add(new Finding(
            "WARNING","MODEL_IMPORT_PACK_CATALOG_MISSING",null,"缺少 target/catalog.json；平台将按 manifest 中的字段定义检查"));
        Report report=ModelPackageOfflineCheck.report(project,modelPackage,findings);
        // CREATE_NEW prevents replacing a file created by another packer while checks were running.
        OutputStream stream=Files.newOutputStream(destination,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
        try(stream) { stream.write(archive); }
        catch(IOException failure) { Files.deleteIfExists(destination);throw failure; }
        return new PackResult(report,output.toString(),ModelPackageChecksum.sha256(archive),archive.length);
    }

    private static PackResult failed(Path project,Path output,String code,String message) {
        return new PackResult(ModelPackageOfflineCheck.failure(project,new DbtModelArchiveInspectService.ArchiveInspectionException(code,message)),
            output.toString(),null,0);
    }

    private static byte[] entry(byte[] archive,String name,long limit) throws IOException {
        try(var zip=new ZipInputStream(new ByteArrayInputStream(archive),StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while((entry=zip.getNextEntry())!=null) {
                if(!entry.getName().equals(name)) continue;
                byte[] bytes=zip.readNBytes(Math.toIntExact(limit+1));
                if(bytes.length>limit) throw new IOException(name+" 超过文件限额");
                return bytes;
            }
        }
        return null;
    }

    private static byte[] withContract(byte[] archive,byte[] contract,ModelImportLimits limits) throws IOException {
        var buffer=new ModelPackageDirectorySnapshot.BoundedBuffer(limits.get(Limit.ARCHIVE_BYTES));
        try(var input=new ZipInputStream(new ByteArrayInputStream(archive),StandardCharsets.UTF_8);
            var output=new ZipOutputStream(buffer,StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while((entry=input.getNextEntry())!=null) {
                if(entry.getName().equals(PackageContractInventory.FILE_NAME)) continue;
                ZipEntry target=new ZipEntry(entry.getName());target.setTime(0);output.putNextEntry(target);input.transferTo(output);output.closeEntry();
            }
            ZipEntry target=new ZipEntry(PackageContractInventory.FILE_NAME);target.setTime(0);
            output.putNextEntry(target);output.write(contract);output.closeEntry();
        }
        return buffer.bytes();
    }
}
